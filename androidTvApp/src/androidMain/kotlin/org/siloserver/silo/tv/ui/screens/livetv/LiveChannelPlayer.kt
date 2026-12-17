package org.siloserver.silo.tv.ui.screens.livetv

import android.net.Uri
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.media3.common.Timeline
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
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.video.FixedFrameRateEstimator
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.siloserver.silo.common.livetv.ChannelLogo
import org.siloserver.silo.common.livetv.GuideListings
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.GuideSchedules
import org.siloserver.silo.common.livetv.LIVE_THRESHOLD_MS
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.ProgramSeekRange
import org.siloserver.silo.common.livetv.ProgramSeekSource
import org.siloserver.silo.common.livetv.ReplayRequest
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.livetv.listings
import org.siloserver.silo.common.livetv.seekLimit
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveBufferSize
import org.siloserver.silo.tv.data.preferences.LiveForwardSkip
import org.siloserver.silo.tv.data.preferences.LivePlaybackBuffer
import org.siloserver.silo.tv.data.preferences.LiveTvShortcutAction
import org.siloserver.silo.tv.data.preferences.TvRemoteButton
import org.siloserver.silo.tv.ui.screens.player.ProvideTvPlayerChrome
import org.siloserver.silo.tv.ui.screens.player.TvRemoteShortcutPressHandler
import org.siloserver.silo.tv.ui.screens.player.tvRemoteShortcutButton

// Media3 may log a failing MediaItem or DataSpec. Only the HTTP transport sees the real URL.
internal val channelUri: Uri = Uri.parse("https://live.invalid/channel.ts")

@UnstableApi
internal class ChannelTransport(
    private val http: OkHttpClient,
    private val url: HttpUrl,
    private val trace: ChannelTrace?,
    private val growingUntil: Long?,
    private val live: Boolean = false,
    private val refreshUrl: ((Long) -> HttpUrl)? = null,
) : DataSource.Factory, PlaybackTransport {
    private var active: Call? = null
    @Volatile private var closed = false
    @Volatile var fullyRead = false
        private set
    @Volatile override var reportedFailure = false
        private set

    private fun reportFailure(error: IOException) {
        if (trace == null || closed || Thread.currentThread().isInterrupted) return
        trace.transportFailure(error)
        reportedFailure = true
    }

    @Volatile override var retryableFailure: Boolean? = null
        private set

    @Synchronized override fun cancel() {
        closed = true
        active?.cancel()
        active = null
    }

    override fun createDataSource(): DataSource {
        var address = url
        val data = OkHttpDataSource.Factory { request ->
            synchronized(this) {
                http.newCall(request.newBuilder().url(address).build()).also {
                    if (closed) it.cancel() else active = it
                }
            }
        }.createDataSource()
        val source = if (growingUntil == null || refreshUrl == null) data else {
            GrowingReplaySource(data, growingUntil, trace) { previous -> address = refreshUrl(previous) }
        }
        return object : DataSource by source {
            private var fromStart = false
            private var reachedEnd = false

            override fun getUri() = channelUri
            override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
            override fun open(dataSpec: DataSpec) = protectAddress {
                fullyRead = false
                reachedEnd = false
                // Media3 also reads a short range at the tail to estimate TS duration.
                fromStart = dataSpec.position == 0L && dataSpec.length == C.LENGTH_UNSET.toLong()
                address = url
                val start = SystemClock.elapsedRealtime()
                var length = -1L
                try {
                    length = source.open(dataSpec)
                    reportedFailure = false
                    // Some live servers send Content-Length. A finite length makes
                    // the TS extractor open a second request to probe the end.
                    if (live) C.LENGTH_UNSET.toLong() else length
                } catch (error: IOException) {
                    reportFailure(error)
                    throw error
                } finally {
                    trace?.request(dataSpec.position, length, SystemClock.elapsedRealtime() - start)
                }
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int) =
                protectAddress {
                    val start = if (trace != null) SystemClock.elapsedRealtime() else 0L
                    try {
                        source.read(buffer, offset, length).also {
                            if (it == C.RESULT_END_OF_INPUT && fromStart) reachedEnd = true
                            if (live && it == C.RESULT_END_OF_INPUT) {
                                retryableFailure = true
                                if (!closed && !reportedFailure) {
                                    trace?.streamEnded()
                                    reportedFailure = true
                                }
                            }
                            trace?.inspectContainer(buffer, offset, it)
                            trace?.readWait(SystemClock.elapsedRealtime() - start, it)
                        }
                    } catch (error: IOException) {
                        if (!closed) trace?.readWait(SystemClock.elapsedRealtime() - start, 0, failed = true)
                        reportFailure(error)
                        // Let the decoder drain queued video before reopening the live edge.
                        if (live && error.canRetryLive()) {
                            retryableFailure = true
                            return@protectAddress C.RESULT_END_OF_INPUT
                        }
                        throw error
                    }
                }
            override fun close() = protectAddress {
                source.close()
                fullyRead = reachedEnd && !closed
            }
        }
    }

    private inline fun <T> protectAddress(block: () -> T): T = try {
        block()
    } catch (error: IOException) {
        if (live && retryableFailure == null) retryableFailure = error.canRetryLive()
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
    localTimeshift: Boolean,
    bufferSize: LiveBufferSize,
    playbackBuffer: LivePlaybackBuffer,
    adaptiveBuffering: Boolean,
    replay: ReplayRequest?,
    onReplay: (ReplayRequest) -> Unit,
    onLive: () -> Unit,
    liveHls: Boolean = false,
    storageRewind: Boolean = false,
    rewindFolder: String? = null,
    rewindMinutes: Int = 30,
    preloadNextReplay: Boolean = false,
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
    onStep: (Int) -> Unit,
) {
    val context = LocalContext.current
    // Live TS can arrive in six-second bursts. One late burst can outlast
    // OkHttp's ten-second read timeout even with plenty of playable video.
    // A failed unbounded read makes Media3 drain its queue and tune again.
    val http = remember { liveTvHttpClient() }
    val liveHttp = remember { http.newBuilder().readTimeout(20, TimeUnit.SECONDS).build() }
    val focus = remember { FocusRequester() }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var activeTrace by remember { mutableStateOf<ChannelTrace?>(null) }
    var window by remember(channel.key, replay) { mutableStateOf(ReplayWindow()) }
    var seekReplay by remember { mutableStateOf<(Long) -> Unit>({}) }
    var reconnectReplay by remember(channel.key, replay) { mutableStateOf<(() -> Unit)?>(null) }
    var bufferedSeek by remember { mutableStateOf<(Long) -> Boolean>({ false }) }
    var status by remember(channel.key, replay) { mutableStateOf<Int?>(R.string.live_tv_tuning) }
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
    var timeshift by remember { mutableStateOf<TimeshiftBuffer?>(null) }
    var liveDelay by remember { mutableStateOf(LivePlaybackDelay()) }
    val scope = rememberCoroutineScope()
    val useStorage = localTimeshift && storageRewind && replay == null
    var storageFailed by remember(channel.key, useStorage, rewindFolder, rewindMinutes) { mutableStateOf(false) }
    val requestHls = liveHls && replay == null
    val canSplit by rememberUpdatedState(fullscreen && !searchOpen && replay == null && !requestHls)
    val verified by rememberUpdatedState(verifiedConnections)
    val sources by rememberUpdatedState(multiviewSources)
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
    LifecycleResumeEffect(provider, channel.key, replay, liveSession, localTimeshift, bufferSize, playbackBuffer,
        useAdaptive, preferSurroundSound, requestHls, preloader, useStorage, rewindFolder, rewindMinutes, multiview) {
        usingHls = requestHls
        var openedAt = clockSeconds()
        nextPositionMs = null
        liveDelay = LivePlaybackDelay()
        status = R.string.live_tv_tuning
        rendered = false
        videoPlaying = false
        tracks = LiveTracks(Tracks.EMPTY)
        var transport: PlaybackTransport? = null
        val item = MediaItem.fromUri(channelUri)
        val budget = tvPlaybackBudget(context)
        // Budget for the TS ring even if it is only needed on HLS fallback.
        val capacity = if (localTimeshift && replay == null) timeshiftBytes(budget) else 0
        val promoted = split.claim(channel.key)
        val loadControl = promoted?.loadControl ?: if (replay != null) replayLoadControl(budget, bufferSize)
            else LiveLoadControl(bufferSize, budget - capacity)
        val historyMs = loadControl.getBackBufferDurationUs(PlayerId.UNSET) / 1000L
        val adaptiveAudio = promoted?.adaptiveAudio ?: if (useAdaptive) AdaptiveLiveAudio(context) else null
        val prepared = preloader?.take(replay)
        val engine = promoted?.player ?: prepared?.player ?: run {
            val builder = if (adaptiveAudio != null) ExoPlayer.Builder(context, adaptiveAudio) else ExoPlayer.Builder(context)
            builder.setTrackSelector(LiveAudioTrackSelector(context, preferSurroundSound))
                .setLoadControl(loadControl).build()
        }
        val trace = promoted?.trace ?: prepared?.media?.trace ?: ChannelTrace.create(replay == null, debugLogging, nerdStatistics)
        activeTrace = trace
        val audio = promoted?.audio ?: if (useAdaptive || trace != null) LiveAudioMonitor(trace).also { engine.addAnalyticsListener(it) } else null
        trace?.configuration(bufferSize, playbackBuffer.takeIf { replay == null })
        engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
            .apply { if (promoted != null) setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false) }
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        var recovery = ReplayRecovery()
        var retry: Job? = null
        var seekCheck: Job? = null
        var seekTargetMs: Long? = null
        var resumeAtMs: Long? = null
        var bufferedSinceMs = 0L
        var preloadCheck: Job? = null
        var preloadAttempted = false

        fun cancelPreload(reason: String) {
            preloadCheck?.cancel()
            preloadCheck = null
            preloader?.cancel(reason)
        }

        fun schedulePreload() {
            if (preloader == null || replay == null || preloadAttempted || preloadCheck != null) return
            val connection = transport as? ChannelTransport ?: return
            // Neither EPG time nor an estimated TS duration proves that the
            // old request is closed. Never use a growing snapshot as EOF.
            if (!connection.fullyRead || replay.program.end > openedAt || !engine.isPlaying || engine.isLoading) return
            preloadCheck = scope.launch {
                delay((engine.totalBufferedDuration - PRELOAD_LEAD_MS).coerceAtLeast(0L))
                fun eligible() = player === engine && transport === connection && connection.fullyRead &&
                    engine.isPlaying && !engine.isLoading && nextPositionMs == null &&
                    engine.totalBufferedDuration in 750L..(PRELOAD_LEAD_MS + 250L)
                if (!eligible()) return@launch
                preloadAttempted = true
                val next = withTimeoutOrNull(2_000L) {
                    schedules.nextReplay(channel, replay.program, archiveDays)
                } ?: return@launch
                val now = clockSeconds()
                if (!eligible() || !next.canOpenArchive(archiveDays, now)) return@launch
                val media = ReplayMedia(http, provider, channel, next, ReplayWindow(), now,
                    ChannelTrace.create(false, debugLogging, nerdStatistics), item,
                    ReplayPreloadLimit(minOf(budget / 8, 8 * 1024 * 1024)))
                preloader.prepare(context, media, budget, bufferSize)
            }
        }

        var adaptive: AdaptiveLiveBuffer? = null
        val hlsWindow = if (useAdaptive && requestHls) Timeline.Window() else null
        fun updateBufferSpeed(playingLive: Boolean) {
            val buffer = adaptive ?: return
            val now = SystemClock.elapsedRealtime()
            val speed = buffer.speed
            if (playingLive && multiview.extra == null && audio?.canChangeSpeed == true &&
                engine.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)
            ) {
                // HLS currentPosition moves backwards when its playlist drops old segments.
                val offset = if (usingHls && hlsWindow != null && !engine.currentTimeline.isEmpty) {
                    engine.currentTimeline.getWindow(engine.currentMediaItemIndex, hlsWindow).positionInFirstPeriodMs
                } else 0L
                buffer.sample(now, engine.totalBufferedDuration, engine.isLoading, engine.currentPosition + offset)
            } else {
                buffer.stop()
            }
            trace?.averageAheadMs = buffer.averageAheadMs
            val extraDelay = buffer.takeDelayMs()
            if (extraDelay > 0L) liveDelay = liveDelay.copy(adaptiveMs = liveDelay.adaptiveMs + extraDelay)
            if (speed != buffer.speed) {
                engine.setPlaybackSpeed(buffer.speed)
                trace?.sample("adaptive speed=${buffer.speed}", engine)
            }
        }

        fun position() = window.position(engine.currentPosition)
        fun duration() = window.duration(engine.duration, engine.bufferedPosition)
        fun storageFor(connection: ChannelTransport): RewindStorage? {
            val storage = if (!useStorage || storageFailed) null else RewindStorage(
                minutes = rewindMinutes,
                open = { RewindFolder.open(context, rewindFolder.orEmpty()) },
                onFailure = {
                    scope.launch {
                        if (transport === connection && player === engine) {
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
        fun openRecording(target: Long, wholeRecording: Boolean = false) {
            reconnectReplay = null
            cancelPreload("reopen")
            transport?.cancel()
            if (useAdaptive) {
                adaptive = AdaptiveLiveBuffer(bufferSize.durationMs)
            }
            openedAt = clockSeconds()
            bufferedSinceMs = target
            rendered = false
            window = if (replay == null || wholeRecording) ReplayWindow()
                else ReplayWindow.forTarget(replay.program, target, openedAt)
            // Completed, whole recordings have no new bytes to wait for. Let
            // Media3 use its normal seek tolerance after a partial URL fails.
            resumeAtMs = target.takeIf {
                it > 0 && replay != null &&
                    (window.startMs > 0L || replay.program.end > openedAt)
            }
            trace?.window = window
            if (usingHls) {
                val hls = LiveHls(liveHttp, provider.streamUrl(channel, hls = true), trace)
                transport = hls
                trace?.hls = true
                trace?.sample("live-hls", engine)
                // Use the playlist's live start position, never window position zero.
                engine.setMediaSource(hls.source())
                engine.prepare()
                return
            }
            trace?.hls = false
            val media = if (replay != null) {
                val recording = ReplayMedia(http, provider, channel, replay.program, window, openedAt, trace, item)
                transport = recording.transport
                recording.source
            } else {
                val connection = ChannelTransport(liveHttp, provider.streamUrl(channel), trace, null, live = true)
                transport = connection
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
                factory.setLoadErrorHandlingPolicy(LiveLoadErrors).createMediaSource(item)
            }
            engine.setMediaSource(media, window.local(target))
            trace?.sample("window startMs=${window.startMs}", engine)
            engine.prepare()
        }

        // Some panels reject a partial archive or ignore its requested start.
        // Fall back once for this open. A later seek or retry gets its own minute.
        fun fallback(target: Long): Boolean {
            if (window.startMs == 0L) return false
            seekCheck?.cancel()
            seekTargetMs = null
            trace?.begin("fallback", target)
            openRecording(target, wholeRecording = true)
            return true
        }

        fun offerReconnect(positionMs: Long) {
            if (replay == null || positionMs <= 0L || replay.reachedEnd(clockSeconds(), positionMs)) return
            // Capture the program position before a failed source loses its timeline.
            // A normal seek to the current position would be ignored.
            reconnectReplay = reconnect@{
                if (player !== engine || reconnectReplay == null || nextPositionMs != null) return@reconnect
                retry?.cancel()
                seekCheck?.cancel()
                seekTargetMs = null
                recovery = ReplayRecovery()
                trace?.begin("manual-reconnect", positionMs)
                trace?.retry()
                status = R.string.live_tv_reconnecting
                openRecording(positionMs)
            }
        }

        fun reopenRecording(positionMs: Long) {
            if (retry?.isActive == true || nextPositionMs != null) return
            seekCheck?.cancel()
            seekTargetMs = null
            val waitMs = recovery.retryDelayMs(positionMs)
            if (waitMs == null) {
                trace?.sample("exhausted", engine)
                status = R.string.live_tv_replay_ended
                offerReconnect(positionMs)
                return
            }
            trace?.begin("retry${recovery.attempts} waitMs=$waitMs", positionMs)
            status = R.string.live_tv_reconnecting
            resumeAtMs = positionMs
            retry = scope.launch {
                delay(waitMs)
                if (player !== engine || resumeAtMs != positionMs || nextPositionMs != null) return@launch
                retry = null
                trace?.retry()
                openRecording(positionMs)
            }
        }
        fun checkSeekAfterBuffering() {
            val target = seekTargetMs ?: return
            if (engine.playbackState != Player.STATE_READY) return
            seekCheck?.cancel()
            seekCheck = scope.launch {
                // Immediately after seeking, Media3 can still report the requested
                // time until the decoder starts playing the actual TS timestamps.
                val started = SystemClock.elapsedRealtime()
                delay(1_000L)
                if (player !== engine || engine.playbackState != Player.STATE_READY) return@launch
                seekTargetMs = null
                val elapsed = SystemClock.elapsedRealtime() - started
                if (recovery.missedTarget(target, position(), elapsed)) {
                    trace?.sample("miss", engine)
                    if (fallback(target)) return@launch
                    engine.stop()
                    reopenRecording(target)
                }
            }
        }
        var pendingOpen: Job? = null
        var liveReady = false
        var startJob: Job? = null
        var localSeek = false
        var replaySeeking = false
        val liveRecovery = LiveRecovery(scope)
        var tunedAtMs = 0L
        var waitingForStart = promoted == null && replay == null && playbackBuffer != LivePlaybackBuffer.None

        fun startAfterDelay() {
            startJob = scope.launch {
                // Time actually spent closing a second stream cannot fill
                // the new player's startup buffer.
                pendingOpen?.join()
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
            val failed = transport ?: return
            // Keep the original slot through retry backoff. Never recover two
            // streams in parallel or let a pending check outlive this source.
            multiview.remove(problem)
            updateBufferSpeed(false)
            adaptive = null
            transport = null
            failed.cancel()
            if (failed === promoted?.transport) promoted.rewind?.release()
            timeshift?.release()
            timeshift = null
            trace?.endStall()
            // Once per tune, release the HLS loaders before retrying as a direct TS.
            val fallbackToTs = usingHls
            if (fallbackToTs) {
                usingHls = false
                trace?.sample("fallback-mpeg-ts", engine)
            }
            val waitMs = if (!temporary && !fallbackToTs) null else liveRecovery.schedule(SystemClock.elapsedRealtime()) {
                if (player !== engine) return@schedule
                liveReady = false
                localSeek = false
                liveDelay = LivePlaybackDelay().withPlaying(engine.playWhenReady || waitingForStart, SystemClock.elapsedRealtime())
                trace?.retry()
                trace?.begin("live-retry", 0L)
                pendingOpen = multiview.startPrimary(scope) { openRecording(0L) }
                // A retry belongs to this tune. Only wait out the original deadline.
                if (waitingForStart) startAfterDelay()
            }
            status = if (waitMs == null) {
                multiview.close()
                trace?.sample(if (temporary) "exhausted" else "permanent", engine)
                R.string.live_tv_unavailable
            } else {
                trace?.sample("reconnect waitMs=$waitMs", engine)
                R.string.live_tv_reconnecting_live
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
                if (replay == null) liveRecovery.playingChanged(isPlaying, SystemClock.elapsedRealtime())
                if (!isPlaying && engine.playbackState != Player.STATE_ENDED) cancelPreload("interrupted")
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
                cancelPreload("seek")
                if (replay == null) {
                    updateBufferSpeed(false)
                    localSeek = engine.playbackState == Player.STATE_BUFFERING
                    if (timeshift != null || usingHls) trace?.begin("local-seek", newPosition.positionMs)
                    return
                }
                replaySeeking = engine.playbackState == Player.STATE_BUFFERING
                val target = window.position(newPosition.positionMs)
                trace?.begin("seek", target)
                recovery = ReplayRecovery()
                retry?.cancel()
                resumeAtMs = null
                seekCheck?.cancel()
                if (replay.program.end <= openedAt && window.startMs == 0L) return
                seekTargetMs = target
                checkSeekAfterBuffering()
            }
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        if (replay == null) {
                            liveReady = true
                            localSeek = false
                        }
                        replaySeeking = false
                        trace?.endStall()
                        trace?.sample("ready", engine)
                        val resume = resumeAtMs
                        if (replay != null && window.startMs > 0L &&
                            (!engine.isCurrentMediaItemSeekable || duration() <= 0 ||
                                duration() > (minOf(replay.program.end, clockSeconds()) - replay.program.start) * 1000 + 60_000)) {
                            if (fallback(resume ?: position())) return
                        }
                        if (resume != null) {
                            // Never play from zero or accept an unseekable live response
                            // when the requested portion hasn't become available yet.
                            if (!engine.isCurrentMediaItemSeekable || duration() <= resume ||
                                position() !in (resume - 1_000L)..(resume + 1_000L)) {
                                if (fallback(resume)) return
                                engine.stop()
                                reopenRecording(resume)
                                return
                            }
                            resumeAtMs = null
                            seekTargetMs = resume
                        }
                        if (!waitingForStart) status = null
                        checkSeekAfterBuffering()
                    }
                    Player.STATE_BUFFERING -> {
                        trace?.sample("buffering", engine)
                        if (replay != null && rendered && engine.playWhenReady && !replaySeeking && resumeAtMs == null) {
                            trace?.startStall()
                        }
                        status = when {
                            status == R.string.live_tv_reconnecting_live -> status
                            status == R.string.live_tv_reconnecting -> status
                            recovery.attempts > 0 && resumeAtMs != null -> R.string.live_tv_reconnecting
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
                        val resume = resumeAtMs
                        when {
                            replay == null -> recoverLive(temporary = true)
                            nextPositionMs != null -> Unit
                            resume != null -> if (!fallback(resume)) reopenRecording(resume)
                            played && replay.ranIntoLive(System.currentTimeMillis(), position(), engine.playWhenReady) -> {
                                trace?.sample("caught-up", engine)
                                onLive()
                            }
                            replay.endedEarly(openedAt, clockSeconds(), position()) -> {
                                if (transport?.reportedFailure != true) trace?.streamEnded()
                                if (engine.isCurrentMediaItemSeekable && engine.currentPosition > 0) {
                                    reopenRecording(position())
                                } else {
                                    status = R.string.live_tv_replay_ended
                                    offerReconnect(position())
                                }
                            }
                            else -> nextPositionMs = 0L
                        }
                    }
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (replay == null) liveDelay = liveDelay.withPlaying(playWhenReady, SystemClock.elapsedRealtime())
                playing = playWhenReady
            }
            override fun onPlayerError(error: PlaybackException) {
                cancelPreload("error")
                startJob?.cancel()
                trace?.endStall()
                if (transport?.reportedFailure != true) trace?.playerError(error.errorCode)
                trace?.sample("error code=${error.errorCode}", engine)
                val target = resumeAtMs ?: seekTargetMs ?: position()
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
                    replay == null -> recoverLive(transport?.retryableFailure ?: when (error.errorCode) {
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                        PlaybackException.ERROR_CODE_TIMEOUT -> true
                        else -> false
                    })
                    nextPositionMs != null -> Unit
                    !rendered && prepared != null && transport === prepared.media.transport -> {
                        trace?.preload("retry")
                        openRecording(0L)
                    }
                    (resumeAtMs != null || !rendered) && fallback(target) -> Unit
                    rendered && replay.reachedEnd(clockSeconds(), target) -> nextPositionMs = 0L
                    resumeAtMs != null || (replay.program.end > openedAt && target > 0L && rendered) ->
                        reopenRecording(target)
                    else -> {
                        status = R.string.live_tv_unavailable
                        offerReconnect(target)
                    }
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
                ready = { canSplit && rendered && engine.isPlaying && transport is ChannelTransport },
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
                    updateBufferSpeed(false)
                    LiveTile.open(context, liveHttp, target, other, loadControl, engine, capacity > 0, useAdaptive,
                        preferSurroundSound,
                        ChannelTrace.create(true, debugLogging, nerdStatistics), failed)
                },
            )
        }
        val initialTarget = replay?.positionMs ?: 0L
        if (promoted == null) trace?.begin("initial", initialTarget)
        if (promoted != null) {
            transport = promoted.transport
            timeshift = promoted.rewind?.promote(scope, capacity, storageFor(promoted.transport))
            if (useAdaptive) adaptive = AdaptiveLiveBuffer(bufferSize.durationMs)
            liveReady = true
            rendered = true
            videoPlaying = engine.isPlaying
            tracks = LiveTracks(engine.currentTracks)
            status = null
            if (split.active) bannerState.hide()
        } else if (prepared == null) {
            pendingOpen = multiview.startPrimary(scope) {
                tunedAtMs = SystemClock.elapsedRealtime()
                openRecording(initialTarget)
            }
        } else {
            transport = prepared.media.transport
            openedAt = prepared.media.openedAt
            window = prepared.media.window
            trace?.window = window
            engine.setMediaSource(prepared.source, 0L)
            engine.prepare()
        }
        bufferedSeek = { target ->
            // Media3 discards samples before a requested start during preparation.
            // The history budget alone cannot prove those samples were retained.
            bufferedSinceMs = maxOf(bufferedSinceMs, position() - historyMs)
            target >= bufferedSinceMs && engine.playbackState == Player.STATE_READY && duration() > target &&
                window.contains(target, position(), window.position(engine.bufferedPosition), historyMs)
        }
        seekReplay = seek@{ target ->
            if (replay == null || target == position()) return@seek
            cancelPreload("seek")
            if (target > position() && replay.program.nearLive(System.currentTimeMillis(), target)) {
                onLive()
            } else if (bufferedSeek(target)) {
                engine.seekTo(window.local(target))
            } else {
                retry?.cancel()
                seekCheck?.cancel()
                recovery = ReplayRecovery()
                seekTargetMs = null
                trace?.begin("network-seek", target)
                openRecording(target)
            }
        }
        player = engine
        if (waitingForStart) startAfterDelay()
        else if (replay?.paused != true) engine.play()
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
        onPauseOrDispose {
            pendingOpen?.cancel()
            preloadCheck?.cancel()
            preloader?.leave()
            liveRecovery.cancel()
            startJob?.cancel()
            pacing?.cancel()
            sampling?.cancel()
            trace?.finish()
            activeTrace = null
            retry?.cancel()
            seekCheck?.cancel()
            engine.removeListener(listener)
            seekReplay = {}
            reconnectReplay = null
            bufferedSeek = { false }
            transport?.cancel()
            promoted?.rewind?.release()
            timeshift?.release()
            timeshift = null
            engine.release()
            multiview.releasePrimary()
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
            // The next show may have only just started. Don't ask the provider
            // for its first minute while it is still being written.
            val untilReady = next.start * 1000 + LIVE_THRESHOLD_MS - System.currentTimeMillis()
            if (untilReady > 0) {
                if (engine.playWhenReady) {
                    onLive()
                    return@LaunchedEffect
                }
                delay(untilReady)
                if (player !== engine || nextPositionMs != offset) return@LaunchedEffect
            }
            val request = next.continueAt(offset, clockSeconds(), paused = !engine.playWhenReady)
            if (engine.playbackState == Player.STATE_ENDED) preloader?.continueWith(request, archiveDays)
            onReplay(request)
        }
    }
    val tuningLive = replay == null && (status == R.string.live_tv_tuning || status == R.string.live_tv_reconnecting_live)
    val showingVideo = rendered && !tuningLive
    if (!fullscreen && showingVideo && videoPlaying) {
        key(channel.key, replay) { guideInactivityTimer?.Countdown() }
    }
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
            banner == LiveBanner.Seek || banner == LiveBanner.Details || banner == LiveBanner.Statistics)) focus.requestFocus()
    }
    LaunchedEffect(nerdStatistics, banner) {
        if (!nerdStatistics && banner == LiveBanner.Statistics) bannerState.back()
    }
    val unavailable = status == R.string.live_tv_unavailable || status == R.string.live_tv_replay_ended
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
                LiveBanner.Hidden, LiveBanner.Seek, LiveBanner.Picker, LiveBanner.Statistics -> return@LaunchedEffect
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
    val listings = if (bannerVisible.targetState || bannerVisible.currentState) {
        schedules.listings(channel, archiveDays)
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
        val preferred = range.source(offset)
        // The writer can evict the oldest packet between sampling and committing.
        val source = if (preferred == ProgramSeekSource.Local && !retained()) {
            range.copy(oldestLocalMs = null).source(offset)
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
    val windowInfo = LocalWindowInfo.current
    val shortcutEligible by rememberUpdatedState {
        fullscreen && !searchOpen && replay == null && windowInfo.isWindowFocused && bannerState.panel.passive &&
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
    val shortcutHold by rememberUpdatedState<(LiveTvShortcutAction) -> Unit> { action ->
        interaction++
        when (action) {
            LiveTvShortcutAction.Default, LiveTvShortcutAction.None -> Unit
            LiveTvShortcutAction.PreviousChannel -> recent.firstOrNull()?.let(onRecall)
            LiveTvShortcutAction.ChannelUp -> onStep(1)
            LiveTvShortcutAction.ChannelDown -> onStep(-1)
            LiveTvShortcutAction.ProgramDetails -> bannerState.panel = LiveBanner.Info
            LiveTvShortcutAction.RecentChannels -> recent.firstOrNull()?.let {
                bannerState.recentId = it.key
                bannerState.panel = LiveBanner.Recent
            }
            LiveTvShortcutAction.PlayerTools -> if (player != null) bannerState.panel = LiveBanner.Tools
            LiveTvShortcutAction.PlayPause -> player?.let { engine ->
                if (!unavailable && !tuningLive && engine.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) {
                    if (engine.playWhenReady) engine.pause() else engine.play()
                }
            }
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
    LifecycleResumeEffect(shortcutPresses) {
        onPauseOrDispose { shortcutPresses.cancelPending() }
    }
    LaunchedEffect(fullscreen, searchOpen, replay, bannerState, banner, windowInfo.isWindowFocused) {
        if (!shortcutEligible()) shortcutPresses.cancelPending()
    }
    val remote = if (fullscreen && !searchOpen) Modifier.onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        if (multiviewSources != null && split.handle(key, channel, onRecall)) return@onPreviewKeyEvent true
        if (shortcutPresses.dispatch(key.keyCode, key.action, key.repeatCount, key.downTime, key.eventTime, key.isCanceled)) {
            return@onPreviewKeyEvent true
        }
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
                    panel.passive || panel == LiveBanner.Statistics -> true
                    panel == LiveBanner.Picker -> false
                    code == AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                        if (first) {
                            if (panel == LiveBanner.Controls && replay == null && !unavailable && !tuningLive) {
                                val behind = behindLiveMs()
                                val at = (System.currentTimeMillis() - liveDelay.adaptiveMs - behind) / 1000L
                                val show = broadcasts.firstOrNull { at in it.start until it.end }
                                    ?: listings.programs.firstOrNull { at in it.start until it.end }
                                if (show != null) bannerState.beginLiveSeek(programRange(show), behind)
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
                        val range = bannerState.seekProgram?.let(::programRange)
                        val limit = range?.last ?: seekLimit()
                        if (down && (right || code == AndroidKeyEvent.KEYCODE_DPAD_LEFT)) {
                            bannerState.moveMarker(if (right) 1 else -1, key.repeatCount, limit, range)
                        } else if (first && limit > 0) {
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
        LivePictures(player, channel, if (multiviewSources != null && canSplit) split else null, multiviewSources)
        // A decoded frame may arrive while the tune timer is still running.
        if (tuningLive) Box(Modifier.fillMaxSize().background(Color.Black))
        if (!fullscreen) {
            val caption = when (status) {
                R.string.live_tv_unavailable, R.string.live_tv_replay_ended ->
                    stringResource(R.string.live_tv_preview_unavailable, channel.name)
                R.string.live_tv_tuning, R.string.live_tv_reconnecting ->
                    stringResource(R.string.live_tv_preview_tuning, channel.name)
                R.string.live_tv_buffering -> stringResource(R.string.live_tv_preview_buffering, channel.name)
                R.string.live_tv_reconnecting_live -> stringResource(R.string.live_tv_preview_reconnecting, channel.name)
                else -> stringResource(if (replay == null) R.string.live_tv_preview_channel else R.string.live_tv_replay_channel, channel.name)
            }
            Text(caption, color = Color.White, maxLines = 1, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = .72f)).padding(horizontal = 5.dp))
        } else if (!searchOpen) ProvideTvPlayerChrome {
            if (canSplit && multiviewSources != null) {
                split.Panels(channel, multiviewSources, onRecall)
            }
            // Buffering can start and stop during a seek. Keep it independent of the banner's layout and focus.
            val message = when {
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
                    onProgramSeek = { program, offset -> seekProgram(programRange(program), offset) },
                    window = window, onSeek = seekReplay, bufferedSeek = bufferedSeek,
                    onReconnect = reconnectReplay,
                    onNextProgram = {
                        preloader?.cancel("skip")
                        nextPositionMs = it
                    },
                    onLive = ::returnToLive,
                )
            }
            val engine = player
            val trace = activeTrace
            if (nerdStatistics && banner == LiveBanner.Statistics && engine != null && trace != null) {
                LiveNerdStatistics(
                    engine, trace, status, bufferSize, timeshift, replay?.program, liveDelay, estimatedFps,
                    Modifier.align(Alignment.TopEnd).padding(horizontal = 28.dp, vertical = 20.dp),
                )
            }
            AnimatedVisibility(
                visible = banner.showingTools,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
            ) {
                player?.let { engine ->
                    LivePlayerTools(bannerState, tracks, engine, onSearch, nerdStatistics,
                        onMultiview = if (canSplit && multiviewSources != null) ({
                            bannerState.hide()
                            split.open()
                        }) else null,
                    ) {
                        val resume = replay?.program?.continueAt(
                            window.position(engine.currentPosition), clockSeconds(), paused = !engine.playWhenReady,
                        )
                        onSettings(resume)
                    }
                }
            }
        }
    }
}
