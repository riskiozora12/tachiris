package mihon.feature.migration.list.search

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 *
 * Seam: the public matcher/batch functions. Expected outcomes are written
 * from the migration rules (never auto-merge a different title, ambiguous
 * matches go to the user, one failure must not stop the batch), not derived
 * from the scoring formula.
 */
class SmartMigrationMatcherTest {

    @Test
    fun `exact title ignoring case and punctuation is a certain match`() {
        SmartMigrationMatcher.score(listOf("Solo Leveling!"), "solo-leveling") shouldBe 1.0
    }

    @Test
    fun `alternative title from metadata matches exactly`() {
        val known = listOf("Na Honjaman Level-Up", "Solo Leveling")
        SmartMigrationMatcher.score(known, "Solo Leveling") shouldBe 1.0
    }

    @Test
    fun `season suffix difference is strong but not certain`() {
        val score = SmartMigrationMatcher.score(listOf("The Boxer Season 2"), "The Boxer")
        (score > SmartMigrationMatcher.AUTO_THRESHOLD) shouldBe true
        (score < 1.0) shouldBe true
    }

    @Test
    fun `different season is doubtful, never auto merged`() {
        val score = SmartMigrationMatcher.score(listOf("The Boxer Season 2"), "The Boxer Season 3")
        (score < SmartMigrationMatcher.AUTO_THRESHOLD) shouldBe true
        (
            SmartMigrationMatcher.classify(listOf("The Boxer Season 3" to score))
                is SmartMigrationMatcher.Decision.Doubtful<*>
            ) shouldBe true
    }

    @Test
    fun `different part and different bracket edition are not auto merged`() {
        (
            SmartMigrationMatcher.score(listOf("Title Part 1"), "Title Part 2")
                < SmartMigrationMatcher.AUTO_THRESHOLD
            ) shouldBe true
        (
            SmartMigrationMatcher.score(listOf("Title (Novel)"), "Title")
                < SmartMigrationMatcher.AUTO_THRESHOLD
            ) shouldBe true
        (
            SmartMigrationMatcher.score(listOf("Title (Novel)"), "Title (Manhwa)")
                < SmartMigrationMatcher.AUTO_THRESHOLD
            ) shouldBe true
    }

    @Test
    fun `same season on both sides stays strong`() {
        (SmartMigrationMatcher.score(listOf("The Boxer Season 2"), "The Boxer Season 2")) shouldBe 1.0
        (
            SmartMigrationMatcher.score(listOf("The Boxer Musim 2"), "The Boxer Season 2")
                >= SmartMigrationMatcher.AUTO_THRESHOLD
            ) shouldBe true
    }

    @Test
    fun `completely different title never reaches the doubtful threshold`() {
        val score = SmartMigrationMatcher.score(listOf("One Piece"), "Naruto")
        (score < SmartMigrationMatcher.DOUBTFUL_THRESHOLD) shouldBe true
        (
            SmartMigrationMatcher.classify(listOf("Naruto" to score))
                is SmartMigrationMatcher.Decision.NotFound
            ) shouldBe true
    }

    @Test
    fun `sequel containing the original title is doubtful, not auto`() {
        val score = SmartMigrationMatcher.score(listOf("Solo Leveling"), "Solo Leveling: Ragnarok")
        val decision = SmartMigrationMatcher.classify(listOf("Solo Leveling: Ragnarok" to score))
        (decision is SmartMigrationMatcher.Decision.Doubtful<*>) shouldBe true
    }

    @Test
    fun `two equally good candidates are doubtful, not auto`() {
        val decision = SmartMigrationMatcher.classify(
            listOf("first" to 1.0, "second" to 1.0),
        )
        (decision is SmartMigrationMatcher.Decision.Doubtful<*>) shouldBe true
    }

    @Test
    fun `empty candidate list is not found`() {
        (
            SmartMigrationMatcher.classify(emptyList<Pair<String, Double>>())
                is SmartMigrationMatcher.Decision.NotFound
            ) shouldBe true
    }

    @Test
    fun `clear best candidate is auto`() {
        val decision = SmartMigrationMatcher.classify(
            listOf("best" to 0.97, "other" to 0.60),
        )
        (decision is SmartMigrationMatcher.Decision.Auto<*>) shouldBe true
        (decision as SmartMigrationMatcher.Decision.Auto<*>).item shouldBe "best"
    }

    @Test
    fun `query variants go exact, alias, stripped, then truncated and core keywords`() {
        val queries = SmartMigrationMatcher.queryVariants(
            knownTitles = listOf("The Beginning After the End Season 2", "TBATE"),
            deep = true,
        )
        queries.first() shouldBe "The Beginning After the End Season 2"
        queries[1] shouldBe "TBATE"
        queries shouldBe queries.distinctBy { SmartMigrationMatcher.normalizeTitle(it) }
        // Stripped and truncated forms must be present for the fallback search.
        queries.any { it == "The Beginning After the End" } shouldBe true
        queries.any { it == "The Beginning After" } shouldBe true
    }

    @Test
    fun `non-deep variants do not truncate`() {
        val queries = SmartMigrationMatcher.queryVariants(
            knownTitles = listOf("The Beginning After the End Season 2"),
            deep = false,
        )
        queries shouldBe listOf(
            "The Beginning After the End Season 2",
            "The Beginning After the End",
        )
    }

    @Test
    fun `batch continues after a failure in the middle`() = runTest {
        val attempted = mutableListOf<Int>()
        val outcomes = runMigrationBatch(listOf(1, 2, 3)) { item ->
            attempted += item
            if (item == 2) error("boom")
            true
        }
        attempted shouldBe listOf(1, 2, 3)
        outcomes.map { it.success } shouldBe listOf(true, false, true)
    }

    @Test
    fun `batch reports progress for every item including failures`() = runTest {
        val progress = mutableListOf<Pair<Int, Int>>()
        runMigrationBatch(listOf("a", "b"), onProgress = { done, total -> progress += done to total }) {
            it == "a"
        }
        progress shouldBe listOf(1 to 2, 2 to 2)
    }
}
