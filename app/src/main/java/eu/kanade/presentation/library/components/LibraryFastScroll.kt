package eu.kanade.presentation.library.components

import eu.kanade.tachiyomi.ui.library.LibraryItem
import tachiyomi.presentation.core.components.FastScrollSection
import tachiyomi.presentation.core.components.fastScrollLabel
import tachiyomi.presentation.core.components.fastScrollSections

/**
 * SY-specific file
 *
 * Letter fast-scroll sections for the library. [indexOffset] is the number of
 * non-manga items before the first manga (the global-search item), so section
 * indexes line up with the lazy list/grid item indexes.
 */

// Below this many titles the letter rail would cover more than it helps; the
// thumb-drag letter bubble still works through [libraryFastScrollLabelAt].
private const val MIN_ITEMS_FOR_LETTER_RAIL = 24

internal fun libraryFastScrollSections(
    items: List<LibraryItem>,
    indexOffset: Int,
): List<FastScrollSection> {
    if (items.size < MIN_ITEMS_FOR_LETTER_RAIL) return emptyList()
    return fastScrollSections(
        titles = items.map { it.libraryManga.manga.title },
        indexOffset = indexOffset,
    )
}

internal fun libraryFastScrollLabelAt(
    items: List<LibraryItem>,
    indexOffset: Int,
): (Int) -> String? = { index ->
    items.getOrNull(index - indexOffset)?.let { fastScrollLabel(it.libraryManga.manga.title) }
}
