package org.siloserver.silo.tv.dvr

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.core.Koin
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistRefreshes

internal class DvrRuntime private constructor(val context: Application, koin: Koin) {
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

    fun profileSelected() {
        if (!sessions.enabled) return
        val generation = sessions.generation
        launch {
            if (context.noBackupFilesDir.resolve("tv-dvr.db").exists()) sessions.selected(generation)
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
        if (!context.noBackupFilesDir.resolve("tv-dvr.db").exists()) return@withContext emptyMap()
        sessions.forDispatch(repository.owners()).filter(sessions::canRecord).associateWith(repository::read)
    }

    suspend fun otherLibraries(owner: DvrOwner) = (recordingLibraries() - owner).values

    suspend fun reconcileGuide(owner: DvrOwner, refresh: Boolean, passive: Boolean = false) = guideUpdates.withLock {
        val library = repository.read(owner)
        val store = sessions.openForRecording(owner) ?: return@withLock
        val now = dvrNow()
        if (library.rules.none { !it.suspended } && library.airings.none { it.canArm }) {
            if (library.settings.destination != null) DvrGuideWork.cancel(context, owner)
            return@withLock
        }
        val snapshot = guide(store).load(library, now, refresh)
        serialize {
            if (!store.identityCurrent || !sessions.canRecord(owner)) return@serialize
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
            if (context.noBackupFilesDir.resolve("tv-dvr.db").exists()) {
                restore()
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
