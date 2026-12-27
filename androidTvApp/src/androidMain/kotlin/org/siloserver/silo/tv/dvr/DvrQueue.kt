package org.siloserver.silo.tv.dvr

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.XtreamConnections
import org.siloserver.silo.tv.ui.screens.livetv.liveTvHttpClient

private const val RESTART_GRACE_SECONDS = 60L

/** Recheck at dispatch, preflight, reservation and claim. A permission grant
 * never turns a sticky-only continuation into an ordinary scheduled start. */
internal fun DvrAiring.permitsTransfer(exact: Boolean, serviceRestart: Boolean, now: Long): Boolean = when {
    restartUntil != null -> serviceRestart && immediate && fixed && !allowSwitch && !hidden && !deletionPending &&
        status == DvrStatus.Pending && issue == DvrIssue.Interrupted && isDue(now) &&
        restartUntil <= end && restartUntil - now in 1..RESTART_GRACE_SECONDS && end - start in 1..dvrMaxSeconds
    !immediate -> exact
    else -> active || pending && issue in setOf(DvrIssue.None, DvrIssue.Conflict)
}

internal fun DvrAiring.needsWakeup(now: Long) = canArm && !immediate && restartUntil == null && end > now

/** The ticket delivered by Android must still refer to an eligible occurrence. Batch all
 * eligible alarms in the pre-roll, but a Record now request can start only its own manual job. */
internal fun dueRecordings(
    owners: Map<DvrOwner, DvrLibrary>,
    running: Set<String>,
    ticket: DvrTicket?,
    exact: Boolean,
    now: Long,
    serviceRestart: Boolean = false,
): List<Pair<DvrOwner, DvrAiring>> {
    if (ticket == null && !serviceRestart) return emptyList()
    val due = owners.flatMap { (owner, library) ->
        library.airings.filter {
            it.canArm && it.id !in running && it.start <= now + DVR_LEAD_SECONDS && it.end > now &&
                it.permitsTransfer(exact, serviceRestart && ticket == null, now) && when {
                    it.restartUntil != null -> library.recordings[it.id]?.id == it.id
                    it.immediate -> it.issue == DvrIssue.None && ticket?.matches(it) == true
                    else -> true
                }
        }.map { owner to it }
    }
    if (ticket != null && due.none { ticket.matches(it.second) }) return emptyList()
    return due.sortedWith { a, b -> dvrPriority.compare(a.second, b.second) }
}

/** Called inside DvrRuntime.serialize after a durable schedule edit. A pending timer is visible
 * as scheduled only once Android has accepted the next wake-up for this queue. */
internal fun DvrRuntime.reschedule(force: Boolean = false) {
    if (!recordingsEnabled.value) return
    val now = dvrNow()
    val owners = repository.owners()
    val eligible = sessions.forDispatch(owners)
    val queue = owners.associateWith { owner -> repository.read(owner).airings.filter { it.pending } }
    val byId = queue.values.flatten().associateBy { it.id }
    for (job in jobs.values) {
        job.checkClock()
        if (!job.claimed && byId[job.ticket.id]?.let { job.ticket.matches(it) && it.canArm } != true) {
            job.cancel(DvrIssue.Interrupted)
        }
    }
    val head = eligible.flatMap { owner ->
        queue.getValue(owner).filter {
            it.needsWakeup(now) && it.id !in jobs && sessions.canWakeAt(owner, it.start)
        }
    }.minWithOrNull(dvrPriority)
    val ready = alarms.arm(head, force)
    for (owner in owners) {
        repository.change(owner) { library ->
            library.copy(airings = library.airings.map { row ->
                when {
                    !row.pending || row.id in jobs -> row
                    row.end <= now -> row.outcome(library.recordings[row.id],
                        row.issue.takeUnless { it == DvrIssue.None } ?:
                            if (owner in eligible) DvrIssue.Late else DvrIssue.Authorization, false)
                    !row.canArm || row.immediate -> row
                    owner !in eligible || !sessions.canWakeAt(owner, row.start) -> row.copy(status = DvrStatus.Pending)
                    !ready -> row.copy(status = DvrStatus.Attention, issue = DvrIssue.Alarm)
                    row.issue == DvrIssue.GuideChange -> row.copy(status = DvrStatus.Attention)
                    else -> row.copy(status = DvrStatus.Scheduled,
                        issue = row.issue.takeUnless { it == DvrIssue.Alarm } ?: DvrIssue.None)
                }
            })
        }
    }
    scope.launch(Dispatchers.Main.immediate) {
        val warning = connections.warning.value ?: return@launch
        val ticket = warning.ticket
        if (warning.owner !in eligible || byId[ticket.id]?.let { ticket.matches(it) && it.canArm } != true) {
            connections.clear(ticket)
        }
    }
}

// Record now is an explicit foreground handoff. A rejected or revoked request cannot
// silently become a new scheduled start when the viewer next opens the app.
internal fun DvrAiring.handoffFailed(media: DvrRecording? = null): DvrAiring =
    if (immediate) outcome(media, DvrIssue.Busy, false)
    else copy(status = DvrStatus.Attention, issue = DvrIssue.Busy)

internal fun DvrAiring.recoverable() = active || immediate && pending && issue == DvrIssue.None && restartUntil == null

// An earlier application/receiver restore may finish before Android delivers
// the null service intent. Do not consume that continuation or renew its cap.
internal fun DvrLibrary.cleanHandoffs(running: Set<String>, starting: Set<DvrTicket>, now: Long) =
    copy(airings = airings.map { row ->
        when {
            !row.immediate || !row.pending || row.recoverable() || row.id in running || row.ticket in starting -> row
            row.restartUntil != null && recordings[row.id]?.id == row.id &&
                row.permitsTransfer(exact = false, serviceRestart = true, now = now) -> row
            else -> row.outcome(recordings[row.id], row.issue, false)
        }
    })

internal fun DvrLibrary.retireRestart(ticket: DvrTicket, reason: DvrIssue): DvrLibrary {
    val row = airing(ticket.id) ?: return this
    if (!ticket.matches(row) || !row.immediate || !row.pending || row.restartUntil == null) return this
    return replace(row.outcome(recordings[row.id], reason, false))
}

internal fun DvrLibrary.recoverOrphan(row: DvrAiring, recovered: DvrRecording, now: Long, exact: Boolean): DvrLibrary {
    if (airing(row.id) != row || !row.recoverable() || recovered.id != row.id) return this
    val before = recordings[row.id]
    // claim() persists the active status and its first checkpoint atomically.
    // A request interrupted on its way to the service never reached that point.
    val started = before?.id == row.id && (row.status == DvrStatus.Recording && row.issue == DvrIssue.None ||
        row.status == DvrStatus.Reconnecting && row.issue == DvrIssue.Network)
    val restart = row.immediate && !exact
    val result = when {
        row.status == DvrStatus.Finishing -> row.outcome(recovered, row.issue, row.issue == DvrIssue.None)
        row.end <= now || row.immediate && (!started || !row.isDue(now) || row.hidden || row.deletionPending) ->
            row.outcome(recovered, row.issue.takeIf { it == DvrIssue.Timeout } ?: DvrIssue.Interrupted, false)
        row.immediate && row.end - row.start !in 1..dvrMaxSeconds -> row.outcome(recovered, DvrIssue.Timeout, false)
        else -> row.copy(status = DvrStatus.Pending, revision = row.revision + 1, issue = DvrIssue.Interrupted,
            immediate = restart, fixed = true, allowSwitch = false,
            restartUntil = if (restart) minOf(row.end, now + RESTART_GRACE_SECONDS) else null)
    }
    val state = if (before == null && !recovered.hasParts && result.finished) this
        else index(recovered.copy(resumeMs = before?.resumeMs ?: 0))
    return state.replace(result)
}

// A coroutine delay uses elapsed time and cannot wake the device. The durable
// wall-clock cap is also checked on every restore if this process disappears.
private fun DvrRuntime.expireRestart(owner: DvrOwner, row: DvrAiring) {
    val until = row.restartUntil ?: return
    launch {
        delay((until * 1000 - System.currentTimeMillis()).coerceIn(0, RESTART_GRACE_SECONDS * 1000))
        serialize {
            if (recordingsEnabled.value && row.id !in jobs) repository.change(owner) { it.retireRestart(row.ticket, DvrIssue.Interrupted) }
        }
    }
}

// A simultaneous restore may finalize and compact a recording the moment
// the queue lock is released. Keep each active row and its original full
// checkpoint together across the potentially slow drive inspection.
internal fun DvrLibrary.orphaned(running: Set<String>, starting: Set<DvrTicket>) =
    airings.filter { it.recoverable() && it.id !in running && it.ticket !in starting }
        .map { it to (recordings[it.id] ?: DvrRecording(it.id)) }

internal suspend fun DvrRuntime.restore() = withContext(Dispatchers.IO) {
    if (!recordingsEnabled.value) return@withContext
    // Recover the tail of a TS extent before classifying it, but never hold the queue lock for a
    // removable drive. An edit or a second restore can supersede this snapshot.
    val owners = repository.owners()
    for (owner in owners) {
        val orphaned = serialize {
            if (!recordingsEnabled.value) return@serialize emptyList()
            val snapshot = repository.change(owner) { it.cleanHandoffs(jobs.keys, starting.keys, dvrNow()) }
            for (row in snapshot.airings) {
                if (row.pending && row.restartUntil != null && row.id !in jobs) expireRestart(owner, row)
            }
            snapshot.orphaned(jobs.keys, starting.keys)
        }
        for ((row, before) in orphaned) {
            if (!recordingsEnabled.value) return@withContext
            val recovered = storage.recover(row.destination, before)
            serialize {
                if (!recordingsEnabled.value || row.id in jobs || row.ticket in starting) return@serialize
                val saved = repository.change(owner) { it.recoverOrphan(row, recovered, dvrNow(), alarms.allowed) }
                saved.airing(row.id)?.takeIf { it.pending }?.let { expireRestart(owner, it) }
            }
        }
        serialize { if (recordingsEnabled.value) repository.change(owner) { DvrSchedule.expand(it, dvrNow()) } }
    }
    // Owner verification also restores background guide work for eligible rules.
    verifyOwners()
    serialize { reschedule(force = true) }
}

internal data class DvrImpact(val pending: Int, val active: Int, val rules: Int) {
    val any get() = pending + active + rules > 0
    operator fun plus(other: DvrImpact) = DvrImpact(pending + other.pending, active + other.active, rules + other.rules)
}

internal fun DvrRuntime.impact(match: (DvrOwner) -> Boolean, playlist: String? = null): DvrImpact {
    if (!hasDatabase) return DvrImpact(0, 0, 0)
    return repository.owners().filter(match).fold(DvrImpact(0, 0, 0)) { result, owner ->
        val library = repository.read(owner)
        val rows = library.airings.filter { playlist == null || it.channel.playlist == playlist }
        result + DvrImpact(rows.count { it.pending && (playlist == null || it.canArm) }, rows.count { it.active },
            library.rules.count { !it.suspended && (playlist == null || it.program.channel.playlist == playlist) })
    }
}

// Keep rules and pending timers intact. A Stop must survive process death during
// finalization, and neither a Record now handoff nor a sticky restart may resume.
internal fun DvrLibrary.pauseRecordings() = copy(airings = airings.map { row ->
    when {
        row.active && row.status != DvrStatus.Finishing ->
            row.copy(status = DvrStatus.Finishing, issue = DvrIssue.None)
        row.pending && (row.immediate || hasStarted(row)) ->
            row.outcome(recordings[row.id], DvrIssue.Interrupted, stopped = true)
        // Invalidate stale deliveries and pre-roll jobs, including those waiting
        // for a connection with a conflict warning. Preserve the warning itself.
        row.canArm -> row.copy(revision = row.revision + 1,
            status = if (row.status == DvrStatus.Scheduled) DvrStatus.Pending else row.status)
        else -> row
    }
})

internal fun DvrLibrary.suspendSchedules(issue: DvrIssue, playlist: String?, removed: Boolean): DvrLibrary {
    fun matches(channel: DvrChannel) = playlist == null || channel.playlist == playlist
    return copy(
        settings = if (removed) DvrSettings() else settings,
        rules = if (removed) emptyList() else rules.map {
            if (matches(it.program.channel)) it.copy(suspended = true, issue = issue) else it
        },
        airings = airings.mapNotNull { row ->
            when {
                !matches(row.channel) -> row
                row.immediate && row.active && row.status != DvrStatus.Finishing ->
                    row.copy(status = DvrStatus.Finishing, issue = issue, allowSwitch = false)
                !row.pending -> row
                row.immediate || removed && hasStarted(row) ->
                    row.outcome(recordings[row.id], issue, false)
                removed -> null
                row.issue == issue -> row
                else -> row.copy(status = DvrStatus.Attention, issue = issue, revision = row.revision + 1)
            }
        },
    )
}

/** Sign-out/removal forgets authorization and all future work, independently of saved media.
 * A disabled source or an unverified profile must be explicitly re-enabled, never silently remapped. */
internal fun DvrRuntime.suspendOwner(owner: DvrOwner, issue: DvrIssue, playlist: String? = null,
    removed: Boolean = false) {
    fun matches(channel: DvrChannel) = playlist == null || channel.playlist == playlist
    repository.change(owner) { it.suspendSchedules(issue, playlist, removed) }
    jobs.values.filter { it.owner == owner && matches(it.airing.channel) }.forEach { it.cancel(issue) }
    if (playlist == null && recordingsEnabled.value) DvrGuideWork.cancel(context, owner)
    if (removed) launch { withGrants { release() } }
}

internal suspend fun DvrRuntime.verifyOwners() {
    val authorized = serialize {
        // Stop unauthorized sockets even when the account index is unavailable or
        // a later disk write or WorkManager cancellation fails.
        jobs.values.filter { it.claimed && !sessions.canRecord(it.owner) }.forEach { it.cancel(DvrIssue.Authorization) }
        if (!hasDatabase || sessions.registry.stateLoadFailed) return@serialize emptyList<DvrOwner>()
        val accounts = sessions.registry.accounts.value
        repository.bindAccounts(accounts)
        for (owner in repository.owners()) {
            val account = accounts.firstOrNull(owner::belongsTo)
            val removed = account == null || account.cachedProfiles.isNotEmpty() &&
                account.cachedProfiles.none { owner.matches(account, it.id) }
            if (removed || !sessions.enabled || account.needsSignIn) {
                suspendOwner(owner, DvrIssue.Authorization, removed = removed)
            }
            // Do not reuse an earlier grant if this profile later gets another PIN.
            if (!removed && (account.needsSignIn ||
                    account.cachedProfiles.singleOrNull { owner.matches(account, it.id) }?.hasPin == false) &&
                repository.read(owner).settings.recordWhileLocked) {
                repository.change(owner) { it.copy(settings = it.settings.copy(recordWhileLocked = false)) }
            }
        }
        // Owner and PIN revocation must still take effect while recording is off.
        if (!recordingsEnabled.value) return@serialize emptyList()
        reschedule()
        repository.owners().filter { owner ->
            sessions.canRecord(owner) && repository.read(owner).let { state ->
                state.rules.any { !it.suspended } || state.airings.any { it.canArm && it.program.guide && !it.fixed }
            }
        }
    }
    // Refresh all eligible owners after a selection, including timers that
    // just regained access. Do not replace a worker already in flight.
    for (owner in authorized) launch { reconcileGuide(owner, refresh = false, passive = true) }
}

internal class DvrPreflight(
    val source: DvrSource,
    val counts: XtreamConnections,
    val store: LiveTvStore,
    val checkedAt: Long,
    val confirmation: DvrConnections.StartCheck?,
)

internal suspend fun DvrRuntime.sourceFor(store: LiveTvStore, channel: DvrChannel): DvrSource {
    val playlists = store.accountPlaylists()
    val item = playlists.firstOrNull { it.key == channel.playlist && it.enabled } ?: throw DvrFailure(DvrIssue.Source)
    val subscription = store.cachedSubscription(item)
    val source = DvrSource.resolve(playlists, channel, subscription?.limit) ?: throw DvrFailure(DvrIssue.Source)
    val catalog = store.cachedCatalog(item)?.lineup?.channels ?: store.cachedChannels(item.login)
    if (catalog == null || catalog.none { it.id == channel.id }) throw DvrFailure(DvrIssue.Channel)
    return source
}

internal suspend fun DvrRuntime.preflight(
    owner: DvrOwner,
    row: DvrAiring,
    assess: Boolean = false,
    serviceRestart: Boolean = false,
    startCheck: DvrConnections.StartCheck? = null,
    usage: suspend (DvrSource) -> XtreamConnections = DvrSource::usage,
    beforeChecks: suspend (DvrSource) -> Unit = {},
): DvrPreflight {
    if (!recordingsEnabled.value) throw DvrFailure(DvrIssue.Interrupted)
    val store = sessions.openForRecording(owner) ?: throw DvrFailure(DvrIssue.Authorization)
    if (!row.permitsTransfer(alarms.allowed, serviceRestart, dvrNow()))
        throw DvrFailure(if (row.immediate) DvrIssue.Interrupted else DvrIssue.Alarm)
    if (row.restartUntil != null && repository.read(owner).recordings[row.id]?.id != row.id)
        throw DvrFailure(DvrIssue.Interrupted)
    if (row.end - row.start !in 1..dvrMaxSeconds) throw DvrFailure(DvrIssue.Timeout)
    val source = sourceFor(store, row.channel)
    beforeChecks(source)
    fun checkSession() {
        if (!recordingsEnabled.value) throw DvrFailure(DvrIssue.Interrupted)
        if (!store.identityCurrent) throw kotlinx.coroutines.CancellationException("Recording account changed")
        if (!sessions.canRecord(owner)) throw DvrFailure(DvrIssue.Authorization)
    }
    checkSession()
    val need = repository.read(owner).estimate(row, dvrNow(), otherLibraries(owner)).minimum
    val checked = storage.check(row.destination, need)
    if (checked.issue != DvrIssue.None) throw DvrFailure(checked.issue)
    checkSession()
    // Get fresh usage after a potentially slow rendition check. The final
    // reservation is still serialized with the current set of local players.
    if (assess && row.channel.hls) {
        val issue = DvrCapture(storage, liveTvHttpClient()).assessHls(source.provider.streamUrl(row.channel.live, true))
        if (issue != DvrIssue.None) throw DvrFailure(issue)
        checkSession()
    }
    val confirmed = if (startCheck != null && !assess && !serviceRestart) {
        withContext(Dispatchers.Main.immediate) { startCheck.forStart(owner, row, source) }
    } else null
    val counts = confirmed ?: usage(source)
    val checkedAt = SystemClock.elapsedRealtime()
    checkSession()
    if (!store.isCurrent(source.playlist)) throw DvrFailure(DvrIssue.Authorization)
    return DvrPreflight(source, counts, store, checkedAt, startCheck.takeIf { confirmed != null })
}
