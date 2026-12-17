package org.siloserver.silo.tv.ui.screens.livetv

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.net.ssl.SSLException
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LIVE_THRESHOLD_MS
import org.siloserver.silo.common.livetv.TransportTrace
import org.siloserver.silo.common.player.PlaybackBufferDeviceProfile
import org.siloserver.silo.common.player.PlaybackBufferPolicy
import org.siloserver.silo.tv.data.preferences.LiveBufferSize
import org.siloserver.silo.tv.data.preferences.LivePlaybackBuffer

// Xtream addresses recordings by provider-local minute. The player counts from
// that minute, but controls, recovery and program boundaries count from the EPG start.
internal class ReplayWindow private constructor(val startMs: Long, private val panelStart: String?) {
    constructor() : this(0L, null)

    // The extractor runs on the loader thread. It can estimate the first
    // snapshot's length, but only the end of input establishes a final duration.
    @Volatile private var snapshotMs = 0L

    fun snapshotDuration(durationUs: Long) {
        snapshotMs = durationUs / 1000
    }

    fun position(localMs: Long) = startMs + localMs
    fun duration(localMs: Long, bufferedMs: Long = 0L): Long = when {
        localMs > 0 -> position(localMs)
        snapshotMs > 0 -> position(maxOf(snapshotMs, bufferedMs))
        else -> localMs
    }
    fun local(positionMs: Long) = (positionMs - startMs).coerceAtLeast(0L)

    fun contains(target: Long, current: Long, buffered: Long, history: Long): Boolean =
        target >= startMs && target >= current - history && target <= maxOf(current, buffered)

    // Only the HTTP request is shortened. Keep the original show for the OSD
    // and schedule lookup. A fresh request can include newly published minutes.
    fun recording(program: GuideProgram, now: Long): GuideProgram = program.copy(
        start = program.start + startMs / 1000,
        end = minOf(program.end, now + 5 * 60),
        archiveStart = panelStart ?: program.archiveStart,
    )

    companion object {
        private val panelClock = DateTimeFormatter.ofPattern("uuuu-MM-dd:HH-mm", Locale.ROOT)

        fun forTarget(program: GuideProgram, target: Long, now: Long): ReplayWindow {
            val aired = (minOf(now, program.end) - program.start).coerceAtLeast(0L) * 1000
            // A request inside the minute being recorded may have no data yet.
            val latest = minOf(aired - 1, (now - program.start) * 1000 - LIVE_THRESHOLD_MS)
            val minute = minOf(target, latest).coerceAtLeast(0L) / 60_000
            val archiveStart = program.archiveStart
            if (minute == 0L || archiveStart == null) return ReplayWindow()
            return try {
                val time = LocalDateTime.parse(archiveStart, panelClock).plusMinutes(minute)
                ReplayWindow(minute * 60_000, time.format(panelClock))
            } catch (_: java.time.DateTimeException) {
                ReplayWindow()
            }
        }
    }
}

// Budget roughly 1 MiB per second of HD video, reserving the usual 50 seconds
// ahead first. Media3 can discard older samples early on higher bitrate streams.
internal fun replayHistoryMs(targetBytes: Int): Int =
    (targetBytes / (1024 * 1024) - 50).coerceIn(0, 120) * 1_000

@UnstableApi
internal fun tvPlaybackBudget(context: Context): Int {
    val manager = context.getSystemService(ActivityManager::class.java)
    val device = PlaybackBufferDeviceProfile(
        heapLimitMb = (Runtime.getRuntime().maxMemory() / (1024 * 1024)).toInt(),
        isLowRamDevice = manager?.isLowRamDevice == true,
        totalRamBytes = manager?.let { ActivityManager.MemoryInfo().apply { it.getMemoryInfo(this) }.totalMem } ?: 0L,
    )
    return PlaybackBufferPolicy.forConditions(device).targetBufferBytes
}

@UnstableApi
internal fun replayLoadControl(bytes: Int, size: LiveBufferSize): DefaultLoadControl {
    val history = replayHistoryMs(bytes)
    return DefaultLoadControl.Builder()
        .setBufferDurationsMsForStreaming(
            size.durationMs, size.durationMs,
            DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
            DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
        )
        .setTargetBufferBytes(bytes)
        .setBackBuffer(history, history > 0)
        .build()
}

// A growing recording can end at the point where the provider opened it.
internal class ReplayRecovery {
    var attempts = 0
        private set
    private var lastPositionMs = 0L

    // Allow for a nearby keyframe and the first frames playing after the seek.
    fun missedTarget(targetMs: Long, positionMs: Long, elapsedMs: Long): Boolean =
        positionMs < targetMs - 5_000L || positionMs > targetMs + elapsedMs + 5_000L

    fun retryDelayMs(positionMs: Long): Long? {
        if (positionMs >= lastPositionMs + 5_000L) attempts = 0
        lastPositionMs = positionMs
        if (attempts >= 5) return null
        val delayMs = 250L shl attempts
        attempts++
        return delayMs
    }
}

// One per player session, including reconnects. Only the loader writes the
// volatile read counters. Never retain provider exceptions, headers or URLs.
internal class ChannelTrace private constructor(private val tag: String, private val priority: Int?) : TransportTrace {
    val logging get() = priority != null
    var averageAheadMs: Long? = null
    override var audioOutput: String? = null
        set(value) {
            field = value
            if (value != null) log { "audioOutput=$value" }
        }
    var hls = false
    var window = ReplayWindow()
    private var tunedAt = SystemClock.elapsedRealtime()
    private var started = tunedAt
    private var action = "open"
    private var stallStart: Long? = null
    var stallCount = 0
        private set
    private var stalledMs = 0L
    var retries = 0
        private set
    var firstFrameMs: Long? = null
        private set
    @Volatile var lastFailure: String? = null
        private set
    @Volatile var hasTsPackets = false
        private set
    @Volatile var bytesRead = 0L
        private set
    @Volatile var longestReadMs = 0L
        private set
    @Volatile private var opens = 0
    private var samples = 0
    private var totalAheadMs = 0L
    private var minimumAheadMs = Long.MAX_VALUE
    private var maximumAheadMs = 0L

    private inline fun log(message: () -> String) {
        priority?.let { Log.println(it, tag, message()) }
    }

    override fun rewind(event: String) {
        log { "rewind $event" }
    }

    fun preload(event: String) {
        log { "preload $event" }
    }

    fun handoff() {
        // Keep request and format diagnostics, but time startup from the visible transition.
        tunedAt = SystemClock.elapsedRealtime()
        preload("handoff")
    }

    fun firstFrame() {
        if (firstFrameMs != null) return
        firstFrameMs = SystemClock.elapsedRealtime() - tunedAt
        log { "first frame elapsedMs=$firstFrameMs retries=$retries" }
    }

    fun retry() {
        retries++
        log { "reconnect attempt=$retries" }
    }

    @UnstableApi
    override fun transportFailure(error: IOException) {
        for (cause in generateSequence<Throwable>(error) { it.cause }) {
            val reason = when (cause) {
                is HttpDataSource.InvalidResponseCodeException -> "HTTP ${cause.responseCode}"
                is HttpDataSource.InvalidContentTypeException -> "Content type"
                is HttpDataSource.CleartextNotPermittedException -> "Cleartext HTTP"
                is SocketTimeoutException -> "Timeout"
                is UnknownHostException -> "DNS"
                is ConnectException -> "Connection failed"
                is SSLException -> "TLS"
                else -> continue
            }
            return failure(reason)
        }
        failure("Network I/O")
    }

    override fun streamEnded() = failure("Unexpected end of stream")
    fun playerError(code: Int) = failure("Media3 $code")

    private fun failure(reason: String) {
        lastFailure = reason
        log { "failure reason=$reason" }
    }

    @UnstableApi
    fun configuration(size: LiveBufferSize, playbackBuffer: LivePlaybackBuffer?) {
        if (playbackBuffer == LivePlaybackBuffer.Smart) {
            log { "buffer targetMs=${size.durationMs} smartTargetMs=16000 startupMs=4000" }
            return
        }
        val startupMs = playbackBuffer?.let { it.seconds * 1000 } ?: DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS
        log { "buffer targetMs=${size.durationMs} startupMs=$startupMs" }
    }

    fun stallDurationMs(now: Long) = stalledMs + (stallStart?.let { (now - it).coerceAtLeast(0L) } ?: 0L)

    fun startStall() {
        if (stallStart != null) return
        stallStart = SystemClock.elapsedRealtime()
        stallCount++
    }

    fun endStall() {
        val start = stallStart ?: return
        val elapsed = SystemClock.elapsedRealtime() - start
        stalledMs += elapsed
        stallStart = null
        log { "stall elapsedMs=$elapsed" }
    }

    fun finish() {
        endStall()
        log {
            "summary opens=$opens retries=$retries stalls=$stallCount stalledMs=$stalledMs longestReadMs=$longestReadMs " +
                "samples=$samples minAheadMs=${if (samples == 0) 0 else minimumAheadMs} " +
                "avgAheadMs=${totalAheadMs / samples.coerceAtLeast(1)} maxAheadMs=$maximumAheadMs"
        }
    }

    override fun request(position: Long, length: Long, elapsed: Long) {
        opens++
        log { "open offset=$position length=$length elapsedMs=$elapsed" }
    }

    fun extended(bytes: Long) {
        log { "extended bytes=$bytes" }
    }

    fun stopped(reason: String) {
        log { "extension stopped reason=$reason" }
    }

    fun begin(event: String, target: Long) {
        started = SystemClock.elapsedRealtime()
        action = event
        log { "$event targetMs=$target" }
    }

    fun sample(event: String, player: ExoPlayer) {
        if (!logging) return
        if (event == "sample" && player.isPlaying) {
            val ahead = player.totalBufferedDuration
            minimumAheadMs = minOf(minimumAheadMs, ahead)
            maximumAheadMs = maxOf(maximumAheadMs, ahead)
            totalAheadMs += ahead
            samples++
        }
        log {
            "$event positionMs=${window.position(player.currentPosition)} aheadMs=${player.totalBufferedDuration}" +
                " durationMs=${window.duration(player.duration, player.bufferedPosition)} since=$action elapsedMs=${SystemClock.elapsedRealtime() - started}" +
                (averageAheadMs?.let { " averageAheadMs=$it" } ?: "")
        }
    }

    // Some TS tracks have no container MIME. Check sync bytes in the existing
    // read buffer without storing packets or probing the provider separately.
    override fun inspectContainer(buffer: ByteArray, offset: Int, count: Int) {
        if (hasTsPackets || bytesRead >= 64 * 1024) return
        hasTsPackets = (0 until minOf(188, count - 3 * 188)).any { start ->
            (0..3).all { buffer[offset + start + it * 188] == 0x47.toByte() }
        }
    }

    override fun readWait(elapsed: Long, bytes: Int, failed: Boolean) {
        if (bytes > 0) bytesRead += bytes
        if (elapsed > longestReadMs) longestReadMs = elapsed
        if (failed) log { "read failed elapsedMs=$elapsed" }
        else if (elapsed >= 5_000) log { "read resumed elapsedMs=$elapsed" }
    }

    companion object {
        fun create(live: Boolean, debugLogging: Boolean, nerdStatistics: Boolean): ChannelTrace? {
            val tag = if (live) "SiloraLive" else "SiloraReplay"
            val priority = when {
                debugLogging -> Log.INFO
                Log.isLoggable(tag, Log.DEBUG) -> Log.DEBUG
                nerdStatistics -> null
                else -> return null
            }
            return ChannelTrace(tag, priority)
        }
    }
}
