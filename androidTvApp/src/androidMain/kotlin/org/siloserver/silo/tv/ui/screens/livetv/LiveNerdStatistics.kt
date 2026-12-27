package org.siloserver.silo.tv.ui.screens.livetv

import android.os.SystemClock
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import org.siloserver.silo.common.i18n.currentFormatLocale
import org.siloserver.silo.common.livetv.ChannelTrace
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveBufferSize
import org.siloserver.silo.common.livetv.LivePlaybackDelay
import org.siloserver.silo.common.livetv.TimeshiftBuffer
import org.siloserver.silo.tv.R

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun LiveNerdStatistics(
    player: ExoPlayer,
    trace: ChannelTrace? = null,
    status: Int?,
    bufferSize: LiveBufferSize? = null,
    timeshift: TimeshiftBuffer? = null,
    replay: GuideProgram? = null,
    liveDelay: LivePlaybackDelay? = null,
    estimatedFps: Float,
    modifier: Modifier = Modifier,
) {
    var now by remember(trace) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var receiveMbps by remember(trace) { mutableStateOf<Double?>(null) }
    // Average recent bytes delivered by this transport, including idle time
    // between bursts. This measures the stream, not available network capacity.
    LaunchedEffect(trace) {
        val samples = ArrayDeque<Pair<Long, Long>>()
        while (true) {
            now = SystemClock.elapsedRealtime()
            if (trace == null) {
                // Local files have player counters but no live transport or network throughput.
                delay(1_000)
                continue
            }
            val bytes = trace.bytesRead
            samples.firstOrNull()?.let { (time, count) ->
                if (now > time) receiveMbps = (bytes - count) * .008 / (now - time)
            }
            if (samples.size == 5) samples.removeFirst()
            samples.addLast(now to bytes)
            delay(1_000)
        }
    }
    // Read the tick even for local playback so player-only counters refresh.
    val sampledAt = now
    val behind = if (replay == null || trace == null) {
        liveDelay?.totalAt(sampledAt)
    } else {
        System.currentTimeMillis() - replay.start * 1000 - trace.window.position(player.currentPosition)
    }
    val state = when (status) {
        R.string.live_tv_unavailable, R.string.live_tv_replay_ended -> R.string.live_tv_stats_unavailable
        R.string.live_tv_reconnecting -> R.string.live_tv_reconnecting_live
        null -> if (player.isPlaying) R.string.live_tv_stats_playing else R.string.live_tv_stats_paused
        else -> status
    }
    val video = player.videoFormat
    val audio = player.audioFormat
    val container = when (video?.containerMimeType ?: audio?.containerMimeType) {
        MimeTypes.VIDEO_MP2T -> "MPEG-TS"
        MimeTypes.VIDEO_MP4 -> "MP4"
        MimeTypes.VIDEO_MATROSKA -> "Matroska"
        else -> if (trace?.hasTsPackets == true) "MPEG-TS" else null
    }
    val locale = currentFormatLocale()
    fun seconds(ms: Long) = "%.1f s".format(locale, ms / 1000.0)
    Column(
        modifier.width(372.dp).background(Color(0xDA0B111A), RoundedCornerShape(16.dp))
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.live_tv_nerd_statistics), Modifier.weight(1f),
                color = Color.White, style = MaterialTheme.typography.titleLarge)
            Text(stringResource(state), color = Color.White, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(4.dp))
        Statistic(R.string.live_tv_stats_ahead, seconds(player.totalBufferedDuration), highlight = true)
        trace?.averageAheadMs?.let { Statistic(R.string.live_tv_stats_average, seconds(it)) }
        bufferSize?.let { Statistic(R.string.live_tv_stats_max, "${it.seconds} s") }
        if (behind != null) {
            timeshift?.let { Statistic(R.string.live_tv_timeshift, seconds(it.historyMs(player.currentPosition, behind))) }
            Statistic(R.string.live_tv_stats_delay, DateUtils.formatElapsedTime(behind.coerceAtLeast(0L) / 1000))
        }
        Statistic(R.string.live_tv_stats_speed, "%.3f×".format(locale, player.playbackParameters.speed))
        SectionRule()
        if (trace != null) {
            Statistic(R.string.live_tv_stats_delivery,
                listOfNotNull(stringResource(R.string.live_tv_stats_direct), "HLS".takeIf { trace.hls }, container).joinToString(" · "))
        } else container?.let { Statistic(R.string.live_tv_stats_delivery, it) }
        video?.let {
            val fps = when {
                it.frameRate.isFinite() && it.frameRate > 0 -> "%.2f fps".format(locale, it.frameRate)
                estimatedFps.isFinite() && estimatedFps > 0 -> "≈%.2f fps".format(locale, estimatedFps)
                else -> null
            }
            val label = listOfNotNull(it.liveVideoCodec(), it.liveVideoSize, fps).joinToString(" · ")
            if (label.isNotEmpty()) Statistic(R.string.live_tv_stats_video, label)
            if (it.averageBitrate > 0) Statistic(R.string.live_tv_stats_bitrate,
                "%.2f Mbps".format(locale, it.averageBitrate / 1_000_000.0))
        }
        audio?.let {
            val format = it.liveAudioLabel(LocalResources.current, showCodec = true)
            val channels = if (it.channelCount > 0) stringResource(R.string.live_tv_stats_channels, it.channelCount) else null
            val label = listOfNotNull(format, channels).joinToString(" · ")
            if (label.isNotEmpty()) Statistic(R.string.live_tv_audio, label)
        }
        trace?.audioOutput?.let { Statistic(R.string.live_tv_stats_output, it) }
        receiveMbps?.let { Statistic(R.string.live_tv_stats_download, "%.2f Mbps".format(locale, it)) }
        player.videoDecoderCounters?.let {
            it.ensureUpdated()
            Statistic(R.string.live_tv_stats_dropped, it.droppedBufferCount.toString())
        }
        if (trace == null) return@Column
        SectionRule()
        trace.firstFrameMs?.let { Statistic(R.string.live_tv_stats_first_frame, seconds(it)) }
        Statistic(R.string.live_tv_stats_stalls, "${trace.stallCount} · ${seconds(trace.stallDurationMs(sampledAt))}")
        Statistic(R.string.live_tv_stats_longest, seconds(trace.longestReadMs))
        Statistic(R.string.live_tv_stats_retries, trace.retries.toString())
        trace.lastFailure?.let { Statistic(R.string.live_tv_stats_failure, it, highlight = true) }
    }
}

@Composable
private fun SectionRule() {
    Spacer(Modifier.padding(vertical = 5.dp).fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = .18f)))
}

@Composable
private fun Statistic(label: Int, value: String, highlight: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        val style = (if (highlight) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
            .copy(lineHeight = 19.sp)
        Text(stringResource(label), color = if (highlight) Color.White else Color(0xFFC0CDDB), style = style)
        Text(value, Modifier.padding(start = 8.dp), color = Color.White, style = style,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
