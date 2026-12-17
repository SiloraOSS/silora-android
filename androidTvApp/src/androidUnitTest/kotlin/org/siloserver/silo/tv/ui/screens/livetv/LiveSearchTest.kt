package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LiveSearchTest {
    private val now = Instant.parse("2026-12-13T07:45:00Z").epochSecond
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private suspend fun source(name: String, lineup: GuideLineup): PlaylistGuide {
        val store = LiveTvStore(context.getSharedPreferences("search-$name", 0), context.filesDir,
            "server", "search", "profile", DefaultIdentityTransitionBarrier(), 0)
        val playlist = LivePlaylist(ProviderLogin("https://$name.invalid", "viewer", "example"))
        store.savePlaylists(emptyList(), listOf(playlist))
        return PlaylistGuide(playlist, playlist.login.provider(), store).apply { catalogLoaded(lineup) }
    }

    @Test fun searchesBeyondTheGuideLimitAndPreservesPlaylistIdentity() = runBlocking {
        val channels = (1L..25_000L).map { LiveChannel(it, if (it == 25_000L) "US NBA TV" else "Channel $it") }
        val a = source("one", GuideLineup(emptyMap(), emptyMap(), channels))
        val b = source("two", GuideLineup(emptyMap(), emptyMap(), listOf(LiveChannel(25_000, "NBA TV"))))
        val all = listOf(a, b).map { SearchPlaylist(it, it.catalog, null, false) }
        val query = LiveSearchQuery(" nba tv ")
        assertEquals(listOf(b.key, a.key), query.channels(all).map { it.channel.playlist })
        assertEquals(ChannelKey(a.key, 25_000), query.channels(all.take(1)).single().channel.key)
        assertTrue(LiveSearchQuery("  ").channels(all).isEmpty())
    }

    @Test fun findsUnvisitedListingsAndChecksTheActualStreamsArchive() = runBlocking {
        val lineup = GuideLineup(mapOf(2L to "sports"), emptyMap(), listOf(
            LiveChannel(1, "UHD", archiveDays = 2), LiveChannel(2, "Sports"), LiveChannel(3, "Other", archiveDays = 1),
        ))
        val a = source("one", lineup)
        val key = ChannelKey(a.key, 1)
        a.schedules.assign(key, EpgAssignment(2, "sports", "Sports"))
        lineup.newIndex(context.cacheDir).use { index ->
            index.build("""
                <tv>
                  <programme channel="sports" start="20261213060000 +0000" stop="20261213070000 +0000"><title>NBA past</title></programme>
                  <programme channel="sports" start="20261213070000 +0000" stop="20261213080000 +0000"><title>NBA live</title></programme>
                  <programme channel="sports" start="20261213080000 +0000" stop="20261213090000 +0000"><title>NBA next</title></programme>
                </tv>
            """.trimIndent().byteInputStream(), now)
            val query = LiveSearchQuery("nba")
            val playlists = listOf(SearchPlaylist(a, a.catalog, index, false))
            val result = query.programs(playlists, now, 100, emptyMap())
            assertEquals(listOf(1L, 3L), result.pending.map { it.id })
            assertEquals(1, result.suggested)
            assertTrue(result.pages.getValue(SearchSection.Replay).hits.isEmpty())
            assertEquals(setOf(1L, 2L), result.pages.getValue(SearchSection.Now).hits.map { it.channel.id }.toSet())
            assertEquals("NBA next", result.pages.getValue(SearchSection.Upcoming).hits.first().program?.title)
            assertEquals(2, index.programs(2).size)
            val past = GuideProgram(now - 6300, now - 2700, "NBA past", "", "2026-12-13:06-00", true)
            val checked = mapOf(key to listOf(past, past.copy(start = now - 8000, hasArchive = false)))
            val updated = query.programs(playlists, now, 1, checked)
            assertTrue(updated.pages.getValue(SearchSection.Now).more)
            val replay = updated.pages.getValue(SearchSection.Replay)
            assertFalse(replay.more)
            assertEquals(key, replay.hits.single().channel.key)
            assertEquals(past, replay.hits.single().program)

            // A refreshed catalog moved the sports feed to stream 3, but
            // its new XML failed. Stream 1 still has a manual assignment.
            a.catalogLoaded(GuideLineup(mapOf(3L to "sports"), emptyMap(), lineup.channels))
            val changed = listOf(SearchPlaylist(a, a.catalog, index, true))
            val remapped = query.programs(changed, now, 100, emptyMap())
            assertEquals(setOf(1L, 3L), remapped.pages.getValue(SearchSection.Now).hits.map { it.channel.id }.toSet())
        }
    }

    @Test fun titleScanSkipsUnrelatedBlocksAndCanBeRepeatedWithDifferentWords() = runBlocking {
        val xml = buildString {
            append("<tv>")
            repeat(2000) { i ->
                val title = if (i == 1999) "Hockey à Montréal" else "Other listing $i"
                append("""<programme channel="east" start="20261213070000 +0000" stop="20261213080000 +0000">""")
                append("<title>$title</title></programme>")
            }
            append("</tv>")
        }
        XmlGuideIndex(context.cacheDir, mapOf(2L to "east")).use { index ->
            index.build(xml.byteInputStream(), now)
            val matches = mutableListOf<String>()
            index.searchTitles(LiveSearchQuery("montrÉal HOCK")) { _, _, _, title -> matches.add(title) }
            index.searchTitles(LiveSearchQuery("listing 1998")) { _, _, _, title -> matches.add(title) }
            index.searchTitles(LiveSearchQuery("No match")) { _, _, _, title -> matches.add(title) }
            assertEquals(listOf("Hockey à Montréal", "Other listing 1998"), matches)
        }
    }
}
