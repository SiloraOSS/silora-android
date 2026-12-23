package org.siloserver.silo.android.ui.screens.livetv

import android.content.res.Configuration
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.theme.SiloGroupedCell
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.livetv.displayName
import org.siloserver.silo.common.livetv.sportsDescription
import org.siloserver.silo.common.livetv.sportsDisplayText
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.common.R as CommonR

// Only these values can follow a tune across Activity destruction. A row's
// index can change as older programs leave Live and new recordings arrive.
internal data class PhoneScheduleAnchor(val start: Long, val offset: Int)
internal data class PhoneSchedulePosition(
    val catchUp: Boolean,
    val live: PhoneScheduleAnchor?,
    val history: PhoneScheduleAnchor?,
)

internal class PhoneScheduleList(initial: PhoneScheduleAnchor?) {
    val list = LazyListState()
    private var pending by mutableStateOf(initial)
    private var requested: PhoneScheduleAnchor? = null
    val restoring get() = pending != null

    fun position(): PhoneScheduleAnchor? {
        pending?.let { return it }
        val index = list.firstVisibleItemIndex
        val offset = list.firstVisibleItemScrollOffset
        if (index == 0 && offset == 0) return null
        val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
        // A second recreation can arrive before the requested row is measured.
        return (row?.key as? Long)?.let { PhoneScheduleAnchor(it, offset) } ?: requested
    }

    fun restore(rows: List<GuideProgram>, scrolled: Boolean) {
        val anchor = pending ?: return
        if (scrolled) {
            pending = null
            return
        }
        // XMLTV and the provider's recording flags arrive independently. Stay at
        // the top if the program expired, or wait for it in a later batch.
        val index = rows.indexOfFirst { it.start == anchor.start }
        if (index < 0) return
        pending = null
        requested = anchor
        list.requestScrollToItem(index, anchor.offset)
    }

    fun reset() {
        pending = null
        requested = null
        list.requestScrollToItem(0)
    }
}

/** Owned by the channel screen, outside the portrait, landscape and full-screen branches. */
internal class PhoneScheduleState(initialRecording: GuideProgram?, restored: PhoneSchedulePosition?) {
    val live = PhoneScheduleList(restored?.live)
    val history = PhoneScheduleList(restored?.history)
    var catchUp by mutableStateOf(
        restored?.catchUp ?: (initialRecording != null && initialRecording.end <= clockSeconds()),
    )
    var details by mutableStateOf<GuideProgram?>(null)

    fun position() = PhoneSchedulePosition(catchUp, live.position(), history.position())
}

@Composable
internal fun PhoneChannelSchedule(
    channel: LiveChannel,
    programs: List<GuideProgram>,
    days: Int,
    now: Long,
    state: PhoneScheduleState,
    playingStart: Long?,
    onReplay: (GuideProgram) -> Unit,
    modifier: Modifier = Modifier,
    hideScores: Boolean = false,
) {
    val catchUp = state.catchUp
    val tab = if (catchUp) state.history else state.live
    val layout = LocalConfiguration.current
    val landscape = layout.orientation == Configuration.ORIENTATION_LANDSCAPE
    val scale = LocalDensity.current.fontScale
    val zone = ZoneId.systemDefault()
    val today = scheduleDay(now, zone)
    // The shared guide already orders and normalizes the programs. Keep its verified archive
    // metadata intact, including when the visible title came from a different XMLTV source.
    val ordered = remember(programs) {
        programs.filter { it.start > 0 && it.end > it.start && it.end <= Long.MAX_VALUE / 1000 }
    }
    val rows = remember(ordered, catchUp, days, now, playingStart) {
        if (catchUp) {
            // A growing recording may finish before the guide refreshes its archive flag.
            // Keep the active recording visible as Playing without offering a new tune.
            ordered.asReversed().filter {
                it.end <= now && (it.start == playingStart || it.canOpenArchive(days, now))
            }
        } else ordered.dropWhile { it.end <= now }
    }

    if (tab.restoring) {
        // A new recording above a keyed row can change its index without a scroll.
        val scrolled = tab.list.isScrollInProgress
        LaunchedEffect(tab, rows, scrolled) { tab.restore(rows, scrolled) }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val narrow = maxWidth < 300.dp || scale > 1.25f
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(top = if (landscape) 0.dp else 12.dp, bottom = 5.dp)
                    .background(SiloGroupedCell, CircleShape).selectableGroup(),
            ) {
                val backToNow = !catchUp && state.live.list.canScrollBackward
                ScheduleTab(
                    label = stringResource(if (backToNow) R.string.phone_live_schedule_back_now else R.string.phone_live_schedule_live),
                    icon = Icons.Rounded.WifiTethering,
                    selected = !catchUp,
                    narrow = narrow,
                ) {
                    state.catchUp = false
                    state.live.reset()
                }
                ScheduleTab(
                    label = stringResource(R.string.phone_live_schedule_catch_up),
                    icon = Icons.Rounded.History,
                    selected = catchUp,
                    narrow = narrow,
                ) {
                    if (catchUp) state.history.reset()
                    state.catchUp = true
                }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), state = tab.list) {
                if (rows.isEmpty()) item {
                    val empty = when {
                        !catchUp -> R.string.phone_live_schedule_missing
                        days <= 0 -> R.string.phone_live_schedule_no_catch_up
                        else -> R.string.phone_live_schedule_no_recordings
                    }
                    Text(
                        stringResource(empty), Modifier.fillMaxWidth().padding(vertical = 20.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    )
                }
                itemsIndexed(rows, key = { _, program -> program.start }) { index, program ->
                    val day = scheduleDay(program.start, zone)
                    val firstOnDay = index == 0 || day != scheduleDay(rows[index - 1].start, zone)
                    if (firstOnDay && (catchUp || day != today || index > 0)) {
                        val date = when (day) {
                            today -> stringResource(CommonR.string.calendar_today)
                            today.minusDays(1) -> stringResource(R.string.phone_live_schedule_yesterday)
                            today.plusDays(1) -> stringResource(CommonR.string.calendar_tomorrow)
                            else -> dayLabel(program.start)
                        }
                        Text(
                            date, Modifier.padding(top = 12.dp).semantics { heading() },
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    val current = !catchUp && now in program.start until program.end
                    val playing = catchUp && program.start == playingStart
                    val replay = catchUp && !playing && program.canOpenArchive(days, now)
                    ScheduleRow(program, narrow, current, playing, replay, hideScores) {
                        if (replay) onReplay(program) else state.details = program
                    }
                    HorizontalDivider(color = liveRule)
                }
            }
        }
    }
    state.details?.let { program ->
        ScheduleDetails(channel, program, hideScores = hideScores) { state.details = null }
    }
}

@Composable
private fun RowScope.ScheduleTab(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    narrow: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalUiStyle.current.palette
    val ink = if (selected) palette?.onFocusedSurface ?: MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurfaceVariant
    val fill = if (selected) palette?.focusedSurface ?: ink.copy(alpha = .15f) else Color.Transparent
    Row(
        Modifier.weight(1f).clip(CircleShape).selectable(selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = 48.dp).padding(4.dp).background(fill, CircleShape).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (!narrow) Icon(icon, null, Modifier.size(17.dp), tint = ink)
        Text(
            label, color = ink, fontSize = 15.sp, lineHeight = 18.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ScheduleRow(
    program: GuideProgram,
    narrow: Boolean,
    current: Boolean,
    playing: Boolean,
    replay: Boolean,
    hideScores: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val selected = current || playing
    val time = clockLabel(program.start)
    val length = durationLabel(program)
    val action = stringResource(if (replay) R.string.phone_live_schedule_replay else R.string.phone_live_schedule_details)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 67.dp).clickable(role = Role.Button, onClickLabel = action, onClick = onClick)
            .padding(vertical = 11.dp, horizontal = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!narrow) {
            Column(Modifier.width(65.dp * LocalDensity.current.fontScale)) {
                Text(time, color = if (selected) liveAccent else colors.onSurfaceVariant,
                    fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
                Text(length, color = colors.onSurfaceVariant, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
        Column(Modifier.weight(1f)) {
            if (narrow) {
                Text(stringResource(R.string.phone_live_schedule_airtime, time, length),
                    color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 17.sp)
            }
            Text(
                programTitle(program, hideScores), color = if (selected) liveAccent else colors.onSurface,
                fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, letterSpacing = (-.15).sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            val tag = stringResource(if (playing) R.string.phone_live_schedule_playing else R.string.phone_live_schedule_now)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Rounded.GraphicEq, tag.takeIf { narrow }, Modifier.size(17.dp), tint = liveAccent)
                if (!narrow) Text(tag, color = liveAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        } else {
            Icon(
                if (replay) Icons.Rounded.PlayArrow else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun ScheduleDetails(
    channel: LiveChannel,
    program: GuideProgram,
    actions: (@Composable () -> Unit)? = null,
    hideScores: Boolean = false,
    onClose: () -> Unit,
) {
    val title = programTitle(program, hideScores)
    val channelName = channel.displayName.sportsDisplayText(hideScores, stringResource(CommonR.string.sports_channel_fallback))
    val timing = stringResource(
        R.string.phone_live_schedule_details_time,
        dayLabel(program.start), clockLabel(program.start), clockLabel(program.end), durationLabel(program),
    )
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = SiloGroupedCell,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleLarge)
                if (channelName.isNotBlank() && channelName != title) Text(channelName, color = liveAccent)
                Text(timing)
                val description = program.description.trim().sportsDescription(hideScores)
                if (description.isNotEmpty() && !description.equals(title, ignoreCase = true)) Text(description)
            }
        },
        confirmButton = {
            if (actions == null) TextButton(onClick = onClose) { Text(stringResource(R.string.phone_live_schedule_close)) }
            else actions()
        },
        dismissButton = if (actions == null) null else {
            { TextButton(onClick = onClose) { Text(stringResource(R.string.phone_live_schedule_close)) } }
        },
    )
}

private fun scheduleDay(seconds: Long, zone: ZoneId) = Instant.ofEpochSecond(seconds).atZone(zone).toLocalDate()

@Composable
internal fun dayLabel(seconds: Long) = DateUtils.formatDateTime(
    LocalContext.current, seconds * 1000L, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH,
)

@Composable
internal fun clockLabel(seconds: Long) =
    DateUtils.formatDateTime(LocalContext.current, seconds * 1000L, DateUtils.FORMAT_SHOW_TIME)

@Composable
private fun durationLabel(program: GuideProgram): String {
    val length = program.end - program.start
    return if (length < 59) stringResource(R.string.phone_live_schedule_seconds, length)
    else stringResource(R.string.phone_live_schedule_minutes, (length + 30) / 60)
}

@Composable
internal fun programTitle(program: GuideProgram, hideScores: Boolean = false): String =
    program.title.trim().sportsDisplayText(hideScores).ifBlank { stringResource(R.string.phone_live_schedule_untitled) }
