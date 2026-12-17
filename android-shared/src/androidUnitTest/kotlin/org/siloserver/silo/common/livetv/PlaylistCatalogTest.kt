package org.siloserver.silo.common.livetv

import java.util.Base64
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.siloserver.silo.common.store.LiveTvLineupFiles

class PlaylistCatalogTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun files() = LiveTvLineupFiles(tmp.root, "server", "account")

    @Test fun channelIdentityFollowsItsPlaylistAndStreamIdAcrossMetadataChanges() {
        val providerRow = LiveChannel(31, "News")
        val first = providerRow.copy(playlist = "one")
        val second = providerRow.copy(playlist = "two")
        assertEquals(ChannelKey("one", 31), first.key)
        assertEquals(first.key, first.copy(name = "Evening News", groupId = "8", archiveDays = 3).key)
        assertNotEquals(first.key, second.key)
        assertNotEquals(first.key, first.copy(id = 32).key)
    }

    @Test fun restoresTheEntireLineupInProviderOrderAndExcludesSignedLogos() {
        val groups = listOf(LiveGroup("8", "Local"), LiveGroup("2", "Music"))
        val channels = listOf(LiveChannel(31, "Sports", archiveDays = 2, groupId = "8"), LiveChannel(4, "Música"))
        val ids = mapOf(4L to "music", 31L to "sports", 40L to "sports")
        val logo = ChannelLogo("https://images.example/music")
        val signed = ChannelLogo("https://images.example/sports?token=private", reusable = false)
        val lineup = GuideLineup(ids, mapOf(4L to logo, 31L to signed), channels)
        val restored = PlaylistCatalog(groups, lineup.copy(logos = mapOf(4L to logo)))

        // TVC v1 from the TV writer at a71beab5c for the synthetic lineup above, including its CRC.
        val original = Base64.getDecoder().decode(
            "VFZDAQAAAAIAATgABUxvY2FsAAEyAAVNdXNpYwAAAAIAAAAAAAAAHwAGU3BvcnRzAAAAAgEAATgAAAAA" +
                "AAAABAAHTcO6c2ljYQAAAAAAAAAAAwAAAAAAAAAEAAVtdXNpYwAAAAAAAAAfAAZzcG9ydHMAAAAAAAAA" +
                "KAAGc3BvcnRzAAAAAQAAAAAAAAAEABxodHRwczovL2ltYWdlcy5leGFtcGxlL211c2ljAAAAANb3/3U=",
        )
        val file = tmp.newFolder("tv_live_lineups", "server", "@account", "one").resolve("catalog.bin")
        file.writeBytes(original)
        assertEquals(restored, files().readPlaylistCatalog("one"))
        assertNull(files().readPlaylistCatalog("two"))
        assertTrue(file.delete())

        assertTrue(files().writePlaylistCatalog("one", PlaylistCatalog(groups, lineup)))
        assertEquals(restored, files().readPlaylistCatalog("one"))
        val bytes = file.readBytes()
        assertContentEquals(original, bytes)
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
