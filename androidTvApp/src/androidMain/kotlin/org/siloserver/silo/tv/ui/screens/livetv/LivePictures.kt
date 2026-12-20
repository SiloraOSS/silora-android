package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import android.view.SurfaceView
import android.view.ViewGroup
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.MultiviewSources
import org.siloserver.silo.common.livetv.hideSportsScores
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

// Indices refer to screen positions, never to decoder or subscription order.
// For three pictures, the left picture spans both rows. The inset is top right.
internal fun multiviewNeighbor(count: Int, index: Int, keyCode: Int, pip: Boolean): Int {
    if (index !in 0 until count) return index
    return when (count) {
        2 -> when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> 0
            KeyEvent.KEYCODE_DPAD_RIGHT -> 1
            KeyEvent.KEYCODE_DPAD_UP -> if (pip) 1 else index
            KeyEvent.KEYCODE_DPAD_DOWN -> if (pip) 0 else index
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
    val pip = count == 2 && split?.pip == true
    val hints = count in 2..3 && !pip
    // Keep the optional preference effect in its own composition group.
    // Short-circuiting the composable call here can recreate the primary
    // PlayerView when the picture count crosses one.
    val hideScores = if (count > 1) {
        sources?.hideSportsScores() != false || split?.scoresProtected == true
    } else true
    val idle = count > 1 && split?.idle?.dimmed == true && !split.modal
    val chrome by animateFloatAsState(
        if (idle) 0f else 1f, tween(if (idle) 600 else 100), label = "Multiview controls",
    )
    ProvideTvPlayerChrome {
        Box(Modifier.fillMaxSize().then(if (hints) Modifier.padding(horizontal = 20.dp) else Modifier)) {
            if (hints) {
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
            // Keep each physical surface mounted across swaps and layout changes.
            // Slot zero is also the original preview and full-screen surface.
            pictures.forEachIndexed { index, picture ->
                Picture(picture, index, count, pip, chrome, hideScores)
            }
        }
    }
}

@UnstableApi
@Composable
private fun BoxScope.Picture(picture: MultiviewPicture, index: Int, count: Int, pip: Boolean, chrome: Float, hideScores: Boolean) {
    val overlay = pip || count == 4
    val alignment = when {
        count == 3 && index == 1 -> Alignment.BottomCenter
        count == 3 && index == 2 -> Alignment.TopCenter
        else -> Alignment.Center
    }
    val cell = when {
        pip && index == 1 -> Modifier.align(Alignment.TopEnd).padding(top = 20.dp, end = 20.dp)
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
                            if (index == 1) (videoSurfaceView as? SurfaceView)?.setZOrderMediaOverlay(true)
                        }
                    },
                    update = { view -> if (view.player !== picture.engine) view.player = picture.engine },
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
                    if (overlay) MultiviewTileLabel(picture.channel, picture.selected,
                        Modifier.align(Alignment.BottomStart).alpha(chrome).padding(10.dp), picture.source, compact = true, hideScores = hideScores)
                    if (picture.loading) Text(stringResource(R.string.live_tv_tuning), Modifier.alpha(chrome), style = TvPlayerType.Row)
                }
            }
            if (count > 1 && !overlay) MultiviewTileLabel(picture.channel, picture.selected,
                Modifier.alpha(chrome), picture.source, hideScores = hideScores)
        }
    }
}

@Composable
private fun RemoteHint(button: String, action: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(button, style = TvPlayerType.ButtonLabel, color = TvPlayerChrome.Paper,
            modifier = Modifier.background(TvPlayerChrome.SelectedTab, RoundedCornerShape(5.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp))
        Text(stringResource(action), style = TvPlayerType.RowDetail)
    }
}
