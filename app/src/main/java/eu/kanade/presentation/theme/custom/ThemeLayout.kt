package eu.kanade.presentation.theme.custom

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * SY-specific file
 *
 * Per-theme layout, not only colour. A downloaded theme's category picks a
 * layout family that changes how the library grid, settings groups,
 * source/extension rows and reader bars are arranged. [Default] reproduces
 * the exact pre-theme arrangement, so with no downloaded theme (or the
 * theme toggled off) the UI is unchanged.
 */
data class ThemeLayoutSpec(
    /** Library grid: gap between covers. */
    val libraryGridSpacing: Dp,
    /** Library grid: padding around the whole grid. */
    val libraryGridPadding: Dp,
    /** Library grid: adaptive column minimum width (when columns = auto). */
    val libraryAdaptiveMinWidth: Dp,
    /** Settings: horizontal inset of the whole preference list. */
    val settingsInset: Dp,
    /** Settings: gap between preference groups. */
    val settingsGroupGap: Dp,
    /** Sources/Extensions: vertical padding inside each row. */
    val browseRowVerticalPadding: Dp,
    /** Sources/Extensions: horizontal padding inside each row. */
    val browseRowHorizontalPadding: Dp,
    /** Reader: inset of the top/bottom bars from the screen edges (0 = full-width bars). */
    val readerBarInset: Dp,
    /** Reader: corner radius of the bars (floating pill when inset > 0). */
    val readerBarCorner: Dp,
) {
    companion object {
        /** Exactly the arrangement before downloadable themes existed. */
        val Default = ThemeLayoutSpec(
            libraryGridSpacing = 4.dp,
            libraryGridPadding = 8.dp,
            libraryAdaptiveMinWidth = 128.dp,
            settingsInset = 0.dp,
            settingsGroupGap = 12.dp,
            browseRowVerticalPadding = 8.dp,
            browseRowHorizontalPadding = 16.dp,
            readerBarInset = 0.dp,
            readerBarCorner = 0.dp,
        )

        /** Roomy and rounded: fewer, larger covers; floating reader pills. */
        val Soft = ThemeLayoutSpec(
            libraryGridSpacing = 10.dp,
            libraryGridPadding = 16.dp,
            libraryAdaptiveMinWidth = 144.dp,
            settingsInset = 16.dp,
            settingsGroupGap = 24.dp,
            browseRowVerticalPadding = 14.dp,
            browseRowHorizontalPadding = 20.dp,
            readerBarInset = 12.dp,
            readerBarCorner = 28.dp,
        )

        /** Dense and sharp: more covers per row, tight rows, flat reader bars. */
        val Compact = ThemeLayoutSpec(
            libraryGridSpacing = 2.dp,
            libraryGridPadding = 4.dp,
            libraryAdaptiveMinWidth = 112.dp,
            settingsInset = 0.dp,
            settingsGroupGap = 4.dp,
            browseRowVerticalPadding = 4.dp,
            browseRowHorizontalPadding = 12.dp,
            readerBarInset = 0.dp,
            readerBarCorner = 0.dp,
        )

        /** Editorial: generous margins, grouped settings, gently floating reader bars. */
        val Editorial = ThemeLayoutSpec(
            libraryGridSpacing = 8.dp,
            libraryGridPadding = 12.dp,
            libraryAdaptiveMinWidth = 136.dp,
            settingsInset = 12.dp,
            settingsGroupGap = 20.dp,
            browseRowVerticalPadding = 12.dp,
            browseRowHorizontalPadding = 24.dp,
            readerBarInset = 8.dp,
            readerBarCorner = 16.dp,
        )

        /** Vivid: balanced grid, inset settings, strongly floating reader pills. */
        val Vivid = ThemeLayoutSpec(
            libraryGridSpacing = 6.dp,
            libraryGridPadding = 12.dp,
            libraryAdaptiveMinWidth = 120.dp,
            settingsInset = 8.dp,
            settingsGroupGap = 16.dp,
            browseRowVerticalPadding = 10.dp,
            browseRowHorizontalPadding = 16.dp,
            readerBarInset = 16.dp,
            readerBarCorner = 24.dp,
        )

        fun forCategory(category: String): ThemeLayoutSpec = when (category) {
            "Sakura", "Aurora", "Galaxy" -> Soft
            "Kota", "Charcoal", "Gunung" -> Compact
            "Espresso", "Desert", "Bambu", "Hutan" -> Editorial
            "Tropis", "Ocean" -> Vivid
            else -> Default
        }
    }
}

val LocalThemeLayout = compositionLocalOf { ThemeLayoutSpec.Default }
