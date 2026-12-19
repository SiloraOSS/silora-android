package org.siloserver.silo.tv.ui.screens.settings

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val DEFAULT_BACKUP_NAME = "Silora-Live-TV.silora"

internal fun datedBackupName(): String {
    val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT))
    return "Silora-Live-TV-$time.silora"
}

internal fun ContentResolver.backupDisplayName(uri: Uri): String =
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { rows ->
        if (rows.moveToFirst()) rows.getString(0) else null
    } ?: throw IOException()

@RequiresApi(29)
private fun downloads() = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

// Only published rows in primary Downloads. The database may compare names case-insensitively.
@RequiresApi(29)
internal fun ContentResolver.defaultLiveTvBackup(): Uri? {
    val root = Environment.DIRECTORY_DOWNLOADS
    val columns = arrayOf(MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.RELATIVE_PATH)
    val where = "${MediaColumns.DISPLAY_NAME}=? AND ${MediaColumns.IS_PENDING}=0 AND ${MediaColumns.RELATIVE_PATH} IN (?,?)"
    val args = arrayOf(DEFAULT_BACKUP_NAME, root, "$root/")
    val rows = query(downloads(), columns, where, args, null) ?: throw IOException()
    var match: Uri? = null
    rows.use {
        while (it.moveToNext()) {
            if (it.getString(1) != DEFAULT_BACKUP_NAME || it.getString(2)?.removeSuffix("/") != root) continue
            if (match != null) throw IOException()
            match = ContentUris.withAppendedId(downloads(), it.getLong(0))
        }
    }
    return match
}

internal sealed interface DownloadResult {
    data class Exists(val previous: Uri) : DownloadResult
    data class Saved(val name: String) : DownloadResult
}

private fun ContentResolver.renameBackup(uri: Uri, name: String) {
    val values = ContentValues().apply { put(OpenableColumns.DISPLAY_NAME, name) }
    if (update(uri, values, null, null) != 1) throw IOException()
}

// Never truncate a known-good backup. Publish and verify the new copy before
// rotating the old default. Keep both dated copies if the provider cannot roll back.
@RequiresApi(29)
internal suspend fun ContentResolver.saveLiveTvDownload(
    encrypted: ByteArray,
    dated: Boolean = false,
    replace: Uri? = null,
): DownloadResult {
    if (!dated) {
        val existing = defaultLiveTvBackup()
        if (replace != null && existing != replace) throw IOException()
        if (existing != null && replace == null) return DownloadResult.Exists(existing)
    }
    val entry = ContentValues().apply {
        put(MediaColumns.DISPLAY_NAME, if (dated || replace != null) datedBackupName() else DEFAULT_BACKUP_NAME)
        put(MediaColumns.MIME_TYPE, "application/octet-stream")
        put(MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaColumns.IS_PENDING, 1)
    }
    val uri = insert(downloads(), entry) ?: throw IOException()
    try {
        writeBackup(uri, encrypted)
        currentCoroutineContext().ensureActive()
        // A provider can report success even if it ran out of space while closing.
        if (!readLiveTvBackup(uri).contentEquals(encrypted)) throw IOException()
        currentCoroutineContext().ensureActive()
        val publish = ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }
        if (update(uri, publish, null, null) != 1) throw IOException()
    } catch (failure: Exception) {
        runCatching { delete(uri, null, null) }
        throw failure
    }

    if (replace != null) {
        currentCoroutineContext().ensureActive()
        if (defaultLiveTvBackup() != replace) throw IOException()
        renameBackup(replace, datedBackupName())
        try {
            renameBackup(uri, DEFAULT_BACKUP_NAME)
            if (defaultLiveTvBackup() != uri) throw IOException()
        } catch (failure: Exception) {
            runCatching { if (defaultLiveTvBackup() == null) renameBackup(replace, DEFAULT_BACKUP_NAME) }
            throw failure
        }
    }
    // MediaStore may suffix the name if a different installation owns it.
    return DownloadResult.Saved(backupDisplayName(uri))
}
