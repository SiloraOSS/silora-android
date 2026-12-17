package org.siloserver.silo.tv.ui.screens.livetv

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.siloserver.silo.common.store.LiveTvLineupFiles

class PlaylistCatalogTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun files() = LiveTvLineupFiles(tmp.root, "server", "account")

    @Test fun restoresTheEntireLineupInProviderOrderAndExcludesSignedLogos() {
        val groups = listOf(LiveGroup("8", "Local"), LiveGroup("2", "Music"))
        val channels = listOf(LiveChannel(31, "Sports", archiveDays = 2, groupId = "8"), LiveChannel(4, "Música"))
        val ids = mapOf(4L to "music", 31L to "sports", 40L to "sports")
        val logo = ChannelLogo("https://images.example/music")
        val signed = ChannelLogo("https://images.example/sports?token=private", reusable = false)
        val lineup = GuideLineup(ids, mapOf(4L to logo, 31L to signed), channels)
        assertTrue(files().writePlaylistCatalog("one", PlaylistCatalog(groups, lineup)))
        assertNull(files().readPlaylistCatalog("two"))
        val restored = PlaylistCatalog(groups, lineup.copy(logos = mapOf(4L to logo)))
        assertEquals(restored, files().readPlaylistCatalog("one"))
        val bytes = tmp.root.walk().single { it.isFile }.readBytes()
        assertFalse("token=private" in bytes.decodeToString())
    }

    @Test fun emptyOrBrokenReplacementPreservesTheLastGoodCatalog() {
        val catalog = PlaylistCatalog(emptyList(), GuideLineup(emptyMap(), emptyMap(), listOf(LiveChannel(1, "News"))))
        assertTrue(files().writePlaylistCatalog("one", catalog))
        for (rows in listOf(emptyList(), listOf(LiveChannel(1, "x".repeat(70_000))))) {
            assertFalse(files().writePlaylistCatalog("one", catalog.copy(lineup = catalog.lineup.copy(channels = rows))))
            assertEquals(catalog, files().readPlaylistCatalog("one"))
        }
        val file = tmp.root.walk().single { it.isFile }
        file.writeBytes(file.readBytes().apply { this[lastIndex] = (last().toInt() xor 1).toByte() })
        assertNull(files().readPlaylistCatalog("one"))
        assertTrue(files().writePlaylistCatalog("one", catalog))
        assertEquals(catalog, files().readPlaylistCatalog("one"))
    }
}
