package eu.kanade.tachiyomi.data.backup

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * SY-specific file
 *
 * Optional password encryption for a whole backup file. The plain backup
 * (gzip protobuf) is wrapped as:
 *
 *   magic "TACHIRUST-ENC" | version | iterations (int32 BE) |
 *   salt length | salt | iv length | iv | AES-256-GCM ciphertext+tag
 *
 * The key is PBKDF2-HmacSHA256 over the password with a random salt; the
 * GCM tag makes a wrong password or a tampered file fail loudly instead
 * of decoding into garbage. Plain backups keep working untouched: they
 * simply do not carry the magic.
 */
object BackupEncryption {

    private val MAGIC = "TACHIRUST-ENC".toByteArray(Charsets.US_ASCII)

    // Version 2 derives the key from the password's UTF-8 bytes with our
    // own PBKDF2: PBEKeySpec's char-to-byte conversion differs between
    // providers, so a non-ASCII password could fail on another device.
    // Version 1 files still decrypt through PBEKeySpec.
    private const val VERSION: Byte = 2
    private const val LEGACY_VERSION: Byte = 1
    private const val ITERATIONS = 210_000
    private const val MAX_ITERATIONS = 2_000_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128

    /** Header size before the ciphertext, for peeking at a stream. */
    val headerSize: Int = MAGIC.size + 1 + 4 + 1 + SALT_BYTES + 1 + IV_BYTES

    fun isEncrypted(input: InputStream): Boolean {
        val head = ByteArray(MAGIC.size + 1)
        var read = 0
        while (read < head.size) {
            val count = input.read(head, read, head.size - read)
            if (count < 0) break
            read += count
        }
        if (read < head.size) return false
        return head.copyOf(MAGIC.size).contentEquals(MAGIC) && head[MAGIC.size] in LEGACY_VERSION..VERSION
    }

    fun encrypt(input: InputStream, output: OutputStream, password: CharArray) {
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        output.write(MAGIC)
        output.write(VERSION.toInt())
        output.writeInt(ITERATIONS)
        output.write(salt.size)
        output.write(salt)
        output.write(iv.size)
        output.write(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, deriveKey(password, salt, ITERATIONS), GCMParameterSpec(TAG_BITS, iv))
        }
        // Manual chunking instead of CipherOutputStream/CipherInputStream:
        // some Android versions swallow the GCM tag failure in
        // CipherInputStream, which would turn a wrong password into a
        // silently truncated backup instead of an honest error.
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            cipher.update(buffer, 0, count)?.let(output::write)
        }
        output.write(cipher.doFinal())
        output.flush()
    }

    /**
     * Decrypts the whole stream. Throws [WrongBackupPasswordException]
     * when the password is wrong or the file was tampered with; nothing
     * is returned in that case, so a failed restore touches no data.
     */
    fun decrypt(input: InputStream, output: OutputStream, password: CharArray) {
        decryptingInputStream(input, password).use { decrypted ->
            try {
                decrypted.copyTo(output)
            } catch (e: IOException) {
                throw wrongPasswordOr(e)
            }
        }
    }

    /**
     * A stream over the decrypted backup. The GCM tag is only verified
     * once the stream is read to its end, so callers must drain it (or
     * read it fully, as the backup decoder does) before trusting any of
     * the content, and map failures with [wrongPasswordOr].
     */
    fun decryptingInputStream(input: InputStream, password: CharArray): InputStream {
        val header = ByteArray(MAGIC.size + 1 + 4)
        readFully(input, header)
        val version = header[MAGIC.size]
        if (!header.copyOf(MAGIC.size).contentEquals(MAGIC) || version !in LEGACY_VERSION..VERSION) {
            throw IOException("Not an encrypted backup file")
        }
        val iterations = header.readInt(MAGIC.size + 1)
        // The count comes from the file: unbounded, a tiny crafted backup
        // hangs the CPU in PBKDF2 (or crashes on a negative count).
        if (iterations !in 1..MAX_ITERATIONS) {
            throw IOException("Corrupt encrypted backup header")
        }
        val salt = ByteArray(readLength(input)).also { readFully(input, it) }
        val iv = ByteArray(readLength(input)).also { readFully(input, it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, deriveKey(password, salt, iterations, version), GCMParameterSpec(TAG_BITS, iv))
        }
        return object : InputStream() {
            private var plain = ByteArray(0)
            private var plainOffset = 0
            private var finished = false

            override fun read(): Int {
                val single = ByteArray(1)
                val count = read(single, 0, 1)
                return if (count < 0) -1 else single[0].toInt() and 0xff
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                while (plainOffset >= plain.size) {
                    if (finished) return -1
                    fill()
                }
                val count = minOf(length, plain.size - plainOffset)
                plain.copyInto(buffer, offset, plainOffset, plainOffset + count)
                plainOffset += count
                return count
            }

            private fun fill() {
                val chunk = ByteArray(8192)
                val count = input.read(chunk)
                try {
                    plain = if (count < 0) {
                        finished = true
                        // Verifies the GCM tag: a wrong password or a
                        // tampered file throws here, before any of the
                        // content is trusted by the caller.
                        cipher.doFinal()
                    } else {
                        cipher.update(chunk, 0, count) ?: ByteArray(0)
                    }
                } catch (e: AEADBadTagException) {
                    throw WrongBackupPasswordException()
                }
                plainOffset = 0
            }

            override fun close() = input.close()
        }
    }

    /** Maps a GCM tag failure anywhere in [error]'s chain to a wrong-password error. */
    fun wrongPasswordOr(error: IOException): IOException {
        var cause: Throwable? = error
        while (cause != null) {
            if (cause is AEADBadTagException) {
                return WrongBackupPasswordException()
            }
            cause = cause.cause
        }
        return error
    }

    private fun deriveKey(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        version: Byte = VERSION,
    ): SecretKeySpec {
        if (version == LEGACY_VERSION) {
            val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
            try {
                val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
                return SecretKeySpec(key, "AES")
            } finally {
                spec.clearPassword()
            }
        }
        val passwordBytes = String(password).toByteArray(Charsets.UTF_8)
        try {
            return SecretKeySpec(pbkdf2HmacSha256(passwordBytes, salt, iterations, KEY_BITS / 8), "AES")
        } finally {
            passwordBytes.fill(0)
        }
    }

    /** PBKDF2-HmacSHA256 over raw bytes, so the result is provider-independent. */
    internal fun pbkdf2HmacSha256(
        password: ByteArray,
        salt: ByteArray,
        iterations: Int,
        keyBytes: Int,
    ): ByteArray {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password, "HmacSHA256"))
        val result = ByteArray(keyBytes)
        var offset = 0
        var block = 1
        while (offset < keyBytes) {
            mac.update(salt)
            mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            var u = mac.doFinal()
            val t = u.copyOf()
            repeat(iterations - 1) {
                u = mac.doFinal(u)
                for (i in t.indices) t[i] = (t[i].toInt() xor u[i].toInt()).toByte()
            }
            val take = minOf(t.size, keyBytes - offset)
            t.copyInto(result, offset, 0, take)
            offset += take
            block++
        }
        return result
    }

    private fun readLength(input: InputStream): Int {
        val length = input.read()
        if (length <= 0 || length > 64) throw IOException("Corrupt encrypted backup header")
        return length
    }

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var read = 0
        while (read < buffer.size) {
            val count = input.read(buffer, read, buffer.size - read)
            if (count < 0) throw IOException("Truncated encrypted backup file")
            read += count
        }
    }

    private fun OutputStream.writeInt(value: Int) {
        write(value ushr 24)
        write(value ushr 16)
        write(value ushr 8)
        write(value)
    }

    private fun ByteArray.readInt(offset: Int): Int {
        return (this[offset].toInt() and 0xff shl 24) or
            (this[offset + 1].toInt() and 0xff shl 16) or
            (this[offset + 2].toInt() and 0xff shl 8) or
            (this[offset + 3].toInt() and 0xff)
    }
}

/** The backup is password-encrypted and no password was given. */
class EncryptedBackupException(message: String) : IOException(message)

/** The password does not open this backup (or the file was tampered with). */
class WrongBackupPasswordException : IOException("Wrong backup password")

/**
 * Hands a backup password from the UI to the create/restore worker
 * through memory only. WorkManager input data is persisted in its
 * database, so the password itself never goes there: the worker gets a
 * one-time token, and if the process died in between the job fails
 * honestly instead of writing a plain backup or restoring without one.
 */
object BackupPasswordStore {
    private val passwords = ConcurrentHashMap<String, Pair<CharArray, Long>>()
    private const val TTL_MS = 10 * 60 * 1000L

    fun put(password: CharArray): String {
        purgeExpired()
        val token = UUID.randomUUID().toString()
        passwords[token] = password to System.currentTimeMillis()
        return token
    }

    fun take(token: String): CharArray? {
        purgeExpired()
        return passwords.remove(token)?.first
    }

    private fun purgeExpired() {
        val now = System.currentTimeMillis()
        passwords.entries.removeIf { (_, value) ->
            val expired = now - value.second > TTL_MS
            if (expired) value.first.fill('\u0000')
            expired
        }
    }
}
