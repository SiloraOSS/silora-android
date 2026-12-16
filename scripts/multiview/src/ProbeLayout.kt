package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

@UnstableApi
@Composable
internal fun ProbeLayout(tiles: List<MultiviewProbe.Tile>, selected: MultiviewProbe.Tile?) {
    val split = tiles.size == 2
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(colors.background)) {
        if (split) {
            Row(Modifier.fillMaxWidth().padding(28.dp), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text("Multiview", color = colors.onBackground, style = MaterialTheme.typography.headlineMedium)
                Text("LOCAL TEST   /   MV1", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            }
        }
        // Keep each PlayerView mounted when the row changes size or order.
        Row(Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = if (split) 24.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (tile in tiles) key(tile) {
                Box(Modifier.weight(1f).aspectRatio(16f / 9f)) {
                    AndroidView(
                        factory = { context -> PlayerView(context).apply {
                            useController = false
                            isFocusable = false
                            player = tile.player
                        } },
                        onRelease = { it.player = null },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (split) {
                        if (selected === tile) Box(Modifier.fillMaxSize().border(3.dp, colors.primary))
                        Row(Modifier.align(Alignment.BottomStart).offset(y = 36.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Channel ${tile.id}", color = colors.onBackground, style = MaterialTheme.typography.titleMedium)
                            Text(tile.size, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
                            if (tile.audioActive) {
                                Icon(Icons.AutoMirrored.Rounded.VolumeUp, "Audio", Modifier.size(19.dp), tint = colors.primary)
                                Text(tile.output, color = colors.primary)
                            }
                        }
                    }
                }
            }
        }
        Text(
            if (split) "←  →    Switch sound          OK    Full screen          Back    Return to ${tiles.first().id}"
            else "OK    Add channel          Back    Exit",
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
                .background(Color.Black.copy(alpha = 0.65f), MaterialTheme.shapes.medium)
                .padding(horizontal = 18.dp, vertical = 9.dp),
            color = Color.White, style = MaterialTheme.typography.bodyMedium,
        )
    }
}
