package tachiyomi.domain.updates.model

import tachiyomi.domain.manga.model.MangaCover
import kotlin.time.Instant

data class UpdatesWithRelations(
    val mangaId: Long,
    // SY -->
    val ogMangaTitle: String,
    val userTitle: String? = null,
    // SY <--
    val chapterId: Long,
    val chapterName: String,
    val scanlator: String?,
    val chapterUrl: String,
    val read: Boolean,
    val bookmark: Boolean,
    val lastPageRead: Int,
    val sourceId: Long,
    val dateFetch: Instant,
    val coverData: MangaCover,
    // SY -->
    // The manga the chapter itself belongs to. For a merged entry the row
    // above names the merged parent, but downloads live under the
    // constituent, so download state and actions must use these.
    val chapterMangaId: Long = mangaId,
    val chapterSourceId: Long = sourceId,
    val chapterOgMangaTitle: String = ogMangaTitle,
    // SY <--
) {
    // SY -->
    val mangaTitle: String = userTitle ?: ogMangaTitle
    // SY <--
}
