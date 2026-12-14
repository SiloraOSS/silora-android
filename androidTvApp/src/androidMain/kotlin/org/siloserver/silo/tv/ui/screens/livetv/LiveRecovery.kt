package org.siloserver.silo.tv.ui.screens.livetv

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.IOException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Only the player can reopen at the live edge. A loader retry at the old byte
// offset can silently start a second retry loop or replay unrelated data.
@UnstableApi
internal object LiveLoadErrors : DefaultLoadErrorHandlingPolicy(0) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long = C.TIME_UNSET
}

// Classify at the transport boundary. Never pass a provider exception, response
// body or request address through to the player, including via local timeshift.
@UnstableApi
internal fun IOException.canRetryLive(): Boolean {
    for (cause in generateSequence<Throwable>(this) { it.cause }) {
        when (cause) {
            is HttpDataSource.InvalidResponseCodeException -> return when (cause.responseCode) {
                408, 425, 429 -> true
                501, 505 -> false
                else -> cause.responseCode in 500..599
            }
            is SSLPeerUnverifiedException, is SSLHandshakeException,
            is HttpDataSource.CleartextNotPermittedException, is HttpDataSource.InvalidContentTypeException -> return false
        }
    }
    return true
}

// Owned by one live tune on the player application thread. Briefly reaching
// READY or playing a short error clip must not replenish the retry budget.
internal class LiveRecovery(private val scope: CoroutineScope) {
    private var playingSince: Long? = null
    private var attempts = 0
    private var pending: Job? = null

    fun playingChanged(playing: Boolean, nowMs: Long) {
        val since = playingSince
        if (since != null && nowMs - since >= 30_000L) attempts = 0
        playingSince = if (playing) nowMs else null
    }

    fun schedule(nowMs: Long, reopen: () -> Unit): Long? {
        playingChanged(false, nowMs)
        pending?.cancel()
        if (attempts >= 5) return null
        val waitMs = 500L shl attempts++
        pending = scope.launch {
            delay(waitMs)
            pending = null
            reopen()
        }
        return waitMs
    }

    fun cancel() {
        pending?.cancel()
        pending = null
    }
}
