package org.siloserver.silo.android.ui.screens.livetv

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.siloserver.silo.android.BuildConfig
import org.siloserver.silo.common.livetv.ChannelGroupLayout
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.ChannelNames
import org.siloserver.silo.common.livetv.EpgAssignment
import org.siloserver.silo.common.livetv.EpgSource
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveGroup
import org.siloserver.silo.common.livetv.LiveNames
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.LiveTvBackupPreview
import org.siloserver.silo.common.livetv.LiveTvStorageFailure
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.MultiviewSources
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.PlaylistUpdatePolicy
import org.siloserver.silo.common.livetv.PlaylistUpdateReport
import org.siloserver.silo.common.livetv.PlaylistUpdateStatus
import org.siloserver.silo.common.livetv.ProviderFailure
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.ProviderProblem
import org.siloserver.silo.common.livetv.XtreamProvider

internal class DuplicatePlaylist : Exception()

// The phone's Silo client injects account headers. Never use it for IPTV, including artwork.
private val phoneLiveHttp by lazy {
    OkHttpClient.Builder().addInterceptor { chain ->
        chain.proceed(chain.request().newBuilder()
            .header("User-Agent", "Silora Android/${BuildConfig.VERSION_NAME}").build())
    }.build()
}

@Composable
internal fun rememberPhoneLiveCatalog(store: LiveTvStore): PhoneLiveCatalog {
    // Share update timers and in-flight work across visits, never credentials or open readers.
    val owner = LocalActivity.current as ViewModelStoreOwner
    val refreshes = viewModel(viewModelStoreOwner = owner) { PlaylistRefreshes() }
    val directory = LocalContext.current.cacheDir
    val catalog = remember(store, refreshes) { PhoneLiveCatalog(store, refreshes, directory) }
    LaunchedEffect(catalog) { catalog.reload() }
    for (reader in catalog.readers.values) key(reader) {
        reader.ObserveUpdates()
    }
    return catalog
}

/** One signed-in profile's catalog. The encrypted store checks the identity generation on every operation. */
internal class PhoneLiveCatalog(
    val store: LiveTvStore,
    private val refreshes: PlaylistRefreshes,
    private val directory: File,
    val http: OkHttpClient = phoneLiveHttp,
) {
    var loading by mutableStateOf(true)
        private set
    var storageError by mutableStateOf(false)
        private set
    var playlists by mutableStateOf(emptyList<LivePlaylist>())
        private set
    // Map equality ignores ordering, but a playlist move also reorders groups and combined lists.
    var readers by mutableStateOf(emptyMap<String, PhonePlaylistReader>(), referentialEqualityPolicy())
        private set
    val guides by derivedStateOf(referentialEqualityPolicy()) { readers.mapValues { it.value.guide } }
    private var savedFavorites by mutableStateOf(emptyMap<ChannelKey, String>(), referentialEqualityPolicy())
    private var history by mutableStateOf(emptyList<LiveChannel>())
    val favorites get() = savedFavorites.keys
    val recent by derivedStateOf { history.mapNotNull { find(it.key) ?: guides[it.playlist]?.playlist?.channel(it) } }
    private val favoriteRows by derivedStateOf {
        savedFavorites.mapNotNull { (key, name) ->
            find(key) ?: guides[key.playlist]?.playlist?.channel(LiveChannel(key.id, name))
        }
    }
    private val playlistFavorites by derivedStateOf { favoriteRows.groupBy { it.playlist } }

    // A guide refresh can change tens of thousands of rows. Merge lists of references only when
    // the lineup or playlist order changes, independently of playback, the clock and Favorites.
    private val allChannels by derivedStateOf {
        readers.values.singleOrNull()?.channels ?: readers.values.flatMap { it.channels }
    }
    private val allGroups by derivedStateOf { readers.values.flatMap { it.groups } }
    val customNames = LiveNames(store)
    var groupLayouts by mutableStateOf(emptyMap<String?, ChannelGroupLayout>())
        private set
    // Hiding a shortcut never removes channels from the catalog, search or playback.
    val channelGroups by derivedStateOf {
        PhoneChannelGroups(readers.mapValues { it.value.groups }, groupLayouts)
    }

    fun channels(playlist: String? = null) =
        if (playlist == null) allChannels else readers[playlist]?.channels.orEmpty()
    fun groups(playlist: String? = null) =
        if (playlist == null) allGroups else readers[playlist]?.groups.orEmpty()
    fun favoriteChannels(playlist: String? = null) =
        if (playlist == null) favoriteRows else playlistFavorites[playlist].orEmpty()
    fun recentChannels(playlist: String? = null) =
        if (playlist == null) recent else recent.filter { it.playlist == playlist }

    suspend fun awaitIdentityChange() = store.awaitIdentityChange()

    fun multiviewSources(group: List<LiveChannel>) =
        MultiviewSources(guides, ::saveLimit, group, savedFavorites, recent, qualifiedRows = true)

    // The next playlist edit compares against this exact saved snapshot.
    // Keep the playing reader and guide alive when only a limit changes.
    private suspend fun saveLimit(key: String, limit: Int?) = commit {
        val guide = guides[key] ?: throw LiveTvStorageFailure()
        store.saveConnectionLimit(key, limit)
        guide.verifiedConnections = limit
        playlists = playlists.map { if (it.key == key) it.copy(verifiedConnections = limit) else it }
    }

    private fun find(key: ChannelKey) = readers[key.playlist]?.find(key)
    fun providerFor(channel: LiveChannel) = guides[channel.playlist]?.provider
    private fun provider(login: ProviderLogin) = XtreamProvider(login.address, login.username, login.password, http)

    private fun reader(item: LivePlaylist) = readers[item.key]?.takeIf { it.guide.login == item.login }
        ?: throw ProviderFailure(ProviderProblem.LOGIN)

    // Manual requests are scoped to their caller. Also stop the HTTP call as soon as the
    // identity changes, even if the navigation transition has not disposed the old UI yet.
    private suspend fun <T> request(action: suspend () -> T): T = coroutineScope {
        val owner = this
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            store.awaitIdentityChange()
            owner.cancel()
        }
        try {
            ensureActive()
            action()
        } finally {
            watcher.cancel()
        }
    }

    suspend fun loadGroup(group: PhonePlaylistGroup) = request { reader(group.playlist).loadGroup(group) }

    private val writes = Mutex()

    // Use only for local writes. If the viewer closes a sheet while a commit is finishing,
    // the catalog must still reflect what reached disk. Sign-out still invalidates the store.
    private suspend fun <T> commit(action: suspend () -> T): T = writes.withLock {
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) { action() }
    }

    suspend fun restore(preview: LiveTvBackupPreview) = commit {
        store.restoreBackup(preview)
        // Even matching logins may now use different sources or schedules.
        for ((key, reader) in readers) {
            if (key in preview.changedGuides) refreshes.sourcesChanged(store, reader.guide.playlist)
        }
        readers = readers - preview.changedGuides
        reloadLocked()
    }

    suspend fun reload() = writes.withLock { reloadLocked() }

    private suspend fun reloadLocked() {
        loading = true
        storageError = false
        try {
            install(store.playlists())
        } catch (_: LiveTvStorageFailure) {
            storageError = true
        } finally {
            loading = false
        }
    }

    private class CheckedPlaylist(
        val playlist: LivePlaylist,
        val provider: XtreamProvider,
        val groups: List<LiveGroup>,
    )

    private suspend fun install(items: List<LivePlaylist>, checked: CheckedPlaylist? = null) = try {
        val enabled = items.filter { it.enabled }
        val next = buildMap<String, PhonePlaylistReader> {
            for (item in enabled) {
                val previous = readers[item.key]?.takeIf { it.guide.login == item.login }
                if (previous != null && previous.guide.playlist == item) {
                    put(item.key, previous)
                    continue
                }
                // Keep the session's known connection limit across setup and
                // display edits. Each add still requests the current usage.
                val validated = checked?.takeIf { it.playlist == item }
                val client = try {
                    validated?.provider ?: previous?.guide?.provider ?: provider(item.login)
                } catch (_: ProviderFailure) {
                    // A malformed saved login must still be editable and cannot block another provider.
                    continue
                }
                val guide = PlaylistGuide(item, client, store, validated?.groups)
                guide.schedules.loadAssignments(item.key)
                put(item.key, PhonePlaylistReader(guide, store, refreshes, directory))
            }
        }
        val names = store.favorites(next.keys)
        val watched = store.recentChannels(next.keys)
        val layouts = store.groupLayouts(next.keys)
        customNames.load(next.keys)
        if (enabled.isNotEmpty()) refreshes.beginVisit(store, enabled)
        playlists = items
        readers = next
        savedFavorites = names
        history = watched
        groupLayouts = layouts
    } catch (failure: LiveTvStorageFailure) {
        // A removal or disable may already be committed. Never leave that playlist active
        // just because a profile record failed to load. Offer a clean retry.
        playlists = items
        readers = emptyMap()
        savedFavorites = emptyMap()
        history = emptyList()
        groupLayouts = emptyMap()
        storageError = true
        throw failure
    }

    suspend fun save(previous: LivePlaylist?, login: ProviderLogin, name: String): LivePlaylist {
        if (previous != null) index(previous)
        val address = login.address.trim()
        val username = login.username.trim()
        if ((!address.startsWith("https://", true) && !address.startsWith("http://", true)) ||
            address.any { it.isISOControl() || it == '\\' }) throw ProviderFailure(ProviderProblem.ADDRESS)
        val normalized = ProviderLogin(address, username, login.password)
        // Validate before deriving a lineup key. No provider URL or response reaches the UI on error.
        val provider = provider(normalized)
        val item = LivePlaylist.fromForm(normalized, name, previous)
        val before = playlists
        if (before.any { it != previous && it.key == item.key }) throw DuplicatePlaylist()
        val setup = if (previous?.login != normalized) request { provider.playlistSetup() } else null
        commit {
            if (playlists != before) throw LiveTvStorageFailure()
            val updated = before.toMutableList()
            if (previous == null) updated.add(item) else updated[index(previous)] = item
            store.savePlaylists(before, updated)
            if (previous != null && previous.login != item.login) refreshes.invalidate(store, previous)
            if (setup != null) store.cacheSubscription(item, setup.subscription)
            install(updated, setup?.let { CheckedPlaylist(item, provider, it.groups) })
        }
        return item
    }

    private fun index(item: LivePlaylist) = playlists.indexOf(item).takeIf { it >= 0 } ?: throw LiveTvStorageFailure()

    suspend fun setEnabled(item: LivePlaylist, enabled: Boolean) = replace(item, item.copy(enabled = enabled))
    suspend fun setGenreColors(item: LivePlaylist, enabled: Boolean) =
        replace(item, item.copy(genreColors = enabled))
    suspend fun setChannelNames(item: LivePlaylist, names: ChannelNames) =
        replace(item, item.copy(channelNames = names))
    suspend fun setTransport(item: LivePlaylist, transport: LiveTransport) =
        replace(item, item.copy(transport = transport))

    private suspend fun replace(item: LivePlaylist, replacement: LivePlaylist) = commit {
        val updated = playlists.toMutableList()
        updated[index(item)] = replacement
        store.savePlaylists(playlists, updated)
        if (!replacement.enabled) refreshes.invalidate(store, item)
        install(updated)
    }

    suspend fun move(item: LivePlaylist, to: Int) = commit {
        if (to !in playlists.indices) throw LiveTvStorageFailure()
        val updated = playlists.toMutableList()
        updated.add(to, updated.removeAt(index(item)))
        store.savePlaylists(playlists, updated)
        install(updated)
    }

    suspend fun remove(item: LivePlaylist) = commit {
        index(item)
        val updated = store.removePlaylist(playlists, item)
        refreshes.invalidate(store, item)
        install(updated)
    }

    suspend fun toggleFavorite(channel: LiveChannel) = commit {
        if (channel.playlist !in readers) throw LiveTvStorageFailure()
        store.toggle(channel)
        savedFavorites = store.favorites(readers.keys)
    }

    suspend fun saveFavorites(channels: List<LiveChannel>, changes: Map<ChannelKey, Boolean>) = commit {
        if (changes.keys.any { it.playlist !in readers }) throw LiveTvStorageFailure()
        store.saveFavorites(channels, changes)
        savedFavorites = store.favorites(readers.keys)
    }

    var assignmentRevision by mutableIntStateOf(0)
        private set

    suspend fun assignGuide(channel: LiveChannel, source: EpgAssignment?) = commit {
        val guide = guides[channel.playlist] ?: throw LiveTvStorageFailure()
        guide.schedules.assign(channel.key, source)
        assignmentRevision++
    }

    var orderRevision by mutableIntStateOf(0)
        private set

    suspend fun channelOrder(order: PhoneChannelOrder) = store.channelOrder(order.playlist, order.category)

    suspend fun saveOrder(order: PhoneChannelOrder, channels: List<LiveChannel>) = commit {
        if (channels.any { it.playlist !in readers }) throw LiveTvStorageFailure()
        store.saveChannelOrder(order.playlist, order.category, channels)
        orderRevision++
    }

    suspend fun saveGroupLayouts(changes: Map<String?, ChannelGroupLayout>) = commit {
        if (changes.keys.any { it != null && it !in readers }) throw LiveTvStorageFailure()
        store.saveGroupLayouts(changes)
        groupLayouts = groupLayouts + changes
    }

    suspend fun recordChannel(channel: LiveChannel) = commit {
        if (channel.playlist !in readers) throw LiveTvStorageFailure()
        store.recordChannel(channel)
        history = store.recentChannels(readers.keys)
    }

    suspend fun cachedSubscription(item: LivePlaylist) = store.cachedSubscription(item)
    suspend fun updateTimes(item: LivePlaylist) = store.updateTimes(item.key)
    fun report(item: LivePlaylist, kind: PlaylistUpdate) =
        if (item.enabled && item.key !in readers) PlaylistUpdateReport(PlaylistUpdateStatus.Failed)
        else refreshes.report(store, item, kind)
    fun failedSources(item: LivePlaylist) = refreshes.failedSources(store, item)
    suspend fun refresh(item: LivePlaylist, kind: PlaylistUpdate) =
        refreshes.refresh(store, item, directory, kind, reader(item).guide.provider)

    suspend fun policy(item: LivePlaylist) = store.updatePolicy(item)

    suspend fun savePolicy(item: LivePlaylist, policy: PlaylistUpdatePolicy) = commit {
        val reader = reader(item)
        val previous = store.updatePolicy(item)
        store.saveUpdatePolicy(item, policy)
        if (previous.guideDays != policy.guideDays || previous.pastDays != policy.pastDays) refreshes.sourcesChanged(store, item)
        reader.recheck()
    }

    suspend fun sources(item: LivePlaylist) = store.epgSources(item)

    suspend fun saveSources(item: LivePlaylist, previous: List<EpgSource>, updated: List<EpgSource>) = commit {
        val reader = reader(item)
        store.saveEpgSources(item, previous, updated)
        // An edited URL can retain its source ID. Never reuse that reader for the replacement.
        reader.guide.schedules.closeIndex()
        refreshes.sourcesChanged(store, item)
        reader.recheck()
    }
}
