package org.siloserver.silo.tv.ui.screens.livetv

import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.text.SimpleDateFormat
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Date
import java.util.TimeZone
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrDestination
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrStatus
import org.siloserver.silo.tv.ui.components.TvDialogDefaults
import org.siloserver.silo.tv.ui.components.TvNavigationGlowRadius
import org.siloserver.silo.tv.ui.components.TvNavigationSurface
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog

@Composable
internal fun dvrIssueText(issue: DvrIssue): String {
    val message = when (issue) {
        DvrIssue.None -> return ""
        DvrIssue.NoSpace -> R.string.dvr_no_space
        DvrIssue.Storage -> R.string.dvr_storage_error
        DvrIssue.Drive -> R.string.dvr_reconnect
        DvrIssue.Unsupported -> R.string.dvr_unsupported
        DvrIssue.Interrupted -> R.string.dvr_interrupted
        DvrIssue.Network -> R.string.dvr_network
        DvrIssue.ProviderCheck -> R.string.dvr_provider_check
        DvrIssue.Login -> R.string.dvr_login
        DvrIssue.Channel -> R.string.dvr_channel_missing
        DvrIssue.Source -> R.string.dvr_source_missing
        DvrIssue.Authorization -> R.string.dvr_unauthorized
        DvrIssue.Alarm -> R.string.dvr_alarm_required
        DvrIssue.Conflict -> R.string.dvr_conflict
        DvrIssue.GuideChange -> R.string.dvr_guide_change
        DvrIssue.Timeout -> R.string.dvr_timeout
        DvrIssue.Late -> R.string.dvr_late
        DvrIssue.GuideStale -> R.string.dvr_stale
        DvrIssue.Invalid -> R.string.dvr_invalid
        DvrIssue.Delete -> R.string.dvr_delete_error
        DvrIssue.Busy -> R.string.dvr_busy
        DvrIssue.ReviewChanged -> R.string.dvr_review_changed
    }
    return stringResource(message)
}

@Composable
internal fun DvrStatus.label() = stringResource(when (this) {
    DvrStatus.Pending -> R.string.dvr_pending
    DvrStatus.Scheduled -> R.string.dvr_scheduled
    DvrStatus.Attention -> R.string.dvr_attention
    DvrStatus.Starting -> R.string.dvr_starting
    DvrStatus.Recording -> R.string.dvr_recording
    DvrStatus.Reconnecting -> R.string.dvr_reconnecting
    DvrStatus.Finishing -> R.string.dvr_finishing
    DvrStatus.Completed -> R.string.dvr_completed
    DvrStatus.Stopped -> R.string.dvr_stopped
    DvrStatus.Partial -> R.string.dvr_partial
    DvrStatus.Missed -> R.string.dvr_missed
    DvrStatus.Skipped -> R.string.dvr_skipped
})

@Composable
internal fun DvrDestination.label() = local?.label() ?: stringResource(if (usb) R.string.dvr_usb else R.string.dvr_internal)

@Composable
internal fun dvrBytes(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

@Composable
internal fun dvrDuration(ms: Long): String = when {
    ms < 60_000L -> stringResource(R.string.dvr_short)
    ms < 3_600_000L -> stringResource(R.string.live_tv_duration_minutes, ms / 60_000L)
    else -> stringResource(R.string.dvr_hours_minutes, ms / 3_600_000L, ms / 60_000L % 60)
}

internal fun dvrLocal(seconds: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDateTime =
    LocalDateTime.ofInstant(Instant.ofEpochSecond(seconds), zone)

@Composable
internal fun dvrTime(
    seconds: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    precise: Boolean = false,
    showZone: Boolean = false,
): String {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val use24 = DateFormat.is24HourFormat(context)
    val format = remember(context, locale, use24, zone, precise, showZone) {
        val clock = if (!precise && !showZone) DateFormat.getTimeFormat(context) else {
            val skeleton = (if (use24) "Hm" else "hm") + (if (precise) "s" else "") + (if (showZone) "z" else "")
            SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
        }
        clock.apply { timeZone = TimeZone.getTimeZone(zone.id) }
    }
    return format.format(Date(seconds * 1000))
}

@Composable
internal fun dvrDate(seconds: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val locale = LocalConfiguration.current.locales[0]
    val pattern = if (dvrLocal(seconds, zone).year == LocalDate.now(zone).year) "EEEMMMd" else "EEEMMMdy"
    val format = remember(locale, zone, pattern) {
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, pattern), locale).apply {
            timeZone = TimeZone.getTimeZone(zone.id)
        }
    }
    return format.format(Date(seconds * 1000))
}

@Composable
internal fun dvrWhen(seconds: Long, zone: ZoneId = ZoneId.systemDefault()) =
    stringResource(R.string.dvr_date_time, dvrDate(seconds, zone), dvrTime(seconds, zone))

@Composable
internal fun dvrWindow(
    start: Long,
    end: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    separateDates: Boolean = false,
): String {
    val from = Instant.ofEpochSecond(start).atZone(zone)
    val to = Instant.ofEpochSecond(end).atZone(zone)
    // A short capture can start and stop in the same minute. A fall-back
    // recording can end at what looks like an earlier clock time.
    val precise = end - start in 0L..59L
    val showZone = from.offset != to.offset
    val first = stringResource(R.string.dvr_date_time, dvrDate(start, zone), dvrTime(start, zone, precise, showZone))
    if (start == end) return first
    val stop = dvrTime(end, zone, precise, showZone)
    if (from.toLocalDate() == to.toLocalDate()) return stringResource(R.string.dvr_window, first, stop)
    val last = stringResource(R.string.dvr_date_time, dvrDate(end, zone), stop)
    return stringResource(if (separateDates) R.string.dvr_window_overnight else R.string.dvr_window, first, last)
}

@Composable
internal fun dvrDays(days: Set<Int>): String {
    val locale = LocalConfiguration.current.locales[0]
    return when (days.size) {
        0 -> stringResource(R.string.dvr_no_days)
        7 -> stringResource(R.string.dvr_daily)
        else -> days.sorted().joinToString(" · ") { DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, locale) }
    }
}

/** TV navigation paints the same focused and selected states as Live TV Search and both rails. */
@Composable
internal fun DvrRow(
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    detail: String? = null,
    selected: Boolean? = null,
    first: FocusRequester? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    TvNavigationSurface(
        selected = selected == true, focused = focused, onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = 44.dp)
            .then(if (first != null) Modifier.focusRequester(first) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                role = Role.Button
                if (selected != null) this.selected = selected
            },
    ) {
        val ink = LocalContentColor.current
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 9.dp).align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (icon != null) Icon(icon, null, Modifier.size(21.dp), tint = ink)
            Column(Modifier.weight(1f)) {
                Text(label, color = ink, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                if (!detail.isNullOrBlank()) Text(detail, color = ink, style = MaterialTheme.typography.bodySmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (selected == true) Icon(Icons.Filled.Check, null, Modifier.size(18.dp), tint = ink)
        }
    }
}

@Composable
internal fun DvrHint(text: String, maxLines: Int = 4) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun DvrNotice(text: String) {
    if (text.isBlank()) return
    Row(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Filled.Warning, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurface)
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun DvrPanel(
    title: String,
    caption: String,
    feedback: DvrOperation,
    busyMessage: Int = R.string.dvr_working,
    summary: @Composable ColumnScope.() -> Unit,
    actions: @Composable ColumnScope.(FocusRequester) -> Unit,
) {
    val first = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxSize().padding(horizontal = 44.dp, vertical = 26.dp),
        horizontalArrangement = Arrangement.spacedBy(30.dp)) {
        Column(Modifier.weight(1f).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(caption, color = colors.onSurfaceVariant, style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(title, color = colors.onBackground, style = MaterialTheme.typography.headlineLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (feedback.busy) DvrHint(stringResource(busyMessage))
            DvrNotice(dvrIssueText(feedback.issue))
            summary()
        }
        Column(
            Modifier.weight(1.12f).verticalScroll(rememberScrollState()).padding(TvNavigationGlowRadius),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) { actions(first) }
    }
    LaunchedEffect(first) { first.requestFocus() }
}

@Composable
internal fun DvrDialog(
    title: String,
    onBack: () -> Unit,
    body: @Composable ColumnScope.(FocusRequester) -> Unit,
) {
    TvNavigationDialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val first = remember { FocusRequester() }
        Box(Modifier.fillMaxSize().background(TvDialogDefaults.Scrim).padding(24.dp), contentAlignment = Alignment.Center) {
            Column(Modifier.width(480.dp).tvDialogSurface(stylePalette = LocalUiStyle.current.palette)
                .verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(title, Modifier.padding(bottom = 6.dp), color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                body(first)
            }
        }
        LaunchedEffect(first) { first.requestFocus() }
    }
}

@Composable
internal fun DvrConfirm(label: String, message: String, onDismiss: () -> Unit, approve: () -> Unit) {
    DvrDialog(label, onDismiss) { first ->
        DvrHint(message, maxLines = 8)
        DvrRow(stringResource(R.string.dvr_cancel), first = first, onClick = onDismiss)
        DvrRow(label, onClick = approve)
    }
}
