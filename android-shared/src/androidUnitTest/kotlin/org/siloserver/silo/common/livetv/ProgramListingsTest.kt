package org.siloserver.silo.common.livetv

import kotlin.test.assertEquals
import org.junit.Test

class ProgramListingsTest {
    private fun show(start: Long, end: Long, title: String) = GuideProgram(start, end, title, "")

    @Test fun combinedListingsKeepTheFirstTitleAndNormalizeOverlapsWithoutFillingGaps() {
        val xml = GuideProgram(100, 230, "Morning News", "Full summary")
        val next = GuideProgram(200, 300, "Interview", "", genre = GuideGenre.Entertainment)
        val native = GuideProgram(100, 200, "News", "", "panel", true, GuideGenre.News)
        val later = GuideProgram(350, 450, "Weather", "")
        val programs = combinedPrograms(listOf(next, xml, xml.copy(title = "Duplicate")),
            listOf(native, next.copy(genre = GuideGenre.News), later))
        assertEquals(listOf(native.copy(title = xml.title, description = xml.description), next, later), programs)
    }

    @Test fun assignedListingsOnlyUseArchiveFlagsAndLocalTimesFromTheTunedChannel() {
        val source = GuideProgram(100, 200, "Game", "", "donor", true)
        val next = source.copy(start = 200, end = 300, title = "Highlights")
        val target = source.copy(title = "Wrong title", archiveStart = "target", hasArchive = false,
            genre = GuideGenre.Movies)
        val result = withChannelArchive(listOf(source, next), listOf(target))
        assertEquals(source.copy(archiveStart = "target", hasArchive = false), result.first())
        assertEquals(next.copy(archiveStart = null, hasArchive = false), result.last())
        assertEquals(false, result.last().canReplay(7, 250))
    }

    @Test fun fallbackCanFillBothSidesOfAPreferredListingWithoutCreatingReplayTimes() {
        val original = show(10, 100, "Documentary").copy(archiveStart = "original", hasArchive = true)
        val priority = listOf(show(25, 45, "News"), show(70, 110, "Sport"))
        val merged = fillGuideGaps(priority, listOf(original, show(100, 120, "Weather")))
        assertEquals(listOf(
            show(10, 25, "Documentary"), priority[0], show(45, 70, "Documentary"), priority[1],
            show(110, 120, "Weather"),
        ), merged)
    }

    @Test fun inclusiveStopTimesDoNotCreateDuplicateOneSecondFragments() {
        val top = listOf(show(0, 1799, "One"), show(1800, 3599, "Two"))
        val lower = listOf(show(0, 1800, "One"), show(1800, 3600, "Two"))
        assertEquals(top, fillGuideGaps(top, lower))
        val brief = show(3600, 3601, "Station ID")
        assertEquals(top + brief, fillGuideGaps(top, lower + brief))
    }
}
