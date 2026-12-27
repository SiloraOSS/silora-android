package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveGroup
import org.siloserver.silo.common.livetv.LiveTvStorageFailure
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.MultiviewLineup
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.inGuideOrder
import org.siloserver.silo.common.livetv.liveNamesFor
import org.siloserver.silo.tv.R

internal data class MultiviewGroups(
    val options: List<String>,
    val selectedIndex: Int,
    val onSelect: (Int) -> Unit,
    val failed: Boolean,
    val onRetry: () -> Unit,
    val onSelectChannel: (LiveChannel) -> Unit,
)

// Preserve the lineup of a picked tile for channel surfing after expansion.
internal class MultiviewOrigin(val group: LiveGroup?, val channels: List<LiveChannel>)

internal sealed interface GroupChoice {
    data object All : GroupChoice
    data object Current : GroupChoice
    data class Group(val id: String) : GroupChoice
}

internal class MultiviewGroupPage(
    val channels: List<LiveChannel>,
    val loading: Boolean,
    val groups: MultiviewGroups,
)

@Composable
internal fun multiviewGroupPage(
    guide: PlaylistGuide,
    store: LiveTvStore?,
    lineup: MultiviewLineup,
    playing: Set<ChannelKey>,
    initial: MultiviewOrigin?,
    choice: GroupChoice?,
    onChoose: (GroupChoice) -> Unit,
    hiddenChannels: Set<ChannelKey>,
    select: (LiveChannel, MultiviewOrigin?) -> Unit,
): MultiviewGroupPage {
    val catalog = guide.catalog
    val groups = guide.groups.orEmpty()
    // Keep a mixed or partial lineup as a shortcut. A whole provider group
    // already has its own entry, even when two groups share a display name.
    val current = remember(lineup, groups, catalog, hiddenChannels) {
        val id = lineup.group.firstOrNull()?.groupId
        fun visible(row: LiveChannel) = hiddenChannels.isEmpty() || ChannelKey(guide.key, row.id) !in hiddenChannels
        when {
            lineup.allChannels || lineup.group.isEmpty() -> GroupChoice.All
            id != null && groups.any { it.id == id } && lineup.group.all { it.groupId == id } &&
                catalog?.count { it.groupId == id && visible(it) } == lineup.group.size -> GroupChoice.Group(id)
            catalog != null && lineup.group.size in
                minOf(ALL_CHANNELS_LIMIT, catalog.size - hiddenChannels.size)..minOf(ALL_CHANNELS_LIMIT, catalog.size) -> {
                val ids = catalog.asSequence().filter(::visible).take(ALL_CHANNELS_LIMIT).map { it.id }.toHashSet()
                if (ids.size == lineup.group.size && lineup.group.all { it.id in ids }) GroupChoice.All else GroupChoice.Current
            }
            else -> GroupChoice.Current
        }
    }
    val names = liveNamesFor(guide.key).groups
    val allName = names["all"] ?: stringResource(R.string.live_tv_all_channels)
    val currentName = stringResource(R.string.live_mv_group)
    val (choices, labels) = remember(groups, current, allName, currentName, names) {
        buildList<Pair<GroupChoice, String>> {
            add(GroupChoice.All to allName)
            if (current == GroupChoice.Current) add(GroupChoice.Current to currentName)
            groups.forEach { add(GroupChoice.Group(it.id) to (names["group-${it.id}"] ?: it.name)) }
        }.unzip()
    }
    // A playlist's explicit choice takes priority over the audible tile's original lineup.
    val origin = initial?.let { it.group?.let { group -> GroupChoice.Group(group.id) } ?: GroupChoice.All }
    val selected = choice?.takeIf { it in choices } ?: origin?.takeIf { it in choices } ?: when {
        lineup.group.size <= playing.size && lineup.group.all { it.key in playing } -> GroupChoice.All
        else -> current
    }
    val group = (selected as? GroupChoice.Group)?.let { option -> groups.first { it.id == option.id } }
    val useCurrent = selected == current && !lineup.allChannels
    var retry by remember(guide, selected) { mutableIntStateOf(0) }
    var rows by remember(guide, selected, catalog, retry, useCurrent, hiddenChannels) { mutableStateOf<List<LiveChannel>?>(null) }
    var failed by remember(guide, selected, catalog, retry, useCurrent, hiddenChannels) { mutableStateOf(false) }
    val catalogFailed = guide.catalogProblem != null && catalog == null
    LaunchedEffect(guide, selected, catalog, retry, useCurrent, catalogFailed, hiddenChannels) {
        if (useCurrent || (catalog == null && !catalogFailed)) return@LaunchedEffect
        if (group == null && catalog == null) return@LaunchedEffect
        try {
            val order = try {
                store?.channelOrder(guide.key, group?.let { "group-${it.id}" } ?: "all").orEmpty()
            } catch (_: LiveTvStorageFailure) {
                emptyList()
            }
            val channels = if (group == null && lineup.allChannels) lineup.group
                else guide.multiviewChannels(store, group, catalog.orEmpty(), retry > 0, hiddenChannels)
            rows = channels.inGuideOrder(order)
        } catch (_: IOException) {
            failed = true
        }
    }
    val channels = if (useCurrent) lineup.group else rows
    val unavailable = failed || (!useCurrent && group == null && catalogFailed)
    return MultiviewGroupPage(
        channels.orEmpty(), loading = channels == null && !unavailable,
        groups = MultiviewGroups(labels, choices.indexOf(selected), { onChoose(choices[it]) }, unavailable,
            onRetry = {
                if (catalogFailed && group == null) guide.catalogAttempt++ else retry++
            },
            onSelectChannel = { channel ->
                select(channel, if (selected == GroupChoice.Current) null else MultiviewOrigin(group, channels.orEmpty()))
            },
        ),
    )
}

// Filter before applying the All Channels cap. Some providers omit category
// IDs from the catalog, in which case use the same group cache as the guide.
internal suspend fun PlaylistGuide.multiviewChannels(
    store: LiveTvStore?,
    group: LiveGroup?,
    catalog: List<LiveChannel>,
    retry: Boolean,
    hiddenChannels: Set<ChannelKey> = emptySet(),
): List<LiveChannel> {
    var rows = if (group == null) catalog else catalog.filter { it.groupId == group.id }
    if (group != null && rows.isEmpty()) {
        val cached = store?.cachedChannels(login, group)
        rows = if (cached != null && !retry && !store.groupNeedsUpdate(login, group)) cached else {
            try {
                val fresh = provider.channels(group)
                kotlin.coroutines.coroutineContext.ensureActive()
                groupLoaded(fresh)
                store?.cacheChannels(login, group, fresh)
                fresh
            } catch (failure: IOException) {
                cached ?: throw failure
            }
        }
    }
    return withContext(Dispatchers.Default) {
        val visible = rows.asSequence().filterNot { hiddenChannels.isNotEmpty() && ChannelKey(key, it.id) in hiddenChannels }
        (if (group == null) visible.take(ALL_CHANNELS_LIMIT) else visible).map {
            val channel = playlist.channel(it)
            if (channel.logo == null) logo(channel)?.let { image -> channel.copy(logo = image) } ?: channel else channel
        }.toList()
    }
}
