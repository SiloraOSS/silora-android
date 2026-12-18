package org.siloserver.silo.tv.ui.screens.settings

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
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

    @Test fun missingPickerAndCancellationLeaveNoSelectionAndAllowRetry() {
        val picker = installPicker()
        ui.runOnIdle {
            picker.missing = true
            documents.open(target)
            documents.save(byteArrayOf(1))
            assertEquals(2, ShadowToast.shownToastCount())
            assertEquals(ui.activity.getString(R.string.live_tv_backup_picker_error), ShadowToast.getTextOfLatestToast())
            picker.missing = false
            documents.open(target)
            documents.save(byteArrayOf(2))
        }
        ui.runOnIdle {
            assertNull(documents.selected)
            assertEquals(2, ShadowToast.shownToastCount())
            picker.result = document
            documents.open(target)
        }
        ui.runOnIdle {
            assertEquals(target to document, documents.selected)
            documents.dismiss()
        }
        ui.runOnIdle { assertNull(documents.selected) }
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
        val pending = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "42")
        val deleted = mutableListOf<Uri>()
        var published = false

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            assertEquals(MediaStore.Downloads.EXTERNAL_CONTENT_URI, uri)
            assertEquals(1, values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
            return pending
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            assertEquals(pending, uri)
            assertEquals(0, values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
            published = true
            return 1
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            deleted.add(uri)
            return 1
        }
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
        val bytes = byteArrayOf(1, 2, 3)
        resolver.saveLiveTvDownload(bytes)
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
