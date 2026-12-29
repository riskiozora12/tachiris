package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class SearchGenerationTest {

    @Test
    fun `results from a superseded search are not current`() {
        val generation = SearchGeneration()
        val first = generation.next()
        val second = generation.next()
        generation.isCurrent(first) shouldBe false
        generation.isCurrent(second) shouldBe true
    }
}
