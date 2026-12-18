package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.IOException
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.siloserver.silo.android.R
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveSearchQuery
import org.siloserver.silo.common.R as CommonR

@Composable
internal fun PhoneChannelBrowser(
    catalog: PhoneLiveCatalog,
    browse: PhoneBrowse,
    onFavorite: (LiveChannel) -> Unit,
) {
    val selected = browse.playlist
    val mark = browse.position
    val group = mark.group.takeIf { browse.browsing }
    val entry = catalog.groups(selected).firstOrNull { it.browseKey == group }
    val title = when {
        browse.searching -> stringResource(R.string.phone_live_search)
        group == RecentChannels -> stringResource(R.string.phone_live_recent)
        group == FavoriteChannels -> favoritesLabel(selected)
        else -> entry?.group?.name ?: stringResource(R.string.phone_live_all)
    }
    val channels = when (group) {
        null, AllChannels -> catalog.channels(selected)
        RecentChannels -> catalog.recentChannels(selected)
        FavoriteChannels -> catalog.favoriteChannels(selected)
        else -> entry?.channels.orEmpty()
    }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember(entry, retry) { mutableStateOf(entry != null && channels.isEmpty()) }
    var failed by remember(entry, retry) { mutableStateOf(false) }
    LaunchedEffect(entry, retry) {
        if (entry != null && channels.isEmpty()) try {
            catalog.loadGroup(entry)
        } catch (_: IOException) {
            failed = true
        } finally {
            loading = false
        }
    }
    val query = browse.query.trim()
    var filtered by remember { mutableStateOf<List<LiveChannel>?>(null) }
    LaunchedEffect(channels, query) {
        filtered = null
        if (query.isNotEmpty()) {
            filtered = withContext(Dispatchers.Default) {
                val search = LiveSearchQuery(query)
                val context = currentCoroutineContext()
                channels.filter { context.ensureActive(); search.matches(it.name) }
            }
        }
    }
    val rows = if (query.isEmpty()) channels else filtered.orEmpty()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = browse::back) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(CommonR.string.common_navigateBack))
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(pluralStringResource(R.plurals.phone_live_count, rows.size, NumberFormat.getIntegerInstance().format(rows.size)),
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!browse.searching) IconButton(onClick = browse::search) {
                Icon(Icons.Rounded.Search, stringResource(R.string.phone_live_search))
            }
        }
        if (browse.searching) {
            val focus = remember { FocusRequester() }
            OutlinedTextField(
                value = browse.query,
                onValueChange = { browse.query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(focus),
                singleLine = true,
                placeholder = { Text(stringResource(R.string.phone_live_search_hint)) },
            )
            LaunchedEffect(focus) { focus.requestFocus() }
        }
        HorizontalDivider(color = liveRule)
        when {
            rows.isNotEmpty() -> key(group, browse.searching) {
                val searching = browse.searching
                val list = rememberLiveList(
                    if (searching) 0 else mark.channelIndex, if (searching) 0 else mark.channelOffset,
                ) { index, offset ->
                    if (!searching) browse.update(browse.position.copy(channelIndex = index, channelOffset = offset))
                }
                if (searching) LaunchedEffect(query) { list.scrollToItem(0) }
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    itemsIndexed(rows, key = { _, channel -> channel.key }) { _, channel ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(channel.name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (selected == null && catalog.guides.size > 1) {
                                    Text(catalog.guides[channel.playlist]?.playlist?.name.orEmpty(), fontSize = 13.sp, color = liveAccent)
                                }
                            }
                            val favorite = channel.key in catalog.favorites
                            IconButton(onClick = { onFavorite(channel) }) {
                                Icon(
                                    if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    stringResource(if (favorite) R.string.phone_live_favorite_remove else R.string.phone_live_favorite_add),
                                    tint = liveAccent,
                                )
                            }
                        }
                        HorizontalDivider(color = liveRule)
                    }
                }
            }
            loading || (query.isNotEmpty() && filtered == null) ->
                Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            failed -> PhoneLiveMessage(R.string.phone_live_group_unavailable, action = CommonR.string.common_retry) { retry++ }
            else -> PhoneLiveMessage(when {
                query.isNotEmpty() -> R.string.phone_live_empty_search
                group == RecentChannels -> R.string.phone_live_empty_recent
                group == FavoriteChannels -> R.string.phone_live_empty_favorites
                else -> R.string.phone_live_no_channels
            })
        }
    }
}
