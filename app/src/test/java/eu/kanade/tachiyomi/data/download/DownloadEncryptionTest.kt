package eu.kanade.tachiyomi.data.download

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class DownloadEncryptionTest {

    @Test
    fun `protection off downloads plain regardless of password`() {
        downloadEncryptionDecision(protectDownloads = false, passwordSet = false) shouldBe
            DownloadEncryption.PLAIN
        downloadEncryptionDecision(protectDownloads = false, passwordSet = true) shouldBe
            DownloadEncryption.PLAIN
    }

    @Test
    fun `protection on with a password encrypts`() {
        downloadEncryptionDecision(protectDownloads = true, passwordSet = true) shouldBe
            DownloadEncryption.ENCRYPT
    }

    @Test
    fun `protection on without a password fails closed instead of plain`() {
        // P10-204: the preference can arrive by sync while the private
        // password does not; that used to archive a plain CBZ silently.
        downloadEncryptionDecision(protectDownloads = true, passwordSet = false) shouldBe
            DownloadEncryption.FAIL_CLOSED
    }
}
