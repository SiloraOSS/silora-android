package org.siloserver.silo.tv.ui.screens.livetv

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

private const val BLOCK = 64 * 1024
private const val MIB = 1024 * 1024
private const val PREROLL_US = 5_000_000L
private const val HISTORY_US = 90_000_000L

// Share the existing device budget with the player. Keep at least 24 MiB for
// decoding ahead. On constrained TVs leave the usual live path untouched.
internal fun timeshiftBytes(budget: Int): Int =
    minOf(budget / 2, budget - 24 * MIB, 96 * MIB).coerceAtLeast(0) / BLOCK * BLOCK

/**
 * One writer per tune. Media3 closes and reopens the reader on each TS seek.
 * The writer continues on the same socket even while the decoder is paused.
 */
@UnstableApi
internal class LiveTimeshift(
    private val upstream: DataSource,
    private val scope: CoroutineScope,
    capacity: Int,
) : DataSource by upstream {
    val buffer = TimeshiftBuffer(capacity)
    private var started = false
    private var position = 0L

    override fun open(dataSpec: DataSpec): Long {
        position = dataSpec.position
        if (!started) {
            started = true
            scope.launch(Dispatchers.IO) {
                val packet = ByteArray(BLOCK)
                try {
                    upstream.open(dataSpec)
                    while (true) {
                        val count = upstream.read(packet, 0, packet.size)
                        if (count < 0 || !buffer.append(packet, count)) break
                    }
                } catch (_: IOException) {
                    buffer.finish(failed = true)
                } finally {
                    buffer.finish()
                    try {
                        upstream.close()
                    } catch (_: IOException) {
                        // The tune may already have been cancelled.
                    }
                }
            }
        }
        // The reader has absolute positions but no final length or end time.
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        this.buffer.read(position, buffer, offset, length).also { if (it > 0) position += it }

    override fun close() = Unit // The tune owns the transport, not the seek.

    fun extractors() = ExtractorsFactory {
        DefaultExtractorsFactory().createExtractors().map {
            if (it is TsExtractor) IndexedLiveTs(it, buffer) else it
        }.toTypedArray()
    }
}

@UnstableApi
internal class TimeshiftBuffer(capacity: Int) : SeekMap {
    private val lock = Object()
    private val blocks = arrayOfNulls<ByteArray>(capacity / BLOCK)
    private val points = ArrayDeque<SeekPoint>()
    private var end = 0L
    private val first get() = (end - blocks.size.toLong() * BLOCK).coerceAtLeast(0L)
    private var finished = false
    private var failed = false
    @Volatile var expired = false
        private set

    init {
        require(blocks.isNotEmpty())
    }

    fun append(bytes: ByteArray, count: Int): Boolean = synchronized(lock) {
        if (finished) return false
        var copied = 0
        while (copied < count) {
            val index = ((end / BLOCK) % blocks.size).toInt()
            val block = blocks[index] ?: ByteArray(BLOCK).also { blocks[index] = it }
            val offset = (end % BLOCK).toInt()
            val size = minOf(BLOCK - offset, count - copied)
            bytes.copyInto(block, offset, copied, copied + size)
            copied += size
            end += size
        }
        lock.notifyAll()
        true
    }

    fun read(position: Long, out: ByteArray, offset: Int, length: Int): Int = synchronized(lock) {
        if (length == 0) return 0
        while (position == end && !finished) {
            try {
                lock.wait()
            } catch (_: InterruptedException) {
                // Loader cancellation on a seek must leave the writer alone.
                throw InterruptedIOException()
            }
        }
        if (position < first) {
            expired = true
            throw IOException("Live rewind window expired")
        }
        if (position >= end) {
            if (failed) throw IOException("Live stream ended unexpectedly")
            return C.RESULT_END_OF_INPUT
        }
        val block = blocks[((position / BLOCK) % blocks.size).toInt()] ?: throw InterruptedIOException()
        val from = (position % BLOCK).toInt()
        val size = minOf(length.toLong(), (BLOCK - from).toLong(), end - position).toInt()
        block.copyInto(out, offset, from, from + size)
        size
    }

    fun finish(failed: Boolean = false) = synchronized(lock) {
        this.failed = this.failed || failed
        finished = true
        lock.notifyAll()
    }

    fun release() = synchronized(lock) {
        finish()
        blocks.fill(null)
        points.clear()
    }

    // Sample timestamps, rather than download time or average bitrate, track
    // bursty feeds. Never index the same packets again during a local rewind.
    fun sample(timeUs: Long, position: Long) = synchronized(lock) {
        if (finished || timeUs < 0 || position < first) return
        val last = points.lastOrNull()
        if (last != null && (timeUs < last.timeUs + 500_000 || position <= last.position)) return
        points.addLast(SeekPoint(timeUs, position))
        while (points.first().timeUs < timeUs - HISTORY_US - PREROLL_US || points.first().position < first) {
            points.removeFirst()
        }
    }

    // Use the same packet retention and decoder preroll limits as anchor().
    fun historyMs(positionMs: Long): Long = synchronized(lock) {
        if (finished || points.isEmpty()) return 0L
        val earliest = if (first == 0L) 0L else {
            val retained = points.firstOrNull { it.position >= first } ?: return 0L
            retained.timeUs + PREROLL_US
        }
        val start = maxOf(earliest, points.last().timeUs - HISTORY_US)
        (minOf(positionMs, points.last().timeUs / 1000) - start / 1000).coerceAtLeast(0L)
    }

    // Start parsing before the target so the decoder can find a keyframe.
    // The extractor keeps its original timestamp origin across these seeks.
    private fun anchor(timeUs: Long): SeekPoint? {
        val newest = points.lastOrNull() ?: return null
        if (timeUs !in (newest.timeUs - HISTORY_US)..newest.timeUs || timeUs < 0) return null
        val wanted = timeUs - PREROLL_US
        val point = points.lastOrNull { it.timeUs <= wanted }
        if (point == null && first == 0L) return SeekPoint.START
        return point?.takeIf { it.position >= first }
    }

    fun contains(targetMs: Long): Boolean = synchronized(lock) {
        !finished && anchor(targetMs * 1000) != null
    }

    override fun isSeekable() = true
    override fun getDurationUs() = C.TIME_UNSET
    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints = synchronized(lock) {
        SeekMap.SeekPoints(anchor(timeUs) ?: SeekPoint.START)
    }
}

@UnstableApi
private class IndexedLiveTs(extractor: TsExtractor, private val buffer: TimeshiftBuffer) :
    ForwardingExtractor(extractor) {
    private var position = 0L

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        position = input.position
        return super.read(input, seekPosition)
    }

    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(map: SeekMap) = super.seekMap(buffer)

            override fun track(id: Int, type: Int): TrackOutput {
                val track = super.track(id, type)
                if (type != C.TRACK_TYPE_VIDEO) return track
                return object : ForwardingTrackOutput(track) {
                    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                        buffer.sample(timeUs, position)
                        super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                    }
                }
            }
        })
    }
}
