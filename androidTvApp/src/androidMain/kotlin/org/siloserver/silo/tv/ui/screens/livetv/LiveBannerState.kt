package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.ProgramSeekRange
import org.siloserver.silo.common.livetv.ReplayRequest

private const val SKIP_DELAY_MS = 350L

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
    Hidden, Info, ReplayInfo, Controls, Seek, Details, Recent, Tools, Picker, Statistics, ShortcutStatistics;

    val showingStatistics get() = this == Statistics || this == ShortcutStatistics
    val showingTools get() = this == Tools || this == Picker || showingStatistics
    val passive get() = this == Hidden || this == Info || this == ReplayInfo
}

internal enum class LiveControl { Previous, Rewind, PlayPause, Forward, Next, Record, Restart, Live }

internal sealed interface RecentFocus {
    data class Station(val key: ChannelKey) : RecentFocus
    data object Clear : RecentFocus
}

// One per full-screen tune. Both Android Back and remote Back unwind this same state.
internal class LiveBannerState {
    var panel by mutableStateOf(LiveBanner.Info)
    // The automatic catch-up banner includes the timeline. A requested info
    // panel is compact, including during its exit fade.
    private var dismissedPanel = LiveBanner.Hidden
    fun showingInfo(replay: Boolean): Boolean {
        val visible = if (panel == LiveBanner.Hidden) dismissedPanel else panel
        return visible == LiveBanner.ReplayInfo || (!replay && visible == LiveBanner.Info)
    }
    var seekTarget by mutableStateOf<Long?>(null)
    // Keep the program and the selected instant stable across a schedule boundary.
    var seekProgram by mutableStateOf<GuideProgram?>(null)
        private set
    var seekHour by mutableStateOf<GuideProgram?>(null)
        private set
    val seekSpan get() = seekHour ?: seekProgram
    private var atLive by mutableStateOf(false)
    var recentFocus by mutableStateOf<RecentFocus?>(null)
    var control by mutableStateOf(LiveControl.PlayPause)
    var previousArchiveAt by mutableStateOf<Long?>(null)
    var trackTool by mutableStateOf(LiveTrackTool.Captions)

    // The visibility animation belongs to this banner. Keep it mounted when
    // Go live or a manual seek replaces the active controls with their live state.
    fun forPlaybackChange(before: ReplayRequest?, after: ReplayRequest?, goLive: Boolean = false): LiveBannerState {
        if ((before == null) == (after == null)) return this
        if (goLive && after == null && panel == LiveBanner.Controls) {
            control = LiveControl.PlayPause
            return this
        }
        return LiveBannerState()
    }

    fun hide() {
        dismissedPanel = panel
        panel = LiveBanner.Hidden
        seekTarget = null
        seekProgram = null
        seekHour = null
        recentFocus = null
        control = LiveControl.PlayPause
    }

    fun back() {
        when (panel) {
            LiveBanner.Picker, LiveBanner.Statistics -> panel = LiveBanner.Tools
            LiveBanner.Tools -> panel = if (recentFocus != null) LiveBanner.Recent else LiveBanner.Controls
            LiveBanner.Recent -> {
                recentFocus = null
                panel = LiveBanner.Controls
            }
            LiveBanner.Details -> panel = if (seekTarget != null) LiveBanner.Seek else LiveBanner.Controls
            LiveBanner.Seek -> {
                seekTarget = null
                seekProgram = null
                seekHour = null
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

    fun beginLiveSeek(range: ProgramSeekRange, behindMs: Long, hourly: Boolean = false) {
        if (!range.canSeek) {
            up(0, 0)
            return
        }
        seekProgram = range.program.takeUnless { hourly }
        seekHour = range.program.takeIf { hourly }
        atLive = range.airing && behindMs == 0L
        seekTarget = range.markerOffset(behindMs)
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
                recentFocus = firstRecent?.let { RecentFocus.Station(it) }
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
