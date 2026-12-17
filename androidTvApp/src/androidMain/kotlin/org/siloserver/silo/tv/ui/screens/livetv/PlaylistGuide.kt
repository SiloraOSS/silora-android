package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore

/** All provider-native IDs, artwork and schedule caches stay inside their owning playlist. */
internal class PlaylistGuide(
    val playlist: LivePlaylist,
    val provider: XtreamProvider,
    store: LiveTvStore,
    val initialGroups: List<LiveGroup>? = null,
) {
    val key = playlist.key
    var verifiedConnections by mutableStateOf(playlist.verifiedConnections)
    val login = playlist.login
    val schedules = GuideSchedules(provider, store)
    var groups by mutableStateOf(initialGroups)
    var groupsProblem by mutableStateOf<ProviderProblem?>(null)
    var groupsAttempt by mutableIntStateOf(0)
    var catalog by mutableStateOf<List<LiveChannel>?>(null)
    var catalogProblem by mutableStateOf<ProviderProblem?>(null)
    var catalogAttempt by mutableIntStateOf(0)
    private var logos by mutableStateOf(emptyMap<Long, ChannelLogo>())
    private var days by mutableStateOf(emptyMap<Long, Int>())

    fun logo(channel: LiveChannel) = channel.logo ?: logos[channel.id]
    fun days(channel: LiveChannel) = days[channel.id] ?: 0

    fun loadLogos(cached: Map<Long, ChannelLogo>) {
        logos = cached + logos
    }

    fun catalogLoaded(lineup: GuideLineup) {
        catalogProblem = null
        catalog = lineup.channels
        schedules.lineupIds = lineup.guideIds
        logos = lineup.logos
        days = lineup.channels.filter { it.archiveDays > 0 }.associate { it.id to it.archiveDays }
    }

    fun groupLoaded(channels: List<LiveChannel>) {
        days = days.toMutableMap().apply {
            for (channel in channels) {
                if (channel.archiveDays > 0) put(channel.id, channel.archiveDays) else remove(channel.id)
            }
        }
        logos = logos.toMutableMap().apply {
            for (channel in channels) {
                if (channel.logo == null) remove(channel.id) else put(channel.id, channel.logo)
            }
        }
    }
}

@Composable
internal fun PlaylistGuide.LoadGuide(
    store: LiveTvStore,
    refreshes: PlaylistRefreshes,
    xmlSlots: Semaphore,
    needed: () -> Boolean,
) {
    val directory = LocalContext.current.cacheDir
    LaunchedEffect(this, groupsAttempt) {
        if (initialGroups != null && groupsAttempt == 0) return@LaunchedEffect
        groupsProblem = null
        groups = store.cachedGroups(login)
        try {
            val fresh = provider.groups()
            groups = fresh
            store.cacheGroups(login, fresh)
        } catch (failure: ProviderFailure) {
            groupsProblem = failure.problem
        }
    }
    // Start once when this provider is first used. Sidebars and focus alone never start playback.
    LaunchedEffect(this) {
        snapshotFlow(needed).first { it }
        schedules.restoreTitles(key)
    }
    LaunchedEffect(this, catalogAttempt) {
        snapshotFlow(needed).first { it }
        catalogProblem = null
        if (catalog == null) catalog = store.cachedChannels(login)
        loadLogos(store.cachedLogos(login))
        schedules.maintainIndex(playlist, directory, refreshes.take(store.visitKey(login)), xmlSlots,
            onLineupFailure = { catalogProblem = it }) { fresh ->
            catalogLoaded(fresh)
            store.cacheAllChannels(login, fresh.channels)
            store.cacheLogos(login, fresh.logos)
        }
    }
}

// Stop at the view limit before making a combined copy of large provider catalogs.
internal fun allChannels(
    sources: Collection<PlaylistGuide>,
    recalled: LiveChannel? = null,
): List<LiveChannel>? {
    if (recalled == null && sources.none { it.catalog != null }) return null
    return buildList {
        catalogs@ for (source in sources) {
            val rows = source.catalog ?: continue
            for (channel in rows) {
                if (size == ALL_CHANNELS_LIMIT) break@catalogs
                add(channel.copy(playlist = source.key))
            }
        }
        // Keep a history tune visible even beyond the view limit. Leave the catalog untouched.
        if (recalled != null && none { it.key == recalled.key }) {
            if (size == ALL_CHANNELS_LIMIT) removeAt(lastIndex)
            add(recalled)
        }
    }
}
