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
import androidx.compose.runtime.mutableStateMapOf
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
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.tv.material3.Button
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.siloserver.silo.common.livetv.EpgSource
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.PlaylistUpdatePolicy
import org.siloserver.silo.common.livetv.ProviderFailure
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialogDefaults

internal class DuplicatePlaylist : Exception()

private enum class PlaylistPage { List, Details, Edit, Remove }

@Composable
internal fun PlaylistManager(
    store: LiveTvStore,
    openProvider: (ProviderLogin) -> XtreamProvider = ProviderLogin::provider,
    onDismiss: () -> Unit,
) {
    var playlists by remember { mutableStateOf<List<LivePlaylist>?>(null) }
    var page by remember { mutableStateOf(PlaylistPage.List) }
    var selected by remember { mutableIntStateOf(-1) }
    var message by remember { mutableStateOf<Int?>(null) }
    var operation by remember { mutableStateOf<Job?>(null) }
    val manual = remember { mutableStateMapOf<PlaylistUpdate, Job>() }
    val scope = rememberCoroutineScope()
    val directory = LocalContext.current.cacheDir
    val refreshes = playlistRefreshes()
    val recordings = rememberDvrChangeGuard()
    val items = playlists.orEmpty()
    val current = items.getOrNull(selected)
    val busy = operation?.isActive == true

    // Cancel only requests made from this page. Other callers may still
    // be waiting for the same background update.
    fun cancelUpdates() {
        manual.values.toList().forEach { it.cancel() }
    }

    fun show(next: PlaylistPage) {
        if (page == PlaylistPage.Details) cancelUpdates()
        page = next
        message = null
    }

    fun back() {
        if (manual.isNotEmpty()) {
            cancelUpdates()
            return
        }
        if (busy) return
        when (page) {
            PlaylistPage.List -> onDismiss()
            PlaylistPage.Details -> show(PlaylistPage.List)
            PlaylistPage.Remove -> show(PlaylistPage.Details)
            PlaylistPage.Edit -> show(if (current == null) PlaylistPage.List else PlaylistPage.Details)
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
            } catch (_: IOException) {
                message = R.string.live_tv_storage_error
            } finally {
                operation = null
            }
        }
    }

    fun refresh(item: LivePlaylist, kind: PlaylistUpdate) {
        if (operation?.isActive == true || kind in manual) return
        message = null
        val job = scope.launch {
            try {
                refreshes.refresh(store, item, directory, kind, openProvider(item.login))
                if (kind == PlaylistUpdate.Guide) store.dvrGuideChanged(item)
            } catch (_: IOException) {
                // The shared status reports a failure on the affected row.
            }
        }
        manual[kind] = job
        job.invokeOnCompletion { manual.remove(kind) }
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
    TvNavigationDialog(
        onDismissRequest = ::back,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            securePolicy = if (page == PlaylistPage.Edit) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
        ),
    ) {
        if (page == PlaylistPage.Details) {
            val item = requireNotNull(current)
            var policy by remember(item.key) { mutableStateOf<PlaylistUpdatePolicy?>(null) }
            var sources by remember(item.key, item.enabled) { mutableStateOf<List<EpgSource>?>(null) }
            var managing by remember(item.key, item.enabled) { mutableStateOf(false) }
            var editingNames by remember(item.key) { mutableStateOf(false) }
            val failed = refreshes.failedSources(store, item)
            fun saveItem(updated: LivePlaylist) = runAction {
                val changed = items.toMutableList()
                if ((item.enabled && !updated.enabled || item.transport != updated.transport) &&
                    !recordings.approve(store, item)) return@runAction
                changed[selected] = updated
                store.savePlaylists(items, changed)
                if (item.enabled && !updated.enabled) {
                    cancelUpdates()
                    refreshes.invalidate(store, item)
                }
                playlists = changed
                editingNames = false
            }

            LaunchedEffect(store, item.key, item.enabled) {
                if (!item.enabled) return@LaunchedEffect
                try {
                    policy = store.updatePolicy(item)
                    sources = store.epgSources(item)
                } catch (_: IOException) {
                    message = R.string.live_tv_storage_error
                }
            }
            PlaylistDetails(
                store = store,
                playlist = item,
                policy = policy,
                sources = sources,
                failedSources = failed,
                onSources = {
                    if (!busy) {
                        message = null
                        managing = true
                    }
                },
                channels = refreshes.report(store, item, PlaylistUpdate.Channels),
                guide = refreshes.report(store, item, PlaylistUpdate.Guide),
                manual = manual.toMap().keys,
                message = message,
                onEdit = { if (!busy) show(PlaylistPage.Edit) },
                onNames = { if (!busy) { message = null; editingNames = true } },
                onEnable = { saveItem(item.copy(enabled = it)) },
                onGenreColors = { saveItem(item.copy(genreColors = it)) },
                onTransport = { saveItem(item.copy(transport = it)) },
                onRefresh = { refresh(item, it) },
                onPolicy = { changed ->
                    runAction {
                        store.saveUpdatePolicy(item, changed)
                        if (policy?.guideDays != changed.guideDays || policy?.pastDays != changed.pastDays) {
                            refreshes.sourcesChanged(store, item)
                        }
                        store.dvrGuideChanged(item)
                        policy = changed
                    }
                },
                onMoveUp = if (selected > 0) ({ move(selected - 1) }) else null,
                onMoveDown = if (selected < items.lastIndex) ({ move(selected + 1) }) else null,
                onRemove = { if (!busy) show(PlaylistPage.Remove) },
            )
            if (editingNames) {
                ChannelNameEditor(item.channelNames, busy, message,
                    onSave = { saveItem(item.copy(channelNames = it)) },
                    onDismiss = { message = null; editingNames = false })
            }
            val currentSources = sources
            if (managing && currentSources != null) {
                EpgSourceManager(
                    sources = currentSources,
                    failed = failed,
                    busy = busy,
                    message = message,
                    onSave = { changed, saved ->
                        runAction {
                            store.saveEpgSources(item, currentSources, changed)
                            refreshes.sourcesChanged(store, item)
                            store.dvrGuideChanged(item)
                            sources = changed
                            saved()
                        }
                    },
                    onDismiss = {
                        message = null
                        managing = false
                    },
                )
            }
            return@TvNavigationDialog
        }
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
                        if (busy) Text(stringResource(R.string.live_tv_loading))
                        message?.let { Text(stringResource(it)) }
                        when (page) {
                            PlaylistPage.List -> if (playlists == null) {
                                if (message != null) PlaylistButton(R.string.live_tv_retry, first, ::load)
                            } else {
                                Text(stringResource(R.string.live_tv_playlists_hint), style = MaterialTheme.typography.bodyMedium)
                                items.forEachIndexed { index, item ->
                                    Button(
                                        onClick = { selected = index; show(PlaylistPage.Details) },
                                        modifier = Modifier.fillMaxWidth().then(if (index == selected) Modifier.focusRequester(first) else Modifier),
                                    ) {
                                        Text(item.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(stringResource(when {
                                            !item.enabled -> R.string.live_tv_disabled
                                            else -> R.string.live_tv_enabled
                                        }))
                                    }
                                }
                                PlaylistButton(R.string.live_tv_add_playlist, first.takeIf { current == null }) {
                                    selected = -1
                                    show(PlaylistPage.Edit)
                                }
                            }
                            PlaylistPage.Details -> Unit // Full page above.
                            PlaylistPage.Edit -> ProviderForm(current) { item ->
                                if (items.withIndex().any { (i, other) -> i != selected && other.key == item.key }) {
                                    throw DuplicatePlaylist()
                                }
                                val setup = if (current?.login != item.login) openProvider(item.login).playlistSetup() else null
                                val changed = items.toMutableList()
                                val index = if (current == null) items.size else selected
                                if (current != null && current.key != item.key && !recordings.approve(store, current)) {
                                    return@ProviderForm
                                }
                                if (current == null) changed.add(item) else changed[index] = item
                                store.savePlaylists(items, changed)
                                if (current != null && current.login != item.login) refreshes.invalidate(store, current)
                                if (setup != null) {
                                    store.cacheSubscription(item, setup.subscription)
                                    store.cacheGroups(item.login, setup.groups)
                                }
                                update(changed, index)
                            }
                            PlaylistPage.Remove -> {
                                val item = requireNotNull(current)
                                Text(stringResource(R.string.live_tv_remove_confirm))
                                PlaylistButton(R.string.live_tv_cancel, first, ::back)
                                PlaylistButton(R.string.live_tv_remove_playlist) {
                                    runAction {
                                        if (!recordings.approve(store, item)) return@runAction
                                        val changed = store.removePlaylist(items, item)
                                        refreshes.invalidate(store, item)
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
