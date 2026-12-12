package org.siloserver.silo.tv.ui.screens.livetv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeField

private class ConnectedProvider(
    val login: ProviderLogin,
    val provider: XtreamProvider,
    val groups: List<LiveGroup>,
)

@Composable
internal fun TvLiveScreen(store: LiveTvStore) {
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
                val provider = login.provider()
                connected = ConnectedProvider(login, provider, provider.groups())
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
                val provider = login.provider()
                val groups = provider.groups()
                store.save(login)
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
    var lastGroup by remember { mutableIntStateOf(0) }
    var channels by remember(group) { mutableStateOf<List<LiveChannel>?>(null) }
    var favorites by remember { mutableStateOf<Map<Long, String>?>(null) }
    var tuned by remember { mutableStateOf<Int?>(null) }
    var lastChannel by remember(group, showingFavorites) { mutableIntStateOf(0) }
    var error by remember(group, showingFavorites) { mutableStateOf<Int?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var updating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val selectedGroup = group
    LaunchedEffect(connection, selectedGroup, showingFavorites, attempt) {
        error = null
        try {
            favorites = store.favorites(connection.login)
            if (selectedGroup != null) channels = connection.provider.channels(selectedGroup)
        } catch (failure: ProviderFailure) {
            error = failure.problem.messageId()
        } catch (_: LiveTvStorageFailure) {
            error = R.string.live_tv_storage_error
        }
    }

    val lineup = if (showingFavorites) remember(favorites) {
        favorites?.map { LiveChannel(it.key, it.value) }
    } else channels
    val index = tuned
    BackHandler(enabled = selectedGroup != null || showingFavorites) {
        if (tuned != null) tuned = null else {
            showingFavorites = false
            group = null
        }
    }
    if (lineup != null && index != null && index in lineup.indices) {
        LiveChannelPlayer(connection.provider, lineup[index]) { direction ->
            val next = Math.floorMod((tuned ?: index) + direction, lineup.size)
            lastChannel = next
            tuned = next
        }
        return
    }
    val favoritesTitle = stringResource(R.string.live_tv_favorites)
    LiveColumn(if (showingFavorites) favoritesTitle else selectedGroup?.name ?: stringResource(R.string.live_tv_groups)) {
        when {
            error != null -> {
                Text(stringResource(error!!))
                RetryButton { attempt++ }
            }
            selectedGroup == null && !showingFavorites -> {
                val options = listOf(favoritesTitle, stringResource(R.string.live_tv_edit)) + connection.groups.map { it.name }
                LiveList(options, lastGroup, { it }) { i ->
                    lastGroup = i
                    when (i) {
                        0 -> showingFavorites = true
                        1 -> onEdit()
                        else -> group = connection.groups[i - 2]
                    }
                }
            }
            lineup == null || favorites == null -> Text(stringResource(R.string.live_tv_loading))
            lineup.isEmpty() -> Text(stringResource(if (showingFavorites) R.string.live_tv_empty_favorites else R.string.live_tv_empty_channels))
            else -> LiveList(
                lineup, lastChannel.coerceIn(lineup.indices), { it.name }, itemKey = { _, channel -> channel.id },
                action = { channel ->
                    val selected = favorites?.containsKey(channel.id) == true
                    Button(onClick = {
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
                    }) { Text(stringResource(if (selected) R.string.live_tv_remove_favorite else R.string.live_tv_add_favorite)) }
                },
            ) { i ->
                lastChannel = i
                tuned = i
            }
        }
    }
}

@Composable
private fun LiveColumn(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = 48.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium)
        content()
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
    action: (@Composable (T) -> Unit)? = null,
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
                    modifier = Modifier.fillMaxWidth(if (action == null) .8f else .65f)
                        .then(if (index == initial) Modifier.focusRequester(focus) else Modifier),
                ) { Text(name(item), maxLines = 1) }
                action?.invoke(item)
            }
            if (needsFocus && index == initial) LaunchedEffect(Unit) {
                focus.requestFocus()
                needsFocus = false
            }
        }
    }
}
