package org.siloserver.silo.tv.ui.screens.livetv

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.upstream.DefaultAllocator
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.tv.data.preferences.LiveBufferSize
import org.siloserver.silo.tv.data.preferences.LivePlaybackBuffer

// Preparation and retries count toward the same deadline. Smart can start
// early if a burst fills the queue. Media3 still controls decoder readiness.
internal suspend fun LivePlaybackBuffer.awaitStart(tunedAtMs: Long, bufferedMs: () -> Long = { 0L }): Boolean {
    val remaining = tunedAtMs + seconds * 1_000L - SystemClock.elapsedRealtime()
    if (this == LivePlaybackBuffer.Smart) {
        return withTimeoutOrNull(remaining) {
            while (bufferedMs() < 16_000L) delay(100L)
            true
        } ?: false
    }
    if (remaining > 0) delay(remaining)
    return false
}

@UnstableApi
internal class LiveTileReservation(
    val primaryBytes: Int,
    val secondaryBytes: Int,
    val loadControl: LiveLoadControl,
    private val release: (LiveTileReservation) -> Unit,
) : AutoCloseable {
    override fun close() = release(this)
}

// Match the minimum space kept for live decoding by timeshiftBytes().
private const val MIN_TILE_BYTES = 24 * 1024 * 1024

@UnstableApi
internal class LiveLoadControl(
    private val size: LiveBufferSize,
    private val budgetBytes: Int,
    private val pool: DefaultAllocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
) : DefaultLoadControl(
    pool,
    size.durationMs, DEFAULT_MIN_BUFFER_FOR_LOCAL_PLAYBACK_MS,
    size.durationMs, DEFAULT_MAX_BUFFER_FOR_LOCAL_PLAYBACK_MS,
    DEFAULT_BUFFER_FOR_PLAYBACK_MS, DEFAULT_BUFFER_FOR_PLAYBACK_FOR_LOCAL_PLAYBACK_MS,
    DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS, DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_FOR_LOCAL_PLAYBACK_MS,
    minOf(budgetBytes, DEFAULT_MUXED_BUFFER_SIZE),
    false, true, 0, false,
) {
    private var waitingForTuneTimer = true
    @Volatile private var reservation: LiveTileReservation? = null

    // Check only on an explicit request to add a tile. The second stream's
    // codec isn't known yet, so decoder errors must still retire that tile.
    fun reserveTile(context: Context, videoMimeType: String?): LiveTileReservation? {
        if (videoMimeType.isNullOrBlank()) return null
        val lowMemory: Boolean
        val instances: Int?
        try {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return null
            val memory = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
            lowMemory = manager.isLowRamDevice || memory.lowMemory
            instances = MediaCodecUtil.getDecoderInfo(videoMimeType, false, false)
                ?.takeIf { it.hardwareAccelerated }?.maxSupportedInstances
        } catch (_: MediaCodecUtil.DecoderQueryException) {
            return null
        } catch (_: RuntimeException) {
            return null
        }
        return reserveTile(lowMemory, instances)
    }

    // The original caller already deducted the Instant rewind ring. Split
    // only the remaining bytes and leave queued samples in their allocator.
    fun reserveTile(lowMemory: Boolean, decoderInstances: Int?): LiveTileReservation? = synchronized(pool) {
        if (reservation != null || lowMemory || (decoderInstances ?: 0) < 2) return null
        val segment = C.DEFAULT_BUFFER_SEGMENT_SIZE
        val available = budgetBytes / segment * segment
        val extra = minOf(available / 2, available - pool.totalBytesAllocated) / segment * segment
        if (extra < MIN_TILE_BYTES) return null

        // Only the main player has a tune timer. Without one, starting B
        // on the first decoded frame can immediately starve its decoder.
        val second = LiveLoadControl(size, budgetBytes)
        second.waitingForTuneTimer = false
        val tile = LiveTileReservation(available - extra, extra, second) {
            restoreBudget(it)
            second.restoreBudget(it)
        }
        reservation = tile
        second.reservation = tile
        // Drop unused segments held over from a previous high bitrate feed.
        pool.setTargetBufferSize(tile.primaryBytes)
        pool.trim()
        tile
    }

    private fun restoreBudget(tile: LiveTileReservation) = synchronized(pool) {
        if (reservation === tile) {
            reservation = null
            pool.setTargetBufferSize(minOf(budgetBytes, DEFAULT_MUXED_BUFFER_SIZE))
        }
    }

    // The two players have separate playback threads. Enforce the temporary
    // byte target in both Media3 decisions, including recovery at a full queue.
    private fun tileFull(): Boolean {
        val tile = reservation ?: return false
        val limit = if (tile.loadControl === this) tile.secondaryBytes else tile.primaryBytes
        return pool.totalBytesAllocated >= limit
    }

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        !tileFull() && (reservation?.loadControl !== this ||
            parameters.bufferedDurationUs < LiveBufferSize.Small.durationMs * 1_000L) &&
            super.shouldContinueLoading(parameters)

    // The timer controls the first start. Let Media3 report decoder readiness
    // immediately, then use its normal thresholds for local seeks and stalls.
    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (!waitingForTuneTimer || parameters.rebuffering) return tileFull() || super.shouldStartPlayback(parameters)
        waitingForTuneTimer = false
        return true
    }
}
