package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class LiveBanner {
    Hidden, Info, Controls, Seek, Details, Recent, Tools, Picker;

    val showingTools get() = this == Tools || this == Picker
}

internal enum class LiveControl { Rewind, PlayPause, Forward, Restart, Live }

// One per full-screen tune. Both Android Back and remote Back unwind this same state.
internal class LiveBannerState {
    var panel by mutableStateOf(LiveBanner.Info)
    var seekTarget by mutableStateOf<Long?>(null)
    var recentId by mutableStateOf<ChannelKey?>(null)
    var control by mutableStateOf(LiveControl.PlayPause)
    var audioTool by mutableStateOf(false)

    fun hide() {
        panel = LiveBanner.Hidden
        seekTarget = null
        recentId = null
        control = LiveControl.PlayPause
    }

    fun back() {
        when (panel) {
            LiveBanner.Picker -> panel = LiveBanner.Tools
            LiveBanner.Tools -> panel = if (recentId != null) LiveBanner.Recent else LiveBanner.Controls
            LiveBanner.Recent -> {
                recentId = null
                panel = LiveBanner.Controls
            }
            LiveBanner.Details -> panel = if (seekTarget != null) LiveBanner.Seek else LiveBanner.Controls
            LiveBanner.Seek -> {
                seekTarget = null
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

    fun down(firstRecent: ChannelKey?, hasTools: Boolean) {
        when (panel) {
            LiveBanner.Details, LiveBanner.Seek -> back()
            LiveBanner.Controls -> {
                recentId = firstRecent
                if (firstRecent != null) panel = LiveBanner.Recent
                else if (hasTools) panel = LiveBanner.Tools
            }
            LiveBanner.Recent -> if (hasTools) panel = LiveBanner.Tools
            else -> Unit
        }
    }

    fun moveMarker(direction: Int, repeats: Int, limit: Long) {
        val target = seekTarget ?: return
        val step = when {
            repeats >= 15 -> 60_000L
            repeats >= 5 -> 30_000L
            else -> 10_000L
        }
        seekTarget = (target + direction * step).coerceIn(0L, limit)
    }
}

// A provider can advertise the whole program even while it is still recording.
// Stay before the last millisecond so a seek cannot trigger automatic return to live.
internal fun GuideProgram.seekLimit(durationMs: Long, now: Long): Long {
    if (durationMs <= 0L || now <= start) return 0L
    return (minOf(durationMs, (minOf(end, now) - start) * 1000L) - 1).coerceAtLeast(0L)
}
