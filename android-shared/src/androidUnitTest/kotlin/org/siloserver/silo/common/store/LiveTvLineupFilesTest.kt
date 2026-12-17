package org.siloserver.silo.common.store

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiveTvLineupFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun onlyCommittedFullSnapshotsSatisfyUpdateTimers() {
        val files = LiveTvLineupFiles(tmp.root, "server", "account")
        val staged = assertNotNull(files.beginGuideWrite("list", "xtream"))
        val directory = checkNotNull(staged.parentFile)
        fun legacy(name: String) = directory.resolve(name).apply {
            writeText("old")
            assertTrue(setLastModified(946684800000L))
        }
        val channels = legacy("all-channels.json")
        val titles = legacy("schedule-titles.bin")
        assertEquals(LiveTvLineupFiles.UpdateTimes(channels.lastModified(), titles.lastModified()), files.updateTimes("list"))
        assertEquals(LiveTvLineupFiles.UpdateTimes(null, null), files.fullUpdateTimes("list"))
        assertTrue(files.writeCatalog("list") { it.writeUTF("New lineup") })
        val channelTime = assertNotNull(files.fullUpdateTimes("list")?.channelsMillis)
        assertTrue(channelTime > channels.lastModified())
        assertNull(files.fullUpdateTimes("list")?.guideMillis)
        staged.writeText("guide")
        assertTrue(files.commitGuideWrite("list", "xtream", staged))
        val times = assertNotNull(files.fullUpdateTimes("list"))
        assertEquals(channelTime, times.channelsMillis)
        assertTrue(assertNotNull(times.guideMillis) > titles.lastModified())
        assertNull(files.fullUpdateTimes("list", "other")?.guideMillis)
        directory.resolve("channels-1.json").writeText("group")
        directory.resolve("schedule-1.json").writeText("schedule")
        titles.writeText("old title cache")
        assertEquals(times, files.updateTimes("list"))
        assertEquals(times, files.fullUpdateTimes("list"))
    }

    @Test fun replacementIsAtomicAndObsoleteWritesCannotRecreateFiles() {
        val files = LiveTvLineupFiles(tmp.root, "server", "account")
        fun read() = files.readCatalog("list") { it.readUTF() }
        assertTrue(files.writeCatalog("list") { it.writeUTF("One") })
        val saved = files.updateTimes("list")
        assertFalse(files.writeCatalog("list") {
            it.writeUTF("Partial")
            throw IOException("Interrupted")
        })
        assertEquals(saved, files.updateTimes("list"))
        assertFalse(files.writeCatalog("list") { late ->
            late.writeUTF("Late")
            assertEquals("One", read())
            assertTrue(files.writeCatalog("list") { it.writeUTF("Two") })
        })
        assertEquals("Two", read())
        assertNull(LiveTvLineupFiles(tmp.root, "server", "other").readCatalog("list") { it.readUTF() })
        assertFalse(files.writeCatalog("list") {
            it.writeUTF("Late")
            files.removeLineup("list")
        })
        assertNull(read())
        assertEquals(LiveTvLineupFiles.UpdateTimes(null, null), files.fullUpdateTimes("list"))
    }
}
