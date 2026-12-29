package eu.kanade.tachiyomi.util.chapter

import tachiyomi.domain.chapter.model.Chapter

/**
 * Returns a copy of the list with duplicate chapters removed.
 * Unknown-number chapters (-1) are never duplicates of each other.
 */
fun List<Chapter>.removeDuplicates(currentChapter: Chapter): List<Chapter> {
    val seen = mutableSetOf<Double>()
    return filter { chapter ->
        if (chapter.chapterNumber < 0) {
            true
        } else if (seen.add(chapter.chapterNumber)) {
            true
        } else {
            // Keep the current chapter / same-scanlator copy over the first seen.
            chapter.id == currentChapter.id
        }
    }.let { kept ->
        // If the current chapter replaced an earlier duplicate, drop that earlier one.
        val current = kept.firstOrNull { it.id == currentChapter.id && it.chapterNumber >= 0 }
        if (current == null) {
            kept
        } else {
            kept.filter { it === current || it.chapterNumber != current.chapterNumber || it.chapterNumber < 0 }
        }
    }
}
