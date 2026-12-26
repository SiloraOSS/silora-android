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
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.DefaultAllocator
import java.util.concurrent.atomic.AtomicReference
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
// PlaybackBufferPolicy caps low-RAM devices at 24 MiB total. Two phone
// pictures can share that existing budget if the queued data still fits.
private const val LOW_RAM_TILE_BYTES = MIN_TILE_BYTES / 2
private const val MAX_TILES = 4
private const val CAROUSEL_HANDOFF_MS = 250L

enum class LiveTileLimit { Maximum, LowRam, MemoryPressure, Decoders, Timeshift, BufferMemory, Unknown }

@UnstableApi
class LiveLoadControl(
    private val size: LiveBufferSize,
    private val budgetBytes: Int,
    private val pool: DefaultAllocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    private val mobile: Boolean = false,
    // Retain the preceding video sync sample within the existing byte budget.
    // Re-selecting video can otherwise seek all tracks, flushing live audio.
    private val retainKeyframe: Boolean = false,
) : DefaultLoadControl(
    pool,
    size.durationMs, DEFAULT_MIN_BUFFER_FOR_LOCAL_PLAYBACK_MS,
    size.durationMs, DEFAULT_MAX_BUFFER_FOR_LOCAL_PLAYBACK_MS,
    DEFAULT_BUFFER_FOR_PLAYBACK_MS, DEFAULT_BUFFER_FOR_PLAYBACK_FOR_LOCAL_PLAYBACK_MS,
    DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS, DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_FOR_LOCAL_PLAYBACK_MS,
    minOf(budgetBytes, DEFAULT_MUXED_BUFFER_SIZE),
    false, true, 0, retainKeyframe,
) {
    private var waitingForTuneTimer = true
    // The application thread owns group membership. Media3's playback
    // threads only read the immutable allocation for their own player.
    private class Share(val bytes: Int, val secondary: Boolean)
    @Volatile private var share: Share? = null
    private var group: Group? = null
    internal val byteLimit get() = share?.bytes ?: minOf(budgetBytes, DEFAULT_MUXED_BUFFER_SIZE)

    // The application thread requests sound. Only the playback thread can
    // confirm that the next track change actually enabled audio alongside video.
    private class AudioHandoff(val atMs: Long, val selected: Boolean, val stallMs: Long = C.TIME_UNSET)
    private val carouselAudio = AtomicReference<AudioHandoff?>()

    internal fun requestCarouselAudio(enabled: Boolean) {
        val eligible = enabled && !mobile && share?.secondary == true
        carouselAudio.set(if (eligible) AudioHandoff(SystemClock.elapsedRealtime(), selected = false) else null)
    }

    // A healthy tile can be a frame or two below the startup floor. Allow
    // time for it to fill during the handoff, never start below that floor.
    private fun LoadControl.Parameters.canFillDuringHandoff() =
        playWhenReady && playbackSpeed == 1f &&
            bufferedDurationUs >= (DEFAULT_BUFFER_FOR_PLAYBACK_MS - CAROUSEL_HANDOFF_MS) * 1_000L

    override fun onTracksSelected(
        parameters: LoadControl.Parameters,
        trackGroups: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection?>,
    ) {
        super.onTracksSelected(parameters, trackGroups, trackSelections)
        val requested = carouselAudio.get() ?: return
        val now = SystemClock.elapsedRealtime()
        val justEnabled = !requested.selected && now - requested.atMs in 0..CAROUSEL_HANDOFF_MS &&
            !parameters.rebuffering && parameters.canFillDuringHandoff() &&
            trackSelections.any { it?.trackGroup?.type == C.TRACK_TYPE_AUDIO } &&
            trackSelections.any { it?.trackGroup?.type == C.TRACK_TYPE_VIDEO }
        // Do not re-arm a cancelled request or consume a newer one.
        carouselAudio.compareAndSet(requested, if (justEnabled) AudioHandoff(now, selected = true) else null)
    }

    private class Limits(
        val pictures: Int,
        val reason: LiveTileLimit,
        val minimumBytes: Int = MIN_TILE_BYTES,
    )

    private inline fun limits(lowMemory: Boolean, lowRamDevice: Boolean, decoders: () -> Int?): Limits? {
        if (lowMemory) return Limits(1, LiveTileLimit.MemoryPressure)
        if ((lowRamDevice && !mobile) || share?.secondary == true) return null
        val instances = decoders() ?: return null
        if (instances < 2) return Limits(1, LiveTileLimit.Decoders)
        return if (lowRamDevice) Limits(2, LiveTileLimit.LowRam, LOW_RAM_TILE_BYTES)
            else Limits(instances, LiveTileLimit.Decoders)
    }

    private fun limits(context: Context, videoMimeType: String?): Limits? {
        if (videoMimeType.isNullOrBlank()) return null
        return try {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return null
            val memory = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
            limits(memory.lowMemory, manager.isLowRamDevice) {
                // Include known secondary formats. An incoming codec is unknown
                // until prepare, so a real decoder failure still retires that tile.
                val formats = group?.sound?.videoFormats.orEmpty() + videoMimeType
                formats.minOf { mime ->
                    MediaCodecUtil.getDecoderInfo(mime, false, false)
                        ?.takeIf { it.hardwareAccelerated }?.maxSupportedInstances ?: 1
                }
            }
        } catch (_: MediaCodecUtil.DecoderQueryException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    fun tileCapacity(context: Context, videoMimeType: String?): Int = tileCapacity(limits(context, videoMimeType))

    /** Explain a blocked Add using the same constraints as reserveTile, without reserving a player. */
    fun tileLimit(context: Context, videoMimeType: String?, timeshiftBytes: Int): LiveTileLimit? =
        tileLimit(limits(context, videoMimeType), timeshiftBytes)

    fun reserveTile(context: Context, videoMimeType: String?): LiveTileReservation? =
        reserveTile(limits(context, videoMimeType))

    internal fun tileCapacity(lowMemory: Boolean, decoderInstances: Int?, lowRamDevice: Boolean = false): Int =
        tileCapacity(limits(lowMemory, lowRamDevice) { decoderInstances })

    internal fun tileLimit(
        lowMemory: Boolean, decoderInstances: Int?, timeshiftBytes: Int, lowRamDevice: Boolean = false,
    ): LiveTileLimit? = tileLimit(limits(lowMemory, lowRamDevice) { decoderInstances }, timeshiftBytes)

    fun reserveTile(lowMemory: Boolean, decoderInstances: Int?, lowRamDevice: Boolean = false): LiveTileReservation? =
        reserveTile(limits(lowMemory, lowRamDevice) { decoderInstances })

    private fun tileCapacity(limits: Limits?): Int {
        if (limits == null || limits.pictures < 2) return 1
        return (group ?: Group(this, limits.minimumBytes)).capacity(limits.pictures)
    }

    private fun tileLimit(limits: Limits?, timeshiftBytes: Int): LiveTileLimit? {
        if (limits == null) return LiveTileLimit.Unknown
        val split = group ?: Group(this, limits.minimumBytes)
        return split.limit(limits.pictures, limits.reason, timeshiftBytes)
    }

    private fun reserveTile(limits: Limits?): LiveTileReservation? {
        if (limits == null || limits.pictures < 2) return null
        return (group ?: Group(this, limits.minimumBytes)).reserve(limits.pictures)
    }

    fun soundFor(original: ExoPlayer): LiveMultiviewAudio {
        val split = checkNotNull(group)
        return split.sound ?: LiveMultiviewAudio(original).also { split.sound = it }
    }

    // The rewind ring has already been deducted. Keep queued samples in each
    // allocator and split only what is left. Rotate the root on promotion so
    // outstanding reservations cannot retain the released primary player.
    internal class Group(root: LiveLoadControl, private val minimumBytes: Int) {
        private val members = mutableListOf(root)
        val primary get() = members.first()
        var sound: LiveMultiviewAudio? = null
        private val segment = C.DEFAULT_BUFFER_SEGMENT_SIZE
        private val available = root.budgetBytes / segment * segment
        private val LiveLoadControl.minimum get() = maxOf(minimumBytes, pool.totalBytesAllocated)

        private val freeBytes get() = available - members.sumOf { it.minimum }

        fun capacity(decoders: Int, free: Int = freeBytes): Int =
            minOf(MAX_TILES, decoders, members.size + free.coerceAtLeast(0) / minimumBytes)

        fun limit(pictures: Int, reason: LiveTileLimit, timeshiftBytes: Int): LiveTileLimit? {
            if (members.size >= MAX_TILES) return LiveTileLimit.Maximum
            if (members.size >= pictures) return reason
            // Only suggest disabling Timeshift when reclaiming its allocation would actually help.
            val free = freeBytes
            return when {
                capacity(pictures, free) > members.size -> null
                capacity(pictures, free + timeshiftBytes) > members.size -> LiveTileLimit.Timeshift
                else -> LiveTileLimit.BufferMemory
            }
        }

        // Hold the allocators in membership order for the admission check and
        // target update. No playback thread ever needs another player's lock.
        private fun reserveLocked(index: Int, decoders: Int): LiveTileReservation? {
            if (index < members.size) return synchronized(members[index].pool) {
                reserveLocked(index + 1, decoders)
            }
            if (capacity(decoders) <= members.size) return null
            val extra = LiveLoadControl(primary.size, primary.budgetBytes,
                mobile = primary.mobile, retainKeyframe = primary.retainKeyframe)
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
                val bytes = maxOf(fair, control.minimum).coerceAtMost(remaining - (count - 1) * minimumBytes)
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
        // Enabling audio can briefly stop a playing video renderer. Only the
        // first rebuffer immediately following that selection is eligible.
        val enabled = carouselAudio.get()
        if (enabled?.selected == true) {
            val now = SystemClock.elapsedRealtime()
            val stall = parameters.lastRebufferRealtimeMs
            // The renderer can keep playing for several frames after the
            // selection. Measure its restart from the actual interruption.
            val immediate = stall in enabled.atMs..now && stall - enabled.atMs <= CAROUSEL_HANDOFF_MS
            val eligible = share?.secondary == true && parameters.rebuffering && parameters.canFillDuringHandoff() &&
                immediate && now - stall <= CAROUSEL_HANDOFF_MS &&
                (enabled.stallMs == C.TIME_UNSET || enabled.stallMs == stall)
            val ready = parameters.bufferedDurationUs >= DEFAULT_BUFFER_FOR_PLAYBACK_MS * 1_000L
            val pending = when {
                !eligible || ready -> null
                enabled.stallMs == stall -> enabled
                else -> AudioHandoff(enabled.atMs, selected = true, stallMs = stall)
            }
            if (carouselAudio.compareAndSet(enabled, pending) && eligible && ready) return true
        }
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
fun replayLoadControl(bytes: Int, size: LiveBufferSize, retainKeyframe: Boolean = false): DefaultLoadControl {
    val history = replayHistoryMs(bytes)
    return DefaultLoadControl.Builder()
        .setBufferDurationsMsForStreaming(
            size.durationMs, size.durationMs,
            DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
            DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
        )
        .setTargetBufferBytes(bytes)
        .setBackBuffer(history, history > 0 || retainKeyframe)
        .build()
}
