package org.siloserver.silo.common.livetv

const val LIVE_REWIND_STEP_MS = 15_000L
const val LIVE_THRESHOLD_MS = 60_000L
private const val LIVE_REWIND_MS = LIVE_THRESHOLD_MS + LIVE_REWIND_STEP_MS

// Crossing from a short local delay into catch-up must clear the archive guard
// without adding another full 75 seconds to the viewer's existing delay.
fun archiveRewindStep(delayMs: Long, fromTimeshift: Boolean): Long = when {
    delayMs >= LIVE_THRESHOLD_MS -> LIVE_REWIND_STEP_MS
    fromTimeshift -> LIVE_REWIND_MS - delayMs
    else -> LIVE_REWIND_MS
}

/** Every position is relative to the scheduled start, including rewinds from live. */
data class ReplayRequest(
    val program: GuideProgram,
    val positionMs: Long = 0L,
    val paused: Boolean = false,
) {
    fun step(deltaMs: Long) = copy(positionMs = (positionMs + deltaMs).coerceAtLeast(0L))

    // Skips use the program clock. A transport stream's estimated duration
    // can be shorter than the video, especially after a minute-based seek.
    fun nextProgramOffsetMs(nowMs: Long): Long? {
        if (nowMs < program.end * 1000) return null
        return (positionMs - (program.end - program.start) * 1000).takeIf { it >= 0L }
    }

    // Only a playing, growing archive that ran out of video can automatically go live.
    fun ranIntoLive(nowMs: Long, playedMs: Long, playing: Boolean): Boolean =
        playing && playedMs > 0L && nowMs < program.end * 1000 && program.nearLive(nowMs, playedMs)

    // A provider may close an in-progress archive at the point where it was
    // opened. Allow for partial minutes at the end of a completed TS recording.
    fun endedEarly(openedAt: Long, now: Long, playedMs: Long): Boolean =
        program.end > now ||
            (program.end > openedAt && playedMs + 60_000 < (program.end - program.start) * 1000)

    // Some TS streams fail on the last read instead of signaling end of input.
    // Require the scheduled end, allowing for the final fraction of a second.
    fun reachedEnd(now: Long, playedMs: Long): Boolean =
        now >= program.end && playedMs > 0 && playedMs + 999 >= (program.end - program.start) * 1000
}
