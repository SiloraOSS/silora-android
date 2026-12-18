package org.siloserver.silo.android.ui.screens.livetv

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.video.FixedFrameRateEstimator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.siloserver.silo.android.R
import org.siloserver.silo.common.livetv.AdaptiveLiveAudio
import org.siloserver.silo.common.livetv.AdaptiveLiveBuffer
import org.siloserver.silo.common.livetv.ChannelTrace
import org.siloserver.silo.common.livetv.ChannelTransport
import org.siloserver.silo.common.livetv.LiveAudioMonitor
import org.siloserver.silo.common.livetv.LiveAudioTrackSelector
import org.siloserver.silo.common.livetv.LiveBufferSize
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveHls
import org.siloserver.silo.common.livetv.LiveLoadControl
import org.siloserver.silo.common.livetv.LiveLoadErrors
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.LivePlaybackBuffer
import org.siloserver.silo.common.livetv.LivePlaybackDelay
import org.siloserver.silo.common.livetv.LiveTimeshift
import org.siloserver.silo.common.livetv.LiveTracks
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.LiveTune
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.TimeshiftBuffer
import org.siloserver.silo.common.livetv.awaitStart
import org.siloserver.silo.common.livetv.channelUri
import org.siloserver.silo.common.livetv.forLivePlayback
import org.siloserver.silo.common.livetv.timeshiftBytes
import org.siloserver.silo.common.player.PlaybackBufferDeviceProfile
import org.siloserver.silo.common.player.PlaybackBufferPolicy

/** One owner for a selected channel. Layout, orientation, guide and track changes never replace it. */
internal class PhonePlayback(
    val context: Context,
    val http: OkHttpClient,
    val channel: LiveChannel,
    val guide: PlaylistGuide,
    val options: PhonePlaybackOptions,
    private val onWatched: () -> Unit,
) {
    val liveHttp = http.forLivePlayback()
    private var recorded = false
    private var resumePaused = false
    var session by mutableStateOf<PhoneTune?>(null)
        private set

    fun start() {
        if (session == null) open(resumePaused)
    }

    fun stop() {
        resumePaused = session?.playing == false
        session?.close()
        session = null
    }

    fun open(paused: Boolean = false) {
        session?.close()
        val next = PhoneTune(this, paused)
        session = next
        next.start()
    }

    fun watched() {
        if (recorded) return
        recorded = true
        onWatched()
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun playbackBudget(context: Context): Int {
    val manager = context.getSystemService(ActivityManager::class.java)
    return PlaybackBufferPolicy.forConditions(
        PlaybackBufferDeviceProfile(
            heapLimitMb = (Runtime.getRuntime().maxMemory() / (1024 * 1024)).toInt(),
            isLowRamDevice = manager?.isLowRamDevice == true,
            totalRamBytes = manager?.let { ActivityManager.MemoryInfo().apply { it.getMemoryInfo(this) }.totalMem } ?: 0L,
        ),
    ).targetBufferBytes
}

/** Main-thread Media3 bindings. The shared tune cancels its transport before releasing the decoder. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PhoneTune(
    private val owner: PhonePlayback,
    paused: Boolean,
) : Player.Listener, AutoCloseable {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val options = owner.options
    private val context = owner.context
    private val provider = owner.guide.provider
    private val budget = playbackBudget(context)
    private val capacity = if (options.timeshift) timeshiftBytes(budget) else 0
    private val size = LiveBufferSize.Default
    private val adaptiveAudio = if (options.adaptive) AdaptiveLiveAudio(context) else null
    private val item = MediaItem.fromUri(channelUri)
    val trace = ChannelTrace.create(live = true, debugLogging = false, nerdStatistics = options.statistics)
    val engine = (if (adaptiveAudio != null) ExoPlayer.Builder(context, adaptiveAudio) else ExoPlayer.Builder(context))
        .setTrackSelector(LiveAudioTrackSelector(context, options.preferSurround))
        .setLoadControl(LiveLoadControl(size, budget - capacity))
        .setHandleAudioBecomingNoisy(true)
        .build()
    private val audio = if (options.adaptive || trace != null) LiveAudioMonitor(trace) else null
    private val tune = LiveTune(scope, LiveMultiview<AutoCloseable>()) {
        releaseRewind()
        engine.release()
    }
    var timeshift: TimeshiftBuffer? = null
        private set
    var usingHls = owner.guide.playlist.transport == LiveTransport.Hls
        private set
    var status by mutableStateOf<Int?>(R.string.phone_live_tuning)
        private set
    var playing by mutableStateOf(!paused)
        private set
    var tracks by mutableStateOf(LiveTracks(Tracks.EMPTY))
        private set
    var fps by mutableFloatStateOf(-1f)
        private set
    var rendered by mutableStateOf(false)
        private set
    var liveDelay by mutableStateOf(LivePlaybackDelay())
        private set
    val unavailable get() = status == R.string.phone_live_unavailable
    val canSeek get() = engine.isCurrentMediaItemSeekable &&
        engine.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
    private var tunedAt = 0L
    private var waiting = options.buffer != LivePlaybackBuffer.None
    private var startJob: Job? = null
    private var adaptive: AdaptiveLiveBuffer? = null
    private var ready = false
    private var closed = false

    fun start() {
        trace?.configuration(size, options.buffer)
        trace?.begin("open", 0L)
        audio?.let(engine::addAnalyticsListener)
        engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        val estimator = FixedFrameRateEstimator { estimate -> fps = estimate }
        engine.setVideoFrameMetadataListener { presentationUs, _, _, _ -> estimator.onNextFrame(presentationUs * 1000) }
        engine.addListener(this)
        engine.setAudioAttributes(AudioAttributes.DEFAULT, true)
        tunedAt = SystemClock.elapsedRealtime()
        tune.start { openLive() }
        if (waiting) startAfterDelay() else if (playing) engine.play()
        if (options.adaptive) scope.launch {
            while (isActive) {
                delay(1_000L)
                adapt(engine.isPlaying)
            }
        }
    }

    private fun openLive() {
        val channel = owner.channel
        if (options.adaptive) adaptive = AdaptiveLiveBuffer(size.durationMs)
        trace?.hls = usingHls
        if (usingHls) {
            val hls = LiveHls(owner.liveHttp, provider.streamUrl(channel, hls = true), trace)
            tune.attach(hls)
            engine.setMediaSource(hls.source())
        } else {
            val connection = ChannelTransport(owner.liveHttp, provider.streamUrl(channel), trace, live = true)
            tune.attach(connection)
            val factory = if (capacity > 0) {
                val source = LiveTimeshift(connection.createDataSource(), scope, capacity, null)
                timeshift = source.buffer
                ProgressiveMediaSource.Factory(DataSource.Factory { source }, source.extractors())
            } else ProgressiveMediaSource.Factory(connection)
            val media = factory.setLoadErrorHandlingPolicy(LiveLoadErrors).createMediaSource(item)
            engine.setMediaSource(media, 0L)
        }
        engine.prepare()
    }

    // A Smart start or retry is buffering, not a user pause. Only count manual delay after that wait.
    private fun startAfterDelay() {
        startJob = scope.launch {
            tune.awaitOpen()
            options.buffer.awaitStart(tunedAt) { engine.totalBufferedDuration }
            if (engine.playerError != null || closed) return@launch
            waiting = false
            if (engine.playbackState == Player.STATE_READY) status = null
            if (playing) engine.play()
            else liveDelay = liveDelay.withPlaying(false, SystemClock.elapsedRealtime())
        }
    }

    fun toggle() {
        if (unavailable || closed) return
        if (waiting) playing = !playing else engine.playWhenReady = !engine.playWhenReady
    }

    fun seekLocal(position: Long, behindMs: Long) {
        liveDelay = liveDelay.afterSeek(behindMs, SystemClock.elapsedRealtime())
        engine.seekTo(position)
        if (behindMs == 0L) engine.play()
    }

    private fun adapt(active: Boolean) {
        val buffer = adaptive ?: return
        val previous = buffer.speed
        buffer.observe(engine, active && audio?.canChangeSpeed == true, usingHls)
        trace?.averageAheadMs = buffer.averageAheadMs
        val delay = buffer.takeDelayMs()
        if (delay > 0L) liveDelay = liveDelay.copy(adaptiveMs = liveDelay.adaptiveMs + delay)
        if (previous != buffer.speed) engine.setPlaybackSpeed(buffer.speed)
    }

    private fun releaseRewind() {
        timeshift?.release()
        timeshift = null
    }

    private fun recover(temporary: Boolean) {
        if (tune.transport == null || closed) return
        startJob?.cancel()
        adapt(false)
        adaptive = null
        rendered = false
        trace?.endStall()
        val wait = tune.recover(temporary, null, SystemClock.elapsedRealtime(), releaseSource = { failed ->
            releaseRewind()
            if (failed is LiveHls) usingHls = false
        }) {
            ready = false
            liveDelay = LivePlaybackDelay().withPlaying(playing || waiting, SystemClock.elapsedRealtime())
            trace?.retry()
            trace?.begin("live-retry", 0L)
            tune.start { openLive() }
            if (waiting) startAfterDelay()
        }
        status = if (wait != null) R.string.phone_live_reconnecting else R.string.phone_live_unavailable
    }

    override fun onRenderedFirstFrame() {
        trace?.firstFrame()
        rendered = true
        if (engine.isPlaying) owner.watched()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        tune.playingChanged(isPlaying, SystemClock.elapsedRealtime())
        if (!isPlaying) adapt(false)
        if (isPlaying && rendered) owner.watched()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!waiting) {
            playing = playWhenReady
            liveDelay = liveDelay.withPlaying(playWhenReady, SystemClock.elapsedRealtime())
        }
    }

    override fun onTracksChanged(tracks: Tracks) {
        this.tracks = LiveTracks(tracks)
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (reason != Player.DISCONTINUITY_REASON_SEEK) return
        adapt(false)
        trace?.begin("local-seek", newPosition.positionMs)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
            Player.STATE_IDLE -> Unit
            Player.STATE_READY -> {
                ready = true
                trace?.endStall()
                if (!waiting) status = null
            }
            Player.STATE_BUFFERING -> if (ready && !waiting) {
                trace?.startStall()
                status = R.string.phone_live_buffering
            }
            Player.STATE_ENDED -> recover(true)
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        if (tune.transport?.reportedFailure != true) trace?.playerError(error.errorCode)
        recover(timeshift?.expired == true || adaptiveAudio?.retryWithoutDecode(error) == true ||
            tune.canRetry(error.errorCode))
    }

    override fun close() {
        if (closed) return
        closed = true
        engine.removeListener(this)
        scope.cancel()
        trace?.finish()
        tune.close()
    }
}
