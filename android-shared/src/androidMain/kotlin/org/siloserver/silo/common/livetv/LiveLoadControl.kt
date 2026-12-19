package org.siloserver.silo.common.livetv

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.upstream.DefaultAllocator
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

// Preparation and retries count toward the same deadline. Smart can start
// early if a burst fills the queue. Media3 still controls decoder readiness.
suspend fun LivePlaybackBuffer.awaitStart(tunedAtMs: Long, bufferedMs: () -> Long = { 0L }): Boolean {
    val remaining = tunedAtMs + seconds * 1_000L - SystemClock.elapsedRealtime()
    if (this == LivePlaybackBuffer.Smart) {
        return withTimeoutOrNull(remaining) {
            while (bufferedMs() < LivePlaybackBuffer.SMART_TARGET_SECONDS * 1_000L) delay(100L)
            true
        } ?: false
    }
    if (remaining > 0) delay(remaining)
    return false
}

@UnstableApi
class LiveTileReservation internal constructor(
    val loadControl: LiveLoadControl,
    private val group: LiveLoadControl.Group,
) : AutoCloseable {
    val primaryBytes get() = group.primary.byteLimit
    val secondaryBytes get() = loadControl.byteLimit
    fun promote() = group.release(loadControl, promote = true)
    override fun close() = group.release(loadControl, promote = false)
}

// Match the minimum space kept for live decoding by timeshiftBytes().
private const val MIN_TILE_BYTES = 24 * 1024 * 1024
private const val MAX_TILES = 4

@UnstableApi
class LiveLoadControl(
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
    // The application thread owns group membership. Media3's playback
    // threads only read the immutable allocation for their own player.
    private class Share(val bytes: Int, val secondary: Boolean)
    @Volatile private var share: Share? = null
    private var group: Group? = null
    internal val byteLimit get() = share?.bytes ?: minOf(budgetBytes, DEFAULT_MUXED_BUFFER_SIZE)

    private fun decoderCapacity(context: Context, videoMimeType: String?): Int {
        if (videoMimeType.isNullOrBlank()) return 1
        return try {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return 1
            val memory = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
            if (manager.isLowRamDevice || memory.lowMemory) return 1
            // Include known secondary formats. An incoming codec is unknown
            // until prepare, so a real decoder failure still retires that tile.
            val formats = group?.sound?.videoFormats.orEmpty() + videoMimeType
            formats.minOf { mime ->
                MediaCodecUtil.getDecoderInfo(mime, false, false)
                    ?.takeIf { it.hardwareAccelerated }?.maxSupportedInstances ?: 1
            }.coerceIn(1, MAX_TILES)
        } catch (_: MediaCodecUtil.DecoderQueryException) {
            1
        } catch (_: RuntimeException) {
            1
        }
    }

    fun tileCapacity(context: Context, videoMimeType: String?): Int =
        tileCapacity(false, decoderCapacity(context, videoMimeType))

    fun reserveTile(context: Context, videoMimeType: String?): LiveTileReservation? =
        reserveTile(false, decoderCapacity(context, videoMimeType))

    internal fun tileCapacity(lowMemory: Boolean, decoderInstances: Int?): Int {
        if (lowMemory || decoderInstances == null || decoderInstances < 2 || share?.secondary == true) return 1
        return (group ?: Group(this)).capacity(decoderInstances)
    }

    fun reserveTile(lowMemory: Boolean, decoderInstances: Int?): LiveTileReservation? {
        if (lowMemory || decoderInstances == null || decoderInstances < 2 || share?.secondary == true) return null
        return (group ?: Group(this)).reserve(decoderInstances)
    }

    fun soundFor(original: ExoPlayer): LiveMultiviewAudio {
        val split = checkNotNull(group)
        return split.sound ?: LiveMultiviewAudio(original).also { split.sound = it }
    }

    // The rewind ring has already been deducted. Keep queued samples in each
    // allocator and split only what is left. Rotate the root on promotion so
    // outstanding reservations cannot retain the released primary player.
    internal class Group(root: LiveLoadControl) {
        private val members = mutableListOf(root)
        val primary get() = members.first()
        var sound: LiveMultiviewAudio? = null
        private val segment = C.DEFAULT_BUFFER_SEGMENT_SIZE
        private val available = root.budgetBytes / segment * segment
        private val LiveLoadControl.minimum get() = maxOf(MIN_TILE_BYTES, pool.totalBytesAllocated)

        fun capacity(decoders: Int): Int {
            val free = (available - members.sumOf { it.minimum }).coerceAtLeast(0)
            return minOf(MAX_TILES, decoders, members.size + free / MIN_TILE_BYTES)
        }

        // Hold the allocators in membership order for the admission check and
        // target update. No playback thread ever needs another player's lock.
        private fun reserveLocked(index: Int, decoders: Int): LiveTileReservation? {
            if (index < members.size) return synchronized(members[index].pool) {
                reserveLocked(index + 1, decoders)
            }
            if (capacity(decoders) <= members.size) return null
            val extra = LiveLoadControl(primary.size, primary.budgetBytes)
            extra.waitingForTuneTimer = false
            members.add(extra)
            distribute()
            return LiveTileReservation(extra, this)
        }

        fun reserve(decoders: Int): LiveTileReservation? = reserveLocked(0, decoders)

        fun release(tile: LiveLoadControl, promote: Boolean) {
            if (tile === primary || !members.remove(tile)) return
            val removed = if (promote) members.set(0, tile) else tile
            removed.applyShare(null, null)
            if (members.size == 1) {
                primary.applyShare(null, null)
                sound = null
            } else distribute()
        }

        private fun distribute() {
            var remaining = available
            // Give large existing queues their space first. Divide the rest
            // evenly, with the original getting any odd allocator segment.
            val ordered = members.asReversed().sortedByDescending { it.minimum }
            ordered.forEachIndexed { index, control ->
                val count = members.size - index
                val fair = remaining / count / segment * segment
                val bytes = maxOf(fair, control.minimum).coerceAtMost(remaining - (count - 1) * MIN_TILE_BYTES)
                control.applyShare(this, Share(bytes, control !== primary))
                remaining -= bytes
            }
        }
    }

    private fun applyShare(split: Group?, allocation: Share?) {
        group = split
        share = allocation
        pool.setTargetBufferSize(byteLimit)
        if (allocation != null) pool.trim()
    }

    // Check both loading and rebuffer thresholds while sharing the budget.
    private fun tileFull() = share?.let { pool.totalBytesAllocated >= it.bytes } == true

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        !tileFull() && (share?.secondary != true ||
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

// Budget roughly 1 MiB per second of HD video, reserving the usual 50 seconds
// ahead first. Media3 can discard older samples early on higher bitrate streams.
internal fun replayHistoryMs(targetBytes: Int): Int =
    (targetBytes / (1024 * 1024) - 50).coerceIn(0, 120) * 1_000

@UnstableApi
fun replayLoadControl(bytes: Int, size: LiveBufferSize): DefaultLoadControl {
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
