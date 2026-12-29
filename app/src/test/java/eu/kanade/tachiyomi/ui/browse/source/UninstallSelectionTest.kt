package eu.kanade.tachiyomi.ui.browse.source

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class UninstallSelectionTest {

    @Test
    fun `only extensions whose every source is selected are uninstalled`() {
        val result = UninstallSelection.select(
            listOf("multi" to listOf(1L, 2L), "single" to listOf(3L)),
            sourceIdsOf = { it.second },
            selectedSourceIds = setOf(1L, 3L),
        )
        result.toUninstall.map { it.first } shouldBe listOf("single")
        result.skipped.map { it.first } shouldBe listOf("multi")
    }

    @Test
    fun `fully selected multi-source extension is uninstalled`() {
        val result = UninstallSelection.select(
            listOf("multi" to listOf(1L, 2L)),
            sourceIdsOf = { it.second },
            selectedSourceIds = setOf(1L, 2L),
        )
        result.toUninstall.map { it.first } shouldBe listOf("multi")
        result.skipped shouldBe emptyList()
    }
}
