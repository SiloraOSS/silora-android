package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.IOException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import org.siloserver.silo.common.livetv.ChannelLogo
import org.siloserver.silo.common.livetv.GuideLineup
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveGroup
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStorageFailure
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.ProviderProblem
import org.siloserver.silo.common.livetv.XtreamProvider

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
                val logo = channel.logo
                if (logo == null) remove(channel.id) else put(channel.id, logo)
            }
        }
    }
}

@Composable
internal fun PlaylistGuide.LoadGuide(
    store: LiveTvStore,
    refreshes: PlaylistRefreshes,
    needed: () -> Boolean,
) {
    val directory = LocalContext.current.cacheDir
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val channels = PlaylistUpdate.Channels
    val guide = PlaylistUpdate.Guide
    // Recheck a corrupt cache immediately, even when periodic updates are off.
    // Never treat a successful write from another request as the failed read.
    val recheck = remember(this) { Channel<Unit>(Channel.CONFLATED) }
    var badCatalog by remember(this) { mutableStateOf<Long?>(null) }
    var badGuide by remember(this) { mutableStateOf<Pair<Long, Set<String>>?>(null) }
    val channelRevision = refreshes.revision(store, playlist, channels)
    val guideRevision = refreshes.revision(store, playlist, guide)
    val channelFailure = refreshes.problem(store, playlist, channels)
    val guideFailure = refreshes.problem(store, playlist, guide)
    LaunchedEffect(this, channelFailure, guideFailure, schedules.index) {
        catalogProblem = channelFailure
        groupsProblem = channelFailure
        schedules.indexFailed = guideFailure != null || channelFailure != null && schedules.index == null
    }
    LaunchedEffect(this, channelRevision) {
        val hadCatalog = store.fullUpdateTimes(playlist)?.channelsMillis != null
        val saved = store.cachedCatalog(playlist)
        if (saved == null && hadCatalog) {
            badCatalog = channelRevision
            recheck.trySend(Unit)
        }
        if (saved != null) {
            groups = saved.groups
            catalogLoaded(saved.lineup)
        } else if (catalog == null) {
            // Keep PM1/PM2 rows browsable during the first independent update.
            if (groups == null) groups = store.cachedGroups(login)
            catalog = store.cachedChannels(login)
            loadLogos(store.cachedLogos(login))
        }
    }
    LaunchedEffect(this) {
        snapshotFlow(needed).first { it }
        schedules.restoreTitles(key)
    }
    DisposableEffect(this) { onDispose { schedules.closeIndex() } }
    LaunchedEffect(this, guideRevision) {
        snapshotFlow(needed).first { it }
        val damaged = try {
            schedules.restoreIndex(playlist)
        } catch (_: LiveTvStorageFailure) {
            schedules.indexFailed = true
            return@LaunchedEffect
        }
        if (damaged.isNotEmpty()) {
            badGuide = guideRevision to damaged
            recheck.trySend(Unit)
        }
    }
    LaunchedEffect(this, lifecycle, refreshes.sourcesRevision(store, playlist)) {
        var setupGroups = initialGroups
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                try {
                    refreshes.check(store, playlist, directory, provider, startup = false,
                        missingCatalog = badCatalog == refreshes.revision(store, playlist, channels),
                        damagedSources = badGuide?.takeIf { it.first == refreshes.revision(store, playlist, guide) }?.second.orEmpty(),
                        initialGroups = setupGroups)
                } catch (_: LiveTvStorageFailure) {
                    catalogProblem = ProviderProblem.PROVIDER
                }
                setupGroups = null
                withTimeoutOrNull(30_000) { recheck.receive() }
            }
        }
    }
    LaunchedEffect(this, catalogAttempt) {
        if (catalogAttempt == 0) return@LaunchedEffect
        try {
            refreshes.refresh(store, playlist, directory, channels, provider)
        } catch (_: IOException) {
            // The same failure is reported on the grid and in playlist details.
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
