package org.siloserver.silo.android.ui.screens.livetv

import android.media.AudioManager
import android.media.AudioManager.STREAM_MUSIC
import android.os.Build
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeContent
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.screens.player.PlayerChrome
import org.siloserver.silo.android.ui.screens.player.PlayerType
import org.siloserver.silo.android.ui.screens.player.VerticalDragMode
import org.siloserver.silo.android.ui.screens.player.isDismissDrag
import org.siloserver.silo.android.ui.screens.player.verticalDragMode
import org.siloserver.silo.android.ui.screens.player.volumeIndexForDrag
import kotlin.math.abs
import kotlin.math.roundToInt

/** The session owns playback. Changing the bounds or fit must only resize its existing surface. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun PhoneVideoSurface(
    player: ExoPlayer?,
    fullScreen: Boolean,
    onTap: () -> Unit,
    onSkip: (forward: Boolean) -> Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var fill by remember { mutableStateOf(false) }
    val mode = if (fullScreen && fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        else AspectRatioFrameLayout.RESIZE_MODE_FIT
    Box(modifier.clipToBounds().background(Color.Black)) {
        PhoneVideoView(player, mode)
        // A sibling below the controls keeps their buttons and timeline out of the gesture detector.
        if (fullScreen) {
            FullScreenTouches(fill, onFill = { fill = it }, onTap, onSkip, onDismiss)
        } else {
            val label = stringResource(R.string.phone_live_surface_open)
            Box(Modifier.fillMaxSize().semantics { contentDescription = label }
                .clickable(role = Role.Button, onClick = onTap))
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun PhoneVideoView(player: ExoPlayer?, mode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT) {
    AndroidView(
        factory = { context ->
            PlayerView(context).apply {
                useController = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                setEnableComposeSurfaceSyncWorkaround(true)
            }
        },
        update = { view ->
            if (view.resizeMode != mode) view.resizeMode = mode
            if (view.player !== player) view.player = player
        },
        onRelease = { it.player = null },
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun FullScreenTouches(
    fill: Boolean,
    onFill: (Boolean) -> Unit,
    onTap: () -> Unit,
    onSkip: (Boolean) -> Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
    val orientation = LocalConfiguration.current.orientation
    val tap by rememberUpdatedState(onTap)
    val skip by rememberUpdatedState(onSkip)
    val dismiss by rememberUpdatedState(onDismiss)
    val toggle = stringResource(R.string.phone_live_surface_toggle)
    val fitLabel = stringResource(R.string.phone_live_surface_fit)
    val fillLabel = stringResource(R.string.phone_live_surface_fill)
    var message by remember { mutableStateOf<String?>(null) }
    var adjusting by remember { mutableStateOf(false) }
    var dismissArmed by remember { mutableStateOf(false) }
    val resize by rememberUpdatedState<(Boolean) -> Unit> { crop ->
        onFill(crop)
        message = if (crop) fillLabel else fitLabel
    }
    LaunchedEffect(message, adjusting) {
        if (!adjusting && message != null) {
            delay(800L)
            message = null
        }
    }
    Box(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeContent)
            .semantics {
                role = Role.Button
                contentDescription = toggle
                onClick {
                    tap()
                    true
                }
                customActions = listOf(CustomAccessibilityAction(if (fill) fitLabel else fillLabel) {
                    resize(!fill)
                    true
                })
            }
            .pointerInput(orientation) {
                detectTapGestures(
                    onTap = { tap() },
                    onDoubleTap = { point ->
                        val side = size.width * .35f
                        val skipped = when {
                            point.x < side -> skip(false)
                            point.x > size.width - side -> skip(true)
                            else -> false
                        }
                        if (!skipped) tap()
                    },
                )
            }
            .pointerInput(orientation, audio) {
                detectVideoDrags(
                    audio,
                    onVolume = { percent ->
                        adjusting = percent != null
                        if (percent != null) message = context.getString(R.string.phone_live_surface_volume, percent)
                    },
                    onResize = { resize(it) },
                    onArmed = { dismissArmed = it },
                    onDismiss = { dismiss() },
                )
            },
        contentAlignment = BiasAlignment(0f, -.5f),
    ) {
        val text = if (dismissArmed) stringResource(R.string.phone_live_surface_release) else message
        if (text != null) Text(
            text, style = PlayerType.PillLabel,
            modifier = Modifier.background(PlayerChrome.Disc, CircleShape)
                .border(1.dp, PlayerChrome.DiscStroke, CircleShape)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

// Inspect movement before the tap detector. A second pointer cancels any single-finger action
// for the remainder of the gesture, even when one finger lifts well before the other.
private suspend fun PointerInputScope.detectVideoDrags(
    audio: AudioManager?,
    onVolume: (Int?) -> Unit,
    onResize: (Boolean) -> Unit,
    onArmed: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(pass = PointerEventPass.Initial)
    val bounds = size
    val width = bounds.width.toFloat()
    val edge = maxOf(88.dp.toPx(), width * .25f).coerceAtMost(width / 3)
    val mode = verticalDragMode(down.position.x, width, edge)
    val threshold = minOf(140.dp.toPx(), bounds.height * .4f)
    val range = minOf(280.dp.toPx(), bounds.height * .6f)
    var pinching = false
    var zoom = 1f
    var moved = false
    var armed = false
    var volume: MediaVolumeDrag? = null
    try {
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (bounds != size || event.changes.any { it.isConsumed }) return@awaitEachGesture
            if (event.changes.size > 1 && !pinching) {
                pinching = true
                onArmed(false)
                onVolume(null)
            }
            if (pinching) {
                zoom *= event.calculateZoom()
                event.changes.forEach { it.consume() }
            } else {
                val change = event.changes.firstOrNull() ?: return@awaitEachGesture
                val travel = change.position - down.position
                if (!moved && travel.getDistance() > viewConfiguration.touchSlop) {
                    moved = true
                    if (mode == VerticalDragMode.Volume && audio != null && abs(travel.y) > abs(travel.x)) {
                        volume = MediaVolumeDrag(audio)
                    }
                }
                if (moved) {
                    change.consume()
                    val drag = volume
                    if (drag != null) {
                        onVolume(drag.adjust(-travel.y, range))
                    } else if (mode == VerticalDragMode.DismissCandidate) {
                        armed = isDismissDrag(travel.x, travel.y, threshold)
                        onArmed(armed)
                    }
                }
            }
        } while (event.changes.any { it.pressed })
        when {
            pinching && zoom > 1.08f -> onResize(true)
            pinching && zoom < 1f / 1.08f -> onResize(false)
            !pinching && armed -> onDismiss()
        }
    } finally {
        onVolume(null)
        onArmed(false)
    }
}

private class MediaVolumeDrag(private val audio: AudioManager) {
    private val minimum = if (Build.VERSION.SDK_INT >= 28) audio.getStreamMinVolume(STREAM_MUSIC) else 0
    private val maximum = audio.getStreamMaxVolume(STREAM_MUSIC)
    private val start = audio.getStreamVolume(STREAM_MUSIC)
    private var requested = start

    fun adjust(up: Float, range: Float): Int {
        val target = minimum + volumeIndexForDrag(start - minimum, maximum - minimum, up, range)
        if (target != requested && !audio.isVolumeFixed) {
            requested = target
            try {
                audio.setStreamVolume(STREAM_MUSIC, target, 0)
            } catch (_: SecurityException) {
                // Device policy can disallow changes. Display only the level the system accepted.
            }
        }
        val actual = audio.getStreamVolume(STREAM_MUSIC)
        return (actual * 100f / maximum.coerceAtLeast(1)).roundToInt().coerceIn(0, 100)
    }
}
