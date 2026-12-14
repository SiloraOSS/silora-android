package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Button
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialogDefaults

internal class DuplicatePlaylist : Exception()

private enum class PlaylistPage { List, Actions, Edit, Remove }

@Composable
internal fun PlaylistManager(
    store: LiveTvStore,
    onDismiss: () -> Unit,
) {
    var playlists by remember { mutableStateOf<List<LivePlaylist>?>(null) }
    var page by remember { mutableStateOf(PlaylistPage.List) }
    var selected by remember { mutableIntStateOf(-1) }
    var message by remember { mutableStateOf<Int?>(null) }
    var operation by remember { mutableStateOf<Job?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val directory = LocalContext.current.cacheDir
    val refreshes = playlistRefreshes()
    val items = playlists.orEmpty()
    val current = items.getOrNull(selected)
    val active = items.firstOrNull { it.enabled }
    val busy = operation?.isActive == true

    fun show(next: PlaylistPage) {
        page = next
        message = null
    }

    fun back() {
        if (busy) {
            if (refreshing) operation?.cancel()
            return
        }
        when (page) {
            PlaylistPage.List -> onDismiss()
            PlaylistPage.Actions -> show(PlaylistPage.List)
            PlaylistPage.Remove -> show(PlaylistPage.Actions)
            PlaylistPage.Edit -> show(if (current == null) PlaylistPage.List else PlaylistPage.Actions)
        }
    }

    fun runAction(action: suspend () -> Unit) {
        if (operation?.isActive == true) return
        message = null
        operation = scope.launch {
            try {
                action()
            } catch (failure: ProviderFailure) {
                message = failure.problem.messageId()
            } catch (_: LiveTvStorageFailure) {
                message = R.string.live_tv_storage_error
            } catch (_: IOException) {
                message = R.string.live_tv_refresh_error
            } finally {
                refreshing = false
                operation = null
            }
        }
    }

    fun update(updated: List<LivePlaylist>, index: Int) {
        selected = index
        playlists = updated
        show(PlaylistPage.List)
    }

    fun move(to: Int) = runAction {
        val changed = items.toMutableList()
        changed.add(to, changed.removeAt(selected))
        store.savePlaylists(items, changed)
        update(changed, to)
    }

    fun load() = runAction {
        playlists = store.playlists()
        selected = if (playlists.isNullOrEmpty()) -1 else 0
    }

    LaunchedEffect(store) { load() }
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(TvDialogDefaults.Scrim).padding(24.dp), contentAlignment = Alignment.Center) {
            CompositionLocalProvider(LocalContentColor provides colors.onSurfaceVariant) {
                key(page, playlists != null) {
                    val first = remember { FocusRequester() }
                    Column(
                        Modifier.width(468.dp).background(colors.surfaceVariant, TvDialogDefaults.Shape)
                            .verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val title = when (page) {
                            PlaylistPage.List -> stringResource(R.string.live_tv_playlists)
                            PlaylistPage.Edit -> stringResource(if (current == null) R.string.live_tv_add_playlist else R.string.live_tv_edit_playlist)
                            else -> requireNotNull(current).name
                        }
                        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (busy) Text(stringResource(if (refreshing) R.string.live_tv_refreshing else R.string.live_tv_loading))
                        message?.let { Text(stringResource(it)) }
                        when (page) {
                            PlaylistPage.List -> if (playlists == null) {
                                if (message != null) PlaylistButton(R.string.live_tv_retry, first, ::load)
                            } else {
                                Text(stringResource(R.string.live_tv_playlists_hint), style = MaterialTheme.typography.bodyMedium)
                                items.forEachIndexed { index, item ->
                                    Button(
                                        onClick = { selected = index; show(PlaylistPage.Actions) },
                                        modifier = Modifier.fillMaxWidth().then(if (index == selected) Modifier.focusRequester(first) else Modifier),
                                    ) {
                                        Text(item.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(stringResource(when {
                                            !item.enabled -> R.string.live_tv_disabled
                                            item == active -> R.string.live_tv_active
                                            else -> R.string.live_tv_enabled
                                        }))
                                    }
                                }
                                PlaylistButton(R.string.live_tv_add_playlist, first.takeIf { current == null }) {
                                    selected = -1
                                    show(PlaylistPage.Edit)
                                }
                            }
                            PlaylistPage.Actions -> {
                                val item = requireNotNull(current)
                                PlaylistButton(R.string.live_tv_edit_playlist, first) { if (!busy) show(PlaylistPage.Edit) }
                                PlaylistButton(if (item.enabled) R.string.live_tv_disable else R.string.live_tv_enable) {
                                    runAction {
                                        val changed = items.toMutableList()
                                        changed[selected] = item.copy(enabled = !item.enabled)
                                        store.savePlaylists(items, changed)
                                        update(changed, selected)
                                    }
                                }
                                if (item.enabled) PlaylistButton(R.string.live_tv_refresh_playlist) {
                                    runAction {
                                        refreshing = true
                                        refreshes.refresh(store, item, directory)
                                        message = R.string.live_tv_refreshed
                                    }
                                }
                                if (selected > 0) PlaylistButton(R.string.live_tv_move_up) { move(selected - 1) }
                                if (selected < items.lastIndex) PlaylistButton(R.string.live_tv_move_down) { move(selected + 1) }
                                PlaylistButton(R.string.live_tv_remove_playlist) { if (!busy) show(PlaylistPage.Remove) }
                            }
                            PlaylistPage.Edit -> ProviderForm(current) { item ->
                                if (items.withIndex().any { (i, other) -> i != selected && other.key == item.key }) {
                                    throw DuplicatePlaylist()
                                }
                                val groups = if (current?.login != item.login) item.login.provider().groups() else null
                                val changed = items.toMutableList()
                                val index = if (current == null) items.size else selected
                                if (current == null) changed.add(item) else changed[index] = item
                                store.savePlaylists(items, changed)
                                if (groups != null) store.cacheGroups(item.login, groups)
                                update(changed, index)
                            }
                            PlaylistPage.Remove -> {
                                val item = requireNotNull(current)
                                Text(stringResource(R.string.live_tv_remove_confirm))
                                PlaylistButton(R.string.live_tv_cancel, first, ::back)
                                PlaylistButton(R.string.live_tv_remove_playlist) {
                                    runAction {
                                        val changed = store.removePlaylist(items, item)
                                        refreshes.take(store.visitKey(item.login))?.close()
                                        update(changed, selected.coerceAtMost(changed.lastIndex))
                                    }
                                }
                            }
                        }
                    }
                    if (page != PlaylistPage.Edit && (playlists != null || message != null)) {
                        LaunchedEffect(first) { first.requestFocus() }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistButton(label: Int, focus: FocusRequester? = null, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth().then(focus?.let { Modifier.focusRequester(it) } ?: Modifier)) {
        Text(stringResource(label))
    }
}
