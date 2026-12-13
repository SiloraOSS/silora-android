package org.siloserver.silo.tv.ui.screens.livetv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeField

internal val GuidePreviewWidth = 176.dp

private class ConnectedProvider(
    val login: ProviderLogin,
    val provider: XtreamProvider,
    val initialGroups: List<LiveGroup>? = null,
)

@Composable
internal fun TvLiveScreen(
    store: LiveTvStore,
    openProvider: (ProviderLogin) -> XtreamProvider = ProviderLogin::provider,
) {
    var saved by remember { mutableStateOf<ProviderLogin?>(null) }
    var connected by remember { mutableStateOf<ConnectedProvider?>(null) }
    var editing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(attempt) {
        error = null
        try {
            val login = store.login()
            saved = login
            if (login == null) {
                editing = true
            } else {
                val provider = openProvider(login)
                connected = ConnectedProvider(login, provider)
            }
        } catch (failure: ProviderFailure) {
            error = failure.problem.messageId()
        } catch (_: LiveTvStorageFailure) {
            error = R.string.live_tv_storage_error
        }
    }

    BackHandler(enabled = editing && saved != null) { editing = false }
    val current = connected
    if (!editing && current != null) {
        LiveBrowser(store, current, onEdit = { editing = true })
        return
    }
    LiveColumn(stringResource(R.string.live_tv)) {
        if (editing) {
            ProviderForm(saved) { login ->
                val provider = openProvider(login)
                val groups = provider.groups()
                store.save(login)
                store.cacheGroups(login, groups)
                saved = login
                connected = ConnectedProvider(login, provider, groups)
                editing = false
            }
        } else if (error != null) {
            Text(stringResource(error!!))
            RetryButton { attempt++ }
            if (saved != null) Button(onClick = { editing = true }) { Text(stringResource(R.string.live_tv_edit)) }
        } else {
            Text(stringResource(R.string.live_tv_loading))
        }
    }
}

@Composable
private fun LiveBrowser(store: LiveTvStore, connection: ConnectedProvider, onEdit: () -> Unit) {
    var group by remember { mutableStateOf<LiveGroup?>(null) }
    var showingFavorites by remember { mutableStateOf(false) }
    var lastMenuItem by remember { mutableStateOf<Any>(0) }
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
    var channels by remember(group) { mutableStateOf<List<LiveChannel>?>(null) }
    var favorites by remember { mutableStateOf<Map<Long, String>?>(null) }
    var playingLineup by remember { mutableStateOf<List<LiveChannel>?>(null) }
    var tuned by remember { mutableIntStateOf(0) }
    var tunedChannel by remember(connection) { mutableStateOf<LiveChannel?>(null) }
    var logos by remember(connection) { mutableStateOf(emptyMap<Long, ChannelLogo>()) }
    val cursor = remember(group, showingFavorites) { mutableStateOf(GuidePosition(System.currentTimeMillis() / 1000)) }
    val schedules = remember(connection) { GuideSchedules(connection.provider) }
    val directory = LocalContext.current.cacheDir
    LaunchedEffect(schedules) {
        logos = store.cachedLogos(connection.login) + logos
        snapshotFlow { group != null || showingFavorites }.first { it }
        schedules.maintainIndex(directory) { fresh ->
            logos = fresh
            store.cacheLogos(connection.login, fresh)
        }
    }
    var error by remember(group, showingFavorites) { mutableStateOf<Int?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var updating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val selectedGroup = group
    LaunchedEffect(connection, selectedGroup, showingFavorites, attempt) {
        error = null
        try {
            favorites = store.favorites(connection.login)
            if (selectedGroup != null) {
                channels = store.cachedChannels(connection.login, selectedGroup)
                val fresh = connection.provider.channels(selectedGroup)
                channels = fresh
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

    val lineup = if (showingFavorites) remember(favorites) {
        favorites?.map { LiveChannel(it.key, it.value) }
    } else channels
    val playing = playingLineup
    BackHandler(enabled = selectedGroup != null || showingFavorites) {
        if (playing != null) playingLineup = null else {
            showingFavorites = false
            group = null
        }
    }
    val accountProblem = groupsProblem?.takeUnless { it == ProviderProblem.PROVIDER }
    if (accountProblem != null) {
        LiveColumn(stringResource(R.string.live_tv)) {
            Text(stringResource(accountProblem.messageId()))
            RetryButton { groupsAttempt++ }
            Button(onClick = onEdit) { Text(stringResource(R.string.live_tv_edit)) }
        }
        // Keep a rejected or expired subscription from resuming a previous tune on retry.
        LaunchedEffect(accountProblem) {
            playingLineup = null
            tunedChannel = null
        }
        return
    }
    val opening = lineup?.firstOrNull()
    LaunchedEffect(opening?.id) {
        if (tunedChannel == null && opening != null) tunedChannel = opening
    }
    val favoritesTitle = stringResource(R.string.live_tv_favorites)
    Box(Modifier.fillMaxSize()) {
        if (playing == null) LiveColumn(
            title = if (showingFavorites) favoritesTitle else selectedGroup?.name ?: stringResource(R.string.live_tv_groups),
            preview = tunedChannel != null,
        ) {
            if (channels != null && error == R.string.live_tv_provider_error) {
                Text(stringResource(R.string.live_tv_cached))
                Button(onClick = { attempt++ }) { Text(stringResource(R.string.live_tv_retry)) }
            }
            when {
                error != null && (channels == null || error != R.string.live_tv_provider_error) -> {
                    Text(stringResource(error!!))
                    RetryButton { attempt++ }
                }
                selectedGroup == null && !showingFavorites -> {
                    val catalog = groups.orEmpty()
                    if (groupsProblem != null) {
                        Text(stringResource(if (groups == null) R.string.live_tv_provider_error else R.string.live_tv_cached))
                        Button(onClick = { groupsAttempt++ }) { Text(stringResource(R.string.live_tv_retry)) }
                    } else if (groups == null) {
                        Text(stringResource(R.string.live_tv_loading))
                    }
                    val options = listOf(favoritesTitle, stringResource(R.string.live_tv_edit)) + catalog.map { it.name }
                    val initial = when (val item = lastMenuItem) {
                        is Int -> item
                        else -> catalog.indexOfFirst { it.id == item }.let { if (it < 0) 0 else it + 2 }
                    }
                    LiveList(options, initial, { it }, itemKey = { i, _ ->
                        if (i < 2) i else catalog[i - 2].id
                    }) { i ->
                        lastMenuItem = if (i < 2) i else catalog[i - 2].id
                        when (i) {
                            0 -> showingFavorites = true
                            1 -> onEdit()
                            else -> group = catalog[i - 2]
                        }
                    }
                }
                lineup == null || favorites == null -> Text(stringResource(R.string.live_tv_loading))
                lineup.isEmpty() -> Text(stringResource(if (showingFavorites) R.string.live_tv_empty_favorites else R.string.live_tv_empty_channels))
                else -> LiveGuide(
                    channels = lineup,
                    logos = logos,
                    favorites = favorites.orEmpty(),
                    schedules = schedules,
                    cursor = cursor,
                    tune = { index ->
                        cursor.value = cursor.value.copy(followNow = false)
                        tunedChannel = lineup[index]
                        tuned = index
                        playingLineup = lineup
                    },
                    toggle = { channel ->
                        if (!updating) {
                            updating = true
                            scope.launch {
                                try {
                                    favorites = store.toggle(connection.login, channel)
                                } catch (_: LiveTvStorageFailure) {
                                    error = R.string.live_tv_storage_error
                                } finally {
                                    updating = false
                                }
                            }
                        }
                    },
                )
            }
        }
        tunedChannel?.let { channel ->
            val fullscreen = playing != null
            val video = if (fullscreen) Modifier.fillMaxSize() else Modifier.align(Alignment.TopEnd)
                .padding(top = 24.dp, end = 48.dp).width(GuidePreviewWidth).aspectRatio(16f / 9f)
            LiveChannelPlayer(connection.provider, channel, channel.logo ?: logos[channel.id], schedules, fullscreen, video) { direction ->
                if (playing != null) {
                    tuned = Math.floorMod(tuned + direction, playing.size)
                    tunedChannel = playing[tuned]
                }
            }
        }
    }
}

@Composable
private fun LiveColumn(title: String, preview: Boolean = false, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = 48.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            Text(title, modifier = Modifier.padding(end = if (preview) GuidePreviewWidth + 12.dp else 0.dp), style = MaterialTheme.typography.headlineMedium, maxLines = 1)
            content()
        }
    }
}

@Composable
private fun RetryButton(onRetry: () -> Unit) {
    val focus = remember { FocusRequester() }
    Button(onClick = onRetry, modifier = Modifier.focusRequester(focus)) { Text(stringResource(R.string.live_tv_retry)) }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

private fun ProviderProblem.messageId() = when (this) {
    ProviderProblem.ADDRESS -> R.string.live_tv_bad_address
    ProviderProblem.LOGIN -> R.string.live_tv_bad_login
    ProviderProblem.FORMAT -> R.string.live_tv_bad_format
    ProviderProblem.PROVIDER -> R.string.live_tv_provider_error
}

@Composable
private fun ProviderForm(saved: ProviderLogin?, connect: suspend (ProviderLogin) -> Unit) {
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
    TvSelectToShowImeHost {
        Column(Modifier.width(420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.live_tv_setup))
            TvMarqueeField(address, { address = it }, Icons.Filled.Link, stringResource(R.string.live_tv_address),
                keyboardType = KeyboardType.Uri, focusRequester = addressFocus, enabled = !loading,
                onImeAction = { usernameFocus.requestFocus() })
            TvMarqueeField(username, { username = it }, Icons.Filled.Person, stringResource(R.string.live_tv_username),
                focusRequester = usernameFocus, enabled = !loading, onImeAction = { passwordFocus.requestFocus() })
            TvMarqueeField(password, { password = it }, Icons.Filled.Lock, stringResource(R.string.live_tv_password),
                isSecure = true, focusRequester = passwordFocus, enabled = !loading, imeAction = ImeAction.Done,
                onImeAction = { connectFocus.requestFocus() })
            Button(
                enabled = !loading && address.isNotBlank() && username.isNotBlank() && password.isNotEmpty(),
                modifier = Modifier.focusRequester(connectFocus),
                onClick = {
                    if (!loading) {
                        loading = true
                        problem = null
                        scope.launch {
                            try {
                                connect(ProviderLogin(address.trim(), username, password))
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
            ) { Text(stringResource(if (loading) R.string.live_tv_loading else R.string.live_tv_connect)) }
            problem?.let { Text(stringResource(it)) }
        }
    }
    LaunchedEffect(problem) {
        if (problem == null) addressFocus.requestFocus() else connectFocus.requestFocus()
    }
}

@Composable
private fun <T> LiveList(
    items: List<T>,
    initial: Int,
    name: (T) -> String,
    itemKey: ((Int, T) -> Any)? = null,
    select: (Int) -> Unit,
) {
    val focus = remember { FocusRequester() }
    val state = rememberLazyListState(initialFirstVisibleItemIndex = initial)
    var needsFocus by remember { mutableStateOf(true) }
    LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(items, key = itemKey) { index, item ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { select(index) },
                    modifier = Modifier.fillMaxWidth(.8f)
                        .then(if (index == initial) Modifier.focusRequester(focus) else Modifier),
                ) { Text(name(item), maxLines = 1) }
            }
            if (needsFocus && index == initial) LaunchedEffect(Unit) {
                focus.requestFocus()
                needsFocus = false
            }
        }
    }
}
