package org.siloserver.silo.tv.ui.screens.livetv

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrAiring
import org.siloserver.silo.tv.dvr.DvrControls
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrReview
import org.siloserver.silo.tv.dvr.DvrReviewToken
import org.siloserver.silo.tv.dvr.DvrRule
import org.siloserver.silo.tv.dvr.DvrSchedule
import org.siloserver.silo.tv.dvr.DvrSettings
import org.siloserver.silo.tv.dvr.dvrMaxSeconds
import org.siloserver.silo.tv.dvr.hasStarted
import org.siloserver.silo.tv.dvr.reviewState
import org.siloserver.silo.tv.ui.components.TvNavigationGlowRadius
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog

/** Keep the exact candidate on screen until confirmed. Save revalidates against the live schedule. */
@Composable
internal fun DvrReviewPanel(
    controls: DvrControls,
    operation: DvrOperation,
    settings: DvrSettings,
    airing: DvrAiring? = null,
    rule: DvrRule? = null,
    onTrim: (() -> Unit)? = null,
    onCancel: () -> Unit,
    onConfirm: (allowSwitch: Boolean, token: DvrReviewToken?) -> Unit,
) {
    val program = airing?.program ?: rule?.program
    val current by controls.library.collectAsStateWithLifecycle()
    val aliases by controls.aliases.collectAsStateWithLifecycle()
    val schedule = current.reviewState()
    val channel = program?.takeIf { it.guide && airing?.active != true }?.channel
    val guideVersion = if (channel == null) 0L else remember(controls, channel) {
        controls.guideVersion(channel)
    }.collectAsStateWithLifecycle(initialValue = null).value
    // Progress and playback bookmarks don't change a schedule. A different schedule,
    // guide or provider mapping invalidates every open confirmation, including Switch.
    val source = remember(schedule, aliases, guideVersion) { Any() }
    var lastSource by remember { mutableStateOf<Any?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val generation = remember(airing, rule, settings, source, attempt, operation.rejected) { Any() }
    var review by remember(generation) { mutableStateOf<DvrReview?>(null) }
    var switch by remember(generation) { mutableStateOf(false) }
    var list by remember(generation) { mutableStateOf<Pair<Int, List<DvrAiring>>?>(null) }
    var skip by remember(generation) { mutableStateOf<DvrAiring?>(null) }
    var alarm by remember(operation.rejected) { mutableStateOf(controls.alarmAccess) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (alarm != controls.alarmAccess) {
            alarm = controls.alarmAccess
            attempt++
        }
    }
    BackHandler { if (!operation.busy) onCancel() }
    LaunchedEffect(generation, operation.busy) {
        if (operation.busy || guideVersion == null || review != null) return@LaunchedEffect
        // A rejected save normally triggers a new review. Do not immediately
        // repeat a timed-out account request while the user waits for the error.
        if (operation.issue == DvrIssue.ProviderCheck) {
            review = DvrReview(issue = operation.issue)
            return@LaunchedEffect
        }
        suspend fun preview() = try {
            when {
                airing != null -> controls.review(airing)
                rule != null -> controls.review(rule)
                else -> controls.review(settings)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            DvrReview(issue = DvrIssue.Invalid)
        }
        // A guide can change during the initial read. Retry once and leave a manual
        // retry available if the second snapshot cannot settle either.
        val first = preview()
        val fresh = if (first.issue == DvrIssue.ReviewChanged) preview() else first
        if ((first.issue == DvrIssue.ReviewChanged || lastSource != null && lastSource !== source) &&
            fresh.issue != DvrIssue.ReviewChanged && operation.issue == DvrIssue.None) {
            operation.issue = DvrIssue.ReviewChanged
        }
        lastSource = source
        review = fresh
    }
    val snapshot = review
    if (snapshot == null) {
        val focus = remember { FocusRequester() }
        Box(Modifier.fillMaxSize().focusRequester(focus).focusable(), contentAlignment = Alignment.Center) {
            DvrHint(stringResource(if (airing?.immediate == true && !airing.active)
                R.string.dvr_checking_connections else R.string.dvr_working))
        }
        LaunchedEffect(focus) { focus.requestFocus() }
        return
    }

    // Close the race between an update arriving and Compose replacing the focused row.
    // The controller checks the same token again during the actual mutation.
    fun stillCurrent(): Boolean {
        if (operation.busy) return false
        val latest = controls.library.value
        if (aliases == controls.aliases.value && schedule == latest.reviewState() &&
            snapshot.token?.matches(latest, aliases) == true) return true
        operation.issue = DvrIssue.ReviewChanged
        attempt++
        return false
    }

    val applySettings = program == null
    val profileChange = applySettings && controls.pinProtected &&
        current.settings.recordWhileLocked != settings.recordWhileLocked
    val immediate = airing?.immediate == true && !airing.active
    val extending = airing?.active == true
    val needsAlarm = !immediate && !extending && !applySettings && !alarm
    val effective = snapshot.airings.firstOrNull() ?: airing
    val followsGuide = airing != null && airing.program.guide && !airing.fixed && !immediate && !extending
    val issue = when {
        needsAlarm -> DvrIssue.Alarm
        snapshot.issue != DvrIssue.None -> snapshot.issue
        followsGuide && effective?.issue == DvrIssue.GuideChange -> DvrIssue.GuideChange
        else -> DvrIssue.None
    }
    val overlap = snapshot.overlaps.isNotEmpty() || snapshot.otherProfileConflict
    val blocked = snapshot.token == null || immediate && issue == DvrIssue.Conflict && !snapshot.willSwitch ||
        issue !in setOf(DvrIssue.None, DvrIssue.GuideStale, DvrIssue.Conflict, DvrIssue.GuideChange)
    val destination = airing?.destination ?: settings.destination
    val switchNow = snapshot.willSwitch && immediate
    val timesTitle = stringResource(R.string.dvr_matches)
    val overlapTitle = stringResource(R.string.dvr_overlaps)
    val skipTitle = stringResource(R.string.dvr_skip_airing)
    val showBudget = Build.VERSION.SDK_INT >= 35
    val late = !extending && airing != null && effective != null &&
        (effective.end <= clockSeconds() || effective.program.end <= clockSeconds())
    val tooLong = (effective?.let { it.end - it.start > dvrMaxSeconds } == true ||
        snapshot.airings.any { it.end - it.start > dvrMaxSeconds })

    key(generation, issue, late, tooLong) {
        DvrPanel(
            program?.title ?: stringResource(R.string.dvr_settings_impact),
            stringResource(if (applySettings) R.string.dvr_review_settings else R.string.dvr_review),
            operation,
            busyMessage = if (immediate) R.string.dvr_checking_connections else R.string.dvr_working,
            summary = {
                if (program != null) {
                    val format = stringResource(if (program.channel.hls) R.string.live_tv_transport_hls
                        else R.string.live_tv_transport_mpeg_ts)
                    DvrHint(stringResource(R.string.dvr_review_source, program.channel.name, program.channel.source, format))
                }
                if (rule != null) DvrHint(dvrDays(rule.weekdays))
                if (applySettings) {
                    if (profileChange) {
                        Text(stringResource(R.string.dvr_record_while_locked),
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                        DvrHint(dvrLockedProfileDetail(settings.recordWhileLocked))
                    }
                    if (!profileChange || snapshot.changed > 0) {
                        DvrHint(pluralStringResource(R.plurals.dvr_affected, snapshot.changed, snapshot.changed))
                        DvrHint(stringResource(R.string.dvr_existing_kept))
                    }
                } else if (effective != null) {
                    Text(dvrWindow(effective.start, effective.end, separateDates = true), style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface)
                    if (followsGuide) effective.previous?.let {
                        DvrHint(stringResource(R.string.dvr_previously, dvrWindow(it.start, it.end)))
                    }
                }
                if (destination != null) DvrHint(destination.label())
                if (!applySettings && !immediate && !extending && alarm) DvrHint(stringResource(R.string.dvr_alarm_ready))
                if (!applySettings || !settings.onlyRevokesPermission(current.settings)) {
                    DvrHint(snapshot.available?.let { stringResource(R.string.dvr_available, dvrBytes(it)) }
                        ?: stringResource(R.string.dvr_unknown_space))
                }
                if (!applySettings || snapshot.changed > 0) DvrHint(when {
                    snapshot.bytes != null -> stringResource(R.string.dvr_estimate, dvrBytes(snapshot.bytes))
                    snapshot.minimumBytes > 0L -> stringResource(R.string.dvr_minimum_size, dvrBytes(snapshot.minimumBytes))
                    else -> stringResource(R.string.dvr_unknown_size)
                })
                when {
                    tooLong -> DvrNotice(stringResource(R.string.dvr_maximum, dvrDuration(dvrMaxSeconds * 1000)))
                    late -> DvrNotice(stringResource(R.string.dvr_clock_expired))
                    issue != DvrIssue.None -> if (issue != operation.issue) DvrNotice(dvrIssueText(issue))
                    snapshot.otherProfileConflict -> DvrNotice(stringResource(R.string.dvr_shared_conflict))
                    overlap -> DvrNotice(stringResource(R.string.dvr_overlap_hint))
                }
                if (!applySettings && !extending && !blocked && !tooLong) {
                    if (switchNow) DvrNotice(stringResource(R.string.dvr_start_switch))
                    else if (!immediate) DvrHint(stringResource(R.string.dvr_scheduled_switch))
                }
            },
        ) { first ->
            when {
                late || tooLong -> DvrRow(stringResource(R.string.dvr_change_schedule), first = first, onClick = onCancel)
                issue == DvrIssue.Alarm -> DvrRow(stringResource(R.string.dvr_allow_alarm), first = first,
                    onClick = controls::openAlarmSettings)
                blocked -> DvrRow(stringResource(R.string.dvr_retry), first = first) {
                    operation.issue = DvrIssue.None
                    attempt++
                }
                else -> {
                    val save = when {
                        immediate -> R.string.dvr_record_now
                        extending -> R.string.dvr_extend
                        applySettings -> R.string.dvr_apply
                        overlap -> R.string.dvr_save_anyway
                        else -> R.string.dvr_save_schedule
                    }
                    DvrRow(stringResource(save), icon = Icons.Filled.Check, first = first) {
                        if (stillCurrent()) {
                            if (switchNow) switch = true else onConfirm(false, snapshot.token)
                        }
                    }
                }
            }
            if (profileChange) {
                DvrHint(stringResource(R.string.dvr_profile_privacy))
            } else if (!applySettings && !immediate && !extending && controls.pinProtected && !settings.recordWhileLocked) {
                DvrNotice(stringResource(R.string.dvr_profile_required))
            }
            if (snapshot.overlaps.isNotEmpty()) {
                DvrRow(overlapTitle, icon = Icons.Filled.Warning,
                    detail = dvrWindow(snapshot.overlaps.first().start, snapshot.overlaps.first().end)) {
                    list = R.string.dvr_overlaps to snapshot.overlaps
                }
                val alternatives = snapshot.overlaps.mapNotNull {
                    current.airing(it.id)?.takeIf { row -> row.pending && row.id != airing?.id && !current.hasStarted(row) }
                }
                if (alternatives.isNotEmpty() && !applySettings) {
                    DvrRow(stringResource(R.string.dvr_choose_skip), detail = stringResource(R.string.dvr_overlap_skip)) {
                        list = R.string.dvr_skip_airing to alternatives
                    }
                }
            }
            if (snapshot.airings.any { it.ruleIds.size > 1 || it.independent && it.ruleIds.isNotEmpty() }) {
                DvrHint(stringResource(R.string.dvr_shared_timer))
            }
            if (onTrim != null && (overlap || tooLong || issue == DvrIssue.NoSpace)) {
                DvrRow(stringResource(R.string.dvr_trim), onClick = onTrim)
            }
            if (snapshot.airings.isNotEmpty() && (rule != null || applySettings || overlap)) {
                DvrRow(timesTitle, icon = Icons.Filled.Event, detail = stringResource(R.string.dvr_padding_included)) {
                    list = R.string.dvr_matches to snapshot.airings
                }
            }
            if (rule != null) {
                if (rule.series) {
                    val coverage = snapshot.through
                    if (coverage != null) DvrHint(stringResource(R.string.dvr_coverage, dvrWhen(coverage)))
                    if (snapshot.airings.isEmpty()) DvrHint(stringResource(
                        if (coverage == null) R.string.dvr_waiting else R.string.dvr_no_matches))
                    DvrHint(stringResource(if (snapshot.autoGuide) R.string.dvr_auto_guide else R.string.dvr_manual_guide))
                    DvrRow(stringResource(R.string.dvr_update_epg)) {
                        operation.run(onSuccess = { attempt++ }) { controls.updateGuide(rule.program.channel.playlist) }
                    }
                } else {
                    for (day in DvrSchedule.skippedDates(rule, clockSeconds())) {
                        DvrNotice(stringResource(R.string.dvr_time_skipped, day.toString()))
                    }
                }
            }
            if (showBudget && !applySettings) DvrHint(stringResource(R.string.dvr_budget))
            if (!late && !tooLong) {
                DvrRow(stringResource(if (immediate || applySettings || extending) R.string.dvr_cancel
                    else R.string.dvr_change_schedule), onClick = onCancel)
            }
        }
    }
    if (switch && switchNow) {
        DvrConfirm(stringResource(R.string.dvr_confirm_switch), stringResource(R.string.dvr_start_switch),
            onDismiss = { switch = false }) {
            switch = false
            if (stillCurrent()) onConfirm(true, snapshot.token)
        }
    }
    list?.let { (title, rows) ->
        DvrTimesDialog(stringResource(title), rows, close = { list = null }) { row ->
            list = null
            if (title == R.string.dvr_skip_airing) skip = row
        }
    }
    skip?.let { row ->
        DvrConfirm(skipTitle, stringResource(R.string.dvr_skip_confirm, row.program.title, dvrWhen(row.start)),
            onDismiss = { skip = null }) {
            skip = null
            if (stillCurrent()) operation.run(onSuccess = { attempt++ }) {
                val current = controls.library.value
                if (current.airing(row.id) != row || current.hasStarted(row)) DvrIssue.Busy else controls.skip(row.id)
            }
        }
    }
}

@Composable
internal fun DvrTimesDialog(title: String, rows: List<DvrAiring>, close: () -> Unit, choose: (DvrAiring) -> Unit) {
    TvNavigationDialog(onDismissRequest = close) {
        val first = remember { FocusRequester() }
        Column(Modifier.width(500.dp).tvDialogSurface(stylePalette = LocalUiStyle.current.palette).padding(18.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            LazyColumn(Modifier.heightIn(max = 360.dp), contentPadding = PaddingValues(TvNavigationGlowRadius),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                itemsIndexed(rows) { index, row ->
                    DvrRow(row.program.title, detail = stringResource(R.string.dvr_source, row.program.channel.name,
                        dvrWindow(row.start, row.end)), first = first.takeIf { index == 0 }) { choose(row) }
                }
            }
        }
        LaunchedEffect(first) { first.requestFocus() }
    }
}
