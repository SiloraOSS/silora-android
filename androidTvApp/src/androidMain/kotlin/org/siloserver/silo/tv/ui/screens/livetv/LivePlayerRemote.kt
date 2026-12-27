package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent as AndroidKeyEvent
import android.view.ViewConfiguration
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.ProgramSeekRange
import org.siloserver.silo.tv.data.preferences.LiveTvShortcutAction
import org.siloserver.silo.tv.data.preferences.TvRemoteButton
import org.siloserver.silo.tv.ui.screens.player.TvRemoteShortcutPressHandler
import org.siloserver.silo.tv.ui.screens.player.tvRemoteShortcutButton

/** Keep the opening press, hold shortcuts, seek marker and timeouts identical across sources. */
@Composable
internal fun Modifier.livePlayerRemote(
    bannerState: LiveBannerState,
    focus: FocusRequester,
    detailScroll: ScrollState,
    autoHide: Boolean,
    liveShortcutFor: (TvRemoteButton) -> LiveTvShortcutAction,
    onPlaybackKey: (Int) -> Unit,
    position: () -> Long,
    seekLimit: () -> Long,
    onSeek: (Long) -> Unit,
    hasTools: Boolean,
    hasStatistics: Boolean,
    sessionKey: Any = bannerState,
    enabled: Boolean = true,
    shortcutsEnabled: Boolean = true,
    live: Boolean = false,
    firstRecent: ChannelKey? = null,
    onStep: ((Int) -> Unit)? = null,
    previousChannel: (() -> Unit)? = null,
    intercept: (AndroidKeyEvent) -> Boolean = { false },
    beginLiveSeek: () -> Boolean = { false },
    programRange: (GuideProgram) -> ProgramSeekRange? = { null },
    seekProgram: (ProgramSeekRange, Long) -> Unit = { _, _ -> },
): Modifier {
    val scope = rememberCoroutineScope()
    var openingKey by remember(bannerState) { mutableIntStateOf(AndroidKeyEvent.KEYCODE_UNKNOWN) }
    var interaction by remember { mutableIntStateOf(0) }
    val banner = bannerState.panel
    LaunchedEffect(bannerState, banner, autoHide, interaction) {
        if (autoHide) {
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
    val windowInfo = LocalWindowInfo.current
    val shortcutEligible by rememberUpdatedState {
        enabled && shortcutsEnabled && windowInfo.isWindowFocused && bannerState.panel.passive
    }
    val shortcutFor by rememberUpdatedState(liveShortcutFor)
    // Buttons with a long-press shortcut defer the short press until release.
    val shortPress by rememberUpdatedState<(Int) -> Unit> { code ->
        val switchChannel = live && bannerState.panel.passive
        when {
            switchChannel && code == AndroidKeyEvent.KEYCODE_DPAD_UP -> onStep?.invoke(1)
            switchChannel && code == AndroidKeyEvent.KEYCODE_DPAD_DOWN -> onStep?.invoke(-1)
            else -> bannerState.panel = LiveBanner.Controls
        }
    }
    val shortcutHold by rememberUpdatedState<(LiveTvShortcutAction) -> Unit> { action ->
        interaction++
        when (action) {
            LiveTvShortcutAction.Default, LiveTvShortcutAction.None -> Unit
            LiveTvShortcutAction.PreviousChannel -> previousChannel?.invoke()
            LiveTvShortcutAction.ChannelUp -> onStep?.invoke(1)
            LiveTvShortcutAction.ChannelDown -> onStep?.invoke(-1)
            LiveTvShortcutAction.ProgramDetails ->
                bannerState.panel = if (live) LiveBanner.Info else LiveBanner.ReplayInfo
            LiveTvShortcutAction.RecentChannels -> firstRecent?.let {
                bannerState.recentFocus = RecentFocus.Station(it)
                bannerState.panel = LiveBanner.Recent
            }
            LiveTvShortcutAction.PlayerTools -> if (hasTools) bannerState.panel = LiveBanner.Tools
            LiveTvShortcutAction.NerdStatistics -> if (hasStatistics) bannerState.panel = LiveBanner.ShortcutStatistics
            LiveTvShortcutAction.PlayPause -> onPlaybackKey(AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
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
    // Cancel a pending hold when catch-up advances to a new show on the same channel.
    LifecycleResumeEffect(shortcutPresses, sessionKey) {
        onPauseOrDispose { shortcutPresses.cancelPending() }
    }
    LaunchedEffect(enabled, shortcutsEnabled, bannerState, banner, windowInfo.isWindowFocused) {
        if (!shortcutEligible()) shortcutPresses.cancelPending()
    }
    return if (enabled) onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        if (intercept(key)) return@onPreviewKeyEvent true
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
                    onPlaybackKey(code)
                }
                true
            }
            AndroidKeyEvent.KEYCODE_CHANNEL_UP, AndroidKeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (first && bannerState.panel != LiveBanner.Picker) {
                    onStep?.invoke(if (code == AndroidKeyEvent.KEYCODE_CHANNEL_UP) 1 else -1)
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
                            if (panel != LiveBanner.Controls || !beginLiveSeek()) {
                                bannerState.up(position(), seekLimit())
                            }
                        }
                        true
                    }
                    code == AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (first && (panel != LiveBanner.Controls || firstRecent != null || hasTools)) bannerState.down(firstRecent)
                        true
                    }
                    panel == LiveBanner.Seek -> {
                        val range = bannerState.seekSpan?.let(programRange)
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
                            } else target?.let { onSeek(it.coerceAtMost(limit)) }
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
    }.focusable() else this
}
