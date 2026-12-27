package org.siloserver.silo.tv.ui.screens.settings

import android.app.Application
import android.content.ContextWrapper
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.StorageVolumeBuilder
import org.siloserver.silo.common.livetv.LiveFolder
import org.siloserver.silo.common.livetv.LiveTvBackupFile
import org.siloserver.silo.common.livetv.liveVolumes

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [30])
class LiveTvBackupStorageTest {
    @get:Rule val disk = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val manager get() = shadowOf(checkNotNull(app.getSystemService(StorageManager::class.java)))
    private val folder = LiveFolder("abcd-1234", "Documents")
    private val bytes = ByteArray(64).also { "SILORATV\u0001".encodeToByteArray().copyInto(it) }

    private fun mount(id: String = folder.volume, state: String = Environment.MEDIA_MOUNTED) {
        manager.resetStorageVolumeList()
        manager.addStorageVolume(
            StorageVolumeBuilder("test", disk.root, "Test USB", Process.myUserHandle(), state)
                .setFsUuid(id.uppercase()).setIsRemovable(true).setIsEmulated(false).setIsPrimary(false).build(),
        )
    }

    @Test fun browsedExportsCreateSeparateDatedCopiesAndKeepExistingBackups() = runBlocking {
        mount()
        val documents = disk.newFolder(folder.path)
        val previous = documents.resolve(DEFAULT_BACKUP_NAME).apply { writeText("previous") }
        val collision = documents.resolve(datedBackupName()).apply { writeText("other") }
        val first = saveLocalBackup(app, folder, bytes)
        val next = bytes.copyOf().apply { this[lastIndex] = 1 }
        val second = saveLocalBackup(app, folder, next)
        assertTrue(first.startsWith("Silora-Live-TV-") && first.endsWith(".silora"))
        assertTrue(first != second)
        assertEquals("previous", previous.readText())
        assertEquals("other", collision.readText())
        val selected = LocalBackupFile(folder.volume, folder.path, first)
        selected.checkReadable(app)
        assertContentEquals(bytes, selected.read(app))
        assertContentEquals(next, selected.copy(name = second).read(app))
        assertEquals(4, liveVolumes(app).single().contents(folder.path, ::isBackupName).files.size)
        assertFalse(selected.toString().contains(first))
        assertFalse(selected.toString().contains(folder.path))
    }

    @Test fun restoreListsOnlySiloraFilesAndRechecksTheExactMountAndPath() {
        mount(state = Environment.MEDIA_MOUNTED_READ_ONLY)
        val backup = disk.newFile("Saved copy.SILORA").apply { writeBytes(bytes) }
        val other = disk.newFile("other.bin").apply { writeBytes(bytes) }
        disk.newFile(".hidden.silora")
        disk.newFolder("directory.silora")
        val selected = LocalBackupFile(folder.volume, "", backup.name)
        assertTrue(liveVolumes(app).isEmpty())
        assertEquals(listOf(backup.name), liveVolumes(app, includeReadOnly = true).single().contents("", ::isBackupName).files)
        selected.checkReadable(app)
        assertContentEquals(bytes, selected.read(app))
        assertFailsWith<IOException> { selected.copy(name = other.name).read(app) }
        assertFailsWith<IOException> { selected.copy(name = "../${backup.name}").checkReadable(app) }
        manager.resetStorageVolumeList()
        assertFailsWith<IOException> { selected.read(app) }
        mount(id = "abcd-9876")
        assertFailsWith<IOException> { selected.checkReadable(app) }
        mount()
        assertTrue(backup.delete())
        Files.createSymbolicLink(backup.toPath(), other.toPath())
        assertFailsWith<IOException> { selected.read(app) }
        assertTrue(liveVolumes(app).single().contents("", ::isBackupName).files.isEmpty())
    }

    @Test fun failedVerificationAndCancellationOnlyRemoveTheNewFile() = runBlocking {
        mount()
        val documents = disk.newFolder(folder.path)
        val previous = documents.resolve(DEFAULT_BACKUP_NAME).apply { writeText("untouched") }
        assertFailsWith<IllegalArgumentException> { saveLocalBackup(app, folder, byteArrayOf(1)) }
        val save = launch {
            val cancelAtReadback = object : ContextWrapper(app) {
                override fun getExternalFilesDirs(type: String?): Array<File> {
                    if (documents.list().orEmpty().size > 1) this@launch.cancel()
                    return super.getExternalFilesDirs(type)
                }
            }
            saveLocalBackup(cancelAtReadback, folder, bytes)
        }
        save.join()
        assertTrue(save.isCancelled)
        assertEquals(listOf(previous.name), documents.list()?.toList())
        assertEquals("untouched", previous.readText())
    }

    @Test fun aMissingOrReadOnlyDestinationNeverFallsBackToADefault() = runBlocking {
        mount()
        assertFailsWith<IOException> { saveLocalBackup(app, folder, bytes) }
        assertFalse(disk.root.resolve(folder.path).exists())
        val documents = disk.newFolder(folder.path)
        assertFailsWith<IOException> { saveLocalBackup(app, LiveFolder(folder.volume), bytes) }
        mount(id = "abcd-9876")
        assertFailsWith<IOException> { saveLocalBackup(app, folder, bytes) }
        mount(state = Environment.MEDIA_MOUNTED_READ_ONLY)
        assertFailsWith<IOException> { saveLocalBackup(app, folder, bytes) }
        assertTrue(documents.list().orEmpty().isEmpty())
    }
}
