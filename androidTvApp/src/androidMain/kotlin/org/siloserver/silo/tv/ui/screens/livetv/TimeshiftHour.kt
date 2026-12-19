package org.siloserver.silo.tv.ui.screens.livetv

import java.util.TimeZone
import org.siloserver.silo.common.livetv.GuideListings
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.ProgramSeekRange
import org.siloserver.silo.common.livetv.ProgramSeekSource

private const val HOUR_SECONDS = 3600L

// A clock span for the TV seekbar only. Never put it in the guide, look up an
// archive for it or use it to enable Start from beginning.
private fun hourStartingAt(start: Long) = GuideProgram(start, start + HOUR_SECONDS, "", "")

internal fun GuideListings.timeshiftHour(
    playhead: Long,
    broadcasts: List<GuideProgram>,
    programRange: (GuideProgram) -> ProgramSeekRange,
): ProgramSeekRange? {
    // Don't fill a gap in a real schedule or mistake a pending lookup for an empty one.
    if (api == null || programs.isNotEmpty() || broadcasts.isNotEmpty()) return null
    val offset = TimeZone.getDefault().getOffset(playhead * 1000L) / 1000L
    val start = playhead - Math.floorMod(playhead + offset, HOUR_SECONDS)
    val range = programRange(hourStartingAt(start))
    val oldest = range.oldestLocalMs ?: return null
    return range.takeIf { oldest < minOf(it.latestLocalMs, it.liveEdgeMs) }
}

// Previous can land partway through the oldest retained hour. Next needs
// the actual boundary, and never jumps into future airtime or to Live.
internal fun ProgramSeekRange.adjacentHour(forward: Boolean): ProgramSeekRange? {
    val start = if (forward) program.end else program.start - HOUR_SECONDS
    val neighbor = copy(program = hourStartingAt(start))
    if (forward && neighbor.first != 0L) return null
    return neighbor.takeIf { it.source(it.first) == ProgramSeekSource.Local }
}
