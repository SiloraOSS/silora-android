package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import org.siloserver.silo.android.R
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.SearchHit
import org.siloserver.silo.common.livetv.SearchPlaylist
import org.siloserver.silo.common.livetv.SearchSection
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.livetv.displayName
import org.siloserver.silo.common.livetv.listings
import org.siloserver.silo.common.livetv.liveNamesFor

@Composable
internal fun PhoneLiveSearch(
    catalog: PhoneLiveCatalog,
    search: PhoneSearchState,
    options: PhoneGuideOptions,
    channels: List<LiveChannel>,
    groupTitle: String?,
    groupPlaylist: String?,
    onBack: () -> Unit,
    onWatch: (LiveChannel, GuideProgram?) -> Unit,
    onHold: (LiveChannel) -> Unit,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val field = remember { FocusRequester() }
    fun dismissKeyboard() {
        keyboard?.hide()
        focus.clearFocus()
    }
    val filter = groupPlaylist ?: search.playlist
    val enabled = catalog.playlists.filter { it.enabled }
    Column(Modifier.widthIn(max = 800.dp).fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(start = 4.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { dismissKeyboard(); onBack() }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(CommonR.string.common_navigateBack))
            }
            Text(groupTitle ?: stringResource(R.string.phone_live_search), Modifier.weight(1f),
                fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (groupPlaylist == null && enabled.size > 1) {
                PlaylistPicker(enabled, search.playlist, select = { dismissKeyboard(); search.filter(it) })
            }
        }
        OutlinedTextField(
            value = search.text,
            onValueChange = search::edit,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp).focusRequester(field),
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            placeholder = { Text(stringResource(R.string.phone_live_search_hint), maxLines = 1) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { dismissKeyboard() }),
            trailingIcon = {
                if (search.text.isNotEmpty()) {
                    IconButton(onClick = {
                        search.edit("")
                        field.requestFocus()
                        keyboard?.show()
                    }) { Icon(Icons.Rounded.Close, stringResource(CommonR.string.search_clear)) }
                }
            },
        )
        LaunchedEffect(search) {
            if (search.focusOnEntry) {
                field.requestFocus()
                search.focusOnEntry = false
            }
        }
        val results = search.results
        if (results.query.term.isEmpty()) return@Column
        val inputs = catalog.guides.values.filter { filter == null || it.key == filter }.map {
            SearchPlaylist(it, it.catalog, it.schedules.index, it.catalogProblem != null || it.schedules.indexFailed,
                customNames = liveNamesFor(it.key).channels)
        }
        key(results) {
            SearchResults(
                catalog, inputs, results, channels, options,
                onInteract = ::dismissKeyboard, onWatch = onWatch, onHold = onHold,
            )
        }
    }
}

@Composable
private fun SearchResults(
    catalog: PhoneLiveCatalog,
    inputs: List<SearchPlaylist>,
    results: PhoneSearchResults,
    channels: List<LiveChannel>,
    options: PhoneGuideOptions,
    onInteract: () -> Unit,
    onWatch: (LiveChannel, GuideProgram?) -> Unit,
    onHold: (LiveChannel) -> Unit,
) {
    val clock = rememberGuideClock()
    val minute by remember(clock) { derivedStateOf { clock.value / 60 } }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val revision = catalog.assignmentRevision
    val active = lifecycle.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(active, inputs, channels, revision, results.limit, results.requestedChecks, minute, options.numbers) {
        if (active) results.scan(inputs, channels, revision, options.numbers, clockSeconds())
    }
    val tab = results.selected ?: SearchSection.entries.firstOrNull { results.page(it).hits.isNotEmpty() }
        ?: SearchSection.Channels
    val page = results.page(tab)
    val pending = results.scanning || inputs.any {
        !it.failed && (it.catalog == null || it.index == null && it.source.schedules.enabledIds.isNotEmpty())
    }
    var details by remember(inputs, revision) { mutableStateOf<SearchHit?>(null) }

    Row(Modifier.fillMaxWidth().selectableGroup().padding(horizontal = 8.dp, vertical = 6.dp)) {
        for (section in SearchSection.entries) {
            val data = results.page(section)
            val selected = tab == section
            val label = when (section) {
                SearchSection.Channels -> R.string.phone_live_search_channels
                SearchSection.Now -> R.string.phone_live_search_now
                SearchSection.Upcoming -> R.string.phone_live_search_upcoming
                SearchSection.Replay -> R.string.phone_live_schedule_catch_up
            }
            val color = if (selected) liveAccent else MaterialTheme.colorScheme.onSurfaceVariant
            Column(
                Modifier.weight(1f).selectable(selected, role = Role.Tab) {
                    onInteract()
                    results.selected = section
                }.then(if (selected) Modifier.background(color.copy(alpha = .14f), RoundedCornerShape(12.dp)) else Modifier)
                    .heightIn(min = 48.dp).padding(vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(label), color = color, style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
                Text(data.hits.size.toString() + if (data.more) "+" else "", color = color, fontSize = 13.sp)
            }
        }
    }
    if (pending || results.checking) LinearProgressIndicator(Modifier.fillMaxWidth(), color = liveAccent)
    else HorizontalDivider(color = liveRule)
    val message = when {
        results.checking -> R.string.phone_live_search_checking
        results.failed || results.programs.incomplete || inputs.any { it.failed } -> R.string.phone_live_search_partial
        !pending && page.hits.isEmpty() -> if (tab == SearchSection.Channels) R.string.phone_live_empty_search
            else R.string.phone_live_search_empty_programs
        else -> null
    }
    if (message != null) Text(stringResource(message), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    key(tab) {
        val saved = results.positions[tab] ?: (0 to 0)
        val list = rememberLiveList(saved.first, saved.second, pending || results.checking) { index, offset ->
            results.positions[tab] = index to offset
        }
        LazyColumn(Modifier.fillMaxSize(), state = list) {
            items(page.hits.size, key = { index ->
                val hit = page.hits[index]
                "${hit.channel.playlist}:${hit.channel.id}:${hit.program?.start}"
            }) { index ->
                val hit = page.hits[index]
                val channel = hit.channel
                val guide = catalog.guides[channel.playlist] ?: return@items
                if (hit.program == null) {
                    PhoneChannelRow(
                        channel, guide, results.numbers[channel.key], guide.playlist.name,
                        channel.key in catalog.favorites, clock.value,
                        onOpen = { onInteract(); results.selected = tab; onWatch(channel, null) },
                        onHold = { onInteract(); results.selected = tab; onHold(channel) },
                    )
                } else {
                    ProgramResult(guide, channel, checkNotNull(hit.program)) {
                        onInteract()
                        results.selected = tab
                        details = hit
                    }
                }
            }
            if (page.more) item {
                TextButton({ results.limit += 100 }, Modifier.fillMaxWidth(), enabled = !results.scanning) {
                    Text(stringResource(R.string.phone_live_search_more))
                }
            }
            if (tab == SearchSection.Replay && results.programs.pending.isNotEmpty()) item {
                TextButton(results::checkMore, Modifier.fillMaxWidth(), enabled = !results.checking && !results.scanning) {
                    val remaining = results.programs.pending.size
                    Text(pluralStringResource(R.plurals.phone_live_search_more_history, remaining, remaining))
                }
            }
        }
    }
    details?.let { hit ->
        val guide = catalog.guides[hit.channel.playlist] ?: return@let
        val days = guide.days(hit.channel)
        val chosen = checkNotNull(hit.program)
        val selected = remember(hit) { minOf(chosen.start, clockSeconds()) }
        val listings = guide.schedules.listings(hit.channel, days, browsingAt = selected, checkArchiveAt = selected)
        val show = listings.programs.firstOrNull { it.start == chosen.start } ?: chosen
        val now = clock.value
        ScheduleDetails(hit.channel, show, actions = {
            if (show.end > now) TextButton(onClick = { onWatch(hit.channel, null) }) {
                Text(stringResource(R.string.phone_live_search_watch))
            }
            if (show.canOpenArchive(days, now)) TextButton(onClick = {
                if (show.canOpenArchive(days, clockSeconds())) onWatch(hit.channel, show)
            }) {
                Text(stringResource(if (show.end > now) R.string.phone_live_restart else R.string.phone_live_schedule_replay))
            }
        }) { details = null }
    }
}

@Composable
private fun ProgramResult(guide: PlaylistGuide, channel: LiveChannel, program: GuideProgram, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 17.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        PhoneChannelLogo(channel, guide, Modifier.size(51.dp, 40.dp))
        Column(Modifier.weight(1f)) {
            Text(programTitle(program), fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${dayLabel(program.start)} · ${clockLabel(program.start)} – ${clockLabel(program.end)}",
                fontSize = 14.sp, lineHeight = 21.sp, color = liveAccent)
            Text("${channel.displayName} · ${guide.playlist.name}", color = colors.onSurfaceVariant,
                fontSize = 12.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    HorizontalDivider(color = liveRule)
}
