package org.siloserver.silo.tv.dvr

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@androidx.annotation.OptIn(UnstableApi::class)
class DvrMediaSourceTest {
    @get:Rule val temporary = TemporaryFolder()
    private val internal = DvrDestination()
    private val storage by lazy { DvrStorage(temporary.root) { 1L shl 30 } }
    private val id = dvrId()
    private var snapshot: DvrRecording? = DvrRecording(id)
    private var active = true
    private val media by lazy { DvrMedia.LocalSource(storage, internal, { snapshot }, { active }) }

    private fun spec(item: String, position: Long = 0, count: Long = C.LENGTH_UNSET.toLong()) = DataSpec.Builder()
        .setUri("https://recordings.invalid/$item").setPosition(position).setLength(count).build()

    private fun read(item: String): ByteArray {
        val count = media.open(spec(item)).toInt()
        return try {
            val bytes = ByteArray(count)
            var delivered = 0
            while (delivered < count) {
                val n = media.read(bytes, delivered, count - delivered)
                assertTrue(n > 0)
                delivered += n
            }
            assertEquals(C.RESULT_END_OF_INPUT, media.read(bytes, 0, 1))
            bytes
        } finally {
            media.close()
        }
    }

    @Test fun publicationGrowsThePlaylistAndFinalizationEndsTheSameSource() {
        storage.Writer(internal, id, false).use { writer ->
            fun append(start: Long) {
                DvrTs.packets(dvrPackets(10, start).inputStream(), { false }) { writer.append(it, 100) }
            }
            fun publish() {
                val current = checkNotNull(snapshot)
                snapshot = current.copy(parts = current.parts + writer.commit(1000, false))
            }
            append(0)
            publish()
            append(90_000)
            val playlist = read("recording.m3u8").decodeToString()
            assertFalse(playlist.contains("1.ts"))
            assertFalse(playlist.contains("ENDLIST"))
            assertContentEquals(dvrPackets(), read("0.ts"))
            assertFailsWith<IOException> { media.open(spec("1.ts")) }
            publish()
            assertContentEquals(dvrPackets(10, 90_000), read("1.ts"))
            assertContentEquals(dvrPackets(), read("0.ts"))
            active = false
            assertTrue(read("recording.m3u8").decodeToString().endsWith("1.ts\n#EXT-X-ENDLIST\n"))
        }
    }

    @Test fun reopeningARangeCannotReadTheNextExtentOrAnUnauthorizedOwner() {
        storage.Writer(internal, id, false).use { writer ->
            val parts = List(2) {
                DvrTs.packets(dvrPackets().inputStream(), { false }) { writer.append(it, 100) }
                writer.commit(1000, false)
            }
            snapshot = DvrRecording(id, parts)
        }
        val bytes = dvrPackets()
        assertEquals(5L, media.open(spec("0.ts", bytes.size - 5L, 10)))
        val end = ByteArray(10)
        assertEquals(5, media.read(end, 0, end.size))
        assertContentEquals(bytes.takeLast(5).toByteArray(), end.copyOf(5))
        assertEquals(C.RESULT_END_OF_INPUT, media.read(end, 0, end.size))
        media.close()
        assertFailsWith<IOException> { media.open(spec("1.ts", bytes.size + 1L)) }
        assertFailsWith<IOException> { media.open(DataSpec(Uri.parse("https://provider.invalid/0.ts"))) }
        media.open(spec("1.ts", 0, 10))
        snapshot = null
        assertFailsWith<IOException> { media.read(end, 0, end.size) }
        media.close()
        assertFailsWith<IOException> { media.open(spec("recording.m3u8")) }
    }

    @Test fun usbChoiceRejectsCloudPrimaryAndUnattachedVolumesWithoutAReplacement() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val storage = DvrStorage(app)
        val original = app.contentResolver.persistedUriPermissions
        for (path in listOf("content://other/tree/1234-5678%3Amedia",
            "content://com.android.externalstorage.documents/tree/primary%3Amedia",
            "content://com.android.externalstorage.documents/tree/1234-5678%3Amedia")) {
            assertEquals(DvrIssue.Drive, storage.persist(Uri.parse(path)))
            assertEquals(DvrIssue.Drive, storage.check(DvrDestination(path)).issue)
        }
        assertEquals(original, app.contentResolver.persistedUriPermissions)
        assertFalse(app.noBackupFilesDir.resolve("recordings/media").exists())
    }
}
