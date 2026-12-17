package org.siloserver.silo.tv.ui.screens.livetv

import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.screens.player.ProvideTvPlayerChrome
import org.siloserver.silo.tv.ui.screens.player.TvPlayerChrome
import org.siloserver.silo.tv.ui.screens.player.TvPlayerType

// Keep the original surface mounted through preview, full screen and split.
@UnstableApi
@Composable
internal fun LivePictures(
    primary: ExoPlayer?,
    channel: LiveChannel,
    split: MultiviewControls?,
) {
    val tile = split?.session?.extra
    val dual = split?.active == true
    val reversed = split?.reversed == true
    ProvideTvPlayerChrome {
        Box(Modifier.fillMaxSize().then(if (dual) Modifier.padding(horizontal = 20.dp) else Modifier)) {
            if (dual) {
                Text(stringResource(R.string.live_tv_multiview), style = TvPlayerType.DialogTitle,
                    color = TvPlayerChrome.Paper, modifier = Modifier.padding(start = 6.dp, top = 24.dp))
                Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 26.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    RemoteHint("← →", R.string.live_mv_sound)
                    RemoteHint(stringResource(R.string.live_mv_ok), R.string.live_mv_options)
                    RemoteHint(stringResource(R.string.live_mv_hold_ok), R.string.live_mv_expand)
                    RemoteHint(stringResource(R.string.live_mv_back), R.string.live_mv_exit)
                }
            }
            Picture(primary, channel, dual, right = reversed, selected = tile?.selected != true)
            if (dual) Picture(tile?.player, tile?.channel, true, right = !reversed,
                selected = tile?.selected == true, loading = tile?.ready != true)
        }
    }
}

@UnstableApi
@Composable
private fun BoxScope.Picture(
    engine: ExoPlayer?,
    channel: LiveChannel?,
    dual: Boolean,
    right: Boolean,
    selected: Boolean,
    loading: Boolean = false,
) {
    val cell = if (dual) Modifier.fillMaxWidth(.5f).padding(horizontal = 6.dp)
        .align(if (right) Alignment.CenterEnd else Alignment.CenterStart) else Modifier.fillMaxSize()
    Column(cell) {
        val frame = if (!dual) Modifier.fillMaxSize() else Modifier.fillMaxWidth()
            .border(3.dp, if (selected) TvPlayerChrome.Accent else TvPlayerChrome.PanelStroke)
            .padding(3.dp).aspectRatio(16f / 9f)
        Box(frame, contentAlignment = Alignment.Center) {
            AndroidView(
                factory = {
                    PlayerView(it).apply {
                        useController = false
                        isFocusable = false
                        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        keepScreenOn = true
                    }
                },
                update = { view -> if (view.player !== engine) view.player = engine },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize(),
            )
            if (loading) Text(stringResource(R.string.live_tv_tuning), style = TvPlayerType.Row)
        }
        if (dual && channel != null) MultiviewTileLabel(channel, selected)
        else if (dual) Spacer(Modifier.height(36.dp))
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
