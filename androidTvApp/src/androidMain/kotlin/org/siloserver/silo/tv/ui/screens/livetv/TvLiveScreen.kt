package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveGuideOptions
import org.siloserver.silo.tv.ui.components.TvDialog
import org.siloserver.silo.tv.ui.components.TvDialogAction
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeField

private val LiveGuideOptions.previewWidth: Dp
    get() = if (twoLineNames) 288.dp else 304.dp

private val CategorySidebarWidth = 262.dp
internal const val ALL_CHANNELS_LIMIT = 10_000

internal enum class GuidePanel { Grid, Categories, Navigation }

private sealed interface Category {
    data object Favorites : Category
    data object All : Category
    data class Group(val group: LiveGroup) : Category
}

@Composable
private fun Category.title() = when (this) {
    Category.Favorites -> stringResource(R.string.live_tv_favorites)
    Category.All -> stringResource(R.string.live_tv_all_channels)
    is Category.Group -> group.name
}

private class ConnectedProvider(
    val login: ProviderLogin,
    val provider: XtreamProvider,
    val initialGroups: List<LiveGroup>? = null,
)

@Composable
internal fun TvLiveScreen(
    store: LiveTvStore,
    navigation: LiveNavigation,
    guide: LiveGuideOptions = LiveGuideOptions(),
    openProvider: (ProviderLogin) -> XtreamProvider = ProviderLogin::provider,
) {
    var playlists by remember { mutableStateOf<List<LivePlaylist>?>(null) }
    var connected by remember { mutableStateOf<ConnectedProvider?>(null) }
    var managing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        error = null
        try {
            val saved = store.playlists()
            playlists = saved
            val active = saved.firstOrNull { it.enabled }
            if (active != null) connected = ConnectedProvider(active.login, openProvider(active.login))
        } catch (failure: ProviderFailure) {
            error = failure.problem.messageId()
        } catch (_: LiveTvStorageFailure) {
            error = R.string.live_tv_storage_error
        }
    }
    if (managing) {
        PlaylistManager(store) {
            playlists = null
            connected = null
            managing = false
            attempt++
        }
        return
    }
    val saved = playlists
    val current = connected
    if (current != null) {
        LiveBrowser(store, current, guide, navigation, onEdit = { managing = true })
        return
    }
    LiveColumn(stringResource(R.string.live_tv)) {
        when {
            error != null && saved == null -> {
                Text(stringResource(error!!))
                RetryButton { attempt++ }
            }
            saved == null -> Text(stringResource(R.string.live_tv_loading))
            saved.isEmpty() -> ProviderForm(null) { playlist ->
                val provider = openProvider(playlist.login)
                val groups = provider.groups()
                store.savePlaylists(saved, listOf(playlist))
                store.cacheGroups(playlist.login, groups)
                playlists = listOf(playlist)
                connected = ConnectedProvider(playlist.login, provider, groups)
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
private data class LiveTune(val lineup: List<LiveChannel>, val index: Int, val category: Category?) {
    val channel get() = lineup[index]
    fun step(direction: Int) = copy(index = Math.floorMod(index + direction, lineup.size))
}

// Owned by the Live TV navigation entry. A trip to Settings can dispose the
// player and guide UI without losing the selected row or the separate preview.
private class LiveGuideVisit : ViewModel() {
    val category = mutableStateOf<Category?>(null)
    val lastCategory = mutableStateOf<Category>(Category.Favorites)
    val cursor = mutableStateOf(GuidePosition(clockSeconds()))
    val tuned = mutableStateOf<LiveTune?>(null)
    val replay = mutableStateOf<ReplayRequest?>(null)
}

@Composable
private fun LiveBrowser(
    store: LiveTvStore,
    connection: ConnectedProvider,
    guide: LiveGuideOptions,
    navigation: LiveNavigation,
    onEdit: () -> Unit,
) {
    val visitKey = remember(connection) { store.visitKey(connection.login) }
    val visit = viewModel(key = visitKey) { LiveGuideVisit() }
    var category by visit.category
    var lastCategory by visit.lastCategory
    val cursor = visit.cursor
    var panel by remember { mutableStateOf(GuidePanel.Grid) }
    val categoriesOpen = panel != GuidePanel.Grid
    val selected = category
    val selectedGroup = (selected as? Category.Group)?.group
    fun select(item: Category) {
        if (item != category) cursor.value = GuidePosition(clockSeconds())
        category = item
        lastCategory = item
        panel = GuidePanel.Grid
    }
    var groups by remember { mutableStateOf(connection.initialGroups) }
    var groupsProblem by remember { mutableStateOf<ProviderProblem?>(null) }
    var groupsAttempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(connection, groupsAttempt) {
        if (connection.initialGroups != null && groupsAttempt == 0) return@LaunchedEffect
        groupsProblem = null
        groups = store.cachedGroups(connection.login)
        try {
            val fresh = connection.provider.groups()
            groups = fresh
            store.cacheGroups(connection.login, fresh)
        } catch (failure: ProviderFailure) {
            groupsProblem = failure.problem
        }
    }
    var allChannels by remember { mutableStateOf<List<LiveChannel>?>(null) }
    var allProblem by remember { mutableStateOf<ProviderProblem?>(null) }
    var allAttempt by remember { mutableIntStateOf(0) }
    var channels by remember(selected) { mutableStateOf<List<LiveChannel>?>(null) }
    var favorites by remember { mutableStateOf<Map<Long, String>?>(null) }
    var order by remember(selected) { mutableStateOf<List<Long>?>(null) }
    var editor by remember(selected) { mutableStateOf<GuideEditor?>(null) }
    var helpDismissed by remember(store) { mutableStateOf<Boolean?>(null) }
    var helpRequested by remember(selected) { mutableStateOf(false) }
    var confirmFavorites by remember(selected) { mutableStateOf(false) }
    var tuned by visit.tuned
    var replay by visit.replay
    var fullscreen by remember(connection) { mutableStateOf(false) }
    val tunedChannel = tuned?.channel?.takeIf { fullscreen || guide.showPreview }
    LaunchedEffect(guide.showPreview) {
        if (!guide.showPreview && !fullscreen) {
            tuned = null
            replay = null
        }
    }
    val banner = remember(fullscreen, tunedChannel?.id, replay) { LiveBannerState() }
    var history by remember(connection) { mutableStateOf(emptyList<LiveChannel>()) }
    val watched = remember(connection) { Channel<LiveChannel>(Channel.UNLIMITED) }
    // Serialize the initial read and successful tunes, including rapid changes
    // while an encrypted preference write is still in flight.
    LaunchedEffect(connection) {
        try {
            history = store.recentChannels(connection.login)
        } catch (_: LiveTvStorageFailure) {
            // Playback remains usable if local history is unavailable.
        }
        for (channel in watched) {
            try {
                history = store.recordChannel(connection.login, channel)
            } catch (_: LiveTvStorageFailure) {
                history = (listOf(channel) + history).distinctBy { it.id }.take(LIVE_HISTORY_LIMIT)
            }
        }
    }
    var archiveDays by remember(connection) { mutableStateOf(emptyMap<Long, Int>()) }
    var logos by remember(connection) { mutableStateOf(emptyMap<Long, ChannelLogo>()) }
    val refreshes = playlistRefreshes()
    val schedules = remember(connection) { GuideSchedules(connection.provider) }
    val directory = LocalContext.current.cacheDir
    LaunchedEffect(schedules) {
        logos = store.cachedLogos(connection.login) + logos
    }
    LaunchedEffect(schedules, allAttempt) {
        snapshotFlow { category }.first { it != null }
        allProblem = null
        schedules.maintainIndex(directory, refreshes.take(visitKey), onLineupFailure = { allProblem = it }) { fresh ->
            allProblem = null
            allChannels = fresh.channels
            logos = fresh.logos
            archiveDays = fresh.channels.filter { it.archiveDays > 0 }.associate { it.id to it.archiveDays }
            store.cacheAllChannels(connection.login, fresh.channels)
            store.cacheLogos(connection.login, fresh.logos)
        }
    }
    var error by remember(selected) { mutableStateOf<Int?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var updating by remember { mutableStateOf(false) }
    var saveFailed by remember(selected) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(connection, selected, attempt) {
        error = null
        try {
            if (selected == null) return@LaunchedEffect
            if (helpDismissed == null) helpDismissed = store.guideHelpDismissed()
            favorites = store.favorites(connection.login)
            order = store.channelOrder(connection.login, selected.key())
            if (selected == Category.All && allChannels == null) {
                val saved = store.cachedChannels(connection.login)
                if (allChannels == null) allChannels = saved
            }
            if (selectedGroup != null) {
                channels = store.cachedChannels(connection.login, selectedGroup)
                val fresh = connection.provider.channels(selectedGroup)
                channels = fresh
                archiveDays = archiveDays.toMutableMap().apply {
                    for (channel in fresh) {
                        if (channel.archiveDays > 0) put(channel.id, channel.archiveDays) else remove(channel.id)
                    }
                }
                logos = logos.toMutableMap().apply {
                    for (channel in fresh) {
                        if (channel.logo == null) remove(channel.id) else put(channel.id, channel.logo)
                    }
                }
                store.cacheChannels(connection.login, selectedGroup, fresh)
            }
        } catch (failure: ProviderFailure) {
            error = failure.problem.messageId()
        } catch (_: LiveTvStorageFailure) {
            error = R.string.live_tv_storage_error
        }
    }

    val sourceChannels = when (selected) {
        Category.Favorites -> remember(favorites) { favorites?.map { LiveChannel(it.key, it.value) } }
        // The catalog also supplies search, replay metadata and logos outside this view.
        Category.All -> remember(allChannels) { allChannels?.take(ALL_CHANNELS_LIMIT) }
        is Category.Group -> channels
        null -> null
    }
    val ordered = remember(sourceChannels, order) {
        order?.let { sourceChannels?.inGuideOrder(it) }
    }
    val lineup = editor?.channels ?: ordered
    val problem = error ?: if (selected == Category.All) allProblem?.messageId() else null
    fun retry() {
        if (selected == Category.All && error == null) allAttempt++ else attempt++
    }
    fun saveChanges(change: suspend () -> Unit) {
        if (updating) return
        updating = true
        scope.launch {
            try {
                change()
                editor = null
            } catch (_: LiveTvStorageFailure) {
                saveFailed = true
            } finally {
                updating = false
            }
        }
    }
    fun finishEdit(draft: GuideEditor) {
        when (draft) {
            is GuideEditor.Favorites -> {
                if (draft.changes.isEmpty()) editor = null else confirmFavorites = true
            }
            is GuideEditor.Reorder -> when {
                draft.moving -> draft.select()
                !draft.changed -> editor = null
                else -> saveChanges {
                    order = store.saveChannelOrder(connection.login, requireNotNull(selected).key(), draft.channels)
                    // Channel keys should follow this order if the preview came from this group.
                    val current = tuned
                    if (current != null && current.category == selected) {
                        val moved = draft.channels.indexOfFirst { it.id == current.channel.id }
                        if (moved >= 0) tuned = LiveTune(draft.channels.toList(), moved, selected)
                    }
                }
            }
        }
    }
    val cached = problem == R.string.live_tv_provider_error && !lineup.isNullOrEmpty()
    val blockingProblem = problem?.takeUnless { cached }
    val hasGrid = selected != null && blockingProblem == null && !lineup.isNullOrEmpty() && favorites != null
    val helpOpen = hasGrid && !fullscreen && !categoriesOpen && (helpRequested || helpDismissed == false)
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
    fun back() {
        if (helpOpen) return dismissHelp()
        if (updating) return
        editor?.let { return finishEdit(it) }
        when {
            fullscreen && banner.panel != LiveBanner.Hidden -> banner.back()
            fullscreen -> {
                if (cursor.value.freeScroll) cursor.value = cursor.value.pinned(clockSeconds())
                fullscreen = false
                if (!guide.showPreview) {
                    tuned = null
                    replay = null
                }
            }
            panel == GuidePanel.Navigation -> panel = GuidePanel.Categories
            categoriesOpen -> panel = GuidePanel.Grid
            cursor.value.freeScroll -> cursor.value = cursor.value.pinned(clockSeconds())
            else -> category = null
        }
    }
    BackHandler(enabled = selected != null, onBack = ::back)
    val accountProblem = groupsProblem?.takeUnless { it == ProviderProblem.PROVIDER }
    if (accountProblem != null) {
        LiveColumn(stringResource(R.string.live_tv)) {
            Text(stringResource(accountProblem.messageId()))
            RetryButton { groupsAttempt++ }
            Button(onClick = onEdit) { Text(stringResource(R.string.live_tv_playlists)) }
        }
        // Keep a rejected or expired subscription from resuming a previous tune on retry.
        LaunchedEffect(accountProblem) {
            fullscreen = false
            tuned = null
            replay = null
        }
        return
    }
    if (guide.showPreview && tuned == null && !lineup.isNullOrEmpty()) {
        LaunchedEffect(lineup.first().id) { tuned = LiveTune(lineup, 0, selected) }
    }
    val categories = remember(groups) {
        listOf(Category.Favorites, Category.All) + groups.orEmpty().map { Category.Group(it) }
    }
    // Keep Back on the common parent so a hold that expands the preview also
    // consumes the release, even after focus has moved to the full-screen player.
    val backPress = remember(selected) { GuidePress() }
    // The sidebar and grid share one displacement, including when a slide reverses.
    // Only the header narrows to leave the preview fixed in the top right.
    val sidebarWidth = when (panel) {
        GuidePanel.Grid -> 0.dp
        GuidePanel.Categories -> CategorySidebarWidth + LiveIconWidth
        GuidePanel.Navigation -> CategorySidebarWidth + LiveNavigationWidth
    }
    val slide = animateDpAsState(sidebarWidth, tween(200), label = "guide sidebar")
    val previewSpace = if (guide.showPreview && (hasGrid || tunedChannel != null)) guide.previewWidth + 16.dp else 0.dp
    val header = Modifier.layout { measurable, constraints ->
        val child = measurable.measure(constraints.offset(horizontal = -slide.value.roundToPx()))
        layout(child.width, child.height) { child.placeRelative(0, 0) }
    }.padding(end = previewSpace)
    Box(Modifier.fillMaxSize().onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        if (selected == null || key.keyCode != KeyEvent.KEYCODE_BACK) return@onPreviewKeyEvent false
        backPress.handle(key, ::back) {
            if (!helpOpen && !fullscreen && tuned != null && editor == null && !updating) {
                panel = GuidePanel.Grid
                fullscreen = true
            } else {
                back()
            }
        }
        true
    }) {
        if (!fullscreen) LiveColumn(
            title = if (hasGrid) null else selected?.title() ?: stringResource(R.string.live_tv_groups),
            modifier = Modifier.offset { IntOffset(slide.value.roundToPx(), 0) }
                .padding(end = if (hasGrid) 0.dp else previewSpace),
        ) {
            if (cached) {
                Text(stringResource(R.string.live_tv_cached), modifier = header)
                Button(onClick = ::retry) { Text(stringResource(R.string.live_tv_retry)) }
            }
            when {
                selected == null -> {
                    if (groupsProblem != null) {
                        Text(stringResource(if (groups == null) R.string.live_tv_provider_error else R.string.live_tv_cached))
                        Button(onClick = { groupsAttempt++ }) { Text(stringResource(R.string.live_tv_retry)) }
                    } else if (groups == null) {
                        Text(stringResource(R.string.live_tv_loading))
                    }
                    CategoryList(categories, lastCategory, onSelect = ::select, onEdit = onEdit)
                }
                blockingProblem != null || lineup.isNullOrEmpty() || favorites == null -> {
                    val message = blockingProblem ?: when {
                        lineup == null || favorites == null -> R.string.live_tv_loading
                        selected == Category.Favorites -> R.string.live_tv_empty_favorites
                        else -> R.string.live_tv_empty_channels
                    }
                    Text(stringResource(message))
                    val focus = remember { FocusRequester() }
                    Button(
                        onClick = { if (blockingProblem != null) retry() else panel = GuidePanel.Categories },
                        modifier = Modifier.focusRequester(focus).onPreviewKeyEvent {
                            val event = it.nativeKeyEvent
                            if (event.keyCode != KeyEvent.KEYCODE_DPAD_LEFT) return@onPreviewKeyEvent false
                            if (event.action == KeyEvent.ACTION_DOWN) panel = GuidePanel.Categories
                            true
                        },
                    ) {
                        Text(stringResource(if (blockingProblem != null) R.string.live_tv_retry else R.string.live_tv_groups))
                    }
                    LaunchedEffect(categoriesOpen) { if (!categoriesOpen) focus.requestFocus() }
                }
                else -> key(selected) {
                    LiveGuide(
                        header = header,
                        options = guide,
                        category = selected.title(),
                        helpOpen = helpOpen,
                        openHelp = { helpRequested = true },
                        editor = editor,
                        updating = updating,
                        startEdit = { editor = it },
                        panel = panel,
                        openCategories = { panel = GuidePanel.Categories },
                        channels = lineup,
                        logos = logos,
                        archiveDays = archiveDays,
                        favorites = favorites.orEmpty(),
                        schedules = schedules,
                        cursor = cursor,
                        tune = { index, expand, program ->
                            val channel = lineup[index]
                            val inPreview = tunedChannel?.id == channel.id && replay?.program == program
                            tuned = LiveTune(lineup, index, selected)
                            if (!inPreview) replay = program?.let { ReplayRequest(it) }
                            if (!guide.showPreview || inPreview || expand) fullscreen = true
                        },
                        toggle = { channel ->
                            saveChanges { favorites = store.toggle(connection.login, channel) }
                        },
                    )
                }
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
        if (confirmFavorites && draft is GuideEditor.Favorites) {
            val dismiss = { confirmFavorites = false }
            TvDialog(
                title = stringResource(R.string.live_tv_save_favorites),
                onDismissRequest = dismiss,
                modifier = Modifier.dismissGuideDialogOnBack(dismiss),
                actions = listOf(
                    TvDialogAction(stringResource(R.string.live_tv_save), onClick = {
                        dismiss()
                        saveChanges { favorites = store.saveFavorites(connection.login, draft) }
                    }),
                    TvDialogAction(stringResource(R.string.live_tv_discard), onClick = {
                        dismiss()
                        editor = null
                    }),
                ),
            )
        }
        tunedChannel?.let { channel ->
            val video = if (fullscreen) Modifier.fillMaxSize() else Modifier.align(Alignment.TopEnd)
                .padding(top = 24.dp, end = 48.dp).width(guide.previewWidth).aspectRatio(16f / 9f)
            val recent = remember(history, channel.id, logos) {
                history.filterNot { it.id == channel.id }.map { it.copy(logo = logos[it.id]) }
            }
            LiveChannelPlayer(
                recent = recent,
                onWatched = { watched.trySend(channel) },
                onRecall = { target ->
                    // History can span groups. Prefer the original lineup for channel keys.
                    val source = sequenceOf(tuned?.lineup, lineup, allChannels, history)
                        .filterNotNull().mapNotNull { list ->
                            val index = list.indexOfFirst { it.id == target.id }
                            if (index >= 0) LiveTune(list, index, when {
                                list === tuned?.lineup -> tuned?.category
                                list === lineup -> selected
                                list === allChannels -> Category.All
                                else -> null
                            }) else null
                        }.firstOrNull()
                    if (source != null) {
                        replay = null
                        tuned = source
                    }
                },
                provider = connection.provider,
                channel = channel,
                logo = channel.logo ?: logos[channel.id],
                schedules = schedules,
                fullscreen = fullscreen,
                bannerState = banner,
                modifier = video,
                archiveDays = archiveDays[channel.id] ?: 0,
                replay = replay,
                onReplay = { replay = it },
                onLive = { replay = null },
            ) { direction ->
                if (fullscreen) {
                    replay = null
                    tuned = tuned?.step(direction)
                }
            }
        }
        if (helpOpen) {
            GuideNavigationHelp(guide.showPreview, ::dismissHelp, Modifier.align(Alignment.BottomCenter))
        }
        if (selected != null && !fullscreen) {
            CategorySidebar(
                slide = slide,
                panel = panel,
                navigation = navigation,
                categories = categories,
                active = selected,
                onPanel = { panel = it },
                onSelect = ::select,
            )
        }
    }
}

@Composable
private fun LiveColumn(
    title: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = 48.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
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
    val canReusePassword = saved != null && address.trim() == saved.address && username == saved.username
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
            TvMarqueeField(password, { password = it }, Icons.Filled.Lock,
                stringResource(if (canReusePassword) R.string.live_tv_keep_password else R.string.live_tv_password),
                isSecure = true, focusRequester = passwordFocus, enabled = !loading, imeAction = ImeAction.Done,
                onImeAction = { connectFocus.requestFocus() })
            Button(
                enabled = !loading && address.isNotBlank() && username.isNotBlank() && (password.isNotEmpty() || canReusePassword),
                modifier = Modifier.focusRequester(connectFocus),
                onClick = {
                    if (!loading) {
                        loading = true
                        problem = null
                        scope.launch {
                            try {
                                val login = ProviderLogin(address.trim(), username, password.ifEmpty { checkNotNull(saved).password })
                                login.provider() // Validate the address before deriving the lineup key.
                                val updated = LivePlaylist(login, enabled = playlist?.enabled ?: true)
                                connect(updated.copy(name = name.trim().ifBlank { updated.name }))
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

private fun Category.key() = when (this) {
    Category.Favorites -> "favorites"
    Category.All -> "all"
    is Category.Group -> "group-${group.id}"
}

@Composable
private fun CategorySidebar(
    slide: State<Dp>,
    panel: GuidePanel,
    navigation: LiveNavigation,
    categories: List<Category>,
    active: Category,
    onPanel: (GuidePanel) -> Unit,
    onSelect: (Category) -> Unit,
) {
    if (panel == GuidePanel.Grid && slide.value == 0.dp) return
    LiveNavigationSidebar(
        navigation = navigation,
        width = slide.value - CategorySidebarWidth,
        expanded = panel == GuidePanel.Navigation,
        onCategories = { onPanel(GuidePanel.Categories) },
        onGuide = { onPanel(GuidePanel.Grid) },
    )
    Column(
        Modifier.fillMaxHeight().width(CategorySidebarWidth)
            .offset { IntOffset(slide.value.roundToPx() - CategorySidebarWidth.roundToPx(), 0) }
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 28.dp, end = 18.dp, top = 28.dp, bottom = 22.dp)
            .onPreviewKeyEvent {
                val event = it.nativeKeyEvent
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                            onPanel(GuidePanel.Navigation)
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onPanel(GuidePanel.Grid)
                        true
                    }
                    else -> false
                }
            },
    ) {
        Text(stringResource(R.string.live_tv_groups), style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(bottom = 12.dp))
        CategoryList(
            categories, active, onSelect,
            open = panel != GuidePanel.Grid,
            navigationOpen = panel == GuidePanel.Navigation,
        )
    }
}

@Composable
private fun CategoryList(
    categories: List<Category>,
    active: Category,
    onSelect: (Category) -> Unit,
    onEdit: (() -> Unit)? = null,
    open: Boolean = true,
    navigationOpen: Boolean = false,
) {
    val sidebar = onEdit == null
    val activeKey = active.key()
    // Browsing groups should not change which one the guide displays.
    var highlighted by remember(open, activeKey) { mutableStateOf(activeKey) }
    val initial = categories.indexOfFirst { it.key() == highlighted }.coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (initial - 2).coerceAtLeast(0))
    val focus = remember { FocusRequester() }
    var needsFocus by remember(open, navigationOpen) { mutableStateOf(open && !navigationOpen) }
    // The exit animation may still own a scrolled list when the user immediately reopens it.
    LaunchedEffect(open, navigationOpen, initial) {
        if (needsFocus && state.layoutInfo.visibleItemsInfo.none { it.index == initial }) {
            state.scrollToItem((initial - 2).coerceAtLeast(0))
        }
    }
    LazyColumn(
        state = state,
        modifier = if (sidebar) Modifier.fillMaxWidth() else Modifier.fillMaxWidth(.8f),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(categories, key = { _, item -> item.key() }) { i, item ->
            val boundary = if (sidebar) Modifier.semantics { selected = item.key() == activeKey }.onPreviewKeyEvent {
                val code = it.nativeKeyEvent.keyCode
                (i == 0 && code == KeyEvent.KEYCODE_DPAD_UP) ||
                    (i == categories.lastIndex && code == KeyEvent.KEYCODE_DPAD_DOWN)
            } else Modifier
            Button(
                onClick = { onSelect(item) },
                modifier = Modifier.fillMaxWidth().then(boundary)
                    .then(if (initial == i) Modifier.focusRequester(focus) else Modifier)
                    .onFocusChanged { if (it.isFocused && sidebar) highlighted = item.key() },
            ) {
                if (item == Category.Favorites || item == Category.All) {
                    Icon(
                        if (item == Category.Favorites) Icons.Filled.Favorite else Icons.AutoMirrored.Filled.List,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 8.dp).width(18.dp),
                    )
                }
                Text(item.title(), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sidebar && item.key() == activeKey) {
                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.width(18.dp))
                }
            }
            if (i == initial && needsFocus) LaunchedEffect(open, navigationOpen) {
                focus.requestFocus()
                needsFocus = false
            }
            if (item == Category.All && onEdit != null) {
                Button(onClick = onEdit, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text(stringResource(R.string.live_tv_playlists))
                }
            }
        }
    }
}
