package tachiyomi.domain.manga.model

/**
 * SY-specific file
 */
data class RemovedManga(
    val key: MangaTombstoneKey,
    val lastModifiedAtSeconds: Long,
)

/** A manga the retention rule may delete, before the download-folder check. */
data class StaleMangaCandidate(
    val id: Long,
    val sourceId: Long,
    val url: String,
    val ogTitle: String,
)
