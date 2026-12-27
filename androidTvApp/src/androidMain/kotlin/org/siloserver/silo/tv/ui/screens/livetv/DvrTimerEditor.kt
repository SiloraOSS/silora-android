package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Event
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrAiring
import org.siloserver.silo.tv.dvr.DvrControls
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrLibrary
import org.siloserver.silo.tv.dvr.DvrPadding
import org.siloserver.silo.tv.dvr.DvrProgram
import org.siloserver.silo.tv.dvr.DvrRule
import org.siloserver.silo.tv.dvr.dvrId
import org.siloserver.silo.tv.dvr.samePattern
import org.siloserver.silo.tv.dvr.requestMatch

private enum class EditField { Name, Start, End, Repeat, Days, From, Until, Channel, Program }

private val allWeekdays = (1..7).toSet()

private data class DvrDraft(val airing: DvrAiring? = null, val rule: DvrRule? = null) {
    fun trim() = DvrDraft(
        airing = airing?.copy(padding = DvrPadding()),
        rule = rule?.copy(padding = DvrPadding()),
    )
}

@Composable
internal fun DvrTimerEditor(
    controls: DvrControls,
    library: DvrLibrary,
    original: DvrProgram,
    series: Boolean,
    airing: DvrAiring?,
    rule: DvrRule?,
    operation: DvrOperation,
    onCancel: () -> Unit,
    onSaved: (id: String, rule: Boolean) -> Unit,
) {
    val settings = library.settings
    val zone = remember { rule?.let { ZoneId.of(it.zone) } ?: ZoneId.systemDefault() }
    var program by remember { mutableStateOf(original) }
    var repeating by remember { mutableStateOf(series || rule != null) }
    var days by remember { mutableStateOf(rule?.weekdays ?: allWeekdays) }
    var padding by remember { mutableStateOf(rule?.padding ?: airing?.ownPadding ?: airing?.padding) }
    var from by remember { mutableStateOf(rule?.fromMinute) }
    var until by remember { mutableStateOf(rule?.untilMinute) }
    var fixed by remember { mutableStateOf(!original.guide || airing != null) }
    var pick by remember { mutableStateOf<EditField?>(null) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var preview by remember { mutableStateOf<DvrDraft?>(null) }
    val draft = preview
    // A matching rule can appear while its preview is open. Coalescing it under
    // a throwaway new ID would show zero matches even with a full guide.
    val existingRule = draft?.rule?.takeIf { rule == null }?.let { request ->
        library.rules.find { it.id != request.id && !it.suspended && it.samePattern(request) }?.id
    }
    val effective = padding ?: settings.padding
    val override = padding != null
    val title = when {
        rule != null -> R.string.dvr_edit_rule
        airing != null -> R.string.dvr_edit_airing
        series -> R.string.dvr_record_series
        original.guide -> R.string.dvr_record_airing
        else -> R.string.dvr_manual
    }

    fun reviewProgram(selected: DvrProgram) {
        val now = clockSeconds()
        val show = selected.copy(title = selected.title.trim())
        problem = when {
            show.title.isBlank() -> R.string.dvr_title_required
            show.end <= show.start -> R.string.dvr_valid_window
            show.end <= now && !series && rule == null -> R.string.dvr_clock_expired
            repeating && days.isEmpty() -> R.string.dvr_no_days
            series && from != null && from == until -> R.string.dvr_valid_window
            else -> null
        }
        if (problem != null) return
        operation.issue = DvrIssue.None
        preview = if (repeating) {
            val proposed = DvrRule(program = show, created = rule?.created ?: now, id = rule?.id ?: dvrId(),
                weekdays = days, zone = zone.id, padding = padding, fromMinute = from, untilMinute = until)
            DvrDraft(rule = proposed)
        } else {
            val target = requireNotNull(settings.destination)
            val basis = airing ?: DvrAiring(show, target, now)
            DvrDraft(airing = basis.copy(program = show, fixed = fixed, padding = padding))
        }
    }

    fun review() {
        if (rule?.suspended == true || airing?.issue == DvrIssue.Source) {
            val selected = program
            var current = selected.channel
            operation.run(onSuccess = { reviewProgram(selected.copy(channel = current)) }) {
                current = controls.currentTransport(selected.channel)
                DvrIssue.None
            }
        } else reviewProgram(program)
    }

    if (draft != null && existingRule == null) {
        // Preserve the viewer's edits while refreshing the timer revision, destination
        // and inherited defaults underneath an open review.
        val proposed = draft.airing?.let { request ->
            (airing ?: request).copy(program = request.program, fixed = request.fixed, padding = request.padding,
                destination = requireNotNull(settings.destination),
                start = request.program.start - effective.early * 60L, end = request.program.end + effective.late * 60L)
        }
        val proposedRule = draft.rule
        DvrReviewPanel(controls, operation, settings, proposed, proposedRule,
            onTrim = if (effective == DvrPadding()) null else {
                {
                    padding = DvrPadding()
                    preview = draft.trim()
                }
            },
            onCancel = { preview = null }, onConfirm = { _, token ->
                if (proposed != null) {
                    if (proposed.program.end <= clockSeconds()) {
                        preview = null
                        problem = R.string.dvr_clock_expired
                    } else {
                        operation.run(onSuccess = {
                            val match = controls.library.value.requestMatch(proposed)
                            onSaved(match?.id ?: proposed.id, false)
                        }) { controls.save(proposed, token) }
                    }
                } else if (proposedRule != null) {
                    operation.run(onSuccess = {
                        val match = controls.library.value.rules.find { !it.suspended && it.samePattern(proposedRule) }
                        onSaved(match?.id ?: proposedRule.id, true)
                    }) { controls.save(proposedRule, token) }
                }
            })
        return
    }

    DvrPanel(program.title, stringResource(title), operation, summary = {
        DvrHint(stringResource(R.string.dvr_source, program.channel.name, program.channel.source))
        if (!series) DvrHint(dvrWindow(program.start, program.end, zone))
        if (repeating) DvrHint(dvrDays(days))
        if (problem != null) DvrNotice(stringResource(requireNotNull(problem)))
        when {
            series -> DvrHint(stringResource(R.string.dvr_episode_hint))
            airing != null -> DvrHint(stringResource(R.string.dvr_fixed_once))
            fixed -> DvrHint(stringResource(R.string.dvr_no_epg))
            else -> DvrHint(stringResource(R.string.dvr_guide_follow))
        }
        if (repeating) DvrHint(stringResource(R.string.dvr_repeat_zone, zone.id))
        else DvrHint(stringResource(R.string.dvr_time_zone, zone.id))
        DvrHint(stringResource(R.string.dvr_padding_value, effective.early, effective.late))
    }, footer = { first ->
        DvrSaveCancel(onCancel, first, stringResource(R.string.dvr_review_hint)) { review() }
    }) {
        if (series) {
            DvrHint(stringResource(R.string.dvr_all_airings))
        }
        // A fresh series may be seeded from the selected listing before its guide is cached.
        // Keep that title intact until the rule exists and can match edits against real rows.
        if (fixed || series && rule != null) {
            DvrRow(stringResource(if (series) R.string.dvr_match_title else R.string.dvr_title), detail = program.title, opens = true,
                help = stringResource(if (series) R.string.dvr_episode_hint else R.string.dvr_name_hint)) {
                pick = EditField.Name
            }
        }
        if (!series && !fixed) {
            DvrRow(stringResource(R.string.dvr_fixed), help = stringResource(R.string.dvr_no_epg)) { fixed = true }
        }
        if (airing != null && airing.program.guide) {
            DvrRow(stringResource(R.string.dvr_change_airing), opens = true, help = stringResource(R.string.dvr_guide_hint)) { pick = EditField.Program }
        }
        if (fixed || rule != null) {
            DvrRow(stringResource(R.string.dvr_change_channel), detail = program.channel.name, opens = true,
                help = stringResource(R.string.dvr_channel_hint)) { pick = EditField.Channel }
        }
        if (!series && fixed) {
            DvrDivider()
            DvrRow(stringResource(R.string.dvr_start), detail = dvrWhen(program.start, zone),
                icon = Icons.Filled.Event, opens = true, help = stringResource(R.string.dvr_start_hint)) { pick = EditField.Start }
            DvrRow(stringResource(R.string.dvr_end), detail = dvrWhen(program.end, zone),
                icon = Icons.Filled.Event, opens = true, help = stringResource(R.string.dvr_end_hint)) { pick = EditField.End }
        }
        if (!original.guide && rule == null && airing == null) {
            DvrRow(stringResource(R.string.dvr_timer_repeat), inline = true, help = stringResource(R.string.dvr_repeat_hint),
                detail = if (repeating) dvrDays(days) else stringResource(R.string.dvr_once)) { pick = EditField.Repeat }
        }
        if (repeating) {
            DvrRow(stringResource(R.string.dvr_selected_days), detail = dvrDays(days)) { pick = EditField.Days }
        }
        if (series) {
            if (from == null && until == null) {
                DvrRow(stringResource(R.string.dvr_time_range), detail = stringResource(R.string.dvr_any_time)) {
                    from = 0
                    until = 1440
                }
            } else {
                DvrRow(stringResource(R.string.dvr_from_time), detail = dvrMinuteOfDay(from ?: 0)) { pick = EditField.From }
                DvrRow(stringResource(R.string.dvr_before_time), detail = dvrMinuteOfDay(until ?: 1440)) { pick = EditField.Until }
                DvrRow(stringResource(R.string.dvr_any_time)) {
                    from = null
                    until = null
                }
            }
        }
        DvrDivider()
        DvrRow(stringResource(R.string.dvr_padding_default), selected = !override, help = stringResource(R.string.dvr_padding_hint)) {
            padding = if (override) null else settings.padding
        }
        DvrPaddingRows(effective) { padding = it.takeIf { value -> value != settings.padding || override } }
    }

    existingRule?.let { id ->
        DvrEditorDialog(stringResource(R.string.dvr_already_scheduled), { preview = null }, summary = { DvrHint(program.title) }) { first ->
            DvrRow(stringResource(R.string.dvr_view_schedule), first = first) { onSaved(id, true) }
        }
    }
    fun dismiss() { pick = null }
    fun changed(update: DvrProgram) {
        problem = null
        program = update
        dismiss()
    }
    when (val field = pick) {
        EditField.Name -> DvrTextEditor(stringResource(if (series) R.string.dvr_match_title else R.string.dvr_title),
            program.title, ::dismiss) { changed(program.copy(title = it)) }
        EditField.Start, EditField.End -> {
            val start = field == EditField.Start
            val instant = if (start) program.start else program.end
            DvrTimePicker(stringResource(if (start) R.string.dvr_start else R.string.dvr_end),
                dvrLocal(instant, zone), zone, ::dismiss) { local ->
                val next = requireNotNull(local.dvrInstant(zone))
                val dateShift = start && dvrLocal(program.start, zone).toLocalDate() != local.toLocalDate()
                val stop = if (dateShift) next + (program.end - program.start) else program.end
                changed(if (start) program.copy(start = next, end = stop) else program.copy(end = next))
            }
        }
        EditField.From, EditField.Until -> {
            val first = field == EditField.From
            val minute = if (first) from ?: 0 else until ?: 1440
            DvrTimePicker(stringResource(if (first) R.string.dvr_from_time else R.string.dvr_before_time),
                clockForMinute(minute), ZoneId.of("UTC"), ::dismiss, timeOnly = true) {
                val selected = it.hour * 60 + it.minute
                if (first) from = selected else until = if (selected == 0) 1440 else selected
                dismiss()
            }
        }
        EditField.Channel -> DvrChannelPicker(controls, ::dismiss) {
            val name = if (!program.guide && program.title == program.channel.name) it.name else program.title
            changed(program.copy(channel = it, title = name))
        }
        EditField.Program -> DvrProgramPicker(controls, program, ::dismiss, ::changed)
        EditField.Repeat -> DvrEditorDialog(stringResource(R.string.dvr_timer_repeat), ::dismiss,
            summary = { DvrHint(stringResource(R.string.dvr_repeat_hint)) }) { first ->
            DvrRow(stringResource(R.string.dvr_once), first = first, selected = !repeating) {
                repeating = false
                dismiss()
            }
            DvrRow(stringResource(R.string.dvr_daily), selected = repeating && days == allWeekdays) {
                days = allWeekdays
                repeating = true
                dismiss()
            }
            DvrRow(stringResource(R.string.dvr_selected_days), selected = repeating && days != allWeekdays) {
                pick = EditField.Days
            }
        }
        EditField.Days -> DvrWeekdays(days, ::dismiss) {
            days = it
            repeating = true
            dismiss()
        }
        null -> Unit
    }
}

private fun clockForMinute(minute: Int): LocalDateTime =
    LocalDate.of(2000, 1, 1).atStartOfDay().plusMinutes(minute.toLong())

@Composable
private fun dvrMinuteOfDay(minute: Int): String {
    val utc = ZoneId.of("UTC")
    return dvrTime(requireNotNull(clockForMinute(minute).dvrInstant(utc)), utc)
}
