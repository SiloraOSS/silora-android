package org.siloserver.silo.common.ui

import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseHighlightsTest {
    @Test
    fun keepsExistingBulletSpacingAndStripsBothOrigins() {
        val notes = formatReleaseHighlights("- One *(Silora)*\n- Two *(Silo upstream)*\n")
        assertEquals("• One\n\n• Two", notes.text)
        assertTrue(notes.spanStyles.isEmpty())
    }

    @Test
    fun displaysOnlySectionTitlesInBoldAndGroupsThemWithTheFirstBullet() {
        val notes = formatReleaseHighlights(
            """
            <!-- silora:extended-highlights -->
            ### Sports Guide
            - Games *(Silora)*
            - Scores *(Silora)*

            ### Live TV
            - Channels *(Silora)*
            ### General improvements and fixes
            - Fixes *(Silo upstream)*
            """.trimIndent(),
        )
        assertEquals(
            "Sports Guide\n• Games\n\n• Scores\n\nLive TV\n• Channels\n\nGeneral improvements and fixes\n• Fixes",
            notes.text,
        )
        assertEquals(
            listOf("Sports Guide", "Live TV", "General improvements and fixes"),
            notes.spanStyles.map {
                assertEquals(FontWeight.Bold, it.item.fontWeight)
                notes.text.substring(it.start, it.end)
            },
        )
    }
}
