package org.siloserver.silo.tv.ui.screens.livetv

import androidx.activity.compose.LocalActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.siloserver.silo.common.livetv.EpgSource
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.PlaylistUpdateStatus
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrOwner
import org.siloserver.silo.tv.dvr.DvrRuntime

@Composable
internal fun playlistRefreshes(): PlaylistRefreshes =
    DvrRuntime.current?.refreshes
        ?: viewModel(viewModelStoreOwner = LocalActivity.current as ViewModelStoreOwner) { PlaylistRefreshes() }

// Keep startup scoped to the activity even when Live TV and background DVR
// share one process-wide coordinator. Closing the guide keeps this session.
private class PlaylistVisitModel : ViewModel() {
    val session = PlaylistRefreshes.Session()
}

@Composable
internal fun playlistVisitSession(): PlaylistRefreshes.Session =
    viewModel(viewModelStoreOwner = LocalActivity.current as ViewModelStoreOwner) { PlaylistVisitModel() }.session

// Settings can change the refresh interval while the guide is closed. Read
// the new cache and recalculate the next check only for affected timers.
// A download or a settings edit is never proof of a PIN unlock.
internal fun LiveTvStore.dvrGuideChanged(playlist: LivePlaylist) {
    val runtime = DvrRuntime.current ?: return
    if (!runtime.recordingsEnabled.value || !playlist.enabled || !identityCurrent) return
    runtime.launch {
        if (!recordingsEnabled.value || !hasDatabase) return@launch
        if (sessions.resolve(this@dvrGuideChanged) == null) return@launch
        for (owner in recordingLibraries().keys) guideChanged(owner, playlist)
    }
}

internal suspend fun DvrRuntime.guideChanged(owner: DvrOwner, playlist: LivePlaylist) {
    if (!recordingsEnabled.value || !sessions.canRecord(owner) || !hasDatabase) return
    val library = repository.read(owner)
    val needsGuide = library.rules.any { it.series && !it.suspended && it.program.channel.playlist == playlist.key } ||
        library.airings.any {
            it.pending && !it.fixed && !it.immediate && it.program.guide && it.program.channel.playlist == playlist.key
        }
    if (needsGuide) reconcileGuide(owner, refresh = false)
}

@Composable
internal fun PlaylistUpdateMenu(
    store: LiveTvStore,
    source: PlaylistGuide,
    refreshes: PlaylistRefreshes,
    guideScope: CoroutineScope,
    groupActions: @Composable () -> Unit,
    dismiss: () -> Unit,
) {
    val playlist = source.playlist
    val directory = LocalContext.current.cacheDir
    var sources by remember(source) { mutableStateOf<List<EpgSource>?>(null) }
    var readFailed by remember(source) { mutableStateOf(false) }
    LaunchedEffect(source) {
        try {
            sources = store.epgSources(playlist)
        } catch (_: IOException) {
            readFailed = true
        }
    }
    fun update(kind: PlaylistUpdate) {
        if (refreshes.status(store, playlist, kind) == PlaylistUpdateStatus.Updating) return
        // Closing the menu returns to the guide without cancelling the download.
        guideScope.launch {
            try {
                refreshes.refresh(store, playlist, directory, kind, source.provider)
            } catch (_: IOException) {
                // The shared report retains the failure here and in playlist details.
            }
        }
    }

    val hasEpg = sources?.any { it.enabled }
    val message = when {
        readFailed -> stringResource(R.string.live_tv_storage_error)
        hasEpg == false -> stringResource(R.string.live_tv_epg_none)
        else -> null
    }
    // Leave room for the completed EPG listing and source counts on one line.
    GuideActionMenu(playlist.name, message, dismiss, width = 376.dp) { first ->
        GuideMenuAction(R.string.live_tv_update_playlist, Icons.Filled.Refresh,
            { update(PlaylistUpdate.Channels) }, Modifier.focusRequester(first))
        GuideMenuAction(R.string.live_tv_update_epg, Icons.Filled.Schedule,
            if (hasEpg == true) ({ update(PlaylistUpdate.Guide) }) else null)
        groupActions()
        PlaylistUpdateSummary(
            refreshes.report(store, playlist, PlaylistUpdate.Channels),
            refreshes.report(store, playlist, PlaylistUpdate.Guide),
            sources, refreshes.failedSources(store, playlist),
        )
    }
}
