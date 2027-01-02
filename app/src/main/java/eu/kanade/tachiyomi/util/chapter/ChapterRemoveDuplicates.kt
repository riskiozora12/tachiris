package eu.kanade.tachiyomi.util.chapter

import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.core.common.util.system.RustWave5

/**
 * Returns a copy of the list with duplicate chapters removed.
 * Unknown-number chapters (-1) are never duplicates of each other.
 */
fun List<Chapter>.removeDuplicates(currentChapter: Chapter): List<Chapter> {
    // SY -->
    if (isNotEmpty()) {
        val encoded = joinToString(",") { "${it.id}:${it.chapterNumber}" }
        RustWave5.chapterDedupKeepIds(encoded, currentChapter.id)?.let { keptIds ->
            val kept = keptIds.split(",").mapNotNull { it.toLongOrNull() }.toSet()
            // Preserve order and duplicate-id entries exactly as kept.
            val counts = keptIds.split(",").groupingBy { it }.eachCount()
            val used = mutableMapOf<String, Int>()
            return filter { chapter ->
                val key = chapter.id.toString()
                val n = (used[key] ?: 0) + 1
                used[key] = n
                chapter.id in kept && n <= (counts[key] ?: 0)
            }
        }
    }
    // SY <--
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
