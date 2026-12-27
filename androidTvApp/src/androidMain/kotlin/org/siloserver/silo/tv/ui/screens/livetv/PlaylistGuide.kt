package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveTvStorageFailure
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.PlaylistUpdateStatus
import org.siloserver.silo.common.livetv.ProviderProblem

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
    val guideStatus = refreshes.status(store, playlist, guide)
    val channelFailure = refreshes.problem(store, playlist, channels)
    val guideFailure = refreshes.problem(store, playlist, guide)
    // A multi-source refresh can publish several revisions. Reconcile only
    // once the last source finishes, even if this playlist isn't on screen.
    LaunchedEffect(this, channelRevision, guideRevision, guideStatus) {
        if (guideStatus != PlaylistUpdateStatus.Updating &&
            (guideRevision > 0 || channelRevision > 0 || guideStatus == PlaylistUpdateStatus.Failed)) {
            store.dvrGuideChanged(playlist)
        }
    }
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
            val lineup = saved.lineup
            catalogLoaded(if (!playlist.channelNames.active) lineup else withContext(Dispatchers.Default) {
                lineup.copy(channels = lineup.channels.map(playlist::channel))
            })
        } else if (catalog == null) {
            // Keep PM1/PM2 rows browsable during the first independent update.
            if (groups == null) groups = store.cachedGroups(login)
            val cached = store.cachedChannels(login)
            catalog = if (cached == null || !playlist.channelNames.active) cached else withContext(Dispatchers.Default) {
                cached.map(playlist::channel)
            }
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
            launch { observeSportsChecks(refreshes, directory) }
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
    hiddenChannels: Set<ChannelKey> = emptySet(),
    includeHidden: Boolean = false,
): List<LiveChannel>? {
    val anchor = recalled?.takeUnless { !includeHidden && it.key in hiddenChannels }
    if (anchor == null && sources.none { it.catalog != null }) return null
    return buildList {
        // In the editor keep the same visible rows plus hidden streams in their
        // original slots, including channels hidden outside the first 10,000.
        var visible = 0
        catalogs@ for (source in sources) {
            val rows = source.catalog ?: continue
            for (channel in rows) {
                if (visible == ALL_CHANNELS_LIMIT && (!includeHidden || hiddenChannels.isEmpty())) break@catalogs
                if (hiddenChannels.isNotEmpty() && ChannelKey(source.key, channel.id) in hiddenChannels) {
                    if (!includeHidden) continue
                } else {
                    if (visible == ALL_CHANNELS_LIMIT) continue
                    visible++
                }
                add(source.playlist.channel(channel))
            }
        }
        // Keep a history tune visible even beyond the view limit. Leave the catalog untouched.
        if (anchor != null && none { it.key == anchor.key }) {
            if (visible == ALL_CHANNELS_LIMIT && anchor.key !in hiddenChannels) {
                removeAt(indexOfLast { it.key !in hiddenChannels })
            }
            val owner = sources.firstOrNull { it.key == anchor.playlist }
            add(owner?.playlist?.channel(anchor) ?: anchor)
        }
    }
}
