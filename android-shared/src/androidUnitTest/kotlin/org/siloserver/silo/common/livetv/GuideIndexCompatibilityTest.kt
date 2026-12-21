package org.siloserver.silo.common.livetv

import android.app.Application
import java.io.RandomAccessFile
import java.time.Instant
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class GuideIndexCompatibilityTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun reopensTvV1GuideAndStartupTitlesWithoutFetchingXml() = runBlocking {
        // Captured from the TV writer before 3A.3. The two files use different channel ordinals.
        // At midnight -0800 on west, a sports match ends and both stations start their news.
        val now = Instant.parse("2026-12-17T08:00:00Z").epochSecond
        val west = GuideProgram(now, now + 1800, "Café News", "Local", genre = GuideGenre.News)
        val east = GuideProgram(now, now + 3600, "News", "", genre = GuideGenre.News)
        val titles = Base64.getDecoder().decode(
            "AAAAAGsjloD////+AARlYXN0AAAAFwAAAABrI5aAAAAAAGsjpJAABE5ld3MFAAR3ZXN0AAAAHQAAAABr" +
                "I5aAAAAAAGsjnYgACkNhZsOpIE5ld3MFAAAAAAAAACkAAAABAAAAAAAAAAcAAAAA",
        )
        val preview = checkNotNull(GuideTitleSnapshot.decode(titles, now))
        assertEquals(west.copy(description = ""), preview.programs(41, null, now).single())
        assertEquals(east, preview.programs(7, null, now).single())

        val file = tmp.newFile("guide.bin")
        file.writeBytes(Base64.getDecoder().decode(
            "/////5Tcd5AEAAAAAGsjloAFAAAAAGsjpJAABE5ld3MAAAAAAABrI5aABQAAAABrI52IAApDYWbDqSBO" +
                "ZXdzAAVMb2NhbAAIgCAAEAAAAAUAAAAAAAAAAGsjiHAAAAAAayOWgE1hdGNoAIQAABAAAAAABAAAAAEA" +
                "AAAAayOWgAAAAABrI6SQTmV3cwCEACBQgEAIAAoAAAAAAAAAAGsjloAAAAAAayOdiENhZsOpIE5ld3MA" +
                "AAADAAAAAgAEd2VzdAEAAAACAAAAAAAAAAkAAAAiAAAAJAAEZWFzdAAAAAABAAAACQAAABkAAAACAAAA" +
                "AAAAACkAAAAAAAAAAAAAAAcAAAABRVBHAQAAAEYAAACzAAAAACkAM7w=",
        ))
        XmlGuideIndex.reopen(RandomAccessFile(file, "r"), now).use { index ->
            assertEquals(preview.streams, index.ids)
            assertEquals(west, index.programs(41).single())
            assertEquals(east, index.programs(7).single())
            assertTrue(index.hasHistory("west"))
            assertFalse(index.hasHistory("east"))
            assertEquals(mapOf(now - 3600 to GuideGenre.Sports), index.row("west").pastGenres)
            val hits = mutableListOf<Pair<String, String>>()
            index.searchTitles(LiveSearchQuery("NEWS")) { id, _, _, title -> hits.add(id to title) }
            assertEquals(listOf("east" to "News", "west" to "Café News"), hits)
        }
        // A legacy file contains the full broadcast if it was still on air
        // when saved. A later non-grid lookup must not evict that TV title.
        val later = west.end + 30
        assertTrue(preview.programs(41, null, later).isEmpty())
        assertEquals(west.copy(description = ""), preview.gridRow(41, null, later).recent.single())
        XmlGuideIndex.reopen(RandomAccessFile(file, "r"), later).use { index ->
            val row = index.row(41)
            assertTrue(row.programs.isEmpty())
            assertEquals(west.copy(description = ""), row.recent.single())
        }
    }
}
