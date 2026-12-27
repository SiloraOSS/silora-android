package org.siloserver.silo.common.livetv

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import java.io.File
import java.io.IOException

private const val PREFIX = "silora:volume/"
private val volumeId = Regex("[a-z0-9_-]{1,80}")

/**
 * A device-local choice, never an absolute path. Empty paths mean the app's own
 * directory, never the root of a drive. The primary default keeps its original
 * private storage representation in each feature.
 */
data class LiveFolder(val volume: String, val path: String = "") {
    init {
        require(volumeId.matches(volume) && validPath(path))
    }

    val primary get() = volume == PRIMARY
    val default get() = path.isEmpty()
    val key get() = "$PREFIX$volume/$path"

    override fun toString() = if (primary) "Internal" else "Removable"

    companion object {
        const val PRIMARY = "primary"
        val Internal = LiveFolder(PRIMARY)

        fun parse(value: String?): LiveFolder? {
            if (value == null || !value.startsWith(PREFIX)) return null
            val suffix = value.removePrefix(PREFIX)
            val id = suffix.substringBefore('/')
            val path = suffix.substringAfter('/')
            if ('/' !in suffix || !volumeId.matches(id) || !validPath(path)) return null
            return LiveFolder(id, path).takeUnless { it == Internal }
        }
    }
}

private fun validPath(path: String): Boolean = path.isEmpty() ||
    (path.length <= 2048 && !path.substringBefore('/').equals("Android", ignoreCase = true) &&
        path.split('/').all { part ->
            part.isNotBlank() && part.length <= 255 && !part.startsWith('.') &&
                part.none { it == '\\' || it.isISOControl() }
        })

/** The two app-specific directories are separate even on the same USB drive. */
enum class LiveStorageUse(internal val directory: String) { Recordings("recordings"), Timeshift("timeshift") }

/** Snapshot for the browser. Resolve the volume again for actual reads and writes. */
class LiveVolume internal constructor(
    val id: String,
    val description: String,
    private val root: File?,
    private val appFiles: File?,
) {
    val primary get() = id == LiveFolder.PRIMARY
    val hasDefault get() = primary || appFiles != null
    val canBrowse get() = root != null
    val rootPath get() = root?.absolutePath
    // Show currently available space, without counting reclaimable caches.
    fun availableBytes(): Long? = (appFiles ?: root)?.let { StatFs(it.absolutePath).availableBytes }

    companion object {
        // App-private internal storage does not require a mounted shared volume.
        val Internal = LiveVolume(LiveFolder.PRIMARY, "", null, null)
    }

    private fun File.child(name: String): File {
        val file = resolve(name)
        if (file.canonicalFile != canonicalFile.resolve(name)) throw IOException()
        return file
    }

    private fun sharedDirectory(path: String): File {
        if (!validPath(path)) throw IOException()
        var directory = root ?: throw IOException()
        if (path.isNotEmpty()) {
            for (part in path.split('/')) directory = directory.child(part)
        }
        if (!directory.isDirectory || !directory.canRead()) throw IOException()
        return directory
    }

    class Contents(val folders: List<String>, val files: List<String>)

    /** One pass over the current directory, even for slow USB drives. Files
     * are omitted unless the caller supplies a filter. */
    fun contents(path: String, includeFile: ((String) -> Boolean)? = null): Contents {
        val directory = sharedDirectory(path)
        val folders = mutableListOf<String>()
        val files = mutableListOf<String>()
        for (entry in directory.listFiles() ?: throw IOException()) {
            val relative = if (path.isEmpty()) entry.name else "$path/${entry.name}"
            if (!validPath(relative)) continue
            val list = when {
                entry.isDirectory -> folders
                includeFile?.invoke(entry.name) == true && entry.isFile -> files
                else -> continue
            }
            if (!entry.canRead()) continue
            try {
                list += directory.child(entry.name).name
            } catch (_: IOException) {
                // Skip symlinks and entries that disappeared during the scan.
            }
        }
        folders.sortWith(compareBy<String> {
            // Scoped storage typically permits both types of file here.
            if (path.isEmpty() && (it == Environment.DIRECTORY_DOWNLOADS || it == Environment.DIRECTORY_DOCUMENTS)) 0 else 1
        }.then(String.CASE_INSENSITIVE_ORDER))
        files.sortWith(String.CASE_INSENSITIVE_ORDER)
        return Contents(folders, files)
    }

    /** A single named file in the shared browser, never an app-specific default. */
    fun sharedFile(path: String, name: String): File {
        val relative = if (path.isEmpty()) name else "$path/$name"
        if (name.isEmpty() || '/' in name || !validPath(relative)) throw IOException()
        return sharedDirectory(path).child(name)
    }

    internal fun resolve(folder: LiveFolder, use: LiveStorageUse, create: Boolean): File {
        if (folder.volume != id) throw IOException()
        // A vanished user-selected directory must never be recreated or replaced.
        if (!folder.default) return sharedDirectory(folder.path)
        if (primary) throw IOException()
        val directory = (appFiles ?: throw IOException()).child(use.directory)
        if (create && !directory.isDirectory) directory.mkdir()
        if (!directory.isDirectory || !directory.canRead()) throw IOException()
        return directory
    }
}

private fun StorageVolume.id(): String? = when {
    isRemovable -> uuid?.lowercase()?.takeIf { it != LiveFolder.PRIMARY && volumeId.matches(it) }
    isPrimary -> LiveFolder.PRIMARY
    else -> null
}

/** Writers require a writable mount. A file browser can also read a write-protected drive. */
fun liveVolumes(context: Context, includeReadOnly: Boolean = false): List<LiveVolume> {
    val manager = context.getSystemService(StorageManager::class.java) ?: return emptyList()
    val mounted = manager.storageVolumes.filter {
        it.state == Environment.MEDIA_MOUNTED || includeReadOnly && it.state == Environment.MEDIA_MOUNTED_READ_ONLY
    }
    val appDirectories = context.getExternalFilesDirs(null).filterNotNull().mapNotNull { directory ->
        // One drive disappearing during discovery must not hide the other drives.
        val id = runCatching { manager.getStorageVolume(directory)?.id() }.getOrNull()
        id?.let { it to directory }
    }.toMap()
    val volumes = mounted.groupBy { it.id() }.mapNotNull { (id, matches) ->
        if (id == null) return@mapNotNull null
        // Ambiguous IDs cannot safely identify a recording destination.
        val volume = matches.singleOrNull() ?: return@mapNotNull null
        val appFiles = appDirectories[id]
        val root = if (Build.VERSION.SDK_INT >= 30) volume.directory else {
            // Before API 30 there is no public StorageVolume.directory. Only
            // derive the root from Android's own matching app directory.
            appFiles?.takeIf { it.path.endsWith("/Android/data/${context.packageName}/files") }
                ?.parentFile?.parentFile?.parentFile?.parentFile
        }
        LiveVolume(id, volume.getDescription(context), root, appFiles)
    }
    return volumes.sortedByDescending { it.primary }
}

fun LiveFolder.directory(context: Context, use: LiveStorageUse, create: Boolean = false): File {
    val mounted = liveVolumes(context).singleOrNull { it.id == volume } ?: throw IOException()
    return mounted.resolve(this, use, create)
}
