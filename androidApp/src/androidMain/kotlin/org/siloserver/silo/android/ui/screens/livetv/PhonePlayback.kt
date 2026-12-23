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
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.video.FixedFrameRateEstimator
import java.lang.ref.WeakReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import org.siloserver.silo.android.R
import org.siloserver.silo.common.livetv.AdaptiveLiveAudio
import org.siloserver.silo.common.livetv.AdaptiveLiveBuffer
import org.siloserver.silo.common.livetv.ChannelTrace
import org.siloserver.silo.common.livetv.ChannelTransport
import org.siloserver.silo.common.livetv.GuideProgram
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
import org.siloserver.silo.common.livetv.LiveTile
import org.siloserver.silo.common.livetv.LiveTimeshift
import org.siloserver.silo.common.livetv.LiveTracks
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.LiveTune
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.MultiviewProblem
import org.siloserver.silo.common.livetv.MultiviewSources
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.PromotedChannel
import org.siloserver.silo.common.livetv.ProviderFailure
import org.siloserver.silo.common.livetv.ReplayEvent
import org.siloserver.silo.common.livetv.ReplayMedia
import org.siloserver.silo.common.livetv.ReplayRequest
import org.siloserver.silo.common.livetv.ReplaySession
import org.siloserver.silo.common.livetv.ReplayWindow
import org.siloserver.silo.common.livetv.TimeshiftBuffer
import org.siloserver.silo.common.livetv.awaitContinuation
import org.siloserver.silo.common.livetv.awaitStart
import org.siloserver.silo.common.livetv.channelUri
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.livetv.forLivePlayback
import org.siloserver.silo.common.livetv.replayLoadControl
import org.siloserver.silo.common.livetv.standardLiveRenderers
import org.siloserver.silo.common.livetv.timeshiftBytes
import org.siloserver.silo.common.player.PlaybackBufferDeviceProfile
import org.siloserver.silo.common.player.PlaybackBufferPolicy

// No renderer is enabled for a silent video while listening. Media3 can
// report ENDED immediately instead of READY. Empty tracks also occur normally
// between periods and during recovery, so only act on known media groups.
internal fun Tracks.lacksBackgroundAudio() =
    (containsType(C.TRACK_TYPE_VIDEO) || containsType(C.TRACK_TYPE_AUDIO)) &&
        !isTypeSelected(C.TRACK_TYPE_AUDIO)

/** Carry only explicit choices within this channel. A new recording can
 * have different track group IDs, so also give the selector a language
 * preference. Never carry a hidden renderer or a muted tile to a new tune. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun TrackSelectionParameters.forPhoneTune(previous: TrackSelectionParameters?): TrackSelectionParameters =
    buildUpon().apply {
        setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        previous?.overrides?.values?.forEach { choice ->
            val index = choice.trackIndices.singleOrNull() ?: return@forEach
            val format = choice.mediaTrackGroup.getFormat(index)
            when (choice.type) {
                C.TRACK_TYPE_AUDIO -> {
                    format.language?.let { setPreferredAudioLanguage(it) }
                    setPreferredAudioRoleFlags(format.roleFlags)
                }
                C.TRACK_TYPE_TEXT -> {
                    if (C.TRACK_TYPE_TEXT in previous.disabledTrackTypes) return@forEach
                    setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    format.language?.let { setPreferredTextLanguage(it) }
                    setPreferredTextRoleFlags(format.roleFlags)
                }
                C.TRACK_TYPE_VIDEO -> Unit
                else -> return@forEach
            }
            setOverrideForType(choice)
        }
    }.build()

/** Owned by the composition. A playing service must never root the screen or its catalog. */
internal class PhonePlaybackUi(
    val onWatched: (LiveChannel) -> Unit,
    val onPromoted: (LiveChannel) -> Unit,
    val sources: () -> MultiviewSources,
) {
    // The Sports Guide visit can retain guide readers, channel indexes and
    // Compose scroll state. Keep it with the picker UI, outside the service.
    val sports = lazy(LazyThreadSafetyMode.NONE) { PhoneSportsVisit() }
}

/** One owner for a selected channel. Layout, orientation, guide and track changes never replace it. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PhonePlayback(
    val context: Context,
    val http: OkHttpClient,
    channel: LiveChannel,
    guide: PlaylistGuide,
    val options: PhonePlaybackOptions,
    ui: PhonePlaybackUi,
    initialRecording: GuideProgram? = null,
    val multiview: LiveMultiview<LiveTile>,
) {
    private var screen = WeakReference(ui)
    var hidden by mutableStateOf(false)
        private set
    var finished by mutableStateOf(false)
        private set
    var returnFullScreen = false
    var returnSchedule: PhoneSchedulePosition? = null
    var fromSports = false

    fun attached(ui: PhonePlaybackUi?) = ui == null || screen.get() === ui

    fun sources() = checkNotNull(screen.get()).sources()

    fun pickerSports() = checkNotNull(screen.get()).sports.value

    fun dismissPickerSports() {
        screen.get()?.sports?.takeIf { it.isInitialized() }?.value?.guide?.closeDetails()
    }

    fun attach(ui: PhonePlaybackUi, selected: PlaylistGuide) {
        screen = WeakReference(ui)
        if (selected !== guide && selected.catalog == null && guide.days(channel) > 0) {
            // The replacement reader loads asynchronously. Do not lose the
            // archive window during a program boundary in the meantime.
            selected.groupLoaded(listOf(channel.copy(archiveDays = guide.days(channel))))
        }
        guide = selected
    }

    fun detach(ui: PhonePlaybackUi, store: LiveTvStore) {
        if (screen.get() !== ui) return
        screen.clear()
        if (hidden && session != null) {
            // A recreated Activity gets a new catalog. Retain only the tuned feed's
            // native replay capability, never all channel rows, artwork or indexes.
            val days = guide.days(channel)
            guide = PlaylistGuide(guide.playlist, guide.provider, store).also {
                it.groupLoaded(listOf(channel.copy(archiveDays = days)))
            }
        }
    }

    fun setAudioOnly(value: Boolean) {
        if (hidden == value) return
        if (value) pictures.dismiss()
        hidden = value
        session?.setAudioOnly(value)
    }

    fun end() {
        finished = true
        stop()
    }

    var channel by mutableStateOf(channel)
        private set
    var guide by mutableStateOf(guide)
        private set
    val pictures = PhoneMultiview(this)
    val liveHttp = http.forLivePlayback()
    // A short account response can leave an already closed HTTP/1.0 socket in
    // the catalog pool. The single-attempt tile must not inherit that socket.
    val tileHttp by lazy { liveHttp.newBuilder().connectionPool(ConnectionPool()).build() }
    private var recorded = false
    private var resumePaused = false
    private var resumeTracks: TrackSelectionParameters? = null
    // A recording selected in search must never tune the live stream on its way in.
    private var resumeReplay = initialRecording?.let { ReplayRequest(it) }
    var session by mutableStateOf<PhoneTune?>(null)
        private set

    // A valid continuation can reach the live edge. A recording that expired
    // during a lifecycle fallback must not be mistaken for that transition.
    private class Target(val replay: ReplayRequest? = null)

    suspend fun start(): Boolean {
        if (finished || session != null) return true
        val recording = resumeReplay
        val target = if (recording == null) Target() else restore(recording)
        currentCoroutineContext().ensureActive()
        if (target == null && options.backgroundAudio) return false
        if (!finished && session == null) open(target?.replay, resumePaused)
        return true
    }

    private suspend fun restore(request: ReplayRequest): Target? {
        val days = guide.days(channel)
        val now = clockSeconds()
        val program = request.program
        if (days <= 0) return null
        request.nextProgramOffsetMs(now * 1000)?.let { offset ->
            val next = guide.schedules.nextReplay(channel, program, days) ?: return null
            return Target(next.awaitContinuation(offset) { !request.paused })
        }
        if (program.canOpenArchive(days, now)) return Target(request)
        if (program.hasArchive || program.end > now || program.start < now - days * 86_400L) return null
        // A panel may set has_archive only when the program finishes. Verify the same
        // recording on the tuned channel if that happened while the app was stopped.
        val fresh = try {
            guide.provider.schedule(channel).firstOrNull {
                it.start == program.start && it.archiveStart == program.archiveStart &&
                    it.canOpenArchive(days, clockSeconds())
            }
        } catch (_: ProviderFailure) {
            null
        } ?: return null
        return Target(fresh.continueAt(request.positionMs, clockSeconds(), request.paused))
    }

    fun stop() {
        hidden = false
        pictures.dismiss()
        val active = session ?: return
        resumePaused = active.resumePaused
        resumeReplay = active.resumeRequest()
        if (options.backgroundAudio && !finished) resumeTracks = active.engine.trackSelectionParameters
        session = null
        active.close()
    }

    fun playRecording(program: GuideProgram) {
        if (session != null && program.canOpenArchive(guide.days(channel), clockSeconds())) {
            open(ReplayRequest(program))
        }
    }

    fun open(request: ReplayRequest? = null, paused: Boolean = request?.paused == true) {
        if (finished) return
        val choices = if (options.backgroundAudio) session?.engine?.trackSelectionParameters ?: resumeTracks else null
        resumeTracks = null
        // Close the old request before creating a live or archive source, including on a rapid second tap.
        session?.close()
        val next = PhoneTune(this, request, paused)
        session = next
        next.start(choices)
    }

    // Claim the existing decoder and transport synchronously, before any
    // navigation or lifecycle event can observe a half-completed transfer.
    fun promote(survivor: LiveChannel, keepOthers: Boolean): Boolean {
        val previous = session ?: return false
        val paused = previous.resumePaused
        // A failing tile posts removal to the next loop turn. Leave that
        // callback intact if Expand or Remove was already queued behind it.
        val player = pictures.tile(survivor)?.player ?: return false
        if (player.playerError != null || player.playbackState == Player.STATE_ENDED) return false
        val target = sources().guide(survivor.playlist)
        val tile = multiview.takeExtra(survivor.key, keepOthers) ?: return false
        tile.detach()
        previous.close()
        val promoted = tile.promote()
        channel = survivor
        returnSchedule = null
        guide = target
        recorded = false
        resumeReplay = null
        val next = PhoneTune(this, null, paused, promoted)
        session = next
        screen.get()?.onPromoted?.invoke(survivor)
        next.start()
        return true
    }

    fun watched() {
        if (recorded) return
        recorded = true
        screen.get()?.onWatched?.invoke(channel)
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
    val replay: ReplayRequest?,
    paused: Boolean,
    promoted: PromotedChannel? = null,
) : Player.Listener, AutoCloseable {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val options = owner.options
    private val context = owner.context
    private val provider = owner.guide.provider
    private val budget = playbackBudget(context)
    private val live = replay == null
    private val capacity = if (live && options.timeshift) timeshiftBytes(budget) else 0
    private val size = LiveBufferSize.Default
    private val loadControl = promoted?.loadControl ?: if (live) {
        LiveLoadControl(size, budget - capacity, mobile = true, retainKeyframe = options.backgroundAudio)
    } else replayLoadControl(budget, size, retainKeyframe = options.backgroundAudio)
    private val adaptiveAudio = promoted?.adaptiveAudio ?: if (live && options.adaptive) AdaptiveLiveAudio(context) else null
    private val item = MediaItem.fromUri(channelUri)
    val trace = promoted?.trace ?: ChannelTrace.create(live, debugLogging = false, nerdStatistics = options.statistics)
    val engine = promoted?.player ?: ExoPlayer.Builder(context, adaptiveAudio ?: standardLiveRenderers(context))
        .setTrackSelector(LiveAudioTrackSelector(context, options.preferSurround))
        .setLoadControl(loadControl)
        .setHandleAudioBecomingNoisy(true)
        .build()
    private val audio = promoted?.audio ?: if (adaptiveAudio != null || trace != null) LiveAudioMonitor(trace) else null
    private var inherited = promoted?.transport
    private var inheritedRewind = promoted?.rewind
    private val tune = LiveTune(scope, owner.multiview) {
        releaseRewind()
        engine.release()
    }
    var timeshift: TimeshiftBuffer? = null
        private set
    var usingHls = live && owner.guide.playlist.transport == LiveTransport.Hls
        private set
    var status by mutableStateOf<Int?>(R.string.phone_live_tuning)
        private set
    var playing by mutableStateOf(!paused)
        private set
    // Play intent survives buffering and transient audio focus loss. PiP needs actual playback.
    var activelyPlaying by mutableStateOf(false)
        private set
    var videoSize by mutableStateOf(VideoSize.UNKNOWN)
        private set
    var interrupted by mutableStateOf(false)
        private set
    val resumePaused get() = !playing || interrupted
    var tracks by mutableStateOf(LiveTracks(Tracks.EMPTY))
        private set
    var fps by mutableFloatStateOf(-1f)
        private set
    var rendered by mutableStateOf(false)
        private set
    val hasAudio get() = tracks.audio.any { it.selected }
    val missingAudio get() = status == R.string.phone_live_audio_unavailable ||
        (status == null && engine.playbackState == Player.STATE_READY && !hasAudio)
    // A successor archive may start and finish entirely with the screen off.
    // Its audio advances replay recovery, but cannot qualify as a PiP picture.
    private var heard = false
    private val played get() = rendered || heard
    var liveDelay by mutableStateOf(LivePlaybackDelay())
        private set
    // A delayed single channel must stay on its own timeline. An already
    // split group can resume after a route interruption without discarding
    // the pause or forcing a jump to live when changing another picture.
    val delayedSingle get() = owner.multiview.reserved == null &&
        liveDelay.manualAt(SystemClock.elapsedRealtime()) > 0L
    fun tileLimit() = (loadControl as? LiveLoadControl)?.tileLimit(context, engine.videoFormat?.sampleMimeType, capacity)

    val ended get() = status == R.string.phone_live_ended
    val unavailable get() = status == R.string.phone_live_unavailable || ended
    val canSeek get() = engine.isCurrentMediaItemSeekable &&
        engine.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
    private var tunedAt = 0L
    private var waiting = promoted == null && live && options.buffer != LivePlaybackBuffer.None
    private var startJob: Job? = null
    private var adaptive: AdaptiveLiveBuffer? = null
    private var ready = false
    private var closed = false
    private var changingProgram = false
    private var continuationOffset: Long? = null
    private var reconnectReplay: (() -> Unit)? = null
    var window by mutableStateOf(ReplayWindow())
        private set
    private val archive = replay?.let { request ->
        ReplaySession(
            scope, engine, tune, request, loadControl.getBackBufferDurationUs(PlayerId.UNSET) / 1000L,
            trace, preloader = null, prepared = null,
            current = { !closed && owner.session === this },
            changingProgram = { changingProgram },
            source = { next, openedAt ->
                window = next
                rendered = false
                heard = false
                reconnectReplay = null
                if (status != R.string.phone_live_reconnecting && status != R.string.phone_live_recovery_skip) {
                    status = R.string.phone_live_tuning
                }
                ReplayMedia(owner.http, provider, owner.channel, request.program, next, openedAt, trace, item)
            },
            onEvent = ::onReplayEvent,
        )
    }
    val interruptedAtMs get() = if (unavailable && reconnectReplay != null) archive?.recoveryPositionMs else null

    fun setAudioOnly(hidden: Boolean) {
        if (closed) return
        engine.setWakeMode(if (hidden) C.WAKE_MODE_NETWORK else C.WAKE_MODE_NONE)
        // Keep all audio and caption overrides. The load control retains the
        // preceding video keyframe so re-enabling video need not seek audio.
        engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, hidden).build()
    }

    fun start(choices: TrackSelectionParameters? = null) {
        if (owner.hidden) setAudioOnly(true)
        trace?.configuration(size, options.buffer.takeIf { live })
        val transfer = inherited
        inherited = null
        if (transfer == null) {
            trace?.begin("open", replay?.positionMs ?: 0L)
            audio?.let(engine::addAnalyticsListener)
        } else {
            // The tile already registered its analytics listener.
            engine.setHandleAudioBecomingNoisy(true)
        }
        engine.trackSelectionParameters = engine.trackSelectionParameters.forPhoneTune(choices)
        val estimator = FixedFrameRateEstimator { estimate -> fps = estimate }
        engine.setVideoFrameMetadataListener { presentationUs, _, _, _ -> estimator.onNextFrame(presentationUs * 1000) }
        engine.addListener(this)
        onPlaybackSuppressionReasonChanged(engine.playbackSuppressionReason)
        engine.setAudioAttributes(AudioAttributes.DEFAULT, true)
        if (live && !usingHls && loadControl is LiveLoadControl) {
            owner.multiview.begin(
                owner.channel.key, scope,
                ready = { !closed && rendered && engine.isPlaying && tune.transport is ChannelTransport &&
                    !delayedSingle },
                source = { key -> owner.sources().account(key) },
                capacity = { loadControl.tileCapacity(context, engine.videoFormat?.sampleMimeType) },
                open = open@{ other, failed ->
                    val target = owner.sources().provider(other.playlist) ?: return@open null
                    adapt(false)
                    LiveTile.open(context, owner.tileHttp, target, other, loadControl, engine,
                        capacity > 0, options.adaptive, options.preferSurround,
                        ChannelTrace.create(true, debugLogging = false, nerdStatistics = options.statistics), failed)
                },
            )
        }
        if (transfer != null) {
            tune.attach(transfer)
            timeshift = inheritedRewind?.promote(scope, capacity, null)
            if (options.adaptive) adaptive = AdaptiveLiveBuffer(size.durationMs, options.adaptiveTarget, options.adaptiveSpeed)
            ready = true
            rendered = true
            videoSize = engine.videoSize
            tracks = LiveTracks(engine.currentTracks)
            status = null
            onIsPlayingChanged(engine.isPlaying)
        } else {
            tune.start {
                tunedAt = SystemClock.elapsedRealtime()
                if (archive != null) archive.start() else openLive()
            }
        }
        if (waiting) startAfterDelay() else if (playing) engine.play()
        else if (live) liveDelay = liveDelay.withPlaying(false, SystemClock.elapsedRealtime())
        if (adaptiveAudio != null) scope.launch {
            while (isActive) {
                delay(1_000L)
                adapt(engine.isPlaying)
            }
        }
    }

    private fun openLive() {
        val channel = owner.channel
        if (options.adaptive) {
            adaptive = AdaptiveLiveBuffer(size.durationMs, options.adaptiveTarget, options.adaptiveSpeed)
        }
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

    fun pausePendingStart() {
        if (waiting) playing = false else if (playing && !activelyPlaying) engine.pause()
    }

    fun seekLocal(position: Long, behindMs: Long) {
        liveDelay = liveDelay.afterSeek(behindMs, SystemClock.elapsedRealtime())
        engine.seekTo(position)
        if (behindMs == 0L) engine.play()
    }

    fun resumeRequest(): ReplayRequest? {
        val request = replay ?: return null
        // A handoff can be waiting for a guide refresh when onStop arrives. Carry the skip
        // past the original program end so resume resolves the next show instead of playing EOF.
        val position = if (changingProgram) {
            val offset = continuationOffset ?: return null
            (request.program.end - request.program.start) * 1000 + offset
        } else archive?.recoveryPositionMs ?: return null
        return request.copy(positionMs = position, paused = resumePaused)
    }

    fun reconnect() {
        if (closed || !unavailable || owner.session !== this) return
        val reconnect = reconnectReplay
        if (reconnect != null) reconnect() else owner.open(resumeRequest(), paused = resumePaused)
    }

    fun seekReplay(position: Long) {
        if (!closed && !changingProgram && !unavailable) archive?.seek(position)
    }

    private fun onReplayEvent(event: ReplayEvent) {
        if (closed || owner.session !== this) return
        when (event) {
            ReplayEvent.Live -> continuePlayback(goLive = true)
            ReplayEvent.Next -> continuePlayback()
            ReplayEvent.Reconnecting -> status = R.string.phone_live_reconnecting
            ReplayEvent.Skipping -> status = R.string.phone_live_recovery_skip
            is ReplayEvent.Interrupted -> {
                reconnectReplay = event.reconnect
                status = if (event.ended && event.reconnect == null) R.string.phone_live_ended
                    else R.string.phone_live_unavailable
            }
        }
    }

    // Do not release the engine inside Media3's own event dispatch. A selection, Live or
    // Back cancels this lookup and the wait for a still-airing show's first recorded minute.
    fun continuePlayback(offsetMs: Long = 0L, goLive: Boolean = false) {
        val current = replay ?: return
        if (closed || changingProgram) return
        continuationOffset = offsetMs.takeUnless { goLive }
        changingProgram = true
        status = R.string.phone_live_tuning
        scope.launch {
            yield()
            if (goLive) {
                owner.open(paused = resumePaused)
                return@launch
            }
            val channel = owner.channel
            val guide = owner.guide
            val next = guide.schedules.nextReplay(channel, current.program, guide.days(channel))
            if (closed || owner.session !== this@PhoneTune) return@launch
            if (next == null) {
                changingProgram = false
                status = when (engine.playbackState) {
                    Player.STATE_READY -> null
                    Player.STATE_BUFFERING -> R.string.phone_live_buffering
                    Player.STATE_ENDED -> R.string.phone_live_ended
                    else -> R.string.phone_live_unavailable
                }
                return@launch
            }
            val request = next.awaitContinuation(offsetMs) { !resumePaused }
            if (!closed && owner.session === this@PhoneTune) owner.open(request, paused = resumePaused)
        }
    }

    private fun adapt(active: Boolean) {
        val buffer = adaptive ?: return
        val previous = buffer.speed
        buffer.observe(engine, active && owner.multiview.reserved == null && audio?.canChangeSpeed == true, usingHls)
        trace?.averageAheadMs = buffer.averageAheadMs
        val delay = buffer.takeDelayMs()
        if (delay > 0L) liveDelay = liveDelay.copy(adaptiveMs = liveDelay.adaptiveMs + delay)
        if (previous != buffer.speed) engine.setPlaybackSpeed(buffer.speed)
    }

    private fun releaseRewind() {
        inheritedRewind?.release() ?: timeshift?.release()
        inheritedRewind = null
        timeshift = null
    }

    private fun recover(temporary: Boolean, problem: MultiviewProblem? = null) {
        if (tune.transport == null || closed) return
        startJob?.cancel()
        adapt(false)
        adaptive = null
        rendered = false
        trace?.endStall()
        val wait = tune.recover(temporary, problem, SystemClock.elapsedRealtime(), releaseSource = { failed ->
            releaseRewind()
            if (failed is LiveHls) usingHls = false
        }) {
            ready = false
            liveDelay = LivePlaybackDelay().withPlaying(playing || waiting, SystemClock.elapsedRealtime())
            trace?.retry()
            trace?.begin("live-retry", 0L)
            // Startup buffering has one deadline across all attempts of this tune.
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

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        this.videoSize = videoSize
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        activelyPlaying = isPlaying
        if (isPlaying && owner.hidden && hasAudio) heard = true
        if (live) tune.playingChanged(isPlaying, SystemClock.elapsedRealtime())
        if (!isPlaying) adapt(false)
        if (isPlaying && rendered) owner.watched()
    }

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        interrupted = playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!waiting) {
            playing = playWhenReady
            if (live) liveDelay = liveDelay.withPlaying(playWhenReady, SystemClock.elapsedRealtime())
        }
    }

    override fun onTracksChanged(tracks: Tracks) {
        this.tracks = LiveTracks(tracks)
        if (owner.hidden && tracks.lacksBackgroundAudio()) status = R.string.phone_live_audio_unavailable
        if (owner.hidden && activelyPlaying && hasAudio) heard = true
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (reason != Player.DISCONTINUITY_REASON_SEEK) return
        if (archive != null) {
            archive.onSeek(newPosition.positionMs)
            return
        }
        adapt(false)
        trace?.begin("local-seek", newPosition.positionMs)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        // Do not skip a silent archive, jump to live or retry a valid silent
        // response. The background owner reports the problem and releases it.
        if (owner.hidden && engine.currentTracks.lacksBackgroundAudio()) {
            status = R.string.phone_live_audio_unavailable
            return
        }
        when (playbackState) {
            Player.STATE_IDLE -> Unit
            Player.STATE_READY -> {
                trace?.endStall()
                if (archive?.onReady() == false) return
                ready = true
                if (!waiting && !changingProgram) status = null
            }
            Player.STATE_BUFFERING -> if (archive != null) {
                archive.onBuffering(played)
                if (status == R.string.phone_live_recovery_skip) return
                if (archive.retrying) status = R.string.phone_live_reconnecting
                else if (played && !changingProgram) status = R.string.phone_live_buffering
            } else if (ready && !waiting) {
                trace?.startStall()
                status = R.string.phone_live_buffering
            }
            Player.STATE_ENDED -> if (archive != null) {
                trace?.endStall()
                val hadOutput = played
                rendered = false
                heard = false
                archive.onEnded(hadOutput)
            } else recover(true)
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        if (tune.transport?.reportedFailure != true) trace?.playerError(error.errorCode)
        if (archive != null) {
            trace?.endStall()
            archive.onError(played, error)
            rendered = false
            heard = false
            return
        }
        if (owner.multiview.extra != null && (error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED)) {
            recover(true, MultiviewProblem.Resources)
            return
        }
        recover(timeshift?.expired == true || adaptiveAudio?.retryWithoutDecode(error) == true ||
            tune.canRetry(error.errorCode))
    }

    override fun close() {
        if (closed) return
        closed = true
        engine.removeListener(this)
        archive?.close()
        scope.cancel()
        trace?.finish()
        tune.close()
    }
}
