package org.siloserver.silo.common.livetv

import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import kotlin.math.abs

private const val WINDOW_SAMPLES = 30
private const val RESTART_GAP_MS = 2_500L
private const val MAX_DELAY_MS = 90_000L

/** One live connection, sampled once a second while playing. */
class AdaptiveLiveBuffer(
    maximumMs: Int,
    target: AdaptiveBufferTarget = AdaptiveBufferTarget.Standard,
    private val slowdown: AdaptiveBufferSpeed = AdaptiveBufferSpeed.Default,
) {
    private data class BufferSample(val timeMs: Long, val positionMs: Long, val aheadMs: Long)

    private val ceilingMs = maximumMs - 3_000L
    private val targetMs = target.milliseconds
    private val recent = ArrayDeque<BufferSample>(WINDOW_SAMPLES)
    private var slowdownStart: BufferSample? = null
    private var slowdownTimeMs = 0L
    private var creditedMs = 0L
    private var pendingMs = 0L
    private var speedIgnored = false

    val speed: Float get() = if (slowdownStart == null) 1f else slowdown.multiplier
    val averageAheadMs: Long?
        get() = if (recent.size == WINDOW_SAMPLES) recent.sumOf { it.aheadMs } / WINDOW_SAMPLES else null

    fun takeDelayMs(): Long = pendingMs.also { pendingMs = 0L }

    // Pauses and local seeks have their own offsets in the live program clock.
    fun stop() {
        recent.clear()
        slowdownStart = null
        creditedMs = 0L
    }

    private var hlsWindow: Timeline.Window? = null

    fun observe(player: Player, canAdjust: Boolean, usingHls: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!canAdjust || !player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) return stop()
        // HLS currentPosition moves backwards when its playlist drops old segments.
        val offset = if (usingHls && !player.currentTimeline.isEmpty) {
            val window = hlsWindow ?: Timeline.Window().also { hlsWindow = it }
            player.currentTimeline.getWindow(player.currentMediaItemIndex, window).positionInFirstPeriodMs
        } else 0L
        sample(now, player.totalBufferedDuration, player.isLoading, player.currentPosition + offset)
    }

    internal fun sample(nowMs: Long, aheadMs: Long, loading: Boolean, positionMs: Long) {
        if (speedIgnored || !loading || aheadMs >= ceilingMs || atLimit()) return stop()

        val current = BufferSample(nowMs, positionMs, aheadMs)
        recent.lastOrNull()?.let { previous ->
            val elapsedMs = nowMs - previous.timeMs
            val playedMs = positionMs - previous.positionMs
            // A discontinuity or a suspended sampler invalidates both measurements.
            if (elapsedMs !in 1..2_500L || abs(playedMs - elapsedMs) > 300L) return stop()
            slowdownStart?.let { start ->
                slowdownTimeMs += elapsedMs
                measureDelay(start, current)
                if (speedIgnored || atLimit()) return stop()
            }
        }

        if (recent.size == WINDOW_SAMPLES) recent.removeFirst()
        recent.addLast(current)
        val mean = averageAheadMs ?: return
        // Leave the same gap below either target so small dips don't toggle playback speed.
        if (slowdownStart == null && mean < targetMs - RESTART_GAP_MS) {
            slowdownStart = current
        } else if (slowdownStart != null && mean >= targetMs) {
            slowdownStart = null
            creditedMs = 0L
        }
    }

    private fun expectedDelayMs(elapsedMs: Long) = elapsedMs * slowdown.slowdownPercent / 100

    private fun atLimit() = expectedDelayMs(slowdownTimeMs) >= MAX_DELAY_MS

    // An encoded audio path can keep playing at 1x despite a slowdown request.
    // Compare cumulative progress rather than adding noisy frame-to-frame deltas.
    private fun measureDelay(start: BufferSample, current: BufferSample) {
        val elapsedMs = current.timeMs - start.timeMs
        if (elapsedMs < 10_000L) return
        val expectedMs = expectedDelayMs(elapsedMs)
        val measuredMs = elapsedMs - (current.positionMs - start.positionMs)
        if (measuredMs < expectedMs / 2) {
            speedIgnored = true
            return
        }
        val confirmedMs = minOf(measuredMs, expectedMs)
        if (confirmedMs > creditedMs) {
            pendingMs += confirmedMs - creditedMs
            creditedMs = confirmedMs
        }
    }
}
