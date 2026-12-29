package eu.kanade.presentation.track

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */

class TrackScoreSelectorTest {

    // 5-05: unrated (index 0) must start at 0, not the middle of the list.
    @Test
    fun `unrated score starts at index zero`() {
        val selections = listOf("-", "1", "2", "3", "4", "5")
        scoreSelectorItems(selections, "-") shouldBe (selections to 0)
        scoreSelectorItems(listOf("0", "1", "2"), "0").second shouldBe 0
    }

    @Test
    fun `rated score starts at its own index`() {
        val selections = (0..10).map(Int::toString)
        scoreSelectorItems(selections, "7") shouldBe (selections to 7)
    }

    @Test
    fun `score the list cannot represent is inserted so OK keeps it`() {
        val selections = listOf("0", "10", "20", "30", "40", "50", "60", "70", "80", "90", "100")
        val (items, startIndex) = scoreSelectorItems(selections, "85")
        items[startIndex] shouldBe "85"
        items shouldBe listOf("0", "10", "20", "30", "40", "50", "60", "70", "80", "85", "90", "100")
    }

    @Test
    fun `non-numeric unknown score starts at the front`() {
        val (items, startIndex) = scoreSelectorItems(listOf("-", "😦", "😐", "😊"), "0")
        items[startIndex] shouldBe "0"
        startIndex shouldBe 0
    }
}
