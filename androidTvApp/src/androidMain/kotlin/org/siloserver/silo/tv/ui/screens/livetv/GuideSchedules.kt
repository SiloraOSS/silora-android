package org.siloserver.silo.tv.ui.screens.livetv

import android.util.LruCache
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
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
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.GuideLineup
import org.siloserver.silo.common.livetv.LiveChannel

internal const val GUIDE_LOG_TAG = "SiloraGuide"
internal const val REFRESH_SECONDS = 15 * 60L
internal fun clockSeconds() = System.currentTimeMillis() / 1000

internal fun GuideLineup.newIndex(directory: File, retainPast: Boolean = false, guideDays: Int = 0) =
    XmlGuideIndex(directory, guideIds, channels.maxOfOrNull { it.archiveDays } ?: 0, retainPast, guideDays)

private fun List<GuideProgram>.withinGuide(days: Int, now: Long): List<GuideProgram> {
    if (days == 0) return this
    val limit = PlaylistUpdatePolicy.guideEnd(now, days)
    return filter { it.start < limit }
}

internal data class GuideListings(val programs: List<GuideProgram>, val api: GuideSchedules.Entry?)

// The guide and the banner must switch both feeds together. Keep native entries
// cached under their own IDs so clearing a correction immediately restores them.
@Composable
internal fun GuideSchedules.listings(channel: LiveChannel, days: Int, browsingAt: Long? = null): GuideListings {
    val assigned = assignment(channel)
    val order = enabledIds
    return key(this, channel.key, assigned, order) {
        val source = remember { listingChannel(channel) }
        val guide = index
        val snapshot = if (browsingAt != null && guide == null) titles else null
        val id = assigned?.guideId ?: guideIds[source.id]
        val saved = remember(snapshot, id) {
            val recent = id?.let { snapshot?.programs(source.id, it, clockSeconds()) }.orEmpty()
            EpgRow(order, mapOf(EpgSource.PROVIDER.id to XmlGuideRow(recent)))
        }
        // The selected row moves between the grid and the header observer.
        // Seed both from the same XMLTV row so focus changes keep its cells.
        val cachedXml = remember(guide, id) { id?.let { guide?.cachedRow(it) } }
        val xml by produceState(cachedXml ?: saved, guide, saved, id) {
            value = cachedXml ?: id?.let { guide?.loadRow(it) } ?: saved
        }
        // Disabling the built-in source also hides the Xtream schedule.
        // The tuned channel can still authenticate a matching recording.
        val api by produceState(cached(source)) {
            if (providerEnabled) {
                val covered = browsingAt != null && (cachedXml ?: saved).covers(browsingAt)
                observe(source, covered) { value = it }
            } else value = GuideSchedules.Entry(emptyList(), clockSeconds())
        }
        val archive = if (days > 0 && (assigned != null || !providerEnabled) && order.isNotEmpty()) {
            val native by produceState(cached(channel)) { observe(channel) { value = it } }
            native
        } else null
        remember(xml, api, archive, guide, guideDays) {
            val display = api?.programs.orEmpty()
            val native = if (assigned == null && providerEnabled) display else archive?.programs.orEmpty()
            // A wider, previously saved index stays readable until its replacement is ready.
            val listings = xml.listings(display, native, startup = guide == null)
            GuideListings(listings.withinGuide(guideDays, clockSeconds()), api)
        }
    }
}

private suspend fun EpgIndex.loadRow(id: String) = withContext(Dispatchers.IO) { row(id) }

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

    var guideDays by mutableIntStateOf(0)
        private set

    suspend fun loadAssignments(playlist: String) {
        guideDays = store.guideDays(playlist)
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
        guideDays = store.guideDays(playlist.key)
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

    private suspend fun restore(channel: LiveChannel): Entry? {
        cached(channel)?.let { return it }
        val saved = store.cachedSchedule(channel.key) ?: return null
        if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) Log.d(GUIDE_LOG_TAG, "restored schedule")
        return cached(channel) ?: saved.also { cache.put(channel.id, it) }
    }

    suspend fun prefetch(target: LiveChannel, slots: Semaphore, browsingAt: Long = clockSeconds()) {
        val channel = listingChannel(target)
        val id = assignment(target)?.guideId ?: guideIds[channel.id]
        val covered = id?.let { index?.loadRow(it)?.covers(browsingAt) ?: titles?.let { snapshot ->
            withContext(Dispatchers.Default) {
                snapshot.programs(channel.id, id, clockSeconds()).any { browsingAt in it.start until it.end }
            }
        } }
        if (!providerEnabled || covered == true) return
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
        onReady: (Entry) -> Unit = {},
    ): Entry =
        checkNotNull(locks.get(channel.id)).withLock {
            val previous = cached(channel)
            val now = clockSeconds()
            if (!force && previous != null && previous.fresh(now)) return previous.also(onReady)
            if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) Log.d(GUIDE_LOG_TAG, "requesting schedule")
            val entry = try {
                Entry(provider.schedule(channel).withinGuide(guideDays, now), now)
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
