package org.siloserver.silo.tv.dvr

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.tv.ui.screens.livetv.liveTvHttpClient

/** One authorized screen visit. The controller can be discarded with the screen. Only the
 * foreground service owns a writer. All editor and library operations re-check this identity. */
internal class DvrController private constructor(
    val runtime: DvrRuntime,
    val owner: DvrOwner,
    private val store: LiveTvStore,
    private val aliases: Map<String, Set<String>>,
    override val library: StateFlow<DvrLibrary>,
) : DvrControls {
    private val context get() = runtime.context
    private val guide = runtime.guide(store)
    val current get() = store.identityCurrent && runtime.sessions.current(owner)
    override fun overlap(a: DvrAiring, b: DvrAiring): Boolean =
        a.overlaps(b) && (a.channel.playlist == b.channel.playlist || b.channel.playlist in aliases[a.channel.playlist].orEmpty())

    override val alarmAccess get() = runtime.alarms.allowed
    override val pickerAvailable get() = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        .resolveActivity(context.packageManager)?.packageName?.let { it != "com.android.tv.frameworkpackagestubs" } == true

    override fun openAlarmSettings() {
        if (Build.VERSION.SDK_INT < 31 || !current) return
        val action = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null))
        runCatching { context.startActivity(action.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure {
            val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, action.data)
            try {
                context.startActivity(details.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: RuntimeException) {
                // Some TV firmware provides neither screen. The timer remains unarmed.
            }
        }
    }

    private suspend fun change(block: suspend () -> DvrIssue) = withContext(Dispatchers.IO) {
        if (!current) return@withContext DvrIssue.Authorization
        try {
            block()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: DvrFailure) {
            failure.issue
        } catch (_: IllegalArgumentException) {
            DvrIssue.Invalid
        } catch (_: Exception) {
            DvrIssue.Storage
        }
    }

    override suspend fun persist(uri: Uri) = change { runtime.withGrants { pick(uri) } }
    override fun abandon(uri: Uri) { runtime.launch { withGrants { release(uri.toString()) } } }

    override suspend fun space(destination: DvrDestination) = withContext(Dispatchers.IO) {
        if (current) runtime.storage.check(destination) else DvrSpace(null, DvrIssue.Authorization)
    }

    override suspend fun channels() = guide.channels()
    override suspend fun search(query: String) = guide.search(query, dvrNow())
    override suspend fun updateGuide(playlist: String) = change {
        val issue = guide.update(playlist)
        runtime.reconcileGuide(owner, false)
        issue
    }

    private suspend fun edit(
        refresh: Boolean = true,
        transform: (DvrLibrary) -> DvrLibrary,
    ): DvrIssue {
        val result = runtime.serialize {
            if (!current) return@serialize DvrIssue.Authorization
            repository.change(owner, transform)
            reschedule()
            DvrIssue.None
        }
        if (refresh && result == DvrIssue.None) runtime.launch { reconcileGuide(owner, false) }
        return result
    }

    override suspend fun settings(settings: DvrSettings) = change {
        val destination = requireNotNull(settings.destination)
        val checked = space(destination)
        if (checked.issue != DvrIssue.None) return@change checked.issue
        val result = edit { DvrSchedule.settings(it, settings, dvrNow()) }
        runtime.withGrants { release(destination.tree) }
        result
    }

    private suspend fun assess(channel: DvrChannel): DvrSource {
        val source = runtime.sourceFor(store, channel)
        if (channel.hls) {
            val issue = DvrCapture(runtime.storage, liveTvHttpClient()).assessHls(source.provider.streamUrl(channel.live, true))
            if (issue != DvrIssue.None) throw DvrFailure(issue)
        }
        return source
    }

    private suspend fun preview(
        channel: DvrChannel? = null,
        rule: DvrRule? = null,
        candidate: DvrAiring? = null,
        propose: suspend (DvrLibrary) -> DvrLibrary,
    ): DvrReview = withContext(Dispatchers.IO) {
        if (!current) return@withContext DvrReview(issue = DvrIssue.Authorization)
        try {
            val before = library.value
            val updated = propose(before)
            val destination = candidate?.destination ?: requireNotNull(updated.settings.destination)
            val source = channel?.let { assess(it) }
            val now = dvrNow()
            val old = before.airings.associateBy { it.id }
            val proposed = updated.airings.filter { row ->
                (row.pending || row.active) && when {
                    rule != null -> rule.id in row.ruleIds
                    candidate != null -> row.id == candidate.id || row.program.sameSlot(candidate.program)
                    else -> old[row.id] != row
                }
            }.sortedBy { it.start }
            val overlaps = updated.airings.filter { row ->
                (row.active || row.canArm) && proposed.any {
                    it.id != row.id && overlap(row, it)
                }
            }.sortedBy { it.start }
            val estimate = proposed.firstOrNull()?.let { updated.estimate(it, now) }
            val checked = runtime.storage.check(destination, estimate?.minimum ?: 0)
            val immediate = candidate?.takeIf { it.immediate && !it.active }
            val admission = if (source != null && immediate != null && checked.issue == DvrIssue.None) {
                val usage = source.usage()
                withContext(Dispatchers.Main.immediate) { runtime.connections.admission(source, usage, immediate) }
            } else null
            val effective = updated.rules.firstOrNull { it.id == rule?.id }
            DvrReview(proposed, overlaps, estimate?.display, checked.available,
                if (admission?.blocked == true) DvrIssue.Conflict else checked.issue, admission?.willSwitch == true,
                autoGuide = source != null && store.updatePolicy(source.playlist).guideHours > 0,
                through = effective?.through, changed = proposed.size)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: DvrFailure) {
            DvrReview(issue = failure.issue)
        } catch (_: IllegalArgumentException) {
            DvrReview(issue = DvrIssue.Invalid)
        } catch (_: Exception) {
            DvrReview(issue = DvrIssue.Network)
        }
    }

    override suspend fun review(airing: DvrAiring) = preview(airing.channel, candidate = airing) {
        if (airing.active) it.replace(airing) else DvrSchedule.save(it, airing, dvrNow())
    }

    override suspend fun review(rule: DvrRule) = preview(rule.program.channel, rule = rule) {
        DvrSchedule.saveRule(it, rule, if (rule.series) guide.programs(rule.program.channel, dvrNow()) else emptyList(), dvrNow())
    }

    override suspend fun review(settings: DvrSettings) = preview { DvrSchedule.settings(it, settings, dvrNow()) }

    override suspend fun save(airing: DvrAiring) = change {
        if (!airing.immediate && !alarmAccess) return@change DvrIssue.Alarm
        val before = library.value
        require(airing.destination == before.settings.destination)
        val planned = DvrSchedule.save(before, airing, dvrNow())
        val row = planned.requestMatch(airing)
            ?: return@change DvrIssue.Invalid
        if (row.finished) return@change DvrIssue.Invalid
        if (row.active || airing.immediate && planned === before) return@change DvrIssue.None
        if (airing.immediate) {
            val ready = runtime.preflight(owner, row, assess = true)
            val admission = withContext(Dispatchers.Main.immediate) {
                runtime.connections.admission(ready.source, ready.counts, row)
            }
            if (admission.blocked || admission.willSwitch && !airing.allowSwitch) return@change DvrIssue.Conflict
        } else {
            assess(row.channel)
            val checked = runtime.storage.check(row.destination, planned.estimate(row, dvrNow()).minimum)
            if (checked.issue != DvrIssue.None) return@change checked.issue
        }
        val result = runtime.serialize {
            if (!current) return@serialize DvrIssue.Authorization
            val saved = repository.change(owner) { state ->
                // A refresh, edit or skip can win while network and storage checks are in flight.
                // Compare the actual slot as well as the proposed id, which may have been collapsed.
                fun DvrLibrary.match() = airings.filter { item ->
                    item.id == airing.id || item.program.sameSlot(airing.program)
                }
                require(state.settings == before.settings && state.match() == before.match())
                DvrSchedule.save(state, airing, dvrNow())
            }.airing(row.id) ?: return@serialize DvrIssue.Invalid
            if (airing.immediate && saved.pending && starting.add(saved.ticket)) {
                if (!context.beginRecording(saved.ticket)) {
                    starting.remove(saved.ticket)
                    repository.change(owner) { it.replace(saved.handoffFailed()) }
                    reschedule()
                    return@serialize DvrIssue.Busy
                }
            }
            reschedule()
            if (repository.read(owner).airing(row.id)?.issue == DvrIssue.Alarm) DvrIssue.Alarm else DvrIssue.None
        }
        if (result == DvrIssue.None) runtime.launch { reconcileGuide(owner, false) }
        result
    }

    override suspend fun save(rule: DvrRule) = change {
        if (!alarmAccess) return@change DvrIssue.Alarm
        val before = library.value
        val previous = before.rules.find { it.id == rule.id }
        val checked = space(requireNotNull(before.settings.destination))
        if (checked.issue != DvrIssue.None) return@change checked.issue
        assess(rule.program.channel)
        val programs = if (rule.series) guide.programs(rule.program.channel, dvrNow()) else emptyList()
        edit {
            require(it.settings == before.settings && it.rules.find { existing -> existing.id == rule.id } == previous)
            DvrSchedule.saveRule(it, rule, programs, dvrNow())
        }
    }

    override suspend fun skip(id: String) = change { edit { DvrSchedule.skip(it, id) } }
    override suspend fun stopRule(id: String) = change { edit { DvrSchedule.stopRule(it, id) } }

    override suspend fun extend(id: String, end: Long) = change {
        val original = requireNotNull(library.value.airing(id))
        require(original.active && end > original.end && end - original.start <= dvrMaxSeconds)
        val extended = original.copy(end = end)
        val checked = runtime.storage.check(original.destination, library.value.estimate(extended, dvrNow()).minimum)
        if (checked.issue != DvrIssue.None) return@change checked.issue
        runtime.serialize {
            val job = jobs[id] ?: return@serialize DvrIssue.Invalid
            val active = repository.read(owner).airing(id)
            if (!current || active != original || active.status == DvrStatus.Finishing) return@serialize DvrIssue.Invalid
            repository.change(owner) { it.replace(extended) }
            job.extend(end)
            DvrIssue.None
        }
    }

    override suspend fun stop(id: String) = change {
        runtime.serialize {
            val job = jobs[id]?.takeIf { it.owner == owner } ?: return@serialize DvrIssue.Invalid
            val row = repository.read(owner).airing(id)?.takeIf { it.active } ?: return@serialize DvrIssue.Invalid
            if (!current) return@serialize DvrIssue.Authorization
            repository.change(owner) { it.replace(row.copy(status = DvrStatus.Finishing, issue = DvrIssue.None)) }
            job.cancel(DvrIssue.None)
            DvrIssue.None
        }
    }

    override suspend fun delete(id: String) = change {
        val before = library.value
        val row = requireNotNull(before.airing(id))
        require(row.finished && !row.hidden)
        val media = before.recordings[id]
        if (media != null && !media.playable && runtime.storage.recover(row.destination, media).playable) {
            validate(id)
            return@change DvrIssue.Interrupted
        }
        if (!current) return@change DvrIssue.Authorization
        if (media != null) {
            // The folder picker can be revoked mid-delete. Keep the original media index
            // and a durable retry action even when only some files have been removed.
            val marked = edit(false) { state ->
                require(state.airing(id) == row && state.recordings[id]?.parts == media.parts)
                state.replace(row.copy(deletionPending = true))
            }
            if (marked != DvrIssue.None) return@change marked
            if (!current) return@change DvrIssue.Authorization
            if (!runtime.storage.delete(row.destination, media)) return@change DvrIssue.Delete
        }
        val result = edit(false) { DvrSchedule.dismiss(it, id) }
        runtime.withGrants { release() }
        result
    }

    override suspend fun validate(id: String) = change {
        val state = library.value
        val row = requireNotNull(state.airing(id))
        val existing = state.recordings[id] ?: return@change space(row.destination).issue
        // A storage or permission error can mask an unpublished tail. Never let Dismiss
        // discard a recovered fragment even if the original index contained zero bytes.
        val media = if (row.finished && !row.deletionPending && (!existing.playable || row.issue in setOf(DvrIssue.Drive, DvrIssue.Interrupted)))
            runtime.storage.recover(row.destination, existing) else existing
        val result = if (!row.active && !media.playable) space(row.destination).issue
            else runtime.storage.validate(row.destination, media)
        if (result == DvrIssue.None && media != existing) {
            edit(false) {
                if (it.airing(id) == row) it.index(media).replace(row.outcome(media, row.issue, false)) else it
            }
        }
        result
    }

    override suspend fun retry(id: String) = change {
        val row = requireNotNull(library.value.airing(id))
        require(row.pending && !row.immediate && row.end > dvrNow())
        if (!alarmAccess) return@change DvrIssue.Alarm
        assess(row.channel)
        val checked = space(row.destination)
        if (checked.issue != DvrIssue.None) return@change checked.issue
        edit {
            require(it.airing(id) == row)
            it.replace(row.copy(issue = DvrIssue.None, status = DvrStatus.Pending, revision = row.revision + 1))
        }
    }

    private val lastResume = java.util.concurrent.ConcurrentHashMap<String, Any>()

    fun resume(id: String, position: Long) {
        val update = Any()
        lastResume[id] = update
        runtime.launch {
            repository.change(owner) { state ->
                if (!lastResume.remove(id, update) || !current) return@change state
                val media = state.recordings[id] ?: return@change state
                state.index(media.copy(resumeMs = position.coerceIn(0, media.durationMs)))
            }
        }
    }

    companion object {
        suspend fun open(store: LiveTvStore): DvrController? = withContext(Dispatchers.IO) {
            val runtime = DvrRuntime.current ?: return@withContext null
            val owner = runtime.attach(store) ?: return@withContext null
            val library = runtime.repository.observe(owner)
            if (!store.identityCurrent) return@withContext null
            val aliases = try {
                DvrSource.aliases(store.playlists())
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // A broken or absent provider must not hide the local library.
                emptyMap()
            }
            DvrController(runtime, owner, store, aliases, library)
        }
    }
}
