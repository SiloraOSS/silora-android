package org.siloserver.silo.android.ui.screens.livetv

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.theme.SiloGroupedCell
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.LocalAffiliates
import org.siloserver.silo.common.livetv.SportsFavorite
import org.siloserver.silo.common.livetv.SportsGuideState
import org.siloserver.silo.common.livetv.SportsMatching

@Composable
internal fun SportsFavoritesFilter(active: Boolean, toggle: () -> Unit) {
    val ink = if (active) liveAccent else MaterialTheme.colorScheme.onSurface
    Box(
        Modifier.clip(CircleShape).toggleable(active, role = Role.Checkbox) { toggle() }.heightIn(min = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.background(if (active) MaterialTheme.colorScheme.primaryContainer else SiloGroupedCell, CircleShape)
                .padding(horizontal = 13.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (active) Icons.Rounded.Star else Icons.Rounded.StarBorder, null, Modifier.size(17.dp), ink)
            Text(stringResource(R.string.sports_mobile_favorites), color = ink,
                fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
internal fun SportsOptionsMenu(guide: SportsGuideState, onRefresh: () -> Unit, manageFavorites: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var affiliates by remember { mutableStateOf(false) }
    var matching by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.sports_mobile_options))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val locked = guide.scoresProtected
            val hidden = guide.hideScores || locked
            DropdownMenuItem(
                text = {
                    Column {
                        Text(stringResource(R.string.sports_mobile_hide_scores))
                        if (locked) Text(stringResource(R.string.sports_mobile_delayed),
                            fontSize = 13.sp, lineHeight = 17.sp)
                    }
                },
                modifier = Modifier.semantics {
                    role = Role.Switch
                    toggleableState = ToggleableState(hidden)
                },
                trailingIcon = { Switch(checked = hidden, onCheckedChange = null, enabled = !locked) },
                enabled = !locked,
                onClick = { guide.toggleScores() },
            )
            DropdownMenuItem(
                text = {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(stringResource(CommonR.string.sports_show_game_clock))
                        Text(stringResource(guide.gameClockHint), fontSize = 13.sp, lineHeight = 17.sp)
                    }
                },
                modifier = Modifier.semantics {
                    role = Role.Switch
                    toggleableState = ToggleableState(guide.showGameClock)
                },
                trailingIcon = { Switch(checked = guide.showGameClock, onCheckedChange = null, enabled = !hidden) },
                enabled = !hidden,
                onClick = guide::toggleGameClock,
            )
            SportsPreferenceItem(CommonR.string.sports_affiliates, guide.localAffiliates.label) {
                open = false
                affiliates = true
            }
            SportsPreferenceItem(CommonR.string.sports_channel_matching, guide.channelMatching.label) {
                open = false
                matching = true
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.sports_mobile_manage)) },
                leadingIcon = { Icon(Icons.Rounded.Star, null, tint = liveAccent) },
                onClick = { open = false; manageFavorites() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(CommonR.string.sports_refresh)) },
                leadingIcon = { Icon(Icons.Rounded.Refresh, null) },
                onClick = { open = false; onRefresh() },
            )
        }
    }
    if (affiliates) {
        SportsPreferencePicker(
            CommonR.string.sports_affiliates, LocalAffiliates.entries, guide.localAffiliates,
            label = { it.label }, close = { affiliates = false }, choose = guide::setLocalAffiliates,
        )
    }
    if (matching) {
        SportsPreferencePicker(
            CommonR.string.sports_channel_matching, SportsMatching.entries, guide.channelMatching,
            label = { it.label }, description = { it.description }, hint = CommonR.string.sports_matching_hint,
            close = { matching = false }, choose = guide::setChannelMatching,
        )
    }
}

@Composable
private fun SportsPreferenceItem(@StringRes title: Int, @StringRes value: Int, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Column {
                Text(stringResource(title))
                Text(stringResource(value), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        trailingIcon = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
        onClick = onClick,
    )
}

@Composable
private fun <T> SportsPreferencePicker(
    @StringRes title: Int,
    modes: List<T>,
    current: T,
    label: (T) -> Int,
    description: ((T) -> Int)? = null,
    @StringRes hint: Int? = null,
    close: () -> Unit,
    choose: (T) -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(title), fontSize = 20.sp, fontWeight = FontWeight.Bold) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().selectableGroup()) {
                if (hint != null) item {
                    Text(stringResource(hint), Modifier.padding(bottom = 8.dp), color = muted)
                }
                items(modes) { mode ->
                    val active = mode == current
                    Row(
                        Modifier.fillMaxWidth().selectable(active, role = Role.RadioButton) {
                            choose(mode)
                            close()
                        }.heightIn(min = 52.dp).padding(vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = active, onClick = null)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(label(mode)), fontSize = 16.sp)
                            if (description != null) Text(stringResource(description(mode)), color = muted,
                                fontSize = 13.sp, lineHeight = 17.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = close) { Text(stringResource(CommonR.string.common_cancel), color = liveAccent) }
        },
    )
}

@StringRes
internal fun sportsFavoritesTitle(people: List<SportsFavorite>) = when {
    people.isEmpty() -> R.string.sports_mobile_manage
    people.all { it.fighter } -> R.string.sports_mobile_fighters
    people.none { it.fighter } -> R.string.sports_mobile_teams
    else -> R.string.sports_mobile_manage
}

@Composable
internal fun SportsFavoritePicker(guide: SportsGuideState, choices: List<SportsFavorite>, close: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(sportsFavoritesTitle(choices)), fontSize = 20.sp, fontWeight = FontWeight.Bold) },
        text = {
            if (choices.isEmpty()) {
                Text(stringResource(R.string.sports_mobile_add_hint), color = muted)
            } else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                items(choices, key = { it.key }) { person ->
                    val active = guide.isFavorite(person)
                    Row(
                        Modifier.fillMaxWidth().toggleable(active, role = Role.Checkbox) { guide.toggleFavorite(person) }
                            .heightIn(min = 56.dp).padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(13.dp),
                    ) {
                        Icon(if (active) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            null, Modifier.size(23.dp), if (active) liveAccent else muted)
                        Column(Modifier.weight(1f)) {
                            Text(person.name, color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp,
                                fontWeight = FontWeight.Medium)
                            if (person.category.isNotBlank()) Text(person.category,
                                fontSize = 13.sp, lineHeight = 17.sp, color = muted)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = close) { Text(stringResource(CommonR.string.common_done), color = liveAccent) }
        },
    )
}
