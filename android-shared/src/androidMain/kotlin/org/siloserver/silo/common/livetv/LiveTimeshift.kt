package org.siloserver.silo.common.livetv

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.TsExtractor
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal const val REWIND_BLOCK = 64 * 1024
private const val MIB = 1024 * 1024
internal const val PREROLL_US = 5_000_000L
private const val HISTORY_US = 90_000_000L

// Share the existing device budget with the player. Keep at least 24 MiB for
// decoding ahead. On constrained devices leave the usual live path untouched.
fun timeshiftBytes(budget: Int): Int =
    minOf(budget / 2, budget - 24 * MIB, 96 * MIB).coerceAtLeast(0) / REWIND_BLOCK * REWIND_BLOCK

/**
 * One writer per tune. Media3 closes and reopens the reader on each TS seek.
 * The writer continues on the same socket even while the decoder is paused.
 */
@UnstableApi
class LiveTimeshift(
    private val upstream: DataSource,
    private val scope: CoroutineScope,
    capacity: Int,
    storage: RewindStorage? = null,
) : DataSource by upstream {
    val buffer = TimeshiftBuffer(capacity, storage)
    private var started = false
    private var position = 0L

    override fun open(dataSpec: DataSpec): Long {
        position = dataSpec.position
        if (!started) {
            started = true
            buffer.startWriter(scope, upstream, dataSpec)
        }
        // The reader has absolute positions but no final length or end time.
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        this.buffer.read(position, buffer, offset, length).also { if (it > 0) position += it }

    override fun close() = Unit // The tune owns the transport, not the seek.

    fun extractors() = liveExtractors(buffer) { buffer }
}

@UnstableApi
class TimeshiftBuffer internal constructor(
    capacity: Int,
    private val storage: RewindStorage? = null,
    // Media3 keeps absolute offsets when a split tile becomes full screen.
    // Ring blocks and optional storage always start at zero.
    private val origin: Long = 0L,
) : SeekMap {
    private val lock = Object()
    private val blocks = arrayOfNulls<ByteArray>(capacity / REWIND_BLOCK)
    private val points = ArrayDeque<SeekPoint>()
    private var end = 0L
    private val first get() = origin + (storage?.first(memoryFirst) ?: memoryFirst)
    private val historyUs get() = if (storage?.active == true) storage.historyUs else HISTORY_US
    private val memoryFirst get() = (end - blocks.size.toLong() * REWIND_BLOCK).coerceAtLeast(0L)
    private var finished = false
    private var failed = false
    @Volatile var expired = false
        private set

    init {
        require(blocks.isNotEmpty())
    }

    // A promoted tile hands us an open source. Only ordinary tunes need open().
    internal fun startWriter(scope: CoroutineScope, upstream: DataSource, dataSpec: DataSpec? = null) {
        startStorage(scope)
        scope.launch(Dispatchers.IO) {
            val packet = ByteArray(REWIND_BLOCK)
            try {
                if (dataSpec != null) upstream.open(dataSpec)
                while (true) {
                    val count = upstream.read(packet, 0, packet.size)
                    if (count < 0 || !append(packet, count)) break
                }
            } catch (_: IOException) {
                finish(failed = true)
            }
        }.invokeOnCompletion {
            // Also release an already-open source if cancelled before dispatch.
            finish()
            try {
                upstream.close()
            } catch (_: IOException) {
                // The tune may already have been cancelled.
            }
        }
    }

    internal fun startStorage(scope: CoroutineScope) {
        storage?.start(scope) { position, out ->
            synchronized(lock) {
                // Never copy a block that the writer has started overwriting.
                if (position < memoryFirst) throw IOException()
                if (position + REWIND_BLOCK > end) return@synchronized false
                val index = ((position / REWIND_BLOCK) % blocks.size).toInt()
                blocks[index]?.copyInto(out) != null
            }
        }
    }

    internal fun append(bytes: ByteArray, count: Int, from: Int = 0): Boolean = synchronized(lock) {
        if (finished) return false
        val previous = end
        var copied = 0
        while (copied < count) {
            val index = ((end / REWIND_BLOCK) % blocks.size).toInt()
            val block = blocks[index] ?: ByteArray(REWIND_BLOCK).also { blocks[index] = it }
            val offset = (end % REWIND_BLOCK).toInt()
            val size = minOf(REWIND_BLOCK - offset, count - copied)
            bytes.copyInto(block, offset, from + copied, from + copied + size)
            copied += size
            end += size
        }
        if (storage != null && previous / REWIND_BLOCK != end / REWIND_BLOCK) storage.signal()
        lock.notifyAll()
        true
    }

    internal fun read(absolute: Long, out: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val position = absolute - origin
        synchronized(lock) {
            while (position == end && !finished) {
                try {
                    lock.wait()
                } catch (_: InterruptedException) {
                    // Loader cancellation on a seek must leave the writer alone.
                    throw InterruptedIOException()
                }
            }
            if (position >= end) {
                if (failed) throw IOException("Live stream ended unexpectedly")
                return C.RESULT_END_OF_INPUT
            }
            if (absolute < first) expiredWindow()
            if (position >= memoryFirst) {
                val block = blocks[((position / REWIND_BLOCK) % blocks.size).toInt()] ?: throw InterruptedIOException()
                val from = (position % REWIND_BLOCK).toInt()
                val size = minOf(length.toLong(), (REWIND_BLOCK - from).toLong(), end - position).toInt()
                block.copyInto(out, offset, from, from + size)
                return size
            }
        }
        // Never hold the RAM lock while waiting for the folder.
        try {
            if (storage != null) return storage.read(position, out, offset, length)
        } catch (e: InterruptedIOException) {
            throw e
        } catch (_: IOException) {
            // Resume live as for a pause that outlasted the available history.
        }
        expiredWindow()
    }

    private fun expiredWindow(): Nothing {
        expired = true
        throw IOException("Live rewind window expired")
    }

    internal fun finish(failed: Boolean = false) = synchronized(lock) {
        this.failed = this.failed || failed
        finished = true
        lock.notifyAll()
    }

    fun release() = synchronized(lock) {
        storage?.stop()
        finish()
        blocks.fill(null)
        points.clear()
    }

    // Sample timestamps, rather than download time or average bitrate, track
    // bursty feeds. Never index the same packets again during a local rewind.
    internal fun sample(timeUs: Long, position: Long): Unit = synchronized(lock) {
        val first = this.first
        if (finished || timeUs < 0 || position < first) return
        val last = points.lastOrNull()
        if (last != null && (timeUs < last.timeUs + 500_000 || position <= last.position)) return
        points.addLast(SeekPoint(timeUs, position))
        // Keep one sample at or before the oldest decoder preroll. Otherwise
        // uneven sample spacing can force a seek back to the start of a long file.
        val cutoff = timeUs - historyUs - PREROLL_US
        while (points.first().position < first || (points.size > 1 && points[1].timeUs <= cutoff)) {
            points.removeFirst()
        }
    }

    // Use the same packet retention and decoder preroll limits as anchor().
    fun seekablePositions(positionMs: Long, behindMs: Long): LongRange? = synchronized(lock) {
        if (finished || points.isEmpty()) return null
        val first = this.first
        val earliest = if (first == 0L) 0L else {
            val retained = points.firstOrNull { it.position >= first } ?: return null
            retained.timeUs + PREROLL_US
        }
        // Round inward so the first selectable millisecond has enough decoder preroll.
        val start = (maxOf(earliest, points.last().timeUs - historyUs) + 999L) / 1000L
        // When paused, the media index can stop advancing while the disk
        // writer continues. Count the time already spent behind live.
        val oldest = if (storage?.active == true) maxOf(start, positionMs + behindMs - historyUs / 1000) else start
        (oldest..points.last().timeUs / 1000).takeUnless { it.isEmpty() }
    }

    fun historyMs(positionMs: Long, behindMs: Long = 0L): Long {
        val range = seekablePositions(positionMs, behindMs) ?: return 0L
        return (minOf(positionMs, range.last) - range.first).coerceAtLeast(0L)
    }

    // Start parsing before the target so the decoder can find a keyframe.
    // The extractor keeps its original timestamp origin across these seeks.
    private fun anchor(timeUs: Long): SeekPoint? {
        val newest = points.lastOrNull() ?: return null
        if (timeUs !in (newest.timeUs - historyUs)..newest.timeUs || timeUs < 0) return null
        val wanted = timeUs - PREROLL_US
        val point = points.lastOrNull { it.timeUs <= wanted }
        if (point == null && first == 0L) return SeekPoint.START
        return point?.takeIf { it.position >= first }
    }

    fun contains(targetMs: Long, behindMs: Long = 0L): Boolean = synchronized(lock) {
        !finished && (storage?.active != true || behindMs <= historyUs / 1000) && anchor(targetMs * 1000) != null
    }

    override fun isSeekable() = true
    override fun getDurationUs() = C.TIME_UNSET
    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints = synchronized(lock) {
        val point = anchor(timeUs) ?: if (origin == 0L) SeekPoint.START else {
            points.firstOrNull { it.position >= first } ?: SeekPoint(0L, origin)
        }
        SeekMap.SeekPoints(point)
    }
}

@UnstableApi
internal fun liveExtractors(map: SeekMap, index: () -> TimeshiftBuffer?) = ExtractorsFactory {
    DefaultExtractorsFactory().createExtractors().map {
        if (it is TsExtractor) IndexedLiveTs(it, map, index) else it
    }.toTypedArray()
}

@UnstableApi
private class IndexedLiveTs(
    extractor: TsExtractor,
    private val seekMap: SeekMap,
    private val index: () -> TimeshiftBuffer?,
) : ForwardingExtractor(extractor) {
    private var position = 0L

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        position = input.position
        return super.read(input, seekPosition)
    }

    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(map: SeekMap) = super.seekMap(seekMap)

            override fun track(id: Int, type: Int): TrackOutput {
                val track = super.track(id, type)
                if (type != C.TRACK_TYPE_VIDEO) return track
                return object : ForwardingTrackOutput(track) {
                    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                        index()?.sample(timeUs, position)
                        super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                    }
                }
            }
        })
    }
}
