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
        if (protection == null) protection = UpdatePlayback.track { true }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        val ticket = DvrTicket.read(intent)
        val runtime = DvrRuntime.current
        try {
            checkNotNull(runtime)
            promote()
        } catch (_: RuntimeException) {
            finishHandoff(ticket)
            runtime?.launch {
                serialize {
                    ticket?.let(starting::remove)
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
        dispatch(runtime, ticket, handoff = true)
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

    private fun dispatch(runtime: DvrRuntime, ticket: DvrTicket?, handoff: Boolean) {
        deliveries++
        scope.launch {
            try {
                if (ticket == null) withContext(Dispatchers.IO) { runtime.restore() }
                val batch = runtime.serialize {
                    ticket?.let(starting::remove)
                    val now = dvrNow()
                    val due = dueRecordings(repository.owners().associateWith(repository::read),
                        jobs.keys, ticket, alarms.allowed, now)
                    if (due.isEmpty()) {
                        // The head can expire, move, or be cancelled during a cold handoff.
                        // Its alarm has already been consumed, so re-arm the next valid head.
                        reschedule(force = true)
                        return@serialize emptyList()
                    }
                    val accepted = due.map { (owner, row) ->
                        DvrJob(this, owner, row).also { jobs[row.id] = it }
                    }
                    try {
                        reschedule()
                    } catch (error: Exception) {
                        // Every accepted job must reach its finalizer, even if scheduling
                        // the next alarm fails. Finish will retry the remaining queue.
                        android.util.Log.w("SiloraDvr", "Queue update failed: ${error.javaClass.simpleName}")
                    }
                    accepted
                }
                for (task in batch) {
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
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                android.util.Log.w("SiloraDvr", "Start failed: ${error.javaClass.simpleName}")
            } finally {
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
        running.forEach { it.cancel(DvrIssue.Timeout) }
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
