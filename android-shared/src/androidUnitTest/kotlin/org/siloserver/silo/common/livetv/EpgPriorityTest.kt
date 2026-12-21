package org.siloserver.silo.common.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EpgPriorityTest {
    private val provider = EpgSource.PROVIDER.id
    private fun show(start: Long, end: Long, title: String) = GuideProgram(start, end, title, "")

    @Test fun aShowEndingWhileTheStartupPageIsOpenSurvivesAResponseStartingWithItsSuccessor() {
        val ended = show(100, 500, "First")
        val next = show(500, 1000, "Second")
        val row = XmlGuideRow(listOf(ended, next))
        val epg = EpgRow(listOf(provider), mapOf(provider to row))
        val detailed = next.copy(description = "From provider", archiveStart = "native")
        assertEquals(listOf(ended, next), epg.listings(emptyList(), startup = true, forGrid = true))
        assertEquals(listOf(ended, detailed), epg.listings(listOf(detailed), startup = true, forGrid = true))
        assertEquals(listOf(detailed), epg.listings(listOf(detailed), startup = true, forGrid = true)
            .filter { it.overlapsGuide(500) })
        assertEquals(listOf(detailed), epg.listings(listOf(detailed), startup = true))
    }

    @Test fun elapsedCoverageFindsInteriorGapsAndAllowsInclusiveEndsAndOtherSources() {
        val partial = XmlGuideRow(listOf(show(500, 900, "Current")), recent = listOf(show(100, 200, "First")))
        val epg = EpgRow(listOf(provider), mapOf(provider to partial))
        assertFalse(epg.coversElapsed(120, 510))
        assertTrue(epg.coversElapsed(500, 510))
        assertTrue(epg.coversElapsed(600, 510))
        val filler = XmlGuideRow(listOf(show(201, 499, "Middle")))
        val combined = EpgRow(listOf(provider, "second"), mapOf(provider to partial, "second" to filler))
        assertTrue(combined.coversElapsed(120, 510))
        assertFalse(combined.coversElapsed(90, 510))
    }

    @Test fun gridUsesHalfOpenIntervalsAndPreservesNativeRecordingsOverRecentTitles() {
        val left = 20_000L
        val right = left + TV_GUIDE_SPAN
        assertFalse(show(left - 100, left, "Earlier").overlapsGuide(left))
        assertTrue(show(left - 100, left + 1, "Trailing second").overlapsGuide(left))
        assertTrue(show(right - 1, right + 100, "First second").overlapsGuide(left))
        assertFalse(show(right, right + 100, "Later").overlapsGuide(left))

        val elapsed = show(left - 120, left + 660, "From XML")
        val current = show(elapsed.end, right, "Current")
        val native = show(left, left + 600, "Recorded").copy(archiveStart = "native", hasArchive = true)
        val row = XmlGuideRow(listOf(current), recent = listOf(elapsed))
        val epg = EpgRow(listOf(provider), mapOf(provider to row))
        for (startup in listOf(true, false)) {
            val listings = epg.listings(listOf(native), startup = startup, forGrid = true)
            assertEquals(listOf(elapsed.copy(end = left), native, elapsed.copy(start = native.end), current), listings)
            assertEquals(listOf(native), listings.filter { it.canReplay(1, right) })
            assertEquals(listOf(native, current), epg.listings(listOf(native), startup = startup))
        }
        val regional = show(elapsed.start, elapsed.end, "Regional")
        val rows = mapOf(provider to row, "regional" to XmlGuideRow(listOf(regional)))
        assertEquals(listOf(regional, current), EpgRow(listOf("regional", provider), rows)
            .listings(emptyList(), forGrid = true))
        assertEquals(listOf(elapsed, current), EpgRow(listOf(provider, "regional"), rows)
            .listings(emptyList(), forGrid = true))
    }

    @Test fun sourceOrderIncludesProviderApiAndDisabledSourcesContributeNothing() {
        val providerApi = listOf(show(10, 20, "Network"), show(40, 50, "Network"))
        val rows = mapOf(
            "regional" to XmlGuideRow(listOf(show(10, 20, "Local"), show(20, 30, "Regional"))),
            "backup" to XmlGuideRow(listOf(show(10, 20, "Hidden"), show(30, 40, "Backup"))),
        )
        fun titles(vararg ids: String) = EpgRow(ids.toList(), rows).listings(providerApi).map { it.title }
        assertEquals(listOf("Network", "Regional", "Backup", "Network"), titles(provider, "regional", "backup"))
        assertEquals(listOf("Local", "Regional", "Backup", "Network"), titles("regional", provider, "backup"))
        assertEquals(listOf("Local", "Regional"), titles("regional"))
        assertTrue(titles().isEmpty())
    }

    @Test fun externalMetadataCanOnlyBorrowAMatchingArchiveFromTheTunedStream() {
        val row = EpgRow(listOf("local"), mapOf("local" to XmlGuideRow(listOf(show(100, 300, "Match")))))
        val assigned = show(100, 300, "Source").copy(archiveStart = "other", hasArchive = true)
        fun resolve(vararg native: GuideProgram) = row.listings(listOf(assigned), native.toList()).single()
        assertFalse(resolve().canReplay(3, 400))
        assertFalse(resolve(assigned.copy(start = 99)).canReplay(3, 400))
        assertFalse(resolve(assigned.copy(end = 250)).canReplay(3, 400))
        val match = resolve(assigned.copy(end = 299, archiveStart = "tuned"))
        assertEquals("tuned", match.archiveStart)
        assertEquals("Match", match.title)
        assertTrue(match.canReplay(3, 400))
    }
}
