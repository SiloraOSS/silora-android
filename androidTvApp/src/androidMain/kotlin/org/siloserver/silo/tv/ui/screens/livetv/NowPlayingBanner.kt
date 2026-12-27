package org.siloserver.silo.tv.ui.screens.livetv

import android.content.res.Resources
import android.os.SystemClock
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Glow
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.text.NumberFormat
import java.util.Date
import kotlinx.coroutines.delay
import org.siloserver.silo.common.i18n.currentFormatLocale
import org.siloserver.silo.common.i18n.uppercaseForUi
import org.siloserver.silo.common.livetv.ChannelLogo
import org.siloserver.silo.common.livetv.GuideListings
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LIVE_REWIND_STEP_MS
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.common.livetv.LivePlaybackDelay
import org.siloserver.silo.common.livetv.ProgramSeekRange
import org.siloserver.silo.common.livetv.ProgramSeekSource
import org.siloserver.silo.common.livetv.ReplayRequest
import org.siloserver.silo.common.livetv.ReplayWindow
import org.siloserver.silo.common.livetv.TimeshiftBuffer
import org.siloserver.silo.common.livetv.adjacent
import org.siloserver.silo.common.livetv.archiveRewindStep
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.livetv.seekLimit
import org.siloserver.silo.common.livetv.sportsDescription
import org.siloserver.silo.common.livetv.sportsDisplayText
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.PlayerOsdStyle
import org.siloserver.silo.tv.ui.screens.player.TvPlayerChrome
import org.siloserver.silo.tv.ui.screens.player.audioChannelLayoutLabel
import org.siloserver.silo.tv.ui.screens.player.seekbarGlow
import org.siloserver.silo.common.player.audioFormatShortName
import org.siloserver.silo.common.ui.theme.uiStyleButtonShape
import org.siloserver.silo.tv.ui.theme.TvUiFontScale

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun NowPlayingBanner(
    channel: LiveChannel,
    logo: ChannelLogo?,
    listings: GuideListings,
    broadcasts: List<GuideProgram>,
    player: ExoPlayer?,
    estimatedFps: Float,
    available: Boolean,
    playing: Boolean,
    state: LiveBannerState,
    detailScroll: ScrollState,
    recent: List<LiveChannel>,
    onRecall: (LiveChannel) -> Unit,
    archiveDays: Int,
    replay: GuideProgram?,
    liveDelay: LivePlaybackDelay,
    onReplay: (ReplayRequest) -> Unit,
    timeshift: TimeshiftBuffer?,
    hlsRewind: Boolean,
    adaptiveBuffering: Boolean,
    forwardSkip: LiveForwardSkip,
    showAudioCodec: Boolean,
    onLocalSeek: (targetMs: Long, behindMs: Long) -> Unit,
    programRange: (GuideProgram) -> ProgramSeekRange,
    onProgramSeek: (ProgramSeekRange, Long) -> Unit,
    window: ReplayWindow,
    onSeek: (Long) -> Unit,
    onReconnect: (() -> Unit)?,
    bufferedSeek: (Long) -> Boolean,
    onNextProgram: (Long) -> Unit,
    onLive: () -> Unit,
    interruptedAtMs: Long? = null,
    onClearRecents: (() -> Unit)? = null,
    hideSportsScores: Boolean = false,
    onRecord: (() -> Unit)? = null,
) = key(channel.key, replay) {
    val (programs, api) = listings
    var wallTimeMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var videoFormat by remember(player) { mutableStateOf(player?.videoFormat) }
    var audioFormat by remember(player) { mutableStateOf(player?.audioFormat) }
    var positionMs by remember(player) { mutableLongStateOf(0L) }
    var durationMs by remember(player) { mutableLongStateOf(0L) }
    var seekable by remember(player) { mutableStateOf(false) }
    // The banner is recreated after it fades out. Focus is chosen before the first
    // progress update, so start with the player's actual Play/Pause capability.
    fun canPlayPause() = player?.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) == true
    var canPause by remember(player) { mutableStateOf(canPlayPause()) }
    var manualDelayMs by remember(player) { mutableLongStateOf(liveDelay.manualAt(SystemClock.elapsedRealtime())) }
    LaunchedEffect(player, window, liveDelay, interruptedAtMs) {
        while (true) {
            manualDelayMs = liveDelay.manualAt(SystemClock.elapsedRealtime())
            positionMs = interruptedAtMs ?: window.position(player?.currentPosition ?: 0L)
            // Reopening a growing recording briefly clears Media3's duration.
            // Keep the last recorded extent on screen until the new timeline arrives.
            player?.let { window.duration(it.duration, it.bufferedPosition) }
                ?.takeIf { it > 0 }?.let { durationMs = it }
            wallTimeMs = System.currentTimeMillis()
            videoFormat = player?.videoFormat
            audioFormat = player?.audioFormat
            canPause = canPlayPause()
            seekable = player?.isCurrentMediaItemSeekable == true &&
                player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            delay(500)
        }
    }

    // The broadcast keeps advancing while a viewer pauses or watches an earlier minute.
    val now = if (replay == null) (wallTimeMs - liveDelay.adaptiveMs - manualDelayMs) / 1000
        else (replay.start + positionMs / 1000).coerceIn(replay.start, replay.end)
    val broadcast = broadcasts.firstOrNull { now in it.start until it.end }
    val current = state.seekProgram ?: replay ?: broadcast ?: programs.firstOrNull { now in it.start until it.end }
    val nextAfter = state.seekProgram?.start ?: replay?.start ?: now
    val next = programs.firstOrNull { it.start > nextAfter }
    val context = LocalContext.current
    val locale = currentFormatLocale()
    val times = remember(context, locale, DateFormat.is24HourFormat(context)) { DateFormat.getTimeFormat(context) }
    fun time(seconds: Long) = times.format(Date(seconds * 1000))
    val panel = state.panel
    val focus = rememberPlaybackFocus()
    val pauseAvailable = available && canPause
    val scope = rememberCoroutineScope()
    val skips = remember(player, window) { ReplaySkips(scope) }
    DisposableEffect(skips, panel, available, playing, forwardSkip) {
        onDispose { skips.cancel() }
    }
    val pending = skips.pending
    val rewindEnabled = timeshift != null || hlsRewind
    val totalDelayMs = liveDelay.adaptiveMs + manualDelayMs
    fun localTarget(position: Long, delta: Long): Long? {
        if (replay != null || !seekable) return null
        val target = position + delta
        // HLS exposes a moving seekable window. Never feed its segments to the TS ring.
        if (hlsRewind) return target.takeIf { it in 0L until durationMs }
        return target.takeIf { timeshift?.contains(it, totalDelayMs - delta) == true }
    }
    val localRewind = localTarget(positionMs, -LIVE_REWIND_STEP_MS) != null
    val restartable = broadcast?.takeIf { replay == null && it.canOpenArchive(archiveDays, clockSeconds()) }
    fun rewindLive() = broadcast?.rewindLive(broadcasts, archiveDays, System.currentTimeMillis(),
        totalDelayMs, !playing, fromTimeshift = rewindEnabled)
    val replaySeek = available && replay != null && seekable
    val canRewind = when {
        pending != null -> pending.positionMs > 0
        replay != null -> replaySeek && positionMs > 0
        else -> available && (localRewind || rewindLive() != null)
    }
    val rewindStep = if (replay == null && pending == null && !localRewind && canRewind) {
        archiveRewindStep(totalDelayMs, rewindEnabled)
    } else LIVE_REWIND_STEP_MS
    val forwardStepMs = forwardSkip.durationMs
    val localForward = rewindEnabled && (manualDelayMs <= forwardStepMs || localTarget(positionMs, forwardStepMs) != null)
    val behindLive = if (adaptiveBuffering) manualDelayMs >= 1_000L else manualDelayMs > 0L
    val canForward = pending != null || replaySeek || (available && (localForward || restartable != null) && behindLive)
    val canGoLive = replay != null || behindLive || pending != null
    fun ProgramSeekSource?.canStart() = this == ProgramSeekSource.Local || this == ProgramSeekSource.Archive
    fun canStart(program: GuideProgram) = programRange(program).sourceForJump(0L).canStart()
    val currentRange = if (replay == null && (available || state.seekProgram != null)) {
        current?.let(programRange)
    } else null
    val canRestart = onReconnect != null || replaySeek || (available && currentRange?.sourceForJump(0L).canStart())
    // Prefer native schedule boundaries. Matched XMLTV rows may also supply local-only jumps.
    fun neighbor(forward: Boolean): GuideProgram? = if (!available) null
        else current?.adjacent(broadcasts, forward) ?: current?.adjacent(programs, forward)
    val previous = neighbor(false)
    val previousSource = previous?.let { programRange(it).sourceForJump(0L) }
    val previousProgram = previous?.takeIf { previousSource.canStart() }
    val nextProgram = neighbor(true)?.takeIf(::canStart)
    val hour = state.seekHour?.let(programRange) ?: if (available && rewindEnabled && replay == null && current == null) {
        listings.timeshiftHour(now, broadcasts, programRange)
    } else null
    val timeline = hour?.program ?: current
    // Playback can cross the hour while the viewer is still scrubbing the old one.
    val timelineNow = if (hour == null) now else now.coerceIn(hour.program.start, hour.program.end)
    val canPrevious = previousProgram != null || hour?.adjacentHour(forward = false) != null
    val canNext = nextProgram != null || hour?.adjacentHour(forward = true) != null

    // Follow the show at the playhead, including pause and adaptive delay. Keep the
    // observer keyed to the same start when the provider confirms the recording.
    if (panel == LiveBanner.Controls && replay == null && archiveDays > 0 &&
        previous != null && previousSource != ProgramSeekSource.Local
    ) {
        DisposableEffect(state, previous.start) {
            state.previousArchiveAt = previous.start
            onDispose { state.previousArchiveAt = null }
        }
    }
    fun jumpTo(program: GuideProgram?) {
        if (program == null) return
        skips.cancel()
        onProgramSeek(programRange(program), 0L)
    }
    fun jumpAdjacent(forward: Boolean) {
        if (hour == null) return jumpTo(if (forward) nextProgram else previousProgram)
        // The oldest point can move between focusing the button and pressing OK.
        val target = programRange(hour.program).adjacentHour(forward) ?: return
        skips.cancel()
        onProgramSeek(target, target.first)
    }
    fun seekLocal(delta: Long): Boolean {
        val engine = player ?: return false
        val target = localTarget(engine.currentPosition, delta) ?: return false
        manualDelayMs = (manualDelayMs - delta).coerceAtLeast(0L)
        onLocalSeek(target, manualDelayMs)
        return true
    }
    fun goLive() {
        skips.cancel()
        // A pause keeps accruing delay between the banner's progress samples.
        manualDelayMs = liveDelay.manualAt(SystemClock.elapsedRealtime())
        if (manualDelayMs > 0 && seekLocal(manualDelayMs)) {
            player?.play()
            return
        }
        // A pending rewind hasn't left the live feed yet.
        if (replay != null || manualDelayMs > 0) onLive()
    }
    fun skip(deltaMs: Long) {
        val engine = player ?: return
        val queued = skips.pending
        val forward = deltaMs > 0
        if (queued == null && rewindEnabled) {
            if (forward && manualDelayMs <= deltaMs) return goLive()
            if (seekLocal(deltaMs)) return
        }
        val nowMs = System.currentTimeMillis()
        val target = when {
            queued != null -> queued.step(deltaMs)
            replay != null -> ReplayRequest(replay, window.position(engine.currentPosition), !playing).step(deltaMs)
            !forward -> rewindLive() ?: return
            restartable != null -> ReplayRequest(restartable, nowMs - restartable.start * 1000 - totalDelayMs, !playing).step(deltaMs)
            else -> return
        }
        val reachesBuffer = replay == null && target.program.start * 1000L + target.positionMs >= nowMs - liveDelay.adaptiveMs
        if (forward && (reachesBuffer || target.program.nearLive(nowMs, target.positionMs))) {
            goLive()
            return
        }
        if (replay != null && forward) {
            target.nextProgramOffsetMs(nowMs)?.let { offset ->
                skips.cancel()
                onNextProgram(offset)
                return
            }
        }
        if (target.positionMs == 0L) focus.getValue(LiveControl.PlayPause).requestFocus()
        skips.submit(target, buffered = replay != null && bufferedSeek(target.positionMs)) {
            if (replay == null) onReplay(it) else onSeek(it.positionMs)
        }
    }
    val title = current?.title?.sportsDisplayText(hideSportsScores)?.ifBlank { stringResource(R.string.live_tv_guide_untitled) }
        ?: stringResource(if (api == null) R.string.live_tv_loading else R.string.live_tv_no_information)
    val upNext = next?.let {
        val nextTitle = it.title.sportsDisplayText(hideSportsScores).ifBlank { stringResource(R.string.live_tv_guide_untitled) }
        stringResource(R.string.live_tv_up_next, time(it.start), nextTitle)
    }
    val rawDescription = current?.description?.takeIf { it.isNotBlank() }
        ?: programs.firstOrNull { it.start == current?.start }?.description
    val description = remember(rawDescription, hideSportsScores) {
        rawDescription?.sportsDescription(hideSportsScores)?.takeIf { it.isNotBlank() }
    }
    val info = current?.let {
        val remaining = stringResource(R.string.live_tv_minutes_left, (it.end - now + 59) / 60)
        "${time(it.start)} – ${time(it.end)} · $remaining"
    }
    val timing = timeline?.let { program ->
        val target = state.seekTarget?.takeIf { panel == LiveBanner.Seek }
        val range = hour ?: currentRange
        val wallSeconds = wallTimeMs / 1000L
        // A growing catch-up snapshot may end well before the broadcast does.
        val liveEdge = when {
            range?.airing == true -> range.last
            replay != null && wallSeconds in program.start until program.end ->
                program.seekLimit(Long.MAX_VALUE, wallSeconds)
            else -> null
        }
        val aimed = pending?.takeIf { it.program == program }?.positionMs
        val elapsed = (timelineNow - program.start).coerceAtLeast(0) * 1000L
        val marker = when {
            target != null -> range?.let(state::liveMarker) ?: target
            aimed != null -> aimed
            replay != null -> positionMs
            liveEdge != null -> if (behindLive) liveEdge - manualDelayMs else liveEdge
            else -> elapsed
        }
        PlaybackTimeline(
            window = "${time(program.start)} – ${time(program.end)}",
            remaining = stringResource(R.string.live_tv_minutes_left, (program.end - timelineNow + 59) / 60),
            elapsedMs = elapsed,
            durationMs = (program.end - program.start) * 1000L,
            markerMs = marker,
            liveEdgeMs = liveEdge,
            seekableRanges = when {
                range != null -> range.seekableRanges
                replaySeek -> recordedRange(program.seekLimit(durationMs, wallSeconds, positionMs))
                else -> emptyList()
            },
        )
    }
    val positionOverride = when {
        pending != null && replay == null -> {
            val behind = System.currentTimeMillis() - liveDelay.adaptiveMs - pending.program.start * 1000 - pending.positionMs
            "−" + DateUtils.formatElapsedTime(behind.coerceAtLeast(0L) / 1000)
        }
        pending != null -> DateUtils.formatElapsedTime(pending.positionMs / 1000)
        (rewindEnabled || adaptiveBuffering) && behindLive ->
            stringResource(R.string.live_tv_behind_live, DateUtils.formatElapsedTime(manualDelayMs / 1000))
        else -> null
    }
    PlaybackBanner(
        state = state, detailScroll = detailScroll, focus = focus, infoOnly = state.showingInfo(replay != null),
        channelLabel = if (replay != null) stringResource(R.string.live_tv_replay_channel, channel.name) else channel.name,
        title = title, metadata = upNext, description = description, info = info, logo = logo,
        videoFormat = videoFormat, estimatedFps = estimatedFps, audioFormat = audioFormat, showAudioCodec = showAudioCodec,
        timeline = timing, positionOverride = positionOverride,
        recent = recent, onRecall = onRecall, onClearRecents = onClearRecents,
        playing = playing, rewindStep = rewindStep, forwardSkip = forwardSkip,
        actions = PlaybackActions(
            previous = if (canPrevious) ({ jumpAdjacent(forward = false) }) else null,
            next = if (canNext) ({ jumpAdjacent(forward = true) }) else null,
            rewind = if (canRewind) ({ skip(-LIVE_REWIND_STEP_MS) }) else null,
            forward = if (canForward) ({ skip(forwardStepMs) }) else null,
            live = if (canGoLive) ::goLive else null,
            record = onRecord?.let { record -> { skips.cancel(); record() } },
            playPause = if (pauseAvailable) ({
                skips.cancel()
                if (player?.playWhenReady == true) player.pause() else player?.play()
            }) else null,
            restart = if (canRestart) ({
                skips.cancel()
                when {
                    onReconnect != null -> {
                        state.control = LiveControl.PlayPause
                        onReconnect()
                    }
                    replay == null -> jumpTo(current)
                    else -> onSeek(0L)
                }
            }) else null,
        ),
        reconnect = onReconnect != null, unavailable = !available,
    )
}

internal fun recordedRange(limitMs: Long) = if (limitMs > 0L) listOf(0L..limitMs) else emptyList()

internal class PlaybackTimeline(
    val window: String,
    val remaining: String,
    val elapsedMs: Long,
    val durationMs: Long,
    val markerMs: Long,
    val liveEdgeMs: Long? = null,
    val seekableRanges: List<LongRange> = emptyList(),
) {
    fun progressAt(positionMs: Long) = (positionMs.toFloat() / durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
}

// Unavailable transport controls keep their place. Record is optional and
// the live indicator becomes a button only while behind live.
internal class PlaybackActions(
    val playPause: (() -> Unit)?,
    val rewind: (() -> Unit)?,
    val forward: (() -> Unit)?,
    val restart: (() -> Unit)?,
    val previous: (() -> Unit)? = null,
    val next: (() -> Unit)? = null,
    val live: (() -> Unit)? = null,
    val record: (() -> Unit)? = null,
) {
    operator fun get(control: LiveControl): (() -> Unit)? = when (control) {
        LiveControl.Previous -> previous
        LiveControl.Next -> next
        LiveControl.PlayPause -> playPause
        LiveControl.Rewind -> rewind
        LiveControl.Forward -> forward
        LiveControl.Record -> record
        LiveControl.Restart -> restart
        LiveControl.Live -> live
    }
}

@Composable
private fun rememberPlaybackFocus() = remember { LiveControl.entries.associateWith { FocusRequester() } }

private val refinedOsd: Boolean
    @Composable get() = LocalPlayerOsdStyle.current == PlayerOsdStyle.Refined

/** The renderer is source independent. A local recording needs no guide, archive or provider session. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun PlaybackBanner(
    state: LiveBannerState,
    detailScroll: ScrollState,
    channelLabel: String,
    title: String,
    metadata: String?,
    description: String?,
    infoOnly: Boolean,
    info: String?,
    videoFormat: Format?,
    audioFormat: Format?,
    estimatedFps: Float,
    showAudioCodec: Boolean,
    timeline: PlaybackTimeline?,
    playing: Boolean,
    forwardSkip: LiveForwardSkip,
    actions: PlaybackActions,
    rewindStep: Long = LIVE_REWIND_STEP_MS,
    logo: ChannelLogo? = null,
    positionOverride: String? = null,
    focus: Map<LiveControl, FocusRequester> = rememberPlaybackFocus(),
    recent: List<LiveChannel> = emptyList(),
    onRecall: (LiveChannel) -> Unit = {},
    onClearRecents: (() -> Unit)? = null,
    reconnect: Boolean = false,
    unavailable: Boolean = false,
    isRecordingPlayback: Boolean = false,
) {
    val locale = currentFormatLocale()
    val panel = state.panel
    val frameRate = remember(locale) { NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 } }
    val resources = LocalResources.current
    val audioLabel = remember(audioFormat, resources, showAudioCodec) {
        audioFormat?.liveAudioLabel(resources, showAudioCodec)
    }
    val videoLabels = buildList {
        videoFormat?.let {
            if (it.width > 0 && it.height > 0) add("${it.width}×${it.height}")
            if (it.frameRate.isFinite() && it.frameRate > 0f) add(stringResource(R.string.live_tv_fps, frameRate.format(it.frameRate)))
            else if (estimatedFps.isFinite() && estimatedFps > 0f) add(stringResource(R.string.live_tv_estimated_fps, frameRate.format(estimatedFps)))
        }
    }
    val expanded = panel == LiveBanner.Details
    fun control(id: LiveControl) = Modifier
        .focusProperties { if (state.panel != LiveBanner.Controls) canFocus = false }
        .focusRequester(focus.getValue(id))
        .onFocusChanged { if (it.isFocused) state.control = id }
    val chrome = TvPlayerChrome
    val text = chrome.OverlayText
    val secondary = chrome.palette?.mutedText ?: text.copy(alpha = .82f)
    val accent = if (chrome.palette != null) chrome.Progress else MaterialTheme.colorScheme.primary
    val refined = refinedOsd
    val sectionGap = 7.dp
    val panelTransitionMs = 220
    BannerColumn {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (logo != null) {
                val bounds = Modifier.size(97.dp, 72.dp)
                LiveChannelLogo(logo, if (refined) bounds.clip(RoundedCornerShape(6.dp)) else bounds)
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (refined) channelLabel.uppercaseForUi() else channelLabel,
                        // Keep the provider's spelling for screen readers.
                        modifier = Modifier.weight(1f, fill = false).semantics { this.text = AnnotatedString(channelLabel) },
                        // Some focus outlines are dark against video. Use the brighter theme accent.
                        color = if (refined) maxOf(chrome.Highlight, chrome.Progress, compareBy { it.luminance() }) else secondary,
                        style = if (refined) MaterialTheme.typography.labelLarge.copy(
                            fontSize = 15.sp, letterSpacing = .135.em, shadow = chrome.TextShadow,
                        ) else MaterialTheme.typography.labelLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (info != null) AnimatedVisibility(
                        visible = infoOnly,
                        enter = fadeIn(tween(panelTransitionMs)),
                        exit = fadeOut(tween(panelTransitionMs)),
                    ) {
                        Text(info, color = secondary,
                            style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Text(
                    title, color = text,
                    style = if (refined) MaterialTheme.typography.headlineLarge.copy(
                        fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-.035).em,
                    ) else MaterialTheme.typography.headlineMedium,
                    maxLines = if (expanded) 2 else 1, overflow = TextOverflow.Ellipsis,
                )
                ProgramMetadataRow(metadata, videoLabels, audioLabel, text, secondary)
            }
        }
        // Keep the shared header mounted while the body changes height under it.
        AnimatedContent(
            targetState = infoOnly,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = {
                (fadeIn(tween(panelTransitionMs)) togetherWith fadeOut(tween(panelTransitionMs)))
                    .using(SizeTransform { _, _ -> tween(panelTransitionMs) })
            },
            label = "Live TV info and controls",
        ) { compact ->
            Column(
                Modifier.fillMaxWidth().padding(bottom = when {
                    compact -> 22.dp
                    refined -> 12.dp
                    else -> 10.dp
                }),
            ) {
                if (compact) {
                    if (description != null) {
                        Spacer(Modifier.height(sectionGap))
                        Text(description, color = text, style = MaterialTheme.typography.bodyLarge,
                            maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    // A gap from the parent Column would disappear in one frame after the exit animation.
                    AnimatedVisibility(visible = expanded) {
                        Column(
                            Modifier.padding(top = sectionGap + 6.dp, bottom = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(description ?: stringResource(R.string.live_tv_no_description), color = text, style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.heightIn(max = 165.dp).verticalScroll(detailScroll))
                            if (detailScroll.maxValue in 1 until Int.MAX_VALUE) {
                                Text(stringResource(R.string.live_tv_read_more), color = secondary, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    timeline?.let { timing ->
                        Spacer(Modifier.height(if (refined) 12.dp else sectionGap))
                        val labelStyle = if (refined) MaterialTheme.typography.labelMedium.copy(fontSize = 17.sp, lineHeight = 24.sp)
                            else MaterialTheme.typography.labelMedium
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (refined) 14.dp else 12.dp)) {
                            Text(timing.window, color = secondary, style = labelStyle)
                            ProgramProgress(timing, accent, panel == LiveBanner.Seek, Modifier.weight(1f))
                            Text(timing.remaining, color = secondary, style = labelStyle)
                        }
                    }
                    Spacer(Modifier.height(if (refined) 4.dp else sectionGap))
                    PlayerDock(state, recent, onRecall, onClearRecents) {
                        Box(Modifier.weight(1f)) {
                            if (positionOverride != null) {
                                Text(positionOverride, color = text, style = MaterialTheme.typography.labelLarge)
                            } else timeline?.let {
                                val elapsed = DateUtils.formatElapsedTime(it.elapsedMs / 1000)
                                val length = DateUtils.formatElapsedTime(it.durationMs / 1000)
                                if (!refined) {
                                    Text("$elapsed / $length", color = secondary, style = MaterialTheme.typography.labelLarge)
                                } else Text(
                                    buildAnnotatedString {
                                        withStyle(SpanStyle(color = text, fontWeight = FontWeight.SemiBold, fontSize = 21.sp)) {
                                            append(elapsed)
                                        }
                                        withStyle(SpanStyle(color = text.copy(alpha = .44f))) { append(" / ") }
                                        append(length)
                                    },
                                    color = secondary, style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        TransportControls(actions, playing, rewindStep, forwardSkip, ::control)
                        // Equal side weights keep the transport centered with or without Record.
                        Row(
                            Modifier.weight(1f).padding(end = DockPadding),
                            horizontalArrangement = Arrangement.spacedBy(if (refined || reconnect) 8.dp else 10.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            actions.record?.let { record ->
                                val label = stringResource(R.string.dvr_record)
                                BannerControl(
                                    Icons.Rounded.FiberManualRecord, label, record, control(LiveControl.Record).bannerSurface(),
                                    caption = label, record = true, horizontalPadding = when {
                                        !refined -> 8.dp
                                        reconnect -> 6.dp
                                        else -> 10.dp
                                    },
                                )
                            }
                            val restartLabel = stringResource(when {
                                reconnect -> R.string.live_tv_reconnect
                                isRecordingPlayback -> R.string.live_tv_restart
                                else -> R.string.live_tv_player_restart
                            })
                            BannerControl(
                                if (reconnect) Icons.Rounded.Refresh else Icons.Rounded.Replay, restartLabel,
                                actions.restart, control(LiveControl.Restart).bannerSurface(), caption = restartLabel,
                                horizontalPadding = when {
                                    reconnect -> 6.dp
                                    refined -> 10.dp
                                    else -> 8.dp
                                },
                            )
                            if (isRecordingPlayback) {
                                val label = stringResource(R.string.live_tv_return_live)
                                BannerControl(Icons.Rounded.Sensors, label, null, control(LiveControl.Live).bannerSurface(), caption = label)
                            } else {
                                LiveIndicator(actions.live, control(LiveControl.Live))
                            }
                        }
                        val enabled = actions[state.control] != null
                        val pauseAvailable = actions.playPause != null
                        val canGoLive = actions.live != null
                        LaunchedEffect(panel, enabled, pauseAvailable, canGoLive, unavailable, reconnect) {
                            if (panel == LiveBanner.Controls) {
                                val target = when {
                                    reconnect -> LiveControl.Restart
                                    enabled -> state.control
                                    pauseAvailable -> LiveControl.PlayPause
                                    unavailable && canGoLive -> LiveControl.Live
                                    state.control == LiveControl.Record || state.control == LiveControl.Live ->
                                        LiveControl.entries.firstOrNull { actions[it] != null }
                                    else -> null
                                }
                                target?.let { focus.getValue(it).requestFocus() }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BannerColumn(content: @Composable ColumnScope.() -> Unit) {
    // Keep the compact header and fixed control row at the TV theme's 100% text size.
    // Retain display density so dp spacing and focus outlines still match the screen.
    val density = LocalDensity.current.density
    val bannerDensity = remember(density) { Density(density, fontScale = TvUiFontScale) }
    CompositionLocalProvider(LocalDensity provides bannerDensity) {
        Column(Modifier.fillMaxWidth().padding(horizontal = if (refinedOsd) 34.dp else 28.dp), content = content)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun Format.liveAudioLabel(resources: Resources, showCodec: Boolean): String? {
    val layout = audioChannelLayoutLabel(channelCount, resources)
    if (!showCodec) return layout
    val mime = sampleMimeType?.takeUnless { it == MimeTypes.AUDIO_UNKNOWN || it.isBlank() }
        ?: MimeTypes.getAudioMediaMimeType(codecs) ?: return null
    val codec = when (mime) {
        MimeTypes.AUDIO_AC3 -> "DD"
        MimeTypes.AUDIO_E_AC3 -> "DD+"
        MimeTypes.AUDIO_E_AC3_JOC -> "Atmos"
        MimeTypes.AUDIO_AC4 -> "AC-4"
        MimeTypes.AUDIO_MPEG_L1 -> "MP1"
        MimeTypes.AUDIO_MPEG_L2 -> "MP2"
        MimeTypes.AUDIO_DTS_EXPRESS -> "DTS Express"
        MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_TRUEHD,
        MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_UHD_P2,
        MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_VORBIS, MimeTypes.AUDIO_FLAC,
        MimeTypes.AUDIO_ALAC, MimeTypes.AUDIO_RAW, MimeTypes.AUDIO_WAV -> audioFormatShortName(mime) ?: return null
        else -> return null
    }
    return if (layout == null) codec else "$codec $layout"
}

@Composable
private fun ProgramMetadataRow(
    metadata: String?,
    videoLabels: List<String>,
    audioLabel: String?,
    text: Color,
    secondary: Color,
) {
    val hasBadges = videoLabels.isNotEmpty() || audioLabel != null
    if (metadata == null && !hasBadges) return
    Row(
        // Keep the title steady as format information arrives during tuning.
        Modifier.fillMaxWidth().heightIn(min = 26.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (metadata != null) {
            Text(
                metadata, modifier = Modifier.weight(1f), color = secondary,
                style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (hasBadges) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                videoLabels.forEach { FormatBadge(it, text) }
                audioLabel?.let { FormatBadge(it, text, audio = true) }
            }
        }
    }
}

@Composable
private fun FormatBadge(label: String, color: Color, audio: Boolean = false) {
    Row(
        Modifier.background(color.copy(alpha = .18f), RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (audio) {
            Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, Modifier.size(18.dp), tint = color)
        }
        Text(label, color = color, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val RecentTileSize = 84.dp
private val DockPadding = 6.dp
private const val DockSlideMillis = 240

@Composable
private fun PlayerDock(
    state: LiveBannerState,
    recent: List<LiveChannel>,
    onRecall: (LiveChannel) -> Unit,
    onClearRecents: (() -> Unit)?,
    controls: @Composable RowScope.() -> Unit,
) {
    // Both rows travel the same distance inside the space below the timeline.
    // When the banner itself fades out, don't bring the other row back in.
    val panel = state.panel
    val showing = panel != LiveBanner.Hidden && !panel.showingTools
    val enter = fadeIn(tween(190, delayMillis = 50))
    val exit = fadeOut(tween(170))
    Box(Modifier.fillMaxWidth().height(RecentTileSize + DockPadding * 2).clipToBounds()) {
        if (panel == LiveBanner.Seek) {
            Text(stringResource(R.string.live_tv_seek_hint), Modifier.align(Alignment.BottomCenter),
                style = MaterialTheme.typography.labelMedium, color = TvPlayerChrome.OverlayText,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        AnimatedVisibility(
            visible = showing && panel != LiveBanner.Recent,
            enter = enter + slideInVertically(tween(DockSlideMillis)) { -it },
            exit = if (showing) exit + slideOutVertically(tween(DockSlideMillis)) { -it } else exit,
        ) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, content = controls)
        }
        AnimatedVisibility(
            visible = panel == LiveBanner.Recent,
            enter = enter + slideInVertically(tween(DockSlideMillis)) { it },
            exit = if (showing) exit + slideOutVertically(tween(DockSlideMillis)) { it } else exit,
        ) {
            RecentChannels(recent, state, onRecall, onClearRecents)
        }
    }
}

@Composable
private fun ProgramProgress(
    timing: PlaybackTimeline, accent: Color, seeking: Boolean, modifier: Modifier,
) {
    val position = timing.markerMs
    val liveEdge = timing.liveEdgeMs
    val chrome = TvPlayerChrome
    // Keep the same track between the time labels. The thumb and its readout
    // use the space above the controls without resizing the row or the banner.
    BoxWithConstraints(modifier.height(16.dp), contentAlignment = Alignment.CenterStart) {
        val width = maxWidth
        val progress = timing.progressAt(position)
        val marker = width * progress
        // Preserve ordinary program progress on channels without a seek window.
        val trackAlpha = if (timing.seekableRanges.isEmpty()) .28f else .14f
        val spans = timing.seekableRanges.ifEmpty { listOf(0L..position) }
        val track = spans.fold(Modifier.fillMaxWidth().height(4.dp)) { bar, span ->
            val playedEnd = minOf(progress, timing.progressAt(span.last))
            bar.seekbarGlow(chrome.ProgressGlow, playedEnd, timing.progressAt(span.first))
        }
        Box(track.clip(CircleShape).background(chrome.OverlayText.copy(alpha = trackAlpha))) {
            // Expired history is muted. Only actual footage gets the brighter forward fill.
            Box(Modifier.fillMaxHeight().width(marker).background(chrome.OverlayText.copy(alpha = .10f)))
            for (span in spans) {
                val start = width * timing.progressAt(span.first)
                val end = width * timing.progressAt(span.last)
                val segment = Modifier.offset(x = start).fillMaxHeight()
                Box(segment.width(end - start).background(chrome.OverlayText.copy(alpha = .40f)))
                val played = minOf(marker, end) - start
                if (played > 0.dp) Box(segment.width(played).background(accent))
            }
        }
        val liveColor = Color(0xfffa5656)
        if (liveEdge != null && position < liveEdge) {
            val end = width * timing.progressAt(liveEdge)
            Box(Modifier.offset(x = end - 2.dp).size(4.dp, 16.dp).background(liveColor, CircleShape))
        }
        if (!seeking) return@BoxWithConstraints
        val atLive = position == liveEdge
        Box(Modifier.offset(x = marker - 8.dp).size(16.dp)
            .background(if (atLive) liveColor else chrome.Highlight, CircleShape))
        val chipWidth = minOf(84.dp, width)
        val chipLeft = (marker - chipWidth / 2).coerceIn(0.dp, width - chipWidth)
        Box(Modifier.offset(x = chipLeft, y = if (refinedOsd) 21.dp else 24.dp).width(chipWidth).requiredHeight(24.dp)
            .background(chrome.FocusFill, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center) {
            Text(if (atLive) stringResource(R.string.live_tv_return_live) else DateUtils.formatElapsedTime(position / 1000),
                style = MaterialTheme.typography.labelLarge, color = chrome.Ink, maxLines = 1)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun RecentChannels(
    channels: List<LiveChannel>,
    state: LiveBannerState,
    onRecall: (LiveChannel) -> Unit,
    onClearRecents: (() -> Unit)?,
) {
    val canClear = channels.isNotEmpty() && onClearRecents != null
    val initial = remember(state.panel) {
        when (val target = state.recentFocus) {
            is RecentFocus.Station -> channels.indexOfFirst { it.key == target.key }.coerceAtLeast(0)
            RecentFocus.Clear -> if (canClear) channels.size else 0
            null -> 0
        }
    }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (initial - 3).coerceAtLeast(0))
    val focus = remember { FocusRequester() }
    var needsFocus by remember(state.panel) { mutableStateOf(state.panel == LiveBanner.Recent) }
    val title = stringResource(R.string.live_tv_recent)
    LazyRow(
        modifier = Modifier.fillMaxSize().semantics { paneTitle = title },
        state = list,
        contentPadding = PaddingValues(DockPadding),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(
            count = channels.size + if (canClear) 1 else 0,
            key = { channels.getOrNull(it)?.key ?: "clear-recents" },
        ) { index ->
            val item = channels.getOrNull(index)
            Surface(
                onClick = {
                    if (item != null) onRecall(item)
                    else if (state.panel == LiveBanner.Recent) {
                        state.back()
                        onClearRecents?.invoke()
                    }
                },
                modifier = Modifier.size(RecentTileSize)
                    .focusProperties { canFocus = state.panel == LiveBanner.Recent }
                    .then(if (index == initial) Modifier.focusRequester(focus) else Modifier)
                    .onFocusChanged {
                        if (it.isFocused && state.panel == LiveBanner.Recent) {
                            state.recentFocus = if (item == null) RecentFocus.Clear else RecentFocus.Station(item.key)
                        }
                    },
                shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
                colors = liveControlColors(Color(0xFF23303C)),
                border = liveControlBorder(RoundedCornerShape(12.dp)),
            ) {
                Column(Modifier.fillMaxSize().padding(5.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceEvenly) {
                    val logo = item?.logo
                    if (logo != null) LiveChannelLogo(logo, Modifier.size(62.dp, 32.dp))
                    else Icon(if (item == null) Icons.Rounded.DeleteSweep else Icons.Rounded.Tv, null, Modifier.size(28.dp))
                    Text(item?.name ?: stringResource(R.string.live_tv_clear_recents), style = MaterialTheme.typography.labelLarge,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (index == initial && needsFocus) LaunchedEffect(Unit) {
                focus.requestFocus()
                needsFocus = false
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun liveControlColors(defaultContainer: Color) = ClickableSurfaceDefaults.colors(
    containerColor = TvPlayerChrome.palette?.raised ?: defaultContainer,
    contentColor = TvPlayerChrome.OverlayText,
    focusedContainerColor = TvPlayerChrome.palette?.focusedSurface ?: Color.White,
    focusedContentColor = TvPlayerChrome.palette?.onFocusedSurface ?: Color.Black,
    disabledContainerColor = TvPlayerChrome.OverlayText.copy(alpha = .065f),
    disabledContentColor = TvPlayerChrome.OverlayText.copy(alpha = .38f),
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun liveControlBorder(shape: Shape) = TvPlayerChrome.FocusOutline?.let { outline ->
    ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, outline), shape = shape))
} ?: ClickableSurfaceDefaults.border()

// A single shaded surface unifies the five transport keys. Only the focused key
// gets its own fill. The separate actions use the same finish at lower opacity.
@Composable
private fun Modifier.bannerSurface(transport: Boolean = false, opacity: Float = 1f): Modifier {
    if (!refinedOsd || opacity <= 0f) return this
    val shape = uiStyleButtonShape(CircleShape)
    val panel = TvPlayerChrome.palette?.raised ?: Color(0xff303030)
    val face = panel.copy(alpha = (if (transport) .75f else .68f) * opacity)
    val highlight = Brush.verticalGradient(
        0f to Color.White.copy(alpha = .055f * opacity),
        .6f to Color.Transparent,
        1f to Color.Black.copy(alpha = .10f * opacity),
    )
    val rim = Brush.verticalGradient(
        0f to Color.White.copy(alpha = .18f * opacity),
        1f to Color.White.copy(alpha = .06f * opacity),
    )
    return background(face, shape).background(highlight, shape).border(.75.dp, rim, shape)
}

@Composable
private fun TransportControls(
    actions: PlaybackActions,
    playing: Boolean,
    rewindStep: Long,
    forwardSkip: LiveForwardSkip,
    control: (LiveControl) -> Modifier,
) {
    val rewindSeconds = (rewindStep + 999) / 1000
    val refined = refinedOsd
    val skipWidth = if (refined) 72.dp else Dp.Unspecified
    val skipPadding = if (refined) 0.dp else 10.dp
    Row(
        if (refined) Modifier.height(52.dp).bannerSurface(transport = true).padding(horizontal = 6.dp)
        else Modifier.fillMaxHeight(),
        horizontalArrangement = Arrangement.spacedBy(if (refined) 4.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BannerControl(
            Icons.Rounded.SkipPrevious, stringResource(R.string.live_tv_previous_program),
            actions.previous, control(LiveControl.Previous),
        )
        if (!refined) Spacer(Modifier.width(8.dp))
        BannerControl(
            Icons.Rounded.FastRewind, stringResource(R.string.live_tv_rewind, rewindSeconds),
            actions.rewind, control(LiveControl.Rewind),
            stringResource(R.string.live_tv_rewind_live_duration, rewindSeconds),
            contentWidth = skipWidth, horizontalPadding = skipPadding,
        )
        if (!refined) Spacer(Modifier.width(10.dp))
        BannerControl(
            if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            stringResource(if (playing) R.string.live_tv_pause else R.string.live_tv_play),
            actions.playPause, control(LiveControl.PlayPause),
        )
        if (!refined) Spacer(Modifier.width(10.dp))
        BannerControl(
            Icons.Rounded.FastForward, stringResource(R.string.live_tv_forward, forwardSkip.seconds),
            actions.forward, control(LiveControl.Forward),
            stringResource(R.string.live_tv_skip_duration, forwardSkip.seconds),
            contentWidth = skipWidth, horizontalPadding = skipPadding,
        )
        if (!refined) Spacer(Modifier.width(8.dp))
        BannerControl(
            Icons.Rounded.SkipNext, stringResource(R.string.live_tv_next_program),
            actions.next, control(LiveControl.Next),
        )
    }
}

private val LiveButtonWidth = 78.dp
private val LiveRed = Color(0xffff525b)

// Animate only the backing. LIVE is a status, so it must leave the focus path
// as soon as Go live is no longer available.
@Composable
private fun LiveIndicator(onGoLive: (() -> Unit)?, modifier: Modifier) {
    val refined = refinedOsd
    val background = if (refined) {
        val backing by animateFloatAsState(if (onGoLive == null) 0f else 1f, tween(150), label = "Go live fill")
        Modifier.bannerSurface(opacity = backing)
    } else if (onGoLive == null) {
        val fill = TvPlayerChrome.palette?.raised ?: Color.White.copy(alpha = .17f)
        Modifier.background(fill.copy(alpha = fill.alpha / 3f), uiStyleButtonShape(CircleShape))
    } else Modifier
    Box(Modifier.size(LiveButtonWidth, if (refined) 38.dp else 36.dp).then(background)) {
        if (onGoLive != null) {
            val label = stringResource(R.string.live_tv_go_live)
            BannerControl(null, label, onGoLive, modifier, caption = label,
                contentWidth = LiveButtonWidth, horizontalPadding = 0.dp)
        } else {
            Row(
                Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp, if (refined) Alignment.End else Alignment.CenterHorizontally),
            ) {
                Icon(Icons.Rounded.Sensors, contentDescription = null, tint = LiveRed, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.live_tv_live_status), color = TvPlayerChrome.OverlayText,
                    style = if (refined) MaterialTheme.typography.labelLarge.copy(fontSize = 17.sp, letterSpacing = .045.em)
                        else MaterialTheme.typography.labelLarge,
                    maxLines = 1)
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun BannerControl(
    icon: ImageVector?,
    description: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    caption: String? = null,
    record: Boolean = false,
    contentWidth: Dp = Dp.Unspecified,
    horizontalPadding: Dp = 10.dp,
) {
    val enabled = onClick != null
    val shape = uiStyleButtonShape(CircleShape)
    val chrome = TvPlayerChrome
    val refined = refinedOsd
    Surface(
        onClick = onClick ?: {},
        enabled = enabled,
        modifier = modifier.focusProperties { canFocus = enabled }
            .semantics { contentDescription = description },
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = if (refined) 1.045f else 1.06f),
        colors = if (!refined) liveControlColors(Color.White.copy(alpha = .17f)) else ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = chrome.OverlayText,
            focusedContainerColor = chrome.FocusFill,
            focusedContentColor = chrome.Ink,
            disabledContainerColor = Color.Transparent,
            // TV Surface also dims disabled content.
            disabledContentColor = chrome.OverlayText.copy(alpha = .72f),
        ),
        border = liveControlBorder(shape),
        glow = ClickableSurfaceDefaults.glow(
            focusedGlow = if (refined && chrome.palette?.hasFocusGlow == true) {
                Glow(chrome.Highlight.copy(alpha = .16f), 12.dp)
            } else Glow.None,
        ),
    ) {
        Row(
            Modifier.size(width = contentWidth, height = when {
                caption == null -> 44.dp
                refined -> 38.dp
                else -> 36.dp
            })
                .padding(horizontal = horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        ) {
            if (icon != null && record) {
                Icon(icon, contentDescription = null, tint = LiveRed, modifier = Modifier.size(12.dp))
            } else if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(if (caption == null) 24.dp else 20.dp))
            }
            if (caption != null) Text(
                caption, style = if (refined) MaterialTheme.typography.labelLarge.copy(fontSize = 17.sp)
                    else MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = if (refined) TextOverflow.Ellipsis else TextOverflow.Clip,
            )
        }
    }
}
