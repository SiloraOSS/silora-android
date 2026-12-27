package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.time.ZoneId
import kotlinx.coroutines.delay
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrAiring
import org.siloserver.silo.tv.dvr.DvrControls
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrPadding
import org.siloserver.silo.tv.dvr.DvrPage
import org.siloserver.silo.tv.dvr.DvrProgram
import org.siloserver.silo.tv.dvr.DvrSettings
import org.siloserver.silo.tv.dvr.sameSlot

private enum class StopChoice(val minutes: Int = 0) {
    Program, HalfHour(30), Hour(60), ThreeHours(180), Custom,
}

@Composable
internal fun DvrRecordNow(
    controls: DvrControls,
    page: DvrPage.Record,
    settings: DvrSettings,
    operation: DvrOperation,
    onSaved: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val channel = page.channel
    val now by produceState(clockSeconds()) {
        while (true) {
            delay(1_000)
            value = clockSeconds()
        }
    }
    val destination = requireNotNull(settings.destination)
    val current = page.program?.takeIf { it.start <= now && now < it.end && it.channel.same(channel) }
    val reliable = current?.takeIf { it.end - it.start in 1..18_000 }
    val extra = settings.padding.late * 60L
    var draft by remember { mutableStateOf<DvrAiring?>(null) }
    var followsEnd by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf(false) }
    var expired by remember { mutableStateOf(false) }
    var choice by remember(reliable) {
        mutableStateOf(if (reliable == null) StopChoice.HalfHour else StopChoice.Program)
    }
    var customEnd by remember { mutableLongStateOf(now + 3600) }
    fun endAt(start: Long) = when (choice) {
        StopChoice.Program -> (reliable?.end ?: start) + extra
        StopChoice.Custom -> customEnd
        else -> start + choice.minutes * 60L
    }

    fun choose(preset: StopChoice) {
        choice = preset
        val start = clockSeconds()
        expired = endAt(start) <= start
        draft = null
    }

    fun select(end: Long, untilEnd: Boolean = false) {
        val start = clockSeconds()
        if (end <= start || current != null && current.end <= start) {
            expired = true
            return
        }
        operation.issue = DvrIssue.None
        val program = current ?: DvrProgram(channel, start, end, channel.name, guide = false)
        followsEnd = untilEnd
        draft = DvrAiring(program, destination, start, start = start, end = end, immediate = true,
            padding = DvrPadding())
    }

    val candidate = draft?.let {
        if (followsEnd) it.copy(destination = destination, end = it.program.end + extra,
            padding = DvrPadding(late = settings.padding.late))
        else it.copy(destination = destination)
    }
    if (candidate != null && candidate.end > now && candidate.program.end > now) {
        val trim: (() -> Unit)? = if (candidate.padding?.late == 0) null else {
            {
                followsEnd = false
                draft = candidate.copy(end = candidate.program.end, padding = DvrPadding())
            }
        }
        DvrReviewPanel(controls, operation, settings, airing = candidate, liveStart = now, onTrim = trim,
            onCancel = { draft = null }, onConfirm = { allowSwitch, token ->
                val start = clockSeconds()
                if (candidate.end <= start || candidate.program.end <= start) {
                    draft = null
                    expired = true
                } else {
                    operation.run(onSuccess = {
                        // A previously scheduled occurrence may already own this airing.
                        val found = controls.library.value.airings.firstOrNull {
                            (it.pending || it.active) && it.program.sameSlot(candidate.program)
                        }
                        onSaved(found?.id ?: candidate.id)
                    }) { controls.save(candidate.copy(allowSwitch = allowSwitch, start = start), token) }
                }
            })
        return
    }

    key(reliable != null) {
        DvrPanel(current?.title ?: channel.name, stringResource(R.string.dvr_record_now), operation, summary = {
            DvrHint(stringResource(R.string.dvr_source, channel.name, channel.source))
            DvrHint(dvrWindow(now, endAt(now), separateDates = true))
            DvrHint(stringResource(R.string.dvr_saving_to, destination.label()))
            DvrHint(stringResource(R.string.dvr_now_hint))
            if (expired || candidate != null || page.program != null && current == null) {
                DvrNotice(stringResource(R.string.dvr_clock_expired))
            }
        }, footer = { first ->
            DvrSaveCancel(onCancel, first, stringResource(R.string.dvr_review_hint)) {
                select(endAt(clockSeconds()), untilEnd = choice == StopChoice.Program)
            }
        }) {
            // Record now always captures the live edge. Future starts use Add schedule.
            Text(stringResource(R.string.dvr_start_at, dvrTime(now)), Modifier.padding(horizontal = 20.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            DvrRow(stringResource(R.string.dvr_end), icon = Icons.Filled.Schedule, opens = true,
                detail = dvrWhen(endAt(now)), selected = choice == StopChoice.Custom,
                help = stringResource(R.string.dvr_end_hint)) { custom = true }
            DvrDivider()
            if (reliable != null) {
                DvrRow(stringResource(R.string.dvr_until, dvrTime(reliable.end)), selected = choice == StopChoice.Program,
                    help = stringResource(R.string.dvr_end_at, dvrWhen(reliable.end + extra))) { choose(StopChoice.Program) }
            }
            for (preset in listOf(StopChoice.HalfHour, StopChoice.Hour, StopChoice.ThreeHours)) {
                val label = when (preset) {
                    StopChoice.Hour -> stringResource(R.string.dvr_one_hour)
                    StopChoice.ThreeHours -> stringResource(R.string.dvr_three_hours)
                    else -> stringResource(R.string.live_tv_duration_minutes, preset.minutes)
                }
                DvrRow(label, inline = true, detail = dvrTime(now + preset.minutes * 60L), selected = choice == preset) {
                    choose(preset)
                }
            }
        }
    }
    if (custom) {
        val zone = ZoneId.systemDefault()
        DvrTimePicker(stringResource(R.string.dvr_custom_end), dvrLocal(endAt(now), zone), zone,
            onDismiss = { custom = false }) {
            custom = false
            customEnd = requireNotNull(it.dvrInstant(zone))
            choose(StopChoice.Custom)
        }
    }
}

@Composable
internal fun DvrExtend(controls: DvrControls, airing: DvrAiring, operation: DvrOperation, onBack: () -> Unit) {
    var custom by remember(airing.end) { mutableStateOf(false) }
    var selected by remember(airing.end) { mutableStateOf<Long?>(null) }
    var invalid by remember(airing.end) { mutableStateOf(false) }
    val end = selected
    if (end != null) {
        val current by controls.library.collectAsStateWithLifecycle()
        DvrReviewPanel(controls, operation, current.settings, airing = airing.copy(end = end),
            onCancel = { selected = null }, onConfirm = { _, token ->
                operation.run(onSuccess = onBack) { controls.extend(airing.id, end, token) }
            })
        return
    }
    DvrPanel(airing.program.title, stringResource(R.string.dvr_extend), operation, summary = {
        DvrHint(stringResource(R.string.dvr_end_at, dvrWhen(airing.end)))
        if (invalid) DvrNotice(stringResource(R.string.dvr_end_later))
    }, footer = { DvrSaveCancel(onBack) }) { first ->
        for (minutes in listOf(15, 30, 60)) {
            val until = airing.end + minutes * 60L
            DvrRow(pluralStringResource(R.plurals.dvr_extend_minutes, minutes, minutes), first = first.takeIf { minutes == 15 },
                detail = dvrWhen(until)) { selected = until }
        }
        DvrRow(stringResource(R.string.dvr_custom_end), opens = true, help = stringResource(R.string.dvr_end_hint)) { custom = true }
    }
    if (custom) {
        val zone = ZoneId.systemDefault()
        DvrTimePicker(stringResource(R.string.dvr_new_end), dvrLocal(airing.end + 1800, zone), zone,
            onDismiss = { custom = false }) { picked ->
            custom = false
            selected = picked.dvrInstant(zone)?.takeIf { it > airing.end }
            invalid = selected == null
        }
    }
}
