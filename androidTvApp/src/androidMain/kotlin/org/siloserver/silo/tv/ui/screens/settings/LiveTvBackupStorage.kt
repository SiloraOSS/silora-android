package org.siloserver.silo.tv.ui.screens.settings

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.LiveFolder
import org.siloserver.silo.common.livetv.LiveTvBackupFile
import org.siloserver.silo.common.livetv.liveVolumes

internal fun isBackupName(name: String) = name.endsWith(".silora", ignoreCase = true)

// A selection can outlive a USB mount or a permission change. Re-resolve it
// both when leaving the picker and when the viewer submits the password.
internal data class LocalBackupFile(val volume: String, val path: String, val name: String) : BackupSource {
    override fun toString() = "LocalBackupFile"

    private fun open(context: Context): FileInputStream {
        if (!isBackupName(name)) throw IOException()
        val drive = liveVolumes(context, includeReadOnly = true).singleOrNull { it.id == volume } ?: throw IOException()
        val file = drive.sharedFile(path, name)
        if (!file.isFile) throw IOException()
        return file.inputStream()
    }

    fun checkReadable(context: Context) = open(context).close()

    override fun read(context: Context): ByteArray = open(context).use(LiveTvBackupFile::read)
}

// Keep the exclusive descriptor through verification. A sync app could have
// moved our copy and put a different file at the same path in the meantime.
private inline fun File.createBackup(encrypted: ByteArray, verify: () -> Unit): Boolean {
    if (exists()) return false
    val flags = OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW
    val fd = try {
        Os.open(absolutePath, flags, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
    } catch (failure: ErrnoException) {
        if (failure.errno == OsConstants.EEXIST) return false
        throw failure
    }
    try {
        FileOutputStream(fd).use { output ->
            val original = Os.fstat(fd)
            try {
                output.write(encrypted)
                output.flush()
                verify()
            } catch (failure: Exception) {
                try {
                    val current = Os.lstat(absolutePath)
                    if (original.st_dev == current.st_dev && original.st_ino == current.st_ino) delete()
                } catch (_: ErrnoException) {
                    // The drive or file is no longer accessible.
                }
                throw failure
            }
        }
    } finally {
        // Android's FileOutputStream does not own a supplied descriptor.
        if (fd.valid()) Os.close(fd)
    }
    return true
}

/** Only create dated copies in a shared folder. Replacement of the default
 * Downloads file stays in the separate MediaStore confirmation flow. */
internal suspend fun saveLocalBackup(context: Context, folder: LiveFolder, encrypted: ByteArray): String =
    withContext(Dispatchers.IO) {
        if (folder.default) throw IOException()
        fun destination(name: String) = liveVolumes(context).singleOrNull { it.id == folder.volume }
            ?.sharedFile(folder.path, name) ?: throw IOException()

        val stem = datedBackupName().removeSuffix(".silora")
        for (index in 1..100) {
            currentCoroutineContext().ensureActive()
            val name = if (index == 1) "$stem.silora" else "$stem ($index).silora"
            val created = destination(name).createBackup(encrypted) {
                currentCoroutineContext().ensureActive()
                val saved = LocalBackupFile(folder.volume, folder.path, name).read(context)
                if (!saved.contentEquals(encrypted)) throw IOException()
                currentCoroutineContext().ensureActive()
            }
            if (created) return@withContext name
        }
        throw IOException()
    }
