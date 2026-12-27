package org.siloserver.silo.common.livetv

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

enum class PlaylistUpdateStatus { Idle, Updating, Updated, Failed }

data class PlaylistUpdateReport(
    val status: PlaylistUpdateStatus = PlaylistUpdateStatus.Idle,
    val channels: Int = 0,
    val sources: Int = 0,
    val checked: Int = 0,
    val listings: Int = 0,
)

// Settings and Live TV have separate navigation entries. Share the work, never a
// player or an open guide descriptor. Each consumer owns its reader and its focus.
class PlaylistRefreshes(private val now: () -> Long = System::currentTimeMillis) : ViewModel() {
    // A TV coordinator can outlive a foreground session while DVR keeps
    // downloading. Keep the accounts visited by a session with its owner.
    class Session {
        private val accounts = mutableSetOf<String>()

        @Synchronized internal fun first(store: LiveTvStore) = accounts.add(store.updateAccount)
    }

    private class Flight(val task: Deferred<Unit>, var readers: Int = 0)
    private class Retry {
        var after = 0L
        private var failures = 0
        fun failed(now: Long) {
            after = now + minOf(3_600_000L, 60_000L shl failures)
            failures = minOf(6, failures + 1)
        }
    }

    private class Update {
        var report by mutableStateOf(PlaylistUpdateReport())
        var revision by mutableLongStateOf(0L)
        var failedSources by mutableStateOf(emptySet<String>())
        var problem by mutableStateOf<ProviderProblem?>(null)
        var sourcesRevision by mutableLongStateOf(0L)
        var retry = Retry()
        val retries = mutableMapOf<String, Retry>()
        var startupPending: Any? = null
        var flight: Flight? = null
    }

    private class Check(val state: Update) {
        val revision = state.revision
        val startup = state.startupPending
    }

    private val localSession = Session()
    private val updates = mutableMapOf<Pair<String, PlaylistUpdate>, Update>()
    private val xmlSlots = Semaphore(2)

    @Synchronized fun beginVisit(
        store: LiveTvStore,
        playlists: Collection<LivePlaylist> = emptyList(),
        session: Session = localSession,
    ): Boolean {
        if (!session.first(store)) return false
        // A trip to Settings or putting the TV to sleep can interrupt the
        // first check. Resume just the unfinished parts on the next visit.
        val trigger = Any()
        for (playlist in playlists) for (kind in PlaylistUpdate.entries) {
            update(store, playlist, kind).startupPending = trigger
        }
        return true
    }

    @Synchronized private fun update(store: LiveTvStore, playlist: LivePlaylist, kind: PlaylistUpdate) =
        updates.getOrPut(store.updateKey(playlist) to kind) { Update() }

    fun report(store: LiveTvStore, playlist: LivePlaylist, kind: PlaylistUpdate) = update(store, playlist, kind).report
    fun status(store: LiveTvStore, playlist: LivePlaylist, kind: PlaylistUpdate) = report(store, playlist, kind).status
    fun revision(store: LiveTvStore, playlist: LivePlaylist, kind: PlaylistUpdate) = update(store, playlist, kind).revision
    fun problem(store: LiveTvStore, playlist: LivePlaylist, kind: PlaylistUpdate) = update(store, playlist, kind).problem

    fun sourcesRevision(store: LiveTvStore, playlist: LivePlaylist) =
        update(store, playlist, PlaylistUpdate.Guide).sourcesRevision

    fun failedSources(store: LiveTvStore, playlist: LivePlaylist) =
        update(store, playlist, PlaylistUpdate.Guide).failedSources

    @Synchronized fun sourcesChanged(store: LiveTvStore, playlist: LivePlaylist) {
        val state = update(store, playlist, PlaylistUpdate.Guide)
        state.flight?.task?.cancel()
        state.flight = null
        state.sourcesRevision++
        state.retry = Retry()
        state.retries.clear()
        state.failedSources = emptySet()
        state.report = PlaylistUpdateReport()
        state.problem = null
        state.revision++
    }

    @Synchronized fun invalidate(store: LiveTvStore, playlist: LivePlaylist) {
        for (kind in PlaylistUpdate.entries) {
            updates.remove(store.updateKey(playlist) to kind)?.flight?.task?.cancel()
        }
    }

    // Called only by an active Live TV screen. File timestamps survive process
    // death. A legacy title snapshot is insufficient to run an independent EPG.
    suspend fun check(
        store: LiveTvStore,
        playlist: LivePlaylist,
        directory: File,
        provider: XtreamProvider,
        startup: Boolean,
        missingCatalog: Boolean = false,
        damagedSources: Set<String> = emptySet(),
        initialGroups: List<LiveGroup>? = null,
        sports: Boolean = false,
    ) {
        if (!playlist.enabled) return
        // Snapshot both before any suspension. A new session may begin while
        // channels are loading, before this check even reaches its guide step.
        val (channelCheck, guideCheck) = synchronized(this) {
            Check(update(store, playlist, PlaylistUpdate.Channels)) to
                Check(update(store, playlist, PlaylistUpdate.Guide))
        }
        val policy = store.updatePolicy(playlist)
        val times = store.fullUpdateTimes(playlist)
        val channels = times?.channelsMillis?.takeUnless { missingCatalog }
        suspend fun runDue(kind: PlaylistUpdate, last: Long?, check: Check) {
            val state = check.state
            val starting = startup || check.startup != null
            // A Sports Guide visit checks each enabled file against the
            // match window without consuming the normal startup trigger.
            if (sports && policy.hours(kind) == 0) return
            fun needsUpdate(saved: Long?): Boolean {
                val at = now()
                if (!sports) return policy.due(kind, saved, at, starting)
                return saved == null || at < saved || at - saved >= SPORTS_LISTING_SECONDS * 1_000L
            }
            val due = if (kind == PlaylistUpdate.Guide) {
                store.guideTimes(playlist, forUpdate = policy.guideHours != 0).filter { (source, time) ->
                    val retryAt = synchronized(this) { state.retries[source.id]?.after ?: 0L }
                    now() >= retryAt && needsUpdate(time?.takeUnless { source.id in damagedSources })
                }.keys
            } else null
            if (due?.isNotEmpty() ?: needsUpdate(last)) {
                try {
                    request(store, playlist, directory, kind, provider, check.revision, initialGroups, due)
                } catch (_: CancellationException) {
                    // Changing source priority can cancel a shared download
                    // without cancelling the resumed guide itself.
                    currentCoroutineContext().ensureActive()
                    return
                } catch (_: IOException) {
                    // The failed update keeps its last successful data and timer.
                }
            }
            if (!sports) synchronized(this) {
                if (state.startupPending === check.startup) state.startupPending = null
            }
        }
        // If both are due, use the new mappings for this download. If the
        // channel call fails the EPG can still use the previous full catalog.
        runDue(PlaylistUpdate.Channels, channels, channelCheck)
        if (channels == null && status(store, playlist, PlaylistUpdate.Channels) != PlaylistUpdateStatus.Updated) return
        runDue(PlaylistUpdate.Guide, null, guideCheck)
    }

    suspend fun refresh(
        store: LiveTvStore,
        playlist: LivePlaylist,
        directory: File,
        kind: PlaylistUpdate,
        provider: XtreamProvider,
    ) {
        if (!playlist.enabled) return
        request(store, playlist, directory, kind, provider)
    }

    // A TV series may need more guide coverage without an open Live TV screen.
    // Share any in-flight request, but never count this as a visit, use startup
    // settings, bootstrap a missing channel catalog or override an Off interval.
    suspend fun refreshDueGuide(
        store: LiveTvStore,
        playlist: LivePlaylist,
        directory: File,
        provider: XtreamProvider,
    ) {
        if (!playlist.enabled || !store.isCurrent(playlist)) return
        val kind = PlaylistUpdate.Guide
        val state = update(store, playlist, kind)
        val revision = state.revision
        val policy = store.updatePolicy(playlist)
        if (policy.guideHours == 0) return
        val due = store.guideTimes(playlist, forUpdate = true).filter { (source, time) ->
            val retryAt = synchronized(this) { state.retries[source.id]?.after ?: 0L }
            now() >= retryAt && policy.due(kind, time, now(), startup = false)
        }.keys
        if (due.isNotEmpty() && policy == store.updatePolicy(playlist)) {
            request(store, playlist, directory, kind, provider, revision, due = due, allowSetup = false)
        }
    }

    private suspend fun request(
        store: LiveTvStore,
        playlist: LivePlaylist,
        directory: File,
        kind: PlaylistUpdate,
        provider: XtreamProvider,
        scheduledRevision: Long? = null,
        initialGroups: List<LiveGroup>? = null,
        due: Set<EpgSource>? = null,
        allowSetup: Boolean = true,
    ) {
        val state = update(store, playlist, kind)
        val flight = synchronized(this) {
            // A manual update may have finished while we were checking dates.
            if (scheduledRevision != null && (scheduledRevision != state.revision || now() < state.retry.after)) return
            val current = state.flight?.takeUnless { it.task.isCompleted || it.task.isCancelled }
            val running = current ?: Flight(viewModelScope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
                execute(store, playlist, state) {
                    when (kind) {
                        PlaylistUpdate.Channels -> loadChannels(store, playlist, provider, initialGroups, state)
                        PlaylistUpdate.Guide -> loadGuide(store, playlist, directory, provider, state, due, allowSetup)
                    }
                }
            }).also {
                state.flight = it
                state.report = PlaylistUpdateReport(PlaylistUpdateStatus.Updating)
            }
            running.readers++
            running
        }
        try {
            flight.task.await()
        } finally {
            synchronized(this) {
                if (--flight.readers == 0 && state.flight === flight) {
                    state.flight = null
                    flight.task.cancel()
                    if (state.report.status == PlaylistUpdateStatus.Updating) state.report = PlaylistUpdateReport()
                }
            }
        }
    }

    private suspend fun execute(
        store: LiveTvStore, playlist: LivePlaylist, state: Update, block: suspend () -> Unit,
    ) = coroutineScope {
        val job = currentCoroutineContext().job
        val watcher = launch {
            store.awaitIdentityChange()
            job.cancel()
        }
        try {
            if (!store.isCurrent(playlist)) throw CancellationException("Playlist changed")
            block()
            synchronized(this@PlaylistRefreshes) {
                job.ensureActive()
                state.retry = Retry()
                state.problem = if (state.failedSources.isEmpty()) null else ProviderProblem.PROVIDER
                state.revision++
                state.report = state.report.copy(
                    status = if (state.problem == null) PlaylistUpdateStatus.Updated else PlaylistUpdateStatus.Failed
                )
            }
        } catch (failure: IOException) {
            synchronized(this@PlaylistRefreshes) {
                job.ensureActive()
                if (failure !is FeedFailure) state.retry.failed(now())
                state.problem = (failure as? ProviderFailure)?.problem ?: ProviderProblem.PROVIDER
                state.report = state.report.copy(status = PlaylistUpdateStatus.Failed)
            }
            throw failure
        } finally {
            watcher.cancel()
        }
    }

    private suspend fun loadChannels(
        store: LiveTvStore,
        playlist: LivePlaylist,
        provider: XtreamProvider,
        initialGroups: List<LiveGroup>?,
        state: Update,
    ) = coroutineScope {
        val groups = async {
            initialGroups ?: provider.playlistSetup { store.cacheSubscription(playlist, it) }.groups
        }
        val lineup = provider.guideLineup()
        if (lineup.channels.isEmpty()) throw ProviderFailure(ProviderProblem.PROVIDER)
        store.saveCatalog(playlist, PlaylistCatalog(groups.await(), lineup))
        synchronized(this@PlaylistRefreshes) {
            ensureActive()
            state.report = state.report.copy(channels = lineup.channels.size)
        }
    }

    private class FeedFailure : IOException("Guide source unavailable")

    private suspend fun loadGuide(
        store: LiveTvStore,
        playlist: LivePlaylist,
        directory: File,
        provider: XtreamProvider,
        state: Update,
        due: Set<EpgSource>?,
        allowSetup: Boolean,
    ) {
        val sources = store.epgSources(playlist).filter { it.enabled && (due == null || it in due) }
        if (sources.isEmpty()) return
        val policy = store.updatePolicy(playlist)
        val job = currentCoroutineContext().job
        synchronized(this) {
            job.ensureActive()
            state.report = state.report.copy(sources = sources.size)
        }
        var saved = store.cachedCatalog(playlist)
        if (!allowSetup && saved == null) throw LiveTvStorageFailure()
        if (saved == null) {
            // First manual EPG update immediately after adding the playlist.
            refresh(store, playlist, directory, PlaylistUpdate.Channels, provider)
            saved = store.cachedCatalog(playlist)
        }
        val lineup = saved?.lineup ?: throw LiveTvStorageFailure()
        if (lineup.guideIds.isEmpty()) throw IOException("No guide mappings")
        // The two XML slots are shared across all playlists. A stalled feed
        // need not block publication of its siblings. Never discard old files
        // on failure, and keep cancellation distinct from an invalid feed.
        val failures = coroutineScope {
            // Both parser threads contribute to this refresh. Sample the total so
            // a large feed never triggers a Compose update for every programme.
            val listings = AtomicInteger()
            val onListing: () -> Unit = { listings.incrementAndGet() }
            val progress = launch {
                while (true) {
                    delay(250)
                    synchronized(this@PlaylistRefreshes) {
                        ensureActive()
                        val total = listings.get()
                        if (total != state.report.listings) state.report = state.report.copy(listings = total)
                    }
                }
            }
            val downloads = sources.map { source ->
                async {
                    try {
                        xmlSlots.withPermit {
                            lineup.newIndex(directory, retainPast = !source.isProvider,
                                guideDays = policy.guideDays, pastDays = policy.pastDays).use { index ->
                                val now = clockSeconds()
                                val titles = if (source.isProvider) provider.loadXmlGuide(index, now, onListing)
                                    else provider.loadExternalGuide(source, index, now, onListing)
                                if (!store.saveGuide(playlist, index, titles, source)) throw LiveTvStorageFailure()
                                if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) {
                                    Log.d(GUIDE_LOG_TAG, "saved titles bytes=${titles.size} fullGuide=true")
                                }
                            }
                        }
                        synchronized(this@PlaylistRefreshes) {
                            ensureActive()
                            state.retries.remove(source.id)
                            state.failedSources = state.retries.keys.toSet()
                            state.report = state.report.copy(checked = state.report.checked + 1, listings = listings.get())
                            if (sources.size > 1) state.revision++
                        }
                        null
                    } catch (_: IOException) {
                        synchronized(this@PlaylistRefreshes) {
                            ensureActive()
                            state.retries.getOrPut(source.id) { Retry() }.failed(now())
                            state.failedSources = state.retries.keys.toSet()
                            state.report = state.report.copy(checked = state.report.checked + 1, listings = listings.get())
                        }
                        source.id
                    }
                }
            }
            try {
                downloads.mapNotNull { it.await() }
            } finally {
                progress.cancel()
            }
        }
        if (failures.isNotEmpty()) throw FeedFailure()
    }
}
