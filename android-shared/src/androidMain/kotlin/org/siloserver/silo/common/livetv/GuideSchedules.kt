package org.siloserver.silo.common.livetv

import android.util.LruCache
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

const val GUIDE_LOG_TAG = "SiloraGuide"

data class GuideListings(val programs: List<GuideProgram>, val api: ScheduleEntry?)

// The guide and the banner must switch both feeds together. Keep native entries
// cached under their own IDs so clearing a correction immediately restores them.
@Composable
fun GuideSchedules.listings(
    channel: LiveChannel,
    days: Int,
    browsingAt: Long? = null,
    checkArchiveAt: Long? = null,
    forGrid: Boolean = false,
): GuideListings {
    val assigned = assignment(channel)
    val order = enabledIds
    return key(this, channel.key, assigned, order, range) {
        val source = remember { listingChannel(channel) }
        val guide = index
        val snapshot = if (browsingAt != null && guide == null) titles else null
        val id = assigned?.guideId ?: guideIds[source.id]
        val saved = remember(snapshot, id) {
            val row = id?.let { snapshot?.gridRow(source.id, it, clockSeconds()) }
            EpgRow(order, mapOf(EpgSource.PROVIDER.id to (row ?: XmlGuideRow(emptyList()))))
        }
        // The selected row moves between the grid and the header observer.
        // Seed both from the same XMLTV row so focus changes keep its cells.
        val cachedXml = remember(guide, id) { id?.let { guide?.cachedRow(it) } }
        val xml by produceState(cachedXml ?: saved, guide, saved, id) {
            value = cachedXml ?: id?.let { guide?.loadRow(it) } ?: saved
        }
        // Disabling the built-in source also hides the Xtream schedule.
        // The tuned channel can still authenticate a matching recording.
        // The player can check the previous broadcast without browsing guide history.
        val archiveAt = checkArchiveAt?.takeIf { days > 0 }
        val sourceArchiveAt = archiveAt.takeIf { assigned == null && providerEnabled }
        val api by produceState(cached(source), sourceArchiveAt) {
            if (providerEnabled) {
                val covered = browsingAt != null && (cachedXml ?: saved).covers(browsingAt)
                observe(source, covered, sourceArchiveAt) { value = it }
            } else value = ScheduleEntry(emptyList(), clockSeconds())
        }
        val archive = if (days > 0 && (assigned != null || !providerEnabled) && order.isNotEmpty()) {
            val native by produceState(cached(channel), archiveAt) {
                observe(channel, archiveAt = archiveAt) { value = it }
            }
            native
        } else null
        remember(xml, api, archive, guide, forGrid) {
            val display = api?.programs.orEmpty()
            val native = if (assigned == null && providerEnabled) display else archive?.programs.orEmpty()
            // A wider, previously saved index stays readable until its replacement is ready.
            val listings = xml.listings(display, native, startup = guide == null, forGrid = forGrid)
            val elapsed = if (forGrid && providerEnabled) api?.elapsedTitles.orEmpty() else emptyList()
            GuideListings(range.window(clockSeconds()).filter(fillGuideGaps(listings, elapsed)), api)
        }
    }
}

private suspend fun EpgIndex.loadRow(id: String) = withContext(Dispatchers.IO) { row(id) }

class GuideSchedules(private val provider: XtreamProvider, private val store: LiveTvStore) {
    private val cache = LruCache<Long, ScheduleEntry>(64)
    // A row, the player and a prefetch can all request the same stream.
    private class RowRequest {
        val mutex = Mutex()
        var missingAt = 0L
    }
    private val requests = object : LruCache<Long, RowRequest>(64) {
        override fun create(key: Long) = RowRequest()
    }
    fun cached(channel: LiveChannel): ScheduleEntry? = cache.get(channel.id)
    fun searchSnapshot(): Map<Long, ScheduleEntry> = cache.snapshot()

    suspend fun searchSchedule(channel: LiveChannel): ScheduleEntry {
        val saved = restore(channel)
        return if (saved != null && saved.fresh(clockSeconds())) saved else refresh(channel)
    }

    // A provider may reassign a stream before its replacement XMLTV arrives.
    // Only fall back to saved mappings until a fresh catalog is available.
    var lineupIds by mutableStateOf<Map<Long, String>?>(null)
    val guideIds get() = lineupIds ?: index?.ids ?: titles?.streams.orEmpty()
    private var assignments by mutableStateOf<Map<Long, EpgAssignment>>(emptyMap())
    internal val currentAssignments get() = assignments

    internal var range by mutableStateOf(GuideRange())
        private set

    private suspend fun loadRange(playlist: String) {
        val saved = store.guideRange(playlist)
        if (range != saved) {
            cache.evictAll()
            range = saved
        }
    }

    suspend fun loadAssignments(playlist: String) {
        loadRange(playlist)
        assignments = store.epgAssignments(playlist)
        enabledIds = store.enabledSourceIds(playlist)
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

    var enabledIds by mutableStateOf(listOf(EpgSource.PROVIDER.id))
        private set
    val providerEnabled get() = EpgSource.PROVIDER.id in enabledIds
    val providerOnly get() = enabledIds == listOf(EpgSource.PROVIDER.id)
    var index by mutableStateOf<EpgIndex?>(null)
        private set
    var titles by mutableStateOf<GuideTitleSnapshot?>(null)
        private set

    suspend fun restoreTitles(playlist: String) {
        val saved = store.cachedGuideTitles(playlist)
        if (index == null && saved != null && enabledIds.firstOrNull() == EpgSource.PROVIDER.id) {
            titles = saved
            if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) Log.d(GUIDE_LOG_TAG, "restored titles")
        }
    }

    var indexFailed by mutableStateOf(false)

    // A refresh never takes the current reader away while it builds or
    // validates its replacement. The guide and search switch together.
    suspend fun restoreIndex(playlist: LivePlaylist): Set<String> {
        loadRange(playlist.key)
        val sources = store.guideTimes(playlist)
        val order = sources.keys.map { it.id }
        if (enabledIds != order) {
            closeIndex()
            titles = null
            enabledIds = order
        }
        val readers = linkedMapOf<String, XmlGuideIndex>()
        val damaged = mutableSetOf<String>()
        try {
            for ((source, time) in sources) {
                if (time == null) continue
                val reader = store.openGuide(playlist, source = source)
                if (reader == null) damaged.add(source.id) else readers[source.id] = reader
            }
            if (readers.isEmpty()) return damaged
            val restored = EpgIndex(order, readers)
            val recent = titles?.recentIds() ?: index?.recentIds().orEmpty()
            if (recent.isNotEmpty()) withContext(Dispatchers.IO) {
                for (id in recent) restored.row(id)
            }
            val previous = index
            index = restored
            titles = null
            previous?.close()
            if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) Log.d(GUIDE_LOG_TAG, "restored full guide count=${readers.size}")
            return damaged
        } finally {
            if (index?.readers !== readers) readers.values.forEach { it.close() }
        }
    }

    fun closeIndex() {
        index?.close()
        index = null
    }

    private suspend fun restore(channel: LiveChannel): ScheduleEntry? {
        cached(channel)?.let { return it }
        val saved = store.cachedSchedule(channel.key) ?: return null
        if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) Log.d(GUIDE_LOG_TAG, "restored schedule")
        return cached(channel) ?: saved.also { cache.put(channel.id, it) }
    }

    // Bound disk misses during quick reversals. Visible observers still read immediately.
    private suspend fun prefetchSaved(channel: LiveChannel, now: Long) {
        if (cached(channel) != null) return
        val request = checkNotNull(requests.get(channel.id))
        if (now - request.missingAt in 0 until 60L) return
        if (restore(channel) == null) request.missingAt = now
    }

    suspend fun prefetch(
        target: LiveChannel,
        slots: Semaphore,
        browsingAt: Long = clockSeconds(),
        gridStart: Long? = null,
        includeCatchUp: Boolean = false,
    ) {
        val channel = listingChannel(target)
        val id = assignment(target)?.guideId ?: guideIds[channel.id]
        val row = id?.let { index?.loadRow(it) ?: titles?.let { snapshot ->
            withContext(Dispatchers.Default) {
                val provider = EpgSource.PROVIDER.id
                EpgRow(listOf(provider), mapOf(provider to snapshot.gridRow(channel.id, id, clockSeconds())))
            }
        } }
        val now = clockSeconds()
        val replay = includeCatchUp && gridStart != null && row?.hasEndedListing(gridStart, now) == true
        // With assigned or external listings, only the actual stream can supply replay flags.
        if (replay && (channel.id != target.id || !providerEnabled)) prefetchSaved(target, now)
        if (!providerEnabled) return
        if (row?.covers(browsingAt) == true) {
            // Complete XMLTV titles can still lack the archive details saved on disk.
            // Neither missing flags nor gaps behind the cursor warrant a provider call.
            if (gridStart != null && cached(channel) == null && (replay || !row.coversElapsed(gridStart, now))) {
                prefetchSaved(channel, now)
            }
            return
        }
        if (restore(channel)?.fresh(clockSeconds()) == true) return
        // A fast scroll should only read local files. Leave provider capacity
        // for newly visible rows and keep a pending read when it scrolls in.
        delay(200)
        slots.withPermit { refresh(channel) }
    }

    suspend fun observe(
        channel: LiveChannel,
        covered: Boolean = false,
        archiveAt: Long? = null,
        update: (ScheduleEntry) -> Unit,
    ) {
        val saved = restore(channel)
        saved?.let(update)
        // Let focus settle before an extra check, without delaying an empty row.
        if (covered || (archiveAt != null && saved?.fresh(clockSeconds()) == true)) delay(350)
        while (true) {
            val entry = refresh(channel, archiveAt = archiveAt, onReady = update)
            val now = clockSeconds()
            delay((entry.refreshAt(now, archiveAt) - now).coerceAtLeast(1L) * 1000)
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
        val source = assignment(channel)
        if (providerOnly) {
            if (source == null) return next
            val listing = cache.get(source.streamId)?.programs?.firstOrNull { it.start == next.start } ?: return next
            return next.copy(title = listing.title, description = listing.description)
        }
        val id = source?.guideId ?: guideIds[source?.streamId ?: channel.id]
        val row = id?.let { index?.loadRow(it) } ?: EpgRow(enabledIds, emptyMap())
        val native = cached(channel)?.programs.orEmpty()
        val display = if (source == null) native else cache.get(source.streamId)?.programs.orEmpty()
        // Only transfer text from a matching program. The native stream
        // supplies the handoff, its boundaries and all playback parameters.
        val listing = row.listings(display, native).firstOrNull {
            it.start == next.start && it.archiveStart == next.archiveStart
        } ?: return if (providerEnabled) next else next.copy(title = channel.name, description = "", genre = null)
        return next.copy(title = listing.title, description = listing.description, genre = listing.genre)
    }

    private suspend fun refresh(
        channel: LiveChannel,
        force: Boolean = false,
        archiveAt: Long? = null,
        onReady: (ScheduleEntry) -> Unit = {},
    ): ScheduleEntry =
        checkNotNull(requests.get(channel.id)).mutex.withLock {
            val previous = cached(channel)
            val now = clockSeconds()
            if (!force && previous != null && previous.fresh(now, archiveAt)) return previous.also(onReady)
            if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) Log.d(GUIDE_LOG_TAG, "requesting schedule")
            val entry = try {
                val programs = provider.schedule(channel)
                ScheduleEntry(range.window(now).filter(programs), now).keepElapsed(previous)
            } catch (_: ProviderFailure) {
                ScheduleEntry(previous?.programs.orEmpty(), now, failed = true,
                    elapsedTitles = previous?.elapsedTitles.orEmpty())
            }
            cache.put(channel.id, entry)
            // Show a completed schedule before waiting for the atomic disk write.
            onReady(entry)
            if (!entry.failed) store.cacheSchedule(channel.key, entry)
            entry
        }
}
