package org.siloserver.silo.android.ui.screens.livetv

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.siloserver.silo.android.R
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveNameTarget
import org.siloserver.silo.common.livetv.displayName
import org.siloserver.silo.common.livetv.inGuideOrder
import org.siloserver.silo.common.R as CommonR

/** A null playlist means the combined All Channels or All Favorites view. */
internal data class PhoneChannelOrder(val playlist: String?, val category: String)

@Composable
internal fun rememberOrderedChannels(
    catalog: PhoneLiveCatalog,
    order: PhoneChannelOrder?,
    channels: List<LiveChannel>,
    onError: () -> Unit = {},
): List<LiveChannel> {
    if (order == null || channels.isEmpty()) return channels
    return key(catalog, order) {
        // Keep the current list in place during a reorder or refresh. Switching
        // groups must never briefly expose the previous group or its order.
        val ordered by produceState(emptyList<LiveChannel>(), channels, catalog.orderRevision) {
            value = try {
                val keys = catalog.channelOrder(order)
                withContext(Dispatchers.Default) { channels.inGuideOrder(keys) }
            } catch (_: IOException) {
                onError()
                channels
            }
        }
        ordered
    }
}

private enum class ChannelAction { Favorites, Reorder, Rename, Guide }

@Composable
internal fun PhoneChannelActions(
    catalog: PhoneLiveCatalog,
    channel: LiveChannel,
    onFavorite: (LiveChannel) -> Unit,
    onManage: (String) -> Unit,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    channels: List<LiveChannel> = emptyList(),
    groupTitle: String = "",
    order: PhoneChannelOrder? = null,
) {
    val guide = catalog.guides[channel.playlist]
    if (guide == null) {
        LaunchedEffect(channel) { onDismiss() }
        return
    }
    var action by remember(channel.key) { mutableStateOf<ChannelAction?>(null) }
    val favorite = channel.key in catalog.favorites
    when (action) {
        ChannelAction.Rename -> PhoneRenameDialog(LiveNameTarget.Channel(channel), onDismiss)
        ChannelAction.Guide -> PhoneGuideAssignment(catalog, guide, channel, onDismiss)
        ChannelAction.Favorites, ChannelAction.Reorder -> {
            // Editing never mutates a provider list. Freeze membership until Save or Cancel.
            val rows = remember { channels }
            val initial = remember { rows.indexOfFirst { it.key == channel.key }.coerceAtLeast(0) }
            val reorder = remember { order.takeIf { action == ChannelAction.Reorder } }
            PhoneChannelEditor(catalog, groupTitle, rows, initial, reorder, onDismiss)
        }
        null -> AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(channel.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis)
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(guide.playlist.name, Modifier.padding(bottom = 8.dp), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ChannelOption(
                        if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        if (favorite) R.string.phone_live_favorite_remove else R.string.phone_live_favorite_add,
                    ) { onDismiss(); onFavorite(channel) }
                    if (channels.isNotEmpty()) {
                        ChannelOption(Icons.AutoMirrored.Filled.PlaylistAddCheck, R.string.phone_live_edit_favorites) {
                            action = ChannelAction.Favorites
                        }
                    }
                    if (order != null && channels.size > 1) {
                        ChannelOption(Icons.Filled.SwapVert, R.string.phone_live_reorder) { action = ChannelAction.Reorder }
                    }
                    ChannelOption(Icons.Filled.Edit, R.string.phone_live_rename_channel) { action = ChannelAction.Rename }
                    ChannelOption(Icons.Rounded.Schedule, R.string.phone_live_assign_epg) { action = ChannelAction.Guide }
                    ChannelOption(Icons.Rounded.Tune, R.string.phone_live_manage_channel) {
                        onDismiss()
                        onManage(guide.key)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onDismiss(); onOpen() }) { Text(stringResource(R.string.phone_live_open_schedule)) }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(CommonR.string.common_cancel)) }
            },
        )
    }
}

@Composable
internal fun ChannelOption(icon: ImageVector, @StringRes label: Int, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = action).heightIn(min = 50.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = liveAccent)
        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun ChannelEditorDialog(
    @StringRes title: Int,
    subtitle: String,
    changed: Boolean,
    onDismiss: () -> Unit,
    onSave: suspend () -> Unit,
    maxWidth: Dp = 720.dp,
    content: @Composable ColumnScope.(enabled: Boolean) -> Unit,
) {
    val changes = rememberPlaylistChanges()
    var confirm by remember { mutableStateOf(false) }
    val close = {
        if (!changes.busy) {
            if (changed) confirm = true else onDismiss()
        }
    }
    val save = {
        confirm = false
        changes.run {
            onSave()
            onDismiss()
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.widthIn(max = maxWidth).fillMaxSize().background(MaterialTheme.colorScheme.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close, enabled = !changes.busy) {
                    Icon(Icons.Rounded.Close, stringResource(CommonR.string.common_cancel))
                }
                Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(stringResource(title), style = MaterialTheme.typography.titleLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = save, enabled = changed && !changes.busy) {
                    Text(stringResource(CommonR.string.common_save))
                }
            }
            if (changes.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (changes.error != null) {
                Text(stringResource(R.string.phone_live_save_error), color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp))
            }
            content(!changes.busy)
        }
        if (confirm) {
            AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text(stringResource(R.string.phone_live_edit_confirm)) },
                confirmButton = { TextButton(onClick = save) { Text(stringResource(CommonR.string.common_save)) } },
                dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.phone_live_edit_discard)) } },
            )
        }
    }
}
