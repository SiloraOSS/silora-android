package org.siloserver.silo.tv.ui.screens.livetv

import android.util.LruCache
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal const val GUIDE_LOG_TAG = "SiloraGuide"
internal const val REFRESH_SECONDS = 15 * 60L
internal fun clockSeconds() = System.currentTimeMillis() / 1000

internal fun GuideLineup.newIndex(directory: File) =
    XmlGuideIndex(directory, guideIds, channels.maxOfOrNull { it.archiveDays } ?: 0)

internal data class GuideListings(val programs: List<GuideProgram>, val api: GuideSchedules.Entry?)

// The guide and the banner must switch both feeds together. Keep native entries
// cached under their own IDs so clearing a correction immediately restores them.
@Composable
internal fun GuideSchedules.listings(channel: LiveChannel, days: Int, browsingAt: Long? = null): GuideListings {
    val assigned = assignment(channel)
    return key(this, channel.key, assigned) {
        val source = remember { listingChannel(channel) }
        val guide = index
        val snapshot = if (browsingAt != null && guide == null) titles else null
        val id = assigned?.guideId ?: guideIds[source.id]
        val saved = remember(snapshot, id) {
            XmlGuideRow(id?.let { snapshot?.programs(source.id, it, clockSeconds()) }.orEmpty())
        }
        // The selected row moves between the grid and the header observer.
        // Seed both from the same XMLTV row so focus changes keep its cells.
        val cachedXml = remember(guide, id) { if (id != null) guide?.cachedRow(source.id, id) else null }
        // Retain the startup row until its replacement has actually been decoded.
        val xml by produceState(cachedXml ?: saved, guide, saved, id) {
            value = cachedXml ?: id?.let { guide?.loadRow(source.id, it) } ?: saved
        }
        val api by produceState(cached(source)) {
            // During rapid scrolling, rows with local titles can wait for the
            // viewer to settle before asking the provider for details.
            val covered = browsingAt != null && (cachedXml ?: saved).programs.any { browsingAt in it.start until it.end }
            observe(source, covered) { value = it }
        }
        val archive = if (assigned != null && days > 0) {
            val native by produceState(cached(channel)) { observe(channel) { value = it } }
            native
        } else null
        remember(xml, api, archive, guide) {
            val programs = xml.mergeSchedule(api?.programs.orEmpty(), startup = guide == null)
            GuideListings(if (assigned == null) programs else withChannelArchive(programs, archive?.programs.orEmpty()), api)
        }
    }
}

private suspend fun XmlGuideIndex.loadRow(streamId: Long, guideId: String?) = withContext(Dispatchers.IO) {
    try {
        row(streamId, guideId)
    } catch (_: IOException) {
        // A local index read must not prevent the provider schedule from loading.
        XmlGuideRow(emptyList())
    }
}

internal fun XmlGuideRow.mergeSchedule(api: List<GuideProgram>, startup: Boolean): List<GuideProgram> {
    // The startup snapshot has no descriptions. Preserve the detailed schedule
    // and its original times, including its priority over overlapping titles.
    val useTitles = startup && api.isNotEmpty() && programs.isNotEmpty()
    val genres = if (useTitles) programs.associate { it.start to it.genre } else pastGenres
    val detailed = if (genres.isEmpty()) api else api.map { listing ->
        val genre = genres[listing.start]
        if (genre == null || genre == listing.genre) listing else listing.copy(genre = genre)
    }
    return if (useTitles) detailed + programs.dropWhile { it.start < detailed.last().end }
    else combinedPrograms(programs, detailed)
}

internal fun combinedPrograms(xml: List<GuideProgram>, api: List<GuideProgram>): List<GuideProgram> {
    if (xml.isEmpty()) return api
    return normalizedPrograms(withChannelArchive(xml, api, sameSource = true) + api)
}

// A different stream may have a longer archive, a different clock or no
// archive at all. Only matching starts on the tuned channel authorize catch-up.
internal fun withChannelArchive(
    listings: List<GuideProgram>,
    channel: List<GuideProgram>,
    sameSource: Boolean = false,
): List<GuideProgram> {
    val byStart = channel.associateBy { it.start }
    return listings.map { program ->
        val row = byStart[program.start]
        // An assigned EPG must not inherit the original channel's genre.
        program.copy(archiveStart = row?.archiveStart, hasArchive = row?.hasArchive == true,
            genre = if (sameSource) program.genre ?: row?.genre else program.genre)
    }
}

internal class GuideSchedules(private val provider: XtreamProvider, private val store: LiveTvStore) {
    data class Entry(
        val programs: List<GuideProgram>,
        val refreshed: Long,
        val failed: Boolean = false,
        val partial: Boolean = false,
    ) {
        val lifetime get() = if (failed) 60L else REFRESH_SECONDS
        fun fresh(now: Long) = !partial && now - refreshed in 0 until lifetime
    }

    private val cache = LruCache<Long, Entry>(64)
    // A row, the player and a prefetch can all request the same stream.
    private val locks = object : LruCache<Long, Mutex>(64) {
        override fun create(key: Long) = Mutex()
    }
    fun cached(channel: LiveChannel): Entry? = cache.get(channel.id)
    fun searchSnapshot(): Map<Long, Entry> = cache.snapshot()

    suspend fun searchSchedule(channel: LiveChannel): Entry {
        val saved = restore(channel)
        return if (saved != null && saved.fresh(clockSeconds())) saved else refresh(channel)
    }

    // A provider may reassign a stream before its replacement XMLTV arrives.
    // Only fall back to saved mappings until a fresh catalog is available.
    var lineupIds by mutableStateOf<Map<Long, String>?>(null)
    val guideIds get() = lineupIds ?: index?.ids ?: titles?.streams.orEmpty()
    private var assignments by mutableStateOf<Map<Long, EpgAssignment>>(emptyMap())

    suspend fun loadAssignments(playlist: String) {
        assignments = store.epgAssignments(playlist)
    }

    suspend fun assign(target: ChannelKey, source: EpgAssignment?) {
        assignments = store.assignEpg(target, source)
    }

    fun assignment(channel: LiveChannel) = assignments[channel.id]

    // Resolve once against the provider's original data, even if the source
    // channel has a correction of its own. Never redirect playback or artwork.
    fun listingChannel(channel: LiveChannel): LiveChannel {
        val source = assignment(channel) ?: return channel
        return LiveChannel(source.streamId, source.name, playlist = channel.playlist)
    }

    var index by mutableStateOf<XmlGuideIndex?>(null)
        private set
    var titles by mutableStateOf<GuideTitleSnapshot?>(null)
        private set

    suspend fun restoreTitles(playlist: String) {
        val saved = store.cachedGuideTitles(playlist)
        if (index == null && saved != null) {
            titles = saved
            if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) Log.d(GUIDE_LOG_TAG, "restored titles")
        }
    }

    var indexFailed by mutableStateOf(false)
        private set

    suspend fun maintainIndex(
        playlist: LivePlaylist,
        directory: File,
        prepared: XmlGuideIndex?,
        xmlSlots: Semaphore,
        onLineupFailure: (ProviderProblem) -> Unit,
        onLineup: suspend (GuideLineup) -> Unit,
    ) {
        var needsXml = prepared == null
        var building: XmlGuideIndex? = null
        try {
            index = prepared
            if (prepared == null) {
                val restored = store.openGuide(playlist)
                if (restored != null) {
                    building = restored
                    try {
                        warmRows(restored)
                        index = restored
                        indexFailed = false
                        building = null
                        if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) Log.d(GUIDE_LOG_TAG, "restored full guide")
                    } catch (_: IOException) {
                        restored.close()
                        building = null
                    }
                }
            }
            if (index != null) titles = null
            while (true) {
                try {
                    val lineup = try {
                        provider.guideLineup()
                    } catch (failure: ProviderFailure) {
                        onLineupFailure(failure.problem)
                        throw failure
                    }
                    onLineup(lineup)
                    if (lineup.guideIds.isEmpty()) indexFailed = true
                    if (needsXml && lineup.guideIds.isNotEmpty()) xmlSlots.withPermit {
                        withContext(Dispatchers.IO) { building = lineup.newIndex(directory) }
                        val fresh = checkNotNull(building)
                        val snapshot = provider.loadXmlGuide(fresh, clockSeconds())
                        warmRows(fresh)
                        val persisted = store.saveGuide(playlist, fresh, snapshot)
                        val previous = index
                        index = fresh
                        titles = null
                        indexFailed = false
                        building = null
                        previous?.close()
                        if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) {
                            Log.d(GUIDE_LOG_TAG, "saved titles bytes=${snapshot.size} fullGuide=$persisted")
                        }
                    }
                } catch (_: IOException) {
                    indexFailed = true
                    building?.close()
                    building = null
                }
                needsXml = true
                delay(if (index == null && lineupIds?.isEmpty() != true) 60_000L else 60 * 60_000L)
            }
        } finally {
            building?.close()
            index?.close()
            index = null
        }
    }

    private suspend fun warmRows(guide: XmlGuideIndex) {
        val recent = titles?.recentIds() ?: index?.recentIds().orEmpty()
        if (recent.isNotEmpty()) withContext(Dispatchers.IO) {
            for (id in recent) guide.programs(id)
        }
    }

    private suspend fun restore(channel: LiveChannel): Entry? {
        cached(channel)?.let { return it }
        val saved = store.cachedSchedule(channel.key) ?: return null
        if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) Log.d(GUIDE_LOG_TAG, "restored schedule")
        return cached(channel) ?: saved.also { cache.put(channel.id, it) }
    }

    suspend fun prefetch(target: LiveChannel, slots: Semaphore, browsingAt: Long = clockSeconds()) {
        val channel = listingChannel(target)
        val id = assignment(target)?.guideId ?: guideIds[channel.id]
        val xml = if (id == null) null else index?.loadRow(channel.id, id)?.programs ?: titles?.let { snapshot ->
            withContext(Dispatchers.Default) { snapshot.programs(channel.id, id, clockSeconds()) }
        }
        if (xml != null && xml.any { browsingAt in it.start until it.end }) return
        if (restore(channel)?.fresh(clockSeconds()) == true) return
        // A fast scroll should only read local files. Leave provider capacity
        // for newly visible rows and keep a pending read when it scrolls in.
        delay(200)
        slots.withPermit { refresh(channel) }
    }

    suspend fun observe(channel: LiveChannel, covered: Boolean = false, update: (Entry) -> Unit) {
        restore(channel)?.let(update)
        if (covered) delay(350)
        while (true) {
            val entry = refresh(channel, onReady = update)
            delay((entry.refreshed + entry.lifetime - clockSeconds()).coerceAtLeast(1L) * 1000)
        }
    }

    suspend fun nextReplay(channel: LiveChannel, program: GuideProgram, days: Int): GuideProgram? {
        // The banner may have been hidden for the whole program, or the guide may have
        // evicted this channel while its replay continued in the preview.
        val entry = cached(channel)
        val now = clockSeconds()
        val cachedNext = entry?.takeIf { !it.failed && it.fresh(now) }?.let {
            program.nextReplay(it.programs, days, now)
        }
        val next = cachedNext ?: program.nextReplay(refresh(channel, force = true).programs, days, clockSeconds())
            ?: return null
        val source = assignment(channel) ?: return next
        val listing = cache.get(source.streamId)?.programs?.firstOrNull { it.start == next.start } ?: return next
        return next.copy(title = listing.title, description = listing.description)
    }

    private suspend fun refresh(
        channel: LiveChannel,
        force: Boolean = false,
        onReady: (Entry) -> Unit = {},
    ): Entry =
        checkNotNull(locks.get(channel.id)).withLock {
            val previous = cached(channel)
            val now = clockSeconds()
            if (!force && previous != null && previous.fresh(now)) return previous.also(onReady)
            if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) Log.d(GUIDE_LOG_TAG, "requesting schedule")
            val entry = try {
                Entry(provider.schedule(channel), now)
            } catch (_: ProviderFailure) {
                Entry(previous?.programs.orEmpty(), now, failed = true)
            }
            cache.put(channel.id, entry)
            // Show a completed schedule before waiting for the atomic disk write.
            onReady(entry)
            if (!entry.failed) store.cacheSchedule(channel.key, entry)
            entry
        }
}
