package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.IOException
import java.text.NumberFormat
import org.siloserver.silo.android.R
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.R as CommonR

@Composable
internal fun PhoneChannelBrowser(
    catalog: PhoneLiveCatalog,
    browse: PhoneBrowse,
    options: PhoneGuideOptions,
    onFavorite: (LiveChannel) -> Unit,
    onSettings: () -> Unit,
    onManage: (String) -> Unit,
) {
    var held by remember { mutableStateOf<LiveChannel?>(null) }
    val search = browse.searchState
    val selected = if (search == null) browse.playlist else search.playlist
    val mark = browse.position
    val group = mark.group.takeIf { browse.browsing }
    val entry = catalog.groups(selected).firstOrNull { it.browseKey == group }
    val title = when {
        group == RecentChannels -> stringResource(R.string.phone_live_recent)
        group == FavoriteChannels -> PhoneGroup(selected, FavoriteChannels).title()
        entry != null -> entry.title()
        else -> PhoneGroup(selected, AllChannels).title()
    }
    val sourceChannels = when (group) {
        null, AllChannels -> catalog.channels(selected)
        RecentChannels -> catalog.recentChannels(selected)
        FavoriteChannels -> catalog.favoriteChannels(selected)
        else -> entry?.channels.orEmpty()
    }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember(entry, retry) { mutableStateOf(entry != null && sourceChannels.isEmpty()) }
    var failed by remember(entry, retry) { mutableStateOf(false) }
    LaunchedEffect(entry, retry) {
        if (entry != null && sourceChannels.isEmpty()) try {
            catalog.loadGroup(entry)
        } catch (_: IOException) {
            failed = true
        } finally {
            loading = false
        }
    }
    val order = when {
        entry != null -> PhoneChannelOrder(entry.playlist.key, "group-${entry.group.id}")
        group == FavoriteChannels -> PhoneChannelOrder(selected, FavoriteChannels)
        group == null || group == AllChannels -> PhoneChannelOrder(selected, AllChannels)
        else -> null // Recently watched always follows playback history.
    }
    val channels = rememberOrderedChannels(catalog, order, sourceChannels) { failed = true }
    val count = channels.size
    if (search != null) {
        PhoneLiveSearch(
            catalog, search, options, channels,
            groupTitle = title.takeIf { group != null && group != AllChannels },
            groupPlaylist = entry?.playlist?.key,
            onBack = browse::back, onWatch = { channel, show -> browse.watch(channel, show, channels) }, onHold = { held = it },
        )
    } else Column(Modifier.widthIn(max = 800.dp).fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = browse::back) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(CommonR.string.common_navigateBack))
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(pluralStringResource(R.plurals.phone_live_count, count, NumberFormat.getIntegerInstance().format(count)),
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = browse::search) {
                Icon(Icons.Rounded.Search, stringResource(R.string.phone_live_search))
            }
            IconButton(onClick = onSettings) {
                Icon(Icons.Rounded.Tune, stringResource(R.string.phone_live_settings))
            }
        }
        HorizontalDivider(color = liveRule)
        when {
            count > 0 -> key(group) {
                // Resolve the promoted channel against the final ordered list,
                // including Recents after the newly watched channel moved up.
                val index = browse.returnTo?.let { key -> channels.indexOfFirst { it.key == key }.takeIf { it >= 0 } }
                val list = rememberLiveList(
                    index ?: mark.channelIndex, mark.channelOffset,
                    rows = channels,
                    partial = selected == null && group == AllChannels && catalog.guides.values.any { it.catalog == null },
                ) { index, offset ->
                    browse.returned()
                    browse.update(browse.position.copy(channelIndex = index, channelOffset = offset))
                }
                val now = rememberGuideClock()
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    items(count, key = { channels[it].key }) { index ->
                        val channel = channels[index]
                        val guide = catalog.guides[channel.playlist] ?: return@items
                        PhoneChannelRow(
                            channel, guide,
                            number = if (options.numbers) index + 1 else null,
                            playlistName = if (selected == null && entry == null && catalog.guides.size > 1)
                                guide.playlist.name else null,
                            favorite = channel.key in catalog.favorites,
                            now = now.value,
                            onOpen = { browse.watch(channel, group = channels) },
                            onHold = { held = channel },
                        )
                    }
                }
            }
            loading || sourceChannels.isNotEmpty() ->
                Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            failed -> PhoneLiveMessage(R.string.phone_live_group_unavailable, action = CommonR.string.common_retry) { retry++ }
            else -> PhoneLiveMessage(when {
                group == RecentChannels -> R.string.phone_live_empty_recent
                group == FavoriteChannels -> R.string.phone_live_empty_favorites
                else -> R.string.phone_live_no_channels
            })
        }
    }
    held?.let { channel ->
        PhoneChannelActions(
            catalog, channel, onFavorite, onManage,
            onOpen = { browse.watch(channel, group = channels) },
            onDismiss = { held = null },
            channels = if (search == null) channels else emptyList(),
            groupTitle = title,
            order = order.takeUnless { failed },
        )
    }
}
