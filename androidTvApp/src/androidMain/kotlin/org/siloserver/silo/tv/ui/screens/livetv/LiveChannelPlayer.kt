package org.siloserver.silo.tv.ui.screens.livetv

import org.siloserver.silo.tv.dvr.DvrPage
import org.siloserver.silo.tv.dvr.DvrRuntime
import org.siloserver.silo.tv.dvr.DvrTicket
import org.siloserver.silo.tv.dvr.DvrViewing

import android.os.SystemClock
import android.view.ViewConfiguration
import android.widget.Toast
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.video.FixedFrameRateEstimator
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.siloserver.silo.common.livetv.AdaptiveBufferSpeed
import org.siloserver.silo.common.livetv.AdaptiveBufferTarget
import org.siloserver.silo.common.livetv.AdaptiveLiveAudio
import org.siloserver.silo.common.livetv.AdaptiveLiveBuffer
import org.siloserver.silo.common.livetv.ChannelLogo
import org.siloserver.silo.common.livetv.ChannelTrace
import org.siloserver.silo.common.livetv.ChannelTransport
import org.siloserver.silo.common.livetv.DEFAULT_REWIND_HISTORY_MINUTES
import org.siloserver.silo.common.livetv.GuideListings
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.GuideSchedules
import org.siloserver.silo.common.livetv.LiveAudioMonitor
import org.siloserver.silo.common.livetv.LiveAudioTrackSelector
import org.siloserver.silo.common.livetv.LiveBufferSize
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.common.livetv.LiveHls
import org.siloserver.silo.common.livetv.LiveLoadControl
import org.siloserver.silo.common.livetv.LiveLoadErrors
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.LivePlaybackBuffer
import org.siloserver.silo.common.livetv.LivePlaybackDelay
import org.siloserver.silo.common.livetv.LiveTile
import org.siloserver.silo.common.livetv.LiveTimeshift
import org.siloserver.silo.common.livetv.LiveTracks
import org.siloserver.silo.common.livetv.LiveTune
import org.siloserver.silo.common.livetv.MultiviewAccount
import org.siloserver.silo.common.livetv.MultiviewProblem
import org.siloserver.silo.common.livetv.MultiviewSources
import org.siloserver.silo.common.livetv.ProgramSeekRange
import org.siloserver.silo.common.livetv.ProgramSeekSource
import org.siloserver.silo.common.livetv.ReplayEvent
import org.siloserver.silo.common.livetv.ReplayMedia
import org.siloserver.silo.common.livetv.ReplayPreloader
import org.siloserver.silo.common.livetv.ReplayRequest
import org.siloserver.silo.common.livetv.ReplaySession
import org.siloserver.silo.common.livetv.ReplayWindow
import org.siloserver.silo.common.livetv.RewindStorage
import org.siloserver.silo.common.livetv.TimeshiftBuffer
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.common.livetv.XtreamConnections
import org.siloserver.silo.common.livetv.awaitContinuation
import org.siloserver.silo.common.livetv.awaitStart
import org.siloserver.silo.common.livetv.channelUri
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.livetv.folderRewindStorage
import org.siloserver.silo.common.livetv.forLivePlayback
import org.siloserver.silo.common.livetv.listings
import org.siloserver.silo.common.livetv.replayLoadControl
import org.siloserver.silo.common.livetv.seekLimit
import org.siloserver.silo.common.livetv.standardLiveRenderers
import org.siloserver.silo.common.livetv.timeshiftBytes
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.DEFAULT_PRELOAD_NEXT_REPLAY
import org.siloserver.silo.tv.data.preferences.LiveTvShortcutAction
import org.siloserver.silo.tv.data.preferences.TvRemoteButton
import org.siloserver.silo.tv.ui.screens.player.ProvideTvPlayerChrome
import org.siloserver.silo.tv.ui.screens.player.TvRemoteShortcutPressHandler
import org.siloserver.silo.tv.ui.screens.player.tvRemoteShortcutButton
import org.siloserver.silo.updates.UpdatePlayback

// Re-evaluate the same choice on OK in case Timeshift has evicted the start.
internal fun ProgramSeekRange.sourceForJump(offsetMs: Long): ProgramSeekSource? {
    source(offsetMs)?.let { return it }
    return if (offsetMs == 0L && program.canRequestArchive(archiveDays, nowMs / 1000)) {
        ProgramSeekSource.Archive
    } else null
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
    localTimeshift: Boolean,
    bufferSize: LiveBufferSize,
    playbackBuffer: LivePlaybackBuffer,
    adaptiveBuffering: Boolean,
    replay: ReplayRequest?,
    onReplay: (ReplayRequest) -> Unit,
    onLive: () -> Unit,
    adaptiveTarget: AdaptiveBufferTarget = AdaptiveBufferTarget.Default,
    adaptiveSpeed: AdaptiveBufferSpeed = AdaptiveBufferSpeed.Default,
    liveHls: Boolean = false,
    storageRewind: Boolean = false,
    rewindFolder: String? = null,
    rewindMinutes: Int = DEFAULT_REWIND_HISTORY_MINUTES,
    preloadNextReplay: Boolean = DEFAULT_PRELOAD_NEXT_REPLAY,
    forwardSkip: LiveForwardSkip = LiveForwardSkip.Thirty,
    preferSurroundSound: Boolean = false,
    showAudioCodec: Boolean = false,
    nerdStatistics: Boolean = false,
    debugLogging: Boolean = false,
    guideInactivityTimer: GuideInactivityTimer? = null,
    liveShortcutFor: (TvRemoteButton) -> LiveTvShortcutAction = { LiveTvShortcutAction.Default },
    searchOpen: Boolean = false,
    onSearch: () -> Unit = {},
    onSettings: (ReplayRequest?) -> Unit = {},
    verifiedConnections: Int? = null,
    multiview: LiveMultiview<LiveTile> = remember { LiveMultiview() },
    split: MultiviewControls = remember(multiview) { MultiviewControls(multiview) },
    multiviewSources: MultiviewSources? = null,
    profileSelectionRequired: StateFlow<Boolean>? = null,
    wake: LiveWakeSession? = null,
    onClearRecents: (() -> Unit)? = null,
    recordingChannel: LiveChannel = channel,
    onRecordingRelease: (DvrTicket?) -> Unit = {},
    onDelayedPlayback: (Boolean) -> Unit = {},
    hideSportsScores: Boolean = false,
    onStep: (Int) -> Unit,
) {
    val context = LocalContext.current
    val dvr by rememberUpdatedState(LocalDvr.current)
    fun viewerOwner() = if (profileSelectionRequired?.value == true || wake?.awaitingDestination() == true) null
        else dvr?.controls?.takeIf { it.current }?.owner
    val connections = DvrRuntime.current?.connections
    val isFull by rememberUpdatedState(fullscreen)
    val recordingRelease by rememberUpdatedState(onRecordingRelease)
    val http = remember { liveTvHttpClient() }
    val liveHttp = remember { http.forLivePlayback() }
    val focus = remember { FocusRequester() }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var activeTrace by remember { mutableStateOf<ChannelTrace?>(null) }
    var window by remember(channel.key, replay) { mutableStateOf(ReplayWindow()) }
    var activeReplay by remember(channel.key, replay) { mutableStateOf<ReplaySession?>(null) }
    var reconnectReplay by remember(channel.key, replay) { mutableStateOf<(() -> Unit)?>(null) }
    var status by remember(channel.key, replay) { mutableStateOf<Int?>(R.string.live_tv_tuning) }
    fun isUnavailable() = status == R.string.live_tv_unavailable || status == R.string.live_tv_replay_ended
    val banner = bannerState.panel
    val detailScroll = rememberScrollState()
    var rendered by remember(channel.key, replay) { mutableStateOf(false) }
    var videoPlaying by remember(channel.key, replay) { mutableStateOf(false) }
    var tracks by remember(channel.key, replay) { mutableStateOf(LiveTracks(Tracks.EMPTY)) }
    var openingKey by remember(bannerState) { mutableIntStateOf(AndroidKeyEvent.KEYCODE_UNKNOWN) }
    var interaction by remember { mutableIntStateOf(0) }
    var playing by remember(channel.key, replay) { mutableStateOf(replay?.paused != true) }
    var nextPositionMs by remember(channel.key, replay) { mutableStateOf<Long?>(null) }
    var estimatedFps by remember(channel.key, replay) { mutableFloatStateOf(-1f) }
    var liveSession by remember { mutableIntStateOf(0) }
    // Android can pause/resume the task just to deliver a new intent. Release
    // the old transport as usual, but a paused viewer must explicitly press Play.
    // The bookmark belongs to this tune only, never to a fresh app launch.
    var pausedPosition by remember(channel.key, replay, liveSession) { mutableStateOf<Long?>(null) }
    var timeshift by remember { mutableStateOf<TimeshiftBuffer?>(null) }
    var liveDelay by remember { mutableStateOf(LivePlaybackDelay()) }
    // Only viewer-initiated delays matter. The adaptive live buffer is normal viewing.
    val delayed = replay != null || (rendered && !playing) || liveDelay.manualAt(SystemClock.elapsedRealtime()) >= 1_000L
    SideEffect { onDelayedPlayback(delayed) }
    val scope = rememberCoroutineScope()
    val useStorage = localTimeshift && storageRewind && replay == null
    var storageFailed by remember(channel.key, useStorage, rewindFolder, rewindMinutes) { mutableStateOf(false) }
    val requestHls = liveHls && replay == null
    val canSplit by rememberUpdatedState(fullscreen && !searchOpen && replay == null && !requestHls)
    val verified by rememberUpdatedState(verifiedConnections)
    val sources by rememberUpdatedState(multiviewSources)
    // Extra players can survive promotion of a different primary.
    val currentChannel by rememberUpdatedState(channel)
    val recall by rememberUpdatedState(onRecall)
    LifecycleResumeEffect(split) {
        onPauseOrDispose { split.dispose() }
    }
    var usingHls by remember(channel.key, requestHls) { mutableStateOf(requestHls) }
    val useAdaptive = replay == null && adaptiveBuffering
    // The preloader survives only the handoff between recordings on this tune.
    val preloading = preloadNextReplay && replay != null
    val preloader = remember(provider, channel.key, bufferSize, preloading, preferSurroundSound) {
        if (preloading) ReplayPreloader(scope, preferSurroundSound) else null
    }
    if (preloader != null) LifecycleResumeEffect(preloader) {
        onPauseOrDispose { preloader.cancel("exit") }
    }
    var resumeAttempt by remember { mutableIntStateOf(0) }
    // The first tune can reach admission before the profile's DVR controller
    // attaches. Recheck once we know whose local recording it would be.
    var waitingForOwner by remember(channel.key, replay) { mutableStateOf(false) }
    LaunchedEffect(dvr, waitingForOwner) {
        if (waitingForOwner && viewerOwner() != null) {
            waitingForOwner = false
            resumeAttempt++
        }
    }
    // An active writer makes the provider count relevant to a new tune. Fetch it off the
    // main thread, then admit the viewer atomically with the current local reservations.
    var freshCounts by remember(provider, channel.key, replay, liveSession) { mutableStateOf<XtreamConnections?>(null) }
    LifecycleResumeEffect(provider, channel.key, replay, liveSession, localTimeshift, bufferSize, playbackBuffer,
        adaptiveTarget.takeIf { useAdaptive }, adaptiveSpeed.takeIf { useAdaptive },
        preferSurroundSound, requestHls, preloader, useStorage, rewindFolder, rewindMinutes, multiview,
        profileSelectionRequired, wake, resumeAttempt) {
        // The old navigation entry can resume before Compose sees a wake.
        // Popping it cancels this wait. Reusing it must preserve pausedPosition.
        if (wake != null && wake.awaitingDestination()) {
            val waiting = scope.launch {
                snapshotFlow { wake.awaitingDestination() }.first { !it }
                resumeAttempt++
            }
            return@LifecycleResumeEffect onPauseOrDispose { waiting.cancel() }
        }
        // onResume can precede the profile picker's first composition. Read the current
        // flag here. Only a retained route (e.g. a single unlocked profile) may retry.
        if (profileSelectionRequired?.value == true) {
            val waiting = scope.launch {
                profileSelectionRequired.first { !it }
                liveSession++
            }
            return@LifecycleResumeEffect onPauseOrDispose { waiting.cancel() }
        }
        // A promoted tile already owns its socket. Transfer it before any
        // new-reader check, otherwise a full provider can reject its own
        // still-open stream. A failed claim closes the old tile and must
        // use the same fresh admission checks as any other new tune.
        val promoted = split.claim(channel.key)
        val counts = freshCounts
        freshCounts = null
        if (promoted == null && connections?.hasWriter(channel.key, provider) == true && counts == null) {
            status = R.string.live_tv_tuning
            val request = scope.launch {
                try {
                    freshCounts = provider.connections(verified)
                    resumeAttempt++
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    status = R.string.dvr_connection_busy
                }
            }
            return@LifecycleResumeEffect onPauseOrDispose { request.cancel() }
        }
        val requestingOwner = viewerOwner()
        if (promoted == null && connections?.canTune(channel.key, provider, verified, live = replay == null,
                counts = counts, owner = requestingOwner) == false) {
            waitingForOwner = requestingOwner == null
            status = R.string.dvr_connection_busy
            return@LifecycleResumeEffect onPauseOrDispose { }
        }
        usingHls = requestHls
        nextPositionMs = null
        liveDelay = LivePlaybackDelay()
        status = R.string.live_tv_tuning
        rendered = false
        videoPlaying = false
        tracks = LiveTracks(Tracks.EMPTY)
        val item = MediaItem.fromUri(channelUri)
        val budget = tvPlaybackBudget(context)
        // Budget for the TS ring even if it is only needed on HLS fallback.
        val capacity = if (localTimeshift && replay == null) timeshiftBytes(budget) else 0
        val loadControl = promoted?.loadControl ?: if (replay != null) replayLoadControl(budget, bufferSize)
            else LiveLoadControl(bufferSize, budget - capacity)
        val historyMs = loadControl.getBackBufferDurationUs(PlayerId.UNSET) / 1000L
        val adaptiveAudio = promoted?.adaptiveAudio ?: if (useAdaptive) AdaptiveLiveAudio(context) else null
        val prepared = preloader?.take(replay)
        val engine = promoted?.player ?: prepared?.player ?: run {
            val builder = ExoPlayer.Builder(context, adaptiveAudio ?: standardLiveRenderers(context))
            builder.setTrackSelector(LiveAudioTrackSelector(context, preferSurroundSound))
                .setLoadControl(loadControl).build()
        }
        val tune = LiveTune(scope, multiview) {
            promoted?.rewind?.release()
            timeshift?.release()
            timeshift = null
            engine.release()
        }
        // A mapped hold needs counters from the start of the tune, even when
        // the Player tools button is hidden. Keep logging independent.
        val collectStats = nerdStatistics || TvRemoteButton.entries.any {
            liveShortcutFor(it) == LiveTvShortcutAction.NerdStatistics
        }
        val trace = promoted?.trace ?: prepared?.media?.trace ?: ChannelTrace.create(replay == null, debugLogging, collectStats)
        activeTrace = trace
        val audio = promoted?.audio ?: if (useAdaptive || trace != null) LiveAudioMonitor(trace).also { engine.addAnalyticsListener(it) } else null
        trace?.configuration(bufferSize, playbackBuffer.takeIf { replay == null })
        engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
            .apply { if (promoted != null) setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false) }
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        val heldPosition = pausedPosition
        var awaitingPlay = heldPosition != null && promoted == null && prepared == null
        val session = replay?.let {
            val request = if (heldPosition != null) it.copy(positionMs = heldPosition) else it
            ReplaySession(
                scope, engine, tune, request, historyMs, trace, preloader, prepared?.media,
                current = { player === engine },
                changingProgram = { nextPositionMs != null },
                source = { nextWindow, openedAt ->
                    reconnectReplay = null
                    rendered = false
                    window = nextWindow
                    ReplayMedia(http, provider, channel, request.program, nextWindow, openedAt, trace, item)
                },
                onEvent = { event ->
                    when (event) {
                        ReplayEvent.Live -> onLive()
                        ReplayEvent.Next -> nextPositionMs = 0L
                        ReplayEvent.Reconnecting -> status = R.string.live_tv_reconnecting
                        ReplayEvent.Skipping -> status = R.string.live_tv_recovery_skip
                        is ReplayEvent.Interrupted -> {
                            status = if (event.ended) R.string.live_tv_replay_ended else R.string.live_tv_unavailable
                            reconnectReplay = event.reconnect
                        }
                    }
                },
            )
        }

        fun schedulePreload() {
            val loader = preloader ?: return
            session?.schedulePreload(
                archiveDays, budget, next = { schedules.nextReplay(channel, it, archiveDays) },
            ) { next, now, limit ->
                val media = ReplayMedia(http, provider, channel, next, ReplayWindow(), now,
                    ChannelTrace.create(false, debugLogging, collectStats), item, limit)
                // The optional catch-up preload can wait for normal admission at handoff.
                if (connections?.hasWriter(channel.key, provider) == true) media.transport.cancel()
                else loader.prepare(context, media, budget, bufferSize)
            }
        }

        fun newAdaptiveBuffer() = if (useAdaptive) {
            AdaptiveLiveBuffer(bufferSize.durationMs, adaptiveTarget, adaptiveSpeed)
        } else null

        var adaptive: AdaptiveLiveBuffer? = null
        fun updateBufferSpeed(playingLive: Boolean) {
            val buffer = adaptive ?: return
            val speed = buffer.speed
            buffer.observe(engine, playingLive && multiview.extra == null && audio?.canChangeSpeed == true, usingHls)
            trace?.averageAheadMs = buffer.averageAheadMs
            val extraDelay = buffer.takeDelayMs()
            if (extraDelay > 0L) liveDelay = liveDelay.copy(adaptiveMs = liveDelay.adaptiveMs + extraDelay)
            if (speed != buffer.speed) {
                engine.setPlaybackSpeed(buffer.speed)
                trace?.sample("adaptive speed=${buffer.speed}", engine)
            }
        }

        fun storageFor(connection: ChannelTransport): RewindStorage? {
            val storage = if (!useStorage || storageFailed) null else folderRewindStorage(
                context = context,
                folder = rewindFolder.orEmpty(),
                minutes = rewindMinutes,
                onFailure = {
                    scope.launch {
                        if (tune.transport === connection && player === engine) {
                            storageFailed = true
                            Toast.makeText(context, R.string.live_tv_storage_rewind_fallback, Toast.LENGTH_LONG).show()
                        }
                    }
                },
                trace = trace,
            )
            if (storage != null) trace?.rewind("memoryBytes=$capacity")
            return storage
        }
        fun openLive() {
            tune.disconnect()
            adaptive = newAdaptiveBuffer()
            rendered = false
            window = ReplayWindow()
            trace?.window = window
            if (usingHls) {
                val hls = LiveHls(liveHttp, provider.streamUrl(channel, hls = true), trace)
                tune.attach(hls)
                trace?.hls = true
                trace?.sample("live-hls", engine)
                // Use the playlist's live start position, never window position zero.
                engine.setMediaSource(hls.source())
                engine.prepare()
                return
            }
            trace?.hls = false
            val connection = ChannelTransport(liveHttp, provider.streamUrl(channel), trace, live = true)
            tune.attach(connection)
            val factory = if (capacity > 0) {
                val storage = storageFor(connection)
                val source = LiveTimeshift(connection.createDataSource(), scope, capacity, storage)
                timeshift = source.buffer
                ProgressiveMediaSource.Factory(DataSource.Factory { source }, source.extractors())
            } else {
                if (useStorage && !storageFailed) {
                    storageFailed = true
                    Toast.makeText(context, R.string.live_tv_storage_rewind_unavailable, Toast.LENGTH_LONG).show()
                }
                ProgressiveMediaSource.Factory(connection)
            }
            val media = factory.setLoadErrorHandlingPolicy(LiveLoadErrors).createMediaSource(item)
            engine.setMediaSource(media, 0L)
            trace?.sample("window startMs=${window.startMs}", engine)
            engine.prepare()
        }

        var liveReady = false
        var startJob: Job? = null
        var localSeek = false
        var tunedAtMs = 0L
        var waitingForStart = promoted == null && replay == null && playbackBuffer != LivePlaybackBuffer.None

        fun startAfterDelay() {
            startJob = scope.launch {
                tune.awaitOpen()
                val reached = playbackBuffer.awaitStart(tunedAtMs) { engine.totalBufferedDuration }
                if (playbackBuffer == LivePlaybackBuffer.Smart) {
                    trace?.sample(if (reached) "smart-ready" else "smart-deadline", engine)
                }
                if (player !== engine || engine.playerError != null) return@launch
                waitingForStart = false
                if (engine.playbackState == Player.STATE_READY) status = null
                engine.play()
            }
        }

        fun recoverLive(temporary: Boolean, problem: MultiviewProblem? = null) {
            if (tune.transport == null) return
            if (split.losingPrimary(channel, recall, problem)) return
            updateBufferSpeed(false)
            adaptive = null
            val waitMs = tune.recover(temporary, problem, SystemClock.elapsedRealtime(), releaseSource = { failed ->
                if (failed === promoted?.transport) promoted.rewind?.release()
                timeshift?.release()
                timeshift = null
                trace?.endStall()
                if (failed is LiveHls) {
                    usingHls = false
                    trace?.sample("fallback-mpeg-ts", engine)
                }
            }) {
                if (player !== engine) return@recover
                liveReady = false
                localSeek = false
                liveDelay = LivePlaybackDelay().withPlaying(engine.playWhenReady || waitingForStart, SystemClock.elapsedRealtime())
                trace?.retry()
                trace?.begin("live-retry", 0L)
                tune.start { openLive() }
                // A retry belongs to this tune. Only wait out the original deadline.
                if (waitingForStart) startAfterDelay()
            }
            status = if (waitMs == null) {
                trace?.sample(if (temporary) "exhausted" else "permanent", engine)
                R.string.live_tv_unavailable
            } else {
                trace?.sample("reconnect waitMs=$waitMs", engine)
                R.string.live_tv_reconnecting_live
            }
        }

        fun openInitialStream() {
            tune.start {
                tunedAtMs = SystemClock.elapsedRealtime()
                if (session == null) openLive() else session.start()
            }
        }

        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (preloader != null && (events.contains(Player.EVENT_IS_LOADING_CHANGED) ||
                    events.contains(Player.EVENT_IS_PLAYING_CHANGED))) schedulePreload()
            }
            override fun onRenderedFirstFrame() {
                trace?.firstFrame()
                trace?.sample("frame", engine)
                rendered = true
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                videoPlaying = isPlaying
                if (replay == null) tune.playingChanged(isPlaying, SystemClock.elapsedRealtime())
                if (!isPlaying && engine.playbackState != Player.STATE_ENDED) session?.cancelPreload("interrupted")
                if (!isPlaying) updateBufferSpeed(false)
                if (isPlaying) trace?.sample("playing", engine)
            }
            override fun onTracksChanged(current: Tracks) {
                tracks = LiveTracks(current)
            }
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                // A new seek takes priority over a scheduled retry at the old position.
                if (reason != Player.DISCONTINUITY_REASON_SEEK) return
                session?.cancelPreload("seek")
                if (replay == null) {
                    updateBufferSpeed(false)
                    localSeek = engine.playbackState == Player.STATE_BUFFERING
                    if (timeshift != null || usingHls) trace?.begin("local-seek", newPosition.positionMs)
                    return
                }
                session?.onSeek(newPosition.positionMs)
            }
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        if (replay == null) {
                            liveReady = true
                            localSeek = false
                        }
                        trace?.endStall()
                        trace?.sample("ready", engine)
                        if (session?.onReady() == false) return
                        if (!waitingForStart) status = null
                    }
                    Player.STATE_BUFFERING -> {
                        trace?.sample("buffering", engine)
                        session?.onBuffering(rendered)
                        status = when {
                            status == R.string.live_tv_reconnecting_live -> status
                            status == R.string.live_tv_reconnecting -> status
                            status == R.string.live_tv_recovery_skip -> status
                            session?.retrying == true -> R.string.live_tv_reconnecting
                            localSeek -> R.string.live_tv_seeking
                            liveReady && !waitingForStart -> {
                                trace?.startStall()
                                R.string.live_tv_buffering
                            }
                            else -> R.string.live_tv_tuning
                        }
                    }
                    Player.STATE_ENDED -> {
                        startJob?.cancel()
                        trace?.endStall()
                        trace?.sample("end", engine)
                        val played = rendered
                        rendered = false
                        if (session == null) recoverLive(temporary = true) else session.onEnded(played)
                    }
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (awaitingPlay && playWhenReady) {
                    awaitingPlay = false
                    status = R.string.live_tv_tuning
                    openInitialStream()
                    if (waitingForStart) {
                        engine.pause()
                        startAfterDelay()
                        return
                    }
                }
                if (replay == null) liveDelay = liveDelay.withPlaying(playWhenReady, SystemClock.elapsedRealtime())
                playing = playWhenReady
            }
            override fun onPlayerError(error: PlaybackException) {
                session?.cancelPreload("error")
                startJob?.cancel()
                trace?.endStall()
                if (tune.transport?.reportedFailure != true) trace?.playerError(error.errorCode)
                trace?.sample("error code=${error.errorCode}", engine)
                when {
                    replay == null && timeshift?.expired == true -> liveSession++
                    // Android can reclaim the original decoder instead of
                    // rejecting the new one. Recover the original alone.
                    multiview.extra != null &&
                        error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED ->
                        recoverLive(true, MultiviewProblem.Resources)
                    adaptiveAudio?.retryWithoutDecode(error) == true -> {
                        trace?.sample("fallback-audio", engine)
                        recoverLive(true)
                    }
                    session == null -> recoverLive(tune.canRetry(error.errorCode))
                    else -> session.onError(rendered, error)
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
        // One tune spans preview and full screen. Adding a tile must not
        // restart this effect or replace the primary player or rewind ring.
        if (replay == null && !requestHls && loadControl is LiveLoadControl) {
            multiview.begin(channel.key, scope,
                ready = { canSplit && rendered && engine.isPlaying && tune.transport is ChannelTransport },
                source = { playlist ->
                    val catalog = sources
                    when {
                        catalog != null -> catalog.account(playlist)
                        playlist == channel.playlist -> MultiviewAccount(playlist, verified, provider.knownLimit) {
                            provider.connections(verified)
                        }
                        else -> null
                    }
                },
                capacity = {
                    if (sources == null) 2 else loadControl.tileCapacity(context, engine.videoFormat?.sampleMimeType)
                },
                open = open@{ other, failed ->
                    val target = if (other.playlist == channel.playlist) provider
                        else sources?.provider(other.playlist) ?: return@open null
                    if (connections?.canTune(other.key, target, sources?.cap(other.playlist), addingTile = true, owner = viewerOwner(),
                            counts = multiview.slots.firstOrNull { it.channel.key == other.key }?.admission) == false) {
                        failed(MultiviewProblem.Full)
                        return@open null
                    }
                    updateBufferSpeed(false)
                    LiveTile.open(context, liveHttp, target, other, loadControl, engine, capacity > 0, useAdaptive,
                        preferSurroundSound,
                        ChannelTrace.create(true, debugLogging, collectStats)) { problem ->
                        split.losingExtra(currentChannel, other.key)
                        failed(problem)
                    }
                },
            )
        }
        val initialTarget = heldPosition ?: replay?.positionMs ?: 0L
        if (promoted == null) trace?.begin("initial", initialTarget)
        if (promoted != null) {
            tune.attach(promoted.transport)
            timeshift = promoted.rewind?.promote(scope, capacity, storageFor(promoted.transport))
            adaptive = newAdaptiveBuffer()
            liveReady = true
            rendered = true
            videoPlaying = engine.isPlaying
            tracks = LiveTracks(engine.currentTracks)
            status = null
            if (split.active) bannerState.hide()
        } else if (awaitingPlay) {
            status = R.string.live_tv_stats_paused
            bannerState.panel = LiveBanner.Controls
        } else if (prepared == null) {
            openInitialStream()
        } else {
            tune.attach(prepared.media.transport)
            window = prepared.media.window
            trace?.window = window
            engine.setMediaSource(prepared.source, 0L)
            engine.prepare()
        }
        activeReplay = session
        player = engine
        if (!awaitingPlay) {
            if (waitingForStart) startAfterDelay()
            else if (replay?.paused != true) engine.play()
        }
        if (promoted != null) split.onPromoted()
        val pacing = if (!useAdaptive) null else scope.launch {
            while (true) {
                delay(1_000L)
                updateBufferSpeed(engine.isPlaying)
            }
        }
        val sampling = if (trace?.logging != true) null else scope.launch {
            while (true) {
                delay(5_000L)
                trace.sample("sample", engine)
            }
        }
        // The same owner covers preview, full screen and Multiview, including
        // pauses, startup buffering and backoff between reconnect attempts.
        // Count the same tune across preview/full screen and include any pending Multiview
        // admissions. Media3 and the reservation table share the main thread.
        val viewer = connections?.track {
            buildList {
                val owner = viewerOwner()
                val limit = listOfNotNull(verified, provider.knownLimit, sources?.cap(channel.playlist)).minOrNull()
                if (!isUnavailable()) {
                    val kind = if (isFull) DvrViewing.Kind.Primary else DvrViewing.Kind.Preview
                    add(DvrViewing(owner, channel.key, provider, limit, kind, live = replay == null, name = channel.name) { ticket ->
                        if (!split.releaseForRecording(channel, channel.key, recall)) recordingRelease(ticket)
                    })
                }
                if (preloader?.hasPending == true) {
                    add(DvrViewing(owner, channel.key, provider, limit, DvrViewing.Kind.Preload, live = false) {
                        preloader.cancel("recording")
                    })
                }
                for (slot in multiview.slots) {
                    val key = slot.channel.key
                    val target = if (key.playlist == channel.playlist) provider else sources?.provider(key.playlist) ?: continue
                    add(DvrViewing(owner, key, target, sources?.cap(key.playlist), DvrViewing.Kind.Tile,
                        pending = slot.tile == null, name = slot.channel.name) {
                        split.releaseForRecording(channel, key, recall)
                    })
                }
            }
        }
        val registration = UpdatePlayback.track { !isUnavailable() || multiview.slots.any { it.tile != null } }
        onPauseOrDispose {
            if (!awaitingPlay) {
                pausedPosition = if (!waitingForStart && !engine.playWhenReady && !isUnavailable()) {
                    if (replay == null) 0L else session?.recoveryPositionMs ?: initialTarget
                } else null
            }
            viewer?.close()
            registration.close()
            session?.close()
            startJob?.cancel()
            pacing?.cancel()
            sampling?.cancel()
            trace?.finish()
            activeTrace = null
            engine.removeListener(listener)
            activeReplay = null
            reconnectReplay = null
            tune.close()
            prepared?.manager?.release()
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
            val request = next.awaitContinuation(offset) { player === engine && engine.playWhenReady }
            if (player !== engine || nextPositionMs != offset) return@LaunchedEffect
            if (request == null) {
                onLive()
                return@LaunchedEffect
            }
            if (engine.playbackState == Player.STATE_ENDED) preloader?.continueWith(request, archiveDays)
            onReplay(request)
        }
    }
    val tuningLive = replay == null && (status == R.string.live_tv_tuning || status == R.string.live_tv_reconnecting_live)
    val showingVideo = rendered && !tuningLive
    guideInactivityTimer?.Countdown(previewPlaying = showingVideo && videoPlaying)
    LaunchedEffect(fullscreen, channel.key, replay, showingVideo) {
        if (fullscreen && showingVideo) onWatched()
    }
    LaunchedEffect(canSplit) {
        if (!canSplit) split.exit()
    }
    LaunchedEffect(fullscreen, searchOpen, channel.key, replay, banner, split.modal, split.active) {
        if (banner == LiveBanner.Details) detailScroll.scrollTo(0)
        if (!fullscreen) {
            if (!tuningLive) player?.play()
        }
        else if (!searchOpen && (banner.passive ||
            banner == LiveBanner.Seek || banner == LiveBanner.Details || banner.showingStatistics)) focus.requestFocus()
    }
    LaunchedEffect(nerdStatistics, banner) {
        if (!nerdStatistics && banner == LiveBanner.Statistics) bannerState.back()
    }
    // A blocked preview has no engine to promote. Retry admission on promotion
    // and offer the owner's local copy instead of opening a second live reader.
    LaunchedEffect(fullscreen, channel.key, replay, status == R.string.dvr_connection_busy) {
        if (!fullscreen || status != R.string.dvr_connection_busy) return@LaunchedEffect
        val active = dvr?.controls?.takeIf { it.current }?.library?.value?.airings?.firstOrNull {
            it.active && it.program.channel.id == channel.id && it.program.channel.playlist == channel.playlist
        }
        if (active != null && replay == null) dvr?.page = DvrPage.Details(active.id)
        else if (connections?.hasWriter(channel.key, provider) != true) resumeAttempt++
    }
    val unavailable = isUnavailable()
    // Open controls once per interruption so Back can still dismiss them.
    LaunchedEffect(unavailable, reconnectReplay, fullscreen, searchOpen, bannerState) {
        if (!fullscreen || searchOpen || !unavailable) return@LaunchedEffect
        if (reconnectReplay != null && bannerState.panel.passive) {
            bannerState.panel = LiveBanner.Controls
        } else if (bannerState.panel == LiveBanner.Hidden) {
            bannerState.panel = LiveBanner.Info
        }
    }
    LaunchedEffect(bannerState, banner, status, playing, interaction) {
        if (fullscreen && status == null && playing) {
            val timeout = when (banner) {
                LiveBanner.Hidden, LiveBanner.Seek, LiveBanner.Picker, LiveBanner.Statistics, LiveBanner.ShortcutStatistics -> return@LaunchedEffect
                LiveBanner.Details -> 20_000L
                LiveBanner.Recent, LiveBanner.Tools -> 12_000L
                else -> 5_000L
            }
            delay(timeout)
            bannerState.hide()
        }
    }
    // The D-pad and the banner must use the same schedule, including any EPG assignment.
    val bannerVisible = remember(bannerState) { MutableTransitionState(false) }
    bannerVisible.targetState = fullscreen && !searchOpen && banner != LiveBanner.Hidden && !banner.showingTools
    val listings = if (bannerVisible.targetState || bannerVisible.currentState || banner.showingTools && replay == null && dvr != null) {
        schedules.listings(channel, archiveDays, checkArchiveAt = bannerState.previousArchiveAt)
    } else GuideListings(emptyList(), null)
    val broadcasts = if (schedules.providerOnly && schedules.assignment(channel) == null) listings.api?.programs.orEmpty() else listings.programs
    val hlsRewind = usingHls && localTimeshift
    fun behindLiveMs() = liveDelay.manualAt(SystemClock.elapsedRealtime())
    fun programRange(program: GuideProgram): ProgramSeekRange {
        val nowMs = System.currentTimeMillis()
        val engine = player
        if (replay != null || engine == null || !engine.isCurrentMediaItemSeekable ||
            !engine.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        ) return ProgramSeekRange(program, nowMs, null, archiveDays, adaptiveDelayMs = liveDelay.adaptiveMs)

        val behind = liveDelay.totalAt(SystemClock.elapsedRealtime())
        val position = engine.currentPosition
        val origin = nowMs - behind - position
        val retained = if (hlsRewind) (0L until engine.duration).takeUnless { it.isEmpty() }
            else timeshift?.seekablePositions(position, behind)
        return ProgramSeekRange(program, nowMs, retained?.let { origin + it.first }, archiveDays,
            retained?.let { origin + it.last } ?: nowMs, adaptiveDelayMs = liveDelay.adaptiveMs)
    }
    fun seekLocal(target: Long, behind: Long) {
        liveDelay = liveDelay.afterSeek(behind, SystemClock.elapsedRealtime())
        player?.seekTo(target)
    }
    fun returnToLive() {
        if (replay != null) onLive() else {
            // Dropping a paused live TS buffer requires a new live connection.
            bannerState.panel = LiveBanner.Info
            liveSession++
        }
    }
    fun seekProgram(range: ProgramSeekRange, offset: Long) {
        val engine = player ?: return
        if (unavailable || tuningLive || nextPositionMs != null) return
        val program = range.program
        val behind = range.behindLiveMs(offset)
        val delay = behindLiveMs()
        val target = engine.currentPosition + delay - behind
        fun retained() = if (hlsRewind) target in 0L until engine.duration
            else timeshift?.contains(target, behind + liveDelay.adaptiveMs) == true
        val preferred = range.sourceForJump(offset)
        // The writer can evict the oldest packet between sampling and committing.
        val source = if (preferred == ProgramSeekSource.Local && !retained()) {
            range.copy(oldestLocalMs = null).sourceForJump(offset)
        } else preferred
        when (source) {
            ProgramSeekSource.Live -> {
                if (delay > 0L) {
                    if (retained()) {
                        seekLocal(target, 0L)
                        engine.play()
                    } else returnToLive()
                }
            }
            ProgramSeekSource.Local -> seekLocal(target, behind)
            ProgramSeekSource.Archive -> {
                preloader?.cancel("program")
                onReplay(program.continueAt(offset, range.nowMs / 1000, paused = !engine.playWhenReady))
            }
            null -> Unit
        }
    }
    fun seekLimit(): Long {
        val engine = player ?: return 0L
        if (!engine.isCurrentMediaItemSeekable || !engine.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return 0L
        val recorded = window.duration(engine.duration, engine.bufferedPosition)
        return replay?.program?.seekLimit(recorded, clockSeconds(), window.position(engine.currentPosition)) ?: 0L
    }
    // An interrupted replay no longer counts as an open connection. A recording may
    // have taken its place while the viewer was deciding whether to reconnect.
    var validatingReplay by remember(channel.key, replay) { mutableStateOf(false) }
    fun resumeReplay(action: () -> Unit) {
        val engine = player ?: return
        if (!isUnavailable() || connections?.hasWriter(channel.key, provider) != true) {
            action()
            return
        }
        if (validatingReplay) return
        validatingReplay = true
        val session = activeReplay
        val offered = reconnectReplay
        scope.launch {
            val counts = try {
                provider.connections(verified)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            } finally {
                validatingReplay = false
            }
            if (player !== engine || activeReplay !== session || reconnectReplay !== offered ||
                profileSelectionRequired?.value == true || wake?.awaitingDestination() == true) return@launch
            if (!connections.hasWriter(channel.key, provider) ||
                counts != null && connections.canTune(channel.key, provider, verified, live = false, counts = counts,
                    owner = viewerOwner())) {
                action()
            } else dvr?.blocked = true
        }
    }
    fun seekReplay(target: Long) {
        resumeReplay {
            if (status == R.string.live_tv_recovery_skip) status = R.string.live_tv_tuning
            activeReplay?.seek(target)
        }
    }
    val windowInfo = LocalWindowInfo.current
    val shortcutEligible by rememberUpdatedState {
        fullscreen && !searchOpen && windowInfo.isWindowFocused && bannerState.panel.passive &&
            !split.active && !split.modal
    }
    val shortcutFor by rememberUpdatedState(liveShortcutFor)
    // Buttons with a long-press shortcut defer the short press until release.
    val shortPress by rememberUpdatedState<(Int) -> Unit> { code ->
        val switchChannel = replay == null && bannerState.panel.passive
        when {
            switchChannel && code == AndroidKeyEvent.KEYCODE_DPAD_UP -> onStep(1)
            switchChannel && code == AndroidKeyEvent.KEYCODE_DPAD_DOWN -> onStep(-1)
            else -> bannerState.panel = LiveBanner.Controls
        }
    }
    fun handlePlaybackKey(code: Int) {
        val engine = player ?: return
        if (unavailable || tuningLive || !engine.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) return
        when (code) {
            AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> engine.play()
            AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> engine.pause()
            AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (engine.playWhenReady) engine.pause() else engine.play()
        }
    }
    val shortcutHold by rememberUpdatedState<(LiveTvShortcutAction) -> Unit> { action ->
        interaction++
        when (action) {
            LiveTvShortcutAction.Default, LiveTvShortcutAction.None -> Unit
            LiveTvShortcutAction.PreviousChannel -> recent.firstOrNull()?.let(onRecall)
            LiveTvShortcutAction.ChannelUp -> onStep(1)
            LiveTvShortcutAction.ChannelDown -> onStep(-1)
            LiveTvShortcutAction.ProgramDetails ->
                bannerState.panel = if (replay == null) LiveBanner.Info else LiveBanner.ReplayInfo
            LiveTvShortcutAction.RecentChannels -> recent.firstOrNull()?.let {
                bannerState.recentFocus = RecentFocus.Station(it.key)
                bannerState.panel = LiveBanner.Recent
            }
            LiveTvShortcutAction.PlayerTools -> if (player != null) bannerState.panel = LiveBanner.Tools
            LiveTvShortcutAction.NerdStatistics -> if (player != null && activeTrace != null) {
                bannerState.panel = LiveBanner.ShortcutStatistics
            }
            LiveTvShortcutAction.PlayPause -> handlePlaybackKey(AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
    }
    val shortcutPresses = remember(scope) {
        TvRemoteShortcutPressHandler(
            scope = scope,
            holdTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong(),
            isEligible = { shortcutEligible() },
            actionFor = { button -> shortcutFor(button).resolve(button) },
            onTap = { shortPress(it) },
            onHold = { shortcutHold(it) },
            buttonFor = { if (it == AndroidKeyEvent.KEYCODE_BUTTON_A) TvRemoteButton.Select else tvRemoteShortcutButton(it) },
        )
    }
    LifecycleResumeEffect(shortcutPresses, channel.key, replay) {
        onPauseOrDispose { shortcutPresses.cancelPending() }
    }
    LaunchedEffect(fullscreen, searchOpen, replay, bannerState, banner, windowInfo.isWindowFocused) {
        if (!shortcutEligible()) shortcutPresses.cancelPending()
    }
    val remote = if (fullscreen && !searchOpen) Modifier.onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        if (multiviewSources != null && split.handle(key, channel, onRecall)) return@onPreviewKeyEvent true
        if (status == R.string.dvr_connection_busy && (key.keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER ||
                key.keyCode == AndroidKeyEvent.KEYCODE_ENTER || key.keyCode == AndroidKeyEvent.KEYCODE_MEDIA_PLAY)) {
            if (key.action == AndroidKeyEvent.ACTION_UP && !key.isCanceled) resumeAttempt++
            return@onPreviewKeyEvent true
        }
        if (shortcutPresses.dispatch(key.keyCode, key.action, key.repeatCount, key.downTime, key.eventTime, key.isCanceled)) {
            return@onPreviewKeyEvent true
        }
        val down = key.action == AndroidKeyEvent.ACTION_DOWN
        val first = down && key.repeatCount == 0
        val code = key.keyCode
        when (code) {
            AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, AndroidKeyEvent.KEYCODE_MEDIA_PLAY,
            AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> {
                // Own the entire press. Otherwise Android can send it to the library
                // media session, which can take audio focus away from Live TV.
                if (first && !key.isCanceled) {
                    interaction++
                    handlePlaybackKey(code)
                }
                true
            }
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
                // Consume the entire opening press, including repeats after focus moves.
                if (first) {
                    if (openingKey == code) openingKey = AndroidKeyEvent.KEYCODE_UNKNOWN
                    if (panel.passive) {
                        openingKey = code
                        shortPress(code)
                    }
                }
                if (openingKey == code) {
                    if (!down) openingKey = AndroidKeyEvent.KEYCODE_UNKNOWN
                    return@onPreviewKeyEvent true
                }
                when {
                    panel.passive || panel.showingStatistics -> true
                    panel == LiveBanner.Picker -> false
                    code == AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                        if (first) {
                            if (panel == LiveBanner.Controls && replay == null && !unavailable && !tuningLive) {
                                val behind = behindLiveMs()
                                val at = (System.currentTimeMillis() - liveDelay.adaptiveMs - behind) / 1000L
                                val show = broadcasts.firstOrNull { at in it.start until it.end }
                                    ?: listings.programs.firstOrNull { at in it.start until it.end }
                                val range = show?.let(::programRange)
                                    ?: listings.timeshiftHour(at, broadcasts, ::programRange)
                                if (range != null) bannerState.beginLiveSeek(range, behind, hourly = show == null)
                                else bannerState.up(0, 0)
                            } else bannerState.up(window.position(player?.currentPosition ?: 0L), seekLimit())
                        }
                        true
                    }
                    code == AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (first) bannerState.down(recent.firstOrNull()?.key)
                        true
                    }
                    panel == LiveBanner.Seek -> {
                        val range = bannerState.seekSpan?.let(::programRange)
                        val limit = range?.last ?: seekLimit()
                        if (down && (right || code == AndroidKeyEvent.KEYCODE_DPAD_LEFT)) {
                            bannerState.moveMarker(if (right) 1 else -1, key.repeatCount, limit, range)
                        } else if (first && (limit > 0 || bannerState.seekHour != null)) {
                            // If the entire pinned hour expired, OK still closes the marker.
                            openingKey = code
                            val target = range?.let(bannerState::liveMarker) ?: bannerState.seekTarget
                            bannerState.back()
                            if (range != null) {
                                if (range.canSeek && target != null) seekProgram(range, target)
                            } else target?.let { seekReplay(it.coerceAtMost(limit)) }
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
    }.focusRequester(focus).onFocusChanged {
        if (!it.hasFocus) shortcutPresses.cancelPending()
    }.focusable() else Modifier
    Box(modifier.background(Color.Black).then(remote)) {
        // The new primary already has a decoded picture. Its lifecycle effect
        // takes ownership after this composition, so use its player immediately.
        val incoming = split.incomingPlayer(channel.key)
        LivePictures(incoming ?: player, channel, if (multiviewSources != null && canSplit) split else null, multiviewSources)
        // A decoded frame may arrive while the tune timer is still running.
        if (tuningLive && incoming == null) Box(Modifier.fillMaxSize().background(Color.Black))
        if (!fullscreen) {
            val caption = when (status) {
                R.string.dvr_connection_busy -> stringResource(R.string.dvr_connection_busy)
                R.string.live_tv_unavailable, R.string.live_tv_replay_ended ->
                    stringResource(R.string.live_tv_preview_unavailable, channel.name)
                R.string.live_tv_tuning, R.string.live_tv_reconnecting ->
                    stringResource(R.string.live_tv_preview_tuning, channel.name)
                R.string.live_tv_recovery_skip -> stringResource(R.string.live_tv_recovery_skip)
                R.string.live_tv_buffering -> stringResource(R.string.live_tv_preview_buffering, channel.name)
                R.string.live_tv_reconnecting_live -> stringResource(R.string.live_tv_preview_reconnecting, channel.name)
                else -> stringResource(if (replay == null) R.string.live_tv_preview_channel else R.string.live_tv_replay_channel, channel.name)
            }
            // Only the ordinary live label times out. Keep tuning, replay and recovery messages visible.
            val transient = status == null && replay == null && showingVideo
            var showCaption by remember(channel.key, transient) { mutableStateOf(true) }
            LaunchedEffect(channel.key, transient) {
                if (transient) {
                    delay(2500)
                    showCaption = false
                }
            }
            AnimatedVisibility(
                visible = showCaption,
                modifier = Modifier.align(Alignment.BottomStart).padding(7.dp),
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Text(caption, color = Color.White, maxLines = 1, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.background(Color.Black.copy(alpha = .72f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp))
            }
        } else if (!searchOpen) ProvideTvPlayerChrome {
            if (canSplit && multiviewSources != null) {
                split.Panels(channel, multiviewSources, onRecall)
            }
            // Buffering can start and stop during a seek. Keep it independent of the banner's layout and focus.
            val message = when {
                incoming != null -> null
                status == R.string.dvr_connection_busy -> R.string.dvr_tune_retry
                !unavailable -> status
                banner == LiveBanner.Hidden || banner.showingTools -> null
                reconnectReplay != null -> R.string.live_tv_replay_interrupted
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
                visibleState = bannerVisible,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                NowPlayingBanner(
                    channel, logo, listings, broadcasts, player, estimatedFps, !unavailable && !tuningLive, playing, bannerState, detailScroll, recent, onRecall,
                    archiveDays, replay?.program, liveDelay, onReplay,
                    timeshift = timeshift,
                    hlsRewind = hlsRewind,
                    adaptiveBuffering = useAdaptive,
                    forwardSkip = forwardSkip,
                    showAudioCodec = showAudioCodec,
                    onLocalSeek = ::seekLocal,
                    programRange = ::programRange,
                    onProgramSeek = ::seekProgram,
                    window = window, onSeek = ::seekReplay, bufferedSeek = { activeReplay?.bufferedSeek(it) == true },
                    onReconnect = reconnectReplay?.let { reopen -> { resumeReplay(reopen) } },
                    onClearRecents = onClearRecents,
                    hideSportsScores = hideSportsScores,
                    interruptedAtMs = if (reconnectReplay != null) activeReplay?.recoveryPositionMs else null,
                    onNextProgram = {
                        preloader?.cancel("skip")
                        nextPositionMs = it
                    },
                    onLive = ::returnToLive,
                )
            }
            val engine = player
            val trace = activeTrace
            if (banner.showingStatistics && engine != null && trace != null) {
                LiveNerdStatistics(
                    engine, trace, status, bufferSize, timeshift, replay?.program, liveDelay, estimatedFps,
                    Modifier.align(Alignment.TopEnd).padding(horizontal = 28.dp, vertical = 20.dp),
                )
            }
            AnimatedVisibility(
                // Only statistics opened from Player tools need the row kept alive to restore focus.
                visible = banner.showingTools && banner != LiveBanner.ShortcutStatistics,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
            ) {
                player?.let { engine ->
                    val host = dvr
                    LivePlayerTools(bannerState, tracks, engine, onSearch, nerdStatistics,
                        recording = host?.matching(channel, null)?.active == true,
                        onRecord = if (host == null || replay != null) null else ({
                            val listing = broadcasts.firstOrNull { clockSeconds() in it.start until it.end }
                            host.open(recordingChannel, listing)
                        }),
                        onMultiview = if (canSplit && multiviewSources != null) ({
                            bannerState.hide()
                            split.open()
                        }) else null,
                    ) {
                        val resume = activeReplay?.let {
                            replay?.program?.continueAt(it.recoveryPositionMs, clockSeconds(), paused = !engine.playWhenReady)
                        }
                        onSettings(resume)
                    }
                }
            }
        }
    }
}
