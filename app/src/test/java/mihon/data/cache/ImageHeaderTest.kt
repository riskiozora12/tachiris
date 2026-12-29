package mihon.data.cache

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class ImageHeaderTest {

    @Test
    fun `known image magics are accepted`() {
        isImageHeader(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()), null) shouldBe true
        isImageHeader("\u0089PNG\r\n".toByteArray(Charsets.ISO_8859_1), null) shouldBe true
        isImageHeader("GIF89a".toByteArray(), null) shouldBe true
        isImageHeader("RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(Charsets.ISO_8859_1), null) shouldBe true
        isImageHeader("\u0000\u0000\u0000\u0018ftypavif".toByteArray(Charsets.ISO_8859_1), null) shouldBe true
    }

    @Test
    fun `error pages are rejected even with an image content type`() {
        isImageHeader("<html>403</html>".toByteArray(), "text/html") shouldBe false
        isImageHeader("<html>403</html>".toByteArray(), "image/jpeg") shouldBe false
        isImageHeader("{\"error\":1}".toByteArray(), "image/png") shouldBe false
        isImageHeader(ByteArray(0), "image/png") shouldBe false
    }

    @Test
    fun `unknown magic needs an image content type`() {
        val unknown = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        isImageHeader(unknown, "image/x-future-format") shouldBe true
        isImageHeader(unknown, "application/octet-stream") shouldBe false
        isImageHeader(unknown, null) shouldBe false
    }
}
