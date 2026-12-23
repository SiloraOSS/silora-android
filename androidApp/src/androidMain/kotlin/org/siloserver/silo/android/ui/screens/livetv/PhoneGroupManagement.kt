package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.siloserver.silo.android.R
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.LiveNameTarget

internal sealed interface PhoneGroupAction {
    data class Menu(val row: PhoneGroup) : PhoneGroupAction
    data class Rename(val row: PhoneGroup) : PhoneGroupAction
    data class Manage(val playlist: String?, val start: String? = null, val reorder: Boolean = false) : PhoneGroupAction
}

@Composable
internal fun PhoneGroupManagement(
    catalog: PhoneLiveCatalog,
    action: PhoneGroupAction,
    onAction: (PhoneGroupAction?) -> Unit,
) {
    if (action is PhoneGroupAction.Manage) {
        GroupEditor(catalog, action) { onAction(null) }
        return
    }
    if (action is PhoneGroupAction.Rename) {
        val row = action.row
        PhoneRenameDialog(LiveNameTarget.Group(row.playlist, row.key, row.defaultTitle())) { onAction(null) }
        return
    }
    val row = (action as PhoneGroupAction.Menu).row
    val changes = rememberPlaylistChanges()
    val close = { if (!changes.busy) onAction(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(row.title(), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(catalog.guides[row.playlist]?.playlist?.name ?: stringResource(R.string.phone_live_all_playlists),
                    Modifier.padding(bottom = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (changes.error != null) {
                    Text(stringResource(R.string.phone_live_save_error), color = MaterialTheme.colorScheme.error)
                }
                if (changes.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                else {
                    ChannelOption(Icons.Outlined.VisibilityOff, R.string.phone_live_groups_hide) {
                        changes.run {
                            val layout = catalog.channelGroups.layout(row.playlist)
                            catalog.saveGroupLayouts(mapOf(row.playlist to layout.copy(hidden = layout.hidden + row.key)))
                            onAction(null)
                        }
                    }
                    ChannelOption(Icons.Filled.Edit, R.string.phone_live_rename_group) {
                        onAction(PhoneGroupAction.Rename(row))
                    }
                    ChannelOption(Icons.Outlined.Visibility, R.string.phone_live_groups_manage) {
                        onAction(PhoneGroupAction.Manage(row.playlist, row.key))
                    }
                    ChannelOption(Icons.Filled.SwapVert, R.string.phone_live_groups_reorder) {
                        onAction(PhoneGroupAction.Manage(row.playlist, row.key, reorder = true))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !changes.busy, onClick = close) { Text(stringResource(CommonR.string.common_cancel)) }
        },
    )
}

@Composable
private fun GroupEditor(catalog: PhoneLiveCatalog, start: PhoneGroupAction.Manage, close: () -> Unit) {
    val groups = remember { catalog.channelGroups }
    val sources = remember { catalog.playlists.filter { it.key in groups.sections } }
    val drafts = remember {
        groups.sections.mapValues { (key, rows) -> PhoneGroupDraft(rows, groups.layout(key)) }
    }
    var playlist by remember { mutableStateOf(start.playlist) }
    var reorder by remember { mutableStateOf(start.reorder) }
    val draft = drafts.getValue(playlist)
    val visible = draft.rows.count { it.key !in draft.hidden }
    val changes by remember {
        derivedStateOf { drafts.mapValues { it.value.result() }.filter { (key, layout) -> layout != groups.layout(key) } }
    }
    ChannelEditorDialog(
        R.string.phone_live_groups_manage,
        stringResource(R.string.phone_live_groups_count, visible, draft.rows.size),
        changed = changes.isNotEmpty(),
        onDismiss = close,
        onSave = { catalog.saveGroupLayouts(changes) },
        maxWidth = LiveHomeWidth,
    ) { enabled ->
        val list = key(playlist) {
            val initial = remember {
                if (playlist == start.playlist) draft.rows.indexOfFirst { it.key == start.start }.coerceAtLeast(0) else 0
            }
            rememberLazyListState((initial - 2).coerceAtLeast(0))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { PlaylistPicker(sources, playlist, select = { playlist = it }) }
            if (reorder) {
                val layout = changes[playlist] ?: groups.layout(playlist)
                TextButton(onClick = {
                    draft.resetOrder()
                    list.requestScrollToItem(0)
                }, enabled = enabled && layout.order.isNotEmpty()) {
                    Text(stringResource(R.string.phone_live_groups_reset))
                }
            } else {
                val show = visible != draft.rows.size
                TextButton(onClick = { draft.setAllVisible(show) }, enabled = enabled) {
                    Text(stringResource(if (show) R.string.phone_live_groups_show_all else R.string.phone_live_groups_hide_all))
                }
            }
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            SegmentedButton(
                selected = !reorder, onClick = { reorder = false }, enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(0, 2),
                label = { Text(stringResource(R.string.phone_live_groups_visibility)) },
            )
            SegmentedButton(
                selected = reorder, onClick = { reorder = true }, enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(1, 2),
                label = { Text(stringResource(R.string.phone_live_groups_order)) },
            )
        }
        if (playlist == null || reorder) {
            Text(
                stringResource(if (playlist == null) R.string.phone_live_groups_combined else R.string.phone_live_groups_drag),
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider(color = liveRule)
        key(playlist) {
            if (reorder) {
                ReorderGroups(draft, list, enabled, Modifier.weight(1f))
            } else {
                LazyColumn(Modifier.weight(1f), state = list) {
                    items(draft.rows, key = PhoneGroup::key) { row ->
                        val shown = row.key !in draft.hidden
                        val status = stringResource(if (shown) R.string.phone_live_groups_shown else R.string.phone_live_groups_not_shown)
                        Row(
                            Modifier.fillMaxWidth().semantics { stateDescription = status }
                                .toggleable(shown, enabled, Role.Switch) { draft.toggle(row.key) }
                                .heightIn(min = 60.dp).padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Icon(row.icon(), null, Modifier.size(22.dp), tint = if (shown) liveAccent else MaterialTheme.colorScheme.outline)
                            GroupName(row, shown)
                            Icon(if (shown) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, null,
                                tint = if (shown) liveAccent else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider(Modifier.padding(start = 54.dp), color = liveRule)
                    }
                }
            }
        }
    }
}

@Composable
internal fun RowScope.GroupName(row: PhoneGroup, shown: Boolean) {
    Text(row.title(), Modifier.weight(1f).padding(vertical = 10.dp).alpha(if (shown) 1f else .55f),
        style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
}
