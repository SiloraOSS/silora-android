package org.siloserver.silo.common.livetv

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import java.io.IOException
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val IV_BYTES = 12
private const val TAG_BITS = 128
private const val ENCODED_BLOCK = REWIND_BLOCK + IV_BYTES + TAG_BITS / 8
private const val STORAGE_TAG = "SiloraLive"
private const val FREE_RESERVE = 512L * 1024 * 1024
private const val ROTATION_RESERVE = 1L * REWIND_SEGMENT_BYTES
private const val SPACE_CHECK_INTERVAL = 4L * 1024 * 1024

// Provider errors may contain the user's folder URI. Give the player just
// one storage failure, distinct from an error on the IPTV connection.
private inline fun <T> storageIo(block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    if (Log.isLoggable(STORAGE_TAG, Log.DEBUG)) {
        Log.d(STORAGE_TAG, "rewind storage error type=${e.javaClass.simpleName}")
    }
    throw IOException("Timeshift storage unavailable")
}

private fun availableBytes(handle: ParcelFileDescriptor): Long {
    val stats = Os.fstatvfs(handle.fileDescriptor)
    val size = stats.f_frsize.takeIf { it > 0 } ?: stats.f_bsize
    if (size <= 0 || stats.f_bavail <= 0 || stats.f_bavail > Long.MAX_VALUE / size) throw IOException()
    return stats.f_bavail * size - FREE_RESERVE
}

/** One tune owns these descriptors. All calls are serialized on the storage worker. */
internal class RewindFolder private constructor(
    private val resolver: ContentResolver,
    private val directory: Uri,
    private val pending: SharedPreferences,
) : RewindFiles {
    // Only the segment currently being written has a name. Keep its contents
    // unreadable outside this tune, including if the drive is pulled mid-write.
    private val key = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private val encoded = ByteArray(ENCODED_BLOCK)
    private var writing: Segment? = null
    private val files = mutableSetOf<Segment>()
    private var closed = false
    private var first: Segment? = newSegment()
    private val capacity = checkNotNull(first).freeAtOpen - ROTATION_RESERVE

    companion object {
        // A new tune can start while a prior tune is still closing. Only
        // recover documents recorded before this process opened any folder.
        private var leftovers: Map<String, *>? = null

        private fun recover(resolver: ContentResolver, directory: Uri, pending: SharedPreferences) {
            val previous = synchronized(this) {
                leftovers ?: pending.all.also { leftovers = it }
            }
            for ((id, parent) in previous) {
                if (parent != directory.toString() || !pending.contains(id)) continue
                val uri = id.toUri()
                if (uri.authority != directory.authority ||
                    DocumentsContract.getTreeDocumentId(uri) != DocumentsContract.getTreeDocumentId(directory) ||
                    !DocumentsContract.getDocumentId(uri).substringAfterLast('/').substringAfter(':').startsWith("silora-rewind-")
                ) continue
                try {
                    if (DocumentsContract.deleteDocument(resolver, uri)) pending.edit { remove(id) }
                } catch (_: java.io.FileNotFoundException) {
                    pending.edit { remove(id) }
                } catch (_: Exception) {
                    // Keep the exact document reference for a later remount.
                }
            }
        }

        fun open(context: Context, folder: String): RewindFolder = storageIo {
            val tree = folder.toUri()
            // Both device storage and portable USB folders use this local
            // provider. Never send a TV stream to a cloud document provider.
            if (tree.scheme != ContentResolver.SCHEME_CONTENT ||
                tree.authority != "com.android.externalstorage.documents" ||
                !DocumentsContract.isTreeUri(tree)
            ) throw IOException()
            val resolver = context.contentResolver
            val granted = resolver.persistedUriPermissions.any {
                it.uri == tree && it.isReadPermission && it.isWritePermission
            }
            if (!granted) throw IOException()
            val directory = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val pending = context.getSharedPreferences("live_rewind_pending", Context.MODE_PRIVATE)
            recover(resolver, directory, pending)
            RewindFolder(resolver, directory, pending)
        }
    }

    override fun capacityBytes() = capacity

    override fun create(): RewindFile = storageIo {
        if (closed) throw IOException()
        first?.also { first = null } ?: newSegment()
    }

    private fun newSegment(): Segment {
        // SHIELD's FUSE volume rejects writes after unlink. Remove the name
        // only when the segment is complete, keeping the read descriptor.
        writing?.seal()
        val document = DocumentsContract.createDocument(
            resolver, directory, "application/octet-stream", "silora-rewind-${UUID.randomUUID()}.tmp",
        ) ?: throw IOException()
        var handle: ParcelFileDescriptor? = null
        try {
            pending.edit { putString(document.toString(), directory.toString()) }
            val opened = resolver.openFileDescriptor(document, "rw") ?: throw IOException()
            handle = opened
            val free = availableBytes(opened)
            if (free <= ROTATION_RESERVE) throw IOException()
            val segment = Segment(opened, document, free)
            files.add(segment)
            writing = segment
            return segment
        } catch (e: Exception) {
            try {
                handle?.close()
            } finally {
                unlink(document)
            }
            throw e
        }
    }

    private fun unlink(document: Uri) {
        if (!DocumentsContract.deleteDocument(resolver, document)) throw IOException()
        pending.edit { remove(document.toString()) }
    }

    override fun close() {
        closed = true
        first = null
        files.toList().forEach { it.delete() }
    }

    private inner class Segment(
        private val handle: ParcelFileDescriptor,
        private val document: Uri,
        val freeAtOpen: Long,
    ) : RewindFile {
        private var written = 0L
        private var nextCheck = SPACE_CHECK_INTERVAL

        fun seal() {
            if (writing !== this) return
            unlink(document)
            writing = null
        }

        override fun write(bytes: ByteArray, count: Int) = storageIo {
            check(count == REWIND_BLOCK && writing === this)
            if (written + encoded.size > nextCheck) {
                if (availableBytes(handle) < SPACE_CHECK_INTERVAL) throw IOException()
                nextCheck = written + SPACE_CHECK_INTERVAL
            }
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            check(iv.size == IV_BYTES)
            iv.copyInto(encoded)
            check(cipher.doFinal(bytes, 0, count, encoded, IV_BYTES) == encoded.size - IV_BYTES)
            var offset = 0
            while (offset < encoded.size) {
                val n = Os.pwrite(handle.fileDescriptor, encoded, offset, encoded.size - offset, written)
                if (n <= 0) throw IOException()
                written += n
                offset += n
            }
        }

        override fun read(position: Long, out: ByteArray, offset: Int, length: Int): Int = storageIo {
            check(position % REWIND_BLOCK == 0L && length == REWIND_BLOCK)
            val start = position / REWIND_BLOCK * encoded.size
            var filled = 0
            while (filled < encoded.size) {
                val n = Os.pread(handle.fileDescriptor, encoded, filled, encoded.size - filled, start + filled)
                if (n <= 0) throw IOException()
                filled += n
            }
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, encoded, 0, IV_BYTES))
            cipher.doFinal(encoded, IV_BYTES, encoded.size - IV_BYTES, out, offset)
        }

        override fun delete() {
            if (!files.remove(this)) return
            try {
                handle.close()
            } catch (_: IOException) {
                // The drive may already have been removed.
            }
            try {
                seal()
            } catch (_: Exception) {
                // Keep the encrypted unfinished segment in the cleanup list.
            }
        }
    }
}

/** Open lazily on the storage worker, with a folder grant supplied by the caller. */
fun folderRewindStorage(
    context: Context,
    folder: String,
    minutes: Int,
    onFailure: () -> Unit,
    trace: TransportTrace? = null,
) = RewindStorage(minutes, { RewindFolder.open(context, folder) }, onFailure, trace)

suspend fun validateRewindFolder(context: Context, folder: String): Boolean = withContext(Dispatchers.IO) {
    try {
        val storage = RewindFolder.open(context, folder)
        try {
            if (storage.capacityBytes() < 2L * REWIND_SEGMENT_BYTES) return@withContext false
            val file = storage.create()
            val bytes = ByteArray(REWIND_BLOCK) { it.toByte() }
            file.write(bytes, bytes.size)
            file.write(bytes, bytes.size)
            storage.create() // Seal and remove the first file before testing a seek.
            val result = ByteArray(REWIND_BLOCK)
            file.read(REWIND_BLOCK.toLong(), result, 0, result.size) == result.size && bytes.contentEquals(result)
        } finally {
            storage.close()
        }
    } catch (_: IOException) {
        false
    }
}
