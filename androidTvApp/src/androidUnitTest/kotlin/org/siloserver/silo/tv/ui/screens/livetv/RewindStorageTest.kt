package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import androidx.media3.common.util.UnstableApi
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.ProgramSeekRange
import org.siloserver.silo.common.livetv.ProgramSeekSource
import org.siloserver.silo.common.livetv.progressAt

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class RewindStorageTest {
    private val block = 64 * 1024

    private inner class Files : RewindFiles {
        private val segments = mutableSetOf<RewindFile>()
        @Volatile var closed = false
        @Volatile var disconnected = false
        var deleted = 0

        fun storage(minutes: Int = 30, onFailure: () -> Unit = { error("Unexpected fallback") }) =
            RewindStorage(minutes, { this }, onFailure, segmentBytes = 2 * block)

        override fun capacityBytes() = 4L * block

        override fun create() = object : RewindFile {
            val data = ByteArray(2 * block)
            var written = 0
            override fun write(bytes: ByteArray, count: Int) {
                if (disconnected) throw IOException()
                bytes.copyInto(data, written, endIndex = count)
                written += count
            }

            override fun read(position: Long, out: ByteArray, offset: Int, length: Int): Int {
                if (disconnected) throw IOException()
                val n = minOf(4093, length, written - position.toInt())
                data.copyInto(out, offset, position.toInt(), position.toInt() + n)
                return n
            }

            override fun delete() {
                if (segments.remove(this)) deleted++
            }
        }.also { segments.add(it) }

        override fun close() {
            segments.toList().forEach { it.delete() }
            closed = true
        }
    }

    private suspend fun await(done: () -> Boolean) = withTimeout(5_000) {
        while (!done()) delay(5)
    }

    @Test fun replayCrossesDiskAndMemoryAfterSegmentRotation() = runBlocking {
        val files = Files()
        val storage = files.storage()
        val buffer = TimeshiftBuffer(block, storage)
        buffer.startStorage(this)
        try {
            val source = ByteArray(block * 5) { (it / block + it * 17).toByte() }
            for (index in 0..4) {
                buffer.append(source.copyOfRange(index * block, (index + 1) * block), block)
                await { storage.written == (index + 1L) * block }
                buffer.sample(index * 15_000_000L, index.toLong() * block)
            }
            assertEquals(1, files.deleted)
            assertFalse(buffer.contains(5_000))
            assertTrue(buffer.contains(35_000))
            val start = 3 * block - 5
            val out = ByteArray(block + 10)
            var read = 0
            while (read < out.size) {
                val size = buffer.read(start.toLong() + read, out, read, out.size - read)
                assertTrue(size > 0)
                read += size
            }
            assertContentEquals(source.copyOfRange(start, start + out.size), out)
            assertFailsWith<IOException> { buffer.read(0, out, 0, 1) }
            assertTrue(buffer.expired)
        } finally {
            buffer.release()
        }
        await { files.closed }
        assertEquals(3, files.deleted)
    }

    @Test fun selectedLimitAppliesToSeekPointsAndReportedHistory() = runBlocking {
        for (minutes in listOf(30, 60, 120)) {
            val files = Files()
            val storage = files.storage(minutes)
            val buffer = TimeshiftBuffer(block, storage)
            buffer.startStorage(this)
            try {
                buffer.append(ByteArray(block), block)
                await { storage.written == block.toLong() }
                for (second in 0L..121L * 60) buffer.sample(second * 1_000_000, second * 8)
                val oldest = (121L - minutes) * 60_000
                assertFalse(buffer.contains(oldest - 1))
                assertTrue(buffer.contains(oldest))
                assertEquals((oldest / 1000 - 5) * 8, buffer.getSeekPoints(oldest * 1000).first.position)
                val limit = minutes * 60_000L
                assertEquals(limit, buffer.historyMs(121 * 60_000L))
                assertEquals(15_000L, buffer.historyMs(121 * 60_000L, limit - 15_000))
                // Halfway through an hour, every storage size can reach the start locally.
                val live = 121 * 60_000L
                val retained = requireNotNull(buffer.seekablePositions(live, 0L))
                val show = GuideProgram(91 * 60L, 151 * 60L, "News", "", "2026-12-16:16-00")
                val range = ProgramSeekRange(show, live, retained.first, 3, retained.last)
                val banner = LiveBannerState().apply { panel = LiveBanner.Controls }
                banner.beginLiveSeek(range, 0L)
                assertEquals(.5f, show.progressAt(banner.liveMarker(range)))
                repeat(30) { banner.moveMarker(-1, 15, range.last, range) }
                assertEquals(0L, banner.liveMarker(range))
                assertEquals(ProgramSeekSource.Local, range.source(0L))
                assertTrue(buffer.contains(show.start * 1000, 30 * 60_000L))
                assertTrue(buffer.contains(oldest, limit))
                assertFalse(buffer.contains(oldest, limit + 1))
            } finally {
                buffer.release()
            }
            await { files.closed }
        }
    }

    @Test fun slowFolderOpenCannotBlockTheLiveWriterOrStoreOverwrittenBytes() = runBlocking {
        val gate = CountDownLatch(1)
        val files = Files()
        val failures = AtomicInteger()
        val storage = RewindStorage(30, {
            check(gate.await(5, TimeUnit.SECONDS))
            files
        }, { failures.incrementAndGet() }, segmentBytes = 2 * block)
        val buffer = TimeshiftBuffer(block, storage)
        buffer.startStorage(this)
        try {
            buffer.append(ByteArray(block) { 1 }, block)
            buffer.append(ByteArray(block) { 2 }, block)
            val out = ByteArray(8)
            assertEquals(out.size, buffer.read(block.toLong(), out, 0, out.size))
            assertContentEquals(ByteArray(8) { 2 }, out)
            gate.countDown()
            await { files.closed }
            assertEquals(1, failures.get())
            assertEquals(0L, storage.written)
            assertFalse(buffer.expired)
        } finally {
            gate.countDown()
            buffer.release()
        }
    }

    @Test fun failedWriteLeavesTheMemoryWindowAndLiveWriterIntact() = runBlocking {
        val files = Files()
        val failures = AtomicInteger()
        val storage = files.storage { failures.incrementAndGet() }
        val buffer = TimeshiftBuffer(2 * block, storage)
        buffer.startStorage(this)
        try {
            val bytes = ByteArray(block) { it.toByte() }
            buffer.append(bytes, block)
            await { storage.written == block.toLong() }
            buffer.sample(0, 0)
            buffer.sample(120_000_000, block / 2L)
            assertTrue(buffer.contains(15_000))
            files.disconnected = true
            buffer.append(bytes, block)
            await { files.closed && failures.get() > 0 }
            assertFalse(storage.active)
            assertFalse(buffer.contains(15_000))
            assertEquals(90_000L, buffer.historyMs(120_000))
            assertTrue(buffer.append(bytes, block))
            val out = ByteArray(17)
            assertEquals(out.size, buffer.read(2L * block + 10, out, 0, out.size))
            assertContentEquals(bytes.copyOfRange(10, 27), out)
            assertFalse(buffer.expired)
            assertEquals(1, failures.get())
        } finally {
            buffer.release()
        }
    }

    @Test fun losingTheDriveDuringAnOlderSeekExpiresTheReader() = runBlocking {
        val files = Files()
        val failures = AtomicInteger()
        val storage = files.storage { failures.incrementAndGet() }
        val buffer = TimeshiftBuffer(block, storage)
        buffer.startStorage(this)
        try {
            for (i in 1..2) {
                buffer.append(ByteArray(block) { i.toByte() }, block)
                await { storage.written == i.toLong() * block }
            }
            files.disconnected = true
            assertFailsWith<IOException> { buffer.read(0, ByteArray(1), 0, 1) }
            assertTrue(buffer.expired)
            assertFalse(storage.active)
            assertEquals(1, failures.get())
            await { files.closed }
        } finally {
            buffer.release()
        }
    }
}
