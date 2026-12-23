package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import org.siloserver.silo.android.R

@Composable
internal fun ReorderGroups(draft: PhoneGroupDraft, list: LazyListState, enabled: Boolean, modifier: Modifier) {
    val rows = draft.rows
    var moving by remember { mutableStateOf<PhoneGroup?>(null) }
    var dragging by remember { mutableStateOf<PhoneGroup?>(null) }
    var center by remember { mutableFloatStateOf(0f) }
    val edge = with(LocalDensity.current) { 52.dp.toPx() }
    val earlier = stringResource(R.string.phone_live_playlist_move_up)
    val later = stringResource(R.string.phone_live_playlist_move_down)

    fun move(row: PhoneGroup, to: Int) {
        val from = rows.indexOf(row)
        if (from == to || from < 0 || to !in rows.indices) return
        val first = list.firstVisibleItemIndex
        val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: first
        draft.move(from, to)
        // A keyed list would otherwise carry its first visible row with the finger.
        if (to !in first..last) list.requestScrollToItem((to - 2).coerceAtLeast(0))
        else if (from == first || to == first) list.requestScrollToItem(first, list.firstVisibleItemScrollOffset)
    }

    // Check the row under the finger even when the finger is still and the list
    // is scrolling. Bound the speed so a single row can be placed at either end.
    LaunchedEffect(dragging) {
        val row = dragging ?: return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val elapsed = (now - previous).coerceAtMost(50_000_000L) / 1_000_000_000f
            previous = now
            val layout = list.layoutInfo
            val bottom = layout.viewportEndOffset
            val distance = when {
                center < edge -> (center - edge).coerceAtLeast(-edge)
                center > bottom - edge -> (center - bottom + edge).coerceAtMost(edge)
                else -> 0f
            }
            val target = layout.visibleItemsInfo.firstOrNull {
                center.coerceIn(0f, (bottom - 1).coerceAtLeast(0).toFloat()).toInt() in it.offset until it.offset + it.size
            }
            if (target != null && target.key != row.key) move(row, target.index)
            if (distance != 0f) list.scrollBy(distance * 12f * elapsed)
        }
    }
    LazyColumn(modifier, state = list) {
        itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
            val held = row == dragging
            val shown = row.key !in draft.hidden
            val highlight = if (held) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surface
            Row(
                Modifier.fillMaxWidth().zIndex(if (held) 1f else 0f)
                    .graphicsLayer {
                        val item = if (held) list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == row.key } else null
                        translationY = if (item == null) 0f else center - item.offset - item.size / 2f
                    }
                    .background(highlight)
                    .semantics {
                        if (enabled) customActions = buildList {
                            if (index > 0) add(CustomAccessibilityAction(earlier) { move(row, index - 1); true })
                            if (index < rows.lastIndex) add(CustomAccessibilityAction(later) { move(row, index + 1); true })
                        }
                    }
                    .clickable(enabled = enabled, role = Role.Button) { moving = row }
                    .heightIn(min = 60.dp).padding(start = 18.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text((index + 1).toString(), style = MaterialTheme.typography.labelLarge, color = liveAccent)
                GroupName(row, shown)
                if (!shown) Icon(Icons.Outlined.VisibilityOff, stringResource(R.string.phone_live_groups_not_shown),
                    Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Box(
                    Modifier.size(48.dp).pointerInput(row.key, enabled) {
                        if (!enabled) return@pointerInput
                        detectDragGestures(
                            onDragStart = {
                                val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == row.key }
                                    ?: return@detectDragGestures
                                center = item.offset + item.size / 2f
                                dragging = row
                            },
                            onDragEnd = { dragging = null },
                            onDragCancel = { dragging = null },
                        ) { change, amount ->
                            change.consume()
                            center += amount.y
                        }
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.DragHandle, stringResource(R.string.phone_live_groups_move, row.title()),
                        tint = if (held) liveAccent else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider(color = liveRule)
        }
    }
    moving?.let { row ->
        PositionDialog(row.title(), rows.size, { moving = null }) { to ->
            moving = null
            move(row, to)
        }
    }
}
