package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import android.view.SurfaceView
import android.view.ViewGroup
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateRectAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import kotlin.math.abs
import kotlin.math.roundToInt
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.InsetCorner
import org.siloserver.silo.common.livetv.InsetCorner.BottomLeft
import org.siloserver.silo.common.livetv.InsetCorner.BottomRight
import org.siloserver.silo.common.livetv.InsetCorner.TopLeft
import org.siloserver.silo.common.livetv.InsetCorner.TopRight
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.MultiviewSources
import org.siloserver.silo.common.livetv.displayName
import org.siloserver.silo.common.livetv.hideSportsScores
import org.siloserver.silo.common.livetv.sportsDisplayText
import org.siloserver.silo.common.ui.marquee.rememberReduceMotion
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.screens.player.ProvideTvPlayerChrome
import org.siloserver.silo.tv.ui.screens.player.TvPlayerChrome
import org.siloserver.silo.tv.ui.screens.player.TvPlayerType

@UnstableApi
internal data class MultiviewPicture(
    val engine: ExoPlayer?,
    val channel: LiveChannel,
    val selected: Boolean,
    val loading: Boolean,
    val source: String?,
)

// The remote refers to physical edges, even with a right-to-left UI.
private val InsetCorner.alignment: Alignment get() = when (this) {
    TopRight -> AbsoluteAlignment.TopRight
    TopLeft -> AbsoluteAlignment.TopLeft
    BottomRight -> AbsoluteAlignment.BottomRight
    BottomLeft -> AbsoluteAlignment.BottomLeft
}

private val InsetCorner.label get() = when (this) {
    TopRight -> R.string.live_mv_top_right
    TopLeft -> R.string.live_mv_top_left
    BottomRight -> R.string.live_mv_bottom_right
    BottomLeft -> R.string.live_mv_bottom_left
}

private val InsetCorner.top get() = this == TopLeft || this == TopRight
private val InsetCorner.left get() = this == TopLeft || this == BottomLeft

internal fun InsetCorner.move(keyCode: Int): InsetCorner = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_LEFT -> if (top) TopLeft else BottomLeft
    KeyEvent.KEYCODE_DPAD_RIGHT -> if (top) TopRight else BottomRight
    KeyEvent.KEYCODE_DPAD_UP -> if (left) TopLeft else TopRight
    KeyEvent.KEYCODE_DPAD_DOWN -> if (left) BottomLeft else BottomRight
    else -> this
}

// Indices refer to screen positions, never to decoder or subscription order.
// For three pictures, the left picture spans both rows.
internal fun multiviewNeighbor(count: Int, index: Int, keyCode: Int, inset: InsetCorner?): Int {
    if (index !in 0 until count) return index
    return when (count) {
        2 -> when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (inset?.left == true) 1 else 0
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (inset?.left == true) 0 else 1
            KeyEvent.KEYCODE_DPAD_UP -> if (inset == null) index else if (inset.top) 1 else 0
            KeyEvent.KEYCODE_DPAD_DOWN -> if (inset == null) index else if (inset.top) 0 else 1
            else -> index
        }
        3 -> when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> 0
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (index == 0) 1 else index
            KeyEvent.KEYCODE_DPAD_UP -> if (index == 2) 1 else index
            KeyEvent.KEYCODE_DPAD_DOWN -> if (index == 1) 2 else index
            else -> index
        }
        4 -> when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> index - index % 2
            KeyEvent.KEYCODE_DPAD_RIGHT -> index - index % 2 + 1
            KeyEvent.KEYCODE_DPAD_UP -> index % 2
            KeyEvent.KEYCODE_DPAD_DOWN -> index % 2 + 2
            else -> index
        }
        else -> index
    }
}

@UnstableApi
@Composable
internal fun LivePictures(
    primary: ExoPlayer?,
    channel: LiveChannel,
    split: MultiviewControls?,
    sources: MultiviewSources? = null,
) {
    val pictures = split?.pictures(primary, channel, sources)
        ?: listOf(MultiviewPicture(primary, channel, selected = true, loading = false, source = null))
    val count = pictures.size
    val inset = if (count == 2) split?.inset else null
    // Keep the optional preference effect in its own composition group.
    // Short-circuiting the composable call here can recreate the primary
    // PlayerView when the picture count crosses one.
    val hideScores = if (count > 1) {
        sources?.hideSportsScores() != false || split?.scoresProtected == true
    } else true
    val idle = count > 1 && split?.idle?.dimmed == true && !split.modal
    MultiviewLayout(pictures, inset, split?.carousel == true, hideScores, idle, expanded = split?.expanded == true)
    if (split?.checkingAddition == true) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.live_tv_tuning), color = Color.White, style = TvPlayerType.Row,
                modifier = Modifier.background(Color.Black.copy(alpha = .75f), RoundedCornerShape(6.dp)).padding(10.dp))
        }
    }
}

@UnstableApi
@Composable
internal fun MultiviewLayout(
    pictures: List<MultiviewPicture>,
    inset: InsetCorner?,
    carousel: Boolean,
    hideScores: Boolean,
    idle: Boolean,
    expanded: Boolean = false,
) {
    val count = if (expanded) 1 else pictures.size
    val pip = inset != null
    val surfaces = pictureSurfaces(pictures.map { it.channel.key }, pip)
    val center = if (carousel && count in 3..4) pictures.indexOfFirst { it.selected } else -1
    val hints = count in 2..3 && !pip && center < 0
    val chrome by animateFloatAsState(
        if (idle) 0f else 1f, tween(if (idle) 600 else 100), label = "Multiview controls",
    )
    ProvideTvPlayerChrome {
        val layout = when {
            center >= 0 -> {
                val picture = pictures[center]
                val fallback = stringResource(CommonR.string.sports_channel_fallback)
                val name = picture.channel.displayName.sportsDisplayText(hideScores, fallback)
                val label = picture.source?.let { name.removeSuffix(" · $it") + " · $it" } ?: name
                val announcement = stringResource(R.string.live_mv_center, label, center + 1, count)
                Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = announcement
                }
            }
            hints -> Modifier.padding(horizontal = 20.dp)
            else -> Modifier
        }
        Box(Modifier.fillMaxSize().then(layout)) {
            if (center >= 0) {
                CarouselHints(count, chrome)
            } else if (hints) {
                Text(stringResource(R.string.live_tv_multiview), style = TvPlayerType.DialogTitle,
                    color = TvPlayerChrome.Paper, modifier = Modifier.alpha(chrome).padding(start = 6.dp, top = 24.dp))
                Row(Modifier.align(Alignment.BottomCenter).alpha(chrome).padding(bottom = 26.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    RemoteHint(if (count == 2) "← →" else "← ↑ ↓ →", R.string.live_mv_sound)
                    RemoteHint(stringResource(R.string.live_mv_ok), R.string.live_mv_options)
                    RemoteHint(stringResource(R.string.live_mv_hold_ok), R.string.live_mv_expand)
                    RemoteHint(stringResource(R.string.live_mv_back), R.string.live_mv_exit)
                }
            }
            pictures.forEachIndexed { index, picture ->
                val position = if (center >= 0) carouselPosition(count, center, index) else null
                val surface = surfaces.getValue(picture.channel.key)
                key(surface) {
                    Picture(picture, index, count, if (expanded) null else inset, chrome, hideScores, position, surface)
                }
            }
        }
    }
}

// A screen position may change when an earlier picture drops. Rebinding
// every later PlayerView would hide live frames behind its shutter. Keep
// each surviving surface and give just the free slots to new channels.
// Inset mode needs the second surface above the first before attachment.
@Composable
private fun pictureSurfaces(channels: List<ChannelKey>, pip: Boolean): Map<ChannelKey, Int> {
    val previous = remember { mutableMapOf<ChannelKey, Int>() }
    val slots = remember(channels, pip) {
        val next = previous.filterKeys { !pip && it in channels }.toMutableMap()
        for (channel in channels) {
            if (channel !in next) next[channel] = (0..3).first { it !in next.values }
        }
        next
    }
    SideEffect {
        previous.clear()
        previous.putAll(slots)
    }
    return slots
}

@UnstableApi
@Composable
private fun BoxScope.Picture(
    picture: MultiviewPicture,
    index: Int,
    count: Int,
    inset: InsetCorner?,
    chrome: Float,
    hideScores: Boolean,
    position: Int?,
    surface: Int,
) {
    val pip = inset != null
    val overlay = pip || count == 4 || position != null
    val alignment = when {
        count == 3 && index == 1 -> Alignment.BottomCenter
        count == 3 && index == 2 -> Alignment.TopCenter
        else -> Alignment.Center
    }
    // Animate only a rotation. On lineup changes, a channel must not
    // inherit another channel's moving bounds at this physical view.
    val target = position?.let { carouselBounds(count, it) }
    val motion = if (target == null) null else key(picture.channel.key, count) {
        if (rememberReduceMotion()) null else animateRectAsState(
            target, tween(200), label = "Multiview picture",
        )
    }
    val window = LocalWindowInfo.current.containerSize
    val cell = when {
        // Keep the decoder attached and presenting frames. A SurfaceView can
        // draw above its siblings even when its Compose parent is transparent.
        count == 1 && !picture.selected -> Modifier.fillMaxSize(.5f).absoluteOffset { IntOffset(-window.width, 0) }
        target != null -> Modifier.carouselCell { motion?.value ?: target }
        inset != null && index == 1 -> Modifier.align(inset.alignment)
            .absolutePadding(
                left = if (inset.left) 20.dp else 0.dp, right = if (inset.left) 0.dp else 20.dp,
                top = if (inset.top) 20.dp else 0.dp, bottom = if (inset.top) 0.dp else 20.dp,
            )
            .fillMaxWidth(.32f).aspectRatio(16f / 9f)
        pip || count == 1 -> Modifier.fillMaxSize()
        count == 2 -> Modifier.fillMaxWidth(.5f).padding(horizontal = 6.dp)
            .align(if (index == 0) Alignment.CenterStart else Alignment.CenterEnd)
        count == 3 && index == 0 -> Modifier.align(Alignment.CenterStart).fillMaxWidth(2f / 3f).padding(horizontal = 6.dp)
        count == 3 -> Modifier.fillMaxWidth(1f / 3f).fillMaxHeight(.5f).padding(horizontal = 6.dp, vertical = 3.dp)
            .align(if (index == 1) Alignment.TopEnd else Alignment.BottomEnd)
        else -> Modifier.fillMaxSize(.5f).align(when (index) {
            0 -> Alignment.TopStart
            1 -> Alignment.TopEnd
            2 -> Alignment.BottomStart
            else -> Alignment.BottomEnd
        })
    }
    Box(cell, contentAlignment = alignment) {
        Column(Modifier.fillMaxWidth()) {
            val frame = if (count == 1 || overlay) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9f)
            Box(frame, contentAlignment = Alignment.Center) {
                AndroidView(
                    factory = {
                        PlayerView(it).apply {
                            useController = false
                            isFocusable = false
                            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                            keepScreenOn = true
                            // Keep the existing surface aligned with Compose when a
                            // rejected second tile immediately returns us to one pane.
                            setEnableComposeSurfaceSyncWorkaround(true)
                            // SurfaceView order is independent of Compose order. The
                            // second surface must be above the first before attachment.
                            if (surface == 1) (videoSurfaceView as? SurfaceView)?.setZOrderMediaOverlay(true)
                        }
                    },
                    update = { view ->
                        // Reallocating the backing surface during a glide can leave
                        // the previous frame at the wrong size for a refresh.
                        // Move the viewport while keeping a stable video buffer.
                        val holder = (view.videoSurfaceView as? SurfaceView)?.holder
                        // Let Android create a layout-sized surface first.
                        // Fix its buffer only once the tile has rendered.
                        if (position != null && !picture.loading && window.width > 1 && window.height > 1) {
                            holder?.setFixedSize(window.width * 2 / 3, window.height * 2 / 3)
                        } else holder?.setSizeFromLayout()
                        if (view.player !== picture.engine) view.player = picture.engine
                    },
                    onRelease = { it.player = null },
                    modifier = Modifier.fillMaxSize(),
                )
                if (count > 1) {
                    val border = if (picture.selected) TvPlayerChrome.Accent else if (pip) Color.Black else TvPlayerChrome.PanelStroke
                    // Only fade the chrome. Keep every video surface at exactly
                    // the same size and position, including the label gutters.
                    val outline = if (picture.selected) {
                        val brightness = lerp(.85f, 1f, chrome)
                        border.copy(
                            red = border.red * brightness, green = border.green * brightness,
                            blue = border.blue * brightness, alpha = border.alpha * lerp(.16f, 1f, chrome),
                        )
                    } else border.copy(alpha = border.alpha * chrome)
                    Box(Modifier.matchParentSize().border(3.dp, outline))
                    if (overlay) {
                        val button = when (position) {
                            null, 0 -> null
                            1 -> CarouselButton.Left
                            count - 1 -> CarouselButton.Right
                            else -> CarouselButton.Down
                        }
                        // A long main label can extend behind either lower corner.
                        val aboveInset = index == 0 && inset?.top == false
                        val label = Modifier.align(if (aboveInset) Alignment.TopStart else Alignment.BottomStart)
                        val visibility = if (motion == null || target == null) label.alpha(chrome)
                            else label.graphicsLayer { alpha = chrome * carouselLabelAlpha(motion.value, target) }
                        MultiviewTileLabel(picture.channel, picture.selected,
                            visibility.padding(10.dp), picture.source,
                            compact = true, hideScores = hideScores, button = button)
                    }
                    if (picture.loading) Text(stringResource(R.string.live_tv_tuning), Modifier.alpha(chrome), style = TvPlayerType.Row)
                }
            }
            if (count > 1 && !overlay) MultiviewTileLabel(picture.channel, picture.selected,
                Modifier.alpha(chrome), picture.source, hideScores = hideScores)
        }
    }
}

// Work in thirds of the screen. The large picture spans two cells in both
// dimensions and two bottom pictures have a half-cell margin on either side.
internal fun carouselBounds(count: Int, position: Int): Rect {
    if (position == 0) return Rect(.5f, 0f, 2.5f, 2f)
    val left = position - 1 + if (count == 3) .5f else 0f
    return Rect(left, 2f, left + 1f, 3f)
}

// Native surfaces cross during a move, especially Down. Fade the name
// and arrow back over the last fifth of a cell, using the same glide.
internal fun carouselLabelAlpha(cell: Rect, target: Rect): Float {
    val remaining = maxOf(abs(cell.left - target.left), abs(cell.top - target.top))
    return (1f - remaining / .2f).coerceIn(0f, 1f)
}

// Read the moving bounds only during layout and drawing. Keep physical
// D-pad directions even when the app's layout direction is right to left.
private fun Modifier.carouselCell(bounds: () -> Rect): Modifier {
    return layout { measurable, constraints ->
        val cell = bounds()
        val w = constraints.maxWidth / 3f
        val h = constraints.maxHeight / 3f
        val content = measurable.measure(Constraints.fixed(
            (w * cell.width).roundToInt(), (h * cell.height).roundToInt(),
        ))
        layout(constraints.maxWidth, constraints.maxHeight) {
            content.place((w * cell.left).roundToInt(), (h * cell.top).roundToInt())
        }
    }.padding(2.dp)
}

@Composable
private fun BoxScope.CarouselHints(count: Int, chrome: Float) {
    val side = Modifier.fillMaxWidth(1f / 6f).fillMaxHeight(2f / 3f).padding(horizontal = 8.dp).alpha(chrome)
    val spacing = Arrangement.spacedBy(22.dp, Alignment.CenterVertically)
    Column(side.align(Alignment.TopStart), spacing, Alignment.CenterHorizontally) {
        CarouselHint(if (count == 4) "← ↓ →" else "← →", R.string.live_mv_switch_picture)
        CarouselHint(stringResource(R.string.live_mv_ok), R.string.live_mv_options)
    }
    Column(side.align(Alignment.TopEnd), spacing, Alignment.CenterHorizontally) {
        CarouselHint(stringResource(R.string.live_mv_hold_ok), R.string.live_mv_expand)
        CarouselHint(stringResource(R.string.live_mv_back), R.string.live_mv_exit)
    }
}

@Composable
private fun CarouselHint(button: String, action: Int) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        RemoteButton(button)
        Text(stringResource(action), style = TvPlayerType.RowDetail, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun ExpandedPictureHints(channel: LiveChannel, source: String?, hideScores: Boolean) {
    Box(Modifier.fillMaxSize().padding(horizontal = 36.dp, vertical = 24.dp), contentAlignment = Alignment.BottomCenter) {
        Row(
            Modifier.background(Color.Black.copy(alpha = .85f), RoundedCornerShape(10.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            MultiviewTileLabel(channel, selected = true, Modifier.weight(1f), source, hideScores = hideScores)
            RemoteHint(stringResource(R.string.live_mv_back), R.string.live_tv_multiview)
            RemoteHint(stringResource(R.string.live_mv_hold_ok), R.string.live_mv_exit)
        }
    }
}

@Composable
internal fun MoveInsetHints(corner: InsetCorner) {
    val location = stringResource(corner.label)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Row(
            Modifier.background(Color.Black.copy(alpha = .85f), RoundedCornerShape(10.dp))
                .padding(horizontal = 18.dp, vertical = 12.dp)
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                    stateDescription = location
                },
            horizontalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            RemoteHint("← ↑ ↓ →", R.string.live_mv_move_inset)
            RemoteHint(stringResource(R.string.live_mv_ok), CommonR.string.common_done)
            RemoteHint(stringResource(R.string.live_mv_back), R.string.live_tv_cancel)
        }
    }
}

@Composable
private fun RemoteHint(button: String, action: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        RemoteButton(button)
        Text(stringResource(action), style = TvPlayerType.RowDetail)
    }
}

@Composable
private fun RemoteButton(button: String) {
    Text(button, style = TvPlayerType.ButtonLabel, color = TvPlayerChrome.Paper,
        modifier = Modifier.background(TvPlayerChrome.SelectedTab, RoundedCornerShape(5.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp))
}
