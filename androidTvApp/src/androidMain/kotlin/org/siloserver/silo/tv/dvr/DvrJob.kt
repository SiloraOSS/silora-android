package org.siloserver.silo.tv.dvr

import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.tv.ui.screens.livetv.liveTvHttpClient

// The viewer approved the original handoff only. A sticky restart must have
// a genuinely free connection, even if someone is now on the same channel.
internal fun DvrAiring.mayReleaseViewer(alreadyReleased: Boolean) = !alreadyReleased && restartUntil == null

/** Count successive failures, not outages over the lifetime of a show. A
 * new socket, a blocked read or a fast download of old HLS segments do not
 * establish recovery on their own. Each attempt must earn a fresh budget. */
internal class DvrRetryBackoff(private var hasFootage: Boolean = false) {
    private var failures = 0

    fun nextDelayMs(elapsedMs: Long = 0, recordedMs: Long = 0): Long? {
        if (recordedMs > 0) hasFootage = true
        if (elapsedMs >= 30_000 && recordedMs >= 30_000) failures = 0
        // A failed tune should release the slot promptly. Once a show is
        // underway, allow slower recovery from a longer provider outage.
        // Every wait is still clipped to the recording deadline by waitFor.
        if (!hasFootage && failures >= 3) return null
        val delay = delays.getOrNull(failures) ?: return null
        failures++
        return delay
    }

    private companion object {
        val delays = longArrayOf(2_000, 4_000, 8_000, 15_000, 30_000, 30_000, 30_000)
    }
}

/** Exactly one service-owned job for each accepted ticket. No callbacks from a retired writer
 * may update a newer attempt. Wall-clock changes cannot extend a running transfer. */
internal class DvrJob(
    private val runtime: DvrRuntime,
    val owner: DvrOwner,
    val airing: DvrAiring,
    private val serviceRestart: Boolean = false,
    private var startCheck: DvrConnections.StartCheck? = null,
) {
    val ticket = airing.ticket
    @Volatile var claimed = false
        private set
    @Volatile private var deferStart = false
    @Volatile private var cancelled: DvrIssue? = null
    @Volatile private var capture: DvrCapture? = null
    @Volatile private var accountCheck: Job? = null
    @Volatile private var lock: PowerManager.WakeLock? = null
    private val baseline = SystemClock.elapsedRealtime() - System.currentTimeMillis()
    private val begin = baseline + airing.start * 1000
    @Volatile private var deadline = baseline + airing.end * 1000
    private val remaining get() = deadline - SystemClock.elapsedRealtime()
    private val ready get() = runtime.recordingsEnabled.value && cancelled == null && remaining > 0
    private val repository get() = runtime.repository
    private val http by lazy { liveTvHttpClient() }

    @Synchronized
    fun cancel(reason: DvrIssue) {
        if (cancelled == null) cancelled = reason
        accountCheck?.cancel()
        capture?.cancel()
    }

    private suspend fun usage(source: DvrSource) = coroutineScope {
        accountCheck = coroutineContext[Job]
        try {
            if (!ready) throw DvrFailure(DvrIssue.Interrupted)
            source.usage()
        } finally {
            accountCheck = null
        }
    }

    // An alarm may already have delivered its pre-roll when the user changes the clock.
    // Before claim, abandon that elapsed-time baseline and dispatch from the new wall time.
    // Once claimed the original monotonic deadline is binding, except for a confirmed extension.
    fun checkClock() {
        if (!claimed && !airing.immediate && kotlin.math.abs(SystemClock.elapsedRealtime() - System.currentTimeMillis() - baseline) > 1_500) {
            deferStart = true
            cancel(DvrIssue.Interrupted)
        }
    }

    @Synchronized
    fun extend(end: Long) {
        deadline = baseline + end * 1000
        lock?.acquire(remaining.coerceAtLeast(1) + 30_000)
    }

    private fun current(): DvrAiring? = repository.read(owner).airing(ticket.id)?.takeIf(ticket::matches)

    private fun canBegin(row: DvrAiring) = row.permitsTransfer(runtime.alarms.allowed, serviceRestart, dvrNow())

    private suspend fun waitFor(ms: Long, released: (() -> Boolean)? = null) {
        val until = SystemClock.elapsedRealtime() + ms
        while (ready && released?.invoke() != true) {
            val delayMs = minOf(remaining, until - SystemClock.elapsedRealtime(), 500L)
            if (delayMs <= 0) break
            delay(delayMs)
        }
    }

    /** Cancel even a blocked socket at the deadline and keep the CPU lock bounded independently. */
    suspend fun run() {
        var result = DvrIssue.Interrupted
        try {
            if (cancelled != null) return
            lock = runtime.context.recordingLock("capture", remaining.coerceIn(1, (dvrMaxSeconds + 15) * 1000) + 30_000)
            result = withContext(Dispatchers.IO) {
                val deadlineJob = launch {
                    while (isActive && ready) {
                        if (claimed && !runtime.sessions.canRecord(owner)) {
                            this@DvrJob.cancel(DvrIssue.Authorization)
                            break
                        }
                        delay(remaining.coerceIn(1L, 1_000L))
                    }
                    accountCheck?.cancel()
                    capture?.cancel()
                }
                try {
                    record()
                } finally {
                    deadlineJob.cancel()
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: DvrFailure) {
            result = failure.issue
        } catch (error: Exception) {
            android.util.Log.w("SiloraDvr", "Recording ended: ${error.javaClass.simpleName}")
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                try {
                    finish(cancelled ?: result)
                } catch (error: Exception) {
                    android.util.Log.w("SiloraDvr", "Recovery required: ${error.javaClass.simpleName}")
                } finally {
                    lock.releaseSafely()
                    lock = null
                }
            }
        }
    }

    private suspend fun record(): DvrIssue {
        val retries = DvrRetryBackoff(repository.read(owner).recordings[ticket.id]?.playable == true)
        var result = DvrIssue.Late
        var released = false
        var checkHls = false
        var checkedClosingSocket = false
        var conflicts = 0
        // Give a cold process time to initialize and validate its destination before airtime.
        waitFor(begin - SystemClock.elapsedRealtime() - 3_000)
        while (ready) {
            val row = current() ?: return DvrIssue.Interrupted
            if (!claimed && !row.canArm) return DvrIssue.Interrupted
            val generation = runtime.sessions.generation
            val preflight = try {
                val initial = startCheck
                startCheck = null
                runtime.preflight(owner, row, assess = checkHls, serviceRestart = serviceRestart,
                    startCheck = initial, usage = ::usage) { source ->
                    // Resolve aliases first, then wait for higher-priority jobs without polling
                    // the provider or writing fresh probes every time through this loop.
                    while (ready && !claimed && runtime.serialize {
                            jobs.values.any { other ->
                                other !== this@DvrJob && !other.claimed && other.ready &&
                                    other.airing.channel.playlist in source.aliases &&
                                    dvrPriority.compare(other.airing, row) < 0
                            }
                        }) waitFor(350)
                    // Capacity and storage can change during pre-roll. Get both at airtime.
                    if (!claimed) waitFor(begin - SystemClock.elapsedRealtime())
                    checkClock()
                    if (!ready || current() == null) throw DvrFailure(DvrIssue.Interrupted)
                }.also {
                    if (!it.store.isCurrent(it.source.playlist)) return DvrIssue.Source
                }
            } catch (cancel: CancellationException) {
                // A profile change during pre-roll invalidates the account
                // snapshot. Reopen it only if this owner can still record.
                currentCoroutineContext().ensureActive()
                if (!ready) return cancelled ?: DvrIssue.ProviderCheck
                if (generation == runtime.sessions.generation) throw cancel
                if (!runtime.sessions.canRecord(owner)) return DvrIssue.Authorization
                continue
            } catch (failure: DvrFailure) {
                if (failure.issue != DvrIssue.Network && failure.issue != DvrIssue.ProviderCheck) return failure.issue
                result = failure.issue
                waitFor(retries.nextDelayMs() ?: return result)
                continue
            }
            checkClock()
            if (!ready || current() == null) break
            if (!claimed && !canBegin(row)) return if (row.immediate) DvrIssue.Interrupted else DvrIssue.Alarm
            // If we are about to displace anyone, verify storage *after* a potentially
            // slow account request too. A detached drive must leave the viewer alone.
            if (withContext(Dispatchers.Main.immediate) { runtime.connections.hasViewers() }) {
                val need = repository.read(owner).estimate(row, dvrNow(), runtime.otherLibraries(owner)).minimum
                val issue = runtime.storage.check(row.destination, need).issue
                if (issue != DvrIssue.None) return issue
            }
            var writerReleased: (() -> Boolean)? = null
            var closingSocket = false
            val decision = withContext(Dispatchers.Main.immediate) {
                // Slow storage can outlive the confirmation, or a viewer can
                // retune. Revalidate on the same main-thread turn as reserve.
                val confirmation = preflight.confirmation
                if (!preflight.store.identityCurrent ||
                    confirmation != null && confirmation.forStart(owner, row, preflight.source) == null) null
                else if (!ready || !runtime.sessions.canRecord(owner) ||
                    !claimed && !canBegin(row)) DvrDecision.Declined
                else runtime.connections.reserve(owner, row, preflight.source, preflight.counts,
                    row.mayReleaseViewer(released), checkHls).also {
                    if (it == DvrDecision.Full && !claimed) {
                        writerReleased = runtime.connections.watchRelease(preflight.source)
                        closingSocket = runtime.connections.justReleased(preflight.source)
                    }
                }
            } ?: continue
            checkHls = false
            when (decision) {
                DvrDecision.Acquired -> Unit
                DvrDecision.Declined -> return DvrIssue.Conflict
                DvrDecision.CheckHls -> {
                    // A provider may change its rendition after the timer
                    // was saved. Check exactly at handoff. A failure must
                    // never interrupt the viewer, even after a late tune.
                    checkHls = true
                    continue
                }
                DvrDecision.Warn -> {
                    waitFor(950)
                    continue
                }
                DvrDecision.Released -> {
                    released = true
                    waitFor(350)
                    continue
                }
                DvrDecision.Full -> {
                    if (claimed || row.restartUntil != null) {
                        // A closed socket may still count at the provider on either
                        // kind of recovery. Never wait without a bound.
                        result = DvrIssue.Conflict
                        waitFor(retries.nextDelayMs() ?: return result)
                        continue
                    }
                    if (row.immediate && (!released || conflicts >= 3)) return DvrIssue.Conflict
                    result = DvrIssue.Conflict
                    if ((closingSocket || released) && !checkedClosingSocket) {
                        // One short drain interval after a viewer or writer closes.
                        // If still full, use the normal bounded backoff.
                        checkedClosingSocket = true
                        waitFor(450)
                        continue
                    }
                    markConflict()
                    // A local recording ended. Recheck the account promptly, still
                    // requiring fresh capacity before opening any stream.
                    waitFor(minOf(30_000L, 2_000L shl minOf(conflicts++, 4)), writerReleased)
                    if (writerReleased?.invoke() == true) conflicts = 0
                    continue
                }
            }
            if (!ready || !claim()) return DvrIssue.Interrupted
            val stream = DvrCapture(runtime.storage, http)
            capture = stream
            if (!ready || !runtime.sessions.canRecord(owner)) {
                stream.cancel()
                return DvrIssue.Authorization
            }
            if (!preflight.store.identityCurrent) {
                stream.cancel()
                capture = null
                // The provider may have filled up between reservation and
                // claim. Revalidate this closed lease without a new handoff.
                if (!holdForRetry()) return DvrIssue.Conflict
                released = true
                continue
            }
            val source = preflight.source
            val media = repository.read(owner).recordings[row.id] ?: DvrRecording(row.id)
            val openedAt = SystemClock.elapsedRealtime()
            result = stream.run(row, media, source.provider.streamUrl(row.channel.live, row.channel.hls), ::publish)
            capture = null
            if (!ready || result != DvrIssue.Network) break
            val elapsed = SystemClock.elapsedRealtime() - openedAt
            val saved = repository.read(owner).recordings[row.id] ?: break
            val retryDelay = retries.nextDelayMs(elapsed, saved.durationMs - media.durationMs) ?: break
            if (!holdForRetry()) return DvrIssue.Conflict
            released = true
            waitFor(retryDelay)
        }
        return result
    }

    // A local reservation with no socket must pass fresh admission
    // before connecting. A retry can never displace another viewer.
    private suspend fun holdForRetry(): Boolean {
        updateStatus(DvrStatus.Reconnecting, DvrIssue.Network)
        return withContext(Dispatchers.Main.immediate) { runtime.connections.suspendForRetry(ticket) }
    }

    private suspend fun markConflict() = runtime.serialize {
        val row = current() ?: return@serialize
        if (row.pending && row.canArm) repository.change(owner) {
            it.replace(row.copy(status = DvrStatus.Attention, issue = DvrIssue.Conflict))
        }
    }

    private suspend fun claim(): Boolean = runtime.serialize {
        val row = current() ?: return@serialize false
        if (jobs[row.id] !== this@DvrJob || !ready || !sessions.canRecord(owner)) return@serialize false
        if (if (claimed) !row.active else !row.canArm || !canBegin(row)) return@serialize false
        if (row.restartUntil != null && repository.read(owner).recordings[row.id]?.id != row.id) return@serialize false
        repository.change(owner) { library ->
            library.replace(row.copy(status = DvrStatus.Recording, issue = DvrIssue.None, restartUntil = null))
                .index(library.recordings[row.id] ?: DvrRecording(row.id))
        }
        claimed = true
        true
    }

    private fun publish(media: DvrRecording) {
        repository.change(owner) { library ->
            val row = library.airing(ticket.id)
            if (row == null || !ticket.matches(row) || !row.active) throw DvrFailure(DvrIssue.Interrupted)
            library.index(media.copy(resumeMs = library.recordings[row.id]?.resumeMs ?: 0))
        }
    }

    private fun updateStatus(status: DvrStatus, issue: DvrIssue) {
        repository.change(owner) { library ->
            val row = library.airing(ticket.id)
            if (row == null || !ticket.matches(row) || !row.active || row.status == DvrStatus.Finishing) library
            else library.replace(row.copy(status = status, issue = issue))
        }
    }

    private suspend fun finish(issue: DvrIssue) {
        capture?.cancel()
        withContext(Dispatchers.Main.immediate) {
            runtime.connections.relinquish(ticket)
            runtime.connections.clear(ticket)
        }
        runtime.serialize {
            if (jobs[ticket.id] !== this@DvrJob) return@serialize
            jobs.remove(ticket.id)
            if (deferStart && !claimed) {
                reschedule(force = true)
                return@serialize
            }
            val row = current()
            if (row != null && (row.active || row.canArm)) {
                repository.change(owner) { library ->
                    val media = library.recordings[row.id]
                    val final = when {
                        !claimed && !row.immediate && row.end > dvrNow() &&
                            issue in setOf(DvrIssue.Authorization, DvrIssue.Source, DvrIssue.Channel, DvrIssue.Alarm) ->
                            row.copy(status = DvrStatus.Attention, issue = issue)
                        else -> row.outcome(media, issue, cancelled == DvrIssue.None)
                    }
                    library.replace(final)
                }
            }
            reschedule()
        }
    }
}
