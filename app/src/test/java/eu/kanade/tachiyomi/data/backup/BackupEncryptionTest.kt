package eu.kanade.tachiyomi.data.backup

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * SY-specific file
 */
class BackupEncryptionTest {

    private val plain = "backup-bytes".repeat(1000).toByteArray()

    private fun encrypt(password: String): ByteArray {
        val out = ByteArrayOutputStream()
        BackupEncryption.encrypt(ByteArrayInputStream(plain), out, password.toCharArray())
        return out.toByteArray()
    }

    private fun decrypt(bytes: ByteArray, password: String): ByteArray {
        val out = ByteArrayOutputStream()
        BackupEncryption.decrypt(ByteArrayInputStream(bytes), out, password.toCharArray())
        return out.toByteArray()
    }

    @Test
    fun `round trip with the right password`() {
        val encrypted = encrypt("correct horse battery")
        encrypted shouldNotBe plain
        BackupEncryption.isEncrypted(ByteArrayInputStream(encrypted)) shouldBe true
        decrypt(encrypted, "correct horse battery") shouldBe plain
    }

    @Test
    fun `wrong password fails honestly instead of returning garbage`() {
        val encrypted = encrypt("correct horse battery")
        shouldThrow<WrongBackupPasswordException> {
            decrypt(encrypted, "wrong password")
        }
    }

    @Test
    fun `tampered ciphertext fails instead of returning garbage`() {
        val encrypted = encrypt("correct horse battery")
        encrypted[encrypted.lastIndex] = (encrypted[encrypted.lastIndex] + 1).toByte()
        shouldThrow<WrongBackupPasswordException> {
            decrypt(encrypted, "correct horse battery")
        }
    }

    @Test
    fun `a plain backup is not mistaken for an encrypted one`() {
        BackupEncryption.isEncrypted(ByteArrayInputStream(plain)) shouldBe false
        BackupEncryption.isEncrypted(ByteArrayInputStream(ByteArray(0))) shouldBe false
        // Gzip magic, as in a normal .tachibk
        BackupEncryption.isEncrypted(ByteArrayInputStream(byteArrayOf(0x1f, 0x8b.toByte(), 8, 0))) shouldBe false
    }

    @Test
    fun `same password encrypts differently every time`() {
        encrypt("correct horse battery") shouldNotBe encrypt("correct horse battery")
    }
}
