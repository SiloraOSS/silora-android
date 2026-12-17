package org.siloserver.silo.tv.ui.screens.livetv

import java.util.TimeZone
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel

internal const val LIVE_REWIND_STEP_MS = 15_000L
internal const val LIVE_THRESHOLD_MS = 60_000L
internal const val LIVE_REWIND_MS = LIVE_THRESHOLD_MS + LIVE_REWIND_STEP_MS
internal const val SKIP_DELAY_MS = 350L

// Crossing from a short local delay into catch-up must clear the archive guard
// without adding another full 75 seconds to the viewer's existing delay.
internal fun archiveRewindStep(delayMs: Long, fromTimeshift: Boolean): Long = when {
    delayMs >= LIVE_THRESHOLD_MS -> LIVE_REWIND_STEP_MS
    fromTimeshift -> LIVE_REWIND_MS - delayMs
    else -> LIVE_REWIND_MS
}

/** Every position is relative to the scheduled start, including rewinds from live. */
internal data class ReplayRequest(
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

internal data class GuideProgram(
    val start: Long,
    val end: Long,
    val title: String,
    val description: String,
    val archiveStart: String? = null,
    val hasArchive: Boolean = false,
    val genre: GuideGenre? = null,
) {
    // Some Xtream panels set has_archive only after the broadcast ends.
    fun canReplay(days: Int, now: Long): Boolean =
        days > 0 && archiveStart != null && start < now && start >= now - days * 86_400L &&
            (end > now || hasArchive)

    fun nearLive(nowMs: Long, positionMs: Long): Boolean =
        nowMs - start * 1000 - positionMs <= LIVE_THRESHOLD_MS

    fun canOpenArchive(days: Int, now: Long): Boolean =
        (now - start) * 1000 >= LIVE_THRESHOLD_MS && canReplay(days, now)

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
        if (channels.getOrNull(channelIndex)?.key == channelKey) return channelIndex
        return channels.indexOfFirst { it.key == channelKey }.takeIf { it >= 0 }
            ?: channelIndex.coerceIn(channels.indices)
    }

    fun row(index: Int, channels: List<LiveChannel>) = copy(channelKey = channels[index].key, channelIndex = index)
}

// Keep two channels above focus until the final page is full. Looping affects
// which channel the remote selects, never the order of rows on a page.
internal fun firstGuideRow(index: Int, count: Int, visible: Int): Int =
    (index - minOf(2, visible - 1)).coerceIn(0, (count - visible).coerceAtLeast(0))
