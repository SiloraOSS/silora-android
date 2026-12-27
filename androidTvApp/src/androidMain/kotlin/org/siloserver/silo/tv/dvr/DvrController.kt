package org.siloserver.silo.tv.dvr

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.snapshotFlow
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.XtreamConnections
import org.siloserver.silo.tv.ui.screens.livetv.hasLiveFolderPicker
import org.siloserver.silo.tv.ui.screens.livetv.liveTvHttpClient

/** One authorized screen visit. The controller can be discarded with the screen. Only the
 * foreground service owns a writer. All editor and library operations re-check this identity. */
internal class DvrController private constructor(
    val runtime: DvrRuntime,
    val owner: DvrOwner,
    private val store: LiveTvStore,
    initialAliases: Map<String, Set<String>>,
    override val library: StateFlow<DvrLibrary>,
) : DvrControls {
    private val context get() = runtime.context
    private val guide = runtime.guide(store)
    val current get() = store.identityCurrent && runtime.sessions.current(owner)
    override val recordingsEnabled get() = runtime.recordingsEnabled
    private val available get() = recordingsEnabled.value && current

    override suspend fun hasRecordingPlans() = runtime.serialize {
        current && recordingsEnabled.value && impact({ true }).any
    }

    override suspend fun setRecordingsEnabled(enabled: Boolean) = runtime.serialize {
        if (!current) DvrIssue.Authorization else applyRecordingPreference(enabled)
    }

    private val aliasUpdates = Mutex()
    private val memberships = MutableStateFlow(initialAliases)
    override val aliases = memberships.asStateFlow()

    private suspend fun reloadPlaylists() = aliasUpdates.withLock {
        if (!available) throw DvrFailure(DvrIssue.Authorization)
        val playlists = store.playlists()
        val groups = DvrSource.aliases(playlists)
        if (!available) throw DvrFailure(DvrIssue.Authorization)
        memberships.value = groups
        playlists
    }

    suspend fun refreshAliases() = withContext(Dispatchers.IO) {
        try {
            if (available) reloadPlaylists()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Keep the last known grouping while offline. A review or save
            // must successfully read the current playlists independently.
        }
    }

    private fun revision(playlist: LivePlaylist?) =
        playlist?.let { runtime.refreshes.revision(store, it, PlaylistUpdate.Guide) }

    override fun guideVersion(channel: DvrChannel) = flow {
        if (!available) return@flow
        val playlist = store.playlists().firstOrNull { it.key == channel.playlist }
        emitAll(snapshotFlow { revision(playlist) ?: 0L })
    }.catch { error ->
        if (error is CancellationException) throw error
        emit(0L)
    }.flowOn(Dispatchers.IO)

    override val alarmAccess get() = runtime.alarms.allowed
    override val pinProtected get() = runtime.sessions.pinProtected(owner)
    override val pickerAvailable get() = context.hasLiveFolderPicker()

    override fun openAlarmSettings() {
        if (Build.VERSION.SDK_INT < 31 || !available) return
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
        if (!available) return@withContext DvrIssue.Authorization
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
        if (available) runtime.storage.check(destination) else DvrSpace(null, DvrIssue.Authorization)
    }

    override suspend fun channels() = if (available) guide.channels() else emptyList()
    override suspend fun currentTransport(channel: DvrChannel) = withContext(Dispatchers.IO) {
        val source = reloadPlaylists().firstOrNull { it.enabled && it.key == channel.playlist }
        // Only change the format of this exact subscription. The review
        // must still find the channel and check the rendition before save.
        if (source == null) channel else channel.copy(hls = source.transport == LiveTransport.Hls)
    }
    override suspend fun search(query: String) = if (available) guide.search(query, dvrNow()) else emptyList()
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
            if (!available) return@serialize DvrIssue.Authorization
            repository.change(owner, transform)
            reschedule()
            DvrIssue.None
        }
        if (refresh && result == DvrIssue.None) runtime.launch { reconcileGuide(owner, false) }
        return result
    }

    private fun snapshot(token: DvrReviewToken?): DvrLibrary = library.value.also {
        if (token != null && !token.matches(it, aliases.value)) throw DvrFailure(DvrIssue.ReviewChanged)
    }

    // Re-read aliases after any slow account, guide or folder checks. Carry
    // only the reviewed schedule across the final serialized write.
    private suspend fun confirmation(
        token: DvrReviewToken?,
        before: DvrLibrary,
        planned: DvrLibrary,
        playlist: LivePlaylist? = null,
    ): DvrReviewToken {
        reloadPlaylists()
        val groups = aliases.value
        val version = revision(playlist)
        val guard = token ?: DvrReviewToken(before, planned, groups, version)
        guard.checked(before, groups, version) { planned }
        return guard
    }

    override suspend fun settings(settings: DvrSettings, token: DvrReviewToken?) = change {
        val before = snapshot(token)
        if (token == null && before.settings.destination != null && settings != before.settings)
            return@change DvrIssue.ReviewChanged
        val enabling = settings.recordWhileLocked && !before.settings.recordWhileLocked
        if (enabling && !runtime.sessions.canEnableLockedRecording(owner)) return@change DvrIssue.Authorization
        // Padding and profile permission are independent of selecting a folder.
        // Never turn the suggested internal folder into an implicit choice.
        if (settings.destination == null && before.settings.destination == null && token != null) {
            return@change edit(refresh = false) { state ->
                if (enabling && !runtime.sessions.unlockedPin(owner)) throw DvrFailure(DvrIssue.Authorization)
                token.checked(state, aliases.value, null) { DvrSchedule.settings(it, settings, dvrNow()) }
            }
        }
        val destination = requireNotNull(settings.destination)
        // A disconnected USB drive cannot veto a privacy change. Never move
        // timers, retry a failed airing or change the folder on this path.
        if (token != null && settings.onlyRevokesPermission(before.settings)) {
            return@change edit(refresh = false) { state ->
                token.checked(state, aliases.value, null) { it.copy(settings = settings) }
            }
        }
        val now = dvrNow()
        val planned = DvrSchedule.settings(before, settings, now)
        // Direct first-run setup cannot silently move an existing timer.
        if (token == null && planned.airings != before.airings) return@change DvrIssue.ReviewChanged
        val estimate = planned.estimate(planned.reviewAirings(before), destination, now, runtime.otherLibraries(owner))
        val checked = runtime.storage.check(destination, estimate.minimum)
        if (checked.issue != DvrIssue.None) return@change checked.issue
        val guard = confirmation(token, before, planned)
        val result = edit { state ->
            if (enabling && !runtime.sessions.unlockedPin(owner)) throw DvrFailure(DvrIssue.Authorization)
            guard.checked(state, aliases.value, null) { DvrSchedule.settings(it, settings, dvrNow()) }
        }
        if (result == DvrIssue.None) runtime.withGrants { release(destination.tree) }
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
        if (!available) return@withContext DvrReview(issue = DvrIssue.Authorization)
        try {
            val before = library.value
            val playlists = reloadPlaylists()
            val groups = aliases.value
            val guideSource = if (rule?.series == true || candidate?.program?.guide == true && !candidate.active)
                playlists.firstOrNull { it.key == channel?.playlist } else null
            val version = revision(guideSource)
            val updated = propose(before)
            val destination = candidate?.destination ?: requireNotNull(updated.settings.destination)
            // Extending an active recording keeps the same reader. Never
            // open another manifest session just to review a later stop.
            val source = channel?.takeUnless { candidate?.active == true }?.let { assess(it) }
            val now = dvrNow()
            val proposed = updated.reviewAirings(before, candidate, rule)
            val overlaps = updated.airings.filter { row ->
                (row.active || row.canArm) && proposed.any {
                    it.id != row.id && row.sharesConnection(it, groups)
                }
            }.sortedBy { it.start }
            // Only the current profile's rows and estimates can leave this
            // controller. Other profiles can affect admission and one hint.
            val others = if (proposed.isEmpty()) emptyList() else runtime.otherLibraries(owner)
            val estimate = updated.estimate(proposed, destination, now)
            val minimum = if (others.isEmpty()) estimate.minimum
                else updated.estimate(proposed, destination, now, others).minimum
            val limits = playlists.associate { it.key to it.verifiedConnections }
            val conflict = updated.otherProfileConflict(proposed, others, groups, limits, now)
            val checked = runtime.storage.check(destination, minimum)
            val immediate = candidate?.takeIf { it.immediate && !it.active }
            val admission = if (source != null && immediate != null && checked.issue == DvrIssue.None &&
                withContext(Dispatchers.Main.immediate) { runtime.connections.needsReview(source, immediate, owner) }) {
                val usage = source.usage()
                withContext(Dispatchers.Main.immediate) {
                    runtime.connections.admission(source, usage, immediate, owner = owner)
                }
            } else null
            val effective = updated.rules.firstOrNull { it.id == rule?.id }
            val automatic = source != null && store.updatePolicy(source.playlist).guideHours > 0
            val token = DvrReviewToken(before, updated, groups, version, admission?.willSwitch == true)
            if (!available) return@withContext DvrReview(issue = DvrIssue.Authorization)
            if (!token.matches(library.value, aliases.value) || revision(guideSource) != version)
                return@withContext DvrReview(issue = DvrIssue.ReviewChanged)
            DvrReview(proposed, overlaps, estimate.display.takeIf { proposed.isNotEmpty() }, checked.available,
                if (admission?.blocked == true) DvrIssue.Conflict else checked.issue, admission?.willSwitch == true,
                autoGuide = automatic, through = effective?.through, changed = proposed.size,
                minimumBytes = estimate.minimum, token = token, otherProfileConflict = conflict)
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

    private suspend fun listing(before: DvrLibrary, airing: DvrAiring): DvrGuideSnapshot? {
        if (!before.followsListing(airing)) return null
        val single = DvrLibrary(before.settings, airings = listOf(airing))
        return try {
            guide.load(single, dvrNow(), refresh = false)
        } catch (_: IOException) {
            // Missing guide data is not evidence that the selected listing
            // was removed. The separate source and storage checks still run.
            null
        }
    }

    override suspend fun review(airing: DvrAiring) = preview(airing.channel, candidate = airing) {
        if (airing.active) it.replace(airing) else it.planAiring(airing, listing(it, airing), dvrNow())
    }

    override suspend fun review(rule: DvrRule) = preview(rule.program.channel, rule = rule) {
        DvrSchedule.saveRule(it, rule, if (rule.series) guide.programs(rule.program.channel, dvrNow()) else emptyList(), dvrNow())
    }

    override suspend fun review(settings: DvrSettings): DvrReview {
        val before = library.value
        if (settings.onlyRevokesPermission(before.settings) ||
            settings.destination == null && before.settings.destination == null) {
            if (!available) return DvrReview(issue = DvrIssue.Authorization)
            return DvrReview(token = DvrReviewToken(before, before.copy(settings = settings), aliases.value))
        }
        return preview { DvrSchedule.settings(it, settings, dvrNow()) }
    }

    override suspend fun save(airing: DvrAiring, token: DvrReviewToken?) = change {
        if (!airing.immediate && !alarmAccess) return@change DvrIssue.Alarm
        val before = snapshot(token)
        require(airing.destination == before.settings.destination)
        val guideSnapshot = listing(before, airing)
        val planned = before.planAiring(airing, guideSnapshot, dvrNow())
        val row = planned.requestMatch(airing)
            ?: return@change DvrIssue.Invalid
        if (row.finished) return@change DvrIssue.Invalid
        if (row.active || airing.immediate && planned === before) return@change DvrIssue.None
        var startCheck: DvrConnections.StartCheck? = null
        val source = if (airing.immediate) {
            // Snapshot before the account call. A viewer appearing while it
            // runs cannot safely be subtracted from the returned total.
            var pending: ((XtreamConnections, Long) -> DvrConnections.StartCheck)? = null
            val ready = runtime.preflight(owner, row, assess = true, usage = { resolved ->
                // Storage and source checks have passed. A same-channel preview
                // would otherwise force two back-to-back account requests.
                val released = withContext(Dispatchers.Main.immediate) {
                    if (!available) throw DvrFailure(DvrIssue.Authorization)
                    if (token != null) {
                        token.checked(library.value, aliases.value,
                            revision(resolved.playlist.takeIf { airing.program.guide })) { planned }
                        runtime.connections.releaseMatchingPreview(owner, row, resolved)
                    } else false
                }
                if (released) delay(350)
                pending = withContext(Dispatchers.Main.immediate) {
                    if (!available) throw DvrFailure(DvrIssue.Authorization)
                    runtime.connections.startCheck(owner, row, resolved)
                }
                val counts = resolved.usage()
                // As with a service handoff, a provider can still count the
                // closing socket. Never infer a free slot by subtracting it.
                if (released && (counts.active ?: 0) >= resolved.limit(counts)) {
                    delay(450)
                    if (!available || !store.isCurrent(resolved.playlist)) throw DvrFailure(DvrIssue.Authorization)
                    resolved.usage()
                } else counts
            })
            val admission = withContext(Dispatchers.Main.immediate) {
                startCheck = pending?.invoke(ready.counts, ready.checkedAt)
                runtime.connections.admission(ready.source, ready.counts, row, owner = owner)
            }
            if (admission.blocked || admission.willSwitch && !airing.allowSwitch) return@change DvrIssue.Conflict
            ready.source
        } else {
            val checkedSource = assess(row.channel)
            val checked = runtime.storage.check(row.destination, planned.estimate(row, dvrNow(), runtime.otherLibraries(owner)).minimum)
            if (checked.issue != DvrIssue.None) return@change checked.issue
            checkedSource
        }
        val playlist = source.playlist.takeIf { airing.program.guide }
        val guard = confirmation(token, before, planned, playlist)
        val result = runtime.serialize {
            if (!available) return@serialize DvrIssue.Authorization
            val saved = repository.change(owner) { state ->
                guard.checked(state, aliases.value, revision(playlist)) {
                    it.planAiring(airing, guideSnapshot, dvrNow())
                }
            }.airing(row.id) ?: return@serialize DvrIssue.Invalid
            if (airing.immediate && saved.pending && saved.ticket !in starting) {
                starting[saved.ticket] = startCheck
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

    override suspend fun save(rule: DvrRule, token: DvrReviewToken?) = change {
        if (!alarmAccess) return@change DvrIssue.Alarm
        val before = snapshot(token)
        val destination = requireNotNull(before.settings.destination)
        val playlist = assess(rule.program.channel).playlist.takeIf { rule.series }
        val programs = if (rule.series) guide.programs(rule.program.channel, dvrNow()) else emptyList()
        val now = dvrNow()
        val planned = DvrSchedule.saveRule(before, rule, programs, now)
        val estimate = planned.estimate(planned.reviewAirings(before, rule = rule), destination, now, runtime.otherLibraries(owner))
        val checked = runtime.storage.check(destination, estimate.minimum)
        if (checked.issue != DvrIssue.None) return@change checked.issue
        val guard = confirmation(token, before, planned, playlist)
        edit { state ->
            guard.checked(state, aliases.value, revision(playlist)) {
                DvrSchedule.saveRule(it, rule, programs, dvrNow())
            }
        }
    }

    override suspend fun skip(id: String) = change { edit { DvrSchedule.skip(it, id) } }
    override suspend fun stopRule(id: String) = change { edit { DvrSchedule.stopRule(it, id) } }

    override suspend fun extend(id: String, end: Long, token: DvrReviewToken?) = change {
        val before = snapshot(token)
        val original = requireNotNull(before.airing(id))
        require(original.active && end > original.end && end - original.start <= dvrMaxSeconds)
        val extended = original.copy(end = end)
        val checked = runtime.storage.check(original.destination, before.estimate(extended, dvrNow(), runtime.otherLibraries(owner)).minimum)
        if (checked.issue != DvrIssue.None) return@change checked.issue
        val guard = confirmation(token, before, before.replace(extended))
        runtime.serialize {
            val job = jobs[id] ?: return@serialize DvrIssue.Invalid
            if (!available || job.owner != owner || original.status == DvrStatus.Finishing) return@serialize DvrIssue.Invalid
            repository.change(owner) { state ->
                guard.checked(state, aliases.value, null) { it.replace(extended) }
            }
            job.extend(end)
            DvrIssue.None
        }
    }

    override suspend fun stop(id: String) = change {
        runtime.serialize {
            val job = jobs[id]?.takeIf { it.owner == owner } ?: return@serialize DvrIssue.Invalid
            val row = repository.read(owner).airing(id)?.takeIf { it.active } ?: return@serialize DvrIssue.Invalid
            if (!available) return@serialize DvrIssue.Authorization
            repository.change(owner) { it.replace(row.copy(status = DvrStatus.Finishing, issue = DvrIssue.None)) }
            job.cancel(DvrIssue.None)
            DvrIssue.None
        }
    }

    override suspend fun delete(id: String) = change {
        val before = library.value
        val row = requireNotNull(before.airing(id))
        require(row.finished && !row.hidden)
        // Deletion always checks the entire stored index, including any
        // damaged suffix which was excluded from the playback view.
        val media = runtime.repository.media(owner, id)
        if (media == null && id in before.recordings) return@change DvrIssue.Storage
        if (media != null && !media.playable && runtime.storage.recover(row.destination, media).playable) {
            validate(id)
            return@change DvrIssue.Interrupted
        }
        if (!available) return@change DvrIssue.Authorization
        if (media != null) {
            // The folder picker can be revoked mid-delete. Keep the original media index
            // and a durable retry action even when only some files have been removed.
            val marked = edit(false) { state ->
                val latest = state.recordings[id]
                require(state.airing(id) == row && latest?.copy(resumeMs = media.resumeMs) == media.compact())
                state.replace(row.copy(deletionPending = true))
            }
            if (marked != DvrIssue.None) return@change marked
            if (!available) return@change DvrIssue.Authorization
            if (!runtime.storage.delete(row.destination, media)) return@change DvrIssue.Delete
        }
        val result = edit(false) { DvrSchedule.dismiss(it, id) }
        runtime.withGrants { release() }
        result
    }

    override suspend fun inspect(id: String): DvrCheckedMedia {
        var readable: DvrRecording? = null
        var damaged = false
        val result = change {
            val row = requireNotNull(library.value.airing(id))
            val existing = runtime.repository.media(owner, id) ?: return@change space(row.destination).issue
            // A storage or permission error can mask an unpublished tail. Never let Dismiss
            // discard a recovered fragment even if the original index contained zero bytes.
            val media = if (row.finished && !row.deletionPending &&
                (!existing.playable || row.issue in setOf(DvrIssue.Drive, DvrIssue.Interrupted)))
                runtime.storage.recover(row.destination, existing) else existing
            if (!row.active && !media.playable) return@change space(row.destination).issue
            val check = runtime.storage.inspect(row.destination, media)
            if (check.issue == DvrIssue.None && media != existing) {
                val saved = edit(false) {
                    if (it.airing(id) == row) it.index(media).replace(row.outcome(media, row.issue, false)) else it
                }
                if (saved != DvrIssue.None) return@change saved
            }
            if (!available) return@change DvrIssue.Authorization
            damaged = row.finished && check.issue in setOf(DvrIssue.Storage, DvrIssue.Invalid)
            readable = when {
                check.issue == DvrIssue.None -> media
                damaged && check.readableParts > 0 -> media.copy(parts = media.parts.take(check.readableParts))
                else -> null
            }
            check.issue
        }
        return DvrCheckedMedia(result, readable, damaged)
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
                if (!lastResume.remove(id, update) || !available) return@change state
                val media = state.recordings[id] ?: return@change state
                state.index(media.copy(resumeMs = position.coerceIn(0, media.durationMs)))
            }
        }
    }

    companion object {
        suspend fun open(store: LiveTvStore, runtime: DvrRuntime? = DvrRuntime.current): DvrController? = withContext(Dispatchers.IO) {
            if (runtime == null) return@withContext null
            val owner = runtime.attach(store) ?: return@withContext null
            val library = runtime.repository.observe(owner)
            if (runtime.recordingsEnabled.value && library.value.recordings.values.any { it.summary?.partCount == -1 }) {
                runtime.launch { repository.backfill(owner) { recordingsEnabled.value } }
            }
            if (!store.identityCurrent) return@withContext null
            val aliases = if (!runtime.recordingsEnabled.value) emptyMap() else try {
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
