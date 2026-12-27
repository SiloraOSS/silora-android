package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.video.FixedFrameRateEstimator
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.koin.compose.koinInject
import org.siloserver.silo.common.livetv.LIVE_REWIND_STEP_MS
import org.siloserver.silo.common.livetv.LiveAudioTrackSelector
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.common.livetv.LiveTracks
import org.siloserver.silo.common.livetv.standardLiveRenderers
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveTvExperiment
import org.siloserver.silo.tv.data.preferences.TvRemoteShortcutsStore
import org.siloserver.silo.tv.dvr.DvrAiring
import org.siloserver.silo.tv.dvr.DvrController
import org.siloserver.silo.tv.dvr.DvrMedia
import org.siloserver.silo.tv.dvr.DvrRecording
import org.siloserver.silo.tv.dvr.DvrStatus
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
import org.siloserver.silo.tv.ui.screens.player.ProvideTvPlayerChrome
import org.siloserver.silo.updates.UpdatePlayback

internal class DvrPlayTarget(val recording: DvrRecording, val growing: Boolean, val damaged: Boolean)

/** Local playback never requests guide, Timeshift or catch-up media. The growing playlist
 * stays on the same timeline when the writer commits its last range. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun DvrPlayback(controls: DvrController, target: DvrPlayTarget, initial: Long, allowed: () -> Boolean, close: () -> Unit) {
    val id = target.recording.id
    val library by controls.library.collectAsStateWithLifecycle()
    val media = library.recordings[id]?.let { if (target.growing) it else target.recording }
    val airing = library.airing(id)
    if (media == null || airing == null || !media.playable || !controls.current) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val context = LocalContext.current
    val guide by koinInject<LiveTvExperiment>().guide.collectAsState()
    val shortcuts = koinInject<TvRemoteShortcutsStore>()
    val mappings by shortcuts.liveMappings.collectAsState(initial = remember(shortcuts) { shortcuts.currentLiveMappings })
    val state = remember(id) { LiveBannerState() }
    val focus = remember { FocusRequester() }
    val detailScroll = rememberScrollState()
    var tracks by remember { mutableStateOf(LiveTracks(Tracks.EMPTY)) }
    var estimatedFps by remember { mutableFloatStateOf(-1f) }
    var seekable by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(initial) }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var playing by remember { mutableStateOf(true) }
    var ended by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(controls, id) {
        if (!allowed() || !controls.current) return@LifecycleResumeEffect onPauseOrDispose { }
        failed = false
        buffering = true
        seekable = false
        estimatedFps = -1f
        tracks = LiveTracks(Tracks.EMPTY)
        val engine = ExoPlayer.Builder(context, standardLiveRenderers(context))
            .setTrackSelector(LiveAudioTrackSelector(context, guide.preferSurroundSound)).build()
        engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        val frameRate = FixedFrameRateEstimator { estimate -> estimatedFps = estimate }
        engine.setVideoFrameMetadataListener { presentationUs, _, _, _ -> frameRate.onNextFrame(presentationUs * 1000) }
        val handle = UpdatePlayback.track { true }
        // A growing writer publishes full parts up to its final commit. Its
        // last immutable index then belongs only to this playback session.
        val finalized by lazy { controls.runtime.repository.media(controls.owner, id) }
        val source = DvrMedia.source(controls.runtime.storage, airing.destination,
            snapshot = {
                val item = controls.library.value.recordings[id]
                when {
                    !controls.current || item == null -> null
                    !target.growing -> target.recording
                    item.summary == null -> item
                    else -> finalized?.takeIf { controls.current }
                }
            },
            active = { target.growing && controls.library.value.airing(id)?.active == true },
            recordingId = id)
        val events = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                failed = true
                state.hide()
                state.panel = LiveBanner.Info
            }
            override fun onEvents(player: Player, events: Player.Events) {
                seekable = player.isCurrentMediaItemSeekable && player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            }
            override fun onTracksChanged(current: Tracks) {
                tracks = LiveTracks(current)
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                playing = playWhenReady && !ended
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_ENDED) {
                    ended = true
                    playing = false
                    state.hide()
                    state.panel = LiveBanner.Controls
                }
            }
        }
        engine.addListener(events)
        engine.setAudioAttributes(AudioAttributes.DEFAULT, true)
        engine.setMediaSource(source, position)
        engine.playWhenReady = playing
        engine.prepare()
        player = engine
        onPauseOrDispose {
            if (engine.currentPosition > 0L || !buffering) position = engine.currentPosition.coerceAtLeast(0)
            // A shortened playback view must not erase a bookmark beyond a broken part.
            if (!target.damaged || target.recording.resumeMs < media.durationMs)
                controls.resume(id, if (ended) 0 else position)
            player = null
            engine.removeListener(events)
            engine.release()
            handle.close()
            playing = false
        }
    }
    DisposableEffect(Unit) { onDispose { player?.pause() } }
    LaunchedEffect(player) {
        val engine = player ?: return@LaunchedEffect
        var checkpoint = position
        while (isActive) {
            if (engine.playbackState == Player.STATE_READY || engine.playbackState == Player.STATE_ENDED) {
                position = engine.currentPosition.coerceAtLeast(0)
                if (!ended && kotlin.math.abs(position - checkpoint) >= 10_000L) {
                    if (!target.damaged || target.recording.resumeMs < media.durationMs) controls.resume(id, position)
                    checkpoint = position
                }
            }
            delay(250)
        }
    }

    val engine = player
    val available = engine != null && !failed
    val canPause = available && engine.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)
    val limit = if (available && seekable) (media.durationMs - 1L).coerceAtLeast(0L) else 0L
    fun seek(targetMs: Long) {
        if (engine == null || limit <= 0L) return
        position = targetMs.coerceIn(0L, limit)
        val replay = ended
        ended = false
        engine.seekTo(position)
        if (replay) {
            engine.play()
            playing = true
        }
    }
    fun playbackKey(code: Int) {
        if (engine == null || !canPause) return
        val play = when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> true
            KeyEvent.KEYCODE_MEDIA_PAUSE -> false
            else -> !playing
        }
        if (ended && play) seek(0) else engine.playWhenReady = play
    }
    fun actions() = dvrPlaybackActions(
        position, limit, canPause, guide.forwardSkip,
        playPause = { playbackKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) },
        currentPosition = { engine?.currentPosition ?: position }, seek = ::seek,
    )
    val hasTools = available && (guide.nerdStatistics || tracks.captions.isNotEmpty() || tracks.audio.size > 1 || tracks.video.size > 1)
    val panel = state.panel
    fun back() {
        if (state.panel == LiveBanner.Hidden) close() else state.back()
    }
    BackHandler(onBack = ::back)
    TvNavigationDialog(::back, DialogProperties(usePlatformDefaultWidth = false)) {
        LaunchedEffect(panel, hasTools, available) {
            if (panel == LiveBanner.Details) detailScroll.scrollTo(0)
            if (!hasTools && (panel == LiveBanner.Tools || panel == LiveBanner.Picker)) {
                state.panel = LiveBanner.Controls
            }
            if (panel.passive || panel == LiveBanner.Seek || panel == LiveBanner.Details ||
                panel.showingStatistics || !available) focus.requestFocus()
        }
        val remote = Modifier.livePlayerRemote(
            state, focus, detailScroll, autoHide = playing && !failed && !buffering,
            liveShortcutFor = mappings::getValue, onPlaybackKey = ::playbackKey,
            position = { engine?.currentPosition ?: position }, seekLimit = { limit }, onSeek = ::seek,
            hasTools = hasTools, hasStatistics = available,
            intercept = { key ->
                val action = when (key.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_REWIND -> actions().rewind
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> actions().forward
                    else -> null
                }
                if (key.action == KeyEvent.ACTION_DOWN && action != null && !key.isCanceled) {
                    if (state.panel.passive) state.panel = LiveBanner.Controls
                    action()
                }
                key.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND || key.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
            },
        )
        Box(Modifier.fillMaxSize().background(Color.Black).then(remote).semantics {
            onClick {
                state.panel = LiveBanner.Controls
                true
            }
        }) {
            AndroidView(
                factory = { PlayerView(it).apply { useController = false; isFocusable = false } },
                modifier = Modifier.fillMaxSize(),
                update = { it.player = engine; it.keepScreenOn = playing && !failed },
                onRelease = { it.player = null },
            )
            ProvideTvPlayerChrome {
                val message = when {
                    failed -> R.string.dvr_play_error
                    ended && panel == LiveBanner.Controls && state.control == LiveControl.PlayPause -> R.string.dvr_ended
                    buffering && airing.active && media.durationMs - position < 6_000 -> R.string.dvr_following
                    buffering -> R.string.dvr_loading_media
                    else -> null
                }
                LivePlayerMessage(message)
                AnimatedVisibility(
                    visible = panel != LiveBanner.Hidden && !panel.showingTools,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    enter = fadeIn(), exit = fadeOut(),
                ) {
                    DvrPlaybackBanner(
                        state, detailScroll, airing, media, target.damaged, position, limit, playing, actions(),
                        guide.forwardSkip, guide.showAudioCodec, engine, estimatedFps,
                    )
                }
                if (panel.showingStatistics && engine != null) {
                    LiveNerdStatistics(
                        player = engine, status = if (buffering) R.string.live_tv_buffering else null,
                        estimatedFps = estimatedFps,
                        modifier = Modifier.align(Alignment.TopEnd).padding(horizontal = 28.dp, vertical = 20.dp),
                    )
                }
                AnimatedVisibility(
                    visible = panel.showingTools && panel != LiveBanner.ShortcutStatistics,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    enter = fadeIn() + slideInVertically { it },
                    exit = fadeOut() + slideOutVertically { it },
                ) {
                    if (engine != null) LivePlayerTools(state, tracks, engine, nerdStatistics = guide.nerdStatistics)
                }
            }
        }
    }
}

internal fun dvrPlaybackActions(
    position: Long,
    limit: Long,
    canPause: Boolean,
    forwardSkip: LiveForwardSkip,
    playPause: () -> Unit,
    currentPosition: () -> Long,
    seek: (Long) -> Unit,
) = PlaybackActions(
    playPause = playPause.takeIf { canPause },
    rewind = if (limit > 0 && position > 0) ({ seek((currentPosition() - LIVE_REWIND_STEP_MS).coerceAtLeast(0)) }) else null,
    forward = if (position < limit) ({ seek((currentPosition() + forwardSkip.durationMs).coerceAtMost(limit)) }) else null,
    restart = if (limit > 0) ({ seek(0) }) else null,
)

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun DvrPlaybackBanner(
    state: LiveBannerState,
    detailScroll: ScrollState,
    airing: DvrAiring,
    media: DvrRecording,
    damaged: Boolean,
    position: Long,
    limit: Long,
    playing: Boolean,
    actions: PlaybackActions,
    forwardSkip: LiveForwardSkip,
    showAudioCodec: Boolean,
    player: ExoPlayer? = null,
    estimatedFps: Float = -1f,
) {
    // Guide airtime can include padding, gaps and material never saved. The marker and
    // remaining time must reflect the actual playable parts, including a growing edge.
    val duration = media.durationMs
    val elapsed = position.coerceIn(0L, duration)
    val remaining = stringResource(R.string.live_tv_minutes_left, (duration - elapsed + 59_999L) / 60_000L)
    val start = media.firstWrite ?: airing.start
    val readableEnd = if (damaged) media.parts.lastOrNull()?.let { it.start + it.durationMs / 1000 } else media.lastWrite
    val stop = readableEnd ?: (start + duration / 1000)
    val window = dvrWindow(start, stop)
    val status = if (damaged) DvrStatus.Partial else airing.status
    val marker = state.seekTarget?.takeIf { state.panel == LiveBanner.Seek }
    val program = airing.program
    PlaybackBanner(
        state = state, detailScroll = detailScroll,
        channelLabel = "${status.label()} · ${program.channel.name}",
        logo = program.channel.logo(),
        title = program.title,
        metadata = "${program.channel.source} · ${dvrDuration(duration)} · ${dvrBytes(media.bytes)}",
        description = program.description.takeIf { it.isNotBlank() },
        infoOnly = state.showingInfo(replay = true), info = "$window · $remaining",
        videoFormat = player?.videoFormat, audioFormat = player?.audioFormat,
        estimatedFps = estimatedFps, showAudioCodec = showAudioCodec,
        timeline = PlaybackTimeline(
            window, remaining, elapsed, duration, marker ?: elapsed, limit.takeIf { marker != null },
        ),
        playing = playing, forwardSkip = forwardSkip, actions = actions,
        isRecordingPlayback = true,
    )
}
