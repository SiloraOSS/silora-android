package org.siloserver.silo.android.ui.screens.livetv

import android.content.pm.ActivityInfo
import android.graphics.Rect
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAndroidRect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.koin.compose.koinInject
import org.siloserver.silo.android.ui.screens.player.ProvidePlayerChrome
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.GuideListings
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.LiveTile
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.livetv.displayName
import org.siloserver.silo.common.livetv.hideSportsScores
import org.siloserver.silo.common.livetv.listings
import org.siloserver.silo.common.livetv.sportsDisplayText
import org.siloserver.silo.common.profiles.ProfileAwayTracker

/** A single clock for all visible rows, independent of the guide refresh interval. */
@Composable
internal fun rememberGuideClock(): State<Long> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(clockSeconds(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                value = clockSeconds()
                delay(1000L - System.currentTimeMillis() % 1000L)
            }
        }
    }
}

internal class PhonePanel {
    var full by mutableStateOf(false)
    var controls by mutableStateOf(true)
    var menu by mutableStateOf(false)
    var tool by mutableStateOf<PhonePlayerTool?>(null)
    var interaction by mutableIntStateOf(0)
    var scrubbing by mutableStateOf(false)
    var skipSeconds by mutableIntStateOf(0)

    fun restartTimer() { interaction++ }

    fun expand(value: Boolean) {
        restartTimer()
        controls = true
        full = value
        menu = false
    }

    fun skip(program: PhoneProgram, forward: Boolean, seconds: Int): Boolean {
        if (!program.skip(forward)) return false
        interaction++
        skipSeconds = if (forward) seconds else -15
        return true
    }
}

@OptIn(ExperimentalLayoutApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun PhoneChannelScreen(
    catalog: PhoneLiveCatalog,
    initialChannel: LiveChannel,
    initialGuide: PlaylistGuide,
    options: PhonePlaybackOptions,
    onPlayerVisible: (Boolean) -> Unit,
    onFavorite: (LiveChannel) -> Unit,
    onWatched: (LiveChannel) -> Unit,
    onBack: () -> Unit,
    initialRecording: GuideProgram? = null,
    group: List<LiveChannel> = emptyList(),
    multiview: LiveMultiview<LiveTile>,
    retained: PhonePlayback? = null,
    onDelayedPlayback: (Boolean) -> Unit = {},
    fromSports: Boolean = false,
    onPromoted: (LiveChannel) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val audio = koinInject<PhoneLiveAudio>()
    val sources by rememberUpdatedState(remember(catalog.guides, catalog.favorites, catalog.recent, group) {
        catalog.multiviewSources(group)
    })
    val ui = remember(catalog, multiview) { PhonePlaybackUi(onWatched, onPromoted) { sources } }
    val playback = remember(catalog, multiview) {
        if (retained == null) {
            PhonePlayback(context, catalog.http, initialChannel, initialGuide, options, ui, initialRecording, multiview)
        } else retained.takeIf { audio.returning(catalog.store) === it && it.channel.key == initialChannel.key }
    }
    if (playback == null || playback.finished) {
        val activity = LocalActivity.current
        LaunchedEffect(Unit) {
            // A media Stop can arrive from a headset while the Activity is
            // pinned. Never replace the picture with a tiny, private guide.
            if (activity?.isInPictureInPictureMode == true) activity.finish() else onBack()
        }
        return
    }
    val panel = remember(playback) { PhonePanel().apply { full = playback.returnFullScreen } }
    SideEffect {
        playback.returnFullScreen = panel.full
        playback.fromSports = fromSports
    }
    val channel = playback.channel
    val guide = playback.guide
    val state = remember(playback, channel.key) { PhoneScheduleState(initialRecording, playback.returnSchedule) }
    val currentSchedule by rememberUpdatedState(state)
    WatchMultiviewMemory(context, playback.multiview)
    DisposableEffect(playback, ui) {
        playback.attach(ui, initialGuide)
        onPlayerVisible(true)
        onDispose {
            if (playback.hidden && playback.attached(ui)) playback.returnSchedule = currentSchedule.position()
            playback.detach(ui, catalog.store)
            onPlayerVisible(false)
        }
    }
    PhonePlaybackLifecycle(playback, catalog, koinInject<ProfileAwayTracker>().selectionRequired, ui)
    val pictures = playback.pictures
    BackHandler {
        when {
            pictures.active -> pictures.exit()
            panel.full -> panel.expand(false)
            else -> onBack()
        }
    }
    val tune = playback.session
    var videoBounds by remember { mutableStateOf<Rect?>(null) }
    val pip = phonePictureInPicture(tune, videoBounds, multiview = pictures.active)
    val inPip = pip.inPip
    val embedded = !inPip && !panel.full && !pictures.active
    val days = guide.days(channel)
    var archiveAt by remember(channel.key) { mutableStateOf<Long?>(null) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val listings = if (lifecycle.isAtLeast(Lifecycle.State.STARTED)) {
        guide.schedules.listings(channel, days, checkArchiveAt = archiveAt)
    } else GuideListings(emptyList(), null)
    // Read in the player scope too. The schedule is absent in full screen.
    val now = rememberGuideClock().value
    val program = PhoneProgram(playback, listings.programs)
    val delayed = program.recorded || (tune?.rendered == true && !tune.playing) || program.behindMs >= 1_000L
    if (tune != null) {
        SideEffect { onDelayedPlayback(delayed) }
    }
    val hideScores = if (pictures.active || pictures.picking || fromSports) {
        sources.hideSportsScores(delayed = tune == null || delayed)
    } else true
    // Mask only the rendered strings. Replay and favorite callbacks still receive original data.
    val protect = fromSports && hideScores
    val label = channel.displayName.sportsDisplayText(protect, stringResource(CommonR.string.sports_channel_fallback))
    // The Catch-up tab follows wall time. Previous follows the playhead, which
    // can still be in the earlier program after a pause or adaptive buffering.
    val checkAt = when {
        days <= 0 || inPip || pictures.active -> null
        embedded && state.catchUp -> listings.programs.lastOrNull { it.end <= now }?.start
        embedded || (panel.controls && panel.tool == null) -> program.previousArchiveAt
        else -> null
    }
    LaunchedEffect(channel.key, checkAt) { archiveAt = checkAt }
    val favorite = channel.key in catalog.favorites
    PhonePlayerWindow(panel.full || pictures.active, tune?.playing == true && !tune.unavailable,
        lockLandscape = !pictures.active)
    LaunchedEffect(panel.full, panel.controls, panel.tool, panel.menu, panel.scrubbing,
        panel.interaction, tune?.playing, tune?.status, state.details) {
        if (panel.full && panel.controls && !panel.menu && !panel.scrubbing && panel.tool == null &&
            state.details == null && tune?.playing == true && tune.status == null) {
            delay(4_500)
            panel.controls = false
        }
    }
    LaunchedEffect(panel.skipSeconds, panel.interaction) {
        if (panel.skipSeconds != 0) {
            delay(950)
            panel.skipSeconds = 0
        }
    }
    // A player track sheet has its own immersive window. Keep the embedded toolbar stationary.
    val inset = if (!embedded) Modifier else Modifier.windowInsetsPadding(
        WindowInsets.safeDrawing.union(WindowInsets.systemBarsIgnoringVisibility),
    )
    ProvidePlayerChrome {
        // The docked picker shares this window. Keep accessibility focus
        // inside the picker just as it is for a modal bottom sheet.
        val background = if (pictures.picking) Modifier.clearAndSetSemantics { } else Modifier
        if (pictures.active) {
            PhoneMultiviewGrid(pictures, background, hideScores) { panel.expand(true) }
        } else Column(background.fillMaxSize().then(inset)) {
            if (embedded) ChannelHeader(channel, label, guide, panel, playback, favorite, { onFavorite(channel) }, onBack)
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val split = embedded && maxWidth >= 540.dp && maxWidth > maxHeight
                val compact = split && maxHeight < 320.dp
                val height = minOf(maxWidth * (9f / 16f), maxHeight * .44f)
                val schedule: @Composable (Modifier) -> Unit = { bounds ->
                    if (listings.programs.isEmpty() && listings.api == null) {
                        Box(bounds, Alignment.Center) { CircularProgressIndicator() }
                    } else {
                        PhoneChannelSchedule(channel, listings.programs, days, now, state,
                            playingStart = tune?.takeUnless { it.unavailable }?.replay?.program?.start,
                            onReplay = playback::playRecording, modifier = bounds, hideScores = protect)
                    }
                }
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        // Keep the same AndroidView in the same slot through every size change.
                        val video = if (!embedded || split) Modifier.weight(1f) else Modifier.height(height)
                        Box(video.fillMaxWidth().background(Color.Black)) {
                            PhoneVideoSurface(
                                tune?.engine?.takeUnless { playback.hidden }, panel.full && !inPip,
                                onTap = {
                                    if (panel.full) {
                                        panel.restartTimer()
                                        panel.controls = !panel.controls
                                    } else panel.expand(true)
                                },
                                onSkip = { panel.skip(program, it, options.forward.seconds) },
                                onDismiss = { panel.expand(false) },
                                modifier = Modifier.fillMaxSize().onGloballyPositioned {
                                    if (!inPip) videoBounds = it.boundsInWindow().roundToIntRect().toAndroidRect()
                                },
                            )
                            if (!inPip && panel.full && panel.tool != PhonePlayerTool.Statistics &&
                                (panel.controls || tune?.unavailable == true)) {
                                PhoneFullScreenOverlay(playback, program, panel, favorite, { onFavorite(channel) },
                                    onInfo = { state.details = program.show }, hideScores = protect, channelName = label)
                            }
                            if (!inPip) {
                                if (tune == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
                                else PhoneVideoStatus(playback, panel)
                            }
                        }
                        if (embedded) {
                            PhoneProgramControls(program, panel, compact, protect)
                            if (!split) schedule(Modifier.weight(1f).fillMaxWidth())
                        }
                    }
                    if (split) schedule(Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
        if (!inPip && panel.full) state.details?.let { show ->
            ScheduleDetails(channel, show, hideScores = protect) { state.details = null }
        }
        if (!inPip) panel.tool?.let { tool ->
            if (tune != null) PhonePlayerTools(tool, tune.engine, tune.tracks, tune.trace,
                tune.fps, replay = program.recorded, tune.liveDelay, onDismiss = { panel.tool = null })
        }
        // The landscape picker is a docked Compose panel in this same window.
        if (!inPip) PhoneMultiviewDialogs(pictures, catalog, pip.beforeAdd, hideScores, delayed)
    }
}

@Composable
private fun ChannelHeader(
    channel: LiveChannel,
    channelName: String,
    guide: PlaylistGuide,
    panel: PhonePanel,
    playback: PhonePlayback,
    favorite: Boolean,
    onFavorite: () -> Unit,
    onBack: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(CommonR.string.common_navigateBack))
        }
        PhoneChannelLogo(channel, guide, Modifier.size(32.dp))
        Text(channelName, Modifier.weight(1f).padding(horizontal = 9.dp), fontWeight = FontWeight.SemiBold,
            fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        PhoneFavoriteButton(favorite, onFavorite)
        PhonePlayerMenu(playback, panel)
    }
}

@Composable
private fun PhonePlayerWindow(fullScreen: Boolean, keepAwake: Boolean, lockLandscape: Boolean) {
    val activity = LocalActivity.current
    val view = LocalView.current
    DisposableEffect(view, keepAwake) {
        val previous = view.keepScreenOn
        if (keepAwake) view.keepScreenOn = true
        onDispose { if (keepAwake) view.keepScreenOn = previous }
    }
    DisposableEffect(activity, fullScreen, lockLandscape) {
        if (activity == null || !fullScreen) return@DisposableEffect onDispose { }
        val window = activity.window
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        val oldBehavior = bars.systemBarsBehavior
        val prior = activity.requestedOrientation
        val rotate = lockLandscape && !activity.isInMultiWindowMode
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        if (rotate) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose {
            bars.systemBarsBehavior = oldBehavior
            bars.show(WindowInsetsCompat.Type.systemBars())
            if (rotate) activity.requestedOrientation = prior
        }
    }
}
