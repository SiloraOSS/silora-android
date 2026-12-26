package org.siloserver.silo.tv.ui.screens.livetv

import android.content.ActivityNotFoundException
import androidx.core.net.toUri
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrAiring
import org.siloserver.silo.tv.dvr.DvrCheckedMedia
import org.siloserver.silo.tv.dvr.DvrControls
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrLibrary
import org.siloserver.silo.tv.dvr.DvrRecording
import org.siloserver.silo.tv.dvr.DvrRule
import org.siloserver.silo.tv.dvr.DvrStatus
import org.siloserver.silo.tv.dvr.hasStarted
import org.siloserver.silo.tv.ui.components.TvNavigationGlowRadius
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog

private enum class Confirm { Stop, Delete, Skip, StopRecovery }

@Composable
internal fun DvrDetails(
    controls: DvrControls,
    library: DvrLibrary,
    airing: DvrAiring,
    operation: DvrOperation,
    playbackShowing: Boolean,
    onPlay: (DvrPlayTarget, Long) -> Unit,
    onExtend: () -> Unit,
    onEdit: () -> Unit,
    onRule: (String) -> Unit,
    onSetup: () -> Unit,
    onBack: () -> Unit,
) {
    val id = airing.id
    val stored = library.recordings[id]
    val program = airing.program
    val recovering = airing.pending && library.hasStarted(airing)
    var confirm by remember(airing.revision, airing.pending, airing.active, recovering) { mutableStateOf<Confirm?>(null) }
    var gaps by remember { mutableStateOf(false) }
    var showOverlaps by remember { mutableStateOf(false) }
    val overlaps = library.overlapsFor(airing, controls::overlap).sortedBy { it.start }.toList()
    var attempt by remember { mutableIntStateOf(0) }
    val playable = stored?.playable == true
    val checkDrive = (airing.finished || recovering) && airing.destination.usb
    val inspect = playable || checkDrive || airing.finished && stored != null
    // A delete may have removed some files before it failed. Never reuse
    // the previous successful playback check for the remaining files.
    val deletion = if (airing.deletionPending) operation.rejected else null
    var checked by remember(id, inspect, playable, airing.finished, attempt, playbackShowing, deletion) {
        mutableStateOf<DvrCheckedMedia?>(null)
    }
    var restorePlaybackFocus by remember(id) { mutableStateOf(false) }
    val validation = checked?.issue
    val damaged = checked?.damaged == true
    val readable = checked?.recording
    val media = if (airing.active) stored else readable ?: stored
    val canPlay = readable?.playable == true && (validation == DvrIssue.None || damaged)
    // A reachable but full volume still allows an empty failure to be dismissed.
    val fullAndEmpty = validation == DvrIssue.NoSpace && stored?.hasParts != true
    val disconnected = checkDrive && validation != DvrIssue.None && !fullAndEmpty && !damaged
    val hasFiles = stored?.hasParts == true || stored?.summary?.partCount == -1 || airing.deletionPending
    var alarm by remember { mutableStateOf(controls.alarmAccess) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        alarm = controls.alarmAccess
        if (airing.destination.usb) attempt++
    }
    LaunchedEffect(id, inspect, playable, airing.finished, attempt, playbackShowing, deletion) {
        if (playbackShowing) restorePlaybackFocus = true
        else if (inspect) checked = controls.inspect(id)
    }
    val broken = validation?.takeIf { it != DvrIssue.None && !fullAndEmpty }
    key(airing.pending, airing.active, recovering, canPlay, broken, alarm, disconnected, airing.deletionPending) {
        val status = if (damaged && canPlay) DvrStatus.Partial else airing.status
        DvrPanel(program.title, status.label(), operation, summary = {
            DvrHint(stringResource(R.string.dvr_source, program.channel.name, program.channel.source))
            DvrNotice(when {
                damaged && airing.issue in setOf(DvrIssue.Drive, DvrIssue.Storage, DvrIssue.Invalid) -> ""
                airing.issue == DvrIssue.Drive && validation == DvrIssue.None && airing.finished ->
                    stringResource(R.string.dvr_drive_unavailable_during_capture)
                airing.issue == DvrIssue.Late && airing.status == DvrStatus.Missed ->
                    stringResource(R.string.dvr_window_expired)
                airing.issue == DvrIssue.Conflict && airing.finished ->
                    stringResource(R.string.dvr_connection_unavailable)
                else -> dvrIssueText(airing.issue)
            })
            if (damaged) {
                DvrNotice(stringResource(if (canPlay) R.string.dvr_damaged_partial else R.string.dvr_damaged))
            } else if (broken != null && broken != airing.issue) DvrNotice(dvrIssueText(broken))
            if (recovering) DvrHint(stringResource(R.string.dvr_interrupted_timer))
            DvrRecordingInfo(airing, media)
            if (inspect && validation == null) DvrHint(stringResource(R.string.dvr_check_media))
            if (airing.active && !playable) DvrHint(stringResource(R.string.dvr_wait_media))
            if (airing.finished && !playable && !disconnected && !damaged && (!inspect || validation != null))
                DvrHint(stringResource(R.string.dvr_no_media))
            if (program.description.isNotBlank()) DvrHint(program.description)
        }) { first ->
            // The writer can finalize and replace the action list under the player.
            // Wait for both the dialog window and the fresh media check before
            // reclaiming focus. The previous row index may now point at Delete.
            if (restorePlaybackFocus && !playbackShowing && validation != null) {
                val windowFocused = LocalWindowInfo.current.isWindowFocused
                LaunchedEffect(first, windowFocused) {
                    if (windowFocused) {
                        withFrameNanos { }
                        if (first.requestFocus()) restorePlaybackFocus = false
                    }
                }
            }
            if (canPlay) {
                // Keep this focus target stable when the player's last resume write arrives.
                val resume = (stored?.resumeMs ?: readable.resumeMs).takeIf { it > 0 && it < readable.durationMs } ?: 0L
                val target = DvrPlayTarget(readable, airing.active, damaged)
                val label = when {
                    resume > 0 -> stringResource(R.string.dvr_resume, DateUtils.formatElapsedTime(resume / 1000))
                    airing.active -> stringResource(R.string.dvr_watch_from_start)
                    else -> stringResource(R.string.dvr_play)
                }
                DvrRow(label, first = first, icon = Icons.Filled.PlayArrow) { onPlay(target, resume) }
                if (resume > 0) DvrRow(stringResource(R.string.dvr_start_over)) { onPlay(target, 0L) }
            }
            if (broken != null) {
                DvrRow(stringResource(R.string.dvr_retry), first = first.takeUnless { canPlay }) {
                    operation.issue = DvrIssue.None
                    attempt++
                }
                val tree = airing.destination.tree.takeUnless { damaged }
                if (tree != null && controls.pickerAvailable) {
                    DvrReconnect(controls, tree, operation) { attempt++ }
                } else if (tree != null) {
                    DvrHint(stringResource(R.string.dvr_picker_unavailable))
                }
            }
            val next = first.takeUnless { canPlay || broken != null }
            when {
                airing.active && airing.status != DvrStatus.Finishing -> {
                    DvrRow(stringResource(R.string.dvr_extend), first = next, icon = Icons.Filled.AccessTime,
                        onClick = onExtend)
                    DvrRow(stringResource(R.string.dvr_stop_keep), icon = Icons.Filled.Stop) { confirm = Confirm.Stop }
                }
                recovering -> {
                    val retry = alarm && broken == null && airing.status == DvrStatus.Attention
                    if (!alarm) {
                        DvrRow(stringResource(R.string.dvr_allow_alarm), first = next, onClick = controls::openAlarmSettings)
                    } else if (retry) {
                        DvrRow(stringResource(R.string.dvr_retry_recording), first = next) {
                            operation.run { controls.retry(id) }
                        }
                    }
                    DvrRow(stringResource(R.string.dvr_stop_keep), icon = Icons.Filled.Stop,
                        first = next.takeIf { alarm && !retry }) { confirm = Confirm.StopRecovery }
                }
                airing.pending -> {
                    if (!alarm && !airing.immediate) DvrRow(stringResource(R.string.dvr_allow_alarm), first = next,
                        onClick = controls::openAlarmSettings)
                    DvrRow(stringResource(R.string.dvr_edit_airing), icon = Icons.Filled.Edit,
                        first = next.takeIf { alarm || airing.immediate }, onClick = onEdit)
                    if (airing.status == DvrStatus.Attention && airing.issue != DvrIssue.GuideChange) {
                        DvrRow(stringResource(R.string.dvr_retry)) { operation.run { controls.retry(id) } }
                    }
                    if (airing.issue in setOf(DvrIssue.Drive, DvrIssue.Storage, DvrIssue.NoSpace)) {
                        DvrRow(stringResource(R.string.dvr_setup), onClick = onSetup)
                    }
                    DvrRow(stringResource(R.string.dvr_skip_airing)) { confirm = Confirm.Skip }
                }
                airing.finished && (!disconnected || airing.deletionPending) -> {
                    if (hasFiles) {
                        val label = if (airing.deletionPending || operation.issue == DvrIssue.Delete) R.string.dvr_retry_delete
                            else R.string.dvr_delete_recording
                        DvrRow(stringResource(label), icon = Icons.Filled.DeleteOutline) { confirm = Confirm.Delete }
                    } else {
                        DvrRow(stringResource(R.string.dvr_dismiss), first = next) { operation.run { controls.delete(id) } }
                    }
                }
            }
            if (overlaps.isNotEmpty()) {
                DvrRow(stringResource(R.string.dvr_overlaps), icon = Icons.Filled.Warning,
                    detail = stringResource(R.string.dvr_overlap_priority)) { showOverlaps = true }
            }
            if (!media?.gaps.isNullOrEmpty()) DvrRow(stringResource(R.string.dvr_interruptions)) { gaps = true }
            if (airing.independent && airing.ruleIds.isNotEmpty() && airing.pending) {
                DvrHint(stringResource(R.string.dvr_independent))
            }
            for (rule in library.rules.filter { it.id in airing.ruleIds }) {
                DvrRow(stringResource(if (rule.series) R.string.dvr_series else R.string.dvr_repeating_times),
                    detail = rule.program.title, icon = Icons.Filled.Repeat) { onRule(rule.id) }
            }
            DvrRow(stringResource(R.string.dvr_back),
                first = next.takeIf { airing.status == DvrStatus.Finishing || airing.finished &&
                    (hasFiles || disconnected) }, onClick = onBack)
        }
    }
    val date = dvrWhen(airing.start)
    when (confirm) {
        Confirm.Stop, Confirm.StopRecovery -> DvrConfirm(stringResource(R.string.dvr_stop_keep),
            stringResource(R.string.dvr_stop_confirm, program.title), { confirm = null }) {
            val interrupted = confirm == Confirm.StopRecovery
            confirm = null
            operation.run { if (interrupted) controls.skip(id) else controls.stop(id) }
        }
        Confirm.Delete -> DvrConfirm(stringResource(R.string.dvr_delete_recording),
            stringResource(R.string.dvr_delete_confirm, program.title, date), { confirm = null }) {
            confirm = null
            operation.run { controls.delete(id) }
        }
        Confirm.Skip -> DvrConfirm(stringResource(R.string.dvr_skip_airing),
            stringResource(R.string.dvr_skip_confirm, program.title, date), { confirm = null }) {
            confirm = null
            operation.run { controls.skip(id) }
        }
        null -> Unit
    }
    if (showOverlaps) {
        if (overlaps.isEmpty()) LaunchedEffect(Unit) { showOverlaps = false }
        else DvrTimesDialog(stringResource(R.string.dvr_overlaps), overlaps,
            close = { showOverlaps = false }, choose = { showOverlaps = false })
    }
    if (gaps) {
        DvrDialog(stringResource(R.string.dvr_interruptions), onBack = { gaps = false }) { first ->
            DvrRow(stringResource(R.string.dvr_back), first = first) { gaps = false }
            for (gap in media?.gaps.orEmpty()) {
                DvrRow(dvrWindow(gap.start, gap.end),
                    detail = DateUtils.formatElapsedTime((gap.end - gap.start).coerceAtLeast(0))) { gaps = false }
            }
        }
    }
}

/** Restore the original grant without redirecting other timers to that location. */
@Composable
private fun DvrReconnect(controls: DvrControls, tree: String, operation: DvrOperation, retry: () -> Unit) {
    val expected = remember(tree) { tree.toUri() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            if (uri != expected) operation.issue = DvrIssue.Drive
            else operation.run(onSuccess = retry) {
                try {
                    controls.persist(uri)
                } finally {
                    // Remove only this provisional reference. The item still holds the original tree.
                    controls.abandon(uri)
                }
            }
        }
    }
    DvrRow(stringResource(R.string.dvr_grant_again)) {
        try {
            picker.launch(dvrPickerStart(expected))
        } catch (_: ActivityNotFoundException) {
            operation.issue = DvrIssue.Drive
        } catch (_: SecurityException) {
            operation.issue = DvrIssue.Drive
        }
    }
}

@Composable
private fun DvrRecordingInfo(airing: DvrAiring, media: DvrRecording?) {
    val program = airing.program
    val original = airing.original ?: program
    if (airing.active) {
        val start = media?.firstWrite ?: airing.start
        val elapsed by produceState(0L, start) {
            while (true) {
                value = (clockSeconds() - start).coerceAtLeast(0)
                delay(1000)
            }
        }
        Text(stringResource(R.string.dvr_active_elapsed, DateUtils.formatElapsedTime(elapsed), dvrWhen(airing.end)),
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
    }
    if (airing.pending) DvrHint(dvrWindow(airing.start, airing.end))
    if (!airing.pending || original.start != airing.start || original.end != airing.end) {
        DvrHint(stringResource(R.string.dvr_original, dvrWindow(original.start, original.end)))
    }
    airing.previous?.let { DvrHint(stringResource(R.string.dvr_previously, dvrWindow(it.start, it.end))) }
    val first = media?.firstWrite
    val last = media?.lastWrite
    if (first != null && last != null && airing.finished) {
        DvrHint(stringResource(R.string.dvr_actual, dvrWindow(first, last)))
    }
    if (first != null && first > airing.start && airing.issue == DvrIssue.Late) {
        DvrHint(stringResource(R.string.dvr_delay, DateUtils.formatElapsedTime(first - airing.start)))
    }
    if (media?.playable == true) DvrHint(stringResource(R.string.dvr_saved, DateUtils.formatElapsedTime(media.durationMs / 1000), dvrBytes(media.bytes)))
    DvrHint(if (airing.pending || airing.active) stringResource(R.string.dvr_saving_to, airing.destination.label())
        else airing.destination.label())
}

@Composable
internal fun DvrRuleDetails(
    controls: DvrControls,
    library: DvrLibrary,
    rule: DvrRule,
    operation: DvrOperation,
    onEdit: () -> Unit,
    onDetails: (String) -> Unit,
    onBack: () -> Unit,
) {
    val rows = library.airings.filter { rule.id in it.ruleIds }
    val future = rows.visibleAirings(scheduled = true)
    val saved = rows.visibleAirings(scheduled = false)
    var stop by remember { mutableStateOf(false) }
    var showList by remember { mutableStateOf<Boolean?>(null) }
    DvrPanel(rule.program.title, stringResource(if (rule.series) R.string.dvr_series else R.string.dvr_repeating_times),
        operation, summary = {
            DvrHint(ruleSummary(rule, library))
            DvrHint(dvrDays(rule.weekdays))
            DvrHint(stringResource(R.string.dvr_time_zone, rule.zone))
            if (rule.suspended) DvrNotice(stringResource(R.string.dvr_suspended))
            DvrNotice(dvrIssueText(rule.issue))
            if (rule.series) {
                rule.through?.let { DvrHint(stringResource(R.string.dvr_coverage, dvrWhen(it))) }
                if (future.isEmpty()) DvrHint(stringResource(
                    if (rule.through == null) R.string.dvr_waiting else R.string.dvr_no_matches))
                DvrHint(stringResource(R.string.dvr_episode_hint))
            }
        }) { first ->
        if (future.isNotEmpty()) DvrRow(stringResource(R.string.dvr_view_schedule), first = first,
            detail = dvrWindow(future.first().start, future.first().end)) { showList = true }
        DvrRow(stringResource(if (rule.suspended) R.string.dvr_restart_rule else R.string.dvr_edit_rule),
            icon = Icons.Filled.Edit, first = first.takeIf { future.isEmpty() }, onClick = onEdit)
        if (saved.isNotEmpty()) DvrRow(stringResource(R.string.dvr_recordings)) { showList = false }
        if (rule.series && !rule.suspended) DvrRow(stringResource(R.string.dvr_update_epg)) {
            operation.run { controls.updateGuide(rule.program.channel.playlist) }
        }
        DvrRow(stringResource(R.string.dvr_stop_rule)) { stop = true }
        DvrRow(stringResource(R.string.dvr_back), onClick = onBack)
    }
    if (stop) DvrConfirm(stringResource(R.string.dvr_stop_rule),
        stringResource(R.string.dvr_stop_rule_confirm, rule.program.title), { stop = false }) {
        stop = false
        operation.run { controls.stopRule(rule.id) }
    }
    showList?.let { pending ->
        val list = if (pending) future else saved
        if (list.isEmpty()) LaunchedEffect(pending) { showList = null }
        else TvNavigationDialog(onDismissRequest = { showList = null }) {
            val first = remember { FocusRequester() }
            LazyColumn(Modifier.width(460.dp).heightIn(max = 380.dp)
                .tvDialogSurface(stylePalette = LocalUiStyle.current.palette),
                contentPadding = PaddingValues(TvNavigationGlowRadius), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                itemsIndexed(list, key = { _, row -> row.id }) { index, row ->
                    DvrRow(dvrWindow(row.start, row.end), detail = row.status.label(),
                        first = first.takeIf { index == 0 }) { onDetails(row.id) }
                }
            }
            LaunchedEffect(first) { first.requestFocus() }
        }
    }
}
