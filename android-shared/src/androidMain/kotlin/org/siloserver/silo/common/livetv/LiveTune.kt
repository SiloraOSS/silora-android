package org.siloserver.silo.common.livetv

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/**
 * The application thread owns one tune across preview, full screen and reconnects.
 * A promoted tile or prepared recording can transfer its open transport to the tune.
 * The host releases its decoder and rewind resources before the next tune can start.
 */
@UnstableApi
class LiveTune(
    private val scope: CoroutineScope,
    private val multiview: LiveMultiview<*>,
    private val releasePlayer: () -> Unit,
) : AutoCloseable {
    private val recovery = LiveRecovery(scope)
    private var pendingOpen: Job? = null
    private var closed = false
    var transport: PlaybackTransport? = null
        private set

    fun start(open: () -> Unit) {
        if (closed) return
        pendingOpen?.cancel()
        pendingOpen = multiview.startPrimary(scope, open)
    }

    // Time spent draining a previous tile cannot fill the startup buffer.
    suspend fun awaitOpen() {
        pendingOpen?.join()
    }

    fun attach(connection: PlaybackTransport) {
        if (closed) return connection.cancel()
        check(transport == null)
        transport = connection
    }

    fun disconnect() {
        val current = transport ?: return
        transport = null
        current.cancel()
    }

    fun playingChanged(playing: Boolean, nowMs: Long) {
        recovery.playingChanged(playing, nowMs)
    }

    fun canRetry(errorCode: Int): Boolean = transport?.retryableFailure ?: when (errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_TIMEOUT -> true
        else -> false
    }

    // The primary keeps its slot through retry backoff. Cancel secondaries and
    // the failing transport before scheduling a new open at the live edge.
    fun recover(
        temporary: Boolean,
        problem: MultiviewProblem?,
        nowMs: Long,
        releaseSource: (PlaybackTransport) -> Unit,
        reconnect: () -> Unit,
    ): Long? {
        val failed = transport ?: return null
        multiview.remove(problem)
        disconnect()
        releaseSource(failed)
        // A failed HLS loader gets one fallback to direct TS even for a
        // permanent manifest error. Only the current tune changes transport.
        val waitMs = if (temporary || failed is LiveHls) recovery.schedule(nowMs, reconnect) else null
        if (waitMs == null) multiview.close()
        return waitMs
    }

    override fun close() {
        if (closed) return
        closed = true
        pendingOpen?.cancel()
        recovery.cancel()
        disconnect()
        try {
            releasePlayer()
        } finally {
            multiview.releasePrimary()
        }
    }
}
