package org.siloserver.silo.tv.dvr

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.core.Koin
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistRefreshes

internal class DvrRuntime(val context: Application, koin: Koin) {
    // A TV can forbid recording regardless of which account or profile is selected.
    // Keep this opt-in out of profile libraries and playlist backup/restore.
    private val preferences = context.getSharedPreferences("tv-dvr", Context.MODE_PRIVATE)
    private val enabled = MutableStateFlow(preferences.getBoolean("enabled", false))
    val recordingsEnabled = enabled.asStateFlow()
    val hasDatabase get() = context.noBackupFilesDir.resolve("tv-dvr.db").exists()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val repository = DvrRepository(context)
    val storage = DvrStorage(context)
    val alarms = DvrAlarms(context)
    val sessions = DvrSessions(koin, context, repository)
    val connections = DvrConnections()
    val refreshes by lazy { PlaylistRefreshes() }
    private val dispatch = Mutex()
    // Access only under dispatch. Release recording reservations after the last socket has closed.
    val jobs = mutableMapOf<String, DvrJob>()
    // Committed Record now tickets awaiting their one service callback. The
    // connection check stays in memory and never goes in the intent or DB.
    val starting = mutableMapOf<DvrTicket, DvrConnections.StartCheck?>()
    private val grants = Mutex()
    private val picked = mutableSetOf<String>()
    private val guideUpdates = Mutex()
    @Volatile private var guideJob: Job? = null

    suspend fun <T> serialize(block: DvrRuntime.() -> T): T = withContext(Dispatchers.IO) {
        dispatch.withLock { block() }
    }

    fun launch(block: suspend DvrRuntime.() -> Unit) = scope.launch {
        try {
            block()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            // The exception text can contain a provider address or a private folder.
            android.util.Log.w("SiloraDvr", "DVR unavailable: ${error.javaClass.simpleName}")
        }
    }

    suspend fun attach(store: LiveTvStore): DvrOwner? = sessions.attach(store)

    // Called under dispatch, the same lock used to accept alarms and claim writers.
    fun applyRecordingPreference(value: Boolean): DvrIssue {
        if (value == enabled.value) return DvrIssue.None
        // Missing means off with cleanup pending, including upgrades. Persist that
        // first so even process death in the middle of Stop cannot revive a job.
        val edit = preferences.edit()
        if (value) edit.putBoolean("enabled", true) else edit.remove("enabled")
        if (!edit.commit()) return DvrIssue.Storage
        enabled.value = value
        if (value) launch { restore() } else pauseRecordings()
        return DvrIssue.None
    }

    private fun pauseRecordings() {
        guideJob?.cancel()
        jobs.values.forEach { it.cancel(DvrIssue.None) }
        starting.clear()
        finishHandoffs()
        scope.launch(Dispatchers.Main.immediate) { connections.clearWarnings() }
        // A platform cancellation failure must not skip the other cleanup or
        // leave an active writer eligible for recovery. Retry on the next boot.
        val alarm = runCatching { check(alarms.arm(null)) }
        val work = runCatching { DvrGuideWork.cancelAll(context) }
        if (hasDatabase) for (owner in repository.owners()) {
            repository.change(owner) { it.pauseRecordings() }
        }
        alarm.getOrThrow()
        work.getOrThrow()
        preferences.edit { putBoolean("enabled", false) }
    }

    fun profileSelected() {
        if (!enabled.value || !sessions.enabled) return
        val generation = sessions.generation
        launch {
            if (enabled.value && hasDatabase) sessions.selected(generation)
        }
    }

    // A USB provider can take seconds to open or sync a probe. Grant operations
    // must never hold the lock used by alarms, stop requests or sign-out.
    suspend fun <T> withGrants(block: DvrRuntime.() -> T): T = withContext(Dispatchers.IO) {
        grants.withLock { block() }
    }

    fun pick(tree: android.net.Uri): DvrIssue {
        val result = storage.persist(tree)
        if (result == DvrIssue.None) picked.add(tree.toString())
        return result
    }

    fun retains(tree: String) = tree in picked || tree in repository.retainedTrees()

    fun release(tree: String? = null) {
        if (tree != null) picked.remove(tree)
        storage.releaseUnused(repository.retainedTrees() + picked + listOfNotNull(sessions.rewindFolder))
    }

    fun guide(store: LiveTvStore) = DvrGuide(store, context.cacheDir, refreshes)

    /** Internal schedule snapshots for account-wide guide updates and
     * conflict checks. The viewer still observes only their own library. */
    suspend fun recordingLibraries(): Map<DvrOwner, DvrLibrary> = withContext(Dispatchers.IO) {
        if (!enabled.value || !hasDatabase) return@withContext emptyMap()
        sessions.forDispatch(repository.owners()).filter(sessions::canRecord).associateWith(repository::read)
    }

    suspend fun otherLibraries(owner: DvrOwner) = (recordingLibraries() - owner).values

    suspend fun reconcileGuide(owner: DvrOwner, refresh: Boolean, passive: Boolean = false) = guideUpdates.withLock {
        if (!enabled.value) return@withLock
        coroutineScope {
            guideJob = coroutineContext[Job]
            try {
                if (enabled.value) updateGuide(owner, refresh, passive)
            } finally {
                guideJob = null
            }
        }
    }

    private suspend fun updateGuide(owner: DvrOwner, refresh: Boolean, passive: Boolean) {
        val library = repository.read(owner)
        val store = sessions.openForRecording(owner) ?: return
        val now = dvrNow()
        if (library.rules.none { !it.suspended } && library.airings.none { it.canArm }) {
            if (library.settings.destination != null) DvrGuideWork.cancel(context, owner)
            return
        }
        val snapshot = guide(store).load(library, now, refresh)
        serialize {
            if (!enabled.value || !store.identityCurrent || !sessions.canRecord(owner)) return@serialize
            val result = repository.change(owner) { current ->
                snapshot.apply(current, now)
            }
            reschedule()
            val rolling = if (result.rules.any { !it.series && !it.suspended }) now + 86_400 else null
            val next = listOfNotNull(rolling, snapshot.nextCheck).minOrNull()
            if (next == null) DvrGuideWork.cancel(context, owner) else DvrGuideWork.schedule(context, owner, next, keepExisting = passive)
        }
    }

    fun start() {
        launch {
            if (hasDatabase) {
                // An upgrade may still have alarms or guide work from before opt-in.
                if (enabled.value) restore() else serialize {
                    if (!enabled.value && !preferences.contains("enabled")) pauseRecordings()
                }
                // Process loss can skip disposal of an unsaved picker choice.
                withGrants { release() }
            }
        }
        launch {
            sessions.watch {
                try {
                    verifyOwners()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    // A failed checkpoint must not disable future sign-out checks.
                    android.util.Log.w("SiloraDvr", "Identity update failed: ${error.javaClass.simpleName}")
                }
            }
        }
    }

    companion object {
        @Volatile private var instance: DvrRuntime? = null
        val current: DvrRuntime? get() = instance
        fun initialize(context: Application, koin: Koin) {
            val runtime = DvrRuntime(context, koin)
            instance = runtime
            runtime.start()
        }
    }
}
