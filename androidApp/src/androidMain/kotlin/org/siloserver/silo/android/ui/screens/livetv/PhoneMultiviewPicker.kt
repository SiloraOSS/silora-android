package org.siloserver.silo.android.ui.screens.livetv

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.screens.player.LocalPlayerMenuPresentation
import org.siloserver.silo.android.ui.screens.player.PlayerActionPill
import org.siloserver.silo.android.ui.screens.player.PlayerChip
import org.siloserver.silo.android.ui.screens.player.PlayerChrome
import org.siloserver.silo.android.ui.screens.player.PlayerMenu
import org.siloserver.silo.android.ui.screens.player.PlayerMenuPresentation
import org.siloserver.silo.android.ui.screens.player.PlayerSheetDivider
import org.siloserver.silo.android.ui.screens.player.PlayerSheetHeader
import org.siloserver.silo.android.ui.screens.player.PlayerType
import org.siloserver.silo.android.ui.screens.player.calculateTabletopPlayerPaneLayout
import org.siloserver.silo.android.ui.screens.player.playerMenuPresentationFor
import org.siloserver.silo.android.ui.screens.player.rememberPlayerMenuController
import org.siloserver.silo.android.ui.screens.player.rememberTabletopPlayerPosture
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveSearchQuery
import org.siloserver.silo.common.livetv.LocalLiveNames
import org.siloserver.silo.common.livetv.MultiviewSources
import org.siloserver.silo.common.livetv.displayName
import org.siloserver.silo.common.livetv.liveNamesFor
import org.siloserver.silo.common.livetv.sportsDisplayText

private enum class PickerTab(val empty: Int) {
    Group(R.string.phone_live_no_channels),
    Favorites(R.string.phone_live_empty_favorites),
    Recents(R.string.phone_live_empty_recent),
}

@Composable
internal fun PhoneMultiviewPicker(
    catalog: PhoneLiveCatalog,
    sources: MultiviewSources,
    initialPlaylist: String,
    playing: List<LiveChannel>,
    replacing: ChannelKey?,
    visit: PhoneSportsVisit,
    hideScores: Boolean,
    delayed: Boolean,
    onSelect: (LiveChannel) -> Unit,
    onEvent: (LiveChannel) -> Unit,
    onDismiss: () -> Unit,
) {
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var events by remember(visit) { mutableStateOf(false) }
    var selected by remember(initialPlaylist) { mutableStateOf(initialPlaylist) }
    val playlist = selected.takeIf { it in sources.keys } ?: sources.keys.firstOrNull()
    if (playlist == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    DisposableEffect(playlist) {
        sources.load(playlist)
        onDispose { sources.load(null) }
    }
    val guide = sources.guide(playlist)
    val lineup = sources.lineup(playlist)
    val occupied = sources.occupiedChannels(playlist, playing)
    // Clearing a verified limit must never invalidate a split already using that subscription.
    val allowLimit = replacing == null && occupied.size < 2
    var editingLimit by remember(playlist) { mutableStateOf(false) }
    // A single Favorite or search result may be the entire current
    // group. Never strand the viewer with just the already playing row.
    val all = guide.catalog.orEmpty()
    val groups = catalog.groups(playlist)
    val offerCurrent = !lineup.allChannels && lineup.group.isNotEmpty() && lineup.group.size != all.size
    fun inUse(channel: LiveChannel) = occupied.any { it.id == channel.id }
    // A combined list or a search may not be a whole provider group. Keep that
    // shortcut, but don't duplicate a named group in the chooser.
    val original = remember(groups, lineup.group, offerCurrent) {
        val id = lineup.group.firstOrNull()?.groupId
        groups.firstOrNull { candidate ->
            offerCurrent && candidate.group.id == id && candidate.channels.size == lineup.group.size &&
                lineup.group.all { it.groupId == id }
        }
    }
    // This key belongs to the open picker. Never navigate the main guide to browse a tile.
    var groupKey by remember(playlist) {
        val exhausted = lineup.group.size <= occupied.size && lineup.group.all(::inUse)
        mutableStateOf(if (!offerCurrent || (exhausted && all.size > lineup.group.size)) AllChannels else null)
    }
    val entry = groups.firstOrNull { it.browseKey == groupKey }
    val showAll = groupKey == AllChannels || (entry == null && !offerCurrent)
    val chooseGroup = offerCurrent || groups.isNotEmpty()
    var choosing by remember(playlist) { mutableStateOf(false) }
    var tab by remember(playlist) { mutableStateOf(PickerTab.Group) }
    var query by remember(playlist, tab, groupKey) { mutableStateOf<String?>(null) }
    val selectedGroup = entry.takeIf { tab == PickerTab.Group }
    var retry by remember(selectedGroup) { mutableIntStateOf(0) }
    var failed by remember(selectedGroup, retry) { mutableStateOf(false) }
    var fetching by remember(selectedGroup, retry) { mutableStateOf(selectedGroup?.channels?.isEmpty() == true) }
    LaunchedEffect(selectedGroup, retry) {
        if (selectedGroup != null && fetching) try {
            catalog.loadGroup(selectedGroup)
        } catch (_: IOException) {
            failed = true
        } finally {
            fetching = false
        }
    }
    val sourceRows = when (tab) {
        PickerTab.Group -> if (showAll) all else selectedGroup?.channels ?: lineup.group
        PickerTab.Favorites -> catalog.favoriteChannels(playlist)
        PickerTab.Recents -> lineup.recent
    }
    val order = when {
        selectedGroup != null -> PhoneChannelOrder(playlist, "group-${selectedGroup.group.id}")
        tab == PickerTab.Group && showAll -> PhoneChannelOrder(playlist, AllChannels)
        tab == PickerTab.Favorites -> PhoneChannelOrder(playlist, FavoriteChannels)
        else -> null // The original list is already ordered. Recents follow watch history.
    }
    val channels = rememberOrderedChannels(catalog, order, sourceRows)
    val loading = fetching || (sourceRows.isNotEmpty() && channels.isEmpty()) ||
        (tab == PickerTab.Group && showAll && guide.catalog == null && guide.catalogProblem == null)
    val groupNames = liveNamesFor(playlist).groups
    val allName = groupNames[AllChannels] ?: stringResource(R.string.phone_live_all)
    val groupName = when {
        tab != PickerTab.Group && chooseGroup -> stringResource(R.string.phone_mv_groups)
        showAll -> allName
        else -> (entry ?: original)?.let { it.title() } ?: stringResource(R.string.phone_mv_picker_group)
    }
    val scroll = remember(playlist, tab, groupKey, query?.trim()) { LazyListState() }
    val fallback = stringResource(CommonR.string.sports_channel_fallback)
    PickerMenu(onDismiss) { compact, dismiss, accepting ->
        if (events) {
            SideEffect { visit.guide.protectScores(delayed) }
            PhoneSportsGuide(
                visit, sources.sportsSources,
                onBack = { visit.guide.closeDetails(); events = false },
                feedProblem = { sources.eventProblem(it, playing, replacing) },
                // A local recheck can complete during the dismiss animation,
                // before the sheet has unmounted and canceled its coroutine.
                play = {
                    // PiP stays STARTED. Check the host synchronously while Compose
                    // catches up with Home during selection of the first extra tile.
                    if (accepting() && lifecycle.currentState == Lifecycle.State.RESUMED &&
                        activity?.isInPictureInPictureMode != true) onEvent(it)
                },
            )
            return@PickerMenu
        }
        val filtering = query
        if (filtering == null) {
            PlayerSheetHeader(
                title = stringResource(if (replacing != null) R.string.phone_mv_picker_change else R.string.phone_mv_picker_add),
                onDismiss = dismiss,
            )
        } else {
            ChannelFilter(sources.name(playlist), filtering, onChange = { query = it }, onBack = { query = null })
        }
        val filters: @Composable () -> Unit = {
            if (filtering == null) {
                PlaylistBar(sources, playlist, allowLimit, onPlaylist = { selected = it },
                    onLimit = { editingLimit = true }, onSearch = { query = "" })
                ChannelTabs(tab, groupName, groupNames[FavoriteChannels], chooseGroup, onEvents = {
                    visit.guide.protectScores(delayed)
                    events = true
                }) {
                    if (it == PickerTab.Group && chooseGroup) choosing = true
                    else tab = it
                }
                PlayerSheetDivider()
            }
        }
        // In short split-screen windows let the filters scroll out of the way.
        if (!compact) filters()
        key(playlist, tab, groupKey, filtering?.trim()) {
            val term = filtering.orEmpty().trim()
            val rows = if (term.isEmpty()) channels else filteredRows(channels, term, hideScores)
            LazyColumn(Modifier.weight(1f).fillMaxWidth().imePadding(), state = scroll) {
                if (compact && filtering == null) item { filters() }
                when {
                    loading || rows == null -> item {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = PlayerChrome.Accent)
                    }
                    rows.isEmpty() -> item {
                        val message = when {
                            failed || (tab == PickerTab.Group && guide.catalogProblem != null) ->
                                R.string.phone_live_group_unavailable
                            term.isNotEmpty() -> R.string.phone_live_empty_search
                            else -> tab.empty
                        }
                        Text(stringResource(message), Modifier.padding(20.dp), style = PlayerType.RowTitle)
                        if (failed) TextButton(onClick = { retry++ }, modifier = Modifier.padding(horizontal = 12.dp)) {
                            Text(stringResource(CommonR.string.common_retry), color = PlayerChrome.Accent)
                        }
                    }
                    else -> items(rows, key = { it.key }) { channel ->
                        val enabled = !inUse(channel)
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled, role = Role.Button) { onSelect(channel) }
                                .heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            PhoneChannelLogo(channel, guide, Modifier.size(34.dp))
                            Text(channel.displayName.sportsDisplayText(hideScores, fallback), Modifier.weight(1f), style = PlayerType.RowTitle,
                                color = if (enabled) PlayerChrome.Paper else PlayerChrome.Graphite,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (!enabled) PlayerChip(stringResource(R.string.phone_mv_picker_playing))
                        }
                    }
                }
            }
        }
    }
    if (choosing) {
        GroupChooser(
            groups = groups,
            allName = allName,
            includeCurrent = offerCurrent && original == null,
            selected = if (showAll) AllChannels else (entry ?: original)?.browseKey,
            onDismiss = { choosing = false },
            onSelect = {
                groupKey = it
                tab = PickerTab.Group
                choosing = false
            },
        )
    }
    if (editingLimit && allowLimit) PhoneMultiviewLimit(sources, playlist, playing) { editingLimit = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickerMenu(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(compact: Boolean, dismiss: () -> Unit, accepting: () -> Boolean) -> Unit,
) {
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val tabletop = rememberTabletopPlayerPosture(LocalActivity.current)?.let {
        calculateTabletopPlayerPaneLayout(0, window.height, it.foldBounds.top, it.foldBounds.bottom,
            foldGuardPx = with(density) { 8.dp.roundToPx() })
    }
    val height = (tabletop?.controlsHeightPx ?: window.height) / density.density
    val fold = rememberMultiviewFold()
    val spine = fold?.takeIf { it.height > it.width && it.right in 1 until window.width }
    val presentation = if (spine != null) PlayerMenuPresentation.Docked
        else playerMenuPresentationFor(window.width / density.density, height, tabletopMode = tabletop != null)
    CompositionLocalProvider(LocalPlayerMenuPresentation provides presentation) {
        val menu = rememberPlayerMenuController(onDismiss)
        // A book posture can have a narrower pane than the docked menu's
        // normal minimum width. Keep its controls to one side of the fold.
        val pane = if (spine == null) Modifier else Modifier.fillMaxSize()
            .pointerInput(menu) { detectTapGestures { menu.dismiss() } }
            .absolutePadding(left = with(density) { spine.right.toDp() } + 8.dp)
        Box(pane.windowInsetsPadding(WindowInsets.systemBars)) {
            PlayerMenu(menu, tabletopPaneHeight = tabletop?.let { height.dp }) {
                content(height < 300f, { menu.dismiss() }) {
                    when (presentation) {
                        PlayerMenuPresentation.Sheet -> menu.sheetState.targetValue != SheetValue.Hidden
                        PlayerMenuPresentation.Docked -> menu.panelState.targetState
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistBar(
    sources: MultiviewSources,
    playlist: String,
    allowLimit: Boolean,
    onPlaylist: (String) -> Unit,
    onLimit: () -> Unit,
    onSearch: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val choose = sources.keys.size > 1
    val compact = LocalDensity.current.fontScale > 1.3f || LocalWindowInfo.current.containerSize.width <
        with(LocalDensity.current) { 300.dp.roundToPx() }
    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Row(
                Modifier.then(if (choose) Modifier.clickable(role = Role.Button) { open = true } else Modifier)
                    .heightIn(min = 48.dp).padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(sources.name(playlist), Modifier.weight(1f, fill = false), style = PlayerType.PillLabel,
                    color = PlayerChrome.Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (choose) Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.phone_live_pick_playlist),
                    tint = PlayerChrome.Accent)
            }
            DropdownMenu(open, { open = false }) {
                for (key in sources.keys) DropdownMenuItem(
                    text = { Text(sources.name(key), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.semantics { selected = key == playlist },
                    trailingIcon = { if (key == playlist) Icon(Icons.Rounded.Check, null) },
                    onClick = { open = false; onPlaylist(key) },
                )
            }
        }
        if (allowLimit) {
            val value = sources.guide(playlist).verifiedConnections?.toString() ?: stringResource(CommonR.string.player_versions_auto)
            PlayerActionPill(Icons.Rounded.Tune, stringResource(R.string.phone_mv_picker_limit, value), onLimit,
                showLabel = !compact)
        }
        IconButton(onClick = onSearch) {
            Icon(Icons.Rounded.Search, stringResource(R.string.phone_mv_picker_filter), tint = PlayerChrome.Accent)
        }
    }
}

@Composable
private fun GroupChooser(
    allName: String,
    groups: List<PhonePlaylistGroup>,
    includeCurrent: Boolean,
    selected: String?,
    onDismiss: () -> Unit,
    onSelect: (String?) -> Unit,
) {
    // A separate window handles Back before the portrait bottom sheet and
    // preserves the current channel list's scroll position if dismissed.
    MultiviewDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.phone_live_group_title)) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().selectableGroup()) {
                item {
                    GroupOption(allName, selected == AllChannels) { onSelect(AllChannels) }
                }
                if (includeCurrent) item {
                    GroupOption(stringResource(R.string.phone_mv_picker_group), selected == null) { onSelect(null) }
                }
                items(groups, key = { it.browseKey }) { group ->
                    GroupOption(group.title(), selected == group.browseKey) { onSelect(group.browseKey) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(CommonR.string.common_cancel)) }
        },
    )
}

@Composable
private fun GroupOption(name: String, current: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(current, role = Role.RadioButton, onClick = onClick)
        .heightIn(min = 52.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(name, Modifier.weight(1f), style = PlayerType.RowTitle, maxLines = 2, overflow = TextOverflow.Ellipsis,
            color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        if (current) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun ChannelTabs(
    selected: PickerTab,
    groupName: String,
    favoritesName: String?,
    choose: Boolean,
    onEvents: () -> Unit,
    onSelect: (PickerTab) -> Unit,
) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 10.dp)) {
        for (tab in PickerTab.entries) {
            val active = tab == selected
            val label = when (tab) {
                PickerTab.Group -> groupName
                PickerTab.Favorites -> favoritesName ?: stringResource(R.string.phone_live_favorites)
                PickerTab.Recents -> stringResource(R.string.phone_mv_picker_recent)
            }
            val color = if (active) PlayerChrome.Ink else PlayerChrome.Graphite
            Box(Modifier.selectable(active, role = Role.Tab) { onSelect(tab) }.heightIn(min = 48.dp),
                contentAlignment = Alignment.Center) {
                Row(Modifier.background(if (active) PlayerChrome.FocusFill else Color.Transparent,
                    CircleShape).padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.widthIn(max = 160.dp), style = PlayerType.Segment,
                        color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (tab == PickerTab.Group && choose) Icon(Icons.Rounded.KeyboardArrowDown,
                        stringResource(R.string.phone_live_group_title), Modifier.size(18.dp), tint = color)
                }
            }
            if (tab == PickerTab.Group) {
                Row(
                    Modifier.clickable(role = Role.Button, onClick = onEvents).heightIn(min = 48.dp)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(Icons.Rounded.EmojiEvents, null, Modifier.size(17.dp), tint = PlayerChrome.Accent)
                    Text(stringResource(CommonR.string.sports_live_events), style = PlayerType.Segment,
                        color = PlayerChrome.Accent, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun ChannelFilter(playlist: String, query: String, onChange: (String) -> Unit, onBack: () -> Unit) {
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    OutlinedTextField(
        query, onChange, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).focusRequester(focus),
        label = { Text(playlist, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        placeholder = { Text(stringResource(R.string.phone_mv_picker_filter), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        singleLine = true, shape = CircleShape,
        leadingIcon = { IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(CommonR.string.common_back))
        } },
        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onChange("") }) {
            Icon(Icons.Rounded.Close, stringResource(CommonR.string.search_clear))
        } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { manager.clearFocus() }),
    )
    LaunchedEffect(focus) { focus.requestFocus() }
}

// Filter only the current tab, without starting guide or subscription requests.
@Composable
private fun filteredRows(channels: List<LiveChannel>, term: String, hideScores: Boolean): List<LiveChannel>? {
    val names = LocalLiveNames.current?.byPlaylist.orEmpty()
    val rows by produceState<List<LiveChannel>?>(null, channels, term, hideScores, names) {
        value = null
        value = withContext(Dispatchers.Default) {
            val query = LiveSearchQuery(term)
            channels.filter { channel ->
                ensureActive()
                names[channel.playlist]?.channels?.get(channel.id)?.let { query.matches(it.sportsDisplayText(hideScores)) } == true ||
                    query.matches(channel.name.sportsDisplayText(hideScores)) ||
                    channel.originalName?.let { query.matches(it.sportsDisplayText(hideScores)) } == true
            }
        }
    }
    return rows
}
