package org.siloserver.silo.tv.dvr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.siloserver.silo.tv.R

/** DVR1A records one local test feed. It owns neither a player nor an activity. */
class DvrRecordingService : Service() {
    private val scope = MainScope()
    private val alarm by lazy { DvrAlarm(this) }
    private var active: DvrWindow? = null
    private var lock: PowerManager.WakeLock? = null
    private var call: Call? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (active != null) return START_NOT_STICKY
        val timer = alarm.claimed(intent?.action)
        if (timer == null) {
            releaseHandoff()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        active = timer
        try {
            promote()
            val now = System.currentTimeMillis()
            if (now >= timer.end || now < timer.alarmTime) {
                finish("outside-window")
                return START_NOT_STICKY
            }
            // Once dispatched, do not stretch a recording if wall time changes.
            val deadline = SystemClock.elapsedRealtime() + (timer.end - now)
            val begin = deadline - (timer.end - timer.start)
            lock = cpuLock(this, "capture", timer.end - now + 30_000)
            running = true
            scope.launch {
                val result = try {
                    val output = File(filesDir, "${timer.id}.ts")
                    val request = Request.Builder().url("http://${timer.host}:18768/live.ts").build()
                    val stream = client.newCall(request)
                    call = stream
                    if (filesDir.usableSpace < MAX_BYTES + 32L * 1024 * 1024) {
                        "low-space"
                    } else {
                        delay((begin - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                        withContext(Dispatchers.IO) { capture(timer, deadline, stream, output) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    "failed-${failure.javaClass.simpleName}"
                }
                finish(result)
            }
        } catch (failure: RuntimeException) {
            finish("promotion-failed-${failure.javaClass.simpleName}")
        } finally {
            releaseHandoff()
        }
        return START_NOT_STICKY
    }

    private fun promote() {
        val channel = "dvr_standby_test"
        if (Build.VERSION.SDK_INT >= 26) {
            checkNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(
                NotificationChannel(channel, "DVR standby test", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val notification = NotificationCompat.Builder(this, channel)
            .setContentTitle("Silora DVR standby test")
            .setSmallIcon(R.drawable.silo_mark)
            .setOngoing(true)
            .setSilent(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, 7402, notification, type)
    }

    private fun capture(timer: DvrWindow, deadline: Long, stream: Call, output: File): String {
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining <= 0) return "missed"
        // Cap even a blocked socket read. A second idle alarm may be throttled.
        stream.timeout().timeout(remaining, TimeUnit.MILLISECONDS)
        var first = 0L
        var last = 0L
        var bytes = 0L
        val buffer = ByteArray(188 * 64)
        stream.execute().use { response ->
            if (!response.isSuccessful) return "http-${response.code}"
            if (response.header("Content-Type") != "video/mp2t") return "unexpected-feed"
            val input = response.body.byteStream()
            output.outputStream().buffered().use { file ->
                while (SystemClock.elapsedRealtime() < deadline) {
                    val count = try {
                        input.read(buffer)
                    } catch (failure: IOException) {
                        if (SystemClock.elapsedRealtime() < deadline) throw failure
                        break
                    }
                    if (count < 0) break
                    if (bytes + count > MAX_BYTES) return "size-limit"
                    file.write(buffer, 0, count)
                    if (bytes == 0L) first = System.currentTimeMillis()
                    last = System.currentTimeMillis()
                    bytes += count
                }
            }
        }
        Log.i(DVR_TAG, "id=${timer.id} first=$first last=$last bytes=$bytes")
        return when {
            bytes == 0L -> "empty"
            first > timer.start + 1500 || last < timer.end - 1500 -> "partial"
            else -> "captured"
        }
    }

    private fun finish(result: String) {
        val timer = active ?: return
        active = null
        try {
            call?.cancel()
            call = null
            scope.cancel()
            alarm.finish(timer.id, result)
        } finally {
            running = false
            lock?.let { if (it.isHeld) it.release() }
            lock = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) = finish("system-timeout")

    override fun onDestroy() {
        finish("interrupted")
        super.onDestroy()
    }

    companion object {
        private const val MAX_BYTES = 64L * 1024 * 1024
        private var running = false
        internal val inProgress get() = running || bridge?.isHeld == true

        private val client by lazy {
            OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .followRedirects(false).retryOnConnectionFailure(false).build()
        }

        // AlarmManager holds the CPU through onReceive only. Cover service startup
        // separately, even if Android never delivers the service start.
        private var bridge: PowerManager.WakeLock? = null

        fun handoff(context: Context) {
            bridge = cpuLock(context, "handoff", 30_000)
        }

        fun releaseHandoff() {
            bridge?.let { if (it.isHeld) it.release() }
            bridge = null
        }

        private fun cpuLock(context: Context, name: String, duration: Long) =
            checkNotNull(context.getSystemService(PowerManager::class.java))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SiloraDvr:$name")
                .apply { acquire(duration) }
    }
}
