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
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.siloserver.silo.common.livetv.EpgSource
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.PlaylistUpdateStatus
import org.siloserver.silo.tv.R

@Composable
internal fun playlistRefreshes(): PlaylistRefreshes =
    viewModel(viewModelStoreOwner = LocalActivity.current as ViewModelStoreOwner) { PlaylistRefreshes() }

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
