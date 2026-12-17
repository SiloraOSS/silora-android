package org.siloserver.silo.tv.ui.screens.livetv

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.InterruptedIOException
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.siloserver.silo.common.livetv.clockSeconds

/**
 * Some providers send a fixed-length snapshot even though the archive is growing.
 * The loader reaches its end before the viewer does. Continue the same extractor
 * only when the server proves the new range follows the bytes we already played.
 */
@UnstableApi
internal class GrowingReplaySource(
    private val source: DataSource,
    private val programEnd: Long,
    private val trace: ChannelTrace?,
    private val refresh: ((Long) -> Unit)? = null,
) : DataSource by source {
    private lateinit var request: DataSpec
    private var position = 0L
    private var end = 0L
    private var openedAt = 0L
    private var snapshotTime = 0L
    private var terminal = false
    private val tail = ByteArray(4_096)
    private val pending = Buffer()

    override fun open(dataSpec: DataSpec): Long {
        request = dataSpec
        position = dataSpec.position
        openedAt = SystemClock.elapsedRealtime()
        snapshotTime = clockSeconds()
        pending.clear()
        terminal = false
        val length = source.open(dataSpec)
        // Exclude bounded reads, unknown lengths and the extractor's short
        // end-of-file probe for TS timestamps.
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong() && length >= 256 * 1024 &&
            (position == 0L || matchesRange(position, length))) position + length else 0L
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (terminal) return C.RESULT_END_OF_INPUT
        var count = readNext(buffer, offset, length)
        if (count == C.RESULT_END_OF_INPUT && end > 0 && position == end && clockSeconds() < programEnd) {
            terminal = true
            if (!continueArchive()) return C.RESULT_END_OF_INPUT
            terminal = false
            count = readNext(buffer, offset, length)
        }
        if (count > 0 && end > 0) {
            position += count
            val remaining = end - position
            if (remaining in 0L until tail.size.toLong()) {
                val to = tail.size - remaining.toInt()
                val size = minOf(to, count)
                buffer.copyInto(tail, to - size, offset + count - size, offset + count)
            }
        }
        return count
    }

    private fun readNext(buffer: ByteArray, offset: Int, length: Int): Int =
        if (pending.size > 0) pending.read(buffer, offset, length) else source.read(buffer, offset, length)

    private fun matchesRange(start: Long, length: Long): Boolean {
        val range = source.responseHeaders.entries.firstOrNull { it.key.equals("Content-Range", true) }
            ?.value?.singleOrNull()
        return range == "bytes $start-${start + length - 1}/${start + length}"
    }

    private fun continueArchive(): Boolean {
        fun stop(reason: String): Boolean {
            trace?.stopped(reason)
            return false
        }
        val start = end - tail.size
        val next = request.buildUpon().setPosition(start).build()
        val overlap = ByteArray(tail.size)
        try {
            // An unchanged tail can mean we arrived between two writes.
            repeat(3) {
                source.close()
                paceRequest()
                if (clockSeconds() >= programEnd) return stop("boundary")
                val now = clockSeconds()
                val length = source.open(next)
                trace?.request(start, length, SystemClock.elapsedRealtime() - openedAt)
                if (length < tail.size) return stop("short")
                if (!matchesRange(start, length)) return stop("range")
                var read = 0
                while (read < overlap.size) {
                    val count = source.read(overlap, read, overlap.size - read)
                    if (count <= 0) return stop("truncated")
                    read += count
                }
                if (!overlap.contentEquals(tail)) {
                    if (refresh != null && length >= 2 * tail.size) return findContinuation(refresh)
                    return stop("overlap")
                }
                if (length >= 2 * tail.size) {
                    trace?.extended(length - tail.size)
                    end = start + length
                    snapshotTime = now
                    return true
                }
            }
        } catch (_: IOException) {
            // Let the remaining video play, then use the normal saved-time retry.
            return stop("io")
        }
        return stop("unchanged")
    }

    // Some panels return the requested Content-Range but different bytes.
    // While buffered frames play, try once from a nearby provider minute
    // without a Range header. Never splice by clock or byte count alone.
    private fun findContinuation(refresh: (Long) -> Unit): Boolean {
        source.close()
        // Avoid accepting a run of identical padding as a position.
        if (tail.all { it == tail[0] } || (188 until tail.size).all { tail[it] == tail[it - 188] }) {
            trace?.stopped("padding")
            return false
        }
        paceRequest()
        val now = clockSeconds()
        if (now >= programEnd) return false
        refresh(snapshotTime)
        val length = source.open(request.buildUpon().setPosition(0).build())
        trace?.request(0, length, SystemClock.elapsedRealtime() - openedAt)
        val needle = tail.toByteString()
        val block = ByteArray(32 * 1024)
        var read = 0L
        // Bound both the extra transfer and the wait. Keep only the possible
        // overlap between blocks and any bytes that follow a verified match.
        val limit = minOf(length, 64L * 1024 * 1024)
        while (read < limit && SystemClock.elapsedRealtime() - openedAt < 15_000L) {
            val count = source.read(block, 0, minOf(block.size.toLong(), limit - read).toInt())
            if (count <= 0) break
            read += count
            pending.write(block, 0, count)
            val match = pending.indexOf(needle)
            if (match >= 0) {
                pending.skip(match + needle.size)
                val joinedAt = read - pending.size
                if (length - joinedAt < tail.size) break
                snapshotTime = now
                position = joinedAt
                end = length
                trace?.extended(length - joinedAt)
                return true
            }
            if (pending.size >= needle.size) pending.skip(pending.size - needle.size + 1L)
        }
        pending.clear()
        trace?.stopped("overlap scannedBytes=$read")
        return false
    }

    // Pace a fast reader on the loader thread. A seek or release interrupts it.
    private fun paceRequest() {
        val wait = 5_000L - (SystemClock.elapsedRealtime() - openedAt)
        if (wait > 0) {
            try {
                Thread.sleep(wait)
            } catch (_: InterruptedException) {
                throw InterruptedIOException()
            }
        }
        openedAt = SystemClock.elapsedRealtime()
    }
}
