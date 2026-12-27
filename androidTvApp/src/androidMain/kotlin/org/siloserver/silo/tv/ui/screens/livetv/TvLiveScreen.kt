package org.siloserver.silo.tv.ui.screens.livetv

import org.siloserver.silo.tv.dvr.DvrPage

import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelGroupLayout
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LIVE_HISTORY_LIMIT
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.LiveNames
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.LiveTvStorageFailure
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.LocalLiveNames
import org.siloserver.silo.common.livetv.MultiviewSources
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.ProviderFailure
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.ProviderProblem
import org.siloserver.silo.common.livetv.ReplayRequest
import org.siloserver.silo.common.livetv.SportsGuideState
import org.siloserver.silo.common.livetv.hideSportsScores
import org.siloserver.silo.common.livetv.liveNamesFor
import org.siloserver.silo.common.livetv.sportsDisplayName
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.livetv.inGuideOrder
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveGuideOptions
import org.siloserver.silo.tv.data.preferences.LiveTvShortcutAction
import org.siloserver.silo.tv.data.preferences.PlaylistLayout
import org.siloserver.silo.tv.data.preferences.TvRemoteButton
import org.siloserver.silo.tv.ui.components.TvDialog
import org.siloserver.silo.tv.ui.components.TvDialogAction
import org.siloserver.silo.tv.ui.components.TvNavigationGlowRadius
import org.siloserver.silo.tv.ui.components.TvNavigationSurface
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeButton
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeButtonKind
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeField
import org.siloserver.silo.tv.ui.components.tvImeAwareFieldContext
import org.siloserver.silo.tv.ui.focus.ApplyTvNavigationSoundPolicy
import org.siloserver.silo.tv.ui.focus.LocalTvNavigationSoundsMuted
import org.siloserver.silo.tv.ui.focus.playTvNavigationSound
import org.siloserver.silo.tv.ui.screens.player.ProvideTvPlayerChrome

private val LiveGuideOptions.previewWidth: Dp
    get() = if (twoLineNames) 288.dp else 304.dp

internal val LiveGuideOptions.standardPreview: Boolean
    get() = showPreview && !twoLineNames

private val StandardGuideTop = 19.dp
private val GuideEdge = 12.dp
private val LiveSideMargin = 48.dp
private val CategorySidebarWidth = 262.dp
private const val GROUP_FOCUS_DELAY_MS = 250L
internal const val ALL_CHANNELS_LIMIT = 10_000
private const val StartupLineupWaitMs = 5_000L

internal enum class GuidePanel { Grid, Categories, Navigation }

private sealed interface HistoryChange {
    data class Watched(val channel: LiveChannel) : HistoryChange
    data class Clear(val keys: Set<ChannelKey>) : HistoryChange
}

private suspend fun restoreCategory(key: String, sources: Map<String, PlaylistGuide>): Category? {
    val playlist = key.substringBefore(':').takeUnless { it == "global" }
    if (playlist != null && playlist !in sources) return null
    return when (val category = key.substringAfter(':')) {
        "favorites" -> Category.Favorites(playlist)
        "all" -> Category.All(playlist)
        else -> {
            val source = sources[playlist] ?: return null
            // LoadGuide publishes the disk cache before the provider response.
            snapshotFlow { source.groups != null || source.groupsProblem != null }.first { it }
            source.groups?.firstOrNull { "group-${it.id}" == category }?.let { Category.Group(source.key, it) }
        }
    }
}

// History is a profile-scoped bookmark, not proof the stream still exists.
// LoadGuide publishes the owning catalog from disk or the normal refresh.
// Never start a second refresh, wait for EPG, or substitute a similar row.
private suspend fun startupChannel(last: LiveChannel, source: PlaylistGuide): LiveChannel? {
    val rows = withTimeoutOrNull(StartupLineupWaitMs) {
        snapshotFlow { source.catalog }.first { it != null }
    } ?: return null
    return rows.firstOrNull { it.id == last.id }?.let(source.playlist::channel)
}

private suspend fun startupGroup(
    restored: Category?,
    channel: LiveChannel,
    favorites: Map<ChannelKey, String>,
    source: PlaylistGuide,
    store: LiveTvStore,
): Category {
    val favorite = channel.key in favorites
    // A saved group may be the last one browsed, even on a different playlist.
    if (restored?.playlist == null || restored.playlist == channel.playlist) {
        when (restored) {
            is Category.All -> return restored
            is Category.Favorites -> if (favorite) return restored
            is Category.Group -> {
                if (channel.groupId == restored.group.id) return restored
                // Some providers only supply membership in their per-group list.
                if (channel.groupId == null && store.cachedChannels(source.login, restored.group)
                        ?.any { it.id == channel.id } == true) return restored
            }
            else -> Unit
        }
    }
    return if (favorite) Category.Favorites(channel.playlist) else Category.All(channel.playlist)
}

@Composable
internal fun Category.title() = liveNamesFor(playlist).groups[localKey()] ?: defaultTitle()

@Composable
internal fun Category.defaultTitle() = when (this) {
    is Category.Favorites -> stringResource(R.string.live_tv_favorites)
    is Category.All -> stringResource(R.string.live_tv_all_channels)
    is Category.Group -> group.name
    is Category.Header -> name ?: stringResource(R.string.live_tv_all_playlists)
    is Category.Retry -> stringResource(R.string.live_tv_retry)
    Category.Playlists -> stringResource(R.string.live_tv_playlists)
    Category.Empty -> stringResource(R.string.live_tv_groups)
}

@Composable
internal fun TvLiveScreen(
    store: LiveTvStore,
    navigation: LiveNavigation,
    guide: LiveGuideOptions = LiveGuideOptions(),
    onExit: () -> Unit,
    liveShortcutFor: (TvRemoteButton) -> LiveTvShortcutAction = { LiveTvShortcutAction.Default },
    startFullscreen: Boolean = false,
    openProvider: (ProviderLogin) -> XtreamProvider = ProviderLogin::provider,
) {
    DvrHost(store, navigation = navigation) {
        LiveTvContent(store, navigation, guide, onExit, liveShortcutFor, startFullscreen, openProvider)
    }
}

@Composable
private fun LiveTvContent(
    store: LiveTvStore,
    navigation: LiveNavigation,
    guide: LiveGuideOptions,
    onExit: () -> Unit,
    liveShortcutFor: (TvRemoteButton) -> LiveTvShortcutAction,
    startFullscreen: Boolean,
    openProvider: (ProviderLogin) -> XtreamProvider,
) {
    val dvr = LocalDvr.current
    val names = remember(store) { LiveNames(store) }
    var playlists by remember { mutableStateOf<List<LivePlaylist>?>(null) }
    var sources by remember { mutableStateOf(emptyMap<String, PlaylistGuide>()) }
    var layouts by remember { mutableStateOf(emptyMap<String?, ChannelGroupLayout>()) }
    var managing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        error = null
        try {
            val saved = store.playlists()
            val enabled = saved.filter { it.enabled }.mapTo(mutableSetOf()) { it.key }
            if (startFullscreen && attempt == 0 && enabled.isEmpty()) {
                onExit()
                return@LaunchedEffect
            }
            layouts = store.groupLayouts(enabled)
            names.load(enabled)
            playlists = saved
            sources = buildMap {
                for (item in saved.filter { it.enabled }) {
                    try {
                        val guide = PlaylistGuide(item, openProvider(item.login), store)
                        guide.schedules.loadAssignments(item.key)
                        put(item.key, guide)
                    } catch (failure: ProviderFailure) {
                        error = failure.problem.messageId()
                    }
                }
            }
        } catch (_: LiveTvStorageFailure) {
            error = R.string.live_tv_storage_error
        }
    }
    androidx.compose.runtime.SideEffect { dvr?.sources = sources }
    LaunchedEffect(dvr, playlists) {
        if (playlists != null) dvr?.controls?.refreshAliases()
    }
    if (managing) {
        PlaylistManager(store, openProvider) {
            playlists = null
            sources = emptyMap()
            managing = false
            attempt++
        }
        return
    }
    val saved = playlists
    if (sources.isNotEmpty()) {
        CompositionLocalProvider(LocalLiveNames provides names) {
            LiveBrowser(store, sources, layouts, guide, navigation, onExit, liveShortcutFor,
                startFullscreen = startFullscreen && attempt == 0, onEdit = { managing = true })
        }
        return
    }
    val loadError = error
    if (saved == null && loadError == null) {
        GuideLoading()
        return
    }
    dvr?.shelf?.let { shelf ->
        dvr.Recordings(shelf, navigation)
        return
    }
    LiveColumn(stringResource(R.string.live_tv)) {
        if (dvr != null) {
            Button(onClick = { dvr.shelf = DvrShelf() }) { Text(stringResource(R.string.dvr_recordings)) }
        }
        when {
            saved == null -> {
                Text(stringResource(checkNotNull(loadError)))
                RetryButton { attempt++ }
            }
            saved.isEmpty() -> ProviderForm(null) { playlist ->
                val provider = openProvider(playlist.login)
                val setup = provider.playlistSetup()
                store.savePlaylists(saved, listOf(playlist))
                store.cacheSubscription(playlist, setup.subscription)
                store.cacheGroups(playlist.login, setup.groups)
                playlists = listOf(playlist)
                sources = mapOf(playlist.key to PlaylistGuide(playlist, provider, store, setup.groups))
            }
            else -> {
                val focus = remember { FocusRequester() }
                Text(stringResource(error ?: R.string.live_tv_no_enabled))
                Button(onClick = { managing = true }, modifier = Modifier.focusRequester(focus)) {
                    Text(stringResource(R.string.live_tv_playlists))
                }
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
        }
    }
}

// Hold onto the tuned lineup while the guide browses other categories.
private data class LiveTune(
    val lineup: List<LiveChannel>,
    val index: Int,
    val category: Category?,
    val fromSports: Boolean = false,
) {
    val channel get() = lineup[index]
    fun step(direction: Int, hidden: Set<ChannelKey>): LiveTune? {
        // A preview can outlive an edit to the group it was tuned from.
        var next = index
        repeat(lineup.size) {
            next = Math.floorMod(next + direction, lineup.size)
            if (lineup[next].key !in hidden) return copy(index = next, fromSports = fromSports && next == index)
        }
        return null
    }
}

private fun List<LiveChannel>.tuneFor(key: ChannelKey, category: Category?): LiveTune? {
    val index = indexOfFirst { it.key == key }
    return if (index < 0) null else LiveTune(this, index, category)
}

private data class GuideLineup(
    val category: Category,
    val channels: List<LiveChannel>?,
    val order: MutableState<List<ChannelKey>?>,
    val error: Int?,
    val sourceChannels: List<LiveChannel>?,
)

@Composable
private fun rememberGuideLineup(
    selected: Category,
    sources: Map<String, PlaylistGuide>,
    store: LiveTvStore,
    refreshes: PlaylistRefreshes,
    favorites: Map<ChannelKey, String>?,
    recalledChannel: LiveChannel?,
    hiddenChannels: Set<ChannelKey>,
    attempt: Int,
    loadGuideSettings: suspend () -> Unit,
): GuideLineup {
    val owner = sources[selected.playlist]
    val selectedGroup = (selected as? Category.Group)?.group
    var channels by remember { mutableStateOf<List<LiveChannel>?>(null) }
    val order = remember { mutableStateOf<List<ChannelKey>?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    val groupRevision = if (selectedGroup != null && owner != null)
        refreshes.revision(store, owner.playlist, PlaylistUpdate.Channels) else 0L
    LaunchedEffect(sources, selected, attempt, if (selectedGroup != null) owner?.catalog else null, groupRevision) {
        error = null
        try {
            loadGuideSettings()
            order.value = store.channelOrder(selected.playlist, selected.localKey())
            if (selectedGroup != null && owner != null) {
                val catalog = owner.catalog
                if (catalog != null && catalog.any { it.groupId == selectedGroup.id }) {
                    channels = catalog.filter { it.groupId == selectedGroup.id }.map(owner.playlist::channel)
                } else {
                    val saved = store.cachedChannels(owner.login, selectedGroup)
                    if (saved != null) channels = saved.map(owner.playlist::channel)
                    // Some Xtream servers omit category IDs from the full list.
                    if (catalog != null && owner.schedules.lineupIds != null &&
                        (saved == null || attempt != 0 || store.groupNeedsUpdate(owner.login, selectedGroup))) {
                        val fresh = owner.provider.channels(selectedGroup)
                        channels = fresh.map(owner.playlist::channel)
                        owner.groupLoaded(fresh)
                        store.cacheChannels(owner.login, selectedGroup, fresh)
                    }
                }
            }
        } catch (failure: ProviderFailure) {
            error = failure.problem.messageId()
        } catch (_: LiveTvStorageFailure) {
            error = R.string.live_tv_storage_error
        }
    }
    val included = if (owner == null) sources.values else listOf(owner)
    val sourceChannels = when (selected) {
        is Category.Favorites -> remember(favorites, selected) {
            favorites?.mapNotNull { (key, name) ->
                if (owner == null || key.playlist == owner.key) {
                    sources[key.playlist]?.playlist?.channel(LiveChannel(key.id, name))
                } else null
            }
        }
        is Category.All -> remember(selected, included.map { it.catalog }, recalledChannel, hiddenChannels) {
            allChannels(included, recalledChannel, hiddenChannels)
        }
        Category.Empty -> emptyList()
        else -> channels
    }
    val ordered = remember(sourceChannels, order.value, hiddenChannels) {
        val visible = if (selected is Category.All || hiddenChannels.isEmpty()) sourceChannels
            else sourceChannels?.filterNot { it.key in hiddenChannels }
        order.value?.let { visible?.inGuideOrder(it) }
    }
    return GuideLineup(selected, ordered, order, error, sourceChannels)
}

// The Live TV navigation entry outlives Settings and playlist edits. A new
// entry starts with default filters, even when the profile is unchanged.
private class LiveSportsVisit : ViewModel() {
    val session = SportsGuideState.Session()
}

// A trip to Settings can dispose the guide UI without losing the current tune.
private class LiveGuideVisit(first: String) : ViewModel() {
    val recalledChannel = mutableStateOf<LiveChannel?>(null)
    val expanded = mutableStateOf(setOf(first))
    val category = mutableStateOf<Category?>(null)
    val cursor = mutableStateOf(GuidePosition(clockSeconds()))
    val tuned = mutableStateOf<LiveTune?>(null)
    val replay = mutableStateOf<ReplayRequest?>(null)
    val fullscreen = mutableStateOf(false)
    val replayReturn = mutableStateOf<GuidePosition?>(null)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun LiveBrowser(
    store: LiveTvStore,
    sources: Map<String, PlaylistGuide>,
    initialLayouts: Map<String?, ChannelGroupLayout>,
    guide: LiveGuideOptions,
    navigation: LiveNavigation,
    onExit: () -> Unit,
    liveShortcutFor: (TvRemoteButton) -> LiveTvShortcutAction,
    startFullscreen: Boolean,
    onEdit: () -> Unit,
) {
    val dvr = LocalDvr.current
    val visitKey = remember(sources) {
        sources.values.joinToString("|") { store.visitKey(it.login) }
    }
    val visit = viewModel(key = visitKey) { LiveGuideVisit(sources.keys.first()) }
    var category by visit.category
    val cursor = visit.cursor
    val previousCursor = remember { mutableStateOf(cursor.value) }
    var tuned by visit.tuned
    var recalledChannel by visit.recalledChannel
    var expanded by visit.expanded
    var panel by remember { mutableStateOf(GuidePanel.Grid) }
    val navigationSoundView = LocalView.current
    var pendingPanelSound by remember { mutableStateOf<Pair<GuidePanel, FocusDirection>?>(null) }
    fun moveGuidePanel(target: GuidePanel, direction: FocusDirection) {
        if (panel != target) {
            pendingPanelSound = target to direction
            panel = target
        }
    }
    fun onGuidePanelFocused(target: GuidePanel) {
        val (destination, direction) = pendingPanelSound ?: return
        if (target == destination && panel == target) {
            pendingPanelSound = null
            navigationSoundView.playTvNavigationSound(direction)
        }
    }
    var searching by remember { mutableStateOf(false) }
    val sportsVisit = viewModel(key = store.sportsVisitKey) { LiveSportsVisit() }
    val sports = remember(sportsVisit, store) { SportsGuideState(sportsVisit.session) }
    var sportsOpen by remember(store) { mutableStateOf(false) }
    val shelf = dvr?.shelf
    val browsing = searching || sportsOpen || shelf != null
    val sportsList = rememberLazyListState()
    val categoriesOpen = panel != GuidePanel.Grid
    val manager = remember(sources) { GroupManagement() }
    var layouts by remember(sources) { mutableStateOf(initialLayouts) }
    val hiddenChannels = remember(layouts, sources) {
        buildSet {
            for (key in sources.keys) {
                for (id in layouts[key]?.hiddenChannels.orEmpty()) add(ChannelKey(key, id))
            }
        }
    }
    val groups by remember(sources, guide.showCombinedGroups) {
        derivedStateOf { ChannelGroups(sources, layouts, guide.showCombinedGroups) }
    }
    LaunchedEffect(categoriesOpen) { if (!categoriesOpen) manager.returnTo = null }
    val scope = rememberCoroutineScope()
    var saveFailed by remember { mutableStateOf(false) }
    var includeHiddenInSearch by remember(store) { mutableStateOf<Boolean?>(null) }
    val searchWrites = remember(store) { Mutex() }
    if (hiddenChannels.isNotEmpty() && includeHiddenInSearch == null) {
        LaunchedEffect(store) {
            includeHiddenInSearch = try {
                store.searchIncludesHiddenChannels()
            } catch (_: LiveTvStorageFailure) {
                saveFailed = true
                false
            }
        }
    }
    fun toggleSearchHidden() {
        val next = !(includeHiddenInSearch ?: return)
        includeHiddenInSearch = next
        // Save changes in order even if the viewer immediately backs out of Live TV.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                try {
                    searchWrites.withLock { store.saveSearchIncludesHiddenChannels(next) }
                } catch (_: LiveTvStorageFailure) {
                    saveFailed = true
                }
            }
        }
    }

    // A quick hold of Back can follow a group selection while its write is still in flight.
    // Write in order and keep only the latest pending destination.
    val categorySaves = remember(store) { Channel<String>(Channel.CONFLATED) }
    LaunchedEffect(categorySaves) {
        var saved: String? = null
        for (key in categorySaves) {
            if (key == saved) continue
            try {
                store.saveGuideCategory(key)
                saved = key
            } catch (_: LiveTvStorageFailure) {
                saveFailed = true
            }
        }
    }
    // Selecting a group updates the guide independently of moving focus into it.
    fun selectGroup(item: Category) {
        if (item != category) {
            recalledChannel = null
            previousCursor.value = cursor.value
            // Browse from the first row. Only reopenGuide follows the tune back from full screen.
            cursor.value = GuidePosition(clockSeconds())
        }
        if (item != Category.Empty) categorySaves.trySend(item.key())
        category = item
    }
    fun select(item: Category, enterGuide: Boolean = true) {
        when (item) {
            Category.Playlists -> onEdit()
            is Category.Header -> item.playlist?.let {
                expanded = if (item.expanded) expanded - it else expanded + it
            }
            is Category.Retry -> sources.getValue(item.playlist).catalogAttempt++
            else -> {
                selectGroup(item)
                if (enterGuide) panel = GuidePanel.Grid
            }
        }
    }
    var favorites by remember { mutableStateOf<Map<ChannelKey, String>?>(null) }
    fun visibleGroup(item: Category, anchor: ChannelKey?) =
        groups.resolve(item, anchor?.takeUnless { it in hiddenChannels }, favorites)
    var replay by visit.replay
    var fullscreen by visit.fullscreen
    var replayReturn by visit.replayReturn
    fun openFullscreen() {
        panel = GuidePanel.Grid
        // Freeze the guide time at entry. Seeking or continuing into the next recording
        // must not move the viewer's original place in history.
        replayReturn = cursor.value.takeIf { replay != null && it.freeScroll && it.time < clockSeconds() }
        fullscreen = true
    }
    // A visit retains the tuned lineup across Settings. Resolve only the current
    // row against the latest display rules, without retuning or remapping a large group.
    val tunedChannel = tuned?.channel?.takeIf { fullscreen || guide.showPreview }
        ?.let { sources.getValue(it.playlist).playlist.channel(it) }
    var banner by remember(fullscreen, tunedChannel?.key) { mutableStateOf(LiveBannerState()) }
    fun setReplay(request: ReplayRequest?, goLive: Boolean = false) {
        banner = banner.forPlaybackChange(replay, request, goLive)
        replay = request
    }
    fun clearReplay(goLive: Boolean = false) {
        setReplay(null, goLive)
        replayReturn = null
    }
    // Local playback removes the live reader below. In the library keep the tune
    // so Back can resume it through normal provider admission. A recording taking
    // over the reader explicitly clears the tune in onRecordingRelease instead.
    LaunchedEffect(dvr?.playback) {
        if (dvr?.playback != null && shelf == null) {
            fullscreen = false
            tuned = null
            clearReplay()
        }
    }
    val guideInteraction = remember { mutableIntStateOf(0) }
    val pageHold = remember { GuidePageHold() }
    val showLogos by rememberUpdatedState(guide.showLogos)
    val keepMultiviewPlaying by rememberUpdatedState(guide.keepMultiviewPlaying)
    val split = remember(sources, store) {
        MultiviewControls(LiveMultiview(scope), store, delayed = { sports.scoresProtected },
            primaryFromSports = { tuned?.fromSports == true },
            keepPlaying = { keepMultiviewPlaying },
            showLogos = { showLogos }, onStorageFailure = { saveFailed = true })
    }
    var pickerSource by remember(sources) { mutableStateOf<String?>(null) }
    var history by remember(sources) { mutableStateOf(emptyList<LiveChannel>()) }
    navigation.wake?.let { wake ->
        val matches by rememberUpdatedState<(LiveTvStartup) -> Boolean>({ destination ->
            store.identityCurrent && store.profileVisitKey == destination.profile &&
                fullscreen == destination.fullscreen && replay == null && !split.active &&
                !browsing && !categoriesOpen && !sports.scoresProtected &&
                (fullscreen || !cursor.value.freeScroll) &&
                tunedChannel != null && tunedChannel.key == history.firstOrNull { it.key !in hiddenChannels }?.key
        })
        DisposableEffect(wake) {
            val check: (LiveTvStartup) -> Boolean = { matches(it) }
            wake.matches = check
            onDispose { if (wake.matches === check) wake.matches = null }
        }
    }
    val historyChanges = remember(sources) { Channel<HistoryChange>(Channel.UNLIMITED) }
    val refreshes = playlistRefreshes()
    val refreshSession = playlistVisitSession()
    LaunchedEffect(refreshes, refreshSession, store, sources) {
        refreshes.beginVisit(store, sources.values.map { it.playlist }, refreshSession)
    }
    for (source in sources.values) key(source.key) {
        source.LoadGuide(store, refreshes) {
            val current = category
            searching || sportsOpen || split.browsingEvents || pickerSource == source.key ||
                current?.playlist == source.key || tuned?.channel?.playlist == source.key ||
                current == Category.All() ||
                (current == Category.Favorites() && favorites?.keys?.any { it.playlist == source.key } == true)
        }
    }
    val returning = remember(visit) { category != null }
    // A clear must run after earlier tunes and before the next one, even if
    // an encrypted preference write is still in flight.
    LaunchedEffect(sources) {
        try {
            history = store.recentChannels(sources.keys).map { sources.getValue(it.playlist).playlist.channel(it) }
        } catch (_: LiveTvStorageFailure) {
            // Playback remains usable if local history is unavailable.
        }
        if (category == null) {
            val saved = try {
                store.favorites(sources.keys).also { favorites = it }
            } catch (_: LiveTvStorageFailure) {
                emptyMap()
            }
            val recent = history.firstOrNull { it.key !in hiddenChannels }
            val last = if (startFullscreen && recent != null) {
                startupChannel(recent, sources.getValue(recent.playlist))
            } else recent
            val restored = try {
                store.guideCategory()?.let { key ->
                    when {
                        !startFullscreen -> restoreCategory(key, sources)
                        last != null && key.substringBefore(':') !in setOf("global", last.playlist) -> null
                        else -> withTimeoutOrNull(StartupLineupWaitMs) { restoreCategory(key, sources) }
                    }
                }
            } catch (_: LiveTvStorageFailure) {
                null
            }
            val requested = if (startFullscreen && last != null) {
                val owner = sources.getValue(last.playlist)
                try {
                    val group = startupGroup(restored, last, saved, owner, store)
                    if (!store.isCurrent(owner.playlist) || !store.identityCurrent ||
                        navigation.profileSelectionRequired?.value == true) {
                        onExit()
                        return@LaunchedEffect
                    }
                    group
                } catch (_: LiveTvStorageFailure) {
                    onExit()
                    return@LaunchedEffect
                }
            } else restored ?: when {
                last == null && saved.keys.all { it in hiddenChannels } -> Category.All()
                last == null || last.key in saved -> Category.Favorites()
                else -> Category.All(last.playlist)
            }
            val destination = visibleGroup(requested, last?.key)
            category = destination
            destination.playlist?.let { expanded = expanded + it }
            if (last != null) {
                cursor.value = GuidePosition(clockSeconds()).restoreLiveChannel(last.key)
                if (destination is Category.All && (destination.playlist == null || destination.playlist == last.playlist)) {
                    recalledChannel = last
                }
                if (startFullscreen) {
                    // Publish the initial live tune and full-screen state together, before
                    // composing the grid. The ordered lineup joins this same player below.
                    if (destination != restored && destination != Category.Empty) categorySaves.trySend(destination.key())
                    tuned = LiveTune(listOf(last), 0, destination)
                    openFullscreen()
                } else if (guide.showPreview) {
                    // The viewer may have browsed a different group without changing channels.
                    tuned = LiveTune(listOf(last), 0, null)
                }
            }
        }
        for (change in historyChanges) {
            when (change) {
                is HistoryChange.Watched -> {
                    history = (listOf(change.channel) + history).distinctBy { it.key }.take(LIVE_HISTORY_LIMIT)
                    try {
                        store.recordChannel(change.channel)
                    } catch (_: LiveTvStorageFailure) {
                        // Keep the session history available even if the TV cannot persist it.
                    }
                }
                is HistoryChange.Clear -> {
                    val previous = history
                    history = history.filterNot { it.key in change.keys }
                    try {
                        store.clearRecentChannels(change.keys)
                    } catch (_: LiveTvStorageFailure) {
                        history = previous
                        saveFailed = true
                    }
                }
            }
        }
    }
    val selected = category
    if (selected == null) {
        GuideLoading()
        return
    }
    var editor by remember(selected) { mutableStateOf<GuideEditor?>(null) }
    var helpDismissed by remember(store) { mutableStateOf<Boolean?>(null) }
    var helpRequested by remember(selected) { mutableStateOf(false) }
    var confirmChanges by remember(selected) { mutableStateOf(false) }
    var attempt by remember(selected) { mutableIntStateOf(0) }
    var updating by remember { mutableStateOf(false) }
    val activeRows = key(selected) {
        rememberGuideLineup(selected, sources, store, refreshes, favorites, recalledChannel, hiddenChannels, attempt) {
            if (helpDismissed == null) helpDismissed = store.guideHelpDismissed()
            if (favorites == null) favorites = store.favorites(sources.keys)
        }
    }
    val lineup = editor?.channels ?: activeRows.channels
    // Keep the last grid visible through a quick channel-order read. Closing the
    // sidebar always exposes the selected group, even if it is still loading.
    val displayedRows = if (categoriesOpen && guide.changeGroupsOnFocus) {
        val visible by produceState(activeRows, activeRows) {
            if (activeRows.channels == null && activeRows.error == null) delay(GROUP_FOCUS_DELAY_MS)
            value = activeRows
        }
        visible
    } else activeRows
    val displayed = displayedRows.category
    val owner = sources[displayed.playlist]
    val included = if (owner == null) sources.values else listOf(owner)
    val gridChannels = editor?.channels ?: displayedRows.channels
    val gridCursor = if (displayed == selected) cursor else previousCursor
    val error = displayedRows.error
    val allHidden = gridChannels?.isEmpty() == true && when (displayed) {
        is Category.All -> included.any { !it.catalog.isNullOrEmpty() }
        else -> !displayedRows.sourceChannels.isNullOrEmpty()
    }
    fun manageVisibility(anchor: ChannelKey?) {
        if (updating || selected != displayed) return
        val rows = when (displayed) {
            is Category.All -> allChannels(included, recalledChannel, hiddenChannels, includeHidden = true)
            else -> displayedRows.sourceChannels
        }
        if (rows.isNullOrEmpty()) return
        editor = GuideEditor.Visibility(rows.inGuideOrder(displayedRows.order.value.orEmpty()), anchor, hiddenChannels)
    }
    // History doesn't store group membership. Check the owning playlist's current
    // catalog before switching groups for a recent channel or a Sports Guide feed.
    fun tuneInProviderGroup(key: ChannelKey): LiveTune? {
        if (key in hiddenChannels) return null
        val source = sources[key.playlist] ?: return null
        val row = source.catalog?.firstOrNull { it.id == key.id } ?: return null
        val group = source.groups?.firstOrNull { it.id == row.groupId } ?: return null
        val destination = Category.Group(source.key, group)
        if (!groups.shown(destination)) return null
        select(destination)
        expanded = expanded + source.key
        // Start immediately while the guide loads the group's saved channel order.
        return LiveTune(listOf(source.playlist.channel(row)), 0, destination)
    }
    fun playSelection(channel: LiveChannel, program: GuideProgram? = null, fromSports: Boolean = false) {
        val active = lineup?.tuneFor(channel.key, selected)
        val sportsTune = if (fromSports && active?.category !is Category.Group) {
            tuneInProviderGroup(channel.key)
        } else null
        tuned = (sportsTune ?: active ?: LiveTune(listOf(channel), 0, null)).copy(fromSports = fromSports)
        setReplay(program?.let { ReplayRequest(it) })
        // An explicitly included feed can play without creating a hidden guide cursor.
        if (channel.key !in hiddenChannels) {
            val now = clockSeconds()
            cursor.value = if (program != null && program.end <= now) {
                GuidePosition(program.start, channelKey = channel.key, followNow = false, freeScroll = true)
            } else GuidePosition(now, channelKey = channel.key)
        }
        openFullscreen()
    }
    fun fallbackGroup(current: LiveTune): Category? {
        val key = current.channel.key
        if (key in hiddenChannels) return null
        // Stream IDs alone can point to a different feed on another playlist.
        if (lineup === current.lineup || lineup.orEmpty().any { it.key == key }) return null
        // A history tune may have no group, or the viewer may have removed a favorite.
        val origin = current.category?.takeUnless {
            (it == selected && lineup != null) ||
                (it is Category.Favorites && favorites != null && key !in favorites.orEmpty())
        }
        val preferred = origin ?: if (key in favorites.orEmpty()) Category.Favorites(key.playlist)
            else Category.All(key.playlist)
        return visibleGroup(preferred, key).takeUnless { it == selected }
    }
    fun expandPreview() {
        val current = tuned ?: return
        // A restart may happen before Back reopens the guide. Save the destination
        // without moving the cursor, changing the tune or consuming replay history.
        fallbackGroup(current)?.let { categorySaves.trySend(it.key()) }
        openFullscreen()
    }
    fun reopenGuide() {
        val current = tuned
        val history = replayReturn
        val position = history ?: cursor.value.pinned(clockSeconds())
        replayReturn = null
        if (current == null || current.channel.key in hiddenChannels) {
            cursor.value = position
            return
        }
        val channel = current.channel
        val destination = fallbackGroup(current)
        if (destination != null) {
            select(destination)
            if (destination is Category.All) recalledChannel = channel
            destination.playlist?.let { expanded = expanded + it }
        } else if (current.category != selected && selected != Category.Empty) {
            // Channel surfing may have brought the tune back into the browsed group.
            categorySaves.trySend(selected.key())
        }
        cursor.value = position.restoreLiveChannel(channel.key)
    }
    // The navigation entry survives a trip to Settings. Re-anchor once on return,
    // never on a schedule refresh or while the viewer browses another row.
    LaunchedEffect(visit, guide.showCombinedGroups) {
        val destination = visibleGroup(selected, tuned?.channel?.key ?: cursor.value.channelKey)
        if (destination != selected) {
            category = destination
            destination.playlist?.let { expanded = expanded + it }
            recalledChannel = tuned?.channel?.takeIf { destination is Category.All }
        } else if (returning && !fullscreen) reopenGuide()
    }
    // If every built-in view is hidden, a cold start can precede the first cached group.
    LaunchedEffect(groups) {
        if (category == Category.Empty) {
            val next = visibleGroup(Category.Empty, tuned?.channel?.key)
            if (next != Category.Empty) {
                category = next
                next.playlist?.let { expanded = expanded + it }
            }
        }
    }
    LaunchedEffect(guide.showPreview) {
        if (!guide.showPreview && !fullscreen) {
            tuned = null
            clearReplay()
        }
    }
    val fromCatalog = displayed is Category.All || displayed is Category.Group
    val problem = error ?: if (fromCatalog) {
        when {
            included.all { it.catalogProblem != null } -> included.first().catalogProblem?.messageId()
            included.any { it.catalogProblem != null } && !gridChannels.isNullOrEmpty() -> R.string.live_tv_provider_error
            else -> null
        }
    } else null
    fun retry() {
        if (fromCatalog && error == null) {
            included.filter { it.catalogProblem != null }.forEach { it.catalogAttempt++ }
        } else attempt++
    }
    fun closeEditor(saved: Boolean = false) {
        (editor as? GuideEditor.Visibility)?.returnChannel(saved)?.let { key ->
            cursor.value = cursor.value.copy(channelKey = key)
        }
        editor = null
    }
    fun saveChanges(change: suspend () -> Unit) {
        if (updating) return
        updating = true
        scope.launch {
            try {
                change()
                closeEditor(saved = true)
            } catch (_: LiveTvStorageFailure) {
                saveFailed = true
            } finally {
                updating = false
            }
        }
    }
    fun saveGroups(changes: Map<String?, ChannelGroupLayout>, highlighted: Category) {
        if (changes.isEmpty()) {
            manager.returnTo = manager.editor?.start
            manager.editor = null
            return
        }
        saveChanges {
            store.saveGroupLayouts(changes)
            layouts = layouts + changes
            val next = visibleGroup(selected, tuned?.channel?.key ?: cursor.value.channelKey)
            if (next.key() != selected.key()) {
                selectGroup(next)
                next.playlist?.let { expanded = expanded + it }
            }
            if (manager.editor != null) highlighted.playlist?.let { expanded = expanded + it }
            manager.returnTo = groups.focusAfterEdit(highlighted)
            manager.editor = null
        }
    }
    suspend fun saveVisibility(changed: Set<ChannelKey>) {
        val updates = buildMap<String?, ChannelGroupLayout> {
            for ((playlist, keys) in changed.groupBy { it.playlist }) {
                val layout = groups.layout(playlist)
                val ids = layout.hiddenChannels.toMutableSet()
                for (key in keys) if (!ids.add(key.id)) ids.remove(key.id)
                put(playlist, layout.copy(hiddenChannels = ids))
            }
        }
        store.saveGroupLayouts(updates)
        layouts = layouts + updates
    }
    fun finishEdit(draft: GuideEditor) {
        when (draft) {
            is GuideEditor.Toggle -> {
                if (draft.changes.isEmpty()) closeEditor() else confirmChanges = true
            }
            is GuideEditor.Reorder -> when {
                draft.moving -> draft.select()
                !draft.changed -> editor = null
                else -> saveChanges {
                    activeRows.order.value = store.saveChannelOrder(selected.playlist, selected.localKey(), draft.channels,
                        hiddenChannels)
                    // Channel keys should follow this order if the preview came from this group.
                    val current = tuned
                    if (current != null && current.category == selected) {
                        val moved = draft.channels.indexOfFirst { it.key == current.channel.key }
                        if (moved >= 0) tuned = LiveTune(draft.channels.toList(), moved, selected)
                    }
                }
            }
        }
    }
    val cached = (allHidden || !gridChannels.isNullOrEmpty()) && problem != null &&
        (error == null || error == R.string.live_tv_provider_error)
    val blockingProblem = problem?.takeUnless { cached }
    val loading = blockingProblem == null && (gridChannels == null || favorites == null)
    val hasGrid = blockingProblem == null && !gridChannels.isNullOrEmpty() && favorites != null
    val helpOpen = hasGrid && editor == null && !fullscreen && !browsing && !categoriesOpen &&
        (helpRequested || helpDismissed == false)
    fun dismissHelp() {
        helpRequested = false
        if (helpDismissed == false) {
            helpDismissed = true
            scope.launch {
                try {
                    store.dismissGuideHelp()
                } catch (_: LiveTvStorageFailure) {
                    saveFailed = true
                }
            }
        }
    }
    var exitPrompt by remember { mutableStateOf(false) }
    val inactivityTimer = if (guide.inactivityTimeout.durationMs > 0 && guide.showPreview &&
        !fullscreen && (hasGrid || categoriesOpen) && !navigation.profileOpen &&
        !browsing && !helpOpen &&
        !exitPrompt && !saveFailed && editor == null && !manager.open && !updating
    ) GuideInactivityTimer(guide.inactivityTimeout.durationMs, guideInteraction, ::expandPreview) else null

    val group = tuned?.takeIf { it.category != null }?.lineup ?: lineup
    val multiviewSources = remember(sources, group, favorites, history, hiddenChannels) {
        MultiviewSources(sources, store::saveConnectionLimit, group.orEmpty(),
            favorites.orEmpty(), history, ALL_CHANNELS_LIMIT, hiddenChannels = hiddenChannels) { pickerSource = it }
    }
    fun recall(target: LiveChannel) {
        // A tile can come from a group the guide hasn't visited.
        val picked = split.origin(target.key)?.let { origin ->
            val category = origin.group?.let { Category.Group(target.playlist, it) } ?: Category.All(target.playlist)
            origin.channels.tuneFor(target.key, category)
        }
        // Keep an explicit lineup (including Favorites or All Channels) when it fits.
        val source = picked
            ?: tuned?.takeIf { it.category != null }?.let { it.lineup.tuneFor(target.key, it.category) }
            ?: lineup?.tuneFor(target.key, selected)
            ?: history.tuneFor(target.key, null)?.let { tuneInProviderGroup(target.key) ?: it }
        clearReplay()
        val next = source ?: run {
            // A promoted picture can belong to a playlist outside the current
            // guide group. Keep its own lineup for surfing and returning to the guide.
            val rows = multiviewSources.lineup(target.playlist)
            val favorite = target.key in favorites.orEmpty()
            val list = if (favorite) rows.favorites else rows.group
            val category = if (favorite) Category.Favorites(target.playlist) else Category.All(target.playlist)
            list.tuneFor(target.key, category) ?: LiveTune(listOf(target), 0, null)
        }
        tuned = next.copy(fromSports = split.session.promotingSport == target.key)
    }

    fun back(shortPress: Boolean = true) {
        pageHold.cancel()
        if (exitPrompt) {
            exitPrompt = false
            return
        }
        if (searching) {
            searching = false
            return
        }
        if (helpOpen) return dismissHelp()
        if (updating) return
        manager.editor?.let {
            if (it.moving) it.select() else saveGroups(it.changes(), it.current)
            return
        }
        editor?.let { return finishEdit(it) }
        when {
            fullscreen && split.modal -> split.back()
            fullscreen && split.active -> if (!split.idle.wake()) split.leave(::recall)
            fullscreen && banner.panel != LiveBanner.Hidden -> banner.back()
            fullscreen -> {
                reopenGuide()
                fullscreen = false
                if (!guide.showPreview) {
                    tuned = null
                    clearReplay()
                }
            }
            panel == GuidePanel.Navigation -> panel = GuidePanel.Categories
            panel == GuidePanel.Categories -> when {
                !shortPress -> panel = GuidePanel.Grid
                guide.confirmExit -> exitPrompt = true
                else -> onExit()
            }
            !cursor.value.followNow -> cursor.value = cursor.value.pinned(clockSeconds())
            shortPress -> panel = GuidePanel.Categories
            else -> onExit()
        }
    }
    BackHandler {
        if (!fullscreen) guideInteraction.intValue++
        back()
    }
    val loadingTunedGroup = fullscreen && tuned?.category == selected && tuned?.lineup?.size == 1
    if (editor == null && !lineup.isNullOrEmpty() && (loadingTunedGroup || (guide.showPreview && !sportsOpen))) {
        LaunchedEffect(selected, lineup) {
            val current = tuned
            if (current == null) {
                val target = cursor.value.channelKey
                val index = lineup.indexOfFirst { it.key == target }.coerceAtLeast(0)
                tuned = LiveTune(lineup, index, selected)
            } else if (current.category == selected || (current.lineup.size == 1 && current.category == null)) {
                // Attach a loaded group or newly restored rows without reopening the stream.
                // Keep the original tune when the playing channel itself is hidden.
                val index = lineup.indexOfFirst { it.key == current.channel.key }
                if (index >= 0) tuned = current.copy(lineup = lineup, index = index, category = selected)
            }
        }
    }
    // Keep Back on the common parent so a hold that expands the preview also
    // consumes the release, even after focus has moved to the full-screen player.
    val backPress = remember { GuidePress() }
    // The sidebar and grid share one displacement, including when a slide reverses.
    // Only the header narrows to leave the preview fixed in the top right.
    val sidebarWidth = when (panel) {
        GuidePanel.Grid -> 0.dp
        GuidePanel.Categories -> CategorySidebarWidth + LiveIconWidth
        GuidePanel.Navigation -> CategorySidebarWidth + LiveNavigationWidth
    }
    val slide = animateDpAsState(sidebarWidth, tween(200), label = "guide sidebar")
    fun Modifier.leftOpensGroups() = onPreviewKeyEvent {
        val event = it.nativeKeyEvent
        if (event.keyCode != KeyEvent.KEYCODE_DPAD_LEFT) return@onPreviewKeyEvent false
        if (event.action == KeyEvent.ACTION_DOWN) moveGuidePanel(GuidePanel.Categories, FocusDirection.Left)
        true
    }
    val sideMargin = if (!browsing && (hasGrid || loading)) GuideEdge else LiveSideMargin
    // Search from Player tools keeps the full-screen session so Back restores the same playback state.
    val playerInPreview = guide.showPreview && (!fullscreen || searching)
    val previewSpace = if (playerInPreview && (tunedChannel != null || (!browsing && hasGrid))) {
        guide.previewWidth + 16.dp
    } else 0.dp
    val header = Modifier.layout { measurable, constraints ->
        val child = measurable.measure(constraints.offset(horizontal = -slide.value.roundToPx()))
        layout(child.width, child.height) { child.placeRelative(0, 0) }
    }.padding(end = previewSpace)
    LiveBrowserLayout(guide.muteNavigationDuringPlayback && tunedChannel != null,
        Modifier.fillMaxSize().pointerInput(guideInteraction) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Scroll || event.changes.any { it.pressed || it.previousPressed }) {
                    pageHold.cancel()
                    guideInteraction.intValue++
                }
            }
        }
    }.onPreviewKeyEvent { event ->
        if (!fullscreen) guideInteraction.intValue++
        val key = event.nativeKeyEvent
        if (key.action == KeyEvent.ACTION_DOWN) pendingPanelSound = null
        pageHold.onInput(key)
        if (key.keyCode != KeyEvent.KEYCODE_BACK) return@onPreviewKeyEvent false
        if (fullscreen && split.active && !split.modal && split.idle.consume(key)) return@onPreviewKeyEvent true
        if (searching) {
            if (key.action == KeyEvent.ACTION_UP && !key.isCanceled) back()
            return@onPreviewKeyEvent true
        }
        if ((sportsOpen || shelf != null) && !fullscreen) return@onPreviewKeyEvent false
        backPress.handle(key, { back() }) {
            if (!helpOpen && !fullscreen && tuned != null && editor == null && !manager.open && !updating) {
                expandPreview()
            } else {
                back(shortPress = false)
            }
        }
        true
    }) {
        if (searching) {
            LiveSearchScreen(sources, previewSpace, guide.showLogos,
                hiddenChannels, includeHiddenInSearch == true, ::toggleSearchHidden) { channel, program ->
                searching = false
                playSelection(channel, program)
            }
        } else if (!fullscreen && shelf != null) {
            dvr.Recordings(shelf, navigation, previewSpace)
        } else if (!fullscreen && sportsOpen) {
            TvSportsGuide(
                state = sports,
                sources = sources,
                hiddenChannels = hiddenChannels,
                list = sportsList,
                previewSpace = previewSpace,
                showLogos = guide.showLogos,
                onBack = {
                    sports.closeDetails()
                    if (tunedChannel == null) sports.protectScores(false)
                    sportsOpen = false
                },
                play = { playSelection(it, fromSports = true) },
            )
        } else if (!fullscreen && loading) {
            val focus = remember { FocusRequester() }
            GuideLoading(
                Modifier.focusRequester(focus)
                    .onFocusChanged { if (it.isFocused) onGuidePanelFocused(GuidePanel.Grid) }
                    .leftOpensGroups()
                    .clickable(
                        interactionSource = null,
                        indication = null,
                        onClickLabel = stringResource(R.string.live_tv_groups),
                    ) { panel = GuidePanel.Categories },
            )
            LaunchedEffect(categoriesOpen) { if (!categoriesOpen) focus.requestFocus() }
        } else if (!fullscreen && !(displayed == Category.Empty && categoriesOpen)) LiveColumn(
            title = if (hasGrid) null else displayed.title(),
            standardPreview = hasGrid && guide.standardPreview,
            sideMargin = sideMargin,
            modifier = Modifier.offset { IntOffset(slide.value.roundToPx(), 0) }
                .padding(end = if (hasGrid) 0.dp else previewSpace),
        ) {
            if (cached) {
                val notice = if (included.size > 1) R.string.live_tv_partial_lineup else R.string.live_tv_cached
                Text(stringResource(notice), modifier = header)
                Button(onClick = ::retry) { Text(stringResource(R.string.live_tv_retry)) }
            }
            when {
                blockingProblem != null || gridChannels.isNullOrEmpty() || favorites == null -> {
                    val message = blockingProblem ?: when {
                        displayed == Category.Empty -> R.string.live_tv_groups_empty
                        allHidden -> R.string.live_tv_channels_hidden
                        displayed is Category.Favorites && displayed.playlist != null -> R.string.live_tv_empty_playlist_favorites
                        displayed is Category.Favorites -> R.string.live_tv_empty_favorites
                        else -> R.string.live_tv_empty_channels
                    }
                    Text(stringResource(message))
                    val focus = remember { FocusRequester() }
                    Button(
                        onClick = {
                            when {
                                blockingProblem != null -> retry()
                                allHidden -> manageVisibility(null)
                                else -> panel = GuidePanel.Categories
                            }
                        },
                        modifier = Modifier.focusRequester(focus)
                            .onFocusChanged { if (it.isFocused) onGuidePanelFocused(GuidePanel.Grid) }
                            .leftOpensGroups(),
                    ) {
                        Text(stringResource(when {
                            blockingProblem != null -> R.string.live_tv_retry
                            allHidden -> R.string.live_tv_channels_manage
                            else -> R.string.live_tv_groups
                        }))
                    }
                    LaunchedEffect(categoriesOpen) { if (!categoriesOpen) focus.requestFocus() }
                }
                else -> key(displayed) {
                    LiveGuide(
                        header = header,
                        options = guide,
                        category = displayed,
                        helpOpen = helpOpen,
                        openHelp = { helpRequested = true },
                        editor = editor,
                        updating = updating,
                        startEdit = { editor = it },
                        panel = panel,
                        openCategories = { moveGuidePanel(GuidePanel.Categories, FocusDirection.Left) },
                        onGridFocused = { onGuidePanelFocused(GuidePanel.Grid) },
                        channels = gridChannels,
                        sources = sources,
                        favorites = favorites.orEmpty(),
                        cursor = gridCursor,
                        pageHold = pageHold,
                        tune = { index, expand, program ->
                            val channel = gridChannels[index]
                            val inPreview = tunedChannel?.key == channel.key && replay?.program == program
                            tuned = LiveTune(gridChannels, index, displayed)
                            if (!inPreview) setReplay(program?.let { ReplayRequest(it) })
                            if (!guide.showPreview || inPreview || expand) openFullscreen()
                        },
                        toggle = { channel ->
                            saveChanges {
                                store.toggle(channel)
                                favorites = store.favorites(sources.keys)
                            }
                        },
                        hide = { channel -> saveChanges { saveVisibility(setOf(channel.key)) } },
                        manageChannels = { channel -> manageVisibility(channel.key) },
                    )
                }
            }
        }
        if (exitPrompt) {
            val stay = { exitPrompt = false }
            ProvideTvPlayerChrome {
                TvDialog(
                    title = stringResource(R.string.live_tv_exit_title),
                    onDismissRequest = stay,
                    modifier = Modifier.dismissGuideDialogOnBack(stay),
                    actions = listOf(
                        TvDialogAction(stringResource(R.string.live_tv_stay), onClick = stay),
                        TvDialogAction(stringResource(R.string.live_tv_leave), onClick = {
                            exitPrompt = false
                            onExit()
                        }),
                    ),
                )
            }
        }
        if (saveFailed) {
            val dismiss = { saveFailed = false }
            TvDialog(
                title = stringResource(R.string.live_tv),
                message = stringResource(R.string.live_tv_storage_error),
                onDismissRequest = dismiss,
                modifier = Modifier.dismissGuideDialogOnBack(dismiss),
                actions = listOf(TvDialogAction(stringResource(R.string.live_tv_guide_close), onClick = dismiss)),
            )
        }
        val draft = editor
        if (confirmChanges && draft is GuideEditor.Toggle) ProvideTvPlayerChrome {
            val dismiss = { confirmChanges = false }
            TvDialog(
                title = stringResource(if (draft is GuideEditor.Visibility) R.string.live_tv_save_visibility
                    else R.string.live_tv_save_favorites),
                onDismissRequest = dismiss,
                modifier = Modifier.dismissGuideDialogOnBack(dismiss),
                actions = listOf(
                    TvDialogAction(stringResource(R.string.live_tv_save), onClick = {
                        dismiss()
                        saveChanges {
                            when (draft) {
                                is GuideEditor.Visibility -> saveVisibility(draft.changes)
                                is GuideEditor.Favorites -> {
                                    store.saveFavorites(draft)
                                    favorites = store.favorites(sources.keys)
                                }
                            }
                        }
                    }),
                    TvDialogAction(stringResource(R.string.live_tv_discard), onClick = {
                        dismiss()
                        closeEditor()
                    }),
                ),
            )
        }
        tunedChannel?.takeIf { dvr?.playback == null }?.let { channel ->
            val video = if (playerInPreview) Modifier.align(Alignment.TopEnd)
                .padding(top = if (guide.standardPreview) StandardGuideTop else 24.dp, end = sideMargin)
                .width(guide.previewWidth).aspectRatio(16f / 9f)
                .shadow(6.dp, RoundedCornerShape(8.dp), clip = true)
            else Modifier.fillMaxSize().zIndex(if (searching) -1f else 0f)
            val playing = sources.getValue(channel.playlist)
            // Only decorate the player labels. Persist the original name so renames take effect.
            val fromSports = tuned?.fromSports == true
            val hideOutcomes = multiviewSources.hideSportsScores(
                active = fromSports || sportsOpen,
                delayed = sports.scoresProtected || replay != null,
            )
            val fallback = stringResource(CommonR.string.sports_channel_fallback)
            val customNames = LocalLiveNames.current?.byPlaylist.orEmpty()
            fun playerLabel(item: LiveChannel): LiveChannel {
                val source = sources.getValue(item.playlist)
                val display = item.sportsDisplayName(hideOutcomes, fallback, customNames)
                val name = if (sources.size > 1) "$display · ${multiviewSources.name(item.playlist)}" else display
                return item.copy(name = name, logo = source.logo(item), originalName = item.providerName.takeIf { it != name })
            }
            val recent = history.filterNot { it.key == channel.key || it.key in hiddenChannels }.map(::playerLabel)
            val activeReplay = replay
            LiveChannelPlayer(
                onRecordingRelease = { ticket ->
                    val previous = tuned
                    val wasFull = fullscreen
                    if (wasFull) reopenGuide()
                    fullscreen = false
                    tuned = null
                    clearReplay()
                    // A different profile's timer can need the connection,
                    // but never supplies a recording or a navigation target.
                    if (ticket != null && dvr != null && dvr.controls.current && wasFull && !browsing) {
                        if (dvr.controls.library.value.airing(ticket.id)?.let(ticket::matches) == true) {
                            // Record now already has its own editor stack. The released
                            // slot still belongs to this attempt if opening the feed fails.
                            dvr.returnToChannel = ticket.id to { tuned = previous; openFullscreen() }
                            if (dvr.page == null) dvr.page = DvrPage.Details(ticket.id)
                        } else dvr.blocked = true
                    }
                },
                onDelayedPlayback = sports::protectScores,
                hideSportsScores = fromSports && hideOutcomes,
                profileSelectionRequired = navigation.profileSelectionRequired,
                wake = navigation.wake,
                recent = recent,
                onWatched = { historyChanges.trySend(HistoryChange.Watched(channel)) },
                onClearRecents = {
                    historyChanges.trySend(HistoryChange.Clear(recent.mapTo(mutableSetOf()) { it.key }))
                },
                onRecall = ::recall,
                provider = playing.provider,
                verifiedConnections = playing.verifiedConnections,
                multiview = split.session,
                split = split,
                multiviewSources = multiviewSources,
                channel = playerLabel(channel),
                // Keep the playlist suffix out of the saved channel label. The recording
                // details render the source separately, even after a playlist is removed.
                recordingChannel = channel.copy(name = channel.sportsDisplayName(hideOutcomes, fallback, customNames)),
                logo = playing.logo(channel),
                schedules = playing.schedules,
                fullscreen = fullscreen,
                inPreview = playerInPreview,
                bannerState = banner,
                modifier = video,
                archiveDays = playing.days(channel),
                localTimeshift = guide.localTimeshift,
                storageRewind = guide.storageRewind,
                rewindFolder = guide.rewindFolder,
                rewindMinutes = guide.rewindMinutes,
                bufferSize = guide.bufferSize,
                playbackBuffer = guide.playbackBuffer,
                liveHls = playing.playlist.transport == LiveTransport.Hls,
                adaptiveBuffering = guide.adaptiveBuffering,
                adaptiveTarget = guide.adaptiveTarget,
                adaptiveSpeed = guide.adaptiveSpeed,
                preloadNextReplay = guide.preloadNextReplay,
                forwardSkip = guide.forwardSkip,
                preferSurroundSound = guide.preferSurroundSound,
                playerOsdStyle = guide.playerOsdStyle,
                showAudioCodec = guide.showAudioCodec,
                nerdStatistics = guide.nerdStatistics,
                debugLogging = guide.debugLogging,
                guideInactivityTimer = inactivityTimer,
                replay = activeReplay,
                onReplay = { request ->
                    // A schedule lookup may finish after a channel change or an explicit Live press.
                    if (tuned?.channel?.key == channel.key && replay === activeReplay) {
                        if (banner.panel == LiveBanner.Seek || banner.panel == LiveBanner.Details ||
                            banner.panel == LiveBanner.Picker) banner.hide()
                        setReplay(request)
                    }
                },
                onLive = { goLive ->
                    if (tuned?.channel?.key == channel.key && replay === activeReplay) clearReplay(goLive)
                },
                searchOpen = fullscreen && searching,
                onSearch = {
                    banner.hide()
                    searching = true
                },
                onSettings = { resumeReplay ->
                    setReplay(resumeReplay)
                    navigation.onSettings()
                },
                liveShortcutFor = liveShortcutFor,
            ) { direction ->
                if (fullscreen) {
                    val current = tuned ?: return@LiveChannelPlayer
                    val next = current.step(direction, hiddenChannels) ?: lineup?.takeIf { it.isNotEmpty() }?.let {
                        // An explicitly included hidden result has no visible position in the EPG.
                        LiveTune(it, if (direction > 0) 0 else it.lastIndex, selected)
                    }
                    if (next != null) {
                        clearReplay()
                        tuned = next
                    }
                }
            }
        }
        if (helpOpen) {
            GuideNavigationHelp(guide, ::dismissHelp, Modifier.align(Alignment.BottomCenter))
        }
        if (!fullscreen && !browsing) {
            CategorySidebar(
                slide = slide,
                panel = panel,
                navigation = navigation,
                groups = groups,
                expanded = expanded,
                guide = guide,
                onGroupFocus = if (guide.changeGroupsOnFocus && !exitPrompt && !saveFailed) ::selectGroup else null,
                active = selected,
                onPanel = { panel = it },
                onDirectionalPanel = ::moveGuidePanel,
                onPanelFocused = ::onGuidePanelFocused,
                onSearch = {
                    panel = GuidePanel.Grid
                    searching = true
                },
                onSports = {
                    panel = GuidePanel.Grid
                    sportsOpen = true
                },
                onRecordings = dvr?.let { host ->
                    {
                        panel = GuidePanel.Grid
                        host.shelf = DvrShelf()
                    }
                },
                onSelect = { select(it, enterGuide = false) },
                manager = manager,
                sources = sources,
                saving = updating,
            )
            GroupActions(manager, groups, sources, store, refreshes, scope, ::saveGroups)
        }
    }
}

@Composable
private fun LiveBrowserLayout(
    muteNavigationSounds: Boolean,
    modifier: Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    CompositionLocalProvider(LocalTvNavigationSoundsMuted provides muteNavigationSounds) {
        ApplyTvNavigationSoundPolicy()
        Box(modifier, content = content)
    }
}

@Composable
private fun GuideLoading(modifier: Modifier = Modifier) {
    // Never draw the empty-group action while the saved lineup is being restored.
    // Only the indicator waits. The grid replaces this as soon as it is ready.
    var showProgress by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(600)
        showProgress = true
    }
    Box(
        modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        if (showProgress) CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun LiveColumn(
    title: String?,
    modifier: Modifier = Modifier,
    standardPreview: Boolean = false,
    sideMargin: Dp = LiveSideMargin,
    content: @Composable () -> Unit,
) {
    val margins = if (standardPreview) Modifier.padding(start = sideMargin, end = sideMargin, top = StandardGuideTop, bottom = GuideEdge)
        else Modifier.padding(horizontal = sideMargin, vertical = 28.dp)
    Column(
        modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).then(margins),
        verticalArrangement = Arrangement.spacedBy(if (standardPreview) 9.dp else 10.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            if (title != null) LiveTitle(title)
            content()
        }
    }
}

@Composable
internal fun LiveTitle(title: String) {
    Text(title, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun RetryButton(onRetry: () -> Unit) {
    val focus = remember { FocusRequester() }
    Button(onClick = onRetry, modifier = Modifier.focusRequester(focus)) { Text(stringResource(R.string.live_tv_retry)) }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

internal fun ProviderProblem.messageId() = when (this) {
    ProviderProblem.ADDRESS -> R.string.live_tv_bad_address
    ProviderProblem.LOGIN -> R.string.live_tv_bad_login
    ProviderProblem.FORMAT -> R.string.live_tv_bad_format
    ProviderProblem.PROVIDER -> R.string.live_tv_provider_error
}

@Composable
internal fun ProviderForm(playlist: LivePlaylist?, connect: suspend (LivePlaylist) -> Unit) {
    // Protect initial setup on the activity. PlaylistManager also protects its dialog window.
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val added = window != null && window.attributes.flags and secure == 0
        if (added) window?.addFlags(secure)
        onDispose { if (added) window?.clearFlags(secure) }
    }
    // BasicTextField can otherwise save credentials independently of the form.
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        ProviderFields(playlist, connect)
    }
}

@Composable
private fun ProviderFields(playlist: LivePlaylist?, connect: suspend (LivePlaylist) -> Unit) {
    val saved = playlist?.login
    var name by remember { mutableStateOf(playlist?.name.orEmpty()) }
    val nameFocus = remember { FocusRequester() }
    var address by remember { mutableStateOf(saved?.address.orEmpty()) }
    var username by remember { mutableStateOf(saved?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val addressFocus = remember { FocusRequester() }
    val usernameFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    val connectFocus = remember { FocusRequester() }
    val reusable = saved?.takeIf { address.trim() == it.address && username == it.username }
    val savedPassword = reusable?.takeIf { password.isEmpty() }
    var revealed by remember(saved, address, username, savedPassword != null) { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { revealed = false }
    TvSelectToShowImeHost {
        Column(Modifier.width(420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.live_tv_setup))
            TvMarqueeField(name, { name = it }, Icons.AutoMirrored.Filled.List, stringResource(R.string.live_tv_playlist_name),
                focusRequester = nameFocus, enabled = !loading, onImeAction = { addressFocus.requestFocus() })
            TvMarqueeField(address, { address = it }, Icons.Filled.Link, stringResource(R.string.live_tv_address),
                keyboardType = KeyboardType.Uri, focusRequester = addressFocus, enabled = !loading,
                onImeAction = { usernameFocus.requestFocus() })
            TvMarqueeField(username, { username = it }, Icons.Filled.Person, stringResource(R.string.live_tv_username),
                focusRequester = usernameFocus, enabled = !loading, onImeAction = { passwordFocus.requestFocus() })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).tvImeAwareFieldContext()) {
                    TvMarqueeField(password, { password = it }, Icons.Filled.Lock,
                        stringResource(if (reusable != null) R.string.live_tv_keep_password else R.string.live_tv_password),
                        isSecure = true, revealed = revealed && savedPassword == null, focusRequester = passwordFocus,
                        enabled = !loading, imeAction = ImeAction.Done, onImeAction = { connectFocus.requestFocus() })
                }
                val toggleDescription = stringResource(when {
                    savedPassword != null && revealed -> R.string.live_tv_hide_saved_password
                    savedPassword != null -> R.string.live_tv_show_saved_password
                    revealed -> CommonR.string.tvSignIn_form_hidePassword
                    else -> CommonR.string.tvSignIn_form_showPassword
                })
                TvMarqueeButton(
                    onClick = { revealed = !revealed },
                    kind = TvMarqueeButtonKind.Glass,
                    enabled = !loading,
                    modifier = Modifier.semantics { contentDescription = toggleDescription },
                ) { ink ->
                    Icon(if (revealed) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = null, tint = ink, modifier = Modifier.size(16.dp))
                }
            }
            // Keep a revealed saved credential out of the editor and keyboard.
            if (revealed && savedPassword != null) {
                Column {
                    Text(stringResource(R.string.live_tv_saved_password), style = MaterialTheme.typography.labelMedium)
                    Text(savedPassword.password, style = MaterialTheme.typography.bodyLarge)
                }
            }
            Button(
                enabled = !loading && address.isNotBlank() && username.isNotBlank() && (password.isNotEmpty() || reusable != null),
                modifier = Modifier.focusRequester(connectFocus),
                onClick = {
                    if (!loading) {
                        revealed = false
                        loading = true
                        problem = null
                        scope.launch {
                            try {
                                val login = ProviderLogin(address.trim(), username, password.ifEmpty { checkNotNull(reusable).password })
                                login.provider() // Validate the address before deriving the lineup key.
                                connect(LivePlaylist.fromForm(login, name, playlist))
                            } catch (_: DuplicatePlaylist) {
                                problem = R.string.live_tv_duplicate
                            } catch (failure: ProviderFailure) {
                                problem = failure.problem.messageId()
                            } catch (_: LiveTvStorageFailure) {
                                problem = R.string.live_tv_storage_error
                            } finally {
                                loading = false
                            }
                        }
                    }
                },
            ) { Text(stringResource(if (loading) R.string.live_tv_loading else if (saved == null) R.string.live_tv_connect else R.string.live_tv_save)) }
            problem?.let { Text(stringResource(it)) }
        }
    }
    LaunchedEffect(problem) {
        if (problem == null) nameFocus.requestFocus() else connectFocus.requestFocus()
    }
}

@Composable
private fun CategorySidebar(
    slide: State<Dp>,
    panel: GuidePanel,
    navigation: LiveNavigation,
    groups: ChannelGroups,
    expanded: Set<String>,
    guide: LiveGuideOptions,
    onGroupFocus: ((Category) -> Unit)?,
    active: Category,
    onPanel: (GuidePanel) -> Unit,
    onDirectionalPanel: (GuidePanel, FocusDirection) -> Unit,
    onPanelFocused: (GuidePanel) -> Unit,
    onSearch: () -> Unit,
    onSports: () -> Unit,
    onRecordings: (() -> Unit)?,
    onSelect: (Category) -> Unit,
    manager: GroupManagement,
    sources: Map<String, PlaylistGuide>,
    saving: Boolean,
) {
    // Keep the shortcut measurements between visits to groups. Opening the
    // first panel shouldn't have to size the second panel's labels as well.
    LiveNavigationSidebar(
        navigation = navigation,
        width = { slide.value - CategorySidebarWidth },
        expanded = panel == GuidePanel.Navigation,
        onCategories = { onDirectionalPanel(GuidePanel.Categories, FocusDirection.Right) },
        onFocused = { onPanelFocused(GuidePanel.Navigation) },
        onGuide = { onPanel(GuidePanel.Grid) },
        onSearch = onSearch,
        onSports = onSports,
        onRecordings = onRecordings,
    )
    if (panel == GuidePanel.Grid && slide.value == 0.dp) return
    Column(
        Modifier.fillMaxHeight().width(CategorySidebarWidth)
            .offset { IntOffset(slide.value.roundToPx() - CategorySidebarWidth.roundToPx(), 0) }
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 28.dp, end = 18.dp, top = 28.dp, bottom = 22.dp)
            .onPreviewKeyEvent { saving },
    ) {
        val draft = manager.editor
        val interactive = panel == GuidePanel.Categories && !saving && LocalWindowInfo.current.isWindowFocused
        if (draft != null) {
            GroupEditorList(draft, sources, saving, scrollGroupNames = guide.scrollGroupNames && interactive)
        } else key(manager.returnTo, guide.playlistLayout) {
            Text(stringResource(R.string.live_tv_groups), style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(bottom = 12.dp))
            CategoryList(
                groups, expanded, guide.playlistLayout, active, onSelect, onHold = { manager.menu = it },
                returnTo = manager.returnTo,
                loop = guide.loopChannels,
                onGroupFocus = if (interactive && !manager.open) onGroupFocus else null,
                scrollGroupNames = guide.scrollGroupNames && interactive && !manager.open,
                panel = panel,
                onPanel = onPanel,
                onDirectionalPanel = onDirectionalPanel,
                onFocused = { onPanelFocused(GuidePanel.Categories) },
            )
        }
    }
}

@Composable
private fun CategoryList(
    groups: ChannelGroups,
    expanded: Set<String>,
    layout: PlaylistLayout,
    active: Category,
    onSelect: (Category) -> Unit,
    onHold: (Category) -> Unit,
    returnTo: Category?,
    loop: Boolean,
    onGroupFocus: ((Category) -> Unit)?,
    scrollGroupNames: Boolean,
    panel: GuidePanel,
    onPanel: (GuidePanel) -> Unit,
    onDirectionalPanel: (GuidePanel, FocusDirection) -> Unit,
    onFocused: () -> Unit,
) {
    val open = panel != GuidePanel.Grid
    val navigationOpen = panel == GuidePanel.Navigation
    val activeKey = active.key()
    val start = returnTo ?: active
    // Selecting a group on focus must not reset the playlist or the sidebar highlight.
    var playlist by remember(open, groups.sections.keys) {
        mutableStateOf(if (start.playlist in groups.sections) start.playlist else groups.sections.keys.first())
    }
    val header = if (layout == PlaylistLayout.OneAtATime) groups.header(playlist) else null
    val categories by remember(groups, expanded, header) {
        derivedStateOf { if (header != null) groups.playlistRows(header.playlist) else groups.sidebar(expanded) }
    }
    var highlighted by remember(open) { mutableStateOf(start.key()) }
    // A missing group falls back to the pinned selector or the matching stacked header.
    val index = categories.indexOfFirst { it.key() == highlighted }
    val initial = if (index >= 0 || header != null) index else categories.indexOfFirst {
        it is Category.Header && (start.playlist == null || it.playlist == start.playlist)
    }.coerceAtLeast(0)
    // With the combined rows hidden, leave room above All Channels for
    // Playlists, the playlist name and Favorites.
    val rowsAbove = if (categories.firstOrNull() == Category.Playlists) 3 else 2
    val firstVisible = (initial - rowsAbove).coerceAtLeast(0)
    val state = key(header?.playlist) { rememberLazyListState(initialFirstVisibleItemIndex = firstVisible) }
    val focus = remember { FocusRequester() }
    val selectorFocus = remember { FocusRequester() }
    var needsFocus by remember(open, navigationOpen) { mutableStateOf(open && !navigationOpen) }
    // A group selected automatically still needs its first OK before a second OK enters the guide.
    var confirmedGroup by remember(open, navigationOpen) { mutableStateOf<String?>(null) }
    fun Modifier.atEnds(first: Boolean, last: Boolean): Modifier = onPreviewKeyEvent {
        val event = it.nativeKeyEvent
        val up = first && event.keyCode == KeyEvent.KEYCODE_DPAD_UP
        val down = last && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
        if (!up && !down) return@onPreviewKeyEvent false
        if (!loop || event.action != KeyEvent.ACTION_DOWN || needsFocus) return@onPreviewKeyEvent true
        val target = if (up) categories.lastIndex else 0
        state.requestScrollToItem(target)
        if (down && header != null) {
            // The pinned name is always present. Move focus before the next repeat.
            selectorFocus.requestFocus()
        } else {
            // An offscreen row takes focus as soon as the list composes it.
            highlighted = categories[target].key()
            needsFocus = true
        }
        true
    }
    val panelKeys = Modifier.onPreviewKeyEvent {
        val event = it.nativeKeyEvent
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    onDirectionalPanel(GuidePanel.Navigation, FocusDirection.Left)
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    onDirectionalPanel(GuidePanel.Grid, FocusDirection.Right)
                }
                true
            }
            else -> false
        }
    }
    var selectorFocused by remember { mutableStateOf(false) }
    if (header != null) {
        PlaylistSelector(
            header, groups.canSwitch,
            focused = selectorFocused,
            onSwitch = { right -> playlist = groups.adjacentPlaylist(playlist, right) },
            onNavigation = { onDirectionalPanel(GuidePanel.Navigation, FocusDirection.Left) },
            onHold = { onHold(header) },
            modifier = Modifier.then(if (groups.canSwitch) Modifier else panelKeys)
                .atEnds(first = true, last = false)
                .focusRequester(selectorFocus)
                .onFocusChanged {
                    selectorFocused = it.isFocused
                    if (it.isFocused) {
                        highlighted = header.key()
                        onFocused()
                    }
                },
        )
    }
    val empty = if (header != null) categories.firstOrNull() == Category.Playlists else active == Category.Empty
    if (empty) {
        Text(stringResource(R.string.live_tv_groups_empty), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp))
    }
    // The exit animation may still own a scrolled list when the user immediately reopens it.
    LaunchedEffect(open, navigationOpen, initial, needsFocus) {
        if (needsFocus && initial < 0) {
            selectorFocus.requestFocus()
            needsFocus = false
        } else if (needsFocus && state.layoutInfo.visibleItemsInfo.none { it.index == initial }) {
            state.scrollToItem(firstVisible)
        }
    }
    // Restore the exact group after a trip to navigation. From the pinned name,
    // keep restoration off until Up or Down has actually focused the new row.
    val restoreGroup = if (selectorFocused) Modifier else Modifier.focusRestorer()
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxWidth().then(panelKeys).then(restoreGroup),
        contentPadding = PaddingValues(vertical = TvNavigationGlowRadius),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(categories, key = { _, item -> item.key() }) { i, item ->
            val allFavorites = item is Category.Favorites && item.playlist == null
            val label = item.sidebarTitle()
            val description = if (!allFavorites && (item is Category.Favorites || item is Category.All)) {
                val parent = header ?: categories.firstOrNull { it is Category.Header && it.playlist == item.playlist }
                val scope = (parent as? Category.Header)?.name ?: stringResource(R.string.live_tv_all_playlists)
                Modifier.semantics { contentDescription = "$label · $scope" }
            } else Modifier
            val itemKey = item.key()
            val activeRow = itemKey == activeKey
            val boundary = Modifier.semantics {
                selected = activeRow
                role = Role.Button
            }.atEnds(first = header == null && i == 0, last = i == categories.lastIndex)
            val isGroup = item is Category.Group || item is Category.All || item is Category.Favorites
            val selectRow: () -> Unit = {
                val enterGuide = isGroup && confirmedGroup == itemKey
                onSelect(item)
                confirmedGroup = itemKey.takeIf { isGroup && !enterGuide }
                if (enterGuide) onPanel(GuidePanel.Grid)
            }
            val actions: (() -> Unit)? = if (isGroup || item is Category.Header) ({
                confirmedGroup = null
                onHold(item)
            }) else null
            val rowKeys = if (actions != null) Modifier.groupPress(selectRow, actions) else Modifier
            val indent = header == null && item.playlist != null && item !is Category.Header
            // The remembered highlight survives navigation. Only actual row focus starts the delay.
            var focused by remember { mutableStateOf(false) }
            if (focused && isGroup && !activeRow && onGroupFocus != null) {
                LaunchedEffect(item) {
                    delay(GROUP_FOCUS_DELAY_MS)
                    if (focused) onGroupFocus(item)
                }
            }
            TvNavigationSurface(
                selected = activeRow,
                focused = focused,
                onClick = selectRow,
                onLongClick = actions,
                modifier = Modifier.fillMaxWidth().padding(start = if (indent) 14.dp else 0.dp)
                    .then(description).then(boundary).then(rowKeys)
                    .then(if (initial == i) Modifier.focusRequester(focus) else Modifier)
                    .onFocusChanged {
                        focused = it.isFocused
                        if (focused) {
                            highlighted = itemKey
                            onFocused()
                        }
                        else if (confirmedGroup == itemKey) confirmedGroup = null
                    },
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(ButtonDefaults.ContentPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (item is Category.Header) {
                        Icon(
                            if (item.expanded) Icons.Filled.ExpandMore else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = stringResource(if (item.expanded) R.string.live_tv_collapse else R.string.live_tv_expand),
                            modifier = Modifier.padding(end = 6.dp).width(20.dp),
                        )
                        if (item.failed) Icon(Icons.Filled.Warning, null, Modifier.padding(end = 6.dp).width(16.dp))
                    }
                    if (item is Category.Favorites || item is Category.All || item == Category.Playlists) {
                        Icon(
                            when (item) {
                                is Category.Favorites -> Icons.Filled.Favorite
                                Category.Playlists -> Icons.Filled.Settings
                                else -> Icons.AutoMirrored.Filled.List
                            },
                            contentDescription = null,
                            modifier = Modifier.padding(end = 8.dp).width(18.dp),
                        )
                    }
                    Text(label, modifier = Modifier.weight(1f).guideNameMarquee(scrollGroupNames && isGroup && focused),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (i == initial && needsFocus) LaunchedEffect(open, navigationOpen) {
                focus.requestFocus()
                needsFocus = false
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaylistSelector(
    header: Category.Header,
    canSwitch: Boolean,
    focused: Boolean,
    onSwitch: (right: Boolean) -> Unit,
    onNavigation: () -> Unit,
    onHold: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val tap: () -> Unit = { focusManager.moveFocus(FocusDirection.Down) }
    val colors = MaterialTheme.colorScheme
    val leftPress = remember { GuidePress() }
    val scope = rememberCoroutineScope()
    val glow = remember { Animatable(0f) }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var glowingEnd by remember { mutableStateOf<Boolean?>(null) }
    fun switchPlaylist(right: Boolean) {
        glowingEnd = right != isRtl
        scope.launch {
            glow.snapTo(1f)
            glow.animateTo(0f, tween(durationMillis = 240))
        }
        onSwitch(right)
    }
    Column(
        modifier = modifier.fillMaxWidth().padding(bottom = 7.dp)
            .onFocusChanged {
                if (!it.isFocused) {
                    leftPress.cancel()
                    glowingEnd = null
                }
            }
            .groupPress(tap, onHold)
            .onPreviewKeyEvent {
                val event = it.nativeKeyEvent
                if (!canSwitch) return@onPreviewKeyEvent false
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        leftPress.handle(event, tap = { switchPlaylist(right = false) }, hold = onNavigation)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                            switchPlaylist(right = true)
                        }
                        true
                    }
                    else -> false
                }
            }
            .combinedClickable(
                interactionSource = null, indication = null, role = Role.Button,
                onClick = tap, onLongClick = onHold,
            ),
    ) {
        val color = if (focused) colors.onSurface else colors.onSurfaceVariant
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            if (header.failed) Icon(Icons.Filled.Warning, null, Modifier.width(16.dp), tint = color)
            PlaylistName(
                header.title(), canSwitch, color, focused = focused,
                startGlow = if (glowingEnd == false) glow.value else 0f,
                endGlow = if (glowingEnd == true) glow.value else 0f,
            )
        }
        // With only one playlist there are no arrows to highlight. Use the divider for focus.
        val divider = when {
            focused && !canSwitch -> colors.primary
            focused -> colors.onSurface.copy(alpha = 0.32f)
            else -> colors.onSurface.copy(alpha = 0.14f)
        }
        Box(Modifier.fillMaxWidth().height(if (canSwitch) 1.dp else 2.dp).background(divider))
    }
}

// Use the guide's hold timing even on remotes that only send a down and an up.
@Composable
private fun Modifier.groupPress(tap: () -> Unit, hold: () -> Unit): Modifier {
    val press = remember { GuidePress() }
    return onFocusChanged { if (!it.isFocused) press.cancel() }.onPreviewKeyEvent {
        val event = it.nativeKeyEvent
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                press.handle(event, tap, hold)
                true
            }
            else -> false
        }
    }
}
