package org.siloserver.silo.common.livetv

/** Schedule times are Unix seconds. Playback offsets are milliseconds from [start]. */
data class GuideProgram(
    val start: Long,
    val end: Long,
    val title: String,
    val description: String,
    val archiveStart: String? = null,
    val hasArchive: Boolean = false,
    val genre: GuideGenre? = null,
) {
    private fun withinArchiveWindow(days: Int, now: Long): Boolean =
        days > 0 && archiveStart != null && start < now && start >= now - days * 86_400L

    // A viewer can request a recording before the panel sets has_archive.
    // The provider's own schedule supplies the start used in the timeshift URL.
    fun canRequestArchive(days: Int, now: Long): Boolean =
        withinArchiveWindow(days, now) && (now - start) * 1000 >= LIVE_THRESHOLD_MS

    fun canReplay(days: Int, now: Long): Boolean =
        withinArchiveWindow(days, now) && (end > now || hasArchive)

    fun nearLive(nowMs: Long, positionMs: Long): Boolean =
        nowMs - start * 1000 - positionMs <= LIVE_THRESHOLD_MS

    fun canOpenArchive(days: Int, now: Long): Boolean =
        canRequestArchive(days, now) && (end > now || hasArchive)

    // A new show may have started since the requested instant. Only cross
    // into an adjacent, authorized recording on the same tuned channel.
    fun rewindLive(
        programs: List<GuideProgram>,
        days: Int,
        nowMs: Long,
        delayMs: Long,
        paused: Boolean,
        fromTimeshift: Boolean = false,
    ): ReplayRequest? {
        val now = nowMs / 1000
        if (!canReplay(days, now)) return null
        val step = archiveRewindStep(delayMs, fromTimeshift)
        val target = nowMs - delayMs - step
        val previous = if (target >= start * 1000) null else programs.lastOrNull { it.start < start }
        val show = previous?.takeIf {
            start - it.end in 0L..1L && it.canOpenArchive(days, now) && target >= it.start * 1000
        } ?: takeIf { canOpenArchive(days, now) } ?: return null
        return show.continueAt(target - show.start * 1000, now, paused)
    }

    fun nextReplay(programs: List<GuideProgram>, days: Int, now: Long): GuideProgram? {
        // The guide can supply XMLTV end times. Use the provider's boundary when available.
        val boundary = programs.firstOrNull { it.start == start }?.end ?: end
        val next = programs.firstOrNull { it.start > start } ?: return null
        // Some panels use an inclusive stop time. Never jump over a gap or an unavailable show.
        return next.takeIf { it.start - boundary in 0L..1L && it.canReplay(days, now) }
    }

    fun continueAt(offsetMs: Long, now: Long, paused: Boolean) =
        ReplayRequest(this, positionMs = offsetMs.coerceIn(0L, seekLimit(Long.MAX_VALUE, now)), paused = paused)
}

// The track always represents the whole show, even when only part of it is recorded.
fun GuideProgram.progressAt(positionMs: Long): Float =
    (positionMs.toFloat() / ((end - start).coerceAtLeast(1L) * 1000L)).coerceIn(0f, 1f)

fun GuideProgram.recordedMs(durationMs: Long, now: Long): Long {
    if (durationMs <= 0L || now <= start) return 0L
    return minOf(durationMs, (minOf(end, now) - start) * 1000L)
}

// A new range read can deliver frames beyond the original TS duration.
// The playhead proves those frames are available. Never seek into future airtime.
fun GuideProgram.seekLimit(durationMs: Long, now: Long, positionMs: Long = 0L): Long {
    if (durationMs <= 0L) return 0L
    val extent = maxOf(durationMs, positionMs + 1)
    return (recordedMs(extent, now) - 1).coerceAtLeast(0L)
}
