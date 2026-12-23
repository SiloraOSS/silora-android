package org.siloserver.silo.common.livetv

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal const val REWIND_SEGMENT_BYTES = 32 * 1024 * 1024

internal interface RewindFiles {
    fun capacityBytes(): Long
    fun create(): RewindFile
    fun close()
}

internal interface RewindFile {
    fun write(bytes: ByteArray, count: Int)
    fun read(position: Long, out: ByteArray, offset: Int, length: Int): Int
    fun delete()
}

/**
 * The network writer only signals when it has completed another RAM block.
 * One IO worker drains those blocks and serves older reads, so no file operations
 * run under the player's lock and a slow drive cannot stall the live feed.
 */
class RewindStorage internal constructor(
    minutes: Int,
    private val open: () -> RewindFiles,
    private val onFailure: () -> Unit,
    private val trace: TransportTrace? = null,
    private val segmentBytes: Int = REWIND_SEGMENT_BYTES,
) {
    val historyUs = (minutes.takeIf { it in RewindHistoryMinutes } ?: DEFAULT_REWIND_HISTORY_MINUTES) * 60_000_000L
    private val stopped = AtomicBoolean(false)
    val active get() = !stopped.get()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val pending = AtomicReference<FutureTask<ByteArray?>?>()
    @Volatile var written = 0L
        private set
    @Volatile private var oldest = 0L

    // Only the worker touches segments. Release also runs on the worker, even
    // if the player is disposed during a folder operation.
    private class Segment(val start: Long, val file: RewindFile, var lastWriteMs: Long)
    private val segments = ArrayDeque<Segment>()
    private var reads = 0L

    fun start(scope: CoroutineScope, copyBlock: (Long, ByteArray) -> Boolean) {
        scope.launch(Dispatchers.IO) {
            var files: RewindFiles? = null
            try {
                if (!active) return@launch
                files = open()
                // Limit file descriptors as well as space on large drives.
                val limit = minOf(files.capacityBytes() / segmentBytes, 512L).toInt()
                if (limit < 2) throw IOException()
                val block = ByteArray(REWIND_BLOCK)
                trace?.rewind("ready minutes=${historyUs / 60_000_000L} segments=$limit")
                for (signal in wake) {
                    while (isActive && active) {
                        pending.getAndSet(null)?.run()
                        if (!copyBlock(written, block)) break
                        append(files, limit, block)
                    }
                }
            } catch (_: IOException) {
                if (isActive) stop(failed = true)
            } finally {
                stop()
                files?.close()
                segments.clear()
                trace?.rewind("closed bytes=$written reads=$reads")
            }
        }
    }

    private fun append(files: RewindFiles, limit: Int, block: ByteArray) {
        val now = System.nanoTime() / 1_000_000L
        // Bound retention even during long pauses when the extractor's sample
        // index stops advancing. Exact seek limits use media timestamps.
        val cutoff = now - (historyUs + PREROLL_US) / 1000
        val rotate = written % segmentBytes == 0L || segments.last().lastWriteMs < cutoff
        if (rotate) {
            while (segments.size >= limit || (segments.firstOrNull()?.lastWriteMs ?: now) < cutoff) {
                val removed = segments.removeFirst()
                oldest = segments.firstOrNull()?.start ?: written
                removed.file.delete()
            }
            segments.addLast(Segment(written, files.create(), now))
            trace?.rewind("segment bytes=$written oldest=$oldest")
        }
        val current = segments.last()
        current.file.write(block, block.size)
        current.lastWriteMs = now
        written += block.size
    }

    fun signal() {
        if (active) wake.trySend(Unit)
    }

    fun first(memoryFirst: Long): Long =
        if (active && written >= memoryFirst) minOf(oldest, memoryFirst) else memoryFirst

    fun stop(failed: Boolean = false) {
        if (!stopped.compareAndSet(false, true)) return
        wake.close()
        pending.getAndSet(null)?.cancel(false)
        if (failed) {
            trace?.rewind("fallback")
            onFailure()
        }
    }

    private fun load(position: Long): ByteArray? {
        val part = segments.lastOrNull { it.start <= position } ?: return null
        val bytes = ByteArray(REWIND_BLOCK)
        var offset = 0
        while (offset < bytes.size) {
            val count = part.file.read(position - part.start + offset, bytes, offset, bytes.size - offset)
            if (count <= 0) throw IOException()
            offset += count
        }
        if (++reads == 1L) trace?.rewind("disk-read position=$position written=$written")
        return bytes
    }

    // Media3 has one reader. Read a whole block for its small TS packet reads.
    // A cancelled seek must never leave the worker writing into Media3's array.
    private var cachedAt = -1L
    private var cached: ByteArray? = null

    fun read(position: Long, out: ByteArray, offset: Int, length: Int): Int {
        val start = position - position % REWIND_BLOCK
        if (start != cachedAt) {
            val task = FutureTask { load(start) }
            pending.set(task)
            try {
                if (!wake.trySend(Unit).isSuccess) throw IOException()
                val block = task.get(3, TimeUnit.SECONDS) ?: throw IOException()
                cached = block
                cachedAt = start
            } catch (_: InterruptedException) {
                throw InterruptedIOException()
            } catch (_: CancellationException) {
                throw IOException()
            } catch (_: ExecutionException) {
                stop(failed = true)
                throw IOException()
            } catch (_: TimeoutException) {
                stop(failed = true)
                throw IOException()
            } finally {
                pending.compareAndSet(task, null)
            }
        }
        if (!active || position < oldest) throw IOException()
        val from = (position - start).toInt()
        val count = minOf(length, REWIND_BLOCK - from)
        checkNotNull(cached).copyInto(out, offset, from, from + count)
        return count
    }
}
