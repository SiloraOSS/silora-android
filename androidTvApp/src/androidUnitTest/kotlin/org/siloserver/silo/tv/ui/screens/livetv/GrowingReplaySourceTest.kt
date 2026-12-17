package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayOutputStream
import java.time.Duration
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class GrowingReplaySourceTest {
    private val first = ByteArray(310_001) { (it * 23).toByte() }
    private val extended = first + ByteArray(47_000) { (it * 7).toByte() }

    @Test fun growingRangePreservesEveryByteAndClosesTheOldRequestFirst() {
        assertContentEquals(extended, play(first, extended, expectedOpens = 5))
        assertContentEquals(extended, play(first, extended, expectedOpens = 6, staleOnce = true))
    }

    @Test fun changedOrMissingRangeAndStaleReplayStopAtOriginalEnd() {
        val changed = extended.clone().apply { this[first.lastIndex]++ }
        assertContentEquals(first, play(first, changed))
        assertContentEquals(first, play(first, extended, wrongRange = true))
        assertContentEquals(first, play(first, first, expectedOpens = 4))
    }

    @Test fun timestampProbeAndFinishedShowNeverExtend() {
        val probe = first.copyOf(112_800)
        assertContentEquals(probe, play(probe, extended, expectedOpens = 1))
        assertContentEquals(first, play(first, extended, expectedOpens = 1, programEnd = 0))
    }

    @Test fun shiftedTailContinuesOnlyOnAnExactMatchAndPreservesBytesAfterTheJoin() {
        val shifted = ByteArray(4_777) + extended
        // The synthetic first recording repeats every 256 bytes. Give its
        // tail a unique marker across multiple loader reads.
        val original = first.clone().apply { this[lastIndex - 7]++ }
        val fresh = shifted.clone().apply { this[4_777 + first.lastIndex - 7]++ }
        assertContentEquals(original + extended.copyOfRange(first.size, extended.size),
            play(original, fresh, expectedOpens = 6, refresh = true))
        assertContentEquals(original, play(original, shifted, expectedOpens = 3, refresh = true))
    }

    private fun play(
        original: ByteArray,
        next: ByteArray,
        wrongRange: Boolean = false,
        expectedOpens: Int = 2,
        staleOnce: Boolean = false,
        programEnd: Long = Long.MAX_VALUE,
        refresh: Boolean = false,
    ): ByteArray {
        var opens = 0
        var active = false
        var start = 0L
        fun current() = if (opens == 1 || (opens == 2 && staleOnce)) original else next
        val bytes = ByteArrayDataSource { current() }
        val http = object : DataSource by bytes {
            override fun open(dataSpec: DataSpec): Long {
                check(!active)
                active = true
                check(++opens <= expectedOpens)
                start = dataSpec.position
                return bytes.open(dataSpec)
            }

            override fun getResponseHeaders() = mapOf("Content-Range" to listOf(
                "bytes ${if (wrongRange) 0L else start}-${current().lastIndex}/${current().size}",
            ))

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                ShadowSystemClock.advanceBy(if (refresh) Duration.ofMillis(50) else Duration.ofSeconds(2))
                return bytes.read(buffer, offset, minOf(length, 1_987))
            }

            override fun close() {
                active = false
                bytes.close()
                // Keep the real loader's pacing sleep out of the test.
                ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
            }
        }
        val stream = GrowingReplaySource(http, programEnd, null, if (refresh) ({ check(!active) }) else null)
        stream.open(DataSpec(Uri.parse("https://test.invalid/archive.ts")))
        val video = ByteArrayOutputStream()
        val buffer = ByteArray(4_096)
        while (true) {
            val count = stream.read(buffer, 5, buffer.size - 5)
            if (count < 0) break
            video.write(buffer, 5, count)
        }
        stream.close()
        assertFalse(active, "Closing replay must also close the final media request")
        assertEquals(expectedOpens, opens)
        return video.toByteArray()
    }
}
