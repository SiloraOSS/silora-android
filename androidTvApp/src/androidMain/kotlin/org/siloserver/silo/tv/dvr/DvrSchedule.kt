package org.siloserver.silo.tv.dvr

import java.time.LocalDate

/** An observation of a single guide row. Empty or stale data never cancels a timer. */
internal data class DvrGuideRow(
    val channel: DvrChannel,
    val programs: List<DvrProgram>,
    val stale: Boolean = false,
)

internal data class DvrGuideSnapshot(
    val rows: List<DvrGuideRow>,
    val nextCheck: Long?,
) {
    // Use the current library here. A viewer may have stopped a rule, edited an
    // airing or started recording while this guide was being downloaded.
    fun apply(library: DvrLibrary, now: Long) = DvrSchedule.reconcile(library, rows, now)
}

private data class Slot(val playlist: String, val channel: Long, val start: Long, val end: Long)
private val DvrProgram.slot get() = Slot(channel.playlist, channel.id, start, end)
private val DvrAiring.anchor get() = original ?: program
private val DvrAiring.exception get() = fixed && original != null
private val DvrAiring.blocked get() = pending && !canArm && issue != DvrIssue.Timeout
private val suspensionIssues = setOf(DvrIssue.Source, DvrIssue.Channel, DvrIssue.Authorization)

// A guide row may have been read before the viewer changed transport.
// Only the reviewed timer or rule supplies the writer's transport.
private fun DvrProgram.withTransport(reviewed: DvrChannel) =
    if (channel.hls == reviewed.hls || !channel.same(reviewed)) this
    else copy(channel = channel.copy(hls = reviewed.hls))

// A split can leave a suspended clock at the series' original slot. It
// neither consumes the corrected episode nor prevents the two rejoining.
private fun DvrLibrary.pausedClock(row: DvrAiring, original: DvrProgram) =
    row.pending && row.issue in suspensionIssues && !row.independent && !row.program.guide &&
        !row.immediate && !row.exception && !hasStarted(row) && row.program.sameSlot(original) &&
        row.ruleIds.isNotEmpty() && row.ruleIds.all { id -> rules.any { it.id == id && !it.series && it.suspended } }

private fun DvrLibrary.liveSlot(program: DvrProgram) =
    airings.firstOrNull { !it.finished && it.program.sameSlot(program) }

// An edit is pinned to the selected id. A new request can coalesce with
// a timer or writer, never a previous attempt that owns saved footage.
internal fun DvrLibrary.requestMatch(request: DvrAiring) = airing(request.id) ?: liveSlot(request.program)

// Recovery can change an interrupted recording back to Pending. Alarm, source and
// authorization checks may then replace the issue. Even an empty index may own
// a recoverable file on a temporarily disconnected drive.
internal fun DvrLibrary.hasStarted(row: DvrAiring): Boolean =
    row.id in recordings || row.fixed && row.issue == DvrIssue.Interrupted

// A replacement must cover the known window before we report a removed
// program. Merely shortening the look-ahead horizon is not a correction.
private fun List<DvrProgram>.covers(previous: DvrProgram): Boolean {
    var cursor = previous.start
    for (entry in this) {
        if (entry.start > cursor + 1) return false
        cursor = maxOf(cursor, entry.end)
        if (cursor >= previous.end - 1) return true
    }
    return false
}

/** Candidate generation is shared by the editor, the review screen and the alarm owner.
 * Changes are immutable. Only the caller persists, invalidates alarms and starts captures. */
internal object DvrSchedule {
    fun save(library: DvrLibrary, airing: DvrAiring, now: Long): DvrLibrary {
        airing.program.validate()
        airing.padding?.validate()
        require(airing.program.end > now)
        if (airing.immediate) {
            require(airing.program.start <= now && airing.end - now in 1..dvrMaxSeconds)
        }
        val edited = library.airing(airing.id)
        if (edited == airing) return library
        val live = library.liveSlot(airing.program)
        // A second confirmation may arrive while the service is starting.
        // Keep its first start, end and ticket, even if the clock has advanced.
        if (airing.immediate && live != null && (edited == null || edited.id == live.id) &&
            (live.active || live.immediate)) return library
        require(edited == null || edited.pending && edited.revision == airing.revision)
        // Only a fresh Record now can make a second attempt at a still-live
        // listing. Preserve past files, misses and deletion markers under their
        // own ids. Ordinary scheduling continues to respect those markers.
        val same = when {
            live != null -> live.takeUnless { it.id == airing.id }
            airing.immediate -> null
            else -> library.airings.firstOrNull { it.finished && it.program.sameSlot(airing.program) }
        }
        // Remapping an existing exception onto another timer should be reviewed explicitly.
        require(edited == null || same == null)
        val old = edited ?: same
        // A new, explicit choice can reinstate a skipped slot. Neither a
        // guide refresh nor a stale editor for that occurrence can do so.
        if (old != null && !old.pending && old.status != DvrStatus.Skipped) return library
        require(airing.id !in library.recordings && (old == null || !library.hasStarted(old)))
        if (edited == null && same?.independent == true && same.pending && !airing.immediate) return library
        val request = airing.copy(
            id = old?.id ?: airing.id,
            created = old?.created ?: airing.created,
            revision = old?.revision ?: 1,
            original = if (edited != null) edited.anchor else old?.original,
            previous = null,
            fixed = airing.fixed || edited != null,
            ruleIds = old?.ruleIds.orEmpty(),
            independent = true,
            ownPadding = airing.padding,
            start = if (airing.immediate) now else airing.start,
            status = DvrStatus.Pending,
            issue = DvrIssue.None,
            hidden = false,
        )
        return library.replace(library.revise(old, request, explicit = true))
    }

    fun saveRule(library: DvrLibrary, rule: DvrRule, programs: List<DvrProgram>, now: Long): DvrLibrary {
        rule.validate()
        require(library.settings.destination != null)
        val previous = library.rules.find { it.id == rule.id }
        if (previous == null && library.rules.any { it.samePattern(rule) && !it.suspended }) return library
        require(previous != null || rule.program.end > now)
        val guide = programs.filter { it.guide && it.channel.same(rule.program.channel) && it.end > now && it.end > it.start }
            .distinctBy { it.slot }.sortedBy { it.start }
        val updated = rule.copy(
            created = previous?.created ?: rule.created,
            through = if (rule.series) guide.maxOfOrNull { it.end } else null,
            issue = DvrIssue.None,
            suspended = false,
        )
        val occurrences = if (updated.series) {
            // A just-selected program can precede publication of the full XMLTV
            // snapshot, or come from the provider's single-channel schedule.
            val clicked = updated.program
            val missing = previous == null && clicked.end > now &&
                guide.none { it.start < clicked.end && it.end > clicked.start }
            (if (missing) guide + clicked else guide).filter(updated::matches)
        } else updated.repeatingTimes(now)
        val changed = library.copy(rules = library.rules.filterNot { it.id == rule.id } + updated)
        val slots = occurrences.associateBy { it.slot }
        val revised = changed.airings.mapNotNull { old ->
            if (!old.pending || changed.hasStarted(old) || updated.id !in old.ruleIds) return@mapNotNull old
            // A missing or shortened guide is not a request to cancel a known timer.
            val matching = slots[old.program.slot]
            val anchor = if (!old.program.guide && previous?.series == true)
                old.program.copy(guide = true, title = previous.program.title) else old.anchor
            val keep = old.exception || matching != null ||
                updated.series && (updated.matches(old.program) || updated.matches(anchor))
            if (!keep) return@mapNotNull changed.detach(old, updated.id)
            val retained = if (matching != null && !old.independent && old.ruleIds.size == 1)
                matching else old.program
            // Saving the reactivation preview is the explicit opt-in. An
            // ordinary background refresh never changes a suspension.
            val restart = previous?.suspended == true && old.program.channel.same(updated.program.channel) &&
                old.issue in suspensionIssues
            val request = old.copy(
                program = if (restart || !old.blocked) retained.withTransport(updated.program.channel) else old.program,
                issue = if (restart) DvrIssue.None else old.issue,
            )
            changed.revise(old, request, explicit = true)
        }
        val draft = changed.copy(airings = revised)
        // The editor can receive refreshed times before the background
        // observer. Move this rule's old row before creating any new slots.
        val corrected = if (previous != null && updated.series && guide.isNotEmpty())
            draft.correct(updated.program.channel, guide, now, updated.id) else draft
        return corrected.addOccurrences(updated, occurrences, explicit = true)
    }

    fun skip(library: DvrLibrary, id: String): DvrLibrary {
        val old = requireNotNull(library.airing(id))
        if (old.status == DvrStatus.Skipped) return library
        require(old.pending)
        if (library.hasStarted(old)) {
            val kept = old.outcome(library.recordings[id], DvrIssue.Interrupted, stopped = true)
            return library.replace(kept.copy(revision = old.revision + 1))
        }
        return library.replace(old.copy(status = DvrStatus.Skipped, issue = DvrIssue.None, revision = old.revision + 1))
    }

    fun dismiss(library: DvrLibrary, id: String): DvrLibrary {
        val old = requireNotNull(library.airing(id))
        require(old.finished)
        // Retain the identity only as a tombstone. A late EPG correction must
        // not re-create a deleted episode while it is still in the guide.
        return library.replace(old.copy(hidden = true)).copy(recordings = library.recordings - id)
    }

    fun stopRule(library: DvrLibrary, id: String): DvrLibrary {
        val updated = library.copy(rules = library.rules.filterNot { it.id == id })
        return updated.copy(airings = library.airings.mapNotNull { old ->
            if (old.pending && !updated.hasStarted(old) && id in old.ruleIds) updated.detach(old, id) else old
        })
    }

    private fun DvrLibrary.detach(old: DvrAiring, ruleId: String): DvrAiring? {
        val remaining = old.ruleIds - ruleId
        if (remaining.isEmpty() && !old.independent) return null
        val followsGuide = old.independent && old.program.guide || rules.any { it.id in remaining && it.series }
        val updated = old.copy(
            ruleIds = remaining,
            issue = if (!followsGuide && old.issue == DvrIssue.GuideChange) DvrIssue.None else old.issue,
        )
        if (old.independent) return revise(old, updated)
        // If the only remaining reason is a fixed time, it must not continue
        // following the guide. Conversely a remaining series must still move.
        val source = rules.first { it.id in remaining }
        val program = old.program
        return if (source.series == program.guide) revise(old, updated) else revise(old, updated.copy(
            program = program.copy(guide = source.series, title = source.program.title),
            original = null, previous = null,
        ))
    }

    fun settings(library: DvrLibrary, settings: DvrSettings, now: Long): DvrLibrary {
        settings.padding.validate()
        val changed = library.copy(settings = settings)
        return changed.copy(airings = library.airings.map { old ->
            if (!old.pending || old.end <= now || old.immediate || changed.hasStarted(old)) old
            else changed.revise(old, old.copy(destination = requireNotNull(settings.destination)), explicit = true)
        })
    }

    fun skippedDates(rule: DvrRule, now: Long): List<LocalDate> = buildList {
        rule.repeatingTimes(now) { add(it) }
    }

    fun expand(library: DvrLibrary, now: Long): DvrLibrary {
        var result = library
        for (rule in library.rules) {
            if (!rule.suspended && !rule.series) result = result.addOccurrences(rule, rule.repeatingTimes(now))
        }
        return result
    }

    fun reconcile(library: DvrLibrary, rows: List<DvrGuideRow>, now: Long): DvrLibrary {
        var result = library
        for (row in rows) {
            val programs = row.programs.filter { it.guide && it.end > now && it.start < it.end && it.channel.same(row.channel) }
                .distinctBy { it.slot }.sortedBy { it.start }
            val rules = result.rules.filter { it.series && !it.suspended && it.program.channel.same(row.channel) }
            val through = programs.maxOfOrNull { it.end }
            val stale = row.stale || through == null
            if (rules.isNotEmpty()) {
                result = result.copy(rules = result.rules.map { rule ->
                    if (rule !in rules) rule else rule.copy(
                        through = if (row.stale) rule.through else through,
                        issue = if (stale) DvrIssue.GuideStale else DvrIssue.None,
                    )
                })
            }
            if (stale) continue
            result = result.correct(row.channel, programs, now)
            for (rule in rules) result = result.addOccurrences(rule, programs.filter(rule::matches))
        }
        return expand(result, now)
    }

    private fun DvrLibrary.correct(
        channel: DvrChannel,
        programs: List<DvrProgram>,
        now: Long,
        editedRule: String? = null,
    ): DvrLibrary {
        data class Transfer(val rule: DvrRule, val previous: DvrProgram, val match: DvrProgram)
        val transfers = mutableListOf<Transfer>()
        val rejoined = mutableSetOf<String>()
        val occupied = airings.associateByTo(mutableMapOf()) { it.program.slot }
        val series = rules.filter { it.series }.mapTo(hashSetOf()) { it.id }
        val runningSeries = rules.filter { it.series && !it.suspended }.mapTo(hashSetOf()) { it.id }
        val corrected = airings.mapNotNull { old ->
            val previous = old.program
            if (!old.pending || old.blocked || old.exception || old.immediate || hasStarted(old) || old.end <= now ||
                !previous.channel.same(channel)) return@mapNotNull old
            if (editedRule != null && editedRule !in old.ruleIds) return@mapNotNull old
            if (!previous.guide) {
                // A manual timer can be sharing a slot with a guide rule. Keep
                // its clock fixed. Transfer only the moving reason to the new slot.
                val moving = mutableSetOf<String>()
                var ambiguous = false
                for (rule in rules) {
                    if (!rule.series || rule.suspended || rule.id !in old.ruleIds) continue
                    val anchor = previous.copy(title = rule.program.title, guide = true)
                    val candidates = programs.filter(anchor::couldBeCorrection)
                    if (candidates.any(previous::sameSlot)) continue
                    // A suspended destination cannot accept a transfer.
                    // Keep the reviewed fallback until the conflict clears.
                    val match = candidates.singleOrNull()
                    if (match != null && occupied[match.slot]?.blocked != true) {
                        moving.add(rule.id)
                        transfers.add(Transfer(rule, anchor, match))
                    } else if (candidates.isNotEmpty() || programs.covers(previous)) ambiguous = true
                }
                val issue = when {
                    ambiguous -> DvrIssue.GuideChange
                    old.issue == DvrIssue.GuideChange -> DvrIssue.None
                    else -> old.issue
                }
                return@mapNotNull revise(old, old.copy(ruleIds = old.ruleIds - moving, issue = issue))
            }
            // Restarting only the clock sharing a series slot must not let
            // the next guide correction spin off a suspended series writer.
            if (old.fixed || !old.independent && old.ruleIds.none(runningSeries::contains)) return@mapNotNull old
            val candidates = programs.filter { old.anchor.couldBeCorrection(it) }
            val exact = candidates.firstOrNull { previous.sameSlot(it) }
            val match = exact ?: candidates.singleOrNull()
            val collision = match?.let { occupied[it.slot] }?.takeUnless { it.id == old.id }
            // If the guide shifts back onto a clock timer, join the two
            // reasons again. A second fallback here would record twice.
            val clock = collision?.takeIf {
                !it.program.guide && it.pending && !it.blocked && !it.exception && !it.immediate && !hasStarted(it)
            }
            val clockOnly = clock?.takeIf { !it.independent && it.ruleIds.none(series::contains) }
                ?: collision?.takeIf { it.channel.hls == previous.channel.hls && pausedClock(it, old.anchor) }
            if (match != null && clock != null && clockOnly == null && !old.independent && old.ruleIds.isNotEmpty()) {
                val moving = rules.filter { it.series && !it.suspended && it.id in old.ruleIds }
                if (moving.size == old.ruleIds.size) {
                    for (rule in moving) transfers.add(Transfer(rule, previous, match))
                    return@mapNotNull null
                }
            }
            if (match == null || collision != null && clockOnly == null) {
                // No data for this slot is not evidence of a removal. A
                // replacement or multiple plausible corrections need review.
                if (candidates.isEmpty() && programs.none(previous::couldBeCorrection) && !programs.covers(previous)) old
                else revise(old, old.copy(issue = DvrIssue.GuideChange))
            } else {
                val moved = !previous.sameSlot(match)
                if (clockOnly != null) rejoined.add(clockOnly.id)
                val aligned = old.copy(
                    program = match.withTransport(previous.channel),
                    original = if (moved) old.anchor else old.original,
                    previous = if (moved) previous else old.previous,
                    issue = if (old.issue == DvrIssue.GuideChange) DvrIssue.None else old.issue,
                    // A repeating wall-clock timer cannot move with a series.
                    // Its original slot is materialized again by expand().
                    ruleIds = if (moved) old.ruleIds.intersect(series) + clockOnly?.ruleIds.orEmpty() else old.ruleIds,
                )
                occupied[match.slot] = aligned
                revise(old, aligned)
            }
        }
        // These are confirmed episodes, even when the corrected start falls
        // outside the rule's filter for discovering new episodes.
        var result = copy(airings = corrected.filterNot { it.id in rejoined })
        for (move in transfers) {
            result = result.addOccurrences(move.rule, listOf(move.match), movedFrom = move.previous)
        }
        return result
    }

    private fun DvrLibrary.addOccurrences(
        rule: DvrRule,
        programs: List<DvrProgram>,
        explicit: Boolean = false,
        movedFrom: DvrProgram? = null,
    ): DvrLibrary {
        val destination = settings.destination ?: return this
        if (programs.isEmpty()) return this
        val byId = airings.associateByTo(linkedMapOf()) { it.id }
        val bySlot = airings.associateByTo(mutableMapOf()) { it.program.slot }
        val protected = airings.filter {
            it.exception || it.finished || it.active || it.immediate || it.blocked || hasStarted(it) ||
                it.issue == DvrIssue.GuideChange
        }
        for (program in programs) {
            val old = bySlot[program.slot]
            if (old != null) {
                if (!old.pending || old.blocked || old.exception || old.immediate || hasStarted(old) || rule.id in old.ruleIds) continue
                val shared = old.copy(
                    program = if (explicit) old.program.withTransport(rule.program.channel) else old.program,
                    ruleIds = old.ruleIds + rule.id,
                )
                byId[old.id] = revise(old, shared, explicit)
            } else {
                // Edits, skips and completed recordings consume their old as
                // well as their corrected guide slot. Distinct reruns survive.
                if (protected.any {
                    if (movedFrom != null && pausedClock(it, movedFrom)) return@any false
                    val anchor = if (!it.anchor.guide && rule.id in it.ruleIds) it.anchor.copy(title = rule.program.title)
                        else it.anchor
                    anchor.sameSlot(program) || program.guide && (anchor.couldBeCorrection(program) ||
                        it.program.couldBeCorrection(program))
                }) continue
                val added = DvrAiring(
                    program = program.withTransport(rule.program.channel), destination = destination, created = rule.created,
                    ruleIds = setOf(rule.id), independent = false,
                    original = movedFrom, previous = movedFrom,
                )
                byId[added.id] = revise(null, added, explicit)
                bySlot[program.slot] = added
            }
        }
        return copy(airings = byId.values.toList())
    }

    // Multiple reasons share one writer. Union the requested padding, then
    // recompute when a reason disappears. An explicit one-off edit wins.
    private fun DvrLibrary.revise(old: DvrAiring?, request: DvrAiring, explicit: Boolean = false): DvrAiring {
        val owners = rules.filter { it.id in request.ruleIds }
        val activeOwners = owners.filterNot { it.suspended }
        val offsets = buildList {
            if (request.independent) add(request.ownPadding ?: settings.padding)
            if (!request.exception) {
                for (rule in activeOwners) add(rule.padding ?: settings.padding)
            }
        }
        val padding = if (request.exception || request.ruleIds.isEmpty()) request.ownPadding else DvrPadding(
            offsets.maxOfOrNull { it.early } ?: 0, offsets.maxOfOrNull { it.late } ?: 0,
        )
        val minutes = padding ?: settings.padding
        val timed = if (request.immediate) request else request.copy(
            start = request.program.start - minutes.early * 60L,
            end = request.program.end + minutes.late * 60L,
            padding = padding,
        )
        if (timed == old) return old
        // A split or removal can leave the former shared slot with only
        // suspended reasons. It must wait for its own explicit reactivation.
        val paused = if (!timed.independent && activeOwners.isEmpty()) owners.firstOrNull() else null
        val tooLong = timed.end - timed.start !in 1..dvrMaxSeconds
        require(!explicit || !tooLong)
        val issue = when {
            timed.blocked -> timed.issue
            paused != null -> paused.issue.takeIf { it in suspensionIssues } ?: DvrIssue.Source
            tooLong -> DvrIssue.Timeout
            timed.issue == DvrIssue.Timeout -> DvrIssue.None
            else -> timed.issue
        }
        return timed.copy(
            revision = if (old == null) 1 else old.revision + 1,
            status = if (timed.blocked || paused != null || tooLong) DvrStatus.Attention else DvrStatus.Pending,
            issue = issue,
        )
    }
}
