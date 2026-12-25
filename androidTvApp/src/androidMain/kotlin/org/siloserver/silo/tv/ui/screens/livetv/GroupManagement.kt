package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineScope
import org.siloserver.silo.common.livetv.ChannelGroupLayout
import org.siloserver.silo.common.livetv.LiveNameTarget
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.liveNamesFor
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialog
import org.siloserver.silo.tv.ui.components.TvDialogAction
import org.siloserver.silo.tv.ui.theme.FocusedContainer
import org.siloserver.silo.tv.ui.theme.FocusedContent

internal class GroupManagement {
    var menu by mutableStateOf<Category?>(null)
    var rename by mutableStateOf<Category?>(null)
    var editor by mutableStateOf<GroupEditor?>(null)
    var reset by mutableStateOf<Category?>(null)
    var returnTo by mutableStateOf<Category?>(null)
    val open get() = menu != null || rename != null || editor != null || reset != null
}

@Composable
internal fun Category.sidebarTitle() = liveNamesFor(playlist).groups[localKey()] ?: defaultSidebarTitle()

@Composable
private fun Category.defaultSidebarTitle() = if (this is Category.Favorites && playlist == null)
    stringResource(R.string.live_tv_all_favorites) else defaultTitle()

@Composable
internal fun GroupActions(
    manager: GroupManagement,
    groups: ChannelGroups,
    sources: Map<String, PlaylistGuide>,
    store: LiveTvStore,
    refreshes: PlaylistRefreshes,
    guideScope: CoroutineScope,
    save: (Map<String?, ChannelGroupLayout>, Category) -> Unit,
) {
    manager.rename?.let { row ->
        TvRenameDialog(LiveNameTarget.Group(row.playlist, row.localKey(), row.defaultSidebarTitle())) { manager.rename = null }
        return
    }
    val item = manager.menu ?: manager.reset ?: return
    val source = sources[item.playlist]
    val name = source?.playlist?.name ?: stringResource(R.string.live_tv_all_playlists)
    val layout = groups.layout(item.playlist)
    if (manager.reset != null) {
        val dismiss = { manager.reset = null }
        TvDialog(
            title = stringResource(R.string.live_tv_groups_reset),
            message = stringResource(R.string.live_tv_groups_reset_prompt, name),
            onDismissRequest = dismiss,
            modifier = Modifier.dismissGuideDialogOnBack(dismiss),
            actions = listOf(
                TvDialogAction(stringResource(R.string.live_tv_cancel), onClick = dismiss),
                TvDialogAction(stringResource(R.string.live_tv_groups_reset), onClick = {
                    dismiss()
                    save(mapOf(item.playlist to layout.copy(order = emptyList())), item)
                }),
            ),
        )
        return
    }
    val dismiss = { manager.menu = null }
    fun edit(mode: GroupMode) {
        dismiss()
        manager.editor = GroupEditor(groups, item, mode)
    }
    @Composable
    fun GroupMenuActions(first: Modifier = Modifier) {
        GuideMenuAction(R.string.live_tv_groups_manage, Icons.Outlined.Visibility, { edit(GroupMode.Manage) }, first)
        GuideMenuAction(R.string.live_tv_groups_reorder, Icons.Filled.SwapVert, { edit(GroupMode.Reorder) })
        if (layout.order.isNotEmpty()) {
            GuideMenuAction(R.string.live_tv_groups_reset, Icons.Filled.Restore, {
                dismiss()
                manager.reset = item
            })
        }
    }
    if (item is Category.Header && source != null) {
        PlaylistUpdateMenu(store, source, refreshes, guideScope, { GroupMenuActions() }, dismiss)
    } else if (item is Category.Header) {
        // The combined list has its own group layout and no single provider to refresh.
        GuideActionMenu(name, null, dismiss) { first -> GroupMenuActions(Modifier.focusRequester(first)) }
    } else {
        GuideActionMenu(item.sidebarTitle(), name, dismiss) { first ->
            GuideMenuAction(R.string.live_tv_group_hide, Icons.Outlined.VisibilityOff, {
                dismiss()
                save(mapOf(item.playlist to layout.toggle(item.localKey())), item)
            }, Modifier.focusRequester(first))
            GuideMenuAction(R.string.live_tv_rename_group, Icons.Filled.Edit, {
                dismiss()
                manager.rename = item
            })
            GroupMenuActions()
        }
    }
}

// Compose 1.8.0's StepBased can shrink even a fitting single line with ellipsis enabled.
private data object PlaylistNameSize : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        for (size in 18 downTo 15) {
            val line = performLayout(constraints, text, size.sp)
            if (!line.hasVisualOverflow && !line.isLineEllipsized(0)) return size.sp
        }
        return 14.sp
    }
}

@Composable
internal fun PlaylistName(
    name: String,
    canSwitch: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    focused: Boolean = false,
    startGlow: Float = 0f,
    endGlow: Float = 0f,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        if (canSwitch) PlaylistArrow(Icons.AutoMirrored.Filled.KeyboardArrowLeft, color, focused, startGlow)
        // If even the smallest size overflows, keep distinguishing suffixes like "Plus" visible.
        BasicText(
            name, Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall.copy(color = color, textAlign = TextAlign.Center),
            autoSize = PlaylistNameSize,
            maxLines = 1, softWrap = false, overflow = TextOverflow.MiddleEllipsis,
        )
        if (canSwitch) PlaylistArrow(Icons.AutoMirrored.Filled.KeyboardArrowRight, color, focused, endGlow)
    }
}

@Composable
private fun PlaylistArrow(icon: ImageVector, color: Color, focused: Boolean, glow: Float) {
    val focusFill = FocusedContainer
    val glowColor = lerp(focusFill, Color.White, 0.4f)
    Icon(
        icon,
        contentDescription = null,
        tint = if (focused) FocusedContent else color,
        // Keep the reserved space fixed while the halo extends beyond the circle.
        modifier = Modifier.size(23.dp).drawBehind {
            if (focused) {
                if (glow > 0f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.55f to glowColor.copy(alpha = 0.65f * glow),
                            1f to glowColor.copy(alpha = 0f),
                            center = center,
                            radius = 17.dp.toPx(),
                        ),
                        radius = 17.dp.toPx(),
                    )
                }
                drawCircle(lerp(focusFill, glowColor, glow))
            }
        }.padding(1.5.dp),
    )
}

@Composable
internal fun ColumnScope.GroupEditorList(
    draft: GroupEditor,
    sources: Map<String, PlaylistGuide>,
    saving: Boolean,
    scrollGroupNames: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val reorder = draft.mode == GroupMode.Reorder
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val list = rememberLazyListState((draft.index - 2).coerceAtLeast(0))
    val heading = if (reorder) R.string.live_tv_groups_reorder else R.string.live_tv_groups_manage
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(heading), color = colors.onSurface, style = type.titleLarge, modifier = Modifier.weight(1f))
        Text(stringResource(R.string.live_tv_groups_position, draft.index + 1, draft.rows.size),
            style = type.labelMedium, color = colors.onSurfaceVariant)
    }
    PlaylistName(
        sources[draft.playlist]?.playlist?.name ?: stringResource(R.string.live_tv_all_playlists),
        draft.canSwitch, colors.primary, Modifier.padding(vertical = 10.dp),
    )
    // One focus target keeps key repeats on the moving row even across a long jump.
    LazyColumn(
        state = list,
        modifier = Modifier.weight(1f).fillMaxWidth().focusRequester(focus).onPreviewKeyEvent {
            val key = it.nativeKeyEvent
            if (saving) return@onPreviewKeyEvent true
            val down = key.action == KeyEvent.ACTION_DOWN
            when (key.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> if (down) draft.moveTo(draft.index - 1)
                KeyEvent.KEYCODE_DPAD_DOWN -> if (down) draft.moveTo(draft.index + 1)
                KeyEvent.KEYCODE_DPAD_LEFT -> if (down && key.repeatCount == 0) draft.horizontal(false)
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (down && key.repeatCount == 0) draft.horizontal(true)
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_BUTTON_A -> if (down && key.repeatCount == 0) draft.select()
                else -> return@onPreviewKeyEvent false
            }
            true
        }.onFocusChanged { focused = it.isFocused }.focusable(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        itemsIndexed(draft.rows, key = { _, row -> row.key() }) { i, row ->
            val selectedRow = i == draft.index
            val picked = selectedRow && draft.moving
            val hidden = draft.hidden(row)
            val fill = when {
                picked -> colors.primary.copy(alpha = .18f)
                selectedRow -> colors.secondary
                else -> colors.surfaceVariant
            }
            val ink = when {
                picked -> colors.onSurface
                selectedRow -> colors.onSecondary
                else -> colors.onSurfaceVariant
            }
            Row(
                Modifier.fillMaxWidth().height(40.dp).background(fill, RoundedCornerShape(8.dp))
                    .then(if (picked) Modifier.border(2.dp, colors.primary, RoundedCornerShape(8.dp)) else Modifier)
                    .semantics { selected = selectedRow }.focusProperties { canFocus = false }
                    .clickable(enabled = !saving) {
                        draft.moveTo(i)
                        if (draft.index == i) draft.select()
                    }.padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                if (!reorder || hidden) Icon(if (hidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    stringResource(if (hidden) R.string.live_tv_group_hidden else R.string.live_tv_group_visible),
                    Modifier.size(19.dp), tint = ink)
                Text(row.sidebarTitle(), style = type.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).guideNameMarquee(scrollGroupNames && selectedRow && focused),
                    color = if (hidden && !selectedRow) ink.copy(alpha = .55f) else ink)
                if (reorder) Icon(Icons.Filled.SwapVert, null, Modifier.size(20.dp),
                    tint = if (picked) ink else ink.copy(alpha = .55f))
            }
        }
    }
    val help = when {
        draft.moving -> R.string.live_tv_groups_move_help
        reorder -> R.string.live_tv_groups_reorder_help
        else -> R.string.live_tv_groups_manage_help
    }
    Column(Modifier.padding(top = 10.dp).fillMaxWidth()) {
        if (draft.canSwitch) Text(stringResource(R.string.live_tv_groups_switch_help),
            style = type.bodyMedium, color = colors.onSurfaceVariant)
        Text(stringResource(help), style = type.bodyMedium, color = colors.onSurfaceVariant)
    }
    LaunchedEffect(draft) { focus.requestFocus() }
    LaunchedEffect(draft.playlist, draft.index) {
        val info = list.layoutInfo
        val row = info.visibleItemsInfo.firstOrNull { it.index == draft.index }
        if (row == null || row.offset < info.viewportStartOffset || row.offset + row.size > info.viewportEndOffset) {
            list.scrollToItem((draft.index - 2).coerceAtLeast(0))
        }
    }
}
