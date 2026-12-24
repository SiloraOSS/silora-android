package org.siloserver.silo.common.livetv

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

/**
 * A split tile reads directly from its one connection. On promotion, hand
 * that open source to the normal rewind writer without resetting Media3.
 * Never wait on a provider read from the main thread.
 */
@UnstableApi
class TileTimeshift(private val upstream: DataSource) : DataSource by upstream, SeekMap {
    private enum class State { New, DirectRead, Open, Writing, Closed }

    private var state = State.New
    private var position = 0L
    private var released = false
    private var writerScope: CoroutineScope? = null
    @Volatile private var rewind: TimeshiftBuffer? = null

    // Media3 caches seekability at prepare time. The controls only receive
    // a buffer after promotion, and only post-promotion samples are indexed.
    fun extractors() = liveExtractors(this) { rewind }
    override fun isSeekable() = true
    override fun getDurationUs() = C.TIME_UNSET
    override fun getSeekPoints(timeUs: Long) =
        rewind?.getSeekPoints(timeUs) ?: SeekMap.SeekPoints(SeekPoint.START)

    @Synchronized
    fun promote(scope: CoroutineScope, capacity: Int, storage: RewindStorage?): TimeshiftBuffer {
        rewind?.let { return it }
        val buffer = TimeshiftBuffer(capacity, storage, position)
        if (released || state == State.Closed) {
            buffer.release()
            return buffer
        }
        rewind = buffer
        writerScope = scope
        if (state == State.Open) startWriter()
        return buffer
    }

    private fun startWriter() {
        state = State.Writing
        checkNotNull(rewind).startWriter(checkNotNull(writerScope), upstream)
        writerScope = null
    }

    override fun open(dataSpec: DataSpec): Long {
        synchronized(this) {
            if (released) throw IOException("Live tile released")
            if (state == State.Writing) {
                position = dataSpec.position
                return C.LENGTH_UNSET.toLong()
            }
            if (state != State.New || dataSpec.position != 0L) throw IOException("Live tile cannot reopen")
            state = State.DirectRead
        }
        var opened = false
        try {
            upstream.open(dataSpec)
            opened = true
            return C.LENGTH_UNSET.toLong()
        } finally {
            endDirectRead(if (opened) 0 else C.RESULT_END_OF_INPUT)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val history = synchronized(this) {
            if (released) throw IOException("Live tile released")
            when (state) {
                State.Writing -> checkNotNull(rewind)
                State.Open -> {
                    state = State.DirectRead
                    null
                }
                else -> throw IOException("Live tile is not open")
            }
        }
        if (history != null) {
            return history.read(position, buffer, offset, length).also { if (it > 0) position += it }
        }

        var count = C.RESULT_END_OF_INPUT
        try {
            count = upstream.read(buffer, offset, length)
            return count
        } finally {
            endDirectRead(count, buffer, offset)
        }
    }

    private fun endDirectRead(count: Int, bytes: ByteArray? = null, offset: Int = 0) {
        synchronized(this) {
            if (!released && count >= 0) {
                if (count > 0) {
                    // Promotion can arrive while a read is in flight. Retain
                    // this last packet exactly once before starting the writer.
                    rewind?.append(checkNotNull(bytes), count, offset)
                    position += count
                }
                state = State.Open
                if (rewind != null) startWriter()
                return
            }
            state = State.Closed
            rewind?.finish()
        }
        closeUpstream()
    }

    override fun close() = Unit // Media3 closes the reader on every rewind.

    fun release() {
        synchronized(this) {
            if (released) return
            released = true
            rewind?.release()
            // The owner cancels the transport first. In-flight reads and the
            // writer close their own source as they unwind.
            if (state != State.Open) return
            state = State.Closed
        }
        // Even after cancellation, closing the response can write a TLS shutdown
        // record. Run it off the player thread and outside the retiring tune's scope.
        Dispatchers.IO.asExecutor().execute(::closeUpstream)
    }

    private fun closeUpstream() {
        try {
            upstream.close()
        } catch (_: IOException) {
            // Cancelled tune.
        }
    }
}
