package org.siloserver.silo.tv.dvr

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import android.system.Os
import android.system.StructStatVfs
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowStatFs
import org.robolectric.shadows.StorageVolumeBuilder
import org.siloserver.silo.common.livetv.LiveFolder
import org.siloserver.silo.common.livetv.liveVolumes

private const val HOST = "com.android.externalstorage.documents"
private const val DRIVE = "ABCD-1234"
private const val TREE = "$DRIVE:Recordings"

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [30], shadows = [DvrTestDiskSpace::class])
class DvrStorageUsbTest {
    @get:Rule val disk = TemporaryFolder()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val tree = DocumentsContract.buildTreeDocumentUri(HOST, TREE)
    private val usb = DvrDestination(tree.toString())

    private fun mount(): DvrTestDocuments {
        val manager = checkNotNull(app.getSystemService(StorageManager::class.java))
        shadowOf(manager).resetStorageVolumeList()
        shadowOf(manager).addStorageVolume(
            StorageVolumeBuilder("test", disk.root, "Test USB", Process.myUserHandle(), Environment.MEDIA_MOUNTED)
                .setFsUuid(DRIVE).setIsRemovable(true).setIsEmulated(false).setIsPrimary(false).build(),
        )
        val provider = DvrTestDocuments(disk.root)
        provider.attachInfo(app, ProviderInfo().apply {
            authority = HOST
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        })
        ShadowContentResolver.registerProviderInternal(HOST, provider)
        return provider
    }

    private fun recording(storage: DvrStorage, destination: DvrDestination, files: Int = 2): DvrRecording {
        val id = dvrId()
        val parts = List(files) {
            storage.Writer(destination, id, false).use { writer ->
                DvrTs.packets(dvrPackets().inputStream(), { false }) { packet -> writer.append(packet, 1) }
                writer.commit(1000, false)
            }
        }
        return DvrRecording(id, parts)
    }

    @Test fun browsedUsbNeedsNoGrantAndNeverSubstitutesAnotherDriveOrFolder() {
        mount()
        ShadowStatFs.registerStats(disk.root, 1_000_000, 900_000, 800_000)
        val directory = disk.newFolder("Download", "Live TV")
        val volume = liveVolumes(app).single { !it.primary }
        assertEquals(listOf("Download"), volume.contents("").folders)
        assertEquals(listOf("Live TV"), volume.contents("Download").folders)
        val selected = DvrDestination(LiveFolder(volume.id, "Download/Live TV").key)
        assertTrue(selected.usb && selected.tree == null)
        assertEquals(usb.volume, selected.volume)
        val storage = DvrStorage(app)
        assertEquals(DvrIssue.None, storage.check(selected).issue)
        assertTrue(directory.list().orEmpty().isEmpty())
        val media = recording(storage, selected)
        val folder = directory.resolve("Silora-${media.id}")
        val unrelated = folder.resolve("other.ts").apply { writeText("unrelated") }
        assertTrue(app.contentResolver.persistedUriPermissions.isEmpty())
        val other = DvrDestination(LiveFolder(volume.id, "Download").key)
        assertFalse(storage.delete(other, media))
        val manager = checkNotNull(app.getSystemService(StorageManager::class.java))
        shadowOf(manager).resetStorageVolumeList()
        assertEquals(DvrIssue.Drive, storage.check(selected).issue)
        assertEquals(DvrInspection(DvrIssue.Drive, 0), storage.inspect(selected, media))
        assertFalse(storage.delete(selected, media))
        assertFalse(app.noBackupFilesDir.resolve("recordings/media").exists())
        mount()
        val reopened = DvrStorage(app)
        assertEquals(DvrIssue.None, reopened.validate(selected, media))
        assertEquals(DVR_SYNC, reopened.open(selected, media.id, media.parts.last()).use { it.read() })
        assertTrue(reopened.delete(selected, media))
        assertEquals("unrelated", unrelated.readText())
        assertEquals(listOf("other.ts"), folder.list()?.toList())
    }

    @Test fun lostMiddleFileHidesTheTailUntilTheOriginalIsRestored() {
        val provider = mount()
        val storage = DvrStorage(app)
        assertEquals(DvrIssue.None, storage.persist(tree))
        val media = recording(storage, usb, files = 3).copy(resumeMs = 2500)
        val folder = disk.root.resolve("Silora-${media.id}")
        val unrelated = folder.resolve("other.ts").apply { writeText("unrelated") }
        val missing = folder.resolve("${media.parts[1].location}.ts")
        val original = missing.readBytes()
        assertTrue(missing.delete())
        val reopened = DvrStorage(app)
        assertEquals(DvrInspection(DvrIssue.Storage, 1), reopened.inspect(usb, media))
        assertEquals(media, reopened.recover(usb, media))
        assertContentEquals(dvrPackets(), reopened.open(usb, media.id, media.parts.first()).use { it.readBytes() })
        for (folderId in listOf(TREE, "$TREE/${folder.name}")) {
            provider.inaccessible = folderId
            assertEquals(DvrInspection(DvrIssue.Drive, 0), reopened.inspect(usb, media))
            assertFalse(reopened.delete(usb, media))
        }
        provider.inaccessible = null
        app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertEquals(DvrInspection(DvrIssue.Drive, 0), reopened.inspect(usb, media))
        assertEquals(DvrIssue.None, reopened.persist(tree))
        missing.writeBytes(original)
        assertEquals(DvrInspection(DvrIssue.None, 3), reopened.inspect(usb, media))
        assertEquals(2500, media.resumeMs)

        val replacement = dvrPackets(start = 90_000)
        missing.writeBytes(replacement)
        assertEquals(DvrInspection(DvrIssue.Storage, 1), reopened.inspect(usb, media))
        assertFalse(reopened.delete(usb, media))
        assertContentEquals(replacement, missing.readBytes())
        assertTrue(missing.delete())
        assertTrue(reopened.delete(usb, media))
        assertEquals("unrelated", unrelated.readText())
        assertEquals(listOf(unrelated), disk.root.walk().filter(File::isFile).toList())
    }

    @Test fun missingOrShortSecondFileKeepsOnlyTheFirstFileWithoutLosingAnyReceipts() {
        mount()
        val storage = DvrStorage(app)
        assertEquals(DvrIssue.None, storage.persist(tree))
        val media = recording(storage, usb)
        val folder = disk.root.resolve("Silora-${media.id}")
        val file = folder.resolve("${media.parts.last().location}.ts")
        val original = file.readBytes()
        assertTrue(file.delete())
        assertEquals(DvrInspection(DvrIssue.Storage, 1), storage.inspect(usb, media))
        file.writeBytes(original.copyOf(DVR_PACKET))
        assertEquals(DvrInspection(DvrIssue.Storage, 1), storage.inspect(usb, media))
        // Even a truncated file needs a matching receipt before any deletion.
        assertFalse(storage.delete(usb, media))
        file.writeBytes(original)
        assertEquals(DvrInspection(DvrIssue.None, 2), storage.inspect(usb, media))
        assertTrue(storage.delete(usb, media))
    }

    @Test fun anAbsentRecordingDirectoryCanBeRetiredOnlyAfterCheckingItsSelectedParent() {
        val provider = mount()
        val storage = DvrStorage(app)
        assertEquals(DvrIssue.None, storage.persist(tree))
        val media = recording(storage, usb)
        val folder = disk.root.resolve("Silora-${media.id}")
        val notes = app.noBackupFilesDir.resolve("recordings/index/${media.id}")
        val unrelated = disk.newFile("unrelated.ts").apply { writeText("kept") }
        media.parts.forEach { assertTrue(folder.resolve("${it.location}.ts").delete()) }
        assertTrue(folder.delete())
        provider.inaccessible = TREE
        assertEquals(DvrInspection(DvrIssue.Drive, 0), storage.inspect(usb, media))
        assertFalse(storage.delete(usb, media))
        assertEquals(2, notes.list()?.size)
        provider.inaccessible = "$TREE/${folder.name}"
        assertEquals(DvrInspection(DvrIssue.Storage, 0), storage.inspect(usb, media))
        assertTrue(storage.delete(usb, media))
        assertFalse(notes.exists())
        assertEquals("kept", unrelated.readText())
    }

    @Test fun aCrashAfterReceiptCleanupCanRepeatDeletionBeforeLibraryDismissal() {
        mount()
        ShadowStatFs.registerStats(app.noBackupFilesDir, 1_000_000, 900_000, 800_000)
        val storage = DvrStorage(app)
        assertEquals(DvrIssue.None, storage.persist(tree))
        for (destination in listOf(DvrDestination(), usb)) {
            val media = recording(storage, destination)
            assertTrue(storage.delete(destination, media))
            assertTrue(DvrStorage(app).delete(destination, media))
            if (destination.usb) {
                app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                assertFalse(DvrStorage(app).delete(destination, media))
            }
        }
    }

    @Test fun internalReserveUsesOnlyCurrentlyAvailableBlocks() {
        val storage = DvrStorage(app)
        val destination = DvrDestination()
        val reserve = 512L shl 20
        val blocks = (reserve / ShadowStatFs.BLOCK_SIZE).toInt()
        ShadowStatFs.registerStats(app.noBackupFilesDir, 1_000_000, 900_000, blocks)
        assertEquals(DvrSpace(reserve, DvrIssue.NoSpace), storage.check(destination))
        val media = DvrRecording(dvrId())
        assertEquals(DvrIssue.NoSpace, assertFailsWith<DvrFailure> { storage.authorize(destination, media) }.issue)
        ShadowStatFs.registerStats(app.noBackupFilesDir, 1_000_000, 900_000, 2 * blocks)
        assertEquals(DvrSpace(2 * reserve), storage.check(destination, reserve))
        storage.authorize(destination, media)
    }

    @Test fun missingReceiptIsSafeOnlyWhenTheDocumentIsAlsoAbsent() {
        mount()
        val storage = DvrStorage(app)
        assertEquals(DvrIssue.None, storage.persist(tree))
        val media = recording(storage, usb)
        val folder = disk.root.resolve("Silora-${media.id}")
        val unrelated = folder.resolve("other.ts").apply { writeText("unrelated") }
        val first = media.parts.first().location
        val previous = folder.resolve("$first.ts")
        val remaining = folder.resolve("${media.parts.last().location}.ts")
        val receipt = app.noBackupFilesDir.resolve("recordings/index/${media.id}/$first")
        assertTrue(previous.delete())
        assertTrue(receipt.delete())
        // A matching name and even the same bytes are insufficient without the private receipt.
        previous.writeBytes(dvrPackets())
        assertFalse(DvrStorage(app).delete(usb, media))
        assertTrue(previous.exists())
        assertTrue(remaining.exists())
        assertTrue(previous.delete())
        // The other receipt still belongs to this exact USB grant even if internal storage is empty.
        assertFalse(DvrStorage(app).delete(DvrDestination(), media))
        assertTrue(DvrStorage(app).delete(usb, media))
        assertFalse(remaining.exists())
        assertEquals("unrelated", unrelated.readText())
    }

    @Test fun anUnconfirmedProviderDeletionKeepsOwnershipForASafeRetry() {
        val provider = mount()
        val storage = DvrStorage(app)
        assertEquals(DvrIssue.None, storage.persist(tree))
        val media = recording(storage, usb)
        val folder = disk.root.resolve("Silora-${media.id}")
        val removed = folder.resolve("${media.parts.first().location}.ts")
        val remaining = folder.resolve("${media.parts.last().location}.ts")
        provider.keepDespiteDelete = remaining.name
        assertFalse(storage.delete(usb, media))
        assertFalse(removed.exists())
        assertTrue(remaining.exists())
        provider.keepDespiteDelete = null
        val original = remaining.readBytes()
        remaining.writeBytes(dvrPackets(start = 90_000))
        assertFalse(DvrStorage(app).delete(usb, media))
        assertTrue(remaining.exists())
        remaining.writeBytes(original)
        assertTrue(DvrStorage(app).delete(usb, media))
        assertFalse(remaining.exists())
    }

    @Test fun unplugWhileWritingRetainsTheIndexAndCanRecoverOnlyOnTheOriginalDrive() {
        mount()
        val storage = DvrStorage(app)
        assertEquals(DvrIssue.None, storage.persist(tree))
        checkInterruptedWriter(storage, usb)
        disk.newFolder("Download")
        ShadowStatFs.registerStats(disk.root, 1_000_000, 900_000, 800_000)
        checkInterruptedWriter(storage, DvrDestination(LiveFolder(DRIVE.lowercase(), "Download").key))
    }

    private fun checkInterruptedWriter(storage: DvrStorage, selected: DvrDestination) {
        val id = dvrId()
        val before = storage.Writer(selected, id, false).use { writer ->
            DvrTs.packets(dvrPackets().inputStream(), { false }) { writer.append(it, 1) }
            val part = writer.commit(1000, false)
            DvrTs.packets(dvrPackets(5, 90_000L).inputStream(), { false }) { writer.append(it, 2) }
            val manager = checkNotNull(app.getSystemService(StorageManager::class.java))
            shadowOf(manager).resetStorageVolumeList()
            val failure = assertFailsWith<DvrFailure> { writer.commit(500, false) }
            assertEquals(DvrIssue.Drive, failure.issue)
            DvrRecording(id, parts = listOf(part), resumeMs = 350)
        }
        assertEquals(DvrIssue.Drive, storage.validate(selected, before))
        assertEquals(before, storage.recover(selected, before))
        assertFalse(storage.delete(selected, before))
        assertFalse(app.noBackupFilesDir.resolve("recordings/media").exists())
        mount()
        val repaired = storage.recover(selected, before)
        assertEquals(1500, repaired.durationMs)
        assertEquals(350, repaired.resumeMs)
        assertEquals(DvrIssue.None, storage.validate(selected, repaired))
        assertTrue(storage.delete(selected, repaired))
    }

    @Test fun removingDvrAccessPreservesAReadGrantItDidNotAcquire() {
        mount()
        app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val storage = DvrStorage(app)
        assertEquals(DvrIssue.None, storage.persist(tree))
        storage.releaseUnused(emptySet())
        val retained = app.contentResolver.persistedUriPermissions.single()
        assertTrue(retained.isReadPermission)
        assertFalse(retained.isWritePermission)
    }

    @Test fun trimmingAnUnpublishedTailKeepsThePreviousUsbExtentReadable() {
        mount()
        val storage = DvrStorage(app)
        assertEquals(DvrIssue.None, storage.persist(tree))
        val id = dvrId()
        val media = storage.Writer(usb, id, false).use { writer ->
            val packets = dvrPackets()
            DvrTs.packets(packets.inputStream(), { false }) { writer.append(it, 1) }
            val part = writer.commit(1000, false)
            DvrTs.packets(packets.inputStream(), { false }) { writer.append(it, 2) }
            writer.retain(0L)
            assertEquals(part.bytes, storage.open(usb, id, part).use { it.channel.size() })
            DvrRecording(id, listOf(part))
        }
        assertEquals(DvrIssue.None, storage.validate(usb, media))
        assertEquals(media, storage.recover(usb, media))
        assertTrue(storage.delete(usb, media))
    }

    @Test fun failedSetupAndForgedTreePathsCannotRetainGrants() {
        mount()
        val storage = DvrStorage(app)
        for (suffix in listOf("../other", "/absolute", "folder/./path", "a\\..\\b", "test\u0000file")) {
            val forged = DocumentsContract.buildTreeDocumentUri(HOST, "$DRIVE:$suffix")
            assertEquals(DvrIssue.Drive, storage.persist(forged))
        }
        val missing = DocumentsContract.buildTreeDocumentUri(HOST, "$DRIVE:missing")
        assertEquals(DvrIssue.Drive, storage.persist(missing))
        assertTrue(app.contentResolver.persistedUriPermissions.isEmpty())
        assertTrue(disk.root.listFiles().isNullOrEmpty())
    }

    @Test fun requiredGrantSurvivesReopeningAndLosingItCannotDeleteAnotherFile() {
        mount()
        val storage = DvrStorage(app)
        val unrelated = disk.newFile("other.ts").apply { writeText("unrelated") }
        assertEquals(DvrIssue.Drive, storage.check(usb).issue)
        assertEquals(DvrIssue.None, storage.persist(tree))
        val id = dvrId()
        val part = storage.Writer(usb, id, false).use { writer ->
            DvrTs.packets(dvrPackets().inputStream(), { false }) { writer.append(it, 1) }
            writer.commit(1000, false)
        }
        val media = DvrRecording(id, parts = listOf(part))
        val reopened = DvrStorage(app)
        assertEquals(DvrIssue.None, reopened.validate(usb, media))
        reopened.releaseUnused(setOf(tree.toString()))
        assertEquals(DvrIssue.None, reopened.check(usb).issue)
        app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertEquals(DvrIssue.Drive, reopened.check(usb).issue)
        assertEquals(DvrIssue.Drive, assertFailsWith<DvrFailure> { reopened.authorize(usb, media) }.issue)
        assertEquals(DvrIssue.Storage, assertFailsWith<DvrFailure> {
            reopened.authorize(DvrDestination(), media)
        }.issue)
        assertFalse(reopened.delete(usb, media))
        assertEquals(DvrIssue.None, reopened.persist(tree))
        assertTrue(reopened.delete(usb, media))
        assertEquals("unrelated", unrelated.readText())
        assertEquals(listOf(unrelated), disk.root.walk().filter(File::isFile).toList())
        reopened.releaseUnused(emptySet())
        assertTrue(app.contentResolver.persistedUriPermissions.isEmpty())
        assertFalse(app.noBackupFilesDir.resolve("recordings/media").exists())
    }
}

private class DvrTestDocuments(private val directory: File) : DocumentsProvider() {
    var keepDespiteDelete: String? = null
    var inaccessible: String? = null
    private fun file(id: String): File {
        if (id == TREE) return directory
        if (!isChildDocument(TREE, id) || ".." in id) throw FileNotFoundException()
        return directory.resolve(id.removePrefix("$TREE/"))
    }

    override fun onCreate() = true
    override fun isChildDocument(parent: String, child: String) = child.startsWith("$parent/")
    override fun queryRoots(projection: Array<out String>?): Cursor =
        MatrixCursor(arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))
    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(arrayOf(Document.COLUMN_DOCUMENT_ID)).apply { addRow(arrayOf(documentId)) }
    override fun queryChildDocuments(
        parentDocumentId: String, projection: Array<out String>?, sortOrder: String?,
    ): Cursor = MatrixCursor(arrayOf(Document.COLUMN_DOCUMENT_ID)).apply {
        if (parentDocumentId == inaccessible) throw FileNotFoundException()
        for (file in file(parentDocumentId).listFiles().orEmpty()) addRow(arrayOf("$parentDocumentId/${file.name}"))
    }
    override fun openDocument(id: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.parseMode(mode))
    override fun createDocument(parent: String, mime: String, name: String): String {
        val id = "$parent/$name"
        check(if (mime == Document.MIME_TYPE_DIR) file(id).mkdir() else file(id).createNewFile())
        return id
    }
    override fun deleteDocument(id: String) {
        if (file(id).name != keepDespiteDelete) check(file(id).delete())
    }
}

@Implements(Os::class)
internal class DvrTestDiskSpace {
    companion object {
        @Implementation
        @JvmStatic
        fun fstatvfs(fd: FileDescriptor): StructStatVfs {
            check(fd.valid())
            return StructStatVfs(4096, 4096, 1_000_000, 900_000, 900_000, 0, 0, 0, 0, 0, 255)
        }
    }
}
