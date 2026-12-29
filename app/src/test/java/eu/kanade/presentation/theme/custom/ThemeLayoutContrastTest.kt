package eu.kanade.presentation.theme.custom

import androidx.compose.ui.graphics.Color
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

    @Test
    fun `contrast ratio of black on white is 21`() {
        contrastRatio(Color.Black, Color.White) shouldBeGreaterThanOrEqualTo 20.9f
        contrastRatio(Color.White, Color.White) shouldBe 1f
    }

    @Test
    fun `low contrast colour is lifted to AA on a dark background`() {
        // A dim accent like the worst catalog entries (~2.7:1).
        val background = Color(0xFF1C0F0F)
        val dim = Color(0xFF6B4A2F)
        contrastRatio(dim, background) shouldBeGreaterThanOrEqualTo 1f
        val fixed = ensureContrast(dim, background)
        contrastRatio(fixed, background) shouldBeGreaterThanOrEqualTo 4.5f
    }

    @Test
    fun `low contrast colour is darkened to AA on a light background`() {
        val background = Color.White
        val pale = Color(0xFFB8D8E8)
        val fixed = ensureContrast(pale, background)
        contrastRatio(fixed, background) shouldBeGreaterThanOrEqualTo 4.5f
    }

    @Test
    fun `colour already passing is unchanged`() {
        ensureContrast(Color.White, Color.Black) shouldBe Color.White
        ensureContrast(Color.Black, Color.White) shouldBe Color.Black
    }
}
