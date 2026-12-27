package org.siloserver.silo.common.livetv

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiveStorageTest {
    @get:Rule val disk = TemporaryFolder()

    @Test fun pathsRoundTripWithoutTurningAPathIntoAGrantOrSelectingARoot() {
        val chosen = LiveFolder("abc1-2345", "Download/TV #1/天气 %2F")
        assertEquals(chosen, LiveFolder.parse(chosen.key))
        assertFalse(chosen.toString().contains("Download"))
        val default = LiveFolder(chosen.volume)
        assertEquals(default, LiveFolder.parse(default.key))
        assertNull(LiveFolder.parse(LiveFolder.Internal.key))
        assertNull(LiveFolder.parse(INTERNAL_REWIND_FOLDER))
        assertNull(LiveFolder.parse("content://com.android.externalstorage.documents/tree/abc1-2345%3AFolder"))
        for (bad in listOf("/Download", "Android/data", "ANDROID", "../media", "Music/..", ".hidden",
            "a/./b", "a//b", "a/", "a\\b", "a\nb", "x".repeat(256))) {
            assertNull(LiveFolder.parse(default.key + bad))
        }
        assertNull(LiveFolder.parse("silora:volume/../Download"))
        assertNull(LiveFolder.parse("silora:volume/abc1-2345"))
    }

    @Test fun appDefaultsAreSeparateAndNeverUseARawRootOrADifferentDrive() {
        val files = disk.newFolder("Android", "data", "test", "files")
        val drive = LiveVolume("abcd-1234", "", disk.root, files)
        val folder = LiveFolder(drive.id)
        val recordings = drive.resolve(folder, LiveStorageUse.Recordings, create = true)
        val rewind = drive.resolve(folder, LiveStorageUse.Timeshift, create = true)
        assertEquals(files.resolve("recordings"), recordings)
        assertEquals(files.resolve("timeshift"), rewind)
        assertTrue(recordings.isDirectory && rewind.isDirectory)
        for (other in listOf(LiveVolume("another", "", disk.root, files),
            LiveVolume(drive.id, "", disk.root, null))) {
            assertFailsWith<IOException> { other.resolve(folder, LiveStorageUse.Recordings, create = true) }
        }
    }

    @Test fun browserAndWriterRejectReplacedPathsAndDoNotRecreateSharedDirectories() {
        val root = disk.newFolder("volume")
        val chosen = File(root, "Download").apply { mkdir() }
        root.resolve("Android").mkdir()
        root.resolve(".hidden").mkdir()
        root.resolve("private.txt").writeText("unrelated")
        val target = disk.newFolder("elsewhere")
        Files.createSymbolicLink(root.resolve("alias").toPath(), target.toPath())
        val drive = LiveVolume("abc1-2345", "", root, null)
        assertEquals(listOf("Download"), drive.contents("").folders)
        assertTrue(drive.contents("").files.isEmpty())
        val folder = LiveFolder(drive.id, chosen.name)
        assertEquals(chosen, drive.resolve(folder, LiveStorageUse.Recordings, create = true))
        assertTrue(chosen.delete())
        assertFailsWith<IOException> { drive.resolve(folder, LiveStorageUse.Recordings, create = true) }
        assertFalse(chosen.exists())
        Files.createSymbolicLink(chosen.toPath(), target.toPath())
        assertFailsWith<IOException> { drive.contents(chosen.name) }
        assertFailsWith<IOException> { drive.resolve(folder, LiveStorageUse.Timeshift, create = true) }
        assertTrue(target.list().orEmpty().isEmpty())
    }

    @Test fun sharedFilesAreSingleReadableLeavesWithinTheChosenFolder() {
        val root = disk.newFolder("drive")
        val drive = LiveVolume("abcd-1234", "", root, null)
        val documents = root.resolve("Documents").apply { mkdir() }
        val outside = disk.newFile("outside.silora")
        val first = documents.resolve("alpha.SILORA").apply { writeText("one") }
        documents.resolve("Beta.silora").writeText("two")
        documents.resolve("nested.silora").mkdir()
        documents.resolve("other.txt").writeText("other")
        documents.resolve(".hidden.silora").writeText("hidden")
        Files.createSymbolicLink(documents.resolve("alias.silora").toPath(), outside.toPath())
        Files.createSymbolicLink(root.resolve("redirect").toPath(), documents.toPath())
        val listing = drive.contents("Documents") { it.endsWith(".silora", true) }
        assertEquals(listOf("alpha.SILORA", "Beta.silora"), listing.files)
        assertEquals(first, drive.sharedFile("Documents", first.name))
        assertEquals(listOf("nested.silora"), listing.folders)
        for (invalid in listOf("", "../outside.silora", "/absolute.silora", "sub/file.silora", ".hidden.silora",
            "alias.silora", "a\\b.silora", "name\n.silora", "x".repeat(256))) {
            assertFailsWith<IOException> { drive.sharedFile("Documents", invalid) }
        }
        for (invalid in listOf("Android/data", "redirect", "../drive", "Documents/..", "missing")) {
            assertFailsWith<IOException> { drive.contents(invalid) { true } }
            assertFailsWith<IOException> { drive.sharedFile(invalid, first.name) }
        }
    }
}
