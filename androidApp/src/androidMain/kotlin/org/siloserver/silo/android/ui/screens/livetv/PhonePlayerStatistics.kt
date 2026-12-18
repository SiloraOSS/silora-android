package org.siloserver.silo.android.ui.screens.livetv

import android.os.SystemClock
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.screens.player.PlayerType
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.i18n.LocaleFormat
import org.siloserver.silo.common.livetv.ChannelTrace
import org.siloserver.silo.common.livetv.LivePlaybackDelay

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun PhonePlayerStatistics(
    player: ExoPlayer,
    trace: ChannelTrace?,
    fps: Float,
    replay: Boolean,
    liveDelay: LivePlaybackDelay,
    onDismiss: () -> Unit,
) {
    // A popup keeps the underlying video at normal brightness.
    Popup(alignment = Alignment.TopEnd, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        Column(
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp)
                .width(338.dp).heightIn(max = 384.dp)
                .background(Color(0xDD080813), RoundedCornerShape(13.dp)),
        ) {
            Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.phone_live_tool_statistics),
                    Modifier.weight(1f).semantics { heading() },
                    style = PlayerType.HudTitle,
                    color = Color.White,
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, stringResource(CommonR.string.player_menu_close), tint = Color.White)
                }
            }
            Column(
                Modifier.weight(1f, fill = false).padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                StatisticsRows(player, trace, fps, replay, liveDelay)
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun StatisticsRows(
    player: ExoPlayer,
    trace: ChannelTrace?,
    fps: Float,
    replay: Boolean,
    liveDelay: LivePlaybackDelay,
) {
    var now by remember(player, trace) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var receiveMbps by remember(player, trace) { mutableStateOf<Double?>(null) }
    LaunchedEffect(player, trace) {
        // Include the gaps between bursts. This is delivery rate, independent of codec bitrate.
        val samples = ArrayDeque<Pair<Long, Long>>()
        while (!player.isReleased) {
            now = SystemClock.elapsedRealtime()
            if (trace != null) {
                val bytes = trace.bytesRead
                samples.firstOrNull()?.let { (start, count) ->
                    if (now > start && bytes >= count) receiveMbps = (bytes - count) * .008 / (now - start)
                }
                if (samples.size == 5) samples.removeFirst()
                samples.addLast(now to bytes)
            }
            delay(1_000)
        }
    }
    if (player.isReleased) return
    val elapsed = now
    val video = player.videoFormat
    val audio = player.audioFormat
    val container = when (video?.containerMimeType ?: audio?.containerMimeType) {
        MimeTypes.VIDEO_MP2T -> "MPEG-TS"
        MimeTypes.VIDEO_MP4 -> "MP4"
        MimeTypes.VIDEO_MATROSKA -> "Matroska"
        else -> "MPEG-TS".takeIf { trace?.hasTsPackets == true }
    }
    val transport = listOfNotNull("HLS".takeIf { trace?.hls == true }, container)
    Statistic(R.string.phone_live_tool_buffer, seconds(player.totalBufferedDuration))
    Statistic(R.string.phone_live_tool_transport, transport.joinToString(" · "))
    video?.let {
        Statistic(CommonR.string.player_hud_video, listOfNotNull(it.phoneCodec(), it.phoneSize, it.phoneFrameRate(fps)).joinToString(" · "))
    }
    audio?.let {
        Statistic(CommonR.string.player_hud_audio, listOfNotNull(it.phoneCodec(), it.phoneChannels()).joinToString(" · "))
    }
    video?.averageBitrate?.takeIf { it > 0 }?.let {
        Statistic(R.string.phone_live_tool_bitrate, stringResource(R.string.phone_live_tool_mbps, it / 1e6))
    }
    receiveMbps?.let { Statistic(R.string.phone_live_tool_receive, stringResource(R.string.phone_live_tool_mbps, it)) }
    trace?.audioOutput?.let { Statistic(R.string.phone_live_tool_output, it) }
    trace?.averageAheadMs?.let { Statistic(R.string.phone_live_tool_average, seconds(it)) }
    if (replay) {
        trace?.let {
            Statistic(R.string.phone_live_tool_position, DateUtils.formatElapsedTime(it.window.position(player.currentPosition) / 1000))
        }
    } else {
        Statistic(R.string.phone_live_tool_manual, seconds(liveDelay.manualAt(elapsed)))
        Statistic(R.string.phone_live_tool_adaptive, seconds(liveDelay.adaptiveMs))
    }
    Statistic(CommonR.string.player_speed_title, LocaleFormat.decimal(player.playbackParameters.speed.toDouble(), 3) + "×")
    player.videoDecoderCounters?.let {
        it.ensureUpdated()
        Statistic(CommonR.string.player_stats_droppedFrames, it.droppedBufferCount.toString())
    }
    trace?.let {
        it.firstFrameMs?.let { first -> Statistic(R.string.phone_live_tool_first_frame, seconds(first)) }
        Statistic(R.string.phone_live_tool_stalls, "${it.stallCount} · ${seconds(it.stallDurationMs(elapsed))}")
        Statistic(R.string.phone_live_tool_retries, it.retries.toString())
        it.lastFailure?.let { reason -> Statistic(R.string.phone_live_tool_failure, reason) }
    }
}

@Composable
private fun seconds(ms: Long) = stringResource(R.string.phone_live_tool_seconds, ms / 1_000.0)

@Composable
private fun Statistic(@StringRes label: Int, value: String) {
    if (value.isBlank()) return
    val style = PlayerType.Time.copy(fontSize = 12.sp, lineHeight = 16.sp)
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(label), Modifier.weight(.85f), style = style, color = Color.White.copy(alpha = .78f))
        Text(value, Modifier.weight(1.25f), style = style, color = Color.White, textAlign = TextAlign.End)
    }
}
