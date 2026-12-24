package org.siloserver.silo.common.livetv

import android.app.Application
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LiveTimeshiftTest {
    private val block = 64 * 1024

    @Test fun memoryBudgetReservesSpaceForPlayback() {
        val mib = 1024 * 1024
        assertEquals(0, timeshiftBytes(24 * mib))
        assertEquals(8 * mib, timeshiftBytes(32 * mib))
        assertEquals(48 * mib, timeshiftBytes(96 * mib))
        assertEquals(96 * mib, timeshiftBytes(512 * mib))
    }

    @Test fun readerSeeksWithoutReopeningTheProvider() = runBlocking {
        val bytes = ByteArray(block * 2) { (it * 17).toByte() }
        val data = ByteArrayDataSource(bytes)
        var opens = 0
        val reader = LiveTimeshift(object : DataSource by data {
            override fun open(dataSpec: DataSpec): Long {
                opens++
                return data.open(dataSpec)
            }
        }, this, bytes.size)
        for (start in listOf(0, block + 175, 125, block - 2)) {
            reader.open(DataSpec(Uri.EMPTY).subrange(start.toLong()))
            val output = ByteArray(4100)
            var size = 0
            while (size < output.size) {
                val read = reader.read(output, size, output.size - size)
                assertTrue(read > 0)
                size += read
            }
            assertContentEquals(bytes.copyOfRange(start, start + output.size), output)
            reader.close()
        }
        reader.buffer.release()
        assertEquals(1, opens)
    }

    @Test fun promotionKeepsTheInFlightReadAndRewindsWithoutReopening() = runBlocking {
        val bytes = ByteArray(block) { (it * 17).toByte() }
        val data = ByteArrayDataSource(bytes)
        val reading = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val closed = CountDownLatch(1)
        var opens = 0
        var reads = 0
        val tile = TileTimeshift(object : DataSource by data {
            override fun open(dataSpec: DataSpec): Long {
                opens++
                return data.open(dataSpec)
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (++reads == 2) {
                    reading.countDown()
                    assertTrue(resume.await(5, TimeUnit.SECONDS))
                }
                return data.read(buffer, offset, length)
            }

            override fun close() {
                data.close()
                closed.countDown()
            }
        })
        try {
            val spec = DataSpec(Uri.EMPTY)
            tile.open(spec)
            val out = ByteArray(512)
            assertEquals(127, tile.read(out, 0, 127))
            assertEquals(1, reads) // No background pump while split.
            val pending = async(Dispatchers.IO) { tile.read(out, 127, 72) }
            assertTrue(reading.await(5, TimeUnit.SECONDS))
            tile.promote(this, block, null)
            assertEquals(2, reads)
            resume.countDown()
            assertEquals(72, pending.await())
            assertEquals(313, tile.read(out, 199, 313))
            assertContentEquals(bytes.copyOf(out.size), out)
            assertTrue(closed.await(5, TimeUnit.SECONDS))
            tile.close()
            tile.open(spec.subrange(127))
            assertEquals(out.size, tile.read(out, 0, out.size))
            assertContentEquals(bytes.copyOfRange(127, 127 + out.size), out)
            assertEquals(1, opens)
        } finally {
            resume.countDown()
            tile.release()
        }
    }

    @Test fun promotedSeekIndexIgnoresOldPacketsAndRequiresRetainedPreroll() {
        val origin = 8L * block + 123
        val buffer = TimeshiftBuffer(block, origin = origin)
        buffer.append(ByteArray(block), block)
        buffer.sample(50_000_000, origin - 20)
        buffer.sample(60_000_000, origin + 100)
        buffer.sample(70_000_000, origin + 1_000)
        buffer.sample(80_000_000, origin + 2_000)
        assertFalse(buffer.contains(55_000))
        assertFalse(buffer.contains(64_999))
        assertTrue(buffer.contains(65_000))
        assertEquals(15_000L, buffer.historyMs(80_000))
        assertEquals(origin + 100, buffer.getSeekPoints(0).first.position)
        assertEquals(origin + 1_000, buffer.getSeekPoints(75_000_000).first.position)
        buffer.append(ByteArray(101), 101)
        assertFalse(buffer.contains(65_000))
        assertEquals(5_000L, buffer.historyMs(80_000))
        buffer.release()
    }

    @Test fun removedOrFailedUnpromotedTilesCloseTheOnlyConnectionOnce() {
        for (fail in listOf(false, true)) {
            val data = ByteArrayDataSource(ByteArray(10))
            val releasedFrom = Thread.currentThread()
            val closed = CountDownLatch(1)
            var closedFrom: Thread? = null
            var closes = 0
            val tile = TileTimeshift(object : DataSource by data {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (fail) throw IOException()
                    return data.read(buffer, offset, length)
                }

                override fun close() {
                    closes++
                    data.close()
                    closedFrom = Thread.currentThread()
                    closed.countDown()
                }
            })
            tile.open(DataSpec(Uri.EMPTY))
            if (fail) {
                assertFailsWith<IOException> { tile.read(ByteArray(4), 0, 4) }
                assertEquals(1, closes)
            }
            tile.close()
            tile.release()
            tile.release()
            assertTrue(closed.await(5, TimeUnit.SECONDS))
            if (!fail) assertTrue(closedFrom !== releasedFrom, "Tile removal must close the stream off the UI thread")
            assertEquals(1, closes)
            assertFailsWith<IOException> { tile.open(DataSpec(Uri.EMPTY)) }
        }
    }

    @Test fun overwrittenPositionsNeverReadNewerVideoAtTheSameOffset() {
        val buffer = TimeshiftBuffer(block)
        val bytes = ByteArray(block) { it.toByte() }
        buffer.append(bytes, block)
        buffer.sample(0, 0)
        buffer.sample(10_000_000, 25_000)
        buffer.sample(20_000_000, 50_000)
        assertTrue(buffer.contains(5_000))
        buffer.append(bytes, 1234)
        assertFalse(buffer.contains(5_000))
        assertTrue(buffer.contains(15_000))
        assertEquals(5_000L, buffer.historyMs(20_000))
        assertEquals(25_000L, buffer.getSeekPoints(15_000_000).first.position)
        assertFailsWith<IOException> { buffer.read(0, ByteArray(100), 0, 100) }
        assertTrue(buffer.expired)
        buffer.release()
        assertFalse(buffer.contains(15_000))
        assertFalse(buffer.append(bytes, 1))
    }

    @Test fun firstSelectableMillisecondIncludesTheFullDecoderPreroll() {
        val buffer = TimeshiftBuffer(block)
        buffer.append(ByteArray(block), block)
        buffer.sample(0, 0)
        buffer.sample(10_000_234, 25_000)
        buffer.sample(20_000_999, 50_000)
        buffer.append(ByteArray(1234), 1234)
        val retained = requireNotNull(buffer.seekablePositions(18_000, 0))
        assertEquals(15_001L..20_000L, retained)
        assertTrue(buffer.contains(retained.first))
        assertTrue(buffer.contains(retained.last))
        assertFalse(buffer.contains(retained.first - 1))
        assertFalse(buffer.contains(retained.last + 1))
        buffer.release()
        assertEquals(null, buffer.seekablePositions(18_000, 0))
    }

    @Test fun limitAppliesEvenOnLowBitrateFeedsAndOldSamplesCannotMoveTheEdge() {
        val buffer = TimeshiftBuffer(block)
        buffer.append(ByteArray(block), block)
        for (second in 0L..120L) buffer.sample(second * 1_000_000, second * 500)
        buffer.sample(5_000_000, 2500)
        assertFalse(buffer.contains(29_999))
        assertTrue(buffer.contains(30_000))
        assertFalse(buffer.contains(121_000))
        assertEquals(90_000L, buffer.historyMs(120_000))
        assertEquals(75_000L, buffer.historyMs(105_000))
    }

    @Test fun crossingIntoAnArchiveHonorsTheLiveGuardAndPausedState() {
        val show = GuideProgram(100, 3700, "News", "", "2026-12-14:06-00")
        fun rewind(delay: Long, days: Int) =
            show.rewindLive(listOf(show), days, 1_000_000, delay, paused = true, fromTimeshift = true)
        assertEquals(null, rewind(30_000, 0))
        assertEquals(ReplayRequest(show, 825_000, true), rewind(30_000, 1))
        assertEquals(ReplayRequest(show, 810_000, true), rewind(75_000, 1))
    }
}
