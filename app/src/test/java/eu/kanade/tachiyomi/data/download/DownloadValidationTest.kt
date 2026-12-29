package eu.kanade.tachiyomi.data.download

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class DownloadValidationTest {

    private val pages = listOf(
        DownloadValidation.PageFile("001.jpg", 100),
        DownloadValidation.PageFile("002.jpg", 200),
    )
    private val manifest = DownloadValidation.parseManifest(DownloadValidation.encodeManifest(pages))!!

    @Test
    fun `manifest exact match is a finished download`() {
        DownloadValidation.validateAgainstManifest(pages, manifest) shouldBe true
    }

    @Test
    fun `partial chapter is not a finished download`() {
        DownloadValidation.validateAgainstManifest(pages.take(1), manifest) shouldBe false
    }

    @Test
    fun `truncated page size does not match the manifest`() {
        val truncated = listOf(pages[0], DownloadValidation.PageFile("002.jpg", 50))
        DownloadValidation.validateAgainstManifest(truncated, manifest) shouldBe false
    }

    @Test
    fun `extra page does not match the manifest`() {
        DownloadValidation.validateAgainstManifest(
            pages + DownloadValidation.PageFile("003.jpg", 1),
            manifest,
        ) shouldBe false
    }

    @Test
    fun `garbage manifest is rejected`() {
        DownloadValidation.parseManifest("hello") shouldBe null
        DownloadValidation.parseManifest("") shouldBe null
    }

    @Test
    fun `structural check rejects gaps empty and zero size`() {
        DownloadValidation.validateStructural(
            listOf(DownloadValidation.PageFile("001.jpg", 1), DownloadValidation.PageFile("003.jpg", 1)),
        ) shouldBe false
        DownloadValidation.validateStructural(emptyList()) shouldBe false
        DownloadValidation.validateStructural(
            listOf(DownloadValidation.PageFile("001.jpg", 0)),
        ) shouldBe false
    }

    @Test
    fun `structural check uses the expected page count when known`() {
        DownloadValidation.validateStructural(pages, expectedCount = 50) shouldBe false
        DownloadValidation.validateStructural(pages, expectedCount = 2) shouldBe true
    }

    @Test
    fun `truncated jpeg with a valid header is not complete`() {
        val head = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2)
        DownloadValidation.isCompleteImage(
            "001.jpg",
            head,
            byteArrayOf(3, 0xFF.toByte(), 0xD9.toByte()),
            7,
        ) shouldBe true
        DownloadValidation.isCompleteImage("001.jpg", head, byteArrayOf(3, 4, 5), 7) shouldBe false
    }

    @Test
    fun `resume only for the same representation`() {
        val original = DownloadValidation.resumeIdentity("https://example.com/1.jpg")
        val dataSaver = DownloadValidation.resumeIdentity("https://wsrv.nl/?url=example.com/1.jpg&q=50")
        DownloadValidation.shouldResume(original, original, 10) shouldBe true
        // Original prefix + data-saver suffix must never be spliced.
        DownloadValidation.shouldResume(original, dataSaver, 10) shouldBe false
        DownloadValidation.shouldResume(null, original, 10) shouldBe false
        DownloadValidation.shouldResume(original, original, 0) shouldBe false
    }

    @Test
    fun `stale pages are the reordered replaced and removed ones`() {
        val stored = DownloadValidation.parsePageIdentities(
            DownloadValidation.encodePageIdentities(listOf("a", "b", "c")),
        )
        DownloadValidation.stalePageNumbers(stored, listOf("a", "c", "b")) shouldBe setOf(2, 3)
        DownloadValidation.stalePageNumbers(stored, listOf("a", "b")) shouldBe setOf(3)
        DownloadValidation.stalePageNumbers(stored, listOf("a", "b", "c")) shouldBe emptySet()
    }
}
