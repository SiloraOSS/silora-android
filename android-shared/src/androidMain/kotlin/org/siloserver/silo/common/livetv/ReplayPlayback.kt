package org.siloserver.silo.common.livetv

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

// Xtream addresses recordings by provider-local minute. The player counts from
// that minute, but controls, recovery and program boundaries count from the EPG start.
class ReplayWindow private constructor(val startMs: Long, private val panelStart: String?) {
    constructor() : this(0L, null)

    // The extractor runs on the loader thread. It can estimate the first
    // snapshot's length, but only the end of input establishes a final duration.
    @Volatile private var snapshotMs = 0L

    fun snapshotDuration(durationUs: Long) {
        snapshotMs = durationUs / 1000
    }

    fun position(localMs: Long) = startMs + localMs
    fun duration(localMs: Long, bufferedMs: Long = 0L): Long = when {
        localMs > 0 -> position(localMs)
        snapshotMs > 0 -> position(maxOf(snapshotMs, bufferedMs))
        else -> localMs
    }
    fun local(positionMs: Long) = (positionMs - startMs).coerceAtLeast(0L)

    fun contains(target: Long, current: Long, buffered: Long, history: Long): Boolean =
        target >= startMs && target >= current - history && target <= maxOf(current, buffered)

    // Only the HTTP request is shortened. Keep the original show for the OSD
    // and schedule lookup. A fresh request can include newly published minutes.
    fun recording(program: GuideProgram, now: Long): GuideProgram = program.copy(
        start = program.start + startMs / 1000,
        end = minOf(program.end, now + 5 * 60),
        archiveStart = panelStart ?: program.archiveStart,
    )

    companion object {
        private val panelClock = DateTimeFormatter.ofPattern("uuuu-MM-dd:HH-mm", Locale.ROOT)

        fun forTarget(program: GuideProgram, target: Long, now: Long): ReplayWindow {
            val aired = (minOf(now, program.end) - program.start).coerceAtLeast(0L) * 1000
            // A request inside the minute being recorded may have no data yet.
            val latest = minOf(aired - 1, (now - program.start) * 1000 - LIVE_THRESHOLD_MS)
            val minute = minOf(target, latest).coerceAtLeast(0L) / 60_000
            val archiveStart = program.archiveStart
            if (minute == 0L || archiveStart == null) return ReplayWindow()
            return try {
                val time = LocalDateTime.parse(archiveStart, panelClock).plusMinutes(minute)
                ReplayWindow(minute * 60_000, time.format(panelClock))
            } catch (_: java.time.DateTimeException) {
                ReplayWindow()
            }
        }
    }
}

// A growing recording can end at the point where the provider opened it.
internal class ReplayRecovery {
    var attempts = 0
        private set
    private var lastPositionMs = 0L

    // Allow for a nearby keyframe and the first frames playing after the seek.
    fun missedTarget(targetMs: Long, positionMs: Long, elapsedMs: Long): Boolean =
        positionMs < targetMs - 5_000L || positionMs > targetMs + elapsedMs + 5_000L

    fun retryDelayMs(positionMs: Long): Long? {
        if (positionMs >= lastPositionMs + 5_000L) attempts = 0
        lastPositionMs = positionMs
        if (attempts >= 5) return null
        val delayMs = 250L shl attempts
        attempts++
        return delayMs
    }
}

// A playing viewer joins live when the next recording is still in its first minute.
// For a paused viewer, wait until the panel can serve it and preserve the skip offset.
suspend fun GuideProgram.awaitContinuation(
    offsetMs: Long,
    nowMs: () -> Long = System::currentTimeMillis,
    playing: () -> Boolean,
): ReplayRequest? {
    val untilReady = start * 1000 + LIVE_THRESHOLD_MS - nowMs()
    if (untilReady > 0) {
        if (playing()) return null
        delay(untilReady)
    }
    return continueAt(offsetMs, nowMs() / 1000L, paused = !playing())
}
