package org.siloserver.silo.tv.ui.screens.livetv

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun playlistRefreshes(): PlaylistRefreshes =
    viewModel(viewModelStoreOwner = LocalActivity.current as ViewModelStoreOwner) { PlaylistRefreshes() }

// Settings and Live TV have separate navigation entries. Hand the refreshed
// anonymous XMLTV file to the next guide session, keeping at most two open.
internal class PlaylistRefreshes : ViewModel() {
    private class Pending(val index: XmlGuideIndex, val expiry: Job)
    private val pending = linkedMapOf<String, Pending>()

    fun take(key: String): XmlGuideIndex? {
        val entry = pending.remove(key) ?: return null
        entry.expiry.cancel()
        return entry.index
    }

    suspend fun refresh(
        store: LiveTvStore,
        playlist: LivePlaylist,
        directory: File,
        provider: XtreamProvider = playlist.login.provider(),
    ) {
        val login = playlist.login
        val groups = provider.groups()
        val lineup = provider.guideLineup()
        if (playlist !in store.playlists()) throw LiveTvStorageFailure()
        store.cacheGroups(login, groups)
        store.cacheAllChannels(login, lineup.channels)
        store.cacheLogos(login, lineup.logos)
        var building: XmlGuideIndex? = null
        try {
            withContext(Dispatchers.IO) { building = lineup.newIndex(directory) }
            val index = checkNotNull(building)
            val titles = try {
                provider.loadXmlGuide(index, clockSeconds())
            } catch (failure: ProviderFailure) {
                // The channel catalog succeeded. Don't report the guide error as a failed lineup.
                throw IOException("Guide download failed", failure)
            }
            if (playlist !in store.playlists()) throw LiveTvStorageFailure()
            store.clearSchedules(playlist)
            store.cacheGuideTitles(playlist.key, titles)
            val key = store.visitKey(login)
            take(key)?.close()
            if (pending.size >= 2) take(pending.keys.first())?.close()
            val expiry = viewModelScope.launch {
                withTimeoutOrNull(60 * 60_000L) { store.awaitIdentityChange() }
                pending.remove(key)?.index?.close()
            }
            pending[key] = Pending(index, expiry)
            building = null
        } finally {
            building?.close()
        }
    }

    override fun onCleared() {
        pending.values.forEach { it.index.close() }
        pending.clear()
    }
}
