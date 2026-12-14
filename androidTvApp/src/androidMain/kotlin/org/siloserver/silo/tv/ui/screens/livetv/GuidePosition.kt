package org.siloserver.silo.tv.ui.screens.livetv

import java.util.TimeZone

internal const val LIVE_SKIP_MS = 15_000L

/** Null starts at the beginning. A positive offset counts back from the archive's available end. */
internal data class ReplayRequest(val program: GuideProgram, val behindLiveMs: Long? = null)

internal data class GuideProgram(
    val start: Long,
    val end: Long,
    val title: String,
    val description: String,
    val archiveStart: String? = null,
    val hasArchive: Boolean = false,
) {
    // Some Xtream panels set has_archive only after the broadcast ends.
    fun canReplay(days: Int, now: Long): Boolean =
        days > 0 && archiveStart != null && start < now && start >= now - days * 86_400L &&
            (end > now || hasArchive)
}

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
    val channelKey: ChannelKey? = null,
    val topRow: Int = 0,
    val followNow: Boolean = true,
    val freeScroll: Boolean = false,
) {
    fun at(target: Long): GuidePosition {
        val first = when {
            target < window -> guideTick(target)
            target >= window + GUIDE_SPAN -> guideTick(target) - GUIDE_SPAN + GUIDE_TICK
            else -> window
        }
        return copy(time = target, window = first)
    }

    fun pinned(now: Long) = copy(time = now, window = guideTick(now), followNow = true, freeScroll = false)

    fun unpin(programs: List<GuideProgram>, now: Long): GuidePosition {
        val unlocked = copy(freeScroll = true, followNow = false)
        val previous = unlocked.step(programs, -1, now)
        if (previous != unlocked) return previous
        // An empty row can still be used to move to another channel in the past.
        val start = programs.firstOrNull { now in it.start until it.end }?.start ?: now
        return unlocked.at(start - GUIDE_TICK)
    }

    fun step(programs: List<GuideProgram>, direction: Int, now: Long): GuidePosition {
        val current = programs.firstOrNull { time >= it.start && time < it.end }
        val next = if (direction > 0) programs.firstOrNull { it.start > time }
        else programs.lastOrNull { it.start < (current?.start ?: time) && (freeScroll || it.end > now) }
        if (freeScroll) {
            if (direction > 0 && time < now && current == null && (next == null || next.start > now)) {
                return at(now)
            }
            return if (next == null) this else at(next.start)
        }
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
        channelKey = channels[index].key,
        topRow = topRow.coerceIn(index - visible + 1, index).coerceAtLeast(0),
    )
}
