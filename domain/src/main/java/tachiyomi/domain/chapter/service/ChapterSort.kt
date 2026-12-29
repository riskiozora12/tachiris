package tachiyomi.domain.chapter.service

import tachiyomi.core.common.util.lang.compareToWithCollator
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

fun getChapterSort(
    manga: Manga,
    sortDescending: Boolean = manga.sortDescending(),
): (
    Chapter,
    Chapter,
) -> Int {
    val primary: (Chapter, Chapter) -> Int = when (manga.sorting) {
        Manga.CHAPTER_SORTING_SOURCE -> when (sortDescending) {
            true -> { c1, c2 -> c1.sourceOrder.compareTo(c2.sourceOrder) }
            false -> { c1, c2 -> c2.sourceOrder.compareTo(c1.sourceOrder) }
        }
        Manga.CHAPTER_SORTING_NUMBER -> when (sortDescending) {
            true -> { c1, c2 -> c2.sortKey().compareTo(c1.sortKey()) }
            false -> { c1, c2 -> c1.sortKey().compareTo(c2.sortKey()) }
        }
        Manga.CHAPTER_SORTING_UPLOAD_DATE -> when (sortDescending) {
            true -> { c1, c2 -> compareValues(c2.dateUpload, c1.dateUpload) }
            false -> { c1, c2 -> compareValues(c1.dateUpload, c2.dateUpload) }
        }
        Manga.CHAPTER_SORTING_ALPHABET -> when (sortDescending) {
            true -> { c1, c2 -> c2.name.compareToWithCollator(c1.name) }
            false -> { c1, c2 -> c1.name.compareToWithCollator(c2.name) }
        }
        else -> throw NotImplementedError("Invalid chapter sorting method: ${manga.sorting}")
    }
    // Deterministic tie-breakers so equal chapters never shuffle between loads.
    return { c1, c2 ->
        primary(c1, c2).takeIf { it != 0 }
            ?: c1.sourceOrder.compareTo(c2.sourceOrder).takeIf { it != 0 }
            ?: compareValues(c1.dateUpload, c2.dateUpload).takeIf { it != 0 }
            ?: c1.id.compareTo(c2.id)
    }
}

/** Volume first (numbers restart per volume), then number; unknown (-1) sorts as newest. */
private fun Chapter.sortKey(): Double {
    val volumeValue = volume?.toDoubleOrNull() ?: 0.0
    val number = if (chapterNumber == -1.0) Double.MAX_VALUE / 2 else chapterNumber
    return volumeValue * 1_000_000.0 + number
}
