package org.siloserver.silo.tv.ui.screens.livetv

import android.content.Context
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.DefaultRenderersFactory
import org.siloserver.silo.common.player.audio.PassthroughSuppressingAudioSink
import org.siloserver.silo.common.player.audio.AudioNormalizationController
import android.net.Uri
import android.os.SystemClock
import android.view.ViewConfiguration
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.video.FixedFrameRateEstimator
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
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
private val channelUri: Uri = Uri.parse("https://live.invalid/channel.ts")
private val channelUrl: HttpUrl = channelUri.toString().toHttpUrl()

@UnstableApi
/**
 * Replays from a source that grants streams (House Tuner): one lease per requested stretch,
 * kept alive while it plays. [open] blocks, so call it from a loader thread.
 */
internal class ReplaySessions(
    private val provider: LiveSource,
    private val channel: LiveChannel,
    private val scope: CoroutineScope,
    private val ended: (LiveRefusal) -> Unit,
) {
    private var current: LiveSession? = null
    private var beating: Job? = null
    @Volatile private var closed = false

    fun open(recording: GuideProgram): LiveSession {
        val next = try {
            runBlocking { checkNotNull(provider.openReplay(channel, recording)) }
        } catch (refused: LiveRefused) {
            scope.launch { ended(refused.refusal) }
            throw IOException("Replay refused")
        }
        // Replays play as MPEG-TS. A provider's HLS catch-up can't play here.
        if (next.hls) {
            next.release()
            scope.launch { ended(LiveRefusal.NoReplay(null)) }
            throw IOException("Replay is HLS")
        }
        synchronized(this) {
            if (closed) {
                next.release()
                throw IOException("Replay closed")
            }
            beating?.cancel()
            current?.release()
            current = next
            beating = scope.launch { next.keepAlive()?.let(ended) }
        }
        return next
    }

    @Synchronized fun release() {
        closed = true
        beating?.cancel()
        current?.release()
        current = null
    }
}

internal class ChannelTransport(
    @Volatile private var http: OkHttpClient,
    private val url: HttpUrl?,
    private val trace: ChannelTrace?,
    private val growingUntil: Long?,
    private val live: Boolean = false,
    /** Opens a session for this stretch on first use (House Tuner replays). Replaces [url] and [http]. */
    private val resolve: (() -> LiveSession)? = null,
    private val refreshUrl: ((Long) -> HttpUrl)? = null,
) : DataSource.Factory, PlaybackTransport {
    private var active: Call? = null
    @Volatile private var resolved: LiveSession? = null
    @Volatile private var closed = false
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
        var address = url ?: channelUrl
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
            override fun getUri() = channelUri
            override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
            override fun open(dataSpec: DataSpec) = protectAddress {
                // One session per transport: Media3 reopens the same stretch to seek within it.
                val session = resolve?.let { open -> resolved ?: open().also { resolved = it; http = it.client } }
                address = session?.url ?: checkNotNull(url)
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
            override fun close() = protectAddress { source.close() }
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
    provider: LiveSource,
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
    forwardSkip: LiveForwardSkip = LiveForwardSkip.Thirty,
    showAudioCodec: Boolean = false,
    nerdStatistics: Boolean = false,
    debugLogging: Boolean = false,
    guideInactivityTimer: GuideInactivityTimer? = null,
    liveShortcutFor: (TvRemoteButton) -> LiveTvShortcutAction = { LiveTvShortcutAction.Default },
    searchOpen: Boolean = false,
    onSearch: () -> Unit = {},
    onSettings: (ReplayRequest?) -> Unit = {},
    sent: LiveSent? = null,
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
    var pausedAt by remember { mutableLongStateOf(0L) }
    var pauseDelay by remember { mutableLongStateOf(0L) }
    val scope = rememberCoroutineScope()
    var followLive by remember(channel.key) { mutableStateOf(false) }
    val requestHls = liveHls && replay == null
    var usingHls by remember(channel.key, requestHls) { mutableStateOf(requestHls) }
    // Sources with stream sessions (House Tuner): why a stream was refused or ended, what to tell
    // the viewer about one that opened, and a requested takeover of another TV's stream.
    var refusal by remember(channel.key, replay) { mutableStateOf<LiveRefusal?>(null) }
    var notice by remember(channel.key) { mutableStateOf<LiveNotice?>(null) }
    var takeoverAttempt by remember(channel.key) { mutableIntStateOf(0) }
    val takeoverLease = remember(channel.key) { arrayOfNulls<String>(1) }
    // A channel sent to this TV starts again here, taking over the sender's stream.
    val sentHere = sent?.takeIf { it.channel == channel.key && replay == null }
    val useAdaptive = replay == null && adaptiveBuffering
    LifecycleResumeEffect(provider, channel.key, replay, liveSession, localTimeshift, bufferSize, playbackBuffer, useAdaptive, requestHls,
        takeoverAttempt, sentHere) {
        usingHls = requestHls
        refusal = null
        var session: LiveSession? = null
        var sessionJob: Job? = null
        var openedAt = clockSeconds()
        nextPositionMs = null
        pausedAt = 0L
        pauseDelay = 0L
        status = R.string.live_tv_tuning
        rendered = false
        videoPlaying = false
        tracks = LiveTracks(Tracks.EMPTY)
        val trace = ChannelTrace.create(live = replay == null, debugLogging = debugLogging, nerdStatistics = nerdStatistics)
        activeTrace = trace
        var transport: PlaybackTransport? = null
        val item = MediaItem.fromUri(channelUri)
        val budget = tvPlaybackBudget(context)
        // Budget for the TS ring even if it is only needed on HLS fallback.
        val capacity = if (localTimeshift && replay == null) timeshiftBytes(budget) else 0
        val loadControl = if (replay != null) replayLoadControl(budget, bufferSize)
            else LiveLoadControl(bufferSize, budget - capacity)
        val historyMs = loadControl.getBackBufferDurationUs(PlayerId.UNSET) / 1000L
        // House Tuner can ask for Night Mode on a channel. It needs decoded audio, so it turns off passthrough.
        val night = provider.nightMode(channel)?.let { parameters ->
            AudioNormalizationController().apply {
                setParameters(parameters)
                setEnabled(true)
            }
        }
        val engine = (if (night == null) ExoPlayer.Builder(context) else ExoPlayer.Builder(context, nightModeRenderers(context, night)))
            .setLoadControl(loadControl).build()
        night?.bind(engine)
        if (night != null) trace?.sample("night-mode", engine)
        val replays = if (replay != null && provider.streamsBySession) ReplaySessions(provider, channel, scope) { ended ->
            refusal = ended
            transport?.cancel()
            engine.stop()
            status = R.string.live_tv_unavailable
        } else null
        trace?.configuration(bufferSize, playbackBuffer.takeIf { replay == null })
        engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        var recovery = ReplayRecovery()
        var retry: Job? = null
        var seekCheck: Job? = null
        var seekTargetMs: Long? = null
        var resumeAtMs: Long? = null
        var bufferedSinceMs = 0L

        var adaptive: AdaptiveLiveBuffer? = null
        fun updateBufferSpeed(playingLive: Boolean) {
            val buffer = adaptive ?: return
            val now = SystemClock.elapsedRealtime()
            val speed = buffer.speed
            if (playingLive && !followLive && engine.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
                buffer.sample(now, engine.totalBufferedDuration, engine.isLoading)
            } else {
                buffer.stop(now)
            }
            val extraDelay = buffer.takeDelayMs(now)
            if (!followLive && extraDelay > 0L) pauseDelay += extraDelay
            if (speed != buffer.speed) {
                engine.setPlaybackSpeed(buffer.speed)
                trace?.sample("adaptive speed=${buffer.speed}", engine)
            }
        }

        fun position() = window.position(engine.currentPosition)
        fun duration() = window.duration(engine.duration, engine.bufferedPosition)
        fun openRecording(target: Long, wholeRecording: Boolean = false) {
            transport?.cancel()
            val live = session.takeIf { replay == null }
            // A retry after the stream ended waits for the next tune.
            if (replay == null && provider.streamsBySession && live == null) return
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
                val hls = LiveHls(live?.client ?: liveHttp, live?.url ?: provider.streamUrl(channel, hls = true), trace)
                transport = hls
                trace?.hls = true
                trace?.sample("live-hls", engine)
                // Use the playlist's live start position, never window position zero.
                engine.setMediaSource(hls.source())
                engine.prepare()
                return
            }
            trace?.hls = false
            val recording = replay?.let { window.recording(it.program, openedAt) }
            val url = when {
                recording == null -> live?.url ?: provider.streamUrl(channel)
                replays != null -> null
                else -> provider.replayUrl(channel, recording)
            }
            // Session replays tune when Media3 first opens the stretch, on its loader thread.
            val resolve = if (recording != null && replays != null) ({ replays.open(recording) }) else null
            val client = if (replay == null) live?.client ?: liveHttp else http
            val growing = replay?.program?.takeIf { it.end > openedAt }
            val connection = if (growing == null) ChannelTransport(client, url, trace, null, live = replay == null, resolve = resolve)
            else ChannelTransport(client, url, trace, growing.end, resolve = resolve) { previous ->
                val now = clockSeconds()
                // Allow for the recorder lagging the clock when the last response opened.
                val from = (previous - growing.start - 30L) * 1000
                val fresh = ReplayWindow.forTarget(growing, from, now).recording(growing, now)
                replays?.open(fresh)?.url ?: provider.replayUrl(channel, fresh)
            }
            transport = connection
            // Targets in the show's first minute also start at byte zero.
            // Avoid the same costly TS timestamp search there as in later minutes.
            val factory = when {
                replay != null -> {
                    val completed = replay.program.takeIf { growing == null }
                    ProgressiveMediaSource.Factory(connection, replayExtractors(window, completed))
                }
                capacity > 0 -> {
                    val source = LiveTimeshift(connection.createDataSource(), scope, capacity)
                    timeshift = source.buffer
                    ProgressiveMediaSource.Factory(DataSource.Factory { source }, source.extractors())
                }
                else -> ProgressiveMediaSource.Factory(connection)
            }
            if (replay == null) factory.setLoadErrorHandlingPolicy(LiveLoadErrors)
            engine.setMediaSource(factory.createMediaSource(item), window.local(target))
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

        fun reopenRecording(positionMs: Long) {
            if (retry?.isActive == true || nextPositionMs != null) return
            seekCheck?.cancel()
            seekTargetMs = null
            val waitMs = recovery.retryDelayMs(positionMs)
            if (waitMs == null) {
                trace?.sample("exhausted", engine)
                status = R.string.live_tv_replay_ended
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
        var liveReady = false
        var startJob: Job? = null
        var localSeek = false
        var replaySeeking = false
        val liveRecovery = LiveRecovery(scope)
        var tunedAtMs = 0L
        var waitingForStart = replay == null && playbackBuffer != LivePlaybackBuffer.None

        fun startAfterDelay() {
            startJob = scope.launch {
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

        fun recoverLive(temporary: Boolean) {
            val failed = transport ?: return
            updateBufferSpeed(false)
            adaptive = null
            transport = null
            failed.cancel()
            timeshift?.release()
            timeshift = null
            trace?.endStall()
            // Once per tune, release the HLS loaders before retrying as a direct TS.
            // A session's URL is one or the other, so it retries as it is.
            val fallbackToTs = usingHls && session == null
            if (fallbackToTs) {
                usingHls = false
                trace?.sample("fallback-mpeg-ts", engine)
            }
            val waitMs = if (!temporary && !fallbackToTs) null else liveRecovery.schedule(SystemClock.elapsedRealtime()) {
                if (player !== engine) return@schedule
                liveReady = false
                localSeek = false
                pauseDelay = 0L
                pausedAt = if (engine.playWhenReady || waitingForStart) 0L else SystemClock.elapsedRealtime()
                trace?.retry()
                trace?.begin("live-retry", 0L)
                openRecording(0L)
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

        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                trace?.firstFrame()
                trace?.sample("frame", engine)
                rendered = true
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                videoPlaying = isPlaying
                if (replay == null) liveRecovery.playingChanged(isPlaying, SystemClock.elapsedRealtime())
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
                startJob?.cancel()
                trace?.endStall()
                if (transport?.reportedFailure != true) trace?.playerError(error.errorCode)
                trace?.sample("error code=${error.errorCode}", engine)
                val target = resumeAtMs ?: seekTargetMs ?: position()
                when {
                    replay == null && timeshift?.expired == true -> liveSession++
                    replay == null -> recoverLive(transport?.retryableFailure ?: when (error.errorCode) {
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                        PlaybackException.ERROR_CODE_TIMEOUT -> true
                        else -> false
                    })
                    nextPositionMs != null -> Unit
                    (resumeAtMs != null || !rendered) && fallback(target) -> Unit
                    rendered && replay.reachedEnd(clockSeconds(), target) -> nextPositionMs = 0L
                    resumeAtMs != null || (replay.program.end > openedAt && target > 0L && rendered) ->
                        reopenRecording(target)
                    else -> status = R.string.live_tv_unavailable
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
        val initialTarget = replay?.positionMs ?: 0L
        tunedAtMs = SystemClock.elapsedRealtime()
        trace?.begin("initial", initialTarget)
        if (replay == null && provider.streamsBySession) sessionJob = scope.launch {
            // Tune through the source first when it grants streams (House Tuner). Keep the
            // stream alive while it plays, and tune again quietly when it lapses.
            var takeover = takeoverLease[0].also { takeoverLease[0] = null } ?: sentHere?.takeover()
            while (true) {
                val opened = try {
                    checkNotNull(provider.openLive(channel, takeover))
                } catch (refused: LiveRefused) {
                    refusal = refused.refusal
                    status = R.string.live_tv_unavailable
                    return@launch
                }
                takeover = null
                if (player !== engine) {
                    opened.release()
                    return@launch
                }
                session = opened
                notice = opened.notice
                usingHls = opened.hls
                openRecording(initialTarget)
                val ended = try {
                    opened.keepAlive()
                } finally {
                    opened.release()
                }
                session = null
                transport?.cancel()
                transport = null
                engine.stop()
                if (ended != null) {
                    refusal = ended
                    status = R.string.live_tv_unavailable
                    return@launch
                }
                trace?.begin("renew", 0L)
                status = R.string.live_tv_tuning
            }
        } else openRecording(initialTarget)
        bufferedSeek = { target ->
            // Media3 discards samples before a requested start during preparation.
            // The history budget alone cannot prove those samples were retained.
            bufferedSinceMs = maxOf(bufferedSinceMs, position() - historyMs)
            target >= bufferedSinceMs && engine.playbackState == Player.STATE_READY && duration() > target &&
                window.contains(target, position(), window.position(engine.bufferedPosition), historyMs)
        }
        seekReplay = seek@{ target ->
            if (replay == null || target == position()) return@seek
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
        val pacing = if (adaptive == null) null else scope.launch {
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
            replays?.release()
            sessionJob?.cancel()
            session?.release()
            session = null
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
            bufferedSeek = { false }
            transport?.cancel()
            timeshift?.release()
            timeshift = null
            night?.unbind(engine)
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
            onReplay(next.continueAt(offset, clockSeconds(), paused = !engine.playWhenReady))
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
    LaunchedEffect(fullscreen, searchOpen, channel.key, replay, banner) {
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
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(6_000L)
            notice = null
        }
    }
    // A full provider offers to take over another TV's stream, once per refusal.
    val full = refusal as? LiveRefusal.Full
    var takeoverDeclined by remember(refusal) { mutableStateOf(false) }
    if (fullscreen && !searchOpen && full != null && full.inUse.any { it.canTakeOver } && !takeoverDeclined) {
        LiveTakeoverDialog(full, takeOver = { lease ->
            takeoverLease[0] = lease
            takeoverAttempt++
        }, dismiss = { takeoverDeclined = true })
    }
    LaunchedEffect(unavailable, searchOpen) {
        if (fullscreen && !searchOpen && unavailable && bannerState.panel == LiveBanner.Hidden) {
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
    fun seekLimit(): Long {
        val engine = player ?: return 0L
        if (!engine.isCurrentMediaItemSeekable || !engine.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return 0L
        val recorded = window.duration(engine.duration, engine.bufferedPosition)
        return replay?.program?.seekLimit(recorded, clockSeconds(), window.position(engine.currentPosition)) ?: 0L
    }
    val windowInfo = LocalWindowInfo.current
    val shortcutEligible by rememberUpdatedState {
        fullscreen && !searchOpen && replay == null && windowInfo.isWindowFocused && bannerState.panel.passive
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
                        if (first) bannerState.up(window.position(player?.currentPosition ?: 0L), seekLimit())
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
                        } else if (first && limit > 0) {
                            openingKey = code
                            bannerState.seekTarget?.let { seekReplay(it.coerceAtMost(limit)) }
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
    }.focusRequester(focus).onFocusChanged {
        if (!it.hasFocus) shortcutPresses.cancelPending()
    }.focusable() else Modifier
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
        // A decoded frame may arrive while the tune timer is still running.
        if (tuningLive) Box(Modifier.fillMaxSize().background(Color.Black))
        if (!fullscreen) {
            val caption = when (status) {
                R.string.live_tv_unavailable, R.string.live_tv_replay_ended ->
                    refusal?.text() ?: stringResource(R.string.live_tv_preview_unavailable, channel.name)
                R.string.live_tv_tuning, R.string.live_tv_reconnecting ->
                    stringResource(R.string.live_tv_preview_tuning, channel.name)
                R.string.live_tv_buffering -> stringResource(R.string.live_tv_preview_buffering, channel.name)
                R.string.live_tv_reconnecting_live -> stringResource(R.string.live_tv_preview_reconnecting, channel.name)
                else -> stringResource(if (replay == null) R.string.live_tv_preview_channel else R.string.live_tv_replay_channel, channel.name)
            }
            Text(caption, color = Color.White, maxLines = 1, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = .72f)).padding(horizontal = 5.dp))
        } else if (!searchOpen) ProvideTvPlayerChrome {
            // Buffering can start and stop during a seek. Keep it independent of the banner's layout and focus.
            val message = when {
                !unavailable -> status
                banner == LiveBanner.Hidden || banner.showingTools -> null
                status == R.string.live_tv_replay_ended -> status
                replay != null -> R.string.live_tv_no_replay
                else -> R.string.live_tv_unavailable
            }
            // A refused or ended session stream says why; a stream that opened elsewhere says so briefly.
            val refused = refusal?.takeIf { message != null && unavailable }?.text()
            val shown = refused ?: message?.let { stringResource(it) } ?: notice?.text()
            if (shown != null) {
                Text(
                    text = shown,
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
                    channel, logo, schedules, player, estimatedFps, !unavailable && !tuningLive, playing, bannerState, detailScroll, recent, onRecall,
                    archiveDays, replay?.program, pausedAt, pauseDelay, onReplay,
                    timeshift = timeshift,
                    hlsRewind = usingHls && localTimeshift,
                    adaptiveBuffering = useAdaptive,
                    forwardSkip = forwardSkip,
                    showAudioCodec = showAudioCodec,
                    onLocalSeek = { target, behind ->
                        if (useAdaptive && behind == 0L) followLive = true
                        pauseDelay = behind
                        if (pausedAt != 0L) pausedAt = if (behind == 0L) 0L else SystemClock.elapsedRealtime()
                        player?.seekTo(target)
                    },
                    window = window, onSeek = seekReplay, bufferedSeek = bufferedSeek,
                    onNextProgram = { nextPositionMs = it },
                ) {
                    if (replay != null) onLive() else {
                        if (useAdaptive) followLive = true
                        // Dropping a paused live TS buffer requires a new live connection.
                        bannerState.panel = LiveBanner.Info
                        liveSession++
                    }
                }
            }
            val engine = player
            val trace = activeTrace
            if (nerdStatistics && banner == LiveBanner.Statistics && engine != null && trace != null) {
                LiveNerdStatistics(
                    engine, trace, status, bufferSize, timeshift, replay?.program, pausedAt, pauseDelay, estimatedFps,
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
                    LivePlayerTools(bannerState, tracks, engine, onSearch, nerdStatistics) {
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

/** Decodes audio to PCM so Night Mode's compressor and limiter apply, then plays as usual. */
@androidx.annotation.OptIn(UnstableApi::class)
private fun nightModeRenderers(context: Context, night: AudioNormalizationController) = object : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
        PassthroughSuppressingAudioSink(
            checkNotNull(super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)),
            forceDecode = night::requiresPcm,
        )
}
