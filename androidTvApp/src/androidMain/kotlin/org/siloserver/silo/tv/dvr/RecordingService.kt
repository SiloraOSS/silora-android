package org.siloserver.silo.tv.dvr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.tv.R
import org.siloserver.silo.updates.UpdatePlayback

/** A silent, bounded transfer owner shared by simultaneous recordings. The notification never
 * exposes program titles to another profile. No player, display lock or activity is involved. */
class RecordingService : Service() {
    private val scope = MainScope()
    private val running = mutableSetOf<DvrJob>()
    private var protection: Closeable? = null
    private var nextStart: Job? = null
    private var deliveries = 0
    private var lastStart = 0
    @Volatile private var timedOut = false

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promote() {
        val channel = "tv_recordings"
        val label = getString(R.string.dvr_recordings)
        if (Build.VERSION.SDK_INT >= 26) {
            checkNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(
                NotificationChannel(channel, label, NotificationManager.IMPORTANCE_LOW),
            )
        }
        val notification = NotificationCompat.Builder(this, channel)
            .setContentTitle(label)
            .setContentText(getString(R.string.dvr_transfer))
            .setSmallIcon(R.drawable.silo_mark)
            .setSilent(true)
            .setOngoing(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, 7411, notification, type)
        if (protection == null) protection = UpdatePlayback.trackRecording()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        val ticket = DvrTicket.read(intent)
        // Only Android's null START_STICKY delivery is a restart. A malformed
        // explicit command has no right to take over an interrupted capture.
        if (intent != null && ticket == null) {
            stopIfIdle()
            return START_NOT_STICKY
        }
        val runtime = DvrRuntime.current
        if (runtime?.recordingsEnabled?.value != true) {
            finishHandoff(ticket)
            stopIfIdle()
            return START_NOT_STICKY
        }
        try {
            check(!timedOut)
            promote()
        } catch (_: RuntimeException) {
            finishHandoff(ticket)
            runtime.launch {
                serialize {
                    if (!recordingsEnabled.value) return@serialize
                    ticket?.let(starting::remove)
                    if (ticket == null) endRestarts(if (timedOut) DvrIssue.Timeout else DvrIssue.Busy)
                    for (owner in repository.owners()) {
                        val row = ticket?.let { repository.read(owner).airing(it.id) } ?: continue
                        if (row.pending && ticket.matches(row)) repository.change(owner) {
                            it.replace(row.handoffFailed(it.recordings[row.id]))
                        }
                    }
                    reschedule()
                }
            }
            stopIfIdle()
            return START_NOT_STICKY
        }
        dispatch(runtime, ticket, handoff = true, serviceRestart = intent == null)
        return START_STICKY
    }

    // Android may defer a second allow-while-idle alarm for several minutes. While a
    // recording already owns a bounded CPU lock, also deliver the next pre-roll here.
    // The exact alarm remains armed for process death. Never keep the service alive to wait.
    private fun watchNext(runtime: DvrRuntime) {
        if (nextStart != null) return
        nextStart = scope.launch {
            runtime.alarms.upcoming.collectLatest { head ->
                if (head == null) return@collectLatest
                delay(head.atMillis - System.currentTimeMillis())
                if (running.isNotEmpty() && runtime.alarms.upcoming.value == head) {
                    dispatch(runtime, head.ticket, handoff = false)
                }
            }
        }
    }

    private fun DvrRuntime.endRestarts(reason: DvrIssue) {
        for (owner in repository.owners()) {
            val waiting = repository.read(owner).airings.filter { it.restartUntil != null && it.pending && it.id !in jobs }
            if (waiting.isNotEmpty()) repository.change(owner) { state ->
                waiting.fold(state) { saved, row -> saved.retireRestart(row.ticket, reason) }
            }
        }
    }

    private fun dispatch(runtime: DvrRuntime, ticket: DvrTicket?, handoff: Boolean, serviceRestart: Boolean = false) {
        deliveries++
        scope.launch {
            val accepted = mutableListOf<DvrJob>()
            try {
                if (serviceRestart) withContext(Dispatchers.IO) { runtime.restore() }
                val batch = runtime.serialize {
                    if (!recordingsEnabled.value) return@serialize emptyList()
                    val startCheck = ticket?.let(starting::remove)
                    if (timedOut) {
                        endRestarts(DvrIssue.Timeout)
                        return@serialize emptyList()
                    }
                    val now = dvrNow()
                    val due = dueRecordings(sessions.forDispatch(repository.owners()).associateWith(repository::read),
                        jobs.keys, ticket, alarms.allowed, now, serviceRestart = serviceRestart)
                    if (due.isEmpty()) {
                        // The head can expire, move, or be cancelled during a cold handoff.
                        // Its alarm has already been consumed, so re-arm the next valid head.
                        reschedule(force = true)
                        return@serialize emptyList()
                    }
                    for ((owner, row) in due) {
                        val task = DvrJob(this, owner, row, serviceRestart = serviceRestart && row.restartUntil != null,
                            startCheck = startCheck.takeIf { ticket == row.ticket })
                        jobs[row.id] = task
                        accepted.add(task)
                    }
                    try {
                        reschedule()
                    } catch (error: Exception) {
                        // Every accepted job must reach its finalizer, even if scheduling
                        // the next alarm fails. Finish will retry the remaining queue.
                        android.util.Log.w("SiloraDvr", "Queue update failed: ${error.javaClass.simpleName}")
                    }
                    accepted.toList()
                }
                for (task in batch) {
                    if (timedOut) task.cancel(DvrIssue.Timeout)
                    running.add(task)
                    watchNext(runtime)
                    // Acquire each capture lock before finally releases the alarm handoff.
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            task.run()
                        } finally {
                            running.remove(task)
                            stopIfIdle()
                        }
                    }
                    accepted.remove(task)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                android.util.Log.w("SiloraDvr", "Start failed: ${error.javaClass.simpleName}")
            } finally {
                // The service can disappear after serialized admission but
                // before the main dispatcher receives the jobs. Retire those
                // tickets so a pending continuation cannot outlive the service.
                for (task in accepted) {
                    task.cancel(if (timedOut) DvrIssue.Timeout else DvrIssue.Interrupted)
                    runtime.launch { task.run() }
                }
                deliveries--
                if (handoff) finishHandoff(ticket)
                stopIfIdle()
            }
        }
    }

    private fun stopIfIdle() {
        if (running.isNotEmpty() || deliveries > 0) return
        if (stopSelfResult(lastStart)) {
            nextStart?.cancel()
            nextStart = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            protection?.close()
            protection = null
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        timedOut = true
        running.forEach { it.cancel(DvrIssue.Timeout) }
        val expired = running.map { it.owner to it.ticket }
        DvrRuntime.current?.launch {
            serialize {
                endRestarts(DvrIssue.Timeout)
                for ((owner, ticket) in expired) {
                    val row = repository.read(owner).airing(ticket.id) ?: continue
                    if (ticket.matches(row) && row.immediate && row.active && row.status != DvrStatus.Finishing) {
                        repository.change(owner) {
                            it.replace(row.copy(status = DvrStatus.Finishing, issue = DvrIssue.Timeout))
                        }
                    }
                }
            }
        }
        // Android grants only a brief grace period after the shared dataSync budget is exhausted.
        scope.launch { delay(2_000); stopSelf() }
    }

    override fun onDestroy() {
        running.forEach { it.cancel(DvrIssue.Interrupted) }
        scope.cancel()
        protection?.close()
        protection = null
        super.onDestroy()
    }
}
