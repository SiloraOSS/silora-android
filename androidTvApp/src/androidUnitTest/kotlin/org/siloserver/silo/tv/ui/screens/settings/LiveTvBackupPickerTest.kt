package org.siloserver.silo.tv.ui.screens.settings

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.tv.R
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LiveTvBackupPickerTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val target = BackupTarget("server", "account", "profile")
    private val document = Uri.parse("content://test.documents/backup")
    private val resolver get() = ui.activity.contentResolver
    private lateinit var documents: BackupDocuments

    private class Picker : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry get() = this
        var missing = false
        var result: Uri? = null

        override fun <I, O> onLaunch(
            requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
        ) {
            if (missing) throw ActivityNotFoundException()
            val data = result?.let { Intent().setData(it) }
            dispatchResult(requestCode, if (data == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, data)
        }
    }

    private fun installPicker(): Picker {
        val picker = Picker()
        ui.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                ProvideLiveTvBackupPicker { documents = checkNotNull(LocalBackupDocuments.current) }
            }
        }
        return picker
    }

    @Test fun androidFallbackChecksOpenAndCreateSeparatelyAndSkipsTheTvStub() {
        val manager = shadowOf(ui.activity.packageManager)
        val open = ActivityResultContracts.OpenDocument().createIntent(ui.activity, arrayOf("*/*"))
        val save = ActivityResultContracts.CreateDocument("application/octet-stream")
            .createIntent(ui.activity, DEFAULT_BACKUP_NAME)
        fun handler(pkg: String) = ResolveInfo().apply {
            activityInfo = manager.addActivityIfNotPresent(ComponentName(pkg, "Picker"))
        }
        manager.setResolveInfosForIntent(open, listOf(handler("com.android.tv.frameworkpackagestubs")))
        manager.setResolveInfosForIntent(save, listOf(handler("test.documents")))
        assertFalse(ui.activity.hasBackupPicker(save = false))
        assertTrue(ui.activity.hasBackupPicker(save = true))
        manager.setResolveInfosForIntent(open, listOf(handler("test.documents")))
        manager.setResolveInfosForIntent(save, emptyList())
        assertTrue(ui.activity.hasBackupPicker(save = false))
        assertFalse(ui.activity.hasBackupPicker(save = true))
    }

    @Test fun missingPickerOffersLookupButCancellationDoesNot() {
        val picker = installPicker()
        ui.runOnIdle {
            picker.missing = true
            documents.open(target)
            documents.save(byteArrayOf(1))
            assertEquals(1, ShadowToast.shownToastCount())
            assertEquals(ui.activity.getString(R.string.live_tv_backup_picker_error), ShadowToast.getTextOfLatestToast())
        }
        ui.runOnIdle {
            assertEquals(BackupRequest(target, null, missingPicker = true), documents.selected)
            documents.dismiss()
            picker.missing = false
            documents.open(target)
            documents.save(byteArrayOf(2))
        }
        ui.runOnIdle {
            assertNull(documents.selected)
            assertEquals(1, ShadowToast.shownToastCount())
            documents.downloads(target)
        }
        ui.runOnIdle {
            assertEquals(BackupRequest(target, null), documents.selected)
            documents.dismiss()
            picker.result = document
            documents.open(target)
        }
        ui.runOnIdle {
            assertEquals(BackupRequest(target, document), documents.selected)
            documents.dismiss()
        }
        ui.runOnIdle { assertNull(documents.selected) }
    }

    @Test fun openWithRequiresContentUriAndActualReadGrant() {
        val intent = Intent(Intent.ACTION_VIEW, document)
        assertNull(ui.activity.grantedBackupUri(intent))
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Robolectric grants every URI by default, including those without a real grant.
        val denied = object : ContextWrapper(ui.activity) {
            override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int) = PackageManager.PERMISSION_DENIED
        }
        assertNull(denied.grantedBackupUri(intent))
        assertEquals(document, ui.activity.grantedBackupUri(intent))
        assertNull(ui.activity.grantedBackupUri(intent.setData(Uri.parse("file:///private"))))
    }

    @Test fun fileUrisNeverReachRestoreOrSave() {
        val picker = installPicker()
        ui.runOnIdle {
            picker.result = Uri.parse("file:///data/private")
            documents.open(target)
            assertEquals(ui.activity.getString(R.string.live_tv_backup_read_error), ShadowToast.getTextOfLatestToast())
            documents.save(byteArrayOf(1))
            assertEquals(ui.activity.getString(R.string.live_tv_backup_write_error), ShadowToast.getTextOfLatestToast())
        }
        ui.runOnIdle { assertNull(documents.selected) }
    }

    @Test fun pendingRestoreStaysBoundToSignedInAccountServerAndProfile() {
        val owner = AccountEntry(target.account, target.server, profileId = target.profile)
        assertTrue(target.matches(owner))
        assertFalse(target.matches(owner.copy(localAccountId = "other")))
        assertFalse(target.matches(owner.copy(serverId = "other")))
        assertFalse(target.matches(owner.copy(profileId = "other")))
        assertFalse(target.matches(owner.copy(profileId = null)))
        assertFalse(target.matches(owner.copy(needsSignIn = true)))
        assertFalse(target.matches(null))
    }

    @Test fun revokedAccessAndInterruptedReadsRejectTheDocument() {
        val provider = shadowOf(resolver)
        provider.registerInputStreamSupplier(document) { throw SecurityException() }
        assertFailsWith<SecurityException> { resolver.readLiveTvBackup(document) }
        var closed = false
        provider.registerInputStreamSupplier(document) {
            object : InputStream() {
                override fun read(): Int = throw IOException()
                override fun close() { closed = true }
            }
        }
        assertFailsWith<IOException> { resolver.readLiveTvBackup(document) }
        assertTrue(closed)
    }

    class Downloads : ContentProvider() {
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val pending = Uri.withAppendedPath(collection, "42")
        val previous = Uri.withAppendedPath(collection, "3")
        val deleted = mutableListOf<Uri>()
        val names = mutableMapOf<Uri, String>()
        var published = false
        var failRename = false
        var duplicate = false
        var folder = "Download/"

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor {
            val rows = MatrixCursor(checkNotNull(projection))
            if (uri == collection) {
                assertTrue(checkNotNull(selection).contains("${MediaStore.MediaColumns.IS_PENDING}=0"))
                assertEquals(listOf(DEFAULT_BACKUP_NAME, "Download", "Download/"), selectionArgs?.toList())
                for ((location, name) in names) {
                    if (location == pending && !published) continue
                    rows.addRow(arrayOf<Any>(location.lastPathSegment!!.toLong(), name, folder))
                    if (duplicate) rows.addRow(arrayOf<Any>(99L, name, folder))
                }
            } else {
                names[uri]?.let { rows.addRow(arrayOf<Any>(it)) }
            }
            return rows
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            assertEquals(collection, uri)
            assertEquals(1, values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
            names[pending] = checkNotNull(values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME))
            return pending
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            val name = values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME)
            if (name != null) {
                assertTrue(published)
                if (failRename && uri == pending) throw IOException()
                names[uri] = name
            } else {
                assertEquals(pending, uri)
                assertEquals(0, values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
                published = true
            }
            return 1
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            deleted.add(uri)
            return 1
        }
    }

    private val bytes = ByteArray(64).also { "SILORATV\u0001".encodeToByteArray().copyInto(it) }

    @Test fun automaticLookupRequiresOneExactPublishedRootFile() {
        val provider = Robolectric.setupContentProvider(Downloads::class.java, "media")
        for (other in listOf(datedBackupName(), "Silora-Live-TV (1).silora", DEFAULT_BACKUP_NAME.lowercase())) {
            provider.names[provider.previous] = other
            assertNull(resolver.defaultLiveTvBackup())
        }
        provider.names[provider.pending] = DEFAULT_BACKUP_NAME
        assertNull(resolver.defaultLiveTvBackup())
        provider.names[provider.previous] = DEFAULT_BACKUP_NAME
        provider.folder = "Download/subfolder/"
        assertNull(resolver.defaultLiveTvBackup())
        provider.folder = "Download"
        assertEquals(provider.previous, resolver.defaultLiveTvBackup())
        provider.duplicate = true
        assertFailsWith<IOException> { resolver.defaultLiveTvBackup() }
    }

    @Test fun replacementRequiresTheSameFileAndRestoresTheOldNameOnFailure() = runBlocking {
        val provider = Robolectric.setupContentProvider(Downloads::class.java, "media")
        provider.names[provider.previous] = DEFAULT_BACKUP_NAME
        assertEquals(DownloadResult.Exists(provider.previous), resolver.saveLiveTvDownload(bytes))
        assertFailsWith<IOException> { resolver.saveLiveTvDownload(bytes, replace = document) }
        assertEquals(1, provider.names.size)
        shadowOf(resolver).registerOutputStreamSupplier(provider.pending) { ByteArrayOutputStream() }
        shadowOf(resolver).registerInputStreamSupplier(provider.pending) { bytes.inputStream() }
        provider.failRename = true
        assertFailsWith<IOException> { resolver.saveLiveTvDownload(bytes, replace = provider.previous) }
        assertEquals(provider.previous, resolver.defaultLiveTvBackup())
        assertTrue(provider.deleted.isEmpty())
    }

    @Test fun mismatchedReadBackLeavesPreviousFileUntouched() = runBlocking {
        val provider = Robolectric.setupContentProvider(Downloads::class.java, "media")
        provider.names[provider.previous] = DEFAULT_BACKUP_NAME
        shadowOf(resolver).registerOutputStreamSupplier(provider.pending) { ByteArrayOutputStream() }
        shadowOf(resolver).registerInputStreamSupplier(provider.pending) { bytes.copyOf(62).inputStream() }
        assertFailsWith<IOException> { resolver.saveLiveTvDownload(bytes, replace = provider.previous) }
        assertEquals(provider.previous, resolver.defaultLiveTvBackup())
        assertFalse(provider.published)
        assertEquals(listOf(provider.pending), provider.deleted)
    }

    @Test fun successfulDownloadIsPublishedOnlyAfterClose() = runBlocking {
        val provider = Robolectric.setupContentProvider(Downloads::class.java, "media")
        val stream = object : ByteArrayOutputStream() {
            var closed = false
            override fun close() {
                assertFalse(provider.published)
                closed = true
            }
        }
        shadowOf(resolver).registerOutputStreamSupplier(provider.pending) { stream }
        shadowOf(resolver).registerInputStreamSupplier(provider.pending) { stream.toByteArray().inputStream() }
        assertEquals(DownloadResult.Saved(DEFAULT_BACKUP_NAME), resolver.saveLiveTvDownload(bytes))
        assertContentEquals(bytes, stream.toByteArray())
        assertTrue(stream.closed)
        assertTrue(provider.published)
        assertTrue(provider.deleted.isEmpty())
    }

    @Test fun insufficientSpaceDeletesOnlyTheNewPendingDownload() = runBlocking {
        val provider = Robolectric.setupContentProvider(Downloads::class.java, "media")
        shadowOf(resolver).registerOutputStreamSupplier(provider.pending) {
            object : ByteArrayOutputStream() {
                override fun close() = throw IOException("ENOSPC")
            }
        }
        val failure = assertFailsWith<IOException> { resolver.saveLiveTvDownload(byteArrayOf(1)) }
        assertEquals("ENOSPC", failure.message)
        assertFalse(provider.published)
        assertEquals(listOf(provider.pending), provider.deleted)
    }

    @Test fun cancellationDuringWriteDiscardsTheUnpublishedDownload() = runBlocking {
        val provider = Robolectric.setupContentProvider(Downloads::class.java, "media")
        val writer = launch {
            shadowOf(resolver).registerOutputStreamSupplier(provider.pending) {
                object : ByteArrayOutputStream() {
                    override fun close() { this@launch.cancel() }
                }
            }
            resolver.saveLiveTvDownload(byteArrayOf(1))
        }
        writer.join()
        assertTrue(writer.isCancelled)
        assertFalse(provider.published)
        assertEquals(listOf(provider.pending), provider.deleted)
    }
}
