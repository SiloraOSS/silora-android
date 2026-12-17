package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.siloserver.silo.common.livetv.ChannelKey

// A pending network skip is the starting point for the next tap. Local
// skips can go straight to Media3, including a reversal back into its buffer.
internal class ReplaySkips(private val scope: CoroutineScope) {
    var pending by mutableStateOf<ReplayRequest?>(null)
        private set
    private var job: Job? = null

    fun submit(target: ReplayRequest, buffered: Boolean, apply: (ReplayRequest) -> Unit) {
        cancel()
        if (buffered) {
            apply(target)
            return
        }
        pending = target
        job = scope.launch {
            delay(SKIP_DELAY_MS)
            pending = null
            apply(target)
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        pending = null
    }
}

internal enum class LiveBanner {
    Hidden, Info, Controls, Seek, Details, Recent, Tools, Picker, Statistics;

    val showingTools get() = this == Tools || this == Picker || this == Statistics
    val passive get() = this == Hidden || this == Info
}

internal enum class LiveControl { Previous, Rewind, PlayPause, Forward, Next, Restart, Live }

// One per full-screen tune. Both Android Back and remote Back unwind this same state.
internal class LiveBannerState {
    var panel by mutableStateOf(LiveBanner.Info)
    // Keep the compact banner's height during its exit fade.
    private var dismissedInfo = false
    val showingInfo get() = panel == LiveBanner.Info || (panel == LiveBanner.Hidden && dismissedInfo)
    var seekTarget by mutableStateOf<Long?>(null)
    // Keep the program and the selected instant stable across a schedule boundary.
    var seekProgram by mutableStateOf<GuideProgram?>(null)
        private set
    private var atLive by mutableStateOf(false)
    var recentId by mutableStateOf<ChannelKey?>(null)
    var control by mutableStateOf(LiveControl.PlayPause)
    var trackTool by mutableStateOf(LiveTrackTool.Captions)

    fun hide() {
        dismissedInfo = panel == LiveBanner.Info
        panel = LiveBanner.Hidden
        seekTarget = null
        seekProgram = null
        recentId = null
        control = LiveControl.PlayPause
    }

    fun back() {
        when (panel) {
            LiveBanner.Picker, LiveBanner.Statistics -> panel = LiveBanner.Tools
            LiveBanner.Tools -> panel = if (recentId != null) LiveBanner.Recent else LiveBanner.Controls
            LiveBanner.Recent -> {
                recentId = null
                panel = LiveBanner.Controls
            }
            LiveBanner.Details -> panel = if (seekTarget != null) LiveBanner.Seek else LiveBanner.Controls
            LiveBanner.Seek -> {
                seekTarget = null
                seekProgram = null
                panel = LiveBanner.Controls
            }
            else -> hide()
        }
    }

    fun up(position: Long, limit: Long) {
        when (panel) {
            LiveBanner.Controls -> {
                seekTarget = if (limit > 0) position.coerceIn(0, limit) else null
                panel = if (seekTarget != null) LiveBanner.Seek else LiveBanner.Details
            }
            LiveBanner.Seek -> panel = LiveBanner.Details
            LiveBanner.Recent, LiveBanner.Tools -> back()
            else -> Unit
        }
    }

    fun beginLiveSeek(range: ProgramSeekRange, behindMs: Long) {
        if (!range.canSeek) {
            up(0, 0)
            return
        }
        seekProgram = range.program
        atLive = range.airing && behindMs == 0L
        seekTarget = range.constrain(range.liveEdgeMs - behindMs - range.program.start * 1000L, forward = true)
        panel = LiveBanner.Seek
    }

    fun liveMarker(range: ProgramSeekRange): Long {
        if (atLive) return range.last
        return range.constrain(seekTarget ?: range.last, forward = true)
    }

    fun down(firstRecent: ChannelKey?) {
        when (panel) {
            LiveBanner.Details, LiveBanner.Seek -> back()
            LiveBanner.Controls -> {
                recentId = firstRecent
                panel = if (firstRecent != null) LiveBanner.Recent else LiveBanner.Tools
            }
            LiveBanner.Recent -> panel = LiveBanner.Tools
            else -> Unit
        }
    }

    fun moveMarker(direction: Int, repeats: Int, limit: Long, range: ProgramSeekRange? = null) {
        val target = range?.let(::liveMarker) ?: seekTarget ?: return
        if (limit <= 0L) return
        val step = when {
            repeats >= 15 -> 60_000L
            repeats >= 5 -> 30_000L
            else -> 10_000L
        }
        val moved = target + direction * step
        seekTarget = range?.constrain(moved, forward = direction > 0) ?: moved.coerceIn(0L, limit)
        atLive = range?.airing == true && seekTarget == limit
    }
}

// The track always represents the whole show, even when only part of it is recorded.
internal fun GuideProgram.progressAt(positionMs: Long): Float =
    (positionMs.toFloat() / ((end - start).coerceAtLeast(1L) * 1000L)).coerceIn(0f, 1f)

internal fun GuideProgram.recordedMs(durationMs: Long, now: Long): Long {
    if (durationMs <= 0L || now <= start) return 0L
    return minOf(durationMs, (minOf(end, now) - start) * 1000L)
}

// A new range read can deliver frames beyond the original TS duration.
// The playhead proves those frames are available. Never seek into future airtime.
internal fun GuideProgram.seekLimit(durationMs: Long, now: Long, positionMs: Long = 0L): Long {
    if (durationMs <= 0L) return 0L
    val extent = maxOf(durationMs, positionMs + 1)
    return (recordedMs(extent, now) - 1).coerceAtLeast(0L)
}
