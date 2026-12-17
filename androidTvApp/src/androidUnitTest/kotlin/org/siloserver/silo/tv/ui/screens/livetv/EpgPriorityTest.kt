package org.siloserver.silo.tv.ui.screens.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.siloserver.silo.common.livetv.GuideProgram

class EpgPriorityTest {
    private val provider = EpgSource.PROVIDER.id
    private fun show(start: Long, end: Long, title: String) = GuideProgram(start, end, title, "")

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
