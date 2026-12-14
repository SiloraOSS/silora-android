package org.siloserver.silo.tv.ui.screens.livetv

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator
import kotlinx.coroutines.delay
import org.siloserver.silo.tv.data.preferences.LiveBufferSize
import org.siloserver.silo.tv.data.preferences.LivePlaybackBuffer

// Preparation counts toward the selected wait. Keep loading even when the
// decoder is ready, but leave playWhenReady off until this timer expires.
internal suspend fun LivePlaybackBuffer.awaitStart(tunedAtMs: Long) {
    val remaining = tunedAtMs + seconds * 1_000L - SystemClock.elapsedRealtime()
    if (remaining > 0) delay(remaining)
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
