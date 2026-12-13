package org.siloserver.silo.tv.ui.screens.livetv

import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.video.FixedFrameRateEstimator
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import java.io.IOException
import kotlinx.coroutines.delay
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.siloserver.silo.tv.R

// Media3 may log a failing MediaItem or DataSpec. Only the HTTP transport sees the real URL.
private val channelUri: Uri = Uri.parse("https://live.invalid/channel.ts")

internal enum class LiveBanner { Hidden, Info, Controls }

@UnstableApi
private class ChannelTransport(http: OkHttpClient, url: HttpUrl) : DataSource.Factory {
    private var active: Call? = null
    private var closed = false
    private val upstream = OkHttpDataSource.Factory { request ->
        synchronized(this) {
            http.newCall(request.newBuilder().url(url).build()).also {
                if (closed) it.cancel() else active = it
            }
        }
    }

    @Synchronized fun cancel() {
        closed = true
        active?.cancel()
        active = null
    }

    override fun createDataSource(): DataSource {
        val source = upstream.createDataSource()
        return object : DataSource by source {
            override fun getUri() = channelUri
            override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
            override fun open(dataSpec: DataSpec) = protectAddress { source.open(dataSpec) }
            override fun read(buffer: ByteArray, offset: Int, length: Int) =
                protectAddress { source.read(buffer, offset, length) }
            override fun close() = protectAddress { source.close() }
        }
    }

    private inline fun <T> protectAddress(block: () -> T): T = try {
        block()
    } catch (_: IOException) {
        throw IOException("Live channel connection failed")
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun LiveChannelPlayer(
    provider: XtreamProvider,
    channel: LiveChannel,
    logo: ChannelLogo?,
    schedules: GuideSchedules,
    fullscreen: Boolean,
    bannerState: MutableState<LiveBanner>,
    modifier: Modifier,
    archiveDays: Int,
    replay: ReplayRequest?,
    onReplay: (ReplayRequest) -> Unit,
    onLive: () -> Unit,
    onStep: (Int) -> Unit,
) {
    val context = LocalContext.current
    val http = remember { OkHttpClient() }
    val focus = remember { FocusRequester() }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var status by remember(channel.id, replay) { mutableStateOf<Int?>(R.string.live_tv_tuning) }
    var banner by bannerState
    var openingKey by remember(bannerState) { mutableIntStateOf(AndroidKeyEvent.KEYCODE_UNKNOWN) }
    var interaction by remember { mutableIntStateOf(0) }
    var playing by remember(channel.id, replay) { mutableStateOf(true) }
    var estimatedFps by remember(channel.id, replay) { mutableFloatStateOf(-1f) }
    var rewindUnavailable by remember(channel.id) { mutableStateOf(false) }
    var liveSession by remember { mutableIntStateOf(0) }
    var pausedAt by remember { mutableLongStateOf(0L) }
    var pauseDelay by remember { mutableLongStateOf(0L) }
    LifecycleResumeEffect(provider, channel.id, replay, liveSession) {
        pausedAt = 0L
        pauseDelay = 0L
        status = R.string.live_tv_tuning
        val url = if (replay == null) provider.streamUrl(channel) else provider.replayUrl(channel, replay.program)
        val transport = ChannelTransport(http, url)
        val engine = ExoPlayer.Builder(context).build()
        var seekFromLive = replay?.behindLiveMs
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        val offset = seekFromLive
                        if (offset != null) {
                            // The live TS is not seekable. Wait for the archive's real
                            // timeline before starting playback, using its available edge.
                            seekFromLive = null
                            if (!engine.isCurrentMediaItemSeekable || engine.duration <= 0) {
                                rewindUnavailable = true
                                onLive()
                                return
                            }
                            engine.seekTo((engine.duration - offset).coerceAtLeast(0L))
                            engine.play()
                        }
                        status = null
                    }
                    Player.STATE_BUFFERING -> status = R.string.live_tv_tuning
                    Player.STATE_ENDED -> if (replay != null) onLive() else status = R.string.live_tv_unavailable
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (replay == null) {
                    if (!playWhenReady) pausedAt = SystemClock.elapsedRealtime()
                    else if (pausedAt != 0L) {
                        pauseDelay += SystemClock.elapsedRealtime() - pausedAt
                        pausedAt = 0L
                    }
                }
                playing = playWhenReady
            }
            override fun onPlayerError(error: PlaybackException) {
                status = R.string.live_tv_unavailable
            }
        }
        estimatedFps = -1f
        val frameRateEstimator = FixedFrameRateEstimator { estimate -> estimatedFps = estimate }
        engine.setVideoFrameMetadataListener { presentationUs, _, _, _ ->
            frameRateEstimator.onNextFrame(presentationUs * 1000)
        }
        engine.addListener(listener)
        engine.setAudioAttributes(AudioAttributes.DEFAULT, true)
        engine.setMediaSource(ProgressiveMediaSource.Factory(transport).createMediaSource(MediaItem.fromUri(channelUri)))
        engine.prepare()
        if (seekFromLive == null) engine.play()
        player = engine
        onPauseOrDispose {
            engine.removeListener(listener)
            transport.cancel()
            engine.release()
            player = null
        }
    }
    LaunchedEffect(fullscreen, channel.id, replay, banner) {
        if (!fullscreen) player?.play()
        else if (banner != LiveBanner.Controls) focus.requestFocus()
    }
    LaunchedEffect(status) {
        if (fullscreen && status != null && banner == LiveBanner.Hidden) banner = LiveBanner.Info
    }
    LaunchedEffect(bannerState, banner, status, playing, interaction) {
        if (fullscreen && banner != LiveBanner.Hidden && status == null && playing) {
            delay(5_000)
            banner = LiveBanner.Hidden
        }
    }
    val remote = if (fullscreen) Modifier.onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        val down = key.action == AndroidKeyEvent.ACTION_DOWN
        when (key.keyCode) {
            AndroidKeyEvent.KEYCODE_CHANNEL_UP, AndroidKeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (down && key.repeatCount == 0) {
                    onStep(if (key.keyCode == AndroidKeyEvent.KEYCODE_CHANNEL_UP) 1 else -1)
                    interaction++
                }
                true
            }
            AndroidKeyEvent.KEYCODE_DPAD_UP, AndroidKeyEvent.KEYCODE_DPAD_DOWN,
            AndroidKeyEvent.KEYCODE_DPAD_LEFT, AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
            AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER,
            AndroidKeyEvent.KEYCODE_NUMPAD_ENTER, AndroidKeyEvent.KEYCODE_BUTTON_A -> {
                if (down) interaction++
                // Consume the entire opening press, including repeats and the release
                // that arrives after focus has moved onto Play/Pause.
                if (down && key.repeatCount == 0) {
                    if (banner != LiveBanner.Controls) {
                        openingKey = key.keyCode
                        banner = LiveBanner.Controls
                    } else if (openingKey == key.keyCode) {
                        openingKey = AndroidKeyEvent.KEYCODE_UNKNOWN
                    }
                }
                val opening = key.keyCode == openingKey
                if (opening && !down) openingKey = AndroidKeyEvent.KEYCODE_UNKNOWN
                // The banner has one row. Keep vertical presses inside it.
                opening || banner != LiveBanner.Controls ||
                    key.keyCode == AndroidKeyEvent.KEYCODE_DPAD_UP || key.keyCode == AndroidKeyEvent.KEYCODE_DPAD_DOWN
            }
            else -> false
        }
    }.focusRequester(focus).focusable() else Modifier
    Box(modifier.background(Color.Black).then(remote)) {
        AndroidView(
            factory = {
                PlayerView(it).apply {
                    useController = false
                    isFocusable = false
                    descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    keepScreenOn = true
                }
            },
            update = { view -> if (view.player !== player) view.player = player },
            modifier = Modifier.fillMaxSize(),
        )
        if (!fullscreen) {
            val caption = when (status) {
                R.string.live_tv_unavailable -> stringResource(R.string.live_tv_preview_unavailable, channel.name)
                R.string.live_tv_tuning -> stringResource(R.string.live_tv_preview_tuning, channel.name)
                else -> stringResource(if (replay == null) R.string.live_tv_preview_channel else R.string.live_tv_replay_channel, channel.name)
            }
            Text(caption, color = Color.White, maxLines = 1, style = androidx.tv.material3.MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = .72f)).padding(horizontal = 5.dp))
        } else {
            AnimatedVisibility(
                visible = banner != LiveBanner.Hidden,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                NowPlayingBanner(
                    channel, logo, schedules, player, estimatedFps, status, playing, banner == LiveBanner.Controls,
                    archiveDays, replay?.program, rewindUnavailable, pausedAt, pauseDelay, onReplay,
                ) {
                    if (replay != null) onLive() else {
                        // Dropping a paused live TS buffer requires a new live connection.
                        banner = LiveBanner.Info
                        liveSession++
                    }
                }
            }
        }
    }
}
