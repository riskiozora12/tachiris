package eu.kanade.presentation.theme.custom

import androidx.compose.ui.unit.dp
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class ThemeLayoutContrastTest {

    @Test
    fun `default layout reproduces the pre-theme arrangement`() {
        val spec = ThemeLayoutSpec.Default
        spec.libraryGridSpacing shouldBe 4.dp
        spec.libraryGridPadding shouldBe 8.dp
        spec.libraryAdaptiveMinWidth shouldBe 128.dp
        spec.settingsInset shouldBe 0.dp
        spec.settingsGroupGap shouldBe 12.dp
        spec.browseRowVerticalPadding shouldBe 8.dp
        spec.browseRowHorizontalPadding shouldBe 16.dp
        spec.readerBarInset shouldBe 0.dp
        spec.readerBarCorner shouldBe 0.dp
    }

    @Test
    fun `every catalog category gets a non-default layout family`() {
        val categories = listOf(
            "Aurora", "Tropis", "Gunung", "Sakura", "Galaxy", "Bambu",
            "Desert", "Charcoal", "Espresso", "Ocean", "Hutan", "Kota",
        )
        categories.forEach { category ->
            ThemeLayoutSpec.forCategory(category) shouldNotBe ThemeLayoutSpec.Default
        }
    }

    @Test
    fun `layout families differ from each other in arrangement`() {
        val families = listOf(
            ThemeLayoutSpec.Soft,
            ThemeLayoutSpec.Compact,
            ThemeLayoutSpec.Editorial,
            ThemeLayoutSpec.Vivid,
        )
        families.distinct().size shouldBe families.size
        // Soft floats the reader bars; Compact keeps them flat and dense.
        ThemeLayoutSpec.Soft.readerBarInset shouldBeGreaterThanOrEqualTo 12.dp
        ThemeLayoutSpec.Compact.readerBarInset shouldBe 0.dp
        ThemeLayoutSpec.Compact.libraryAdaptiveMinWidth shouldBe 112.dp
        ThemeLayoutSpec.Soft.libraryAdaptiveMinWidth shouldBe 144.dp
    }

    @Test
    fun `unknown category falls back to default`() {
        ThemeLayoutSpec.forCategory("") shouldBe ThemeLayoutSpec.Default
        ThemeLayoutSpec.forCategory("Nope") shouldBe ThemeLayoutSpec.Default
    }

}
