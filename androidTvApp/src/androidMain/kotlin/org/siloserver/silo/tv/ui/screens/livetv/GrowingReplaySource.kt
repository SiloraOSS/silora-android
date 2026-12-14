package org.siloserver.silo.tv.ui.screens.livetv

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.InterruptedIOException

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
) : DataSource by source {
    private lateinit var request: DataSpec
    private var position = 0L
    private var end = 0L
    private var openedAt = 0L
    private var terminal = false
    private val tail = ByteArray(4_096)

    override fun open(dataSpec: DataSpec): Long {
        request = dataSpec
        position = dataSpec.position
        openedAt = SystemClock.elapsedRealtime()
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
        var count = source.read(buffer, offset, length)
        if (count == C.RESULT_END_OF_INPUT && end > 0 && position == end && clockSeconds() < programEnd) {
            terminal = true
            if (!continueArchive()) return C.RESULT_END_OF_INPUT
            terminal = false
            count = source.read(buffer, offset, length)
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

    private fun matchesRange(start: Long, length: Long): Boolean {
        val range = source.responseHeaders.entries.firstOrNull { it.key.equals("Content-Range", true) }
            ?.value?.singleOrNull()
        return range == "bytes $start-${start + length - 1}/${start + length}"
    }

    private fun continueArchive(): Boolean {
        val start = end - tail.size
        val next = request.buildUpon().setPosition(start).build()
        val overlap = ByteArray(tail.size)
        try {
            // An unchanged tail can mean we arrived between two writes.
            repeat(3) {
                source.close()
                paceRequest()
                if (clockSeconds() >= programEnd) return false
                val length = source.open(next)
                trace?.request(start, length, SystemClock.elapsedRealtime() - openedAt)
                if (length < tail.size || !matchesRange(start, length)) return false
                var read = 0
                while (read < overlap.size) {
                    val count = source.read(overlap, read, overlap.size - read)
                    if (count <= 0) return false
                    read += count
                }
                if (!overlap.contentEquals(tail)) return false
                if (length >= 2 * tail.size) {
                    trace?.extended(length - tail.size)
                    end = start + length
                    return true
                }
            }
        } catch (_: IOException) {
            // Let the remaining video play, then use the normal saved-time retry.
        }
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
