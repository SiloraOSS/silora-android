package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ChangeCircle
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.VerticalSplit
import androidx.compose.material.icons.rounded.ViewCarousel
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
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
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.GuideSchedules
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.MultiviewProblem
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.livetv.displayName
import org.siloserver.silo.common.livetv.listings
import org.siloserver.silo.common.livetv.sportsDisplayText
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

// These directions refer to physical D-pad buttons, even in right-to-left locales.
internal enum class CarouselButton(val angle: Float, val description: Int) {
    Left(90f, R.string.live_mv_left),
    Down(0f, R.string.live_mv_down),
    Right(-90f, R.string.live_mv_right),
}

@Composable
internal fun MultiviewTileLabel(
    channel: LiveChannel,
    selected: Boolean,
    modifier: Modifier = Modifier,
    source: String? = null,
    compact: Boolean = false,
    hideScores: Boolean = false,
    button: CarouselButton? = null,
) {
    val chrome = TvPlayerChrome
    val style = if (compact) Modifier.height(30.dp).background(Color.Black.copy(alpha = .75f), RoundedCornerShape(6.dp))
        else Modifier.height(36.dp)
    Row(
        modifier.then(style).padding(horizontal = 7.dp).semantics { this.selected = selected },
        horizontalArrangement = Arrangement.spacedBy(if (compact) 7.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (button != null) {
            Icon(Icons.Rounded.ArrowDownward, stringResource(button.description),
                Modifier.size(22.dp).background(chrome.FocusFill, RoundedCornerShape(5.dp))
                    .padding(2.dp).rotate(button.angle), tint = chrome.Ink)
        }
        channel.logo?.let { LiveChannelLogo(it, Modifier.size(34.dp, 22.dp)) }
        val display = channel.displayName.sportsDisplayText(hideScores, stringResource(CommonR.string.sports_channel_fallback))
        val name = if (source == null) display else display.removeSuffix(" · $source")
        Text(name, Modifier.weight(1f, fill = !compact), style = TvPlayerType.Row,
            color = if (selected || compact) chrome.OverlayText else chrome.Graphite,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (source != null) Text(source, Modifier.widthIn(max = 110.dp), style = TvPlayerType.RowDetail,
            color = if (compact) chrome.OverlayText.copy(alpha = .75f) else chrome.Graphite,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    TvNavigationDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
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
    playlists: List<String> = emptyList(),
    playlistIndex: Int = 0,
    favoritesName: String? = null,
    onPlaylist: (Int) -> Unit = {},
    loading: Boolean = false,
    allChannels: Boolean = false,
    allowLimit: Boolean = !replacing,
    groups: MultiviewGroups? = null,
    onLiveEvents: (() -> Unit)? = null,
    restoreEvents: Boolean = false,
    hideScores: Boolean = false,
    schedules: GuideSchedules? = null,
) {
    var filter by remember(playlistIndex) { mutableStateOf(ChannelList.Group) }
    var choosingGroup by remember(playlistIndex) { mutableStateOf(false) }
    var initialEntry by remember { mutableStateOf(true) }
    val tabs = remember { ChannelList.entries.associateWith { FocusRequester() } }
    val first = remember { FocusRequester() }
    val limitButton = remember { FocusRequester() }
    val eventsButton = remember { FocusRequester() }
    var eventsFocused by remember { mutableStateOf(false) }
    val above = when {
        onLiveEvents != null -> eventsButton
        allowLimit -> limitButton
        else -> FocusRequester.Cancel
    }
    val playlistButton = remember { FocusRequester() }
    val choosePlaylist = playlists.size > 1
    val chooseGroup = groups != null && groups.options.size > 1
    var firstFocused by remember { mutableStateOf(false) }
    val channels = when (filter) {
        ChannelList.Group -> group
        ChannelList.Favorites -> favorites
        ChannelList.Recents -> recent
    }
    val busy = loading && filter == ChannelList.Group
    val failure = groups?.takeIf { it.failed && !busy && filter == ChannelList.Group }
    val available = if (busy || failure != null) -1 else channels.indexOfFirst { it.key !in playing }
    val canEnter = available >= 0 || failure != null
    // Anchor the playlist selector and tabs as a different catalog loads.
    val rows = if (choosePlaylist || chooseGroup) 6 else maxOf(group.size, favorites.size, recent.size).coerceIn(3, 6)
    val listHeight = (45 * rows).dp

    MultiviewPanel(490.dp, onDismiss = { if (choosingGroup) choosingGroup = false else onDismiss() }) {
        if (choosingGroup && groups != null && groups.options.isNotEmpty()) {
            MultiviewGroupChooser(groups) { index ->
                choosingGroup = false
                groups.onSelect(index)
            }
            return@MultiviewPanel
        }
        Row(Modifier.heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(if (replacing) R.string.live_mv_change else R.string.live_mv_add),
                Modifier.weight(1f), style = TvPlayerType.DialogTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (onLiveEvents != null) PanelButton(
                Modifier.height(36.dp).focusRequester(eventsButton).onFocusChanged { eventsFocused = it.isFocused }.focusProperties {
                    down = if (choosePlaylist) playlistButton else tabs.getValue(filter)
                },
                fill = TvPlayerChrome.ButtonRest, onClick = onLiveEvents,
            ) { tint ->
                Icon(Icons.Rounded.EmojiEvents, null, Modifier.size(17.dp), tint)
                Text(stringResource(CommonR.string.sports_live_events), color = tint, style = TvPlayerType.ButtonLabel)
            }
            // Lowering a limit or clearing an override could invalidate
            // multiple pictures already playing on this subscription.
            if (allowLimit) PanelButton(
                Modifier.height(36.dp).focusRequester(limitButton).focusProperties {
                    down = if (choosePlaylist) playlistButton else tabs.getValue(filter)
                },
                fill = TvPlayerChrome.ButtonRest, onClick = onLimit,
            ) { tint ->
                Icon(Icons.Rounded.Tune, null, Modifier.size(17.dp), tint)
                val limit = verified?.toString() ?: stringResource(R.string.live_tv_video_auto)
                Text(stringResource(R.string.live_mv_limit_value, limit), color = tint, style = TvPlayerType.ButtonLabel)
            }
        }
        if (choosePlaylist) {
            // Switching playlists changes only the picker. Keep the selector
            // focused as its channel list loads, even when it is empty.
            PanelButton(
                Modifier.fillMaxWidth().height(38.dp).focusRequester(playlistButton)
                    .focusProperties {
                        up = above
                        down = tabs.getValue(filter)
                    }
                    .onPreviewKeyEvent {
                        val event = it.nativeKeyEvent
                        val delta = when (event.keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> -1
                            KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                            else -> return@onPreviewKeyEvent false
                        }
                        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                            onPlaylist(Math.floorMod(playlistIndex + delta, playlists.size))
                        }
                        true
                    },
                fill = TvPlayerChrome.ButtonRest,
                onClick = { tabs.getValue(filter).requestFocus() },
            ) { tint ->
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, tint = tint)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(playlists[playlistIndex], color = tint, style = TvPlayerType.ButtonLabel,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = tint)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ChannelList.entries.forEach { tab ->
                val active = filter == tab
                val dropdown = tab == ChannelList.Group && chooseGroup
                PanelButton(
                    Modifier.weight(if (dropdown) 1.4f else 1f).height(38.dp).focusRequester(tabs.getValue(tab))
                        .focusProperties {
                            up = if (choosePlaylist) playlistButton else above
                            down = if (canEnter) first else FocusRequester.Cancel
                        }
                        .onFocusChanged {
                            if (it.isFocused) filter = tab
                            if (available < 0 && active) firstFocused = it.isFocused
                        }
                        .semantics { selected = active },
                    fill = if (active) TvPlayerChrome.SelectedTab else Color.Transparent,
                    onClick = {
                        if (dropdown) choosingGroup = true
                        else if (canEnter) first.requestFocus()
                    },
                ) { tint ->
                    val label = when (tab) {
                        ChannelList.Group -> groups?.options?.getOrNull(groups.selectedIndex)
                            ?: stringResource(if (allChannels) R.string.live_tv_all_channels else tab.label)
                        ChannelList.Favorites -> favoritesName ?: stringResource(tab.label)
                        ChannelList.Recents -> stringResource(tab.label)
                    }
                    Text(label, Modifier.weight(1f, fill = false), color = tint, style = TvPlayerType.Tab,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (dropdown) Icon(Icons.Rounded.ExpandMore, stringResource(R.string.live_tv_groups),
                        Modifier.size(18.dp), tint)
                }
            }
        }
        key(filter, playlistIndex, groups?.selectedIndex) {
            if (failure != null) {
                Column(
                    Modifier.fillMaxWidth().height(listHeight),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(stringResource(R.string.live_mv_group_failed), style = TvPlayerType.Body)
                    PanelButton(
                        Modifier.height(38.dp).focusRequester(first).focusProperties { up = tabs.getValue(filter) },
                        fill = TvPlayerChrome.ButtonRest,
                        onClick = {
                            tabs.getValue(filter).requestFocus()
                            failure.onRetry()
                        },
                    ) { Text(stringResource(R.string.live_tv_retry), color = it, style = TvPlayerType.ButtonLabel) }
                }
            } else if (busy || channels.isEmpty()) {
                Box(Modifier.fillMaxWidth().height(listHeight), contentAlignment = Alignment.Center) {
                    Text(stringResource(if (busy) R.string.live_tv_loading else filter.empty), style = TvPlayerType.Body)
                }
            } else {
                LazyColumn(Modifier.height(listHeight), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    itemsIndexed(channels, key = { _, channel -> channel.key }) { index, channel ->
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
                        PanelButton(Modifier.fillMaxWidth().heightIn(min = 42.dp).then(entry), enabled = enabled,
                            onClick = {
                                if (filter == ChannelList.Group && groups != null) groups.onSelectChannel(channel)
                                else onSelect(channel)
                            }) { tint ->
                            val logo = channel.logo
                            if (logo != null) LiveChannelLogo(logo, Modifier.size(36.dp, 24.dp))
                            else Box(Modifier.width(36.dp), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Tv, null, Modifier.size(20.dp), tint)
                            }
                            val display = channel.displayName.sportsDisplayText(hideScores,
                                stringResource(CommonR.string.sports_channel_fallback))
                            Column(Modifier.weight(1f)) {
                                Text(display, color = tint, style = TvPlayerType.Row,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val title = schedules?.currentTitle(channel)?.sportsDisplayText(hideScores)
                                if (!title.isNullOrBlank()) Text(title, color = tint.copy(alpha = .8f),
                                    style = TvPlayerType.RowDetail, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (!enabled) Text(stringResource(R.string.live_mv_playing), color = tint, style = TvPlayerType.Value)
                        }
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            // Selecting a group or backing out restores its tab. Down enters
            // the new list once loaded, so opening a group cannot tune a row.
            if (!initialEntry) {
                tabs.getValue(ChannelList.Group).requestFocus()
                return@LaunchedEffect
            }
            initialEntry = false
            if (restoreEvents && onLiveEvents != null) {
                requestTvContentInitialFocus(
                    awaitAttempt = { withFrameNanos { } },
                    isContentFocused = { eventsFocused },
                    requestFocus = eventsButton::requestFocus,
                )
                return@LaunchedEffect
            }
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
private fun GuideSchedules.currentTitle(channel: LiveChannel): String? {
    var now by remember { mutableLongStateOf(clockSeconds()) }
    val programs = listings(channel, days = 0, browsingAt = now, localOnly = true).programs
    // The guide is ordered. Wake this row when the show changes or a gap ends.
    val next = programs.firstOrNull { it.end > now } ?: return null
    val onAir = next.start <= now
    val boundary = if (onAir) next.end else next.start
    LaunchedEffect(boundary) {
        delay(boundary * 1000L - System.currentTimeMillis())
        now = clockSeconds()
    }
    return if (onAir) next.title.trim() else null
}

@Composable
private fun MultiviewGroupChooser(groups: MultiviewGroups, onSelect: (Int) -> Unit) {
    val current = groups.selectedIndex.coerceIn(groups.options.indices)
    val target = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    Text(stringResource(R.string.live_tv_groups), style = TvPlayerType.DialogTitle)
    LazyColumn(Modifier.heightIn(max = 315.dp), state = list, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        itemsIndexed(groups.options) { index, name ->
            val active = index == current
            val anchor = if (active) Modifier.focusRequester(target).onFocusChanged { focused = it.isFocused } else Modifier
            PanelButton(
                Modifier.fillMaxWidth().height(42.dp).then(anchor).semantics { selected = active },
                fill = if (active) TvPlayerChrome.SelectedTab else Color.Transparent,
                onClick = { onSelect(index) },
            ) { tint ->
                Text(name, Modifier.weight(1f), color = tint, style = TvPlayerType.Row,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (active) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint)
            }
        }
    }
    LaunchedEffect(current) {
        list.scrollToItem((current - 2).coerceAtLeast(0))
        requestTvContentInitialFocus(
            awaitAttempt = { withFrameNanos { } },
            isContentFocused = { focused },
            requestFocus = target::requestFocus,
        )
    }
}

@Composable
internal fun MultiviewActions(
    channel: LiveChannel,
    onExpand: () -> Unit,
    onChange: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
    onAdd: (() -> Unit)? = null,
    onTogglePip: (() -> Unit)? = null,
    pip: Boolean = false,
    onMoveInset: (() -> Unit)? = null,
    carousel: Boolean = false,
    onToggleCarousel: (() -> Unit)? = null,
    onSwap: () -> Unit,
) {
    val first = remember { FocusRequester() }
    MultiviewPanel(320.dp, onDismiss) {
        Text(channel.name, Modifier.padding(horizontal = 10.dp), style = TvPlayerType.DialogTitle,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ActionRow(R.string.live_mv_expand, Icons.Rounded.Fullscreen, onExpand, Modifier.focusRequester(first))
            ActionRow(R.string.live_mv_change, Icons.Rounded.ChangeCircle, onChange)
            ActionRow(R.string.live_mv_remove, Icons.Rounded.RemoveCircleOutline, onRemove)
            if (onAdd != null) ActionRow(R.string.live_mv_add, Icons.Rounded.AddCircleOutline, onAdd)
            if (onTogglePip != null) {
                if (pip) ActionRow(R.string.live_mv_side_by_side, Icons.Rounded.VerticalSplit, onTogglePip)
                else ActionRow(R.string.live_mv_pip, Icons.Rounded.PictureInPictureAlt, onTogglePip)
            }
            if (onMoveInset != null) ActionRow(R.string.live_mv_move_inset, Icons.Rounded.OpenWith, onMoveInset)
            if (onToggleCarousel != null) {
                if (carousel) ActionRow(R.string.live_mv_standard, Icons.Rounded.GridView, onToggleCarousel)
                else ActionRow(R.string.live_mv_carousel, Icons.Rounded.ViewCarousel, onToggleCarousel)
            }
            if (!carousel) ActionRow(R.string.live_mv_swap, Icons.Rounded.SwapHoriz, onSwap)
        }
        LaunchedEffect(Unit) { first.requestFocus() }
    }
}

@Composable
internal fun MultiviewSwap(
    channels: List<LiveChannel>,
    selected: Int,
    onSwap: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val first = remember { FocusRequester() }
    val target = channels.indices.firstOrNull { it != selected } ?: return
    MultiviewPanel(360.dp, onDismiss) {
        Text(stringResource(R.string.live_mv_swap_with, channels[selected].name),
            modifier = Modifier.padding(horizontal = 10.dp), style = TvPlayerType.DialogTitle,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            channels.forEachIndexed { index, channel ->
                if (index != selected) {
                    val focus = if (index == target) Modifier.focusRequester(first) else Modifier
                    PanelButton(Modifier.fillMaxWidth().height(42.dp).then(focus), onClick = { onSwap(index) }) { tint ->
                        Icon(Icons.Rounded.SwapHoriz, null, Modifier.size(20.dp), tint)
                        Text(channel.name, Modifier.weight(1f), color = tint, style = TvPlayerType.Row,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        LaunchedEffect(target) { first.requestFocus() }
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
        MultiviewProblem.ListingChanged -> CommonR.string.sports_change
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
