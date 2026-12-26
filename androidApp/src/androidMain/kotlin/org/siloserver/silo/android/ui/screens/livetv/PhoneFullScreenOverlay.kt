package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.components.SeekIntervalIcon
import org.siloserver.silo.android.ui.screens.player.PlayerChrome
import org.siloserver.silo.android.ui.screens.player.PlayerDisc
import org.siloserver.silo.android.ui.screens.player.PlayerType
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.sportsDisplayText

@Composable
internal fun PhoneFullScreenOverlay(
    playback: PhonePlayback,
    program: PhoneProgram,
    panel: PhonePanel,
    favorite: Boolean,
    onFavorite: () -> Unit,
    onInfo: () -> Unit,
    hideScores: Boolean,
    channelName: String,
) {
    val tune = program.tune
    val fade = Color.Black
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to fade.copy(alpha = .76f), .27f to fade.copy(alpha = .10f),
            .46f to fade.copy(alpha = .08f), .80f to fade.copy(alpha = .74f), 1f to fade.copy(alpha = .95f),
        )).windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        val compact = maxHeight < 340.dp
        val narrow = maxWidth < 520.dp
        val sidePadding = if (narrow) 6.dp else 17.dp
        // Reserve full touch targets for the bottom row, including Restart and Info when listed.
        val bottomIcons = if (program.show != null) 5 else 3
        val liveWidth = 32.dp + 32.dp * LocalDensity.current.fontScale
        val tracksInMenu = narrow && maxWidth - sidePadding * 2 < 48.dp * bottomIcons + liveWidth
        val roomForNext = maxHeight >= 300.dp
        val badgeWidth = maxWidth * .43f
        val exit = stringResource(R.string.phone_live_leave_fullscreen)
        Column(Modifier.fillMaxSize().padding(horizontal = sidePadding, vertical = if (compact) 1.dp else 6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { panel.expand(false) }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, exit, tint = PlayerChrome.Paper)
                }
                PhoneChannelLogo(playback.channel, playback.guide, Modifier.size(32.dp))
                Text(channelName, Modifier.weight(1f).padding(horizontal = 9.dp), style = PlayerType.HudTitle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                PhoneFavoriteButton(favorite, onFavorite)
                if (!narrow) PhoneTrackButtons(tune, panel)
                PhonePlayerMenu(playback, panel, showTrackOptions = tracksInMenu)
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (tune != null && !tune.unavailable) {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (narrow) 6.dp else 24.dp)) {
                        if (program.show != null) PhoneProgramJump(program, panel, forward = false)
                        Jump(program, panel, playback.options.forward.seconds, false)
                        PhonePlayPause(tune, panel)
                        Jump(program, panel, playback.options.forward.seconds, true)
                        if (program.show != null) PhoneProgramJump(program, panel, forward = true)
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 9.dp)) {
                if (program.show != null) Text(
                    program.show.title.sportsDisplayText(hideScores).ifBlank {
                        stringResource(R.string.phone_live_schedule_untitled)
                    },
                    style = PlayerType.PanelTitle,
                    fontSize = if (compact) 19.sp else 23.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    val next = program.next
                    if (next != null && roomForNext) {
                        Text(stringResource(R.string.phone_live_next_label, clockLabel(next.start),
                            if (hideScores) programTitle(next, true) else next.title),
                            Modifier.weight(1f),
                            style = PlayerType.RowTitle, color = PlayerChrome.Graphite,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (!narrow && tune != null) {
                        PhoneFormatBadges(tune.engine, tune.tracks, tune.fps, Modifier.widthIn(max = badgeWidth))
                    }
                }
            }
            if (narrow && tune != null) PhoneFormatBadges(tune.engine, tune.tracks, tune.fps, Modifier.padding(9.dp))
            PhoneTimeline(program, panel, compact)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (program.show != null) PhoneRestart(program, panel)
                Spacer(Modifier.weight(1f))
                if (narrow && !tracksInMenu) PhoneTrackButtons(tune, panel)
                PhoneLivePill(program, panel)
                if (program.show != null) IconButton(onClick = onInfo) {
                    Icon(Icons.Rounded.Info, stringResource(R.string.phone_live_schedule_details),
                        tint = PlayerChrome.Paper)
                }
                IconButton(onClick = { panel.expand(false) }) {
                    Icon(Icons.Rounded.FullscreenExit, exit, tint = PlayerChrome.Paper)
                }
            }
        }
    }
}

@Composable
private fun Jump(program: PhoneProgram, panel: PhonePanel, interval: Int, forward: Boolean) {
    PlayerDisc(
        contentDescription = if (forward) pluralStringResource(CommonR.plurals.player_controls_skipForward, interval, interval)
            else pluralStringResource(CommonR.plurals.player_controls_skipBack, 15, 15),
        onClick = { panel.skip(program, forward, interval) },
        enabled = if (forward) program.canForward else program.canBack,
        size = 48.dp,
    ) {
        SeekIntervalIcon(forward, if (forward) interval else 15, null,
            modifier = Modifier.size(31.dp), tint = PlayerChrome.Paper)
    }
}
