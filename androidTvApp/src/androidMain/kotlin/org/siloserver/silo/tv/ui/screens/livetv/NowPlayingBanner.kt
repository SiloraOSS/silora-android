package org.siloserver.silo.tv.ui.screens.livetv

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.text.NumberFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.siloserver.silo.tv.R

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun NowPlayingBanner(
    channel: LiveChannel,
    logo: ChannelLogo?,
    schedules: GuideSchedules,
    player: ExoPlayer?,
    estimatedFps: Float,
    status: Int?,
    playing: Boolean,
    controls: Boolean,
    onStep: (Int) -> Unit,
) = key(channel.id) {
    val api by produceState(schedules.cached(channel), schedules, channel.id) {
        schedules.observe(channel) { value = it }
    }
    val index = schedules.index
    val xml by produceState(emptyList<GuideProgram>(), index) {
        value = withContext(Dispatchers.IO) { index?.programs(channel.id).orEmpty() }
    }
    val programs = combinedPrograms(xml, api)
    var now by remember { mutableLongStateOf(clockSeconds()) }
    var format by remember(player) { mutableStateOf(player?.videoFormat) }
    var seekable by remember(player) { mutableStateOf(false) }
    var canPause by remember(player) { mutableStateOf(false) }
    LaunchedEffect(player) {
        while (true) {
            now = clockSeconds()
            format = player?.videoFormat
            canPause = player?.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) == true
            seekable = player?.isCurrentMediaItemSeekable == true &&
                player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            delay(500)
        }
    }

    val current = programs.firstOrNull { now in it.start until it.end }
    val next = programs.firstOrNull { it.start > now }
    val context = LocalContext.current
    val times = remember(context, Locale.getDefault(), DateFormat.is24HourFormat(context)) { DateFormat.getTimeFormat(context) }
    fun time(seconds: Long) = times.format(Date(seconds * 1000))
    val frameRate = remember(Locale.getDefault()) { NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 } }
    val metadata = buildList {
        format?.let {
            if (it.width > 0 && it.height > 0) add("${it.width}×${it.height}")
            if (it.frameRate > 0f) add(stringResource(R.string.live_tv_fps, frameRate.format(it.frameRate)))
            else if (estimatedFps > 0f) add(stringResource(R.string.live_tv_estimated_fps, frameRate.format(estimatedFps)))
        }
    }
    val primaryFocus = remember { FocusRequester() }
    val text = Color.White
    val secondary = Color.White.copy(alpha = .82f)
    val accent = MaterialTheme.colorScheme.primary
    Column(
        Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .84f), Color.Black.copy(alpha = .95f))))
            .padding(start = 48.dp, end = 48.dp, top = 42.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (logo != null) LiveChannelLogo(logo, Modifier.size(76.dp, 56.dp))
            Column(Modifier.weight(1f)) {
                Text(channel.name, color = secondary, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val title = current?.title?.ifBlank { stringResource(R.string.live_tv_guide_untitled) }
                    ?: stringResource(if (api == null) R.string.live_tv_loading else R.string.live_tv_no_information)
                Text(title, color = text, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                next?.let {
                    Text(stringResource(R.string.live_tv_up_next, time(it.start), it.title.ifBlank { stringResource(R.string.live_tv_guide_untitled) }),
                        color = secondary, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            metadata.forEach { label ->
                Text(label, Modifier.background(Color.White.copy(alpha = .16f), RoundedCornerShape(4.dp)).padding(horizontal = 7.dp, vertical = 3.dp),
                    color = text, style = MaterialTheme.typography.labelMedium)
            }
        }
        current?.let {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${time(it.start)} – ${time(it.end)}", color = secondary, style = MaterialTheme.typography.labelMedium)
                val fraction = ((now - it.start).toFloat() / (it.end - it.start)).coerceIn(0f, 1f)
                Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = .28f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(accent))
                }
                Text(stringResource(R.string.live_tv_minutes_left, (it.end - now + 59) / 60), color = secondary, style = MaterialTheme.typography.labelMedium)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val pauseAvailable = canPause && status != R.string.live_tv_unavailable
            BannerControl(Icons.Rounded.SkipPrevious, R.string.live_tv_previous_channel,
                if (!pauseAvailable) Modifier.focusRequester(primaryFocus) else Modifier) { onStep(-1) }
            if (seekable) BannerControl(Icons.Rounded.FastRewind, R.string.live_tv_rewind) {
                player?.seekTo((player.currentPosition - 10_000).coerceAtLeast(0))
            }
            if (pauseAvailable) BannerControl(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                if (playing) R.string.live_tv_pause else R.string.live_tv_play, Modifier.focusRequester(primaryFocus)) {
                if (player?.playWhenReady == true) player.pause() else player?.play()
            }
            if (seekable) BannerControl(Icons.Rounded.FastForward, R.string.live_tv_forward) {
                player?.seekTo(player.currentPosition + 10_000)
            }
            BannerControl(Icons.Rounded.SkipNext, R.string.live_tv_next_channel) { onStep(1) }
            if (status != null) Text(stringResource(status), color = secondary, style = MaterialTheme.typography.labelMedium)
            LaunchedEffect(controls, pauseAvailable) { if (controls) primaryFocus.requestFocus() }
        }
    }
}

@Composable
private fun BannerControl(icon: ImageVector, label: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = modifier.size(36.dp)) {
        Icon(icon, contentDescription = stringResource(label), modifier = Modifier.size(22.dp))
    }
}
