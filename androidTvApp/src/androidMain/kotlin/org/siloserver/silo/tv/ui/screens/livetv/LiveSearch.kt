package org.siloserver.silo.tv.ui.screens.livetv

import java.io.IOException
import java.util.PriorityQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.siloserver.silo.tv.R

internal enum class SearchSection(val label: Int) {
    Channels(R.string.live_tv_search_channels),
    Now(R.string.live_tv_search_now),
    Upcoming(R.string.live_tv_search_upcoming),
    Replay(R.string.live_tv_search_replay),
}

internal data class SearchHit(val channel: LiveChannel, val program: GuideProgram? = null)

// Capture a consistent lineup and guide for a query. A refresh replaces the
// snapshot and cancels the old scan without interrupting playback.
internal data class SearchPlaylist(
    val source: PlaylistGuide,
    val catalog: List<LiveChannel>?,
    val index: XmlGuideIndex?,
    val failed: Boolean,
)

internal class LiveSearchQuery(text: String) {
    val term = text.trim()
    private val words = term.split(Regex("""\s+"""))
    val mask = words.fold(0L) { bits, word -> bits or titleMask(word) }
    fun matches(title: String) = term.isNotEmpty() && words.all { title.contains(it, ignoreCase = true) }

    suspend fun channels(playlists: List<SearchPlaylist>) = withContext(Dispatchers.Default) {
        val exact = mutableListOf<SearchHit>()
        val prefix = mutableListOf<SearchHit>()
        val other = mutableListOf<SearchHit>()
        for (playlist in playlists) {
            for (channel in playlist.catalog.orEmpty()) {
                ensureActive()
                if (!matches(channel.name)) continue
                val group = when {
                    channel.name.equals(term, true) -> exact
                    channel.name.startsWith(term, true) -> prefix
                    else -> other
                }
                group.add(SearchHit(channel.copy(playlist = playlist.source.key)))
            }
        }
        exact + prefix + other
    }
}

// Each pair of letters sets one bit. The scan skips titles missing a required
// pair without decoding them. Always check the full title after a possible hit.
internal fun titleMask(title: String): Long {
    var bits = 0L
    var previous = 0
    for (i in title.indices) {
        val letter = title[i].uppercaseChar().lowercaseChar().code
        if (i > 0) bits = bits or (1L shl ((previous * 31 + letter) and 63))
        previous = letter
    }
    return bits
}

// A short query can match hundreds of thousands of listings. Retain the
// closest airings for each section, with an explicit option to expand it.
internal class ProgramMatches(private val limit: Int, private val now: Long) {
    private val chronological = compareBy<SearchHit> { it.program!!.start }.thenBy { it.channel.name }
    private val current = Bucket(compareBy { it.channel.name })
    private val future = Bucket(chronological)
    private val past = Bucket(chronological.reversed())

    private inner class Bucket(val order: Comparator<SearchHit>) {
        private val items = PriorityQueue(order.reversed())
        private val keys = mutableSetOf<Pair<ChannelKey, Long>>()
        var more = false
        fun add(hit: SearchHit) {
            if (!keys.add(hit.channel.key to hit.program!!.start)) return
            items.add(hit)
            if (items.size > limit) {
                more = true
                val last = items.remove()
                keys.remove(last.channel.key to last.program!!.start)
            }
        }
        fun sorted() = items.sortedWith(order)
    }

    fun add(channel: LiveChannel, program: GuideProgram, days: Int) {
        val bucket = when {
            program.start > now -> future
            program.end > now -> current
            program.canOpenArchive(days, now) -> past
            else -> return
        }
        bucket.add(SearchHit(channel, program))
    }

    fun results() = listOf(SearchSection.Now to current, SearchSection.Upcoming to future, SearchSection.Replay to past)
        .associate { (section, bucket) -> section to SearchPage(bucket.sorted(), bucket.more) }
}

internal data class SearchPage(val hits: List<SearchHit>, val more: Boolean = false)

internal data class SearchPrograms(
    val pages: Map<SearchSection, SearchPage> = emptyMap(),
    val pending: List<LiveChannel> = emptyList(),
    val suggested: Int = 0,
    val incomplete: Boolean = false,
)

internal suspend fun LiveSearchQuery.programs(
    playlists: List<SearchPlaylist>,
    now: Long,
    limit: Int,
    checked: Map<ChannelKey, List<GuideProgram>>,
): SearchPrograms = withContext(Dispatchers.IO) {
    val collector = ProgramMatches(limit, now)
    val candidates = linkedSetOf<LiveChannel>()
    val missingHistory = mutableListOf<LiveChannel>()
    var incomplete = false
    for ((source, catalog, index) in playlists) {
        val schedules = source.schedules
        val cached = schedules.searchSnapshot()
        val byGuideId = mutableMapOf<String, MutableList<LiveChannel>>()
        for (row in catalog.orEmpty()) {
            ensureActive()
            val channel = row.copy(playlist = source.key)
            val assignment = schedules.assignment(channel)
            val listingId = assignment?.streamId ?: row.id
            val guideId = assignment?.guideId ?: schedules.guideIds[listingId]
            val days = source.days(channel)
            val api = cached[listingId]
            val verified = checked[channel.key]
            if (verified != null) {
                for (program in verified) if (matches(program.title)) collector.add(channel, program, days)
            }
            if (api != null) {
                val xml = try {
                    index?.programs(listingId, guideId).orEmpty()
                } catch (_: IOException) {
                    incomplete = true
                    emptyList()
                }
                val merged = combinedPrograms(xml, api.programs)
                val programs = if (assignment == null) merged else withChannelArchive(merged, cached[row.id]?.programs.orEmpty())
                for (program in programs) {
                    if (matches(program.title) && (program.end > now || verified == null)) collector.add(channel, program, days)
                }
            }
            if (guideId != null) byGuideId.getOrPut(guideId) { mutableListOf() }.add(channel)
            if (days > 0 && verified == null && cached[row.id]?.fresh(now) != true &&
                (guideId == null || index?.hasHistory(guideId) != true)) missingHistory.add(channel)
        }
        // Sources with their own guide search (House Tuner) find programs on channels not yet browsed.
        try {
            val rows = catalog.orEmpty().associateBy { it.id }
            for ((id, program) in source.provider.searchPrograms(term)) {
                val row = rows[id] ?: continue
                val channel = row.copy(playlist = source.key)
                if (matches(program.title) && channel.key !in checked) collector.add(channel, program, source.days(channel))
            }
        } catch (_: ProviderFailure) {
            incomplete = true
        }
        try {
            index?.searchTitles(this@programs) { id, start, end, title ->
                for (channel in byGuideId[id].orEmpty()) {
                    val days = source.days(channel)
                    if (end <= now) {
                        // XMLTV can suggest a match. Only this stream's Xtream
                        // schedule can supply a recording flag and provider time.
                        if (days > 0 && start >= now - days * 86_400L && channel.key !in checked &&
                            (cached[channel.id]?.fresh(now) != true || schedules.assignment(channel) != null)) {
                            candidates.add(channel)
                        }
                    } else if (schedules.listingChannel(channel).id !in cached) {
                        collector.add(channel, GuideProgram(start, end, title, ""), days)
                    }
                }
            }
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            incomplete = true
        }
    }
    SearchPrograms(collector.results(), candidates.toList() + missingHistory, candidates.size, incomplete)
}

internal suspend fun GuideSchedules.searchHistory(channel: LiveChannel): List<GuideProgram>? {
    val native = searchSchedule(channel)
    if (native.failed) return null
    if (assignment(channel) == null) return native.programs
    val assigned = searchSchedule(listingChannel(channel))
    return if (assigned.failed) null else withChannelArchive(assigned.programs, native.programs)
}
