package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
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
