package org.siloserver.silo.common.livetv

import java.io.InputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import okio.Buffer
import okio.source
import org.bouncycastle.crypto.PasswordConverter
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

/** Portable across installations. The caller owns and clears the password and plaintext arrays. */
object LiveTvBackupFile {
    const val MIN_PASSWORD_LENGTH = 8

    // v1 fixes all KDF parameters. A file cannot request more memory or work.
    // Authenticate the entire header (magic, version, salt, nonce) along with the payload.
    private val prefix = "SILORATV\u0001".encodeToByteArray()
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private val headerSize = prefix.size + SALT_BYTES + NONCE_BYTES
    private val overhead = headerSize + TAG_BITS / 8
    private val maxFileSize = MAX_LIVE_TV_BACKUP_BYTES + overhead
    private val random = SecureRandom()

    private fun invalid(): Nothing = throw IllegalArgumentException("Invalid Live TV backup or password")

    /** Bound even a stream with no reported length. The caller closes the input. */
    fun read(input: InputStream): ByteArray {
        val source = input.source()
        val buffer = Buffer()
        while (buffer.size <= maxFileSize) {
            val count = source.read(buffer, maxFileSize + 1L - buffer.size)
            if (count == -1L) return buffer.readByteArray().also(::validate)
            if (count == 0L) invalid()
        }
        invalid()
    }

    private fun validate(file: ByteArray) {
        if (file.size !in (overhead + 1)..maxFileSize || !prefix.indices.all { file[it] == prefix[it] }) invalid()
    }

    fun encrypt(payload: ByteArray, password: CharArray): ByteArray {
        if (payload.size !in 1..MAX_LIVE_TV_BACKUP_BYTES) invalid()
        val header = ByteArray(headerSize).also(random::nextBytes)
        prefix.copyInto(header)
        return header + crypt(Cipher.ENCRYPT_MODE, password, header, payload, 0)
    }

    fun decrypt(file: ByteArray, password: CharArray): ByteArray {
        validate(file)
        return crypt(Cipher.DECRYPT_MODE, password, file, file, headerSize)
    }

    private fun crypt(mode: Int, password: CharArray, header: ByteArray, data: ByteArray, offset: Int): ByteArray {
        if (password.size < MIN_PASSWORD_LENGTH || password.all(Char::isWhitespace)) invalid()
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(header.copyOfRange(prefix.size, prefix.size + SALT_BYTES))
            .withMemoryAsKB(19 * 1024)
            .withIterations(2)
            .withParallelism(1)
            .build()
        val key = ByteArray(32)
        val encoded = try {
            PasswordConverter.UTF8.convert(password)
        } catch (_: IllegalStateException) {
            // An input method can leave a partial UTF-16 surrogate pair.
            invalid()
        }
        try {
            Argon2BytesGenerator().apply { init(parameters) }.generateBytes(encoded, key)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val nonce = GCMParameterSpec(TAG_BITS, header, headerSize - NONCE_BYTES, NONCE_BYTES)
            cipher.init(mode, SecretKeySpec(key, "AES"), nonce)
            cipher.updateAAD(header, 0, headerSize)
            return cipher.doFinal(data, offset, data.size - offset)
        } catch (_: GeneralSecurityException) {
            invalid()
        } finally {
            encoded.fill(0)
            key.fill(0)
            parameters.clear()
        }
    }
}
