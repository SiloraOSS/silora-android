package org.siloserver.silo.tv.ui.screens.livetv

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrChannel
import org.siloserver.silo.tv.dvr.DvrProgram

/** Match the scheduler: no silent adjustment across a missing wall time, first offset on a fold. */
internal fun LocalDateTime.dvrInstant(zone: ZoneId): Long? =
    zone.rules.getValidOffsets(this).firstOrNull()?.let(::toEpochSecond)

internal fun dvrManualProgram(channel: DvrChannel, now: Long, zone: ZoneId): DvrProgram {
    val from = dvrLocal(now, zone).withMinute(0).withSecond(0).plusHours(1).atZone(zone)
    val end = from.toLocalDateTime().plusHours(1).atZone(zone)
    return DvrProgram(channel, from.toEpochSecond(), end.toEpochSecond(), channel.name, guide = false)
}

private fun Modifier.stepWithRemote(change: (Long) -> Unit) = onPreviewKeyEvent { event ->
    val step = when (event.key) {
        Key.DirectionLeft -> -1L
        Key.DirectionRight -> 1L
        else -> return@onPreviewKeyEvent false
    }
    if (event.type == KeyEventType.KeyDown) change(step)
    true
}

@Composable
internal fun DvrTimePicker(
    title: String,
    initial: LocalDateTime,
    zone: ZoneId,
    onDismiss: () -> Unit,
    timeOnly: Boolean = false,
    onPick: (LocalDateTime) -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val use24 = DateFormat.is24HourFormat(LocalContext.current)
    val day = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale) }
    val hours = remember(locale, use24) { DateTimeFormatter.ofPattern(if (use24) "HH" else "h a", locale) }
    val minutes = remember(locale) { DateTimeFormatter.ofPattern("mm", locale) }
    var value by remember { mutableStateOf(initial.withSecond(0).withNano(0)) }
    val offsets = zone.rules.getValidOffsets(value)
    DvrDialog(title, onDismiss) { first ->
        DvrHint(stringResource(R.string.dvr_adjust))
        if (!timeOnly) {
            DvrRow(stringResource(R.string.dvr_date), Modifier.stepWithRemote { value = value.plusDays(it) },
                first = first, detail = value.format(day)) { value = value.plusDays(1) }
        }
        DvrRow(stringResource(R.string.dvr_hour), Modifier.stepWithRemote { value = value.plusHours(it) },
            detail = value.format(hours), first = first.takeIf { timeOnly }) { value = value.plusHours(1) }
        DvrRow(stringResource(R.string.dvr_minute), Modifier.stepWithRemote { value = value.plusMinutes(it) },
            detail = value.format(minutes)) { value = value.plusMinutes(1) }
        when {
            !timeOnly && offsets.isEmpty() -> DvrNotice(stringResource(R.string.dvr_invalid_clock))
            else -> {
                if (!timeOnly && offsets.size > 1) DvrNotice(stringResource(R.string.dvr_repeated_clock))
                DvrRow(stringResource(R.string.dvr_select),
                    detail = if (timeOnly) null else dvrWhen(value.toEpochSecond(offsets.first()), zone)) { onPick(value) }
            }
        }
        DvrRow(stringResource(R.string.dvr_cancel), onClick = onDismiss)
    }
}

@Composable
internal fun DvrWeekdays(initial: Set<Int>, onDismiss: () -> Unit, onPick: (Set<Int>) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    var chosen by remember { mutableStateOf(initial) }
    DvrDialog(stringResource(R.string.dvr_selected_days), onDismiss) { first ->
        for (day in DayOfWeek.entries) {
            val selected = day.value in chosen
            DvrRow(day.getDisplayName(TextStyle.FULL, locale), selected = selected, first = first.takeIf { day.value == 1 }) {
                chosen = if (selected) chosen - day.value else chosen + day.value
            }
        }
        if (chosen.isEmpty()) DvrNotice(stringResource(R.string.dvr_no_days))
        else DvrRow(stringResource(R.string.dvr_save)) { onPick(chosen) }
    }
}
