package org.siloserver.silo.tv.ui.screens.livetv

import java.util.TimeZone
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.TV_GUIDE_SPAN

internal const val GUIDE_TICK = 30 * 60L
internal const val GUIDE_SPAN = TV_GUIDE_SPAN

internal fun guideTick(time: Long): Long {
    val offset = TimeZone.getDefault().getOffset(time * 1000L) / 1000L
    return time - Math.floorMod(time + offset, GUIDE_TICK)
}

/** The guide owns this cursor even while another channel is playing. Times are Unix seconds. */
internal data class GuidePosition(
    val time: Long,
    val window: Long = guideTick(time),
    val channelKey: ChannelKey? = null,
    val channelIndex: Int = 0,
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

    // The restored channel can be available before its full, ordered lineup.
    fun restoreLiveChannel(key: ChannelKey) = copy(channelKey = key, channelIndex = 0)

    fun indexIn(channels: List<LiveChannel>): Int {
        if (channelKey == null || channels.getOrNull(channelIndex)?.key == channelKey) return channelIndex
        return channels.indexOfFirst { it.key == channelKey }.takeIf { it >= 0 }
            ?: channelIndex.coerceIn(channels.indices)
    }

    fun row(index: Int, channels: List<LiveChannel>) = copy(channelKey = channels[index].key, channelIndex = index)
}

// Keep two channels above focus until the final page is full. Looping affects
// which channel the remote selects, never the order of rows on a page.
internal fun firstGuideRow(index: Int, count: Int, visible: Int): Int =
    (index - minOf(2, visible - 1)).coerceIn(0, (count - visible).coerceAtLeast(0))
