package org.siloserver.silo.tv.dvr

import android.content.Context
import android.net.Uri
import android.os.StatFs
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import org.siloserver.silo.common.livetv.LiveStorageUse
import org.siloserver.silo.common.livetv.directory

internal data class DvrSpace(val available: Long?, val issue: DvrIssue = DvrIssue.None)

/** Playback may use this many leading extents. Never replace the durable index with this prefix. */
internal data class DvrInspection(val issue: DvrIssue, val readableParts: Int)

internal class DvrFailure(val issue: DvrIssue) : IOException(issue.name)

internal inline fun <T> DvrDestination.io(block: () -> T): T = try {
    block()
} catch (failure: DvrFailure) {
    throw failure
} catch (_: Exception) {
    // Document provider exceptions can contain the selected path.
    throw DvrFailure(if (usb) DvrIssue.Drive else DvrIssue.Storage)
}

internal class DvrOutput(val stream: FileOutputStream, val space: () -> Long?)

internal interface DvrFolder {
    fun create(name: String): DvrOutput
    fun read(name: String): FileInputStream
    fun remove(name: String): Boolean
    fun existing(names: Set<String>): Set<String>
    fun removeIfEmpty()
}

private class FileFolder(private val directory: File) : DvrFolder {
    override fun create(name: String): DvrOutput {
        val file = directory.child(name)
        if (!file.createNewFile()) throw IOException()
        return try {
            DvrOutput(FileOutputStream(file, true)) { directory.availableToApp() }
        } catch (failure: Exception) {
            file.delete()
            throw failure
        }
    }
    override fun read(name: String) = directory.child(name).inputStream()
    override fun remove(name: String) = directory.child(name).delete()
    override fun existing(names: Set<String>): Set<String> {
        // An unreadable or disconnected directory must not count as an
        // empty recording. Only its parent can confirm it was removed.
        val files = directory.list()?.toSet()
        if (files == null) {
            val parent = directory.parentFile?.list() ?: throw IOException()
            if (directory.name in parent) throw IOException()
            return emptySet()
        }
        return names.filterTo(mutableSetOf()) { directory.child(it).name in files }
    }
    override fun removeIfEmpty() { directory.delete() } // Never recursive.
}

private const val MIB = 1024L * 1024
private const val PREFIX = 128 * DVR_PACKET
private const val RESERVE = 512 * MIB
private const val ROTATE_AFTER = 256 * MIB
private const val SPACE_CHECK = (2 * MIB / DVR_PACKET) * DVR_PACKET
private val opaqueId = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")

private fun File.directory() = apply {
    if (!isDirectory && !mkdirs() && !isDirectory) throw IOException()
}

// Count only blocks available to this app now. Recording must not rely on reclaiming caches.
private fun File.availableToApp() = StatFs(absolutePath).availableBytes

// Match each individual component so a replaced directory, receipt or media symlink
// cannot make a valid opaque ID refer to data outside the app's recording hierarchy.
private fun File.child(name: String) = resolve(name).also {
    if (it.canonicalFile != canonicalFile.resolve(name)) throw IOException()
}

private fun name(id: String): String {
    if (!opaqueId.matches(id)) throw DvrFailure(DvrIssue.Invalid)
    return id
}

private fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

/**
 * A recording owns only the opaque files for which this installation wrote private receipts.
 * A fresh writer always starts another file. In particular we never open a returned USB
 * document for writing after a crash or adopt files by enumerating a shared directory.
 */
internal class DvrStorage private constructor(
    private val base: File,
    private val context: Context?,
    private val rotateAfter: Long,
    private val spaceOverride: (() -> Long?)?,
) {
    private val usb = context?.let(::DvrStorageUsb)

    constructor(context: Context) : this(
        context.noBackupFilesDir.resolve("recordings"), context.applicationContext, ROTATE_AFTER, null,
    )

    internal constructor(root: File, rotateAfter: Long = ROTATE_AFTER, space: () -> Long?) :
        this(root, null, rotateAfter, space)

    fun persist(tree: Uri): DvrIssue =
        usb?.persist(tree) { check(DvrDestination(tree.toString())).issue } ?: DvrIssue.Drive

    fun releaseUnused(retain: Set<String>) { usb?.releaseUnused(retain) }

    private fun mediaDirectory(destination: DvrDestination, create: Boolean): File {
        val local = destination.local
        if (local != null) return local.directory(checkNotNull(context), LiveStorageUse.Recordings, create)
        check(destination.folder == null)
        val media = base.child("media")
        return if (create) media.directory() else media
    }

    private fun verify(destination: DvrDestination) {
        val tree = destination.tree
        if (tree != null) checkNotNull(usb).verify(tree)
        else if (destination.local != null) mediaDirectory(destination, create = false)
    }

    private fun folder(destination: DvrDestination, id: String? = null, create: Boolean = false): DvrFolder {
        val subfolder = id?.let { "Silora-${name(it)}" }
        destination.tree?.let { tree ->
            return usb?.folder(tree, subfolder, create) ?: throw DvrFailure(DvrIssue.Drive)
        }
        val media = mediaDirectory(destination, create)
        val path = subfolder?.let(media::child) ?: media
        if (create && !path.isDirectory && !path.mkdir() && !path.isDirectory) throw IOException()
        return FileFolder(path)
    }

    private fun available(output: DvrOutput) =
        (if (spaceOverride == null) output.space() else spaceOverride.invoke())?.coerceAtLeast(0L)

    private fun enough(free: Long?, required: Long): Boolean =
        free == null || (free > RESERVE && required in 0..(free - RESERVE))

    /** Probe the actual chosen volume. Never infer USB capacity from the app's own data partition. */
    fun check(destination: DvrDestination, requiredBytes: Long = 0): DvrSpace = try {
        destination.io {
            val token = dvrId()
            // Scoped storage may allow video but reject arbitrary temporary
            // files (for example in Movies). Exercise the real directory layout.
            val local = destination.local != null
            val directory = folder(destination, token.takeIf { local }, create = true)
            val path = if (local) "silora-test-$token.ts" else "silora-test-$token.tmp"
            try {
                probe(directory, path, token.toByteArray(), requiredBytes)
            } finally {
                if (local) directory.removeIfEmpty()
            }
        }
    } catch (failure: DvrFailure) {
        DvrSpace(null, failure.issue)
    }

    private fun probe(directory: DvrFolder, path: String, bytes: ByteArray, requiredBytes: Long): DvrSpace {
        val output = directory.create(path)
        val free = try {
            val space = output.stream.use { file ->
                val remaining = available(output)
                if (enough(remaining, bytes.size.toLong())) {
                    file.write(bytes)
                    file.fd.sync()
                }
                remaining
            }
            if (enough(space, bytes.size.toLong())) {
                directory.read(path).use { file ->
                    file.channel.position(1)
                    val buffer = ByteArray(bytes.size - 1)
                    DataInputStream(file).readFully(buffer)
                    if (!buffer.contentEquals(bytes.copyOfRange(1, bytes.size))) throw IOException()
                }
            }
            space
        } finally {
            if (!directory.remove(path)) throw IOException()
        }
        val enoughSpace = enough(free, maxOf(requiredBytes, bytes.size.toLong()))
        return DvrSpace(free, if (enoughSpace) DvrIssue.None else DvrIssue.NoSpace)
    }

    private fun index(id: String) = base.child("index").child(name(id))

    private fun receipt(id: String, location: String) = index(id).child(name(location))

    private data class Receipt(val start: Long, val hls: Boolean, val prefixSize: Int, val fingerprint: ByteArray)

    // Bind a receipt to the exact grant and media prefix. The initial packet identifies
    // an interrupted file. At the first sync, include payload as many channels share a PAT.
    private fun saveReceipt(
        destination: DvrDestination,
        id: String,
        location: String,
        start: Long,
        hls: Boolean,
        prefix: ByteArray,
    ) {
        val file = receipt(id, location)
        val staging = File.createTempFile("new", ".tmp", index(id).directory())
        try {
            staging.outputStream().use { output ->
                DataOutputStream(output).apply {
                    writeUTF(destination.folder.orEmpty())
                    writeLong(start)
                    writeBoolean(hls)
                    writeInt(prefix.size)
                    write(digest(prefix))
                    flush()
                }
                output.fd.sync()
            }
            if (!staging.renameTo(file)) throw IOException()
        } finally {
            staging.delete()
        }
    }

    private fun receipt(destination: DvrDestination, id: String, location: String): Receipt =
        DataInputStream(receipt(id, location).inputStream()).use {
            if (it.readUTF() != destination.folder.orEmpty()) throw IOException()
            Receipt(it.readLong(), it.readBoolean(), it.readInt().also { length ->
                if (length !in DVR_PACKET..PREFIX) throw IOException()
            }, ByteArray(32).apply(it::readFully))
        }

    private fun open(directory: DvrFolder, location: String, receipt: Receipt): FileInputStream {
        val input = directory.read("${name(location)}.ts")
        return try {
            val prefix = ByteArray(receipt.prefixSize)
            DataInputStream(input).readFully(prefix)
            if (!digest(prefix).contentEquals(receipt.fingerprint)) throw IOException()
            input
        } catch (failure: Exception) {
            input.close()
            throw failure
        }
    }

    /** The service probes its selected folder before reserving a connection. Recheck
     * the grant and the identity of any earlier attempt immediately before dispatch. */
    internal fun authorize(destination: DvrDestination, recording: DvrRecording) = destination.io {
        require(recording.summary == null)
        tails(recording)
        for (location in locations(recording)) receipt(destination, recording.id, location)
        val tree = destination.tree
        if (tree != null) {
            usb?.verify(tree) ?: throw DvrFailure(DvrIssue.Drive)
        } else {
            val media = mediaDirectory(destination, create = true)
            val free = if (spaceOverride == null) media.availableToApp() else spaceOverride.invoke()
            if (!enough(free, SPACE_CHECK)) throw DvrFailure(DvrIssue.NoSpace)
        }
    }

    /** One monotonically increasing extent list per physical file. A damaged index must
     * never make a seek return an earlier block again or jump over uncommitted data. */
    private fun tails(recording: DvrRecording): Collection<DvrPart> {
        val last = mutableMapOf<String, DvrPart>()
        var current: String? = null
        for (part in recording.parts) {
            val previous = last.put(name(part.location), part)
            if (part.bytes <= 0L || part.bytes % DVR_PACKET != 0L || part.durationMs <= 0L ||
                part.offset > Long.MAX_VALUE - part.bytes ||
                part.offset != (previous?.let { it.offset + it.bytes } ?: 0L) ||
                previous != null && current != part.location
            ) throw DvrFailure(DvrIssue.Invalid)
            current = part.location
        }
        return last.values
    }

    /** Caller must still cap reads to the indexed byte count. The same file may be growing. */
    internal fun open(destination: DvrDestination, id: String, part: DvrPart): FileInputStream = destination.io {
        val input = open(folder(destination, id), part.location, receipt(destination, id, part.location))
        try {
            if (part.bytes <= 0 || part.bytes % DVR_PACKET != 0L || part.durationMs <= 0 ||
                part.offset < 0L || part.offset % DVR_PACKET != 0L ||
                part.offset > input.channel.size() - part.bytes
            ) throw IOException()
            input.channel.position(part.offset)
            input
        } catch (failure: Exception) {
            input.close()
            throw failure
        }
    }

    fun validate(destination: DvrDestination, recording: DvrRecording) = inspect(destination, recording).issue

    /** A missing or shortened file on an accessible volume is a media problem. Stop at the
     * first hole, even if a later file exists. Loss of the USB grant or folder invalidates
     * the entire inspection. A retry always starts with all original extents and receipts. */
    fun inspect(destination: DvrDestination, recording: DvrRecording): DvrInspection {
        if (recording.summary != null || !opaqueId.matches(recording.id) || !recording.playable)
            return DvrInspection(DvrIssue.Invalid, 0)
        var readable = 0
        try {
            val files = tails(recording)
            val directory = folder(destination, recording.id)
            for (tail in files) {
                val proof = receipt(destination, recording.id, tail.location)
                open(directory, tail.location, proof).use { input ->
                    val size = input.channel.size()
                    var end = readable
                    while (end < recording.parts.size) {
                        val part = recording.parts[end]
                        if (part.location != tail.location || part.offset + part.bytes > size) break
                        end++
                    }
                    // Normally two boundary checks per physical file. Only move back
                    // through the index if the last whole extent itself is damaged.
                    val complete = end
                    while (end > readable) {
                        val part = recording.parts[end - 1]
                        input.channel.position(part.offset)
                        if (input.read() == DVR_SYNC) {
                            input.channel.position(part.offset + part.bytes - DVR_PACKET)
                            if (input.read() == DVR_SYNC) break
                        }
                        end--
                    }
                    readable = end
                    if (end != complete) throw DvrFailure(DvrIssue.Invalid)
                    if (tail.offset + tail.bytes > size) throw IOException()
                }
            }
            return DvrInspection(DvrIssue.None, readable)
        } catch (failure: Exception) {
            val issue = (failure as? DvrFailure)?.issue ?: DvrIssue.Storage
            val tree = destination.tree
            if (tree != null && usb?.accessible(tree, "Silora-${recording.id}") != true)
                return DvrInspection(DvrIssue.Drive, 0)
            if (destination.local != null && destination.usb &&
                runCatching { folder(destination, recording.id).existing(emptySet()) }.isFailure)
                return DvrInspection(DvrIssue.Drive, 0)
            return DvrInspection(issue, readable)
        }
    }

    /** Include interrupted files, but never sweep media based on a directory listing. */
    private fun locations(recording: DvrRecording): Set<String> = buildSet {
        recording.parts.forEach { add(name(it.location)) }
        index(recording.id).list()?.filterTo(this) { opaqueId.matches(it) }
    }

    fun delete(destination: DvrDestination, recording: DvrRecording): Boolean = try {
        require(recording.summary == null)
        val paths = locations(recording)
        if (paths.isNotEmpty()) {
            val directory = folder(destination, recording.id)
            val names = paths.mapTo(mutableSetOf()) { "$it.ts" }
            val present = directory.existing(names)
            // Process death can leave a library row after both media and receipts
            // have gone. Skip only pairs confirmed absent. A surviving receipt must
            // still match this destination, and a surviving file must have proof.
            val owned = paths.filter { "$it.ts" in present || receipt(recording.id, it).exists() }
                .associateWith { receipt(destination, recording.id, it) }
            for ((location, metadata) in owned) {
                if ("$location.ts" in present) open(directory, location, metadata).close()
            }
            for ((location, metadata) in owned) {
                if ("$location.ts" !in present) continue
                if (destination.folder != null) open(directory, location, metadata).close()
                if (!directory.remove("$location.ts")) throw IOException()
            }
            // Keep the receipts if the provider acknowledged a delete but a file
            // remains, or if the drive vanished before we could verify removal.
            if (directory.existing(names).isNotEmpty()) throw IOException()
            directory.removeIfEmpty()
            verify(destination)
            for (location in owned.keys) {
                val note = receipt(recording.id, location)
                if (note.exists() && !note.delete()) throw IOException()
            }
        }
        index(recording.id).delete()
        true
    } catch (_: Exception) {
        false
    }

    /**
     * Re-index complete TS packets after the last published checkpoint. No file is reopened for
     * writing. For HLS, trust only complete committed segments so a retry cannot duplicate media.
     */
    fun recover(destination: DvrDestination, recording: DvrRecording): DvrRecording {
        require(recording.summary == null)
        var result = recording
        try {
            val directory = folder(destination, recording.id)
            val latest = recording.parts.lastOrNull()
            val indexed = recording.parts.mapTo(mutableSetOf()) { it.location }
            val candidates = locations(recording)
                .filter { it == latest?.location || it !in indexed }
                .map { it to receipt(destination, recording.id, it) }
                .filter { (location, metadata) ->
                    location == latest?.location || metadata.start >= (recording.lastWrite ?: latest?.start ?: 0)
                }.sortedBy { it.second.start }
            for ((location, metadata) in candidates) {
                if (metadata.hls) continue
                val previous = result.parts.lastOrNull { it.location == location }
                val offset = previous?.let { it.offset + it.bytes } ?: 0L
                open(directory, location, metadata).use { input ->
                    if (input.channel.size() <= offset) return@use
                    input.channel.position(offset)
                    val recovered = DvrTs.recover(input, continuation = previous != null) ?: return@use
                    val start = previous?.let { it.start + it.durationMs / 1000 } ?: metadata.start
                    val part = DvrPart(location, recovered.bytes, recovered.durationMs, start,
                        discontinuity = previous == null && result.parts.isNotEmpty(), offset = offset)
                    result = result.copy(
                        parts = result.parts + part,
                        firstWrite = result.firstWrite ?: start,
                        lastWrite = start + part.durationMs / 1000,
                    )
                }
            }
        } catch (_: Exception) {
            // The directory may be detached. Retain the existing index for a later retry.
        }
        return result
    }

    internal inner class Writer(
        private val destination: DvrDestination,
        private val id: String,
        private val hls: Boolean,
    ) : Closeable {
        private val directory by lazy { folder(destination, id, create = true) }
        private var location = ""
        private val prefix = ByteArrayOutputStream(PREFIX)
        private var output: DvrOutput? = null
        private var buffer: BufferedOutputStream? = null
        private var offset = 0L
        private var nextCheck = 0L
        private var start = 0L
        var bytes: Long = 0
            private set

        private fun begin(packet: ByteArray, at: Long) {
            location = dvrId()
            val file = directory.create("$location.ts")
            try {
                if (!enough(available(file), SPACE_CHECK)) throw DvrFailure(DvrIssue.NoSpace)
                saveReceipt(destination, id, location, at, hls, packet)
                file.stream.write(packet)
                file.stream.fd.sync()
                output = file
                buffer = file.stream.buffered(64 * 1024)
                nextCheck = SPACE_CHECK
                offset = 0L
                prefix.reset()
            } catch (failure: Exception) {
                file.stream.close()
                if (directory.remove("$location.ts")) receipt(id, location).delete()
                throw failure
            }
        }

        fun append(packet: ByteArray, at: Long) = destination.io {
            require(packet.size == DVR_PACKET)
            if (bytes == 0L) start = at
            val file = output
            if (file == null) {
                begin(packet, at)
            } else {
                checkNotNull(buffer).write(packet)
            }
            if (offset == 0L && prefix.size() < PREFIX) prefix.write(packet)
            bytes += DVR_PACKET
            // Check after writing the already budgeted block. If this is the last
            // safe block, the TS index still matches the file and can be committed.
            if (offset + bytes >= nextCheck) {
                checkNotNull(buffer).flush()
                if (!enough(available(checkNotNull(output)), SPACE_CHECK)) throw DvrFailure(DvrIssue.NoSpace)
                nextCheck += SPACE_CHECK
            }
        }

        /** Discard only the current writer's unpublished tail. Previously indexed
         * ranges remain immutable, including while another reader has the file open. */
        fun retain(length: Long) = destination.io {
            require(length in 0..bytes && length % DVR_PACKET == 0L)
            if (length == bytes) return@io
            verify(destination)
            if (length == 0L && offset == 0L) {
                // Nothing in this new file was playable. Match its actual prefix
                // before removing it, just as for a viewer-initiated deletion.
                close()
                val head = prefix.toByteArray()
                open(directory, location, Receipt(start, hls, head.size, digest(head))).close()
                if (!directory.remove("$location.ts") || !receipt(id, location).delete()) throw IOException()
            } else {
                checkNotNull(buffer).flush()
                val stream = checkNotNull(output).stream
                stream.channel.truncate(offset + length)
                if (length == 0L) stream.fd.sync() // A positive range is synced by commit().
            }
            bytes = length
        }

        fun commit(durationMs: Long, discontinuity: Boolean): DvrPart = destination.io {
            check(durationMs > 0 && bytes > 0)
            // An open descriptor can outlive the viewer's grant. Revalidate the
            // chosen volume before each new range becomes visible to a reader.
            verify(destination)
            checkNotNull(buffer).flush()
            checkNotNull(output).stream.fd.sync()
            if (offset == 0L) {
                val head = prefix.toByteArray().copyOf(minOf(prefix.size().toLong(), bytes).toInt())
                saveReceipt(destination, id, location, start, hls, head)
            }
            val part = DvrPart(location, bytes, durationMs, start, discontinuity, offset)
            offset += bytes
            bytes = 0
            if (offset >= rotateAfter) close()
            part
        }

        override fun close() = destination.io {
            val previous = buffer
            output = null
            buffer = null
            previous?.close()
            Unit
        }
    }
}
