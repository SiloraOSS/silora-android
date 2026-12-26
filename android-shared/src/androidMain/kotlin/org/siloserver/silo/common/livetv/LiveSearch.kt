package org.siloserver.silo.common.livetv

import java.io.IOException
import java.util.PriorityQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

enum class SearchSection { Channels, Now, Upcoming, Replay }

data class SearchHit(val channel: LiveChannel, val program: GuideProgram? = null)

// Capture a consistent lineup and guide for a query. A refresh replaces the
// snapshot and cancels the old scan without interrupting playback.
data class SearchPlaylist(
    val source: PlaylistGuide,
    val catalog: List<LiveChannel>?,
    val index: EpgIndex?,
    val failed: Boolean,
    val guideIds: Map<Long, String> = source.schedules.lineupIds ?: index?.ids.orEmpty(),
    val customNames: Map<Long, String> = emptyMap(),
    val excludedChannels: Set<ChannelKey> = emptySet(),
) {
    // Raw catalog rows may not have a playlist yet. Stream IDs can overlap across playlists.
    internal fun excludes(id: Long) = excludedChannels.isNotEmpty() && ChannelKey(source.key, id) in excludedChannels
}

suspend fun LiveSearchQuery.channels(playlists: List<SearchPlaylist>) = withContext(Dispatchers.Default) {
    val exact = mutableListOf<SearchHit>()
    val prefix = mutableListOf<SearchHit>()
    val other = mutableListOf<SearchHit>()
    for (playlist in playlists) {
        for (row in playlist.catalog.orEmpty()) {
            ensureActive()
            if (playlist.excludes(row.id)) continue
            val channel = if (playlist.source.playlist.channelNames.active) playlist.source.playlist.channel(row) else row
            val custom = playlist.customNames[row.id]
            if (custom?.let(::matches) != true && !matches(channel.name) && channel.originalName?.let(::matches) != true) continue
            val group = when {
                custom.equals(term, true) || channel.name.equals(term, true) || channel.providerName.equals(term, true) -> exact
                custom?.startsWith(term, true) == true || channel.name.startsWith(term, true) ||
                    channel.providerName.startsWith(term, true) -> prefix
                else -> other
            }
            group.add(SearchHit(playlist.source.playlist.channel(channel)))
        }
    }
    exact + prefix + other
}

// A short query can match hundreds of thousands of listings. Retain the
// closest airings for each section, with an explicit option to expand it.
class ProgramMatches(private val limit: Int, private val now: Long) {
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

data class SearchPage(val hits: List<SearchHit>, val more: Boolean = false)

data class SearchPrograms(
    val pages: Map<SearchSection, SearchPage> = emptyMap(),
    val pending: List<LiveChannel> = emptyList(),
    val suggested: Int = 0,
    val incomplete: Boolean = false,
)

suspend fun LiveSearchQuery.programs(
    playlists: List<SearchPlaylist>,
    now: Long,
    limit: Int,
    checked: Map<ChannelKey, List<GuideProgram>>,
): SearchPrograms = withContext(Dispatchers.IO) {
    val collector = ProgramMatches(limit, now)
    val candidates = linkedSetOf<LiveChannel>()
    val missingHistory = mutableListOf<LiveChannel>()
    var incomplete = false
    for (playlist in playlists) {
        val (source, catalog, index, _, guideIds) = playlist
        val schedules = source.schedules
        val window = schedules.range.window(now)
        val cached = schedules.searchSnapshot()
        val byGuideId = mutableMapOf<String, MutableList<LiveChannel>>()
        for (row in catalog.orEmpty()) {
            ensureActive()
            if (playlist.excludes(row.id)) continue
            val channel = source.playlist.channel(row)
            val assignment = schedules.assignment(channel)
            val listingId = assignment?.streamId ?: row.id
            val guideId = assignment?.guideId ?: guideIds[listingId]
            val days = source.days(channel)
            val api = cached[listingId]
            val verified = checked[channel.key]
            if (verified != null) {
                for (program in verified) {
                    if (window.includes(program.start, program.end) && matches(program.title)) collector.add(channel, program, days)
                }
            }
            if (api != null) {
                val xml = guideId?.let { index?.row(it) } ?: EpgRow(schedules.enabledIds, emptyMap())
                val native = if (assignment == null) api.programs else cached[row.id]?.programs.orEmpty()
                val programs = xml.listings(api.programs, native)
                // Playback can refresh the native schedule while Search is off screen.
                // Keep newly authorized replays even if we checked this channel earlier.
                // ProgramMatches deduplicates by channel and start time.
                for (program in programs) {
                    if (window.includes(program.start, program.end) && matches(program.title)) {
                        collector.add(channel, program, days)
                    }
                }
            }
            if (guideId != null) byGuideId.getOrPut(guideId) { mutableListOf() }.add(channel)
            if (schedules.providerEnabled && days > 0 && verified == null && cached[row.id]?.fresh(now) != true &&
                (guideId == null || index?.hasHistory(guideId) != true)) missingHistory.add(channel)
        }
        try {
            index?.searchTitles(this@programs, now) { id, start, end, title ->
                if (!window.includes(start, end)) return@searchTitles
                for (channel in byGuideId[id].orEmpty()) {
                    val days = source.days(channel)
                    if (end <= now) {
                        // XMLTV can suggest a match. Only this stream's Xtream
                        // schedule can supply a recording flag and provider time.
                        if (days > 0 && start >= now - days * 86_400L && channel.key !in checked &&
                            (cached[channel.id]?.fresh(now) != true || schedules.assignment(channel) != null || !schedules.providerOnly)) {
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

suspend fun GuideSchedules.searchHistory(channel: LiveChannel): List<GuideProgram>? {
    val native = searchSchedule(channel)
    if (native.failed) return null
    val assignment = assignment(channel)
    val listing = listingChannel(channel)
    val assigned = if (assignment == null || !providerEnabled) native else searchSchedule(listing)
    if (assigned.failed) return null
    if (providerOnly) return if (assignment == null) native.programs else withChannelArchive(assigned.programs, native.programs)
    val id = assignment?.guideId ?: guideIds[listing.id]
    val row = withContext(Dispatchers.IO) { id?.let { index?.row(it) } } ?: EpgRow(enabledIds, emptyMap())
    return row.listings(assigned.programs, native.programs)
}
