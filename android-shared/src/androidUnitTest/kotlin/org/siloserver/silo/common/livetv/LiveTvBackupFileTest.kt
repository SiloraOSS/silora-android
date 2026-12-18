package org.siloserver.silo.common.livetv

import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import okio.ByteString.Companion.decodeBase64

class LiveTvBackupFileTest {
    private val password = "café test 📺".toCharArray()
    private val payload = "example://subscription/private-credential".encodeToByteArray()

    @Test fun versionOneRemainsPortableAcrossBuilds() {
        // Independent libsodium Argon2id + AES-GCM vector with incrementing salt and nonce bytes.
        val file = checkNotNull(
            "U0lMT1JBVFYBAAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaG6hurdycXEstKvBHrnd/WFa97oVm8R0CBDMfGssS".decodeBase64()
        ).toByteArray()
        assertContentEquals("""{"version":1}""".encodeToByteArray(), LiveTvBackupFile.decrypt(file, password))
    }

    @Test fun independentBackupsHaveFreshSaltAndNonceAndRoundTripWithoutCleartext() {
        val first = LiveTvBackupFile.encrypt(payload, password)
        val second = LiveTvBackupFile.encrypt(payload, password)
        assertFalse(first.copyOfRange(9, 25).contentEquals(second.copyOfRange(9, 25)))
        assertFalse(first.copyOfRange(25, 37).contentEquals(second.copyOfRange(25, 37)))
        assertFalse(first.decodeToString().contains("private-credential"))
        assertContentEquals(payload, LiveTvBackupFile.decrypt(LiveTvBackupFile.read(first.inputStream()), password))
    }

    @Test fun tamperingTruncationAndWrongPasswordAllFailWithoutExposingContents() {
        val original = LiveTvBackupFile.encrypt(payload, password)
        val wrong = assertFailsWith<IllegalArgumentException> {
            LiveTvBackupFile.decrypt(original, "wrong password".toCharArray())
        }
        assertNull(wrong.cause)
        assertFalse(wrong.stackTraceToString().contains("wrong password"))
        for (index in listOf(0, 8, 9, 25, 37, original.lastIndex)) {
            val changed = original.copyOf()
            changed[index] = (changed[index].toInt() xor 1).toByte()
            val failure = assertFailsWith<IllegalArgumentException> { LiveTvBackupFile.decrypt(changed, password) }
            assertEquals(wrong.message, failure.message)
            assertNull(failure.cause)
        }
        for (bad in listOf(byteArrayOf(), original.copyOf(original.size - 1), original + 0.toByte())) {
            assertFailsWith<IllegalArgumentException> { LiveTvBackupFile.decrypt(bad, password) }
        }
    }

    @Test fun rejectsWeakPasswordsAndOversizeDataAndBoundsUnknownLengthInput() {
        for (invalid in listOf("1234567", "         ", "password\uD800")) {
            assertFailsWith<IllegalArgumentException> { LiveTvBackupFile.encrypt(payload, invalid.toCharArray()) }
        }
        assertFailsWith<IllegalArgumentException> { LiveTvBackupFile.encrypt(ByteArray(0), password) }
        assertFailsWith<IllegalArgumentException> {
            LiveTvBackupFile.encrypt(ByteArray(MAX_LIVE_TV_BACKUP_BYTES + 1), password)
        }
        val endless = object : InputStream() {
            var total = 0
            override fun read(): Int = error("Expected bulk read")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                total += len
                check(total <= MAX_LIVE_TV_BACKUP_BYTES + 54)
                return len
            }
        }
        assertFailsWith<IllegalArgumentException> { LiveTvBackupFile.read(endless) }
        assertEquals(MAX_LIVE_TV_BACKUP_BYTES + 54, endless.total)
    }
}
