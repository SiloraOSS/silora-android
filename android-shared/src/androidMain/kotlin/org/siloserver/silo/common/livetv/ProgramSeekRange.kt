package org.siloserver.silo.common.livetv

enum class ProgramSeekSource { Local, Archive, Live }

// Program offsets stay fixed while the live edge and the retained window move.
// Only the tuned channel's listing may supply archiveStart and hasArchive.
data class ProgramSeekRange(
    val program: GuideProgram,
    val nowMs: Long,
    val oldestLocalMs: Long?,
    val archiveDays: Int,
    val latestLocalMs: Long = nowMs,
    val adaptiveDelayMs: Long = 0L,
) {
    val liveEdgeMs = nowMs - adaptiveDelayMs
    private val startMs = program.start * 1000L
    private val elapsed = liveEdgeMs - startMs
    private val extent = minOf(elapsed, (program.end - program.start) * 1000L - 1L)
    val airing = elapsed >= 0 && extent == elapsed
    private val local = oldestLocalMs?.let {
        maxOf(0L, it - startMs)..minOf(extent, latestLocalMs - startMs)
    }?.takeUnless { it.isEmpty() }
    private val archiveEnd = if (program.canOpenArchive(archiveDays, nowMs / 1000)) {
        // Provider availability still follows wall time, even while we slow down.
        minOf(extent, nowMs - startMs - LIVE_THRESHOLD_MS)
    } else -1L

    val last = if (airing) elapsed else maxOf(local?.last ?: -1L, archiveEnd, 0L)
    val first = if (archiveEnd >= 0L) 0L else local?.first ?: last
    val canSeek = last > first

    // Go live can jump past the last indexed packet. Only include actual footage
    // and preserve any gap between the provider's archive and the local buffer.
    val seekableRanges: List<LongRange>
        get() = when {
            archiveEnd < 0L -> listOfNotNull(local)
            local == null -> listOf(0L..archiveEnd)
            local.first > archiveEnd + 1L -> listOf(0L..archiveEnd, local)
            else -> listOf(0L..maxOf(archiveEnd, local.last))
        }

    // The marker and the return seek measure manual delay from the same buffered edge.
    fun markerOffset(behindMs: Long): Long = constrain(elapsed - behindMs, forward = true)

    fun behindLiveMs(offsetMs: Long): Long = elapsed - offsetMs

    fun source(offsetMs: Long): ProgramSeekSource? = when {
        offsetMs !in 0L..last -> null
        airing && offsetMs == last -> ProgramSeekSource.Live
        local != null && offsetMs in local -> ProgramSeekSource.Local
        offsetMs <= archiveEnd -> ProgramSeekSource.Archive
        else -> null
    }

    // A fresh tune may have less history than the provider's first-minute guard.
    // Jump across that gap in the direction of travel, never into missing footage.
    fun constrain(offsetMs: Long, forward: Boolean): Long {
        val bounded = offsetMs.coerceIn(first, last)
        if (source(bounded) != null) return bounded
        return if (forward) local?.first?.takeIf { it > bounded } ?: last
        else maxOf(first, archiveEnd, local?.last?.takeIf { it < bounded } ?: -1L)
    }
}

fun GuideProgram.adjacent(programs: List<GuideProgram>, forward: Boolean): GuideProgram? {
    // Guide end times can differ from the provider's inclusive stop by a second.
    val index = programs.indexOfFirst { it.start == start }
    if (index < 0) return null
    val current = programs[index]
    val other = programs.getOrNull(index + if (forward) 1 else -1) ?: return null
    val gap = if (forward) other.start - current.end else current.start - other.end
    return other.takeIf { gap in 0L..1L }
}
