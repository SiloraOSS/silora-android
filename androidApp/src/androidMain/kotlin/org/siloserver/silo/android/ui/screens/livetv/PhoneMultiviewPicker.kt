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
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveSearchQuery
import org.siloserver.silo.common.livetv.MultiviewSources

private enum class PickerTab(val empty: Int) {
    Group(R.string.phone_live_no_channels),
    All(R.string.phone_live_no_channels),
    Favorites(R.string.phone_live_empty_favorites),
    Recents(R.string.phone_live_empty_recent),
}

@Composable
internal fun PhoneMultiviewPicker(
    sources: MultiviewSources,
    initialPlaylist: String,
    playing: List<LiveChannel>,
    replacing: Boolean,
    onSelect: (LiveChannel) -> Unit,
    onDismiss: () -> Unit,
) {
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
    val allowLimit = !replacing && occupied.size < 2
    var editingLimit by remember(playlist) { mutableStateOf(false) }
    // A single Favorite or search result may be the entire current
    // group. Never strand the viewer with just the already playing row.
    val catalog = guide.catalog.orEmpty()
    val offerAll = !lineup.allChannels && catalog.size > lineup.group.size
    fun inUse(channel: LiveChannel) = occupied.any { it.id == channel.id }
    var tab by remember(playlist, offerAll) {
        val exhausted = lineup.group.size <= occupied.size && lineup.group.all(::inUse)
        mutableStateOf(if (offerAll && exhausted) PickerTab.All else PickerTab.Group)
    }
    var query by remember(playlist, tab) { mutableStateOf<String?>(null) }
    val channels = when (tab) {
        PickerTab.Group -> lineup.group
        PickerTab.All -> catalog
        PickerTab.Favorites -> lineup.favorites
        PickerTab.Recents -> lineup.recent
    }
    PickerMenu(onDismiss) { compact, dismiss ->
        val filtering = query
        if (filtering == null) {
            PlayerSheetHeader(
                title = stringResource(if (replacing) R.string.phone_mv_picker_change else R.string.phone_mv_picker_add),
                onDismiss = dismiss,
            )
        } else {
            ChannelFilter(sources.name(playlist), filtering, onChange = { query = it }, onBack = { query = null })
        }
        val filters: @Composable () -> Unit = {
            if (filtering == null) {
                PlaylistBar(sources, playlist, allowLimit, onPlaylist = { selected = it },
                    onLimit = { editingLimit = true }, onSearch = { query = "" })
                ChannelTabs(tab, lineup.allChannels, offerAll) { tab = it }
                PlayerSheetDivider()
            }
        }
        // In short split-screen windows let the filters scroll out of the way.
        if (!compact) filters()
        key(playlist, tab, filtering?.trim()) {
            val term = filtering.orEmpty().trim()
            val rows = if (term.isEmpty()) channels else filteredRows(channels, term)
            val loading = lineup.loading && tab == PickerTab.Group
            LazyColumn(Modifier.weight(1f).fillMaxWidth().imePadding()) {
                if (compact && filtering == null) item { filters() }
                when {
                    loading || rows == null -> item {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = PlayerChrome.Accent)
                    }
                    rows.isEmpty() -> item {
                        val message = when {
                            tab == PickerTab.Group && guide.catalogProblem != null -> R.string.phone_live_group_unavailable
                            term.isNotEmpty() -> R.string.phone_live_empty_search
                            else -> tab.empty
                        }
                        Text(stringResource(message), Modifier.padding(20.dp), style = PlayerType.RowTitle)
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
                            Text(channel.name, Modifier.weight(1f), style = PlayerType.RowTitle,
                                color = if (enabled) PlayerChrome.Paper else PlayerChrome.Graphite,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (!enabled) PlayerChip(stringResource(R.string.phone_mv_picker_playing))
                        }
                    }
                }
            }
        }
    }
    if (editingLimit && allowLimit) PhoneMultiviewLimit(sources, playlist, playing) { editingLimit = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickerMenu(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(compact: Boolean, dismiss: () -> Unit) -> Unit,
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
                content(height < 300f) { menu.dismiss() }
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
                compact = compact)
        }
        IconButton(onClick = onSearch) {
            Icon(Icons.Rounded.Search, stringResource(R.string.phone_mv_picker_filter), tint = PlayerChrome.Accent)
        }
    }
}

@Composable
private fun ChannelTabs(selected: PickerTab, all: Boolean, offerAll: Boolean, onSelect: (PickerTab) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 10.dp)) {
        for (tab in PickerTab.entries) {
            if (tab == PickerTab.All && !offerAll) continue
            val active = tab == selected
            val label = when (tab) {
                PickerTab.Group -> if (all) R.string.phone_live_all else R.string.phone_mv_picker_group
                PickerTab.All -> R.string.phone_live_all
                PickerTab.Favorites -> R.string.phone_live_favorites
                PickerTab.Recents -> R.string.phone_mv_picker_recent
            }
            Box(Modifier.selectable(active, role = Role.Tab) { onSelect(tab) }.heightIn(min = 48.dp),
                contentAlignment = Alignment.Center) {
                Text(stringResource(label), Modifier.background(if (active) PlayerChrome.FocusFill else Color.Transparent,
                    CircleShape).padding(horizontal = 12.dp, vertical = 7.dp), style = PlayerType.Segment,
                    color = if (active) PlayerChrome.Ink else PlayerChrome.Graphite)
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
private fun filteredRows(channels: List<LiveChannel>, term: String): List<LiveChannel>? {
    val rows by produceState<List<LiveChannel>?>(null, channels, term) {
        value = null
        value = withContext(Dispatchers.Default) {
            val query = LiveSearchQuery(term)
            channels.filter { channel ->
                ensureActive()
                query.matches(channel.name) || channel.originalName?.let(query::matches) == true
            }
        }
    }
    return rows
}
