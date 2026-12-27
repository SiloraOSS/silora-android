package org.siloserver.silo.common.livetv

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class ProgramSeekRangeTest {
    @Test fun recordingSeekIsBoundedByMediaAndAvailableAirtime() {
        val show = GuideProgram(100, 700, "Match", "")
        assertEquals(0L, show.seekLimit(-1, 200))
        assertEquals(0L, show.seekLimit(200_000, 100))
        assertEquals(99_999L, show.seekLimit(200_000, 200))
        assertEquals(199_999L, show.seekLimit(200_000, 700))
        assertEquals(599_999L, show.seekLimit(800_000, 900))
    }

    @Test fun growingRecordingUsesTheWholeHourButLimitsSeeksToAvailableAirtime() {
        val hour = GuideProgram(100, 3700, "News", "")
        val now = hour.start + 900
        val target = 839_000L
        val limit = hour.seekLimit(900_000, now)
        assertEquals(839f / 3600, hour.progressAt(target))
        assertEquals(899_999L, limit)
        // An open stream can grow past the duration reported when it was first opened.
        assertEquals(925_000L, hour.seekLimit(900_000, now + 90, positionMs = 925_000))
        assertEquals(limit, hour.seekLimit(900_000, now, positionMs = 925_000))
        assertEquals(900_000L, hour.recordedMs(3_600_000, now))
        assertEquals(870_000L, hour.recordedMs(870_000, now))
        assertTrue(hour.progressAt(limit) <= .25f)
    }

    @Test fun liveSeekUsesTheFullHourAndPrefersTheTenMinutesRetainedLocally() {
        val hour = GuideProgram(100, 3700, "News", "", "2026-12-16:16-00")
        val start = hour.start * 1000
        val range = ProgramSeekRange(hour, start + 1_800_000, start + 1_200_000, archiveDays = 3)
        assertTrue(range.canSeek)
        assertEquals(0L, range.first)
        assertEquals(listOf(0L..1_800_000L), range.seekableRanges)
        assertEquals(.5f, hour.progressAt(range.last))
        assertEquals(ProgramSeekSource.Archive, range.source(0))
        assertEquals(ProgramSeekSource.Archive, range.source(1_199_999))
        assertEquals(ProgramSeekSource.Local, range.source(1_200_000))
        assertEquals(ProgramSeekSource.Local, range.source(1_799_999))
        assertEquals(ProgramSeekSource.Live, range.source(1_800_000))
        assertNull(range.source(1_800_001))
        assertNull(range.source(-1))
    }

    @Test fun bufferedEdgeCanRemainInThePreviousShowWhileTheArchiveGuardUsesWallTime() {
        val show = GuideProgram(100, 3700, "News", "", "2026-12-16:16-00")
        val range = ProgramSeekRange(show, nowMs = 300_000, oldestLocalMs = 270_000, archiveDays = 3,
            adaptiveDelayMs = 10_000)
        assertEquals(ProgramSeekSource.Archive, range.source(140_000))
        assertNull(range.source(140_001))
        assertEquals(ProgramSeekSource.Local, range.source(175_000))
        assertEquals(175_000L, range.markerOffset(15_000))
        assertEquals(15_000L, range.behindLiveMs(175_000))
        assertEquals(ProgramSeekSource.Live, range.source(190_000))
        assertEquals(listOf(0L..140_000L, 170_000L..190_000L), range.seekableRanges)
        assertEquals(190_000L, range.markerOffset(0))
        assertEquals(0L, range.behindLiveMs(190_000))
        assertNull(range.source(190_001))
        val boundary = range.copy(nowMs = 3_705_000)
        assertTrue(boundary.airing)
        assertEquals(ProgramSeekSource.Live, boundary.source(3_595_000))
    }

    @Test fun withoutCatchUpTheMarkerStopsAtTheOldestRetainedPoint() {
        val hour = GuideProgram(100, 3700, "News", "", "2026-12-16:16-00")
        val range = ProgramSeekRange(hour, nowMs = 1_900_000, oldestLocalMs = 1_300_000, archiveDays = 0)
        assertTrue(range.canSeek)
        assertEquals(1_200_000L, range.first)
        assertEquals(1_800_000L, range.last)
        assertEquals(listOf(1_200_000L..1_800_000L), range.seekableRanges)
        assertTrue(range.copy(oldestLocalMs = null).seekableRanges.isEmpty())
        assertEquals(range.first, range.constrain(0, forward = false))
        assertNull(range.source(range.first - 1))
        assertEquals(ProgramSeekSource.Local, range.source(range.first))
        assertFalse(range.copy(oldestLocalMs = null).canSeek)
        val unmatched = range.copy(program = hour.copy(archiveStart = null), archiveDays = 3)
        assertNull(unmatched.source(0))
        assertEquals(ProgramSeekSource.Local, unmatched.source(range.first))
    }

    @Test fun shortLocalHistoryDoesNotBypassTheArchiveGuard() {
        val hour = GuideProgram(100, 3700, "News", "", "2026-12-16:16-00")
        val range = ProgramSeekRange(hour, nowMs = 300_000, oldestLocalMs = 280_000, archiveDays = 3)
        assertEquals(listOf(0L..140_000L, 180_000L..200_000L), range.seekableRanges)
        assertEquals(listOf(0L..140_000L), range.copy(oldestLocalMs = null).seekableRanges)
        assertEquals(ProgramSeekSource.Archive, range.source(140_000))
        assertNull(range.source(140_001))
        assertNull(range.source(179_999))
        assertEquals(140_000L, range.constrain(160_000, forward = false))
        assertEquals(180_000L, range.constrain(160_000, forward = true))
        assertEquals(range.last, range.copy(oldestLocalMs = null).constrain(160_000, forward = true))
        assertEquals(ProgramSeekSource.Local, range.source(180_000))
        assertNull(range.copy(oldestLocalMs = 281_000).source(180_000))
    }

    @Test fun retainedHistoryAcrossShowsStopsAtBothProgramBoundaries() {
        val show = GuideProgram(100, 200, "Weather", "")
        val range = ProgramSeekRange(show, nowMs = 250_000, oldestLocalMs = 50_000, archiveDays = 0)
        assertEquals(0L, range.first)
        assertEquals(99_999L, range.last)
        assertEquals(listOf(0L..99_999L), range.seekableRanges)
        assertEquals(ProgramSeekSource.Local, range.source(0))
        assertEquals(ProgramSeekSource.Local, range.source(range.last))
        assertNull(range.source(100_000))
    }

    @Test fun pausedLiveCannotSeekPastTheLastIndexedPacketWithoutAnArchive() {
        val show = GuideProgram(100, 3700, "News", "", "2026-12-16:16-00")
        val range = ProgramSeekRange(show, 1_900_000, 1_300_000, archiveDays = 0, latestLocalMs = 1_600_000)
        assertEquals(listOf(1_200_000L..1_500_000L), range.seekableRanges)
        assertEquals(listOf(0L..1_740_000L), range.copy(archiveDays = 3).seekableRanges)
        assertNull(range.source(1_600_000))
        assertEquals(1_500_000L, range.constrain(1_600_000, forward = false))
        assertEquals(1_800_000L, range.constrain(1_600_000, forward = true))
        assertEquals(ProgramSeekSource.Archive, range.copy(archiveDays = 3).source(1_600_000))
    }
}
