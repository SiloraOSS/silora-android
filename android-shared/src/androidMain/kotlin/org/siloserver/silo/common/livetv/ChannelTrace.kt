package org.siloserver.silo.common.livetv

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
import javax.net.ssl.SSLException

// One per player session, including reconnects. Only the loader writes the
// volatile read counters. Never retain provider exceptions, headers or URLs.
class ChannelTrace private constructor(private val tag: String, private val priority: Int?) : TransportTrace {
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
            log {
                "buffer targetMs=${size.durationMs} smartTargetMs=${LivePlaybackBuffer.SMART_TARGET_SECONDS * 1_000} " +
                    "startupMs=${playbackBuffer.seconds * 1_000}"
            }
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
