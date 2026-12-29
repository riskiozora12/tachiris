package eu.kanade.presentation.more.settings.screen

import eu.kanade.tachiyomi.core.security.SecurityPreferences.EncryptionType
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class EncryptionDowngradeTest {

    @Test
    fun `weaker encryption is a downgrade`() {
        isEncryptionDowngrade(EncryptionType.AES_256, EncryptionType.AES_128) shouldBe true
        isEncryptionDowngrade(EncryptionType.AES_256, EncryptionType.ZIP_STANDARD) shouldBe true
        isEncryptionDowngrade(EncryptionType.AES_128, EncryptionType.ZIP_STANDARD) shouldBe true
    }

    @Test
    fun `stronger or equal encryption is not a downgrade`() {
        isEncryptionDowngrade(EncryptionType.ZIP_STANDARD, EncryptionType.AES_256) shouldBe false
        isEncryptionDowngrade(EncryptionType.AES_128, EncryptionType.AES_256) shouldBe false
        isEncryptionDowngrade(EncryptionType.AES_256, EncryptionType.AES_256) shouldBe false
    }
}
