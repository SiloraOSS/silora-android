package org.siloserver.silo.tv.ui.screens.livetv

import android.text.format.DateFormat
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.VisibilityOff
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.GUIDE_LOG_TAG
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveSearchQuery
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.SearchHit
import org.siloserver.silo.common.livetv.SearchPage
import org.siloserver.silo.common.livetv.SearchPlaylist
import org.siloserver.silo.common.livetv.SearchPrograms
import org.siloserver.silo.common.livetv.SearchSection
import org.siloserver.silo.common.livetv.channels
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.livetv.displayName
import org.siloserver.silo.common.livetv.listings
import org.siloserver.silo.common.livetv.liveNamesFor
import org.siloserver.silo.common.livetv.programs
import org.siloserver.silo.common.livetv.searchHistory
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvFilterChip
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeField
import org.siloserver.silo.tv.ui.screens.search.rememberTvVoiceSearch

private val SearchSection.label: Int
    get() = when (this) {
        SearchSection.Channels -> R.string.live_tv_search_channels
        SearchSection.Now -> R.string.live_tv_search_now
        SearchSection.Upcoming -> R.string.live_tv_search_upcoming
        SearchSection.Replay -> R.string.live_tv_search_replay
    }

@Composable
internal fun LiveSearchScreen(
    sources: Map<String, PlaylistGuide>,
    previewSpace: Dp,
    showLogos: Boolean,
    hiddenChannels: Set<ChannelKey>,
    includeHidden: Boolean,
    onToggleHidden: () -> Unit,
    play: (LiveChannel, GuideProgram?) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val field = remember { FocusRequester() }
    val mic = remember { FocusRequester() }
    val clear = remember { FocusRequester() }
    val filterButton = remember { FocusRequester() }
    val activeTab = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    val all = stringResource(R.string.live_tv_all_playlists)
    val context = LocalContext.current
    val hint = stringResource(R.string.live_tv_search_hint)
    val voice = rememberTvVoiceSearch(
        prompt = hint,
        onResult = { query = it },
        onUnavailable = { Toast.makeText(context, CommonR.string.search_voiceUnavailableTv, Toast.LENGTH_LONG).show() },
    )
    LaunchedEffect(Unit) { field.requestFocus() }
    Column(Modifier.fillMaxSize().background(colors.background).padding(horizontal = 48.dp, vertical = 20.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(end = previewSpace).height(if (previewSpace > 0.dp) 184.dp else 160.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.live_tv_search), color = colors.onBackground,
                style = MaterialTheme.typography.headlineMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f).padding(end = 10.dp).onPreviewKeyEvent {
                    if (it.type != KeyEventType.KeyDown || it.key != Key.DirectionRight) return@onPreviewKeyEvent false
                    if (voice.isAvailable) mic.requestFocus() else clear.requestFocus()
                    true
                }) {
                    TvSelectToShowImeHost {
                        TvMarqueeField(
                            query, { query = it }, Icons.Filled.Search, hint,
                            focusRequester = field, imeAction = ImeAction.Search,
                            onImeAction = {
                                keyboard?.hide()
                                focus.moveFocus(FocusDirection.Down)
                            },
                        )
                    }
                }
                if (voice.isAvailable) {
                    SearchButton(Modifier.size(44.dp).focusRequester(mic).focusProperties {
                        left = field
                        right = clear
                        down = filterButton
                    }, click = {
                        keyboard?.hide()
                        voice.start()
                    }) { Icon(Icons.Filled.Mic, stringResource(CommonR.string.search_voice), tint = it) }
                }
                SearchButton(Modifier.size(44.dp).focusRequester(clear).focusProperties {
                    left = if (voice.isAvailable) mic else field
                    down = filterButton
                }, click = {
                    field.requestFocus()
                    query = ""
                }) { Icon(Icons.Filled.Close, stringResource(R.string.live_tv_epg_clear), tint = it) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val button = Modifier.height(38.dp).focusProperties {
                    up = field
                    if (query.isNotBlank()) down = activeTab
                }
                PlaylistFilterChip(
                    name = sources[filter]?.playlist?.name ?: all,
                    active = true,
                    modifier = button.weight(1f, fill = false).focusRequester(filterButton),
                    showArrow = true,
                    onClick = { picking = true },
                )
                if (hiddenChannels.isNotEmpty()) {
                    SearchButton(button.widthIn(max = 260.dp), active = includeHidden, checkable = true,
                        click = onToggleHidden) { ink ->
                        Icon(if (includeHidden) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                            null, Modifier.size(18.dp), tint = ink)
                        Text(stringResource(R.string.live_tv_include_hidden_channels), color = ink,
                            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        val excluded = if (includeHidden) emptySet() else hiddenChannels
        val playlists = sources.values.filter { filter == null || it.key == filter }.map {
            SearchPlaylist(it, it.catalog, it.schedules.index, it.catalogProblem != null || it.schedules.indexFailed,
                customNames = liveNamesFor(it.key).channels, excludedChannels = excluded)
        }
        val term = query.trim()
        if (term.isNotEmpty()) key(term, filter, includeHidden) {
            SearchResults(remember { LiveSearchQuery(term) }, playlists, sources, showLogos, hiddenChannels,
                filterButton, activeTab, play)
        }
    }
    if (picking) TvNavigationDialog(onDismissRequest = { picking = false }) {
        val options = listOf(null) + sources.keys
        val initial = remember { FocusRequester() }
        val state = rememberLazyListState(options.indexOf(filter).coerceAtLeast(0))
        LazyColumn(
            Modifier.width(360.dp).heightIn(max = 380.dp).background(colors.surface, RoundedCornerShape(18.dp)).padding(18.dp),
            state = state, verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(options) { id ->
                val active = filter == id
                val modifier = Modifier.fillMaxWidth().height(42.dp)
                PlaylistFilterChip(
                    name = sources[id]?.playlist?.name ?: all,
                    active = active,
                    modifier = if (active) modifier.focusRequester(initial) else modifier,
                ) {
                    filter = id
                    picking = false
                }
            }
        }
        LaunchedEffect(Unit) { initial.requestFocus() }
    }
}

@Composable
private fun PlaylistFilterChip(
    name: String,
    active: Boolean,
    modifier: Modifier,
    showArrow: Boolean = false,
    onClick: () -> Unit,
) {
    TvFilterChip(
        selected = active,
        onClick = onClick,
        modifier = modifier.semantics {
            role = Role.Button
            selected = active
        },
        contentPadding = PaddingValues(horizontal = 22.dp),
    ) {
        Row(
            modifier = if (showArrow) Modifier.fillMaxHeight() else Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                name,
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 14.sp, lineHeight = 18.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showArrow) Icon(Icons.Filled.ArrowDropDown, stringResource(R.string.live_tv_search_filter))
        }
    }
}

@Composable
private fun SearchResults(
    query: LiveSearchQuery,
    playlists: List<SearchPlaylist>,
    sources: Map<String, PlaylistGuide>,
    showLogos: Boolean,
    hiddenChannels: Set<ChannelKey>,
    filterButton: FocusRequester,
    activeTab: FocusRequester,
    play: (LiveChannel, GuideProgram?) -> Unit,
) {
    var now by remember { mutableStateOf(clockSeconds()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            now = clockSeconds()
        }
    }
    var channels by remember { mutableStateOf(SearchPage(emptyList())) }
    var results by remember { mutableStateOf(SearchPrograms()) }
    var limit by remember { mutableIntStateOf(100) }
    var requestedChecks by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var checking by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val checked = remember(playlists) { mutableMapOf<ChannelKey, List<GuideProgram>>() }
    LaunchedEffect(playlists, now, limit, requestedChecks) {
        checking = false
        loading = true
        delay(250)
        val start = android.os.SystemClock.elapsedRealtime()
        channels = SearchPage(query.channels(playlists))
        val channelMs = android.os.SystemClock.elapsedRealtime() - start
        results = query.programs(playlists, now, limit, checked.toMap())
        if (Log.isLoggable(GUIDE_LOG_TAG, Log.DEBUG)) {
            val total = android.os.SystemClock.elapsedRealtime() - start
            Log.d(GUIDE_LOG_TAG, "search rows=${playlists.sumOf { it.catalog?.size ?: 0 }} channelsMs=$channelMs totalMs=$total")
        }
        loading = false
        // Most matches need no provider request. Verify a few archive candidates
        // after typing stops, and let the viewer request further batches.
        val count = if (requestedChecks == 0) minOf(6, results.suggested) else requestedChecks
        val targets = results.pending.take((count - checked.size).coerceAtLeast(0))
        if (targets.isNotEmpty()) {
            checking = true
            delay(400)
            for (channel in targets) {
                val history = sources.getValue(channel.playlist).schedules.searchHistory(channel)
                if (history == null) failed = true
                checked[channel.key] = history.orEmpty().filter { it.end <= now && query.matches(it.title) }
            }
            results = query.programs(playlists, now, limit, checked.toMap())
            checking = false
        }
    }

    val context = LocalContext.current
    val day = remember { SimpleDateFormat("EEE, MMM d", Locale.getDefault()) }
    val time = remember { DateFormat.getTimeFormat(context) }
    fun airtime(show: GuideProgram): String {
        val start = Date(show.start * 1000)
        return day.format(start) + "   ·   " + time.format(start) + " – " + time.format(Date(show.end * 1000))
    }
    var details by remember { mutableStateOf<SearchHit?>(null) }
    var selected by remember { mutableStateOf<SearchSection?>(null) }
    fun page(section: SearchSection) = results.pages[section] ?: channels
    val section = selected ?: SearchSection.entries.firstOrNull { page(it).hits.isNotEmpty() } ?: SearchSection.Channels
    val current = page(section)
    val focus = LocalFocusManager.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (tab in SearchSection.entries) {
            val data = page(tab)
            val count = data.hits.size.toString() + if (data.more) "+" else ""
            val modifier = Modifier.weight(if (tab == SearchSection.Channels || tab == SearchSection.Now) .77f else 1.23f)
                .height(40.dp).focusProperties { up = filterButton }
                .then(if (section == tab) Modifier.focusRequester(activeTab) else Modifier)
                .onFocusChanged { if (it.isFocused) selected = tab }
            SearchButton(modifier, section == tab, click = { focus.moveFocus(FocusDirection.Down) }) {
                Text(stringResource(tab.label) + "   " + count, color = it, maxLines = 1, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    val pending = loading || playlists.any {
        !it.failed && (it.catalog == null || it.index == null && it.source.schedules.enabledIds.isNotEmpty())
    }
    val status = when {
        checking -> R.string.live_tv_search_checking
        pending -> R.string.live_tv_search_loading
        failed || results.incomplete || playlists.any { it.failed } -> R.string.live_tv_search_partial
        current.hits.isEmpty() -> R.string.live_tv_search_empty
        else -> null
    }
    Box(Modifier.height(28.dp), contentAlignment = Alignment.CenterStart) {
        status?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodySmall) }
    }
    key(section) {
        LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            itemsIndexed(current.hits, key = { _, hit -> "${hit.channel.playlist}:${hit.channel.id}:${hit.program?.start}" }) { index, hit ->
                val channel = hit.channel
                val source = sources.getValue(channel.playlist)
                val group = channel.groupId?.let { id ->
                    liveNamesFor(source.key).groups["group-$id"] ?: source.groups?.firstOrNull { it.id == id }?.name
                }
                val program = hit.program
                val label = if (program == null) group else airtime(program) + "   ·   " + channel.displayName
                SearchButton(Modifier.fillMaxWidth().height(60.dp).focusProperties {
                    if (index == 0) up = activeTab
                }, click = {
                    if (program == null) play(channel, null) else details = hit
                }) { ink ->
                    if (showLogos) {
                        val logo = source.logo(channel)
                        if (logo == null) Icon(Icons.Filled.LiveTv, null, Modifier.size(42.dp), tint = ink)
                        else LiveChannelLogo(logo, Modifier.size(42.dp))
                    }
                    if (channel.key in hiddenChannels) {
                        Icon(Icons.Outlined.VisibilityOff, stringResource(R.string.live_tv_group_hidden),
                            Modifier.size(20.dp), tint = ink)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(hit.program?.title ?: channel.displayName, color = ink, style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (label != null) Text(label, color = ink.copy(alpha = .82f),
                            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(source.playlist.name, modifier = Modifier.widthIn(max = 230.dp), color = ink.copy(alpha = .84f),
                        style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (current.more) item {
                SearchButton(Modifier.fillMaxWidth().height(40.dp), click = { limit += 100 }) {
                    Text(stringResource(R.string.live_tv_search_more), color = it)
                }
            }
            if (section == SearchSection.Replay && results.pending.isNotEmpty()) item {
                SearchButton(Modifier.fillMaxWidth().height(40.dp).focusProperties {
                    if (current.hits.isEmpty()) up = activeTab
                }, click = { if (!checking && !loading) requestedChecks = checked.size + 10 }) {
                    Text(stringResource(R.string.live_tv_search_history, results.pending.size), color = it)
                }
            }
        }
    }
    details?.let { hit ->
        val channel = hit.channel
        val source = sources.getValue(channel.playlist)
        val days = source.days(channel)
        val chosen = checkNotNull(hit.program)
        val listings = source.schedules.listings(channel, days)
        val show = listings.programs.firstOrNull { it.start == chosen.start } ?: chosen
        val at = clockSeconds()
        GuideProgramDetails(
            channel, if (showLogos) source.logo(channel) else null, show, airtime(show), show.end <= at, show.canOpenArchive(days, at),
            dismiss = { details = null },
            watch = { program -> if (program == null || program.canOpenArchive(days, clockSeconds())) play(channel, program) },
            closeLabel = R.string.live_tv_search_back,
        )
    }
}

@Composable
private fun SearchButton(
    modifier: Modifier,
    active: Boolean = false,
    checkable: Boolean = false,
    click: () -> Unit,
    content: @Composable RowScope.(Color) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val outline = if (active && !focused) Modifier.border(2.dp, colors.secondary, shape) else Modifier
    Row(
        modifier.onFocusChanged { focused = it.isFocused }.semantics {
            if (checkable) toggleableState = ToggleableState(active) else selected = active
        }
            .background(if (focused) colors.secondary else colors.surfaceVariant, shape)
            .then(outline).clickable(role = if (checkable) Role.Checkbox else Role.Button, onClick = click)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) { content(if (focused) colors.onSecondary else colors.onSurfaceVariant) }
}
