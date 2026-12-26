package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
        DvrReviewPanel(controls, operation, settings, airing = candidate, onTrim = trim,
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
            DvrHint(stringResource(R.string.dvr_start_at, dvrWhen(now)))
            DvrHint(destination.label())
            DvrHint(stringResource(R.string.dvr_now_hint))
            if (expired || candidate != null || page.program != null && current == null) {
                DvrNotice(stringResource(R.string.dvr_clock_expired))
            }
        }) { first ->
            if (reliable != null) {
                DvrRow(stringResource(R.string.dvr_until, dvrTime(reliable.end)), icon = Icons.Filled.Schedule,
                    first = first, detail = stringResource(R.string.dvr_end_at, dvrWhen(reliable.end + extra))) {
                    select(reliable.end + extra, untilEnd = true)
                }
            }
            DvrRow(stringResource(R.string.live_tv_duration_minutes, 30), first = first.takeIf { reliable == null },
                detail = dvrWhen(now + 1800)) { select(clockSeconds() + 1800) }
            DvrRow(stringResource(R.string.dvr_one_hour), detail = dvrWhen(now + 3600)) { select(clockSeconds() + 3600) }
            DvrRow(stringResource(R.string.dvr_three_hours), detail = dvrWhen(now + 10800)) { select(clockSeconds() + 10800) }
            DvrRow(stringResource(R.string.dvr_custom_end)) { custom = true }
            DvrRow(stringResource(R.string.dvr_cancel), onClick = onCancel)
        }
    }
    if (custom) {
        val zone = ZoneId.systemDefault()
        DvrTimePicker(stringResource(R.string.dvr_custom_end), dvrLocal(now + 3600, zone), zone,
            onDismiss = { custom = false }) {
            custom = false
            it.dvrInstant(zone)?.let { end -> select(end) }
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
    }) { first ->
        for (minutes in listOf(15, 30, 60)) {
            val until = airing.end + minutes * 60L
            DvrRow(pluralStringResource(R.plurals.dvr_extend_minutes, minutes, minutes), first = first.takeIf { minutes == 15 },
                detail = dvrWhen(until)) { selected = until }
        }
        DvrRow(stringResource(R.string.dvr_custom_end)) { custom = true }
        DvrRow(stringResource(R.string.dvr_cancel), onClick = onBack)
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
