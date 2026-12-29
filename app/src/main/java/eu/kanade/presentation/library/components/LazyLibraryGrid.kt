package eu.kanade.presentation.library.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import eu.kanade.presentation.theme.custom.LocalThemeLayout
import tachiyomi.presentation.core.components.FastScrollLazyVerticalGrid
import tachiyomi.presentation.core.components.FastScrollSection
import tachiyomi.presentation.core.util.plus

@Composable
internal fun LazyLibraryGrid(
    modifier: Modifier = Modifier,
    columns: Int,
    contentPadding: PaddingValues,
    // SY -->
    sections: List<FastScrollSection> = emptyList(),
    sectionLabelAt: ((Int) -> String?)? = null,
    // SY <--
    content: LazyGridScope.() -> Unit,
) {
    // SY -->
    // Per-theme layout: cover size/spacing follow the theme family;
    // Default keeps 128.dp adaptive columns, 8.dp padding, 4.dp gaps.
    val layout = LocalThemeLayout.current
    // SY <--
    FastScrollLazyVerticalGrid(
        columns = if (columns == 0) {
            GridCells.Adaptive(/* SY --> */ layout.libraryAdaptiveMinWidth /* SY <-- */)
        } else {
            GridCells.Fixed(columns)
        },
        modifier = modifier,
        contentPadding = contentPadding + PaddingValues(/* SY --> */ layout.libraryGridPadding /* SY <-- */),
        verticalArrangement = Arrangement.spacedBy(
            /* SY --> */ layout.libraryGridSpacing /* SY <-- */,
        ),
        horizontalArrangement = Arrangement.spacedBy(
            /* SY --> */ layout.libraryGridSpacing /* SY <-- */,
        ),
        // SY -->
        sections = sections,
        sectionLabelAt = sectionLabelAt,
        // SY <--
        content = content,
    )
}

internal fun LazyGridScope.globalSearchItem(
    searchQuery: String?,
    onGlobalSearchClicked: () -> Unit,
) {
    if (!searchQuery.isNullOrEmpty()) {
        item(
            span = { GridItemSpan(maxLineSpan) },
            contentType = { "library_global_search_item" },
        ) {
            GlobalSearchItem(
                searchQuery = searchQuery,
                onClick = onGlobalSearchClicked,
            )
        }
    }
}
