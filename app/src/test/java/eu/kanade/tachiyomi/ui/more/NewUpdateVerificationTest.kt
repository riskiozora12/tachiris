package eu.kanade.tachiyomi.ui.more

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 *
 * H-NEW-003: the in-app update (including the silent Shizuku install) must
 * only ever install a newer build of the same package signed with the
 * installed app's own certificate.
 */
class NewUpdateVerificationTest {

    private fun acceptable(
        candidatePackage: String? = "eu.kanade.tachiyomi.sy.rust",
        candidateVersionCode: Long = 103,
        candidateSignatures: List<String> = listOf("aa11"),
        ownVersionCode: Long = 102,
        ownSignatures: List<String> = listOf("aa11"),
    ) = isAcceptableUpdate(
        candidatePackage = candidatePackage,
        candidateVersionCode = candidateVersionCode,
        candidateSignatures = candidateSignatures,
        ownPackage = "eu.kanade.tachiyomi.sy.rust",
        ownVersionCode = ownVersionCode,
        ownSignatures = ownSignatures,
    )

    @Test
    fun `newer build of same package and certificate is accepted`() {
        acceptable() shouldBe true
        acceptable(candidateSignatures = listOf("AA11")) shouldBe true
    }

    @Test
    fun `different package or certificate is rejected`() {
        acceptable(candidatePackage = "com.example.other") shouldBe false
        acceptable(candidatePackage = null) shouldBe false
        acceptable(candidateSignatures = listOf("bb22")) shouldBe false
        acceptable(candidateSignatures = emptyList()) shouldBe false
        acceptable(ownSignatures = emptyList()) shouldBe false
    }

    @Test
    fun `same or older version is rejected`() {
        acceptable(candidateVersionCode = 102) shouldBe false
        acceptable(candidateVersionCode = 101) shouldBe false
    }
}

// SY -->

/** U1/U4: bounded download copy with size/digest verification. */
class UpdateDownloadCopyTest {

    private fun tempFile() = java.io.File.createTempFile("update", ".apk")

    @Test
    fun `matching size and digest are accepted`() {
        val bytes = "fake-apk".toByteArray()
        val digest = "sha256:" + java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it) }
        val target = tempFile()
        copyBoundedWithDigest(bytes.inputStream(), target, bytes.size.toLong(), digest)
        target.readBytes() shouldBe bytes
        target.delete()
    }

    @Test
    fun `digest mismatch deletes the file and throws`() {
        val target = tempFile()
        val failed = runCatching {
            copyBoundedWithDigest(
                "fake-apk".toByteArray().inputStream(),
                target,
                0,
                "sha256:" + "0".repeat(64),
            )
        }.isFailure
        failed shouldBe true
        target.exists() shouldBe false
    }

    @Test
    fun `size mismatch and oversize stream are rejected`() {
        val target = tempFile()
        runCatching {
            copyBoundedWithDigest("abc".toByteArray().inputStream(), target, 99, null)
        }.isFailure shouldBe true
        runCatching {
            copyBoundedWithDigest(
                ByteArray(2048).inputStream(),
                target,
                0,
                null,
                maxBytes = 1024,
            )
        }.isFailure shouldBe true
        target.exists() shouldBe false
    }
}
// SY <--
