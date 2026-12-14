package org.siloserver.silo.tv.ui.screens.livetv

import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.media3.common.C
import androidx.media3.common.Tracks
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
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.io.IOException
import kotlinx.coroutines.delay
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.siloserver.silo.tv.R

// Media3 may log a failing MediaItem or DataSpec. Only the HTTP transport sees the real URL.
private val channelUri: Uri = Uri.parse("https://live.invalid/channel.ts")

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
    bannerState: LiveBannerState,
    recent: List<LiveChannel>,
    onWatched: () -> Unit,
    onRecall: (LiveChannel) -> Unit,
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
    var status by remember(channel.key, replay) { mutableStateOf<Int?>(R.string.live_tv_tuning) }
    val banner = bannerState.panel
    val detailScroll = rememberScrollState()
    val previousPress = remember(bannerState) { GuidePress() }
    var rendered by remember(channel.key, replay) { mutableStateOf(false) }
    var tracks by remember(channel.key, replay) { mutableStateOf(LiveTracks(Tracks.EMPTY)) }
    var openingKey by remember(bannerState) { mutableIntStateOf(AndroidKeyEvent.KEYCODE_UNKNOWN) }
    var interaction by remember { mutableIntStateOf(0) }
    var playing by remember(channel.key, replay) { mutableStateOf(replay?.paused != true) }
    var nextPositionMs by remember(channel.key, replay) { mutableStateOf<Long?>(null) }
    var estimatedFps by remember(channel.key, replay) { mutableFloatStateOf(-1f) }
    var rewindUnavailable by remember(channel.key) { mutableStateOf(false) }
    var liveSession by remember { mutableIntStateOf(0) }
    var pausedAt by remember { mutableLongStateOf(0L) }
    var pauseDelay by remember { mutableLongStateOf(0L) }
    LifecycleResumeEffect(provider, channel.key, replay, liveSession) {
        val openedAt = clockSeconds()
        nextPositionMs = null
        pausedAt = 0L
        pauseDelay = 0L
        status = R.string.live_tv_tuning
        rendered = false
        tracks = LiveTracks(Tracks.EMPTY)
        val url = if (replay == null) provider.streamUrl(channel) else provider.replayUrl(channel, replay.program)
        val transport = ChannelTransport(http, url)
        val engine = ExoPlayer.Builder(context).build()
        engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        var seekFromLive = replay?.behindLiveMs
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                rendered = true
            }
            override fun onTracksChanged(current: Tracks) {
                tracks = LiveTracks(current)
            }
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
                                status = R.string.live_tv_unavailable
                                return
                            }
                            engine.seekTo((engine.duration - offset).coerceAtLeast(0L))
                            engine.play()
                        }
                        status = null
                    }
                    Player.STATE_BUFFERING -> status = R.string.live_tv_tuning
                    Player.STATE_ENDED -> {
                        rendered = false
                        when {
                            replay == null -> status = R.string.live_tv_unavailable
                            nextPositionMs != null -> Unit
                            replay.endedEarly(openedAt, clockSeconds(), engine.currentPosition) -> {
                                // An in-progress recording can be a snapshot. Reopen at its end
                                // only if playback advanced, so a stalled archive can't loop.
                                val position = engine.currentPosition
                                if (engine.isCurrentMediaItemSeekable && position > replay.positionMs + 1_000) {
                                    onReplay(ReplayRequest(replay.program, positionMs = position))
                                } else status = R.string.live_tv_replay_ended
                            }
                            else -> nextPositionMs = 0L
                        }
                    }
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
                if (rendered && replay != null && replay.reachedEnd(clockSeconds(), engine.currentPosition)) {
                    if (nextPositionMs == null) nextPositionMs = 0L
                } else {
                    status = R.string.live_tv_unavailable
                }
                rendered = false
            }
        }
        estimatedFps = -1f
        val frameRateEstimator = FixedFrameRateEstimator { estimate -> estimatedFps = estimate }
        engine.setVideoFrameMetadataListener { presentationUs, _, _, _ ->
            frameRateEstimator.onNextFrame(presentationUs * 1000)
        }
        engine.addListener(listener)
        engine.setAudioAttributes(AudioAttributes.DEFAULT, true)
        val source = ProgressiveMediaSource.Factory(transport).createMediaSource(MediaItem.fromUri(channelUri))
        engine.setMediaSource(source, replay?.positionMs ?: 0L)
        engine.prepare()
        if (seekFromLive == null && replay?.paused != true) engine.play()
        player = engine
        onPauseOrDispose {
            engine.removeListener(listener)
            transport.cancel()
            engine.release()
            player = null
        }
    }
    LaunchedEffect(player, nextPositionMs, channel.key, replay) {
        val engine = player ?: return@LaunchedEffect
        val offset = nextPositionMs ?: return@LaunchedEffect
        if (replay == null) return@LaunchedEffect
        status = R.string.live_tv_tuning
        val next = schedules.nextReplay(channel, replay.program, archiveDays)
        if (player !== engine || nextPositionMs != offset) return@LaunchedEffect
        if (next == null) {
            // A forward skip can fail while the current recording is still playable.
            // Leave its controls usable until playback actually ends.
            status = when (engine.playbackState) {
                Player.STATE_ENDED -> R.string.live_tv_replay_ended
                Player.STATE_BUFFERING -> R.string.live_tv_tuning
                Player.STATE_READY -> null
                else -> R.string.live_tv_unavailable
            }
            nextPositionMs = null
        } else {
            onReplay(next.continueAt(offset, clockSeconds(), paused = !engine.playWhenReady))
        }
    }
    LaunchedEffect(fullscreen, channel.key, replay, rendered) {
        if (fullscreen && rendered) onWatched()
    }
    LaunchedEffect(fullscreen, channel.key, replay, banner) {
        if (banner == LiveBanner.Details) detailScroll.scrollTo(0)
        if (!fullscreen) player?.play()
        else if (banner == LiveBanner.Hidden || banner == LiveBanner.Info ||
            banner == LiveBanner.Seek || banner == LiveBanner.Details) focus.requestFocus()
    }
    val unavailable = status == R.string.live_tv_unavailable || status == R.string.live_tv_replay_ended
    LaunchedEffect(unavailable) {
        if (fullscreen && unavailable && bannerState.panel == LiveBanner.Hidden) {
            bannerState.panel = LiveBanner.Info
        }
    }
    LaunchedEffect(bannerState, banner, status, playing, interaction) {
        if (fullscreen && status == null && playing) {
            val timeout = when (banner) {
                LiveBanner.Hidden, LiveBanner.Seek, LiveBanner.Picker -> return@LaunchedEffect
                LiveBanner.Details -> 20_000L
                LiveBanner.Recent, LiveBanner.Tools -> 12_000L
                else -> 5_000L
            }
            delay(timeout)
            bannerState.hide()
        }
    }
    fun seekLimit(): Long {
        val engine = player ?: return 0L
        if (!engine.isCurrentMediaItemSeekable || !engine.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return 0L
        return replay?.program?.seekLimit(engine.duration, clockSeconds()) ?: 0L
    }
    val remote = if (fullscreen) Modifier.onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        val down = key.action == AndroidKeyEvent.ACTION_DOWN
        val first = down && key.repeatCount == 0
        val code = key.keyCode
        when (code) {
            AndroidKeyEvent.KEYCODE_CHANNEL_UP, AndroidKeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (first && bannerState.panel != LiveBanner.Picker) {
                    onStep(if (code == AndroidKeyEvent.KEYCODE_CHANNEL_UP) 1 else -1)
                    interaction++
                }
                true
            }
            AndroidKeyEvent.KEYCODE_DPAD_UP, AndroidKeyEvent.KEYCODE_DPAD_DOWN,
            AndroidKeyEvent.KEYCODE_DPAD_LEFT, AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
            AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER,
            AndroidKeyEvent.KEYCODE_NUMPAD_ENTER, AndroidKeyEvent.KEYCODE_BUTTON_A -> {
                if (down) interaction++
                val panel = bannerState.panel
                val right = code == AndroidKeyEvent.KEYCODE_DPAD_RIGHT
                if (first && !right) previousPress.cancel()
                if (right && replay == null && (panel == LiveBanner.Hidden || previousPress.code == code)) {
                    previousPress.handle(key, tap = { bannerState.panel = LiveBanner.Controls }, hold = {
                        recent.firstOrNull()?.let(onRecall)
                    })
                    return@onPreviewKeyEvent true
                }
                // Consume the entire opening press, including repeats after focus moves.
                if (first) {
                    if (openingKey == code) openingKey = AndroidKeyEvent.KEYCODE_UNKNOWN
                    if (panel == LiveBanner.Hidden || panel == LiveBanner.Info) {
                        openingKey = code
                        bannerState.panel = LiveBanner.Controls
                    }
                }
                if (openingKey == code) {
                    if (!down) openingKey = AndroidKeyEvent.KEYCODE_UNKNOWN
                    return@onPreviewKeyEvent true
                }
                when {
                    panel == LiveBanner.Hidden || panel == LiveBanner.Info -> true
                    panel == LiveBanner.Picker -> false
                    code == AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                        if (first) bannerState.up(player?.currentPosition ?: 0L, seekLimit())
                        true
                    }
                    code == AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (first) bannerState.down(recent.firstOrNull()?.key)
                        true
                    }
                    panel == LiveBanner.Seek -> {
                        val limit = seekLimit()
                        if (down && (right || code == AndroidKeyEvent.KEYCODE_DPAD_LEFT)) {
                            bannerState.moveMarker(if (right) 1 else -1, key.repeatCount, limit)
                        } else if (first) {
                            openingKey = code
                            if (limit > 0) bannerState.seekTarget?.let { player?.seekTo(it.coerceAtMost(limit)) }
                            bannerState.back()
                        }
                        true
                    }
                    panel == LiveBanner.Details -> {
                        if (down && (right || code == AndroidKeyEvent.KEYCODE_DPAD_LEFT)) {
                            detailScroll.dispatchRawDelta(detailScroll.viewportSize * if (right) .85f else -.85f)
                        }
                        true
                    }
                    else -> false
                }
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
                R.string.live_tv_unavailable, R.string.live_tv_replay_ended ->
                    stringResource(R.string.live_tv_preview_unavailable, channel.name)
                R.string.live_tv_tuning -> stringResource(R.string.live_tv_preview_tuning, channel.name)
                else -> stringResource(if (replay == null) R.string.live_tv_preview_channel else R.string.live_tv_replay_channel, channel.name)
            }
            Text(caption, color = Color.White, maxLines = 1, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = .72f)).padding(horizontal = 5.dp))
        } else {
            // Buffering can start and stop during a seek. Keep it independent of the banner's layout and focus.
            val message = when {
                !unavailable -> status
                banner == LiveBanner.Hidden || banner.showingTools -> null
                status == R.string.live_tv_replay_ended -> status
                replay != null -> R.string.live_tv_no_replay
                else -> R.string.live_tv_unavailable
            }
            if (message != null) {
                Text(
                    text = stringResource(message),
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.align(Alignment.TopStart).padding(horizontal = 48.dp, vertical = 28.dp)
                        .background(Color.Black.copy(alpha = .78f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
            AnimatedVisibility(
                visible = banner != LiveBanner.Hidden && !banner.showingTools,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                NowPlayingBanner(
                    channel, logo, schedules, player, estimatedFps, !unavailable, playing, bannerState, detailScroll, recent, onRecall,
                    archiveDays, replay?.program, rewindUnavailable, pausedAt, pauseDelay, onReplay,
                    onNextProgram = { nextPositionMs = it },
                ) {
                    if (replay != null) onLive() else {
                        // Dropping a paused live TS buffer requires a new live connection.
                        bannerState.panel = LiveBanner.Info
                        liveSession++
                    }
                }
            }
            AnimatedVisibility(
                visible = banner.showingTools,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
            ) {
                player?.let { LivePlayerTools(bannerState, tracks, it) }
            }
        }
    }
}
