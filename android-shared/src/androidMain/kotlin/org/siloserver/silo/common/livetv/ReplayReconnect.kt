package org.siloserver.silo.common.livetv

private const val STABLE_PLAYBACK_MS = 5_000L
private const val RECOVERY_STEP_MS = 30_000L

// A damaged TS can move the player clock by minutes shortly before a decoder
// failure. Keep a program-relative checkpoint independent of diagnostic logging.
internal class ReplayCheckpoint(positionMs: Long, nowMs: Long) {
    var positionMs = positionMs
        private set
    private var previous = positionMs
    private var sampledAt = nowMs
    private var consistentMs = 0L

    fun reset(target: Long, nowMs: Long) {
        positionMs = target
        previous = target
        sampledAt = nowMs
        consistentMs = 0L
    }

    fun observe(position: Long, nowMs: Long) {
        // The sampler only runs during playback. Time spent paused or
        // buffering cannot justify a big forward jump on the next sample.
        val elapsed = (nowMs - sampledAt).coerceIn(0L, 2_000L)
        val advance = position - previous
        // A real discontinuity can settle on a new timeline. Only accept it
        // after sustained playback there, never just because READY fired.
        consistentMs = if (advance in 0..(elapsed + 1_000L)) {
            consistentMs + minOf(advance, elapsed)
        } else 0L
        if (position - positionMs in 0..(elapsed + 1_000L) || consistentMs >= STABLE_PLAYBACK_MS) {
            positionMs = position
        }
        previous = position
        sampledAt = nowMs
    }
}

// Only an explicit Reconnect arms this budget. Each attempt is relative to
// the same saved point, even if the decoder clock moves during preparation.
internal class ReplayReconnect(val failure: ReplayMediaFailure, private val origin: Long) {
    var targetMs = origin
        private set

    fun progressed(position: Long) = position >= targetMs + STABLE_PLAYBACK_MS

    fun next(reason: ReplayMediaFailure, program: GuideProgram, nowMs: Long): Long? {
        val next = targetMs + RECOVERY_STEP_MS
        if (reason != failure || next > origin + 2 * RECOVERY_STEP_MS ||
            next >= (program.end - program.start) * 1000 || program.nearLive(nowMs, next)
        ) return null
        targetMs = next
        return next
    }
}
