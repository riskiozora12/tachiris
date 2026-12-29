package tachiyomi.presentation.core.components

import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 *
 * Seam: the pure section/rail math behind the letter rail. Sources and
 * Extensions are grouped (pinned/installed, then one alphabetical run per
 * language), so the alphabet repeats down the list; the rail must still
 * reach the bottom instead of jumping back to the first group.
 */
class FastScrollSectionsTest {

    /** Two alphabetical runs (two language groups), 26 titles each. */
    private fun groupedTitles(): List<String?> {
        val run = ('A'..'Z').map { "${it}title" }
        return listOf(null) + run + listOf(null) + run
    }

    @Test
    fun `grouped list - Z section points into the last group, not the first`() {
        val sections = fastScrollSectionsFor(groupedTitles())
        val z = sections.single { it.label == "Z" }
        // Second run starts at index 28; its Z is the last item (53).
        z.itemIndex shouldBeGreaterThan 40
    }

    @Test
    fun `grouped list - A section stays near the top`() {
        val sections = fastScrollSectionsFor(groupedTitles())
        val a = sections.single { it.label == "A" }
        a.itemIndex shouldBeLessThan 10
    }

    @Test
    fun `grouped list - sections are in A-Z order with rising indexes`() {
        val sections = fastScrollSectionsFor(groupedTitles())
        sections.map { it.label } shouldBe ('A'..'Z').map { it.toString() }
        sections.zipWithNext().all { (a, b) -> a.itemIndex < b.itemIndex } shouldBe true
    }

    @Test
    fun `single alphabetical run - sections point at the first title of each letter`() {
        val titles = listOf("Alpha", "Alpine", "Beta") + List(24) { "Mid$it" } + listOf("Zulu")
        val sections = fastScrollSectionsFor(titles, minItems = 4)
        sections.single { it.label == "A" }.itemIndex shouldBe 0
        sections.single { it.label == "B" }.itemIndex shouldBe 2
        sections.single { it.label == "Z" }.itemIndex shouldBe 27
    }

    @Test
    fun `too few items - no rail`() {
        fastScrollSectionsFor(listOf("Alpha", "Beta")) shouldBe emptyList()
    }

    @Test
    fun `dragging the rail to the very bottom targets the last item`() {
        val sections = fastScrollSectionsFor(groupedTitles())
        railTargetIndex(sections, y = 1000f, height = 1000, totalItems = 54) shouldBe 53
        railTargetIndex(sections, y = 5000f, height = 1000, totalItems = 54) shouldBe 53
    }

    @Test
    fun `dragging the rail to the very top targets the first item`() {
        val sections = fastScrollSectionsFor(groupedTitles())
        railTargetIndex(sections, y = 0f, height = 1000, totalItems = 54) shouldBe 0
        railTargetIndex(sections, y = -50f, height = 1000, totalItems = 54) shouldBe 0
    }

    @Test
    fun `rail drag target rises monotonically down the rail`() {
        val sections = fastScrollSectionsFor(groupedTitles())
        val targets = (0..20).map { step ->
            railTargetIndex(sections, y = step * 50f, height = 1000, totalItems = 54)
        }
        targets.zipWithNext().all { (a, b) -> a <= b } shouldBe true
    }

    @Test
    fun `rail target with no sections or empty list is safe`() {
        railTargetIndex(emptyList(), y = 500f, height = 1000, totalItems = 54) shouldBe 27
        railTargetIndex(emptyList(), y = 500f, height = 1000, totalItems = 0) shouldBe 0
        railTargetIndex(emptyList(), y = 500f, height = 0, totalItems = 54) shouldBe 0
    }
}
