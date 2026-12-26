package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.SportsBaseball
import androidx.compose.material.icons.rounded.SportsBasketball
import androidx.compose.material.icons.rounded.SportsFootball
import androidx.compose.material.icons.rounded.SportsHockey
import androidx.compose.material.icons.rounded.SportsKabaddi
import androidx.compose.material.icons.rounded.SportsMma
import androidx.compose.material.icons.rounded.SportsMotorsports
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.theme.SiloGroupedCell
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.SportsAffiliateGroup
import org.siloserver.silo.common.livetv.SportsBoard
import org.siloserver.silo.common.livetv.SportsCard
import org.siloserver.silo.common.livetv.SportsChannelSections
import org.siloserver.silo.common.livetv.SportsChannelSort
import org.siloserver.silo.common.livetv.SportsChoice
import org.siloserver.silo.common.livetv.SportsFavorite
import org.siloserver.silo.common.livetv.SportsFilter
import org.siloserver.silo.common.livetv.SportsGroupRow
import org.siloserver.silo.common.livetv.SportsPlaylistGroup
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette

@Composable
internal fun PhoneSportsEvents(
    visit: PhoneSportsVisit,
    board: SportsBoard,
    selected: String?,
    open: (SportsCard) -> Unit,
) {
    val guide = visit.guide
    val colors = MaterialTheme.colorScheme
    board.notice?.let { notice ->
        Text(notice, Modifier.padding(horizontal = 19.dp, vertical = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 13.sp, color = colors.onSurfaceVariant)
    }
    LazyColumn(Modifier.fillMaxSize(), state = visit.list, contentPadding = PaddingValues(
        start = 16.dp, end = 16.dp, bottom = 18.dp,
    )) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).toggleable(guide.channelsOnly, role = Role.Checkbox) { visit.toggleChannels() }
                        .heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = guide.channelsOnly, onCheckedChange = null)
                    Text(stringResource(CommonR.string.sports_channels_only), fontSize = 14.sp,
                        color = colors.onSurfaceVariant)
                }
                if (guide.favoritesOnly || guide.query.isNotEmpty() ||
                    board.menus.any { it.filter != SportsFilter.DAY && it.current.id != "" }) {
                    TextButton(onClick = {
                        guide.clearFilters()
                        visit.list.requestScrollToItem(0)
                    }) {
                        Text(stringResource(CommonR.string.sports_reset), color = liveAccent)
                    }
                }
            }
        }
        if (board.cards.isEmpty()) item {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (board.loading) CircularProgressIndicator(Modifier.size(30.dp))
                else Icon(Icons.Rounded.EmojiEvents, null, Modifier.size(42.dp), liveAccent)
                Text(board.empty, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                if (!board.loading && board.canShowAll) Button(onClick = visit::toggleChannels) {
                    Text(stringResource(CommonR.string.sports_show_all))
                }
                if (!board.loading && guide.favoritesOnly) TextButton(onClick = {
                    guide.toggleFavoritesOnly()
                    visit.list.requestScrollToItem(0)
                }) { Text(stringResource(R.string.sports_mobile_all_participants), color = liveAccent) }
            }
        }
        itemsIndexed(board.cards, key = { _, card -> card.id }) { index, card ->
            if (card.section != board.cards.getOrNull(index - 1)?.section) {
                Text(card.section, Modifier.padding(start = 2.dp, top = 7.dp, bottom = 10.dp).semantics { heading() },
                    fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.35).sp)
            }
            SportsEventCard(card, selected == card.id, guide.hideScores || guide.scoresProtected) { open(card) }
        }
    }
}

@Composable
private fun SportsEventCard(card: SportsCard, active: Boolean, hideScores: Boolean, open: () -> Unit) {
    val shape = RoundedCornerShape(17.dp)
    val outline = if (active) Modifier.border(1.5.dp, liveAccent, shape) else Modifier
    Row(
        Modifier.fillMaxWidth().padding(bottom = 9.dp).clip(shape).background(SiloGroupedCell)
            .then(outline).semantics { selected = active }.clickable(role = Role.Button, onClick = open)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = if (card.isMotorsport) Icons.Rounded.SportsMotorsports else when (card.code) {
            "NFL", "NCAAF" -> Icons.Rounded.SportsFootball
            "NBA", "NCAAB", "WNCAAB" -> Icons.Rounded.SportsBasketball
            "NHL" -> Icons.Rounded.SportsHockey
            "MLB" -> Icons.Rounded.SportsBaseball
            "UFC", "BOXING" -> Icons.Rounded.SportsMma
            "AEW" -> Icons.Rounded.SportsKabaddi
            else -> Icons.Rounded.SportsSoccer
        }
        Box(Modifier.size(42.dp).background(liveAccent.copy(alpha = .12f), CircleShape),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(24.dp), liveAccent)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            SportsIdentity(card, showFavorite = card.favorite)
            Text(card.title, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (!hideScores) card.scoreLine?.let { score ->
                Text(score, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val ink = if (card.hasChannels) liveAccent else MaterialTheme.colorScheme.onSurfaceVariant
                Text(card.count, Modifier.weight(1f, fill = false), color = ink, fontSize = 13.sp,
                    fontWeight = FontWeight.Medium)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(17.dp), tint = ink)
            }
        }
    }
}

@Composable
private fun SportsIdentity(card: SportsCard, showFavorite: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showFavorite) Icon(Icons.Rounded.Star, stringResource(R.string.sports_mobile_includes_favorite),
            Modifier.size(16.dp), liveAccent)
        Text(card.league, Modifier.weight(1f), fontSize = 13.sp, color = colors.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
        val statusColor = if (card.live) LocalUiStyle.current.palette?.link ?: colors.error else colors.onSurface
        if (card.live) Box(Modifier.size(7.dp).background(statusColor, CircleShape))
        Text(card.status, fontSize = 13.sp, color = statusColor,
            fontWeight = FontWeight.SemiBold)
    }
}

internal class PhoneSportsDetailState(val sort: SportsChannelSort, val onSort: (SportsChannelSort) -> Unit) {
    var lineup by mutableStateOf(false)
    val sections = SportsChannelSections()
    val scroll = LazyListState()
}

@Composable
private fun ChannelSortButton(detail: PhoneSportsDetailState) {
    var open by remember { mutableStateOf(false) }
    val selection = stringResource(detail.sort.label)
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.semantics { stateDescription = selection }) {
            Icon(Icons.AutoMirrored.Filled.Sort, null, Modifier.size(18.dp), tint = liveAccent)
            Text(stringResource(CommonR.string.sports_sort), Modifier.padding(start = 5.dp), color = liveAccent)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SportsChannelSort.entries.forEach { mode ->
                val active = mode == detail.sort
                DropdownMenuItem(
                    text = { Text(stringResource(mode.label)) },
                    modifier = Modifier.semantics { selected = active },
                    trailingIcon = { if (active) Icon(Icons.Rounded.Check, null, tint = liveAccent) },
                    onClick = { open = false; detail.onSort(mode) },
                )
            }
        }
    }
}

@Composable
private fun SportsGroupHeading(group: SportsGroupRow, sections: SportsChannelSections, enabled: Boolean) {
    val expanded = sections.expanded(group)
    val status = stringResource(if (expanded) CommonR.string.sports_affiliates_expanded
        else CommonR.string.sports_affiliates_collapsed)
    val label = when (group) {
        is SportsPlaylistGroup -> stringResource(CommonR.string.sports_playlist_count, group.name, group.count)
        is SportsAffiliateGroup -> stringResource(CommonR.string.sports_affiliates_count, group.count)
    }
    val style = when (group) {
        is SportsPlaylistGroup -> Modifier.clip(RoundedCornerShape(12.dp)).background(liveAccent.copy(alpha = .09f))
        is SportsAffiliateGroup -> Modifier.padding(start = if (group.playlist != null) 12.dp else 0.dp)
    }
    if (group is SportsAffiliateGroup) HorizontalDivider(color = liveRule)
    Row(
        Modifier.fillMaxWidth().then(style).semantics { heading(); stateDescription = status }
            .clickable(enabled = enabled, role = Role.Button) { sections.toggle(group) }
            .heightIn(min = 52.dp).padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(if (expanded) Icons.Rounded.KeyboardArrowDown else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            null, Modifier.size(38.dp).padding(6.dp), liveAccent)
        Text(label, color = liveAccent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun PhoneSportsDetails(
    card: SportsCard,
    sources: Map<String, PlaylistGuide>,
    checking: Boolean,
    hideScores: Boolean,
    favorite: (List<SportsFavorite>) -> Unit,
    inline: Boolean,
    detail: PhoneSportsDetailState,
    feedProblem: ((LiveChannel) -> Int?)? = null,
    choose: (SportsChoice) -> Unit,
) {
    val lineup = detail.lineup && card.bouts.isNotEmpty()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val heading = stringResource(CommonR.string.sports_channels_title)
    val subtitleStyle = LocalTextStyle.current.copy(fontSize = 13.sp, lineHeight = 18.sp)
    val measurer = rememberTextMeasurer()
    // Keep room for the matchup title. Fight cards use tabs in place of the channel heading.
    val actionsByChannels = card.canSort && !checking && card.bouts.isEmpty()
    @Composable
    fun Actions() {
        if (card.canSort && !checking && !lineup) ChannelSortButton(detail)
        if (card.participants.isNotEmpty()) {
            IconButton(onClick = { favorite(card.participants) }, enabled = !checking) {
                Icon(if (card.favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    stringResource(sportsFavoritesTitle(card.participants)), tint = liveAccent)
            }
        }
    }
    LazyColumn(
        Modifier.fillMaxWidth(),
        state = detail.scroll,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = if (inline) 20.dp else 0.dp, bottom = 18.dp),
    ) {
        item {
            SportsIdentity(card)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(card.title, Modifier.weight(1f).semantics { heading() }.padding(top = 8.dp, bottom = 6.dp),
                    fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 27.sp, letterSpacing = (-.4).sp)
                if (!actionsByChannels) Actions()
            }
            if (!hideScores) card.scoreLine?.let { score ->
                Text(score, Modifier.padding(bottom = 6.dp), fontWeight = FontWeight.Bold,
                    fontSize = 19.sp, lineHeight = 24.sp)
            }
            if (card.time != card.status) Text(card.time, color = muted, fontSize = 14.sp)
            if (card.warnEarlyTune && card.feeds.isNotEmpty()) Text(stringResource(CommonR.string.sports_early),
                color = muted, fontSize = 14.sp)
            when {
                checking -> Row(Modifier.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(stringResource(CommonR.string.sports_checking), Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    })
                }
                card.bouts.isNotEmpty() -> Row(Modifier.fillMaxWidth().selectableGroup().padding(vertical = 8.dp)) {
                    for (bouts in listOf(false, true)) {
                        val active = lineup == bouts
                        Box(
                            Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                                .then(if (active) Modifier.background(liveAccent.copy(alpha = .13f)) else Modifier)
                                .selectable(active, role = Role.Tab) { detail.lineup = bouts }.heightIn(min = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(if (bouts) stringResource(CommonR.string.sports_lineup) else heading,
                                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                                color = if (active) liveAccent else muted)
                        }
                    }
                }
                card.feeds.isNotEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(heading, Modifier.weight(1f).semantics { heading() }.padding(top = 12.dp, bottom = 10.dp),
                        fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    if (actionsByChannels) Actions()
                }
            }
        }
        if (lineup) {
            items(card.bouts) { bout ->
                HorizontalDivider(color = liveRule)
                Text(bout, Modifier.padding(vertical = 14.dp), fontSize = 15.sp)
            }
        } else if (card.feeds.isEmpty()) {
            item { Text(card.count, Modifier.padding(vertical = 12.dp), color = muted) }
        } else {
            items(card.channelRows(detail.sort, detail.sections), key = { it.key }) { feed ->
                if (feed is SportsGroupRow) {
                    SportsGroupHeading(feed, detail.sections, enabled = !checking)
                    return@items
                }
                feed as SportsChoice
                val problem = feedProblem?.invoke(feed.channel)
                HorizontalDivider(color = liveRule)
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = !checking && problem == null, role = Role.Button) {
                        choose(feed)
                    }
                        .heightIn(min = 64.dp).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    sources[feed.channel.playlist]?.let { PhoneChannelLogo(feed.channel, it, Modifier.size(38.dp)) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        feed.segment?.let { Text(it, color = liveAccent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
                        Text(feed.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        // Keep the group on narrow screens. Only drop generic match reasons,
                        // never timing, segment or regional availability information.
                        BoxWithConstraints {
                            val full = feed.subtitle
                            val compact = feed.canOmitReason && measurer.measure(
                                full, subtitleStyle, maxLines = 1, constraints = constraints,
                            ).hasVisualOverflow
                            Text(if (compact) feed.source else full, color = muted, style = subtitleStyle)
                        }
                        if (problem != null) Text(stringResource(problem), color = muted,
                            fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (feed.fuzzy || problem == null) Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (feed.fuzzy) {
                            val match = stringResource(CommonR.string.sports_matching_approximate)
                            Text("≈", Modifier.clearAndSetSemantics { stateDescription = match },
                                color = muted, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                        }
                        if (problem == null) Icon(Icons.Rounded.PlayCircle, null, Modifier.size(26.dp), liveAccent)
                    }
                }
            }
        }
    }
}
