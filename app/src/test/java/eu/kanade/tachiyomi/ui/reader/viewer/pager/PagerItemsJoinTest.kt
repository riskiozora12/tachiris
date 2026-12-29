package eu.kanade.tachiyomi.ui.reader.viewer.pager

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PagerItemsJoinTest {

    // RG-01: [TPrev, C0, C1, C2, TNext] used to produce a duplicate ghost
    // TPrev at the end because the trailing empty segment matched the
    // leading empty segment by equality.
    @Test
    fun `empty trailing segment does not duplicate the previous transition`() {
        val joined = joinDoublePageSegments(
            segments = listOf(emptyList(), listOf("C0", "C1", "C2"), emptyList()),
            transitions = listOf("TPrev", "TNext"),
        )

        joined shouldBe listOf(
            "TPrev" to null,
            "C0" to "C1",
            "C2" to null,
            "TNext" to null,
        )
    }

    @Test
    fun `single chapter without transitions pairs pages in order`() {
        val joined = joinDoublePageSegments(
            segments = listOf(listOf("C0", "C1", "C2", "C3")),
            transitions = emptyList<String>(),
        )

        joined shouldBe listOf("C0" to "C1", "C2" to "C3")
    }

    @Test
    fun `blank placeholder solos its neighbour instead of crashing`() {
        val joined = joinDoublePageSegments(
            segments = listOf(listOf("C0", null, "C1", "C2")),
            transitions = emptyList<String>(),
        )

        joined shouldBe listOf("C0" to null, "C1" to "C2")
    }

    @Test
    fun `leading blank does not crash or invent a page`() {
        val joined = joinDoublePageSegments(
            segments = listOf(listOf(null, "C0")),
            transitions = emptyList<String>(),
        )

        joined shouldBe listOf("C0" to null)
    }
}
