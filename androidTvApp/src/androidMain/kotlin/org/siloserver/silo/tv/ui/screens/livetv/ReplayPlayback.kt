package org.siloserver.silo.tv.ui.screens.livetv

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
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
            if (minute == 0L || program.archiveStart == null) return ReplayWindow()
            return try {
                val time = LocalDateTime.parse(program.archiveStart, panelClock).plusMinutes(minute)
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

// Opt in for a TV test with log.tag.SiloraReplay or log.tag.SiloraLive at DEBUG. Only record timing,
// byte counts and player state. Never include URLs, headers or exception text.
internal class ChannelTrace private constructor(private val tag: String) {
    var window = ReplayWindow()
    private var started = SystemClock.elapsedRealtime()
    private var action = "open"
    private var stallStart: Long? = null
    private var stallCount = 0
    private var stalledMs = 0L
    private var samples = 0
    private var totalAheadMs = 0L
    private var minimumAheadMs = Long.MAX_VALUE
    private var maximumAheadMs = 0L
    @Volatile private var opens = 0
    @Volatile private var longestReadMs = 0L

    @UnstableApi
    fun configuration(size: LiveBufferSize, playbackBuffer: LivePlaybackBuffer?) {
        val startupMs = playbackBuffer?.let { it.seconds * 1000 } ?: DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS
        Log.d(tag, "buffer targetMs=${size.durationMs} startupMs=$startupMs")
    }

    fun startStall() {
        stallStart = SystemClock.elapsedRealtime()
        stallCount++
    }

    fun endStall() {
        val start = stallStart ?: return
        val elapsed = SystemClock.elapsedRealtime() - start
        stalledMs += elapsed
        stallStart = null
        Log.d(tag, "stall elapsedMs=$elapsed")
    }

    fun finish() {
        endStall()
        Log.d(tag, "summary opens=$opens stalls=$stallCount stalledMs=$stalledMs longestReadMs=$longestReadMs " +
            "samples=$samples minAheadMs=${if (samples == 0) 0 else minimumAheadMs} " +
            "avgAheadMs=${totalAheadMs / samples.coerceAtLeast(1)} maxAheadMs=$maximumAheadMs")
    }

    fun request(position: Long, length: Long, elapsed: Long) {
        opens++
        Log.d(tag, "open offset=$position length=$length elapsedMs=$elapsed")
    }

    fun extended(bytes: Long) {
        Log.d(tag, "extended bytes=$bytes")
    }

    fun stopped(reason: String) {
        Log.d(tag, "extension stopped reason=$reason")
    }

    fun begin(event: String, target: Long) {
        started = SystemClock.elapsedRealtime()
        action = event
        Log.d(tag, "$event targetMs=$target")
    }

    fun sample(event: String, player: ExoPlayer) {
        if (event == "sample" && player.isPlaying) {
            val ahead = player.totalBufferedDuration
            minimumAheadMs = minOf(minimumAheadMs, ahead)
            maximumAheadMs = maxOf(maximumAheadMs, ahead)
            totalAheadMs += ahead
            samples++
        }
        Log.d(tag, "$event positionMs=${window.position(player.currentPosition)} aheadMs=${player.totalBufferedDuration}" +
            " durationMs=${window.duration(player.duration, player.bufferedPosition)} since=$action elapsedMs=${SystemClock.elapsedRealtime() - started}")
    }

    fun readWait(elapsed: Long) {
        if (elapsed > longestReadMs) longestReadMs = elapsed
        if (elapsed >= 5_000) Log.d(tag, "read resumed elapsedMs=$elapsed")
    }

    fun readFailure(elapsed: Long, error: java.io.IOException) {
        val timeout = error.cause is java.net.SocketTimeoutException || error is java.net.SocketTimeoutException
        Log.d(tag, "read failed timeout=$timeout elapsedMs=$elapsed")
    }

    companion object {
        fun create(live: Boolean): ChannelTrace? {
            val tag = if (live) "SiloraLive" else "SiloraReplay"
            return if (Log.isLoggable(tag, Log.DEBUG)) ChannelTrace(tag) else null
        }
    }
}
