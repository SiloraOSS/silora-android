package org.siloserver.silo.tv.ui.screens.livetv

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.tv.data.preferences.LiveBufferSize
import org.siloserver.silo.tv.data.preferences.LivePlaybackBuffer

// Preparation and retries count toward the same deadline. Smart can start
// early if a burst fills the queue. Media3 still controls decoder readiness.
internal suspend fun LivePlaybackBuffer.awaitStart(tunedAtMs: Long, bufferedMs: () -> Long = { 0L }): Boolean {
    val remaining = tunedAtMs + seconds * 1_000L - SystemClock.elapsedRealtime()
    if (this == LivePlaybackBuffer.Smart) {
        return withTimeoutOrNull(remaining) {
            while (bufferedMs() < 16_000L) delay(100L)
            true
        } ?: false
    }
    if (remaining > 0) delay(remaining)
    return false
}

@UnstableApi
internal class LiveLoadControl(
    size: LiveBufferSize,
    budgetBytes: Int,
) : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    size.durationMs, DEFAULT_MIN_BUFFER_FOR_LOCAL_PLAYBACK_MS,
    size.durationMs, DEFAULT_MAX_BUFFER_FOR_LOCAL_PLAYBACK_MS,
    DEFAULT_BUFFER_FOR_PLAYBACK_MS, DEFAULT_BUFFER_FOR_PLAYBACK_FOR_LOCAL_PLAYBACK_MS,
    DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS, DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_FOR_LOCAL_PLAYBACK_MS,
    minOf(budgetBytes, DEFAULT_MUXED_BUFFER_SIZE),
    false, true, 0, false,
) {
    private var started = false

    // The timer controls the first start. Let Media3 report decoder readiness
    // immediately, then use its normal thresholds for local seeks and stalls.
    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (started || parameters.rebuffering) return super.shouldStartPlayback(parameters)
        started = true
        return true
    }
}
