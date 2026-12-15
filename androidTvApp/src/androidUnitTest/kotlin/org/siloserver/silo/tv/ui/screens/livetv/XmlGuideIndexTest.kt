package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class XmlGuideIndexTest {
    @Test fun largeSnapshotKeepsCurrentTitlesForChannelsLateInTheFeed() {
        val now = 1_800_000_000L
        val builder = GuideTitleSnapshot.Builder(now)
        val ids = (1L..700L).associateWith { "station-$it" }
        val longTitle = "t".repeat(240)
        for ((stream, id) in ids) {
            builder.add(id, now - 60, now + 300, "News $stream")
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
}
