package exh.ui.batchadd

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.TimeUnit

/**
 * SY-specific file
 */

class BatchAddParseTest {

    @Test
    fun `visited list entries become gallery urls`() {
        BatchAddViewModel.parseGalleries(
            "1234567.abcdef1234: 7654321.0123abcdef:",
            "https://e-hentai.org/g/",
        ) shouldBe listOf(
            "https://e-hentai.org/g/1234567/abcdef1234",
            "https://e-hentai.org/g/7654321/0123abcdef",
        )
    }

    @Test
    fun `plain urls split by line`() {
        BatchAddViewModel.parseGalleries(
            "https://example.org/a\n\n https://example.org/b \n",
            "https://e-hentai.org/g/",
        ) shouldBe listOf("https://example.org/a", "https://example.org/b")
    }

    // F8-02: the old regex needed ~46s for this input (backtracking replica);
    // bounded quantifiers must finish effectively instantly.
    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    fun `long digit run without dot does not hang`() {
        val digits = "1".repeat(50_000)
        BatchAddViewModel.parseGalleries(digits, "https://e-hentai.org/g/") shouldBe listOf(digits)
    }
}
