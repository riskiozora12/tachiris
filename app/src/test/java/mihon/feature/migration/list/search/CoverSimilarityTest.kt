package mihon.feature.migration.list.search

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 *
 * Seam: the public cover hash/similarity/combined-score functions.
 * Expected outcomes come from the migration rule: a matching cover can
 * surface a candidate whose title is completely different, but cover
 * similarity alone must never auto-merge.
 */
class CoverSimilarityTest {

    // 16x16 image, left half dark, right half bright
    private fun halfDarkHalfBright(): IntArray = IntArray(16 * 16) { index ->
        if (index % 16 < 8) 0 else 255
    }

    private fun inverted(): IntArray = IntArray(16 * 16) { index ->
        if (index % 16 < 8) 255 else 0
    }

    @Test
    fun `identical covers are fully similar`() {
        val hash = CoverSimilarity.averageHash(halfDarkHalfBright(), 16, 16)
        CoverSimilarity.similarity(hash, hash) shouldBe 1.0
    }

    @Test
    fun `inverted cover is not similar`() {
        val a = CoverSimilarity.averageHash(halfDarkHalfBright(), 16, 16)
        val b = CoverSimilarity.averageHash(inverted(), 16, 16)
        (CoverSimilarity.similarity(a, b) < CoverSimilarity.SIMILARITY_THRESHOLD) shouldBe true
    }

    @Test
    fun `a matching cover surfaces a completely different title as doubtful, never auto`() {
        val titleScore = SmartMigrationMatcher.score(listOf("One Piece"), "Wan Pisu")
        (titleScore < SmartMigrationMatcher.DOUBTFUL_THRESHOLD) shouldBe true
        val combined = CoverSimilarity.combinedScore(titleScore, coverSimilarity = 1.0)
        (combined >= SmartMigrationMatcher.DOUBTFUL_THRESHOLD) shouldBe true
        (combined < SmartMigrationMatcher.AUTO_THRESHOLD) shouldBe true
        val decision = SmartMigrationMatcher.classify(listOf("Wan Pisu" to combined))
        (decision is SmartMigrationMatcher.Decision.Doubtful<*>) shouldBe true
    }

    @Test
    fun `a dissimilar cover does not lift a different title`() {
        val combined = CoverSimilarity.combinedScore(titleScore = 0.1, coverSimilarity = 0.5)
        combined shouldBe 0.1
    }

    @Test
    fun `cover never lowers a strong title score`() {
        CoverSimilarity.combinedScore(titleScore = 1.0, coverSimilarity = 0.0) shouldBe 1.0
    }
}
