package org.siloserver.silo.common.livetv

import android.annotation.SuppressLint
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
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Existing private destination, distinct from a mounted volume or a granted tree. */
const val INTERNAL_REWIND_FOLDER = "silora:internal-timeshift"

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
    private val openFile: () -> SegmentFile,
) : RewindFiles {
    private class SegmentFile(val handle: ParcelFileDescriptor, val unlink: () -> Unit = {})

    // Only the current segment on a picked volume has a name. Keep its contents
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
        // recover files recorded before this process opened any folder.
        private var leftovers: Map<String, *>? = null

        private fun previousFiles(pending: SharedPreferences) = synchronized(this) {
            leftovers ?: pending.all.also { leftovers = it }
        }

        private fun recover(resolver: ContentResolver, directory: Uri, pending: SharedPreferences) {
            for ((id, parent) in previousFiles(pending)) {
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

        private fun recoverLocal(directory: File, folder: String, pending: SharedPreferences) {
            val remaining by lazy { directory.list()?.toSet() }
            for ((id, parent) in previousFiles(pending)) {
                if (parent != folder || !segmentName.matches(id) || !pending.contains(id)) continue
                val file = directory.resolve(id)
                // Process death can also land between unlink and the preference
                // update. Forget an absent name only after a successful listing.
                val gone = if (!file.exists()) remaining?.contains(id) == false
                    else file.isFile && file.canonicalFile == directory.canonicalFile.resolve(id) && file.delete()
                if (gone) pending.edit { remove(id) }
            }
        }

        fun open(context: Context, folder: String): RewindFolder = storageIo {
            if (folder == INTERNAL_REWIND_FOLDER) {
                val directory = context.noBackupFilesDir.resolve("timeshift")
                if (!directory.mkdirs() && !directory.isDirectory) throw IOException()
                return@storageIo RewindFolder { internalFile(directory) }
            }
            val pending = context.getSharedPreferences("live_rewind_pending", Context.MODE_PRIVATE)
            val local = LiveFolder.parse(folder)
            if (local != null) {
                val directory = local.directory(context, LiveStorageUse.Timeshift, create = true)
                recoverLocal(directory, folder, pending)
                return@storageIo RewindFolder {
                    // Check the exact drive again at each rotation, including after a remount.
                    localFile(local.directory(context, LiveStorageUse.Timeshift), folder, pending)
                }
            }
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
            recover(resolver, directory, pending)
            RewindFolder { documentFile(resolver, directory, pending) }
        }

        // Serialize opening and unlinking the private scratch name across tunes.
        // No bytes are written until the name is gone. Closing the descriptor
        // (including on process death) frees the segment automatically.
        @Synchronized
        private fun internalFile(directory: File): SegmentFile {
            val path = File(directory, "segment.tmp")
            val handle = ParcelFileDescriptor.open(
                path, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE,
            )
            try {
                if (!path.delete()) throw IOException()
                return SegmentFile(handle)
            } catch (e: Exception) {
                handle.close()
                throw e
            }
        }

        private val segmentName = Regex("silora-rewind-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.tmp")

        @SuppressLint("UseKtx") // The KTX helper discards the commit result needed before the first write.
        private fun localFile(directory: File, folder: String, pending: SharedPreferences): SegmentFile {
            val file = directory.resolve("silora-rewind-${UUID.randomUUID()}.tmp")
            if (!file.createNewFile()) throw IOException()
            fun unlink() {
                if (!file.delete()) throw IOException()
                pending.edit { remove(file.name) }
            }
            try {
                if (!pending.edit().putString(file.name, folder).commit()) throw IOException()
                return SegmentFile(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE), ::unlink)
            } catch (e: Exception) {
                unlink()
                throw e
            }
        }

        private fun documentFile(resolver: ContentResolver, directory: Uri, pending: SharedPreferences): SegmentFile {
            val document = DocumentsContract.createDocument(
                resolver, directory, "application/octet-stream", "silora-rewind-${UUID.randomUUID()}.tmp",
            ) ?: throw IOException()
            fun unlink() {
                if (!DocumentsContract.deleteDocument(resolver, document)) throw IOException()
                pending.edit { remove(document.toString()) }
            }
            try {
                pending.edit { putString(document.toString(), directory.toString()) }
                return SegmentFile(resolver.openFileDescriptor(document, "rw") ?: throw IOException(), ::unlink)
            } catch (e: Exception) {
                unlink()
                throw e
            }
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
        val file = openFile()
        try {
            val free = availableBytes(file.handle)
            if (free <= ROTATION_RESERVE) throw IOException()
            val segment = Segment(file, free)
            files.add(segment)
            writing = segment
            return segment
        } catch (e: Exception) {
            try {
                file.handle.close()
            } finally {
                file.unlink()
            }
            throw e
        }
    }

    override fun close() {
        closed = true
        first = null
        files.toList().forEach { it.delete() }
    }

    private inner class Segment(
        private val file: SegmentFile,
        val freeAtOpen: Long,
    ) : RewindFile {
        private val handle get() = file.handle
        private var written = 0L
        private var nextCheck = SPACE_CHECK_INTERVAL

        fun seal() {
            if (writing !== this) return
            file.unlink()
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

/** Open the chosen destination lazily on the storage worker. */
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
