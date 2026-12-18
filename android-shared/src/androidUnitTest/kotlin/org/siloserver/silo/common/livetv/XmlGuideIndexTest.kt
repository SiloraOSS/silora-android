package org.siloserver.silo.common.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class XmlGuideIndexTest {
    @Test fun futureLimitKeepsHistoryAndWholeProgramsButExcludesStartsAtTheBoundary() {
        val dir = Files.createTempDirectory("guide-window").toFile()
        val now = Instant.parse("2026-12-13T08:00:00Z").epochSecond
        val xml = """
            <tv>
              <programme channel="one" start="20261213070000" stop="20261213080000"><title>Past</title></programme>
              <programme channel="one" start="20261213080000" stop="20261213090000"><title>Now</title></programme>
              <programme channel="one" start="20261214073000" stop="20261214090000"><title>Crosses</title></programme>
              <programme channel="one" start="20261214080000" stop="20261214100000"><title>Tomorrow</title></programme>
            </tv>
        """.trimIndent()
        try {
            for (external in listOf(false, true)) {
                XmlGuideIndex(dir, mapOf(1L to "one"), historyDays = 1, retainPast = external, guideDays = 1).use { index ->
                    index.build(xml.byteInputStream(), now)
                    val programs = index.programs(1L)
                    assertEquals(if (external) listOf("Past", "Now", "Crosses") else listOf("Now", "Crosses"),
                        programs.map { it.title })
                    assertEquals(now + 25 * 3600, programs.last().end)
                    assertTrue(index.hasHistory("one"))
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun pastLimitBoundsTitleSearchAndExternalRowsIndependentlyOfFutureDays() = runBlocking {
        val dir = ApplicationProvider.getApplicationContext<Context>().cacheDir
        val now = Instant.parse("2026-12-13T08:00:00Z").epochSecond
        val xml = """
            <tv>
              <programme channel="one" start="20261212070000" stop="20261212080000"><title>News old</title></programme>
              <programme channel="one" start="20261212080000" stop="20261212090000"><title>News past</title></programme>
              <programme channel="one" start="20261215080000" stop="20261215090000"><title>News later</title></programme>
            </tv>
        """.trimIndent()
        for (external in listOf(false, true)) {
            XmlGuideIndex(dir, mapOf(1L to "one"), historyDays = 7, retainPast = external, pastDays = 1).use { index ->
                index.build(xml.byteInputStream(), now)
                val matches = mutableListOf<String>()
                index.searchTitles(LiveSearchQuery("News")) { _, _, _, title -> matches.add(title) }
                assertEquals(listOf("News past", "News later"), matches)
                val expected = if (external) matches else listOf("News later")
                assertEquals(expected, index.programs(1).map { it.title })
            }
        }
    }

    @Test fun consecutiveShowsOnOneStationUseProgramTagsInTheIndexAndStartupCache() {
        val dir = Files.createTempDirectory("guide-genres").toFile()
        val now = Instant.parse("2026-12-13T08:00:00Z").epochSecond
        val xml = """
            <tv>
              <channel id="local"><category>Movies</category></channel>
              <programme channel="local" start="20261213070000" stop="20261213080000"><title>Earlier</title><category>Music</category></programme>
              <programme channel="local" start="20261213080000" stop="20261213090000"><title>Game</title><category>Series</category><category lang="en">Sports event</category></programme>
              <programme channel="local" start="20261213090000" stop="20261213100000"><title>Bulletin</title><category>NEWS</category><category>Series</category></programme>
              <programme channel="local" start="20261213100000" stop="20261213110000"><title>Sports News</title><category>Other</category></programme>
              <programme channel="local" start="20261213110000" stop="20261213120000"><title>Unknown</title></programme>
            </tv>
        """.trimIndent()
        try {
            XmlGuideIndex(dir, mapOf(1L to "local"), historyDays = 1).use { index ->
                val bytes = index.build(xml.byteInputStream(), now)
                val saved = checkNotNull(GuideTitleSnapshot.decode(bytes, now))
                val current = index.row(1)
                val expected = listOf(GuideGenre.Sports, GuideGenre.News, null, null)
                assertEquals(expected, current.programs.map { it.genre })
                assertEquals(expected, saved.programs(1, null, now).map { it.genre })
                val api = listOf(
                    GuideProgram(now - 3600, now, "Earlier", "", "local-time", true),
                    GuideProgram(now, now + 3600, "Game", "Detailed", genre = GuideGenre.Entertainment),
                    GuideProgram(now + 7200, now + 10800, "Other", "", genre = GuideGenre.Documentary),
                )
                val full = current.mergeSchedule(api, startup = false)
                assertEquals(api.first().copy(genre = GuideGenre.Music), full.first())
                assertEquals(GuideGenre.Sports, full[1].genre)
                assertEquals(GuideGenre.Documentary, full[3].genre)
                val startup = XmlGuideRow(saved.programs(1, null, now)).mergeSchedule(api.take(2), startup = true)
                assertEquals(api[1].copy(genre = GuideGenre.Sports), startup[1])
                assertEquals(GuideGenre.News, startup[2].genre)
            }
        } finally {
            dir.delete()
        }
    }

    @Test fun oldSnapshotsStillSupplyNeutralTitles() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use {
            it.writeLong(100)
            it.writeInt(1)
            it.writeUTF("local")
            it.writeInt(22) // Two timestamps, UTF length and four title bytes.
            it.writeLong(100)
            it.writeLong(200)
            it.writeUTF("News")
            it.writeLong(1)
            it.writeInt(0)
        }
        val snapshot = checkNotNull(GuideTitleSnapshot.decode(bytes.toByteArray(), 100))
        assertEquals(GuideProgram(100, 200, "News", ""), snapshot.programs(1L, null, 100).single())
    }

    @Test fun largeSnapshotKeepsCurrentTitlesForChannelsLateInTheFeed() {
        val now = 1_800_000_000L
        val builder = GuideTitleSnapshot.Builder(now)
        val ids = (1L..700L).associateWith { "station-$it" }
        val longTitle = "t".repeat(240)
        for ((stream, id) in ids) {
            builder.add(id, now - 60, now + 300, "News $stream", GuideGenre.News)
            repeat(30) { slot ->
                val start = now + 50_000L + slot * 900
                builder.add(id, start, start + 900, longTitle)
            }
        }
        val bytes = builder.encode(ids)
        assertTrue(bytes.size <= 4 * 1024 * 1024)
        val preview = checkNotNull(GuideTitleSnapshot.decode(bytes, now))
        for (stream in listOf(1L, 400L, 700L)) {
            assertEquals("News $stream", preview.programs(stream, null, now).single().title)
            assertEquals(GuideGenre.News, preview.programs(stream, null, now).single().genre)
            assertTrue(preview.programs(stream, null, now + 300).isEmpty())
        }
        assertEquals(setOf("station-1", "station-400", "station-700"), preview.recentIds())
    }

    @Test fun joinsInterleavedProgramsByProviderIdAndNormalizesOffsets() {
        val dir = Files.createTempDirectory("guide-test").toFile()
        val now = Instant.parse("2026-12-13T07:45:00Z").epochSecond
        try {
            XmlGuideIndex(dir, mapOf(11L to "local", 12L to "east", 13L to "local")).use { index ->
                val xml = """
                    <tv>
                      <programme channel="local" start="20261212223500 -0800" stop="20261212233500 -0800"><title>Earlier</title></programme>
                      <programme channel="local" start="20261212233500 -0800" stop="20261213000500 -0800"><title>Overnight</title><desc>Part one</desc></programme>
                      <programme channel="east" start="20261213074000 +0000" stop="20261213080000 +0000"><title>East feed</title></programme>
                      <programme channel="local" start="20261213000500 -0800" stop="20261213013000 -0800"><title>After midnight</title></programme>
                    </tv>
                """.trimIndent()
                val saved = index.build(xml.byteInputStream(), now)
                val preview = checkNotNull(GuideTitleSnapshot.decode(saved, now))
                val titles = preview.programs(11L, null, now)
                assertEquals(listOf("Overnight", "After midnight"), titles.map { it.title })
                assertTrue(titles.all { it.description.isEmpty() && !it.hasArchive && it.archiveStart == null })
                assertEquals(titles, preview.programs(13L, null, now))
                assertEquals("East feed", preview.programs(11L, "east", now).single().title)
                assertTrue(preview.programs(11L, "missing", now).isEmpty())
                assertTrue(preview.programs(12L, null, now + 900).isEmpty())
                assertNull(GuideTitleSnapshot.decode(saved, now + 86_400L))
                assertNull(GuideTitleSnapshot.decode(saved.copyOf(saved.size - 1), now))
                assertNull(index.cachedPrograms(11L))
                val local = index.programs(11L)
                // Focus can move the row to a new observer before its first disk read.
                assertSame(local, index.cachedPrograms(11L))
                assertSame(local, index.cachedPrograms(13L))
                assertNull(index.cachedPrograms(11L, "east"))
                assertEquals(listOf("Overnight", "After midnight"), local.map { it.title })
                assertEquals("Part one", local.first().description)
                assertEquals(Instant.parse("2026-12-13T08:05:00Z").epochSecond, local.first().end)
                assertEquals(local, index.programs(13L))
                assertEquals("East feed", index.programs(12L).single().title)
                assertEquals("East feed", index.cachedPrograms(11L, "east")?.single()?.title)
                assertSame(local, index.cachedPrograms(11L))
                assertEquals("East feed", index.programs(11L, "east").single().title)
                assertEquals(local, index.programs(11L))
                assertTrue(index.programs(14L).isEmpty())
                assertTrue(dir.listFiles().orEmpty().isEmpty())
            }
        } finally {
            dir.delete()
        }
    }

    @Test fun titleScanSkipsUnrelatedBlocksAndCanBeRepeatedWithDifferentWords() = runBlocking {
        val now = Instant.parse("2026-12-13T07:45:00Z").epochSecond
        val xml = buildString {
            append("<tv>")
            repeat(2000) { i ->
                val title = if (i == 1999) "Hockey à Montréal" else "Other listing $i"
                append("""<programme channel="east" start="20261213070000 +0000" stop="20261213080000 +0000">""")
                append("<title>$title</title></programme>")
            }
            append("</tv>")
        }
        XmlGuideIndex(ApplicationProvider.getApplicationContext<Context>().cacheDir, mapOf(2L to "east")).use { index ->
            index.build(xml.byteInputStream(), now)
            val matches = mutableListOf<String>()
            index.searchTitles(LiveSearchQuery("montrÉal HOCK")) { _, _, _, title -> matches.add(title) }
            index.searchTitles(LiveSearchQuery("listing 1998")) { _, _, _, title -> matches.add(title) }
            index.searchTitles(LiveSearchQuery("No match")) { _, _, _, title -> matches.add(title) }
            assertEquals(listOf("Hockey à Montréal", "Other listing 1998"), matches)
        }
    }
}
