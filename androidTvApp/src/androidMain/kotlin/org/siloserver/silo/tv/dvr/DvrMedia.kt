package org.siloserver.silo.tv.dvr

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistTracker
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

private const val ROOT = "https://recordings.invalid/"
private const val MANIFEST = "${ROOT}recording.m3u8"

/** The local EVENT playlist only grows by appending fully committed ranges. */
internal fun DvrRecording.playlist(active: Boolean): String = buildString {
    appendLine("#EXTM3U")
    appendLine("#EXT-X-VERSION:6")
    appendLine("#EXT-X-PLAYLIST-TYPE:EVENT")
    appendLine("#EXT-X-START:TIME-OFFSET=0.000,PRECISE=YES")
    val longest = parts.maxOfOrNull { it.durationMs } ?: 0L
    appendLine("#EXT-X-TARGETDURATION:${maxOf(4L, (longest + 999) / 1000)}")
    appendLine("#EXT-X-MEDIA-SEQUENCE:0")
    for ((ordinal, part) in parts.withIndex()) {
        if (ordinal != 0 && part.discontinuity) appendLine("#EXT-X-DISCONTINUITY")
        val fraction = (part.durationMs % 1000).toString().padStart(3, '0')
        appendLine("#EXTINF:${part.durationMs / 1000}.$fraction,")
        appendLine("$ordinal.ts")
    }
    if (!active) appendLine("#EXT-X-ENDLIST")
}

/**
 * One local-only player source for TS and clear HLS recordings. Never give the player a
 * filesystem path, document grant, upstream address or a network-capable fallback.
 */
@UnstableApi
internal object DvrMedia {
    fun source(
        storage: DvrStorage,
        destination: DvrDestination,
        snapshot: () -> DvrRecording?,
        active: () -> Boolean,
        recordingId: String? = null,
    ): HlsMediaSource {
        // A growing item can finalize between clicking Play and creating
        // this source. Only loader threads should open the final index.
        val id = recordingId ?: snapshot()?.id
        val factory = DataSource.Factory {
            LocalSource(storage, destination, { snapshot()?.takeIf { it.id == id } }, active)
        }
        val live = MediaItem.LiveConfiguration.Builder()
            .setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f)
            .build()
        val item = MediaItem.Builder().setUri(MANIFEST).setLiveConfiguration(live).build()
        return HlsMediaSource.Factory(factory)
            .setPlaylistTrackerFactory { sources, errors, parsers, cmcd, executors ->
                // Leave room for the recording service's bounded reconnects at the growing edge.
                DefaultHlsPlaylistTracker(sources, errors, parsers, cmcd, 60.0, executors)
            }
            .createMediaSource(item)
    }

    internal class LocalSource(
        private val storage: DvrStorage,
        private val destination: DvrDestination,
        private val snapshot: () -> DvrRecording?,
        private val active: () -> Boolean,
    ) : BaseDataSource(false) {
        private var input: InputStream? = null
        private var remaining = 0L
        private var uri: Uri? = null

        override fun getUri() = uri

        override fun open(dataSpec: DataSpec): Long = destination.io {
            transferInitializing(dataSpec)
            // Read active first so finalization cannot publish ENDLIST with a stale tail.
            val growing = active()
            val recording = snapshot() ?: throw IOException()
            val address = dataSpec.uri.buildUpon().clearQuery().build().toString()
            val offset = dataSpec.position
            if (offset < 0L) throw IOException()
            if (address == MANIFEST) {
                val bytes = recording.playlist(growing).toByteArray()
                if (offset > bytes.size) throw IOException()
                remaining = bytes.size - offset
                input = ByteArrayInputStream(bytes, offset.toInt(), remaining.toInt())
            } else {
                if (!address.startsWith(ROOT) || !address.endsWith(".ts")) throw IOException()
                val ordinal = address.removePrefix(ROOT).removeSuffix(".ts").toIntOrNull() ?: throw IOException()
                val part = recording.parts.getOrNull(ordinal) ?: throw IOException()
                if (offset > part.bytes) throw IOException()
                remaining = part.bytes - offset
                val file = storage.open(destination, recording.id, part)
                try {
                    file.channel.position(part.offset + offset)
                    input = file
                } catch (failure: Exception) {
                    file.close()
                    throw failure
                }
            }
            if (dataSpec.length != C.LENGTH_UNSET.toLong()) remaining = minOf(remaining, dataSpec.length)
            uri = dataSpec.uri
            transferStarted(dataSpec)
            remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = destination.io {
            if (length == 0) return@io 0
            if (remaining == 0L) return@io C.RESULT_END_OF_INPUT
            if (snapshot() == null) throw IOException()
            val count = checkNotNull(input).read(buffer, offset, minOf(length.toLong(), remaining).toInt())
            if (count < 0) throw IOException() // A detached drive is not an ordinary end of file.
            remaining -= count
            bytesTransferred(count)
            count
        }

        override fun close() {
            try {
                destination.io { input?.close() }
            } finally {
                input = null
                if (uri != null) transferEnded()
                uri = null
            }
        }
    }
}
