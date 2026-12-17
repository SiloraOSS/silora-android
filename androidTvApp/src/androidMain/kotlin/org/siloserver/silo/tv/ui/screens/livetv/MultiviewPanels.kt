package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ChangeCircle
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialog
import org.siloserver.silo.tv.ui.components.TvDialogAction
import org.siloserver.silo.tv.ui.components.TvDialogButton
import org.siloserver.silo.tv.ui.components.TvDialogDefaults
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.focus.requestTvContentInitialFocus
import org.siloserver.silo.tv.ui.screens.player.TvPlayerChrome
import org.siloserver.silo.tv.ui.screens.player.TvPlayerType
import org.siloserver.silo.tv.ui.screens.player.playerFocusBorder

@Composable
internal fun MultiviewTileLabel(channel: LiveChannel, selected: Boolean, modifier: Modifier = Modifier) {
    val chrome = TvPlayerChrome
    Row(
        modifier.height(36.dp).padding(horizontal = 6.dp).semantics { this.selected = selected },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        channel.logo?.let { LiveChannelLogo(it, Modifier.size(34.dp, 22.dp)) }
        Text(channel.name, Modifier.weight(1f), style = TvPlayerType.Row,
            color = if (selected) chrome.Paper else chrome.Graphite, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (selected) Icon(Icons.AutoMirrored.Rounded.VolumeUp, stringResource(R.string.live_mv_speaker),
            modifier = Modifier.size(21.dp), tint = chrome.Accent)
    }
}

@Composable
private fun MultiviewPanel(
    width: Dp,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(TvDialogDefaults.Scrim).padding(24.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(width).tvDialogSurface(stylePalette = TvPlayerChrome.palette)
                    .dismissGuideDialogOnBack(onDismiss).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp), content = content,
            )
        }
    }
}

@Composable
private fun PanelButton(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fill: Color = Color.Transparent,
    onClick: () -> Unit,
    content: @Composable RowScope.(Color) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    val chrome = TvPlayerChrome
    Row(
        modifier.background(if (focused) chrome.FocusFill else fill, shape)
            .playerFocusBorder(focused, shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else .54f).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content(if (focused) chrome.Ink else chrome.Paper)
    }
}

private enum class ChannelList(val label: Int, val empty: Int) {
    Group(R.string.live_mv_group, R.string.live_tv_empty_channels),
    Favorites(R.string.live_tv_favorites, R.string.live_mv_empty_favorites),
    Recents(R.string.live_mv_recent, R.string.live_mv_empty_recent),
}

@Composable
internal fun MultiviewPicker(
    group: List<LiveChannel>,
    favorites: List<LiveChannel>,
    recent: List<LiveChannel>,
    playing: Set<ChannelKey>,
    replacing: Boolean,
    verified: Int?,
    onSelect: (LiveChannel) -> Unit,
    onLimit: () -> Unit,
    onDismiss: () -> Unit,
) {
    var filter by remember { mutableStateOf(ChannelList.Group) }
    val tabs = remember { ChannelList.entries.associateWith { FocusRequester() } }
    val first = remember { FocusRequester() }
    val limitButton = remember { FocusRequester() }
    var firstFocused by remember { mutableStateOf(false) }
    val channels = when (filter) {
        ChannelList.Group -> group
        ChannelList.Favorites -> favorites
        ChannelList.Recents -> recent
    }
    val available = channels.indexOfFirst { it.key !in playing }
    // Keep the tabs in place when changing from a full group to a short list.
    val listHeight = (45 * maxOf(group.size, favorites.size, recent.size).coerceIn(3, 6)).dp

    MultiviewPanel(490.dp, onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(if (replacing) R.string.live_mv_change else R.string.live_mv_add),
                Modifier.weight(1f), style = TvPlayerType.DialogTitle)
            // Edit limits before adding a second stream. A lower limit or
            // clearing an override could invalidate an already playing pair.
            if (!replacing) PanelButton(
                Modifier.height(36.dp).focusRequester(limitButton).focusProperties { down = tabs.getValue(filter) },
                fill = TvPlayerChrome.ButtonRest, onClick = onLimit,
            ) { tint ->
                Icon(Icons.Rounded.Tune, null, Modifier.size(17.dp), tint)
                val limit = verified?.toString() ?: stringResource(R.string.live_tv_video_auto)
                Text(stringResource(R.string.live_mv_limit_value, limit), color = tint, style = TvPlayerType.ButtonLabel)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ChannelList.entries.forEach { tab ->
                val active = filter == tab
                PanelButton(
                    Modifier.weight(1f).height(38.dp).focusRequester(tabs.getValue(tab))
                        .focusProperties {
                            up = if (replacing) FocusRequester.Cancel else limitButton
                            down = if (available >= 0) first else FocusRequester.Cancel
                        }
                        .onFocusChanged {
                            if (it.isFocused) filter = tab
                            if (available < 0 && active) firstFocused = it.isFocused
                        }
                        .semantics { selected = active },
                    fill = if (active) TvPlayerChrome.SelectedTab else Color.Transparent,
                    onClick = { if (available >= 0) first.requestFocus() },
                ) { tint ->
                    Text(stringResource(tab.label), color = tint, style = TvPlayerType.Tab, maxLines = 1)
                }
            }
        }
        key(filter) {
            if (channels.isEmpty()) {
                Box(Modifier.fillMaxWidth().height(listHeight), contentAlignment = Alignment.Center) {
                    Text(stringResource(filter.empty), style = TvPlayerType.Body)
                }
            } else {
                LazyColumn(Modifier.height(listHeight), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    itemsIndexed(channels, key = { _, channel -> channel.id }) { index, channel ->
                        val enabled = channel.key !in playing
                        val entry = if (index == available) Modifier.focusRequester(first)
                            .onFocusChanged { firstFocused = it.isFocused }
                            // A TV LazyColumn can consume Up at its top edge before
                            // focus search reaches the tabs, especially with disabled rows.
                            .onPreviewKeyEvent {
                                val event = it.nativeKeyEvent
                                if (event.keyCode != KeyEvent.KEYCODE_DPAD_UP) return@onPreviewKeyEvent false
                                if (event.action == KeyEvent.ACTION_DOWN) tabs.getValue(filter).requestFocus()
                                true
                            } else Modifier
                        PanelButton(Modifier.fillMaxWidth().height(42.dp).then(entry), enabled = enabled,
                            onClick = { onSelect(channel) }) { tint ->
                            val logo = channel.logo
                            if (logo != null) LiveChannelLogo(logo, Modifier.size(36.dp, 24.dp))
                            else Box(Modifier.width(36.dp), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Tv, null, Modifier.size(20.dp), tint)
                            }
                            Text(channel.name, Modifier.weight(1f), color = tint, style = TvPlayerType.Row,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (!enabled) Text(stringResource(R.string.live_mv_playing), color = tint, style = TvPlayerType.Value)
                        }
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            // Lazy placement can reject an initial focus request. Anchor only
            // on entry so switching tabs never pulls focus away from them.
            val target = if (available >= 0) first else tabs.getValue(filter)
            requestTvContentInitialFocus(
                awaitAttempt = { withFrameNanos { } },
                isContentFocused = { firstFocused },
                requestFocus = target::requestFocus,
            )
        }
    }
}

@Composable
internal fun MultiviewActions(
    channel: LiveChannel,
    onExpand: () -> Unit,
    onChange: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val first = remember { FocusRequester() }
    MultiviewPanel(320.dp, onDismiss) {
        Text(channel.name, Modifier.padding(horizontal = 10.dp), style = TvPlayerType.DialogTitle,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ActionRow(R.string.live_mv_expand, Icons.Rounded.Fullscreen, onExpand, Modifier.focusRequester(first))
            ActionRow(R.string.live_mv_change, Icons.Rounded.ChangeCircle, onChange)
            ActionRow(R.string.live_mv_remove, Icons.Rounded.RemoveCircleOutline, onRemove)
        }
        LaunchedEffect(Unit) { first.requestFocus() }
    }
}

@Composable
private fun ActionRow(label: Int, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier) {
    PanelButton(modifier.fillMaxWidth().height(42.dp), onClick = onClick) { tint ->
        Icon(icon, null, Modifier.size(20.dp), tint)
        Text(stringResource(label), Modifier.weight(1f), color = tint, style = TvPlayerType.Row)
    }
}

@Composable
internal fun MultiviewLimit(verified: Int?, onSave: (Int?) -> Unit, onDismiss: () -> Unit) {
    var count by remember(verified) { mutableIntStateOf(verified ?: 1) }
    val stepper = remember { FocusRequester() }
    val save = remember { FocusRequester() }
    MultiviewPanel(460.dp, onDismiss) {
        Text(stringResource(R.string.live_mv_limit), style = TvPlayerType.DialogTitle)
        Text(stringResource(R.string.live_mv_limit_help), style = TvPlayerType.Body)
        PanelButton(
            Modifier.fillMaxWidth().height(44.dp).focusRequester(stepper)
                .focusProperties { down = save }.onPreviewKeyEvent {
                    val event = it.nativeKeyEvent
                    val delta = when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> -1
                        KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                        else -> return@onPreviewKeyEvent false
                    }
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        count = (count.toLong() + delta).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
                    }
                    true
                },
            fill = TvPlayerChrome.ButtonRest,
            onClick = { save.requestFocus() },
        ) { tint ->
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, tint = tint, modifier = Modifier.alpha(if (count > 1) 1f else .35f))
            val text = pluralStringResource(R.plurals.live_mv_limit_number, count, count)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text(text, color = tint, style = TvPlayerType.ButtonLabel)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = tint)
        }
        Text(stringResource(R.string.live_mv_limit_auto), style = TvPlayerType.Body)
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvDialogButton(stringResource(R.string.live_mv_limit_confirm), { onSave(count) }, Modifier.focusRequester(save))
            if (verified != null) TvDialogButton(stringResource(R.string.live_mv_limit_clear), { onSave(null) })
            TvDialogButton(stringResource(R.string.live_tv_cancel), onDismiss)
        }
        LaunchedEffect(Unit) { stepper.requestFocus() }
    }
}

@Composable
internal fun MultiviewIssue(problem: MultiviewProblem, onLimit: () -> Unit, onDismiss: () -> Unit) {
    val message = when (problem) {
        MultiviewProblem.NotReady -> R.string.live_mv_not_ready
        MultiviewProblem.OtherPlaylist -> R.string.live_mv_other_playlist
        MultiviewProblem.Duplicate -> R.string.live_mv_duplicate
        MultiviewProblem.Busy -> R.string.live_mv_busy
        MultiviewProblem.UnknownLimit -> R.string.live_mv_unknown
        MultiviewProblem.SingleConnection -> R.string.live_mv_single
        MultiviewProblem.Full -> R.string.live_mv_full
        MultiviewProblem.Account -> R.string.live_mv_account
        MultiviewProblem.Resources -> R.string.live_mv_resources
        MultiviewProblem.Playback -> R.string.live_mv_playback
        MultiviewProblem.SavingLimit -> R.string.live_mv_save_error
    }
    TvDialog(
        title = stringResource(R.string.live_tv_multiview),
        message = stringResource(message),
        modifier = Modifier.dismissGuideDialogOnBack(onDismiss),
        onDismissRequest = onDismiss,
        actions = buildList {
            if (problem == MultiviewProblem.UnknownLimit) {
                add(TvDialogAction(stringResource(R.string.live_mv_limit), onLimit))
            }
            add(TvDialogAction(stringResource(R.string.live_mv_close), onDismiss))
        },
    )
}
