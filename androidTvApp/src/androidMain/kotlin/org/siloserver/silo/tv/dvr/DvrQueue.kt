package org.siloserver.silo.tv.dvr

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.ProviderFailure
import org.siloserver.silo.common.livetv.ProviderProblem
import org.siloserver.silo.common.livetv.XtreamConnections
import org.siloserver.silo.tv.ui.screens.livetv.liveTvHttpClient

/** The ticket delivered by Android must still refer to an eligible occurrence. Batch all
 * eligible alarms in the pre-roll, but a Record now request can start only its own manual job. */
internal fun dueRecordings(
    owners: Map<DvrOwner, DvrLibrary>,
    running: Set<String>,
    ticket: DvrTicket?,
    exact: Boolean,
    now: Long,
): List<Pair<DvrOwner, DvrAiring>> {
    val due = owners.flatMap { (owner, library) ->
        library.airings.filter {
            it.canArm && it.id !in running && it.start <= now + DVR_LEAD_SECONDS && it.end > now &&
                (if (it.immediate) ticket?.matches(it) == true else exact)
        }.map { owner to it }
    }
    if (ticket != null && due.none { ticket.matches(it.second) }) return emptyList()
    return due.sortedWith { a, b -> dvrPriority.compare(a.second, b.second) }
}

/** Called inside DvrRuntime.serialize after a durable schedule edit. A pending timer is visible
 * as scheduled only once Android has accepted the next wake-up for this queue. */
internal fun DvrRuntime.reschedule(force: Boolean = false) {
    val now = dvrNow()
    val owners = repository.owners()
    val queue = owners.flatMap { owner -> repository.read(owner).airings.filter { it.pending } }
    val byId = queue.associateBy { it.id }
    for (job in jobs.values) {
        job.checkClock()
        if (!job.claimed && byId[job.ticket.id]?.let { job.ticket.matches(it) && it.canArm } != true) {
            job.cancel(DvrIssue.Interrupted)
        }
    }
    val head = queue.filter { it.canArm && it.end > now && !it.immediate && it.id !in jobs }
        .minWithOrNull(dvrPriority)
    val ready = alarms.arm(head, force)
    for (owner in owners) {
        repository.change(owner) { library ->
            library.copy(airings = library.airings.map { row ->
                when {
                    !row.pending || row.id in jobs -> row
                    row.end <= now -> row.outcome(library.recordings[row.id],
                        row.issue.takeUnless { it == DvrIssue.None } ?: DvrIssue.Late, false)
                    !row.canArm || row.immediate -> row
                    !ready -> row.copy(status = DvrStatus.Attention, issue = DvrIssue.Alarm)
                    row.issue == DvrIssue.GuideChange -> row.copy(status = DvrStatus.Attention)
                    else -> row.copy(status = DvrStatus.Scheduled,
                        issue = row.issue.takeUnless { it == DvrIssue.Alarm } ?: DvrIssue.None)
                }
            })
        }
    }
    scope.launch(Dispatchers.Main.immediate) {
        val ticket = connections.warning.value?.airing?.ticket ?: return@launch
        if (byId[ticket.id]?.let { ticket.matches(it) && it.canArm } != true) connections.clear(ticket)
    }
}

// Record now is an explicit foreground handoff. A rejected or revoked request cannot
// silently become a new scheduled start when the viewer next opens the app.
internal fun DvrAiring.handoffFailed(media: DvrRecording? = null): DvrAiring =
    if (immediate) outcome(media, DvrIssue.Busy, false)
    else copy(status = DvrStatus.Attention, issue = DvrIssue.Busy)

internal fun DvrAiring.recoverable() = active || immediate && pending && issue == DvrIssue.None

// A simultaneous restore may finalize and compact a recording the moment
// the queue lock is released. Keep each active row and its original full
// checkpoint together across the potentially slow drive inspection.
internal fun DvrLibrary.orphaned(running: Set<String>, starting: Set<DvrTicket>) =
    airings.filter { it.recoverable() && it.id !in running && it.ticket !in starting }
        .map { it to (recordings[it.id] ?: DvrRecording(it.id)) }

internal suspend fun DvrRuntime.restore() = withContext(Dispatchers.IO) {
    // Recover the tail of a TS extent before classifying it, but never hold the queue lock for a
    // removable drive. An edit or a second restore can supersede this snapshot.
    val owners = repository.owners()
    for (owner in owners) {
        val orphaned = serialize {
            val snapshot = repository.change(owner) { state ->
                // Older interrupted handoffs may still be in the pending queue. A blocked
                // immediate item has no alarm. Leave it visible as a failed attempt.
                state.copy(airings = state.airings.map { row ->
                    if (row.immediate && row.pending && !row.recoverable() && row.id !in jobs && row.ticket !in starting)
                        row.outcome(state.recordings[row.id], row.issue, false)
                    else row
                })
            }
            snapshot.orphaned(jobs.keys, starting)
        }
        for ((row, before) in orphaned) {
            val recovered = storage.recover(row.destination, before)
            serialize {
                if (row.id in jobs || row.ticket in starting) return@serialize
                repository.change(owner) { state ->
                    if (state.airing(row.id) != row) return@change state
                    val result = if (row.end <= dvrNow() || row.status == DvrStatus.Finishing) {
                        row.outcome(recovered, DvrIssue.Interrupted, row.status == DvrStatus.Finishing && row.issue == DvrIssue.None)
                    } else {
                        row.copy(status = DvrStatus.Pending, revision = row.revision + 1, issue = DvrIssue.Interrupted,
                            immediate = false, fixed = true)
                    }
                    state.index(recovered.copy(resumeMs = state.recordings[row.id]?.resumeMs ?: 0)).replace(result)
                }
            }
        }
        serialize { repository.change(owner) { DvrSchedule.expand(it, dvrNow()) } }
    }
    // Owner verification also restores background guide work for eligible rules.
    verifyOwners()
    serialize { reschedule(force = true) }
}

internal data class DvrImpact(val pending: Int, val active: Int, val rules: Int) {
    val any get() = pending + active + rules > 0
    operator fun plus(other: DvrImpact) = DvrImpact(pending + other.pending, active + other.active, rules + other.rules)
}

internal fun DvrRuntime.impact(match: (DvrOwner) -> Boolean, playlist: String? = null): DvrImpact =
    repository.owners().filter(match).fold(DvrImpact(0, 0, 0)) { result, owner ->
        val library = repository.read(owner)
        val rows = library.airings.filter { playlist == null || it.channel.playlist == playlist }
        result + DvrImpact(rows.count { it.pending && (playlist == null || it.canArm) }, rows.count { it.active },
            library.rules.count { !it.suspended && (playlist == null || it.program.channel.playlist == playlist) })
    }

internal fun DvrLibrary.suspendSchedules(issue: DvrIssue, playlist: String?, removed: Boolean): DvrLibrary {
    fun matches(channel: DvrChannel) = playlist == null || channel.playlist == playlist
    return copy(
        settings = if (removed) DvrSettings() else settings,
        rules = if (removed) emptyList() else rules.map {
            if (matches(it.program.channel)) it.copy(suspended = true, issue = issue) else it
        },
        airings = airings.mapNotNull { row ->
            when {
                !matches(row.channel) || !row.pending -> row
                row.immediate || removed && hasStarted(row) -> row.outcome(recordings[row.id], issue, false)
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
    if (playlist == null) DvrGuideWork.cancel(context, owner)
    if (removed) launch { withGrants { release() } }
}

internal suspend fun DvrRuntime.verifyOwners() {
    val authorized = serialize {
        // Stop unauthorized sockets even when the account index is unavailable or
        // a later disk write or WorkManager cancellation fails.
        jobs.values.filter { it.claimed && !sessions.current(it.owner) }.forEach { it.cancel(DvrIssue.Authorization) }
        if (!context.noBackupFilesDir.resolve("tv-dvr.db").exists() || sessions.registry.stateLoadFailed) return@serialize emptyList<DvrOwner>()
        val accounts = sessions.registry.accounts.value
        repository.bindAccounts(accounts)
        for (owner in repository.owners()) {
            val account = accounts.firstOrNull(owner::belongsTo)
            val removed = account == null || account.cachedProfiles.isNotEmpty() &&
                account.cachedProfiles.none { owner.matches(account, it.id) }
            if (removed || !sessions.enabled || account.needsSignIn) {
                suspendOwner(owner, DvrIssue.Authorization, removed = removed)
            }
        }
        reschedule()
        repository.owners().filter { owner ->
            sessions.current(owner) && repository.read(owner).let { state ->
                state.rules.any { !it.suspended } || state.airings.any { it.canArm && it.program.guide && !it.fixed }
            }
        }
    }
    // A worker due while a different profile was active cannot use its credentials.
    // Restore guide coverage on return without replacing a worker already in flight.
    for (owner in authorized) launch { reconcileGuide(owner, refresh = false, passive = true) }
}

internal class DvrPreflight(val source: DvrSource, val counts: XtreamConnections, val store: LiveTvStore)

internal suspend fun DvrRuntime.sourceFor(store: LiveTvStore, channel: DvrChannel): DvrSource {
    val playlists = store.playlists()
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
    beforeChecks: suspend (DvrSource) -> Unit = {},
): DvrPreflight {
    val store = sessions.open(owner) ?: throw DvrFailure(DvrIssue.Authorization)
    if (!row.immediate && !alarms.allowed) throw DvrFailure(DvrIssue.Alarm)
    if (row.end - row.start !in 1..dvrMaxSeconds) throw DvrFailure(DvrIssue.Timeout)
    val source = sourceFor(store, row.channel)
    beforeChecks(source)
    val need = repository.read(owner).estimate(row, dvrNow()).minimum
    val checked = storage.check(row.destination, need)
    if (checked.issue != DvrIssue.None) throw DvrFailure(checked.issue)
    // Get fresh usage after a potentially slow rendition check. The final
    // reservation is still serialized with the current set of local players.
    if (assess && row.channel.hls) {
        val issue = DvrCapture(storage, liveTvHttpClient()).assessHls(source.provider.streamUrl(row.channel.live, true))
        if (issue != DvrIssue.None) throw DvrFailure(issue)
    }
    val counts = try {
        source.usage()
    } catch (failure: ProviderFailure) {
        throw DvrFailure(when (failure.problem) {
            ProviderProblem.LOGIN -> DvrIssue.Login
            ProviderProblem.FORMAT -> DvrIssue.Unsupported
            else -> DvrIssue.Network
        })
    }
    if (!store.identityCurrent || !store.isCurrent(source.playlist)) throw DvrFailure(DvrIssue.Authorization)
    return DvrPreflight(source, counts, store)
}
