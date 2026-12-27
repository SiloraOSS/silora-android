package org.siloserver.silo.tv.dvr

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.Os
import androidx.core.content.edit
import androidx.core.net.toUri
import java.io.FileInputStream
import java.io.IOException

private const val AUTHORITY = "com.android.externalstorage.documents"
private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
private const val GRANTS = "dvr_folder_grants"

/** Restrict capture to real local removable volumes. Never route media to a cloud provider. */
internal class DvrStorageUsb(private val context: Context) {
    private val resolver get() = context.contentResolver
    private val grants get() = context.getSharedPreferences(GRANTS, Context.MODE_PRIVATE)

    private fun root(tree: Uri): String {
        if (tree.scheme != ContentResolver.SCHEME_CONTENT || tree.authority != AUTHORITY ||
            !DocumentsContract.isTreeUri(tree)
        ) throw IOException()
        val id = DocumentsContract.getTreeDocumentId(tree)
        val volume = id.substringBefore(':')
        if (tree != DocumentsContract.buildTreeDocumentUri(AUTHORITY, id) || ':' !in id ||
            id.any { it == '\\' || it.isISOControl() } || id.substringAfter(':').startsWith('/') ||
            id.substringAfter(':').split('/').any { it == ".." || it == "." } ||
            volume.isBlank() || volume.equals("primary", ignoreCase = true)
        ) throw IOException()
        val drives = context.getSystemService(StorageManager::class.java)?.storageVolumes.orEmpty()
        if (drives.none { it.isRemovable && it.uuid.equals(volume, ignoreCase = true) &&
                it.state == Environment.MEDIA_MOUNTED }
        ) throw IOException()
        return id
    }

    private fun permission(tree: Uri) = resolver.persistedUriPermissions.find { it.uri == tree }

    fun persist(tree: Uri, probe: () -> DvrIssue): DvrIssue {
        var acquired = 0
        var issue = DvrIssue.Drive
        try {
            root(tree)
            val previous = permission(tree)
            val missing = (if (previous?.isReadPermission == true) 0 else Intent.FLAG_GRANT_READ_URI_PERMISSION) or
                (if (previous?.isWritePermission == true) 0 else Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            if (missing != 0) {
                resolver.takePersistableUriPermission(tree, ACCESS)
                acquired = missing
            }
            val result = probe()
            if (result == DvrIssue.None && acquired != 0) {
                val key = tree.toString()
                val flags = grants.getInt(key, 0) or acquired
                // The KTX helper drops commit's result. Roll back the new grant on failure.
                if (!grants.edit().putInt(key, flags).commit()) throw IOException()
            }
            issue = result
        } catch (_: Exception) {
            issue = DvrIssue.Drive
        } finally {
            if (issue != DvrIssue.None && acquired != 0) {
                try {
                    resolver.releasePersistableUriPermission(tree, acquired)
                } catch (_: Exception) {
                    // Permission may already have been removed along with the drive.
                }
            }
        }
        return issue
    }

    /** Retain all trees referenced by any profile or by Timeshift, including old destinations. */
    fun releaseUnused(retain: Set<String>) {
        for ((key, flags) in grants.all) {
            if (key in retain || flags !is Int) continue
            try {
                val tree = key.toUri()
                if (permission(tree) != null) resolver.releasePersistableUriPermission(tree, flags and ACCESS)
                grants.edit { remove(key) }
            } catch (_: Exception) {
                // Retry a denied or unavailable provider on the next cleanup.
            }
        }
    }

    fun verify(selected: String): String {
        val tree = selected.toUri()
        val grant = permission(tree)
        if (grant == null || !grant.isReadPermission || !grant.isWritePermission) throw IOException()
        return root(tree)
    }

    fun folder(selected: String, subfolder: String?, create: Boolean): DvrFolder {
        val root = UsbFolder(resolver, selected.toUri(), verify(selected))
        return if (subfolder == null) root else root.directory(subfolder, create)
    }

    /** Confirm both the grant and provider independently of a failed media read. */
    fun accessible(selected: String, subfolder: String): Boolean = try {
        val root = UsbFolder(resolver, selected.toUri(), verify(selected))
        root.directory(subfolder, false).listedChildren()
        true
    } catch (_: Exception) {
        false
    }
}

private class UsbFolder(
    private val resolver: ContentResolver,
    private val tree: Uri,
    private val id: String,
    private val root: UsbFolder? = null,
) : DvrFolder {
    private val parent = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun child(name: String) =
        if (id.endsWith(':')) id + name else "${id.trimEnd('/')}/$name"

    private fun document(name: String) = DocumentsContract.buildDocumentUriUsingTree(tree, child(name))

    private fun make(name: String, mimeType: String): Uri {
        // ExternalStorageProvider auto-renames collisions. Only write to the
        // exact new document returned on creation. Never open an existing name.
        val created = DocumentsContract.createDocument(resolver, parent, mimeType, name) ?: throw IOException()
        if (created.authority != tree.authority ||
            DocumentsContract.getTreeDocumentId(created) != DocumentsContract.getTreeDocumentId(tree) ||
            DocumentsContract.getDocumentId(created) != child(name)
        ) throw IOException()
        return created
    }

    private fun children(): Set<String> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val projection = arrayOf(Document.COLUMN_DOCUMENT_ID)
        val documents = if (Build.VERSION.SDK_INT >= 26) resolver.query(uri, projection, null, null)
            else resolver.query(uri, projection, null, null, null)
        return documents?.use { cursor ->
            if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)
            ) throw IOException()
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        } ?: throw IOException()
    }

    fun directory(name: String, create: Boolean): UsbFolder {
        val folder = UsbFolder(resolver, tree, child(name), this)
        if (create && child(name) !in children()) make(name, Document.MIME_TYPE_DIR)
        return folder
    }

    override fun create(name: String): DvrOutput {
        val uri = make(name, "application/octet-stream")
        try {
            val file = resolver.openFileDescriptor(uri, "rw") ?: throw IOException()
            return DvrOutput(ParcelFileDescriptor.AutoCloseOutputStream(file)) {
                val stats = Os.fstatvfs(file.fileDescriptor)
                val unit = if (stats.f_frsize > 0) stats.f_frsize else stats.f_bsize
                when {
                    unit <= 0L || stats.f_bavail < 0L || stats.f_bavail > Long.MAX_VALUE / unit -> null
                    else -> stats.f_bavail * unit
                }
            }
        } catch (failure: Exception) {
            DocumentsContract.deleteDocument(resolver, uri)
            throw failure
        }
    }

    override fun read(name: String): FileInputStream {
        val file = resolver.openFileDescriptor(document(name), "r") ?: throw IOException()
        return ParcelFileDescriptor.AutoCloseInputStream(file)
    }

    override fun remove(name: String) = DocumentsContract.deleteDocument(resolver, document(name))

    // An inaccessible tree is never evidence that a document was removed. Only a
    // complete listing of the selected parent can establish a missing subfolder.
    fun listedChildren(): Set<String> {
        val absent = root != null && id !in root.children()
        val contents = try {
            children()
        } catch (failure: Exception) {
            if (!absent) throw failure
            return emptySet()
        }
        if (absent && contents.isNotEmpty()) throw IOException()
        return contents
    }

    override fun existing(names: Set<String>): Set<String> {
        val ids = listedChildren()
        return names.filterTo(mutableSetOf()) { child(it) in ids }
    }

    override fun removeIfEmpty() {
        // The system delete operation is recursive for directories. A concurrent
        // write by another application must never cause its files to be removed.
    }
}
