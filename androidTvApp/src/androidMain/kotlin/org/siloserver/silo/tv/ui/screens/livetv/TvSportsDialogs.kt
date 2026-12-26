package org.siloserver.silo.tv.ui.screens.livetv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalTextStyle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LocalAffiliates
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.SportsAffiliateGroup
import org.siloserver.silo.common.livetv.SportsCard
import org.siloserver.silo.common.livetv.SportsChannelSections
import org.siloserver.silo.common.livetv.SportsChannelSort
import org.siloserver.silo.common.livetv.SportsChoice
import org.siloserver.silo.common.livetv.SportsFavorite
import org.siloserver.silo.common.livetv.SportsGroupRow
import org.siloserver.silo.common.livetv.SportsGuideState
import org.siloserver.silo.common.livetv.SportsMatching
import org.siloserver.silo.common.livetv.SportsMenu
import org.siloserver.silo.common.livetv.SportsPlaylistGroup
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.common.ui.theme.uiStyleButtonShape
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialogDefaults
import org.siloserver.silo.tv.ui.components.TvNavigationGlowRadius
import org.siloserver.silo.tv.ui.components.TvNavigationSurface
import org.siloserver.silo.tv.ui.components.tvDialogSurface

@Composable
private fun SportsDialog(width: Dp, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onBack)
    TvNavigationDialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(TvDialogDefaults.Scrim).padding(28.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(width).tvDialogSurface(stylePalette = LocalUiStyle.current.palette)
                    .dismissGuideDialogOnBack(onBack).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
            )
        }
    }
}

/** Keep the selection visible when the full scan inserts higher-ranked
 * feeds. Leave focus alone if the viewer moved to a header action. */
@Composable
private fun SportsChoices(
    keys: List<Any>,
    initial: Int = 0,
    revealGroup: String? = null,
    row: @Composable (index: Int, modifier: Modifier) -> Unit,
) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = initial)
    var anchor by remember { mutableStateOf(keys[initial]) }
    var opening by remember { mutableStateOf(true) }
    var focused by remember { mutableStateOf<Any?>(null) }
    // Snapshot before the lazy list can dispose an item that moved offscreen.
    val previous = remember(keys) { focused }
    LaunchedEffect(keys) {
        if (anchor !in keys) {
            list.scrollToItem(0)
            anchor = keys.first()
            opening = previous != null
        } else if (previous != null) {
            withFrameNanos { }
            if (anchor == previous && list.layoutInfo.visibleItemsInfo.none { it.key == previous }) {
                list.scrollToItem(keys.indexOf(previous))
                opening = true
            }
        }
    }
    LaunchedEffect(revealGroup) {
        if (revealGroup != null && anchor == revealGroup) {
            val index = keys.indexOf(revealGroup)
            if (index >= 0) list.animateScrollToItem(index)
        }
    }
    LazyColumn(
        state = list,
        contentPadding = PaddingValues(vertical = TvNavigationGlowRadius),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        items(keys.size, key = { keys[it] }) { index ->
            val target = remember { FocusRequester() }
            if (opening && keys[index] == anchor) LaunchedEffect(Unit) {
                target.requestFocus()
                opening = false
            }
            row(index, Modifier.fillMaxWidth().focusRequester(target).onFocusChanged {
                if (it.isFocused) {
                    anchor = keys[index]
                    focused = anchor
                } else if (focused == keys[index]) focused = null
            })
        }
    }
}

@Composable
internal fun SportsOptions(menu: SportsMenu, onBack: () -> Unit, onChoose: (String) -> Unit) {
    SportsOptionDialog(menu.title, menu.options.map { it.id }, menu.options.indexOf(menu.current),
        onBack, { menu.options[it].label }) { onChoose(menu.options[it].id) }
}

@Composable
private fun SportsOptionDialog(
    title: String,
    keys: List<Any>,
    current: Int,
    onBack: () -> Unit,
    label: @Composable (Int) -> String,
    hint: String? = null,
    description: (@Composable (Int) -> String)? = null,
    choose: (Int) -> Unit,
) {
    SportsDialog(420.dp, onBack) {
        val type = MaterialTheme.typography
        Text(title, color = MaterialTheme.colorScheme.onSurface, style = type.headlineSmall)
        if (hint != null) Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, style = type.bodySmall)
        SportsChoices(keys, current) { index, modifier ->
            val active = current == index
            SportsButton(modifier.semantics { selected = active }, { choose(index) }, selected = active) { ink ->
                Column(Modifier.weight(1f)) {
                    Text(label(index), style = ink.label,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (description != null) Text(description(index), color = ink.secondary(.8f),
                        style = type.bodySmall, fontSize = 14.sp)
                }
                if (active) Icon(Icons.Filled.Check, null, Modifier.size(20.dp), tint = ink.accent)
            }
        }
    }
}

@Composable
internal fun SportsPreferencesDialog(
    state: SportsGuideState,
    onBack: () -> Unit,
    hasHiddenChannels: Boolean = false,
    manage: () -> Unit,
) {
    val scores = remember { FocusRequester() }
    val favorites = remember { FocusRequester() }
    var choosingAffiliates by remember { mutableStateOf(false) }
    var choosingMatching by remember { mutableStateOf(false) }
    val locked = state.scoresProtected
    val hidden = state.hideScores || locked
    SportsDialog(454.dp, onBack) {
        val type = MaterialTheme.typography
        Text(stringResource(R.string.tv_sports_options), color = MaterialTheme.colorScheme.onSurface,
            style = type.headlineSmall)
        SportsButton(
            Modifier.fillMaxWidth().focusRequester(scores).semantics { toggleableState = ToggleableState(hidden) },
            state::toggleScores, role = Role.Switch, enabled = !locked, selected = hidden,
        ) { ink ->
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.tv_sports_hide_scores), style = ink.label)
                if (locked) Text(stringResource(R.string.tv_sports_delayed), color = ink.secondary(.8f),
                    style = type.bodySmall, fontSize = 14.sp)
            }
            val icon = when {
                locked -> Icons.Filled.Lock
                hidden -> Icons.Filled.CheckCircle
                else -> Icons.Filled.RadioButtonUnchecked
            }
            Icon(icon, null, Modifier.size(20.dp), tint = if (hidden && !locked) ink.accent else ink.text)
        }
        SportsButton(
            Modifier.fillMaxWidth().semantics { toggleableState = ToggleableState(state.showGameClock) },
            state::toggleGameClock, role = Role.Switch, enabled = !hidden, selected = state.showGameClock && !hidden,
        ) { ink ->
            val color = if (hidden) ink.text.copy(alpha = .55f) else ink.text
            Column(Modifier.weight(1f)) {
                Text(stringResource(CommonR.string.sports_show_game_clock), color = color, style = ink.label)
                Text(stringResource(state.gameClockHint), color = if (hidden) color else ink.secondary(.8f),
                    style = type.bodySmall, fontSize = 14.sp)
            }
            Icon(if (state.showGameClock) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                null, Modifier.size(20.dp), tint = if (state.showGameClock && !hidden) ink.accent else color)
        }
        SportsButton(Modifier.fillMaxWidth().focusRequester(favorites), manage) { ink ->
            Text(stringResource(R.string.tv_sports_manage), Modifier.weight(1f), style = ink.label)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = ink.text)
        }
        if (hasHiddenChannels) {
            val include = state.includeHiddenChannels
            SportsButton(
                Modifier.fillMaxWidth().semantics { toggleableState = ToggleableState(include) },
                state::toggleHiddenChannels, role = Role.Switch, selected = include,
            ) { ink ->
                Text(stringResource(R.string.live_tv_include_hidden_channels), Modifier.weight(1f),
                    style = ink.label)
                Icon(if (include) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                    null, Modifier.size(20.dp), tint = if (include) ink.accent else ink.text)
            }
        }
        SportsButton(Modifier.fillMaxWidth(), { choosingAffiliates = true }) { ink ->
            Text(stringResource(CommonR.string.sports_affiliates), Modifier.weight(1f), style = ink.label)
            Text(stringResource(state.localAffiliates.label), color = ink.secondary(.8f), style = ink.label)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = ink.text)
        }
        SportsButton(Modifier.fillMaxWidth(), { choosingMatching = true }) { ink ->
            Text(stringResource(CommonR.string.sports_channel_matching), Modifier.weight(1f),
                style = ink.label)
            Text(stringResource(state.channelMatching.label), color = ink.secondary(.8f), style = ink.label)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = ink.text)
        }
        LaunchedEffect(locked) { if (locked) favorites.requestFocus() else scores.requestFocus() }
    }
    if (choosingAffiliates) {
        val modes = LocalAffiliates.entries
        SportsOptionDialog(
            stringResource(CommonR.string.sports_affiliates), modes, modes.indexOf(state.localAffiliates),
            onBack = { choosingAffiliates = false }, label = { stringResource(modes[it].label) },
        ) {
            state.setLocalAffiliates(modes[it])
            choosingAffiliates = false
        }
    }
    if (choosingMatching) {
        val modes = SportsMatching.entries
        SportsOptionDialog(
            stringResource(CommonR.string.sports_channel_matching), modes, modes.indexOf(state.channelMatching),
            onBack = { choosingMatching = false }, label = { stringResource(modes[it].label) },
            hint = stringResource(CommonR.string.sports_matching_hint),
            description = { stringResource(modes[it].description) },
        ) {
            state.setChannelMatching(modes[it])
            choosingMatching = false
        }
    }
}

private fun favoritesTitle(people: List<SportsFavorite>) = when {
    people.isEmpty() -> R.string.tv_sports_manage
    people.all { it.fighter } -> R.string.tv_sports_fighters
    people.none { it.fighter } -> R.string.tv_sports_teams
    else -> R.string.tv_sports_manage
}

@Composable
internal fun SportsFavoritesDialog(state: SportsGuideState, people: List<SportsFavorite>, onBack: () -> Unit) {
    val done = remember { FocusRequester() }
    SportsDialog(484.dp, onBack) {
        val type = MaterialTheme.typography
        val colors = MaterialTheme.colorScheme
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(favoritesTitle(people)), Modifier.weight(1f), color = colors.onSurface,
                style = type.headlineSmall)
            SportsButton(Modifier.focusRequester(done), onBack) { ink ->
                Text(stringResource(CommonR.string.common_done), style = ink.label)
            }
        }
        if (people.isEmpty()) {
            Text(stringResource(R.string.tv_sports_add_hint), color = colors.onSurfaceVariant, style = type.bodySmall)
            LaunchedEffect(Unit) { done.requestFocus() }
        } else SportsChoices(people.map { it.key }) { index, modifier ->
            val person = people[index]
            val active = state.isFavorite(person)
            SportsButton(
                modifier.semantics { toggleableState = ToggleableState(active) },
                { state.toggleFavorite(person) }, role = Role.Checkbox, selected = active,
            ) { ink ->
                Icon(if (active) Icons.Filled.Star else Icons.Filled.StarBorder,
                    null, Modifier.size(21.dp), tint = if (active) ink.accent else ink.text)
                Text(person.name, Modifier.weight(1f), style = ink.label,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(person.category, color = ink.secondary(.78f), style = type.bodySmall, fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun SportsChannels(
    card: SportsCard,
    checking: Boolean,
    sources: Map<String, PlaylistGuide>,
    showLogos: Boolean,
    hideScores: Boolean,
    onBack: () -> Unit,
    favorite: () -> Unit,
    unavailable: ((LiveChannel) -> Int?)? = null,
    sort: SportsChannelSort = SportsChannelSort.Default,
    onSort: (SportsChannelSort) -> Unit = {},
    hiddenChannels: Set<ChannelKey> = emptySet(),
    choose: (SportsChoice) -> Unit,
) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    var lineup by remember(card.bouts.isEmpty()) { mutableStateOf(false) }
    val canSort = card.canSort && !lineup && !checking
    var sorting by remember(card.id, canSort) { mutableStateOf(false) }
    val close = remember { FocusRequester() }
    val bouts = remember { FocusRequester() }
    val people = remember { FocusRequester() }
    SportsDialog(630.dp, { if (lineup) lineup = false else onBack() }) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(card.title, color = colors.onSurface, style = type.headlineSmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!hideScores) card.scoreLine?.let { score ->
                    Text(score, color = colors.onSurface, style = type.titleSmall, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
                Text(listOf(card.league, card.status, card.time).distinct().joinToString("  ·  "),
                    color = colors.onSurfaceVariant, style = type.bodySmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            SportsIconButton(Icons.Filled.Close, stringResource(CommonR.string.player_menu_close),
                onBack, Modifier.focusRequester(close))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (checking) CircularProgressIndicator(Modifier.size(20.dp), color = colors.primary)
            val heading = when {
                checking -> CommonR.string.sports_checking
                lineup -> CommonR.string.sports_lineup
                card.feeds.isEmpty() -> CommonR.string.sports_no_feeds
                else -> CommonR.string.sports_channels_title
            }
            Text(stringResource(heading), Modifier.weight(1f), style = type.titleSmall, color = colors.onSurface)
            if (canSort) {
                val selection = stringResource(sort.label)
                SportsButton(Modifier.semantics { stateDescription = selection }, { sorting = true },
                    selected = sort != SportsChannelSort.Default) { ink ->
                    Icon(Icons.AutoMirrored.Filled.Sort, null, Modifier.size(18.dp), tint = ink.text)
                    Text(stringResource(CommonR.string.sports_sort), style = ink.label,
                        fontSize = 14.sp, maxLines = 1)
                }
            }
            if (card.participants.isNotEmpty() && !checking) {
                SportsButton(Modifier.focusRequester(people), favorite, selected = card.favorite) { ink ->
                    Icon(if (card.favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                        null, Modifier.size(18.dp), tint = if (card.favorite) ink.accent else ink.text)
                    Text(stringResource(favoritesTitle(card.participants)), style = ink.label,
                        fontSize = 14.sp, maxLines = 1)
                }
            }
            if (card.bouts.isNotEmpty() && !checking) {
                SportsButton(Modifier.focusRequester(bouts), { lineup = !lineup }) { ink ->
                    Icon(Icons.AutoMirrored.Filled.FormatListBulleted, null, Modifier.size(19.dp), tint = ink.text)
                    Text(stringResource(if (lineup) CommonR.string.sports_channels_title else CommonR.string.sports_lineup),
                        style = ink.label)
                }
            }
        }
        if (lineup) {
            SportsChoices(card.bouts.indices.toList()) { index, modifier ->
                var focused by remember { mutableStateOf(false) }
                TvNavigationSurface(
                    selected = false,
                    focused = focused,
                    modifier = modifier.onFocusChanged { focused = it.isFocused }.focusable(),
                ) {
                    Text(card.bouts[index], Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        color = LocalTextStyle.current.color, style = type.bodySmall)
                }
            }
        } else if (card.feeds.isEmpty()) {
            LaunchedEffect(card.bouts.isEmpty(), card.participants.isEmpty(), checking) {
                when {
                    checking -> close.requestFocus()
                    card.bouts.isNotEmpty() -> bouts.requestFocus()
                    card.participants.isNotEmpty() -> people.requestFocus()
                    else -> close.requestFocus()
                }
            }
        } else key(card.id, sort) {
            if (card.warnEarlyTune) Text(stringResource(CommonR.string.sports_early), color = colors.onSurfaceVariant,
                style = type.bodySmall)
            val sections = remember { SportsChannelSections() }
            var reveal by remember { mutableStateOf<String?>(null) }
            val rows = card.channelRows(sort, sections)
            SportsChoices(rows.map { it.key }, revealGroup = reveal) { index, modifier ->
                val feed = rows[index]
                if (feed is SportsGroupRow) {
                    val expanded = sections.expanded(feed)
                    val status = stringResource(if (expanded) CommonR.string.sports_affiliates_expanded
                        else CommonR.string.sports_affiliates_collapsed)
                    val title = when (feed) {
                        is SportsPlaylistGroup -> stringResource(CommonR.string.sports_playlist_count, feed.name, feed.count)
                        is SportsAffiliateGroup -> stringResource(CommonR.string.sports_affiliates_count, feed.count)
                    }
                    val nested = feed is SportsAffiliateGroup && feed.playlist != null
                    SportsButton(modifier.padding(start = if (nested) 22.dp else 0.dp)
                        .semantics { stateDescription = status }, {
                        sections.toggle(feed)
                        reveal = if (expanded) null else feed.key
                    }, readOnly = checking) { ink ->
                        Icon(if (expanded) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            null, Modifier.size(21.dp), tint = ink.text)
                        Text(title, Modifier.weight(1f), color = ink.text, style = type.titleSmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    return@SportsChoices
                }
                feed as SportsChoice
                val blocked = unavailable?.invoke(feed.channel)
                SportsButton(
                    modifier, { if (!checking && blocked == null) choose(feed) },
                    readOnly = blocked != null, selected = blocked == CommonR.string.sports_already_playing,
                    horizontalPadding = 20.dp,
                ) { ink ->
                    val logo = if (showLogos) sources[feed.channel.playlist]?.logo(feed.channel) else null
                    if (logo != null) LiveChannelLogo(logo, Modifier.size(42.dp, 30.dp))
                    if (feed.channel.key in hiddenChannels) {
                        Icon(Icons.Outlined.VisibilityOff, stringResource(R.string.live_tv_group_hidden),
                            Modifier.size(20.dp), tint = ink.text)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(feed.name, color = ink.primary, style = type.titleSmall, maxLines = 2,
                            overflow = TextOverflow.Ellipsis)
                        val subtitle = if (blocked == null) feed.subtitle else
                            listOfNotNull(stringResource(blocked), feed.coverage, feed.source).joinToString("  ·  ")
                        Text(subtitle, color = ink.secondary(.78f),
                            style = type.bodySmall, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    feed.segment?.let { segment ->
                        Text(segment, Modifier.background(ink.text.copy(alpha = .09f), uiStyleButtonShape(RoundedCornerShape(8.dp)))
                            .padding(horizontal = 9.dp, vertical = 4.dp), color = ink.text, style = type.labelSmall,
                            fontSize = 14.sp, maxLines = 1)
                    }
                    if (feed.fuzzy) {
                        val match = stringResource(CommonR.string.sports_matching_approximate)
                        Text("≈", Modifier.clearAndSetSemantics { stateDescription = match },
                            color = ink.secondary(.78f), style = ink.label, fontSize = 17.sp)
                    }
                    Icon(if (blocked == null) Icons.Filled.PlayArrow else Icons.Filled.Lock,
                        null, Modifier.size(21.dp), tint = if (blocked == null) ink.accent else ink.text)
                }
            }
        }
    }
    if (sorting) {
        val modes = SportsChannelSort.entries
        SportsOptionDialog(stringResource(CommonR.string.sports_sort), modes, modes.indexOf(sort),
            onBack = { sorting = false }, label = { stringResource(modes[it].label) }) {
            sorting = false
            onSort(modes[it])
        }
    }
}
