package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.siloserver.silo.android.R
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.displayName

@Composable
internal fun PhoneChannelEditor(
    catalog: PhoneLiveCatalog,
    title: String,
    channels: List<LiveChannel>,
    initial: Int,
    order: PhoneChannelOrder?,
    onDismiss: () -> Unit,
) {
    val favorite = order == null
    val original = remember { catalog.favorites }
    val changes = remember { mutableStateMapOf<ChannelKey, Boolean>() }
    fun setFavorite(key: ChannelKey, checked: Boolean) {
        if ((key in original) == checked) changes.remove(key) else changes[key] = checked
    }

    val draft = remember { if (favorite) null else channels.toMutableStateList() }
    val rows = draft ?: channels
    val changed by remember { derivedStateOf { if (draft == null) changes.isNotEmpty() else draft.toList() != channels } }
    var active by remember { mutableIntStateOf(initial) }
    var moving by remember { mutableStateOf<Int?>(null) }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = initial)
    fun move(from: Int, to: Int) {
        if (draft == null || from !in draft.indices || to !in draft.indices || from == to) return
        draft.add(to, draft.removeAt(from))
        active = to
        val first = list.firstVisibleItemIndex
        val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: first
        // Override lazy list key anchoring during a move, especially when
        // sending the first visible channel thousands of positions away.
        list.requestScrollToItem(when {
            to < first -> to
            to >= last -> (to - (last - first - 1).coerceAtLeast(0)).coerceAtLeast(0)
            else -> first
        })
    }

    ChannelEditorDialog(
        if (favorite) R.string.phone_live_edit_favorites else R.string.phone_live_reorder,
        title, changed = changed,
        onDismiss = onDismiss,
        onSave = {
            if (order == null) catalog.saveFavorites(channels, changes.toMap())
            else catalog.saveOrder(order, checkNotNull(draft).toList())
        },
    ) { enabled ->
        if (favorite) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(enabled = enabled, onClick = { rows.forEach { setFavorite(it.key, true) } }) {
                    Text(stringResource(R.string.phone_live_select_all))
                }
                TextButton(enabled = enabled, onClick = { rows.forEach { setFavorite(it.key, false) } }) {
                    Text(stringResource(R.string.phone_live_clear_all))
                }
            }
        } else {
            Text(stringResource(R.string.phone_live_move_hint), Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider(color = liveRule)
        LazyColumn(Modifier.weight(1f), state = list) {
            itemsIndexed(rows, key = { _, channel -> channel.key }) { index, channel ->
                val checked = changes[channel.key] ?: (channel.key in original)
                val guide = catalog.guides[channel.playlist]
                val row = if (favorite) {
                    Modifier.toggleable(checked, enabled, Role.Checkbox) { setFavorite(channel.key, it) }
                } else {
                    Modifier.clickable(enabled = enabled, role = Role.Button) { moving = index }
                }
                val highlight = if (index == active && !favorite) Modifier.background(liveAccent.copy(alpha = .12f)) else Modifier
                Row(Modifier.fillMaxWidth().then(highlight).then(row).heightIn(min = 62.dp)
                    .padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (favorite) {
                        Checkbox(checked, onCheckedChange = null, enabled = enabled)
                    } else {
                        Text((index + 1).toString(), style = MaterialTheme.typography.labelLarge, color = liveAccent)
                    }
                    if (guide != null) PhoneChannelLogo(channel, guide, Modifier.padding(start = 12.dp).size(36.dp))
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Text(channel.displayName, style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (guide != null && catalog.guides.size > 1) {
                            Text(guide.playlist.name, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (!favorite) {
                        IconButton(enabled = enabled && index > 0, onClick = { move(index, index - 1) }) {
                            Icon(Icons.Rounded.KeyboardArrowUp, stringResource(R.string.phone_live_playlist_move_up))
                        }
                        IconButton(enabled = enabled && index < rows.lastIndex, onClick = { move(index, index + 1) }) {
                            Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.phone_live_playlist_move_down))
                        }
                    }
                }
                HorizontalDivider(color = liveRule)
            }
        }
        moving?.let { index ->
            PositionDialog(rows[index].displayName, rows.size, { moving = null }) { destination ->
                moving = null
                move(index, destination)
            }
        }
    }
}

@Composable
internal fun PositionDialog(name: String, size: Int, close: () -> Unit, submit: (Int) -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val position = text.toIntOrNull()?.takeIf { it in 1..size }
    val apply = { if (position != null) submit(position - 1) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            OutlinedTextField(
                text, { text = it.filter(Char::isDigit).take(size.toString().length + 1) },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                label = { Text(stringResource(R.string.phone_live_move_position, size)) },
                singleLine = true, isError = text.isNotEmpty() && position == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { apply() }),
            )
            LaunchedEffect(focus) { focus.requestFocus() }
        },
        confirmButton = {
            TextButton(enabled = position != null, onClick = apply) { Text(stringResource(R.string.phone_live_move)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(CommonR.string.common_cancel)) } },
    )
}
