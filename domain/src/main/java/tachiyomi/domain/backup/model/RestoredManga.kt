package tachiyomi.domain.backup.model

import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.model.Track
import kotlin.time.Instant

data class RestoredManga(
    val manga: Manga,
    val chapters: List<Chapter>,
    val categoryIds: List<Long>,
    val history: List<RestoredHistory>,
    val tracks: List<Track>,
    val excludedScanlators: List<String>,
    // SY -->
    val mergedEntries: List<RestoredMergedEntry> = emptyList(),
    val mergeSettings: RestoredMergeSettings? = null,
    /** Whether [categoryIds] is every category of the entry, so that an empty list on a newer copy means it has none. */
    val replacesCategories: Boolean = false,
    // P11-102: same contract for the other per-manga lists. Only a sync answer that is known
    // to list them whole may set these; a file restore and a delta that leaves a part out may not,
    // because absence there does not mean the other device deleted anything.
    val replacesTracks: Boolean = false,
    val replacesExcludedScanlators: Boolean = false,
    val replacesMergedEntries: Boolean = false,
    // SY <--
)

data class RestoredHistory(
    val chapterUrl: String,
    val readAt: Instant?,
    val readDuration: Long,
)

// SY -->
data class RestoredMergedEntry(
    val mangaUrl: String,
    val mangaSourceId: Long,
    val fetchChapterUpdates: Boolean,
    val downloadChapters: Boolean,
    val chapterPriority: Int,
)

data class RestoredMergeSettings(
    val chapterSortMode: Int,
    val infoMangaUrl: String,
    val infoMangaSourceId: Long,
    val copyReadState: Boolean,
)
// SY <--
