package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.screens.player.PlayerChrome
import org.siloserver.silo.android.ui.screens.player.PlayerDisc
import org.siloserver.silo.android.ui.screens.player.PlayerType
import org.siloserver.silo.common.livetv.sportsDisplayText

@Composable
internal fun PhoneFavoriteButton(favorite: Boolean, onFavorite: () -> Unit) {
    IconButton(onClick = onFavorite) {
        Icon(
            if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            stringResource(if (favorite) R.string.phone_live_favorite_remove else R.string.phone_live_favorite_add),
            tint = if (favorite) liveAccent else PlayerChrome.Paper,
        )
    }
}

@Composable
internal fun PhonePlayerMenu(playback: PhonePlayback, panel: PhonePanel, showTrackOptions: Boolean = !panel.full) {
    Box {
        IconButton(onClick = { panel.menu = true }) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.phone_live_channel_options), tint = PlayerChrome.Paper)
        }
        DropdownMenu(expanded = panel.menu, onDismissRequest = { panel.menu = false }) {
            @Composable fun option(tool: PhonePlayerTool, icon: ImageVector, enabled: Boolean) {
                DropdownMenuItem(
                    text = { Text(stringResource(tool.title)) },
                    leadingIcon = { Icon(icon, null) },
                    enabled = enabled,
                    onClick = {
                        panel.menu = false
                        panel.tool = tool
                    },
                )
            }
            val session = playback.session
            DropdownMenuItem(
                text = { Text(stringResource(R.string.phone_mv_title)) },
                leadingIcon = { Icon(Icons.Rounded.GridView, null) },
                onClick = {
                    panel.menu = false
                    playback.pictures.open()
                },
            )
            if (showTrackOptions) {
                option(PhonePlayerTool.Audio, Icons.Rounded.GraphicEq, !session?.tracks?.audio.isNullOrEmpty())
                option(PhonePlayerTool.Subtitles, Icons.Rounded.ClosedCaption, !session?.tracks?.captions.isNullOrEmpty())
            }
            option(PhonePlayerTool.Video, Icons.Rounded.HighQuality, !session?.tracks?.video.isNullOrEmpty())
            if (playback.options.statistics) {
                option(PhonePlayerTool.Statistics, Icons.Rounded.BarChart, session?.trace != null)
            }
        }
    }
}

@Composable
internal fun PhoneTrackButtons(tune: PhoneTune?, panel: PhonePanel) {
    @Composable fun tool(tool: PhonePlayerTool, icon: ImageVector, enabled: Boolean) {
        IconButton(onClick = { panel.tool = tool }, enabled = enabled) {
            Icon(icon, stringResource(tool.title), tint = PlayerChrome.Paper.copy(alpha = if (enabled) 1f else .4f))
        }
    }
    tool(PhonePlayerTool.Audio, Icons.Rounded.GraphicEq, !tune?.tracks?.audio.isNullOrEmpty())
    tool(PhonePlayerTool.Subtitles, Icons.Rounded.ClosedCaption, !tune?.tracks?.captions.isNullOrEmpty())
}

@Composable
internal fun PhonePlayPause(tune: PhoneTune?, panel: PhonePanel) {
    val playing = tune?.playing == true
    PlayerDisc(
        contentDescription = stringResource(if (playing) R.string.phone_live_pause else R.string.phone_live_play),
        onClick = { panel.restartTimer(); tune?.toggle() },
        size = if (panel.full) 66.dp else 44.dp,
        enabled = tune != null && !tune.unavailable,
        fill = PlayerChrome.Highlight,
        stroke = Color.Transparent,
        contentColor = PlayerChrome.palette?.onAccent ?: Color.Black,
    ) {
        Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null,
            Modifier.size(if (panel.full) 40.dp else 27.dp))
    }
}

@Composable
internal fun PhoneProgramJump(program: PhoneProgram, panel: PhonePanel, forward: Boolean) {
    val label = if (forward) R.string.phone_live_next_program else R.string.phone_live_previous_program
    PlayerDisc(
        contentDescription = stringResource(label),
        onClick = { panel.restartTimer(); program.jump(forward) },
        size = if (panel.full) 44.dp else 36.dp,
        enabled = (if (forward) program.nextProgram else program.previousProgram) != null,
    ) {
        Icon(if (forward) Icons.Rounded.SkipNext else Icons.Rounded.SkipPrevious, null,
            Modifier.size(if (panel.full) 27.dp else 22.dp))
    }
}

@Composable
internal fun PhoneRestart(program: PhoneProgram, panel: PhonePanel) {
    PlayerDisc(
        contentDescription = stringResource(R.string.phone_live_restart),
        onClick = { panel.restartTimer(); program.seek(0) },
        size = 38.dp,
        enabled = program.canRestart,
        contentColor = liveAccent,
    ) { Icon(Icons.Rounded.Replay, null, Modifier.size(22.dp)) }
}

@Composable
internal fun PhoneLivePill(program: PhoneProgram, panel: PhonePanel) {
    val canReturn = program.canReturn
    val action = stringResource(R.string.phone_live_to_live)
    val background = if (canReturn) PlayerChrome.Disc else Color(0xFF9D2249).copy(alpha = .26f)
    val text = if (canReturn) PlayerChrome.Paper else Color(0xFFFFC6CA)
    Box(Modifier.heightIn(min = 40.dp).clip(CircleShape)
        .then(if (canReturn) Modifier.semantics { contentDescription = action }.clickable(onClickLabel = action) {
            panel.restartTimer()
            program.returnToLive()
        } else Modifier), contentAlignment = Alignment.Center) {
        Row(Modifier.background(background, CircleShape).padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.size(6.dp).background(Color(0xFFFF5662), CircleShape))
            Text(stringResource(R.string.phone_live_on_air).uppercase(), style = PlayerType.Chip,
                fontWeight = FontWeight.Bold, color = text, fontSize = 11.sp, maxLines = 1)
        }
    }
}

@Composable
internal fun PhoneProgramControls(
    program: PhoneProgram,
    panel: PhonePanel,
    compact: Boolean,
    hideScores: Boolean,
) {
    Column(Modifier.fillMaxWidth().background(PlayerChrome.Smoke).padding(
        horizontal = 12.dp, vertical = if (compact) 0.dp else 5.dp,
    )) {
        val show = program.show
        if (show != null) Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(show.title.sportsDisplayText(hideScores).ifBlank { stringResource(R.string.phone_live_schedule_untitled) },
                Modifier.weight(1f).padding(end = 8.dp), style = PlayerType.PanelTitle,
                fontSize = if (compact) 15.sp else 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            PhoneLivePill(program, panel)
        }
        PhoneTimeline(program, panel, compact)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // On a narrow split screen the channel menu still offers audio and subtitles.
            val roomForTracks = maxWidth >= if (show == null) 276.dp else 336.dp
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (show != null) PhoneProgramJump(program, panel, forward = false)
                PhonePlayPause(program.tune, panel)
                if (show != null) PhoneProgramJump(program, panel, forward = true)
                if (show == null) PhoneLivePill(program, panel) else PhoneRestart(program, panel)
                Spacer(Modifier.weight(1f))
                if (roomForTracks) PhoneTrackButtons(program.tune, panel)
                IconButton(onClick = { panel.expand(true) }) {
                    Icon(Icons.Rounded.Fullscreen, stringResource(R.string.phone_live_fullscreen), tint = PlayerChrome.Paper)
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.PhoneVideoStatus(playback: PhonePlayback, panel: PhonePanel) {
    val tune = playback.session ?: return
    val status = tune.status
    val skip = panel.skipSeconds
    if (status == null && skip == 0) return
    val align = if (panel.full && panel.controls && !tune.unavailable) Alignment.TopCenter else Alignment.Center
    Box(Modifier.align(align).padding(top = if (align == Alignment.TopCenter) 60.dp else 0.dp)
        .background(Color.Black.copy(alpha = .78f), CircleShape)) {
        Row(Modifier.padding(horizontal = 15.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                status == null -> Text(
                    stringResource(if (skip > 0) R.string.phone_live_skip_forward_message
                    else R.string.phone_live_skip_back_message, kotlin.math.abs(skip)),
                    style = PlayerType.PanelTitle,
                )
                tune.unavailable -> {
                    Text(stringResource(status), style = PlayerType.PillLabel)
                    if (!tune.ended) TextButton(onClick = { panel.restartTimer(); tune.reconnect() }) {
                        Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp), tint = liveAccent)
                        Text(stringResource(R.string.phone_live_reconnect), Modifier.padding(start = 4.dp), color = liveAccent)
                    }
                }
                else -> {
                    CircularProgressIndicator(Modifier.size(18.dp), color = PlayerChrome.Highlight, strokeWidth = 2.dp)
                    Text(stringResource(status), style = PlayerType.PillLabel)
                }
            }
        }
    }
}
