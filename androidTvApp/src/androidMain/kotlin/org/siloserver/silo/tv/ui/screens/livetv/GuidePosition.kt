package org.siloserver.silo.tv.ui.screens.livetv

import java.util.TimeZone

internal data class GuideProgram(val start: Long, val end: Long, val title: String, val description: String)

internal fun normalizedPrograms(programs: List<GuideProgram>): List<GuideProgram> {
    val sorted = programs.distinctBy { it.start }.sortedBy { it.start }
    return sorted.mapIndexed { index, program ->
        val next = sorted.getOrNull(index + 1)
        if (next != null && program.end > next.start) program.copy(end = next.start) else program
    }
}

internal const val GUIDE_TICK = 30 * 60L
internal const val GUIDE_SPAN = 4 * GUIDE_TICK

internal fun guideTick(time: Long): Long {
    val offset = TimeZone.getDefault().getOffset(time * 1000L) / 1000L
    return time - Math.floorMod(time + offset, GUIDE_TICK)
}

/** The guide owns this cursor even while another channel is playing. Times are Unix seconds. */
internal data class GuidePosition(
    val time: Long,
    val window: Long = guideTick(time),
    val channelId: Long? = null,
    val topRow: Int = 0,
    val followNow: Boolean = true,
) {
    fun at(target: Long): GuidePosition {
        val first = when {
            target < window -> guideTick(target)
            target >= window + GUIDE_SPAN -> guideTick(target) - GUIDE_SPAN + GUIDE_TICK
            else -> window
        }
        return copy(time = target, window = first)
    }

    fun step(programs: List<GuideProgram>, direction: Int, now: Long): GuidePosition {
        val current = programs.firstOrNull { time >= it.start && time < it.end }
        val next = if (direction > 0) programs.firstOrNull { it.start > time }
        else programs.lastOrNull { it.start < (current?.start ?: time) && it.end > now }
        if (next == null) {
            // A future listing can follow a gap at Now. Return to that gap before opening categories.
            if (direction < 0 && time > now && (current == null || current.start > now)) {
                return at(now).copy(followNow = true)
            }
            return this
        }
        return at(maxOf(next.start, now)).copy(followNow = next.start <= now)
    }

    fun row(index: Int, channels: List<LiveChannel>, visible: Int): GuidePosition = copy(
        channelId = channels[index].id,
        topRow = topRow.coerceIn(index - visible + 1, index).coerceAtLeast(0),
    )
}
