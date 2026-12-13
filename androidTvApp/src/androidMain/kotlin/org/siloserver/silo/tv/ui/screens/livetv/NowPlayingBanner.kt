package org.siloserver.silo.tv.ui.screens.livetv

import android.os.SystemClock
import android.text.format.DateFormat
import android.text.format.DateUtils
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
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
    archiveDays: Int,
    replay: GuideProgram?,
    rewindUnavailable: Boolean,
    pausedAt: Long,
    pauseDelay: Long,
    onReplay: (ReplayRequest) -> Unit,
    onLive: () -> Unit,
) = key(channel.id, replay) {
    val api by produceState(schedules.cached(channel), schedules, channel.id) {
        schedules.observe(channel) { value = it }
    }
    val index = schedules.index
    val xml by produceState(emptyList<GuideProgram>(), index) {
        value = withContext(Dispatchers.IO) { index?.programs(channel.id).orEmpty() }
    }
    val programs = combinedPrograms(xml, api)
    var now by remember { mutableLongStateOf(replay?.start ?: clockSeconds()) }
    var format by remember(player) { mutableStateOf(player?.videoFormat) }
    var positionMs by remember(player) { mutableLongStateOf(0L) }
    var durationMs by remember(player) { mutableLongStateOf(0L) }
    var seekable by remember(player) { mutableStateOf(false) }
    var canPause by remember(player) { mutableStateOf(false) }
    var delayMs by remember(player) { mutableLongStateOf(0L) }
    LaunchedEffect(player, pausedAt, pauseDelay) {
        while (true) {
            delayMs = pauseDelay + if (pausedAt == 0L) 0L else SystemClock.elapsedRealtime() - pausedAt
            positionMs = player?.currentPosition ?: 0L
            durationMs = player?.duration ?: 0L
            now = if (replay == null) (System.currentTimeMillis() - delayMs) / 1000
                else (replay.start + positionMs / 1000).coerceIn(replay.start, replay.end)
            format = player?.videoFormat
            canPause = player?.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) == true
            seekable = player?.isCurrentMediaItemSeekable == true &&
                player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            delay(500)
        }
    }

    // Only the tuned channel's API listing has the provider-local restart time.
    // XMLTV may use slightly different boundaries, especially after a channel change.
    val broadcast = api?.programs?.firstOrNull { now in it.start until it.end }
    val current = replay ?: broadcast ?: programs.firstOrNull { now in it.start until it.end }
    val next = if (replay == null) programs.firstOrNull { it.start > now } else null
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
    val available = status != R.string.live_tv_unavailable
    val pauseAvailable = available && canPause
    val restartable = broadcast?.takeIf { replay == null && it.canReplay(archiveDays, now) }
    val replaySeek = available && replay != null && seekable
    val canRewind = if (replay != null) replaySeek && positionMs > 0
        else available && restartable != null && !rewindUnavailable
    val canForward = if (replay != null) replaySeek && (durationMs <= 0 || positionMs < durationMs)
        else canRewind && delayMs > 0
    val canGoLive = replay != null || delayMs > 0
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
                Text(if (replay != null) stringResource(R.string.live_tv_replay_channel, channel.name) else channel.name,
                    color = secondary, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
        if (status != null) {
            val message = if (replay != null && !available) R.string.live_tv_no_replay else status
            Text(stringResource(message), color = secondary, style = MaterialTheme.typography.labelMedium)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                current?.let {
                    val elapsed = DateUtils.formatElapsedTime((now - it.start).coerceAtLeast(0))
                    val length = DateUtils.formatElapsedTime(it.end - it.start)
                    Text("$elapsed / $length", color = secondary, style = MaterialTheme.typography.labelLarge)
                }
            }
            val skipLabel = stringResource(R.string.live_tv_skip_duration)
            BannerControl(Icons.Rounded.FastRewind, R.string.live_tv_rewind, canRewind, caption = skipLabel) {
                if (restartable != null) {
                    onReplay(ReplayRequest(restartable, behindLiveMs = delayMs + LIVE_SKIP_MS))
                } else if (player != null && replaySeek) {
                    val target = (player.currentPosition - LIVE_SKIP_MS).coerceAtLeast(0L)
                    if (target == 0L) primaryFocus.requestFocus()
                    player.seekTo(target)
                }
            }
            Spacer(Modifier.width(10.dp))
            BannerControl(
                if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                if (playing) R.string.live_tv_pause else R.string.live_tv_play,
                pauseAvailable,
                if (pauseAvailable) Modifier.focusRequester(primaryFocus) else Modifier,
            ) {
                if (player?.playWhenReady == true) player.pause() else player?.play()
            }
            Spacer(Modifier.width(10.dp))
            BannerControl(Icons.Rounded.FastForward, R.string.live_tv_forward, canForward, caption = skipLabel) {
                if (restartable != null) {
                    if (delayMs <= LIVE_SKIP_MS) onLive()
                    else onReplay(ReplayRequest(restartable, behindLiveMs = delayMs - LIVE_SKIP_MS))
                } else if (player != null && replaySeek) {
                    val target = player.currentPosition + LIVE_SKIP_MS
                    if (player.duration > 0 && target >= player.duration) onLive() else player.seekTo(target)
                }
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                BannerControl(
                    Icons.Rounded.Replay, R.string.live_tv_restart,
                    available && (restartable != null || replaySeek),
                    caption = stringResource(R.string.live_tv_restart),
                ) {
                    if (restartable != null) onReplay(ReplayRequest(restartable)) else player?.seekTo(0L)
                }
                Spacer(Modifier.width(10.dp))
                BannerControl(
                    Icons.Rounded.FiberManualRecord, R.string.live_tv_return_live, canGoLive,
                    if (!pauseAvailable && canGoLive) Modifier.focusRequester(primaryFocus) else Modifier,
                    caption = stringResource(R.string.live_tv_return_live), onClick = onLive,
                )
            }
            LaunchedEffect(controls, pauseAvailable) {
                if (controls && (pauseAvailable || canGoLive)) primaryFocus.requestFocus()
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun BannerControl(
    icon: ImageVector,
    label: Int,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    caption: String? = null,
    onClick: () -> Unit,
) {
    val description = stringResource(label)
    val live = label == R.string.live_tv_return_live
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.focusProperties { canFocus = enabled }
            .semantics { contentDescription = description },
        shape = ClickableSurfaceDefaults.shape(shape = CircleShape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.White.copy(alpha = .17f),
            contentColor = Color.White,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
            disabledContainerColor = Color.White.copy(alpha = .065f),
            disabledContentColor = Color.White.copy(alpha = .38f),
        ),
    ) {
        Row(
            Modifier.height(if (caption == null) 44.dp else 36.dp).padding(horizontal = if (live) 12.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (live) {
                Icon(icon, contentDescription = null, tint = Color(0xfffa5656), modifier = Modifier.size(10.dp))
            } else {
                Icon(icon, contentDescription = null, modifier = Modifier.size(if (caption == null) 24.dp else 20.dp))
            }
            if (caption != null) Text(caption, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}
