package org.siloserver.silo.tv.ui.screens.livetv

import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@Composable
internal fun playlistRefreshes(): PlaylistRefreshes =
    viewModel(viewModelStoreOwner = LocalActivity.current as ViewModelStoreOwner) { PlaylistRefreshes() }

internal enum class PlaylistUpdateStatus { Idle, Updating, Updated, Failed }

// Settings and Live TV have separate navigation entries. Share the work, never a
// player or an open guide descriptor. Each consumer owns its reader and its focus.
internal class PlaylistRefreshes(private val now: () -> Long = System::currentTimeMillis) : ViewModel() {
    private class Flight(val task: Deferred<Unit>, var readers: Int = 0)
    private class Update {
        var status by mutableStateOf(PlaylistUpdateStatus.Idle)
        var revision by mutableStateOf(0L)
        var problem by mutableStateOf<ProviderProblem?>(null)
        var retryAt = 0L
        var failures = 0
        var startupPending = false
        var flight: Flight? = null
    }

    private val visits = mutableSetOf<String>()
    private val updates = mutableMapOf<Pair<String, PlaylistUpdate>, Update>()
    private val xmlSlots = Semaphore(2)

    @Synchronized fun beginVisit(store: LiveTvStore, playlists: Collection<LivePlaylist> = emptyList()): Boolean {
        if (!visits.add(store.updateAccount)) return false
        // A trip to Settings or putting the TV to sleep can interrupt the
        // first check. Resume just the unfinished parts on the next visit.
        for (playlist in playlists) for (kind in PlaylistUpdate.entries) {
            update(store, playlist, kind).startupPending = true
        }
        return true
    }

    @Synchronized private fun update(store: LiveTvStore, playlist: LivePlaylist, kind: PlaylistUpdate) =
        updates.getOrPut(store.updateKey(playlist) to kind) { Update() }

    fun status(store: LiveTvStore, playlist: LivePlaylist, kind: PlaylistUpdate) = update(store, playlist, kind).status
    fun revision(store: LiveTvStore, playlist: LivePlaylist, kind: PlaylistUpdate) = update(store, playlist, kind).revision
    fun problem(store: LiveTvStore, playlist: LivePlaylist, kind: PlaylistUpdate) = update(store, playlist, kind).problem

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
        missingGuide: Boolean = false,
        initialGroups: List<LiveGroup>? = null,
    ) {
        if (!playlist.enabled) return
        val channelRevision = revision(store, playlist, PlaylistUpdate.Channels)
        val guideRevision = revision(store, playlist, PlaylistUpdate.Guide)
        val policy = store.updatePolicy(playlist)
        val times = store.fullUpdateTimes(playlist)
        val channels = times?.channelsMillis?.takeUnless { missingCatalog }
        val guide = times?.guideMillis?.takeUnless { missingGuide }
        suspend fun runDue(kind: PlaylistUpdate, last: Long?, revision: Long) {
            val state = update(store, playlist, kind)
            val starting = synchronized(this) { startup || state.startupPending }
            if (policy.due(kind, last, now(), starting)) {
                try {
                    request(store, playlist, directory, kind, provider, revision, initialGroups)
                } catch (_: IOException) {
                    // The failed update keeps its last successful data and timer.
                }
            }
            synchronized(this) { state.startupPending = false }
        }
        // If both are due, use the new mappings for this download. If the
        // channel call fails the EPG can still use the previous full catalog.
        runDue(PlaylistUpdate.Channels, channels, channelRevision)
        if (channels == null && status(store, playlist, PlaylistUpdate.Channels) != PlaylistUpdateStatus.Updated) return
        runDue(PlaylistUpdate.Guide, guide, guideRevision)
    }

    suspend fun refresh(
        store: LiveTvStore,
        playlist: LivePlaylist,
        directory: File,
        kind: PlaylistUpdate,
        provider: XtreamProvider = playlist.login.provider(),
    ) {
        if (!playlist.enabled) return
        request(store, playlist, directory, kind, provider)
    }

    private suspend fun request(
        store: LiveTvStore,
        playlist: LivePlaylist,
        directory: File,
        kind: PlaylistUpdate,
        provider: XtreamProvider,
        scheduledRevision: Long? = null,
        initialGroups: List<LiveGroup>? = null,
    ) {
        val state = update(store, playlist, kind)
        val flight = synchronized(this) {
            // A manual update may have finished while we were checking dates.
            if (scheduledRevision != null && (scheduledRevision != state.revision || now() < state.retryAt)) return
            val current = state.flight?.takeUnless { it.task.isCompleted || it.task.isCancelled }
            val running = current ?: Flight(viewModelScope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
                execute(store, playlist, state) {
                    when (kind) {
                        PlaylistUpdate.Channels -> loadChannels(store, playlist, provider, initialGroups)
                        PlaylistUpdate.Guide -> loadGuide(store, playlist, directory, provider)
                    }
                }
            }).also {
                state.flight = it
                state.status = PlaylistUpdateStatus.Updating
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
                    if (state.status == PlaylistUpdateStatus.Updating) state.status = PlaylistUpdateStatus.Idle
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
                state.failures = 0
                state.retryAt = 0L
                state.problem = null
                state.revision++
                state.status = PlaylistUpdateStatus.Updated
            }
        } catch (failure: IOException) {
            synchronized(this@PlaylistRefreshes) {
                job.ensureActive()
                state.retryAt = now() + minOf(3_600_000L, 60_000L shl state.failures)
                state.failures = minOf(6, state.failures + 1)
                state.problem = (failure as? ProviderFailure)?.problem ?: ProviderProblem.PROVIDER
                state.status = PlaylistUpdateStatus.Failed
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
    ) = coroutineScope {
        val groups = async { initialGroups ?: provider.groups() }
        val lineup = provider.guideLineup()
        if (lineup.channels.isEmpty()) throw ProviderFailure(ProviderProblem.PROVIDER)
        store.saveCatalog(playlist, PlaylistCatalog(groups.await(), lineup))
    }

    private suspend fun loadGuide(
        store: LiveTvStore,
        playlist: LivePlaylist,
        directory: File,
        provider: XtreamProvider,
    ) {
        var saved = store.cachedCatalog(playlist)
        if (saved == null) {
            // First manual EPG update immediately after adding the playlist.
            refresh(store, playlist, directory, PlaylistUpdate.Channels, provider)
            saved = store.cachedCatalog(playlist)
        }
        val lineup = saved?.lineup ?: throw LiveTvStorageFailure()
        if (lineup.guideIds.isEmpty()) throw IOException("No guide mappings")
        xmlSlots.withPermit {
            lineup.newIndex(directory).use { index ->
                val titles = provider.loadXmlGuide(index, clockSeconds())
                if (!store.saveGuide(playlist, index, titles)) throw LiveTvStorageFailure()
                if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) {
                    Log.d(GUIDE_LOG_TAG, "saved titles bytes=${titles.size} fullGuide=true")
                }
            }
        }
    }
}
