package org.siloserver.silo.tv.dvr

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

internal const val DVR_LEAD_SECONDS = 15L
private const val FIRE = "org.siloserver.silo.tv.RECORD_AIRING"
private const val REVISION = "revision"
private const val AIRING = "airing"

internal data class DvrTicket(val id: String, val revision: Long) {
    fun matches(row: DvrAiring) = id == row.id && revision == row.revision
    fun put(intent: Intent) = intent.putExtra(AIRING, id).putExtra(REVISION, revision)

    companion object {
        fun read(intent: Intent?): DvrTicket? {
            val id = intent?.getStringExtra(AIRING) ?: return null
            return DvrTicket(id, intent.getLongExtra(REVISION, -1))
        }
    }
}

internal val DvrAiring.ticket get() = DvrTicket(id, revision)

// Identity matters. Re-arming the same wall-clock instant after TIME_SET must
// restart the running service's relative delay as well as the system alarm.
internal class DvrWakeup(val ticket: DvrTicket, val atMillis: Long)

/** One alarm for the head of the durable queue, even with thousands of future series matches.
 * The service takes every due ticket, then arms the next batch. Never launch a screen here. */
internal class DvrAlarms(private val context: Context) {
    private val manager get() = checkNotNull(context.getSystemService(AlarmManager::class.java))
    val allowed get() = Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()
    private val armed = MutableStateFlow<DvrWakeup?>(null)
    val upcoming = armed.asStateFlow()

    fun arm(head: DvrAiring?, force: Boolean = false): Boolean {
        val target = Intent(context, RecordingReceiver::class.java).setAction(FIRE)
        if (head == null || !allowed) {
            PendingIntent.getBroadcast(context, 0, target, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
                ?.let { manager.cancel(it) }
            armed.value = null
            return head == null
        }
        val time = (head.start - DVR_LEAD_SECONDS) * 1000L
        val next = DvrWakeup(head.ticket, time)
        val previous = armed.value
        if (!force && previous?.ticket == next.ticket && previous.atMillis == time) return true
        return try {
            val pending = PendingIntent.getBroadcast(context, 0, head.ticket.put(target),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time.coerceAtLeast(System.currentTimeMillis()), pending)
            armed.value = next
            true
        } catch (_: RuntimeException) {
            armed.value = null
            false
        }
    }
}

internal fun Context.recordingLock(label: String, timeoutMs: Long): PowerManager.WakeLock =
    checkNotNull(getSystemService(PowerManager::class.java))
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SiloraDvr:$label").apply {
            setReferenceCounted(false)
            acquire(timeoutMs)
        }

internal fun PowerManager.WakeLock?.releaseSafely() {
    if (this == null || !isHeld) return
    try {
        release()
    } catch (_: RuntimeException) {
        // Its independently bounded timeout may have expired between the check and release.
    }
}

private object Handoff {
    private val locks = mutableMapOf<String, PowerManager.WakeLock>()
    @Synchronized fun start(context: Context, id: String) {
        locks.put(id, context.recordingLock("handoff", 30_000L)).releaseSafely()
    }
    @Synchronized fun finish(id: String?) { locks.remove(id).releaseSafely() }
    @Synchronized fun finishAll() {
        locks.values.forEach { it.releaseSafely() }
        locks.clear()
    }
}

internal fun Context.beginRecording(ticket: DvrTicket): Boolean {
    Handoff.start(this, ticket.id)
    return try {
        val intent = ticket.put(Intent(this, RecordingService::class.java))
        val started = (if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)) != null
        if (!started) Handoff.finish(ticket.id)
        started
    } catch (_: RuntimeException) {
        Handoff.finish(ticket.id)
        false
    }
}

internal fun finishHandoff(ticket: DvrTicket?) = Handoff.finish(ticket?.id)
internal fun finishHandoffs() = Handoff.finishAll()

class RecordingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val runtime = DvrRuntime.current ?: return
        if (!runtime.recordingsEnabled.value || !runtime.hasDatabase) return
        val pending = goAsync()
        val prepare = context.recordingLock("delivery", 15_000L)
        runtime.launch {
            try {
                if (intent.action == FIRE) {
                    val ticket = DvrTicket.read(intent) ?: return@launch
                    serialize {
                        if (!recordingsEnabled.value) return@serialize
                        val entry = repository.owners().firstNotNullOfOrNull { owner ->
                            repository.read(owner).airing(ticket.id)?.let { owner to it }
                        } ?: return@serialize
                        val (owner, row) = entry
                        if (!ticket.matches(row) || !row.canArm || jobs.containsKey(row.id)) return@serialize
                        val now = dvrNow()
                        if (!alarms.allowed || now < row.start - DVR_LEAD_SECONDS || now >= row.end ||
                            sessions.forDispatch(listOf(owner)).isEmpty()) {
                            reschedule(force = true)
                        } else if (!context.beginRecording(ticket)) {
                            repository.change(owner) { it.replace(row.copy(status = DvrStatus.Attention, issue = DvrIssue.Busy)) }
                            reschedule()
                        }
                    }
                } else {
                    // Boot cannot directly start a data transfer service. Re-arm a valid wake alarm.
                    restore()
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    prepare.releaseSafely()
                    pending.finish()
                }
            }
        }
    }
}
