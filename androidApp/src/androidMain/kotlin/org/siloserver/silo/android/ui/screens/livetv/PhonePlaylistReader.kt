package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveGroup
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStorageFailure
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.ProviderProblem

internal class PhonePlaylistGroup(
    val playlist: LivePlaylist,
    val group: LiveGroup,
    initial: List<LiveChannel>,
) {
    var channels by mutableStateOf(initial)
        internal set
}

/** One reader per enabled playlist. IDs and EPG assignments are local to this reader. */
internal class PhonePlaylistReader(
    val guide: PlaylistGuide,
    private val store: LiveTvStore,
    private val refreshes: PlaylistRefreshes,
    private val directory: File,
) {
    private val playlist = guide.playlist
    private val checks = Channel<Unit>(Channel.CONFLATED)
    private var setupGroups = guide.initialGroups
    private var checkFailed by mutableStateOf(false)
    private var readFailed by mutableStateOf(false)
    private var damagedCatalog: Long? = null
    private var damagedGuide: Pair<Long, Set<String>>? = null
    private var byKey by mutableStateOf(emptyMap<ChannelKey, LiveChannel>(), referentialEqualityPolicy())
    val channels get() = guide.catalog.orEmpty()
    var groups by mutableStateOf(emptyList<PhonePlaylistGroup>())
        private set

    fun find(key: ChannelKey) = byKey[key]

    fun recheck() {
        checks.trySend(Unit)
    }

    private suspend fun readCatalog(revision: Long) {
        val wasSaved = store.fullUpdateTimes(playlist)?.channelsMillis != null
        val saved = store.cachedCatalog(playlist)
        if (saved == null) {
            if (wasSaved) {
                damagedCatalog = revision
                recheck()
            }
            return
        }
        // The shared file uses provider-local IDs. Qualify every row before the UI sees it,
        // then keep the same row objects in All Channels, provider groups and the lookup.
        val (rows, lookup, grouped) = withContext(Dispatchers.Default) {
            val rows = saved.lineup.channels.map(playlist::channel)
            ensureActive()
            val categories = rows.groupBy { it.groupId }
            val grouped = saved.groups.map { PhonePlaylistGroup(playlist, it, categories[it.id].orEmpty()) }
            Triple(rows, rows.associateBy { it.key }, grouped)
        }
        guide.groups = saved.groups
        guide.catalogLoaded(saved.lineup.copy(channels = rows))
        byKey = lookup
        groups = grouped
    }

    // Some Xtream servers omit category IDs in get_live_streams. Fetch that category only
    // when opened, without sending a request per category just to compute home counts.
    suspend fun loadGroup(group: PhonePlaylistGroup) {
        if (group.channels.isNotEmpty() || group !in groups) return
        val saved = store.cachedChannels(guide.login, group.group)
        if (!saved.isNullOrEmpty()) {
            group.channels = saved.map { byKey[ChannelKey(playlist.key, it.id)] ?: playlist.channel(it) }
            if (!store.groupNeedsUpdate(guide.login, group.group)) return
        }
        val fresh = guide.provider.channels(group.group)
        if (group !in groups) return
        group.channels = fresh.map { playlist.channel(it).copy(groupId = group.group.id) }
        guide.groupLoaded(fresh)
        store.cacheChannels(guide.login, group.group, fresh)
    }

    private suspend fun readGuide(revision: Long) {
        try {
            val damaged = guide.schedules.restoreIndex(playlist)
            readFailed = false
            if (damaged.isNotEmpty()) {
                damagedGuide = revision to damaged
                recheck()
            }
        } catch (_: LiveTvStorageFailure) {
            readFailed = true
        }
    }

    private suspend fun checkUpdates() {
        while (true) {
            // Validation supplied the category list once. A later resume must fetch current groups.
            val initial = setupGroups
            setupGroups = null
            try {
                refreshes.check(
                    store, playlist, directory, guide.provider, startup = false,
                    missingCatalog = damagedCatalog == refreshes.revision(store, playlist, PlaylistUpdate.Channels),
                    damagedSources = damagedGuide?.takeIf {
                        it.first == refreshes.revision(store, playlist, PlaylistUpdate.Guide)
                    }?.second.orEmpty(),
                    initialGroups = initial,
                )
                checkFailed = false
            } catch (_: LiveTvStorageFailure) {
                checkFailed = true
            }
            withTimeoutOrNull(30_000) { checks.receive() }
        }
    }

    @Composable
    fun ObserveUpdates() {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val channels = refreshes.revision(store, playlist, PlaylistUpdate.Channels)
        val listings = refreshes.revision(store, playlist, PlaylistUpdate.Guide)
        val channelProblem = if (checkFailed) ProviderProblem.PROVIDER
            else refreshes.problem(store, playlist, PlaylistUpdate.Channels)
        val guideProblem = if (readFailed) ProviderProblem.PROVIDER
            else refreshes.problem(store, playlist, PlaylistUpdate.Guide)
        LaunchedEffect(channelProblem, guideProblem, guide.schedules.index) {
            guide.catalogProblem = channelProblem
            guide.groupsProblem = channelProblem
            guide.schedules.indexFailed = guideProblem != null ||
                (channelProblem != null && guide.schedules.index == null)
        }
        LaunchedEffect(channels) { readCatalog(channels) }
        LaunchedEffect(Unit) { guide.schedules.restoreTitles(guide.key) }
        LaunchedEffect(listings) { readGuide(listings) }
        DisposableEffect(Unit) { onDispose { guide.schedules.closeIndex() } }
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { guide.observeSportsChecks(refreshes, directory) }
                checkUpdates()
            }
        }
    }
}
