package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.SourceCategory

/**
 * SY-specific file
 *
 * Keeps only manga (and their chapters) modified at or after the last successful upload, which is all a
 * SyncYomi protocol v2 server needs. `lastModifiedAt` is in epoch seconds, set by the database triggers.
 *
 * A manga kept only because of a chapter change is sent with just its changed chapters; the server treats a
 * manga without chapters as "nothing to say about chapters", never "no chapters".
 *
 * Mutates the kept [BackupManga] instances (the backup models are plain classes); callers pass a freshly
 * built backup that is only used for the upload.
 */
// SY --> P11-101: what makes a non-library entry a "read entry" worth syncing.
internal fun BackupManga.hasReadProgress(): Boolean =
    history.isNotEmpty() || chapters.any { it.read || it.lastPageRead != 0L }
// SY <--

internal fun changedSince(mangas: List<BackupManga>, since: Long): List<BackupManga> =
    mangas
        .filter { it.lastModifiedAt >= since || it.chapters.any { chapter -> chapter.lastModifiedAt >= since } }
        .onEach { manga -> manga.chapters = manga.chapters.filter { it.lastModifiedAt >= since } }

/** [BackupCategory] has identity equality, and local ids and timestamps differ between devices. */
internal fun categoriesDiffer(local: List<BackupCategory>, remote: List<BackupCategory>): Boolean =
    local.map { it.syncIdentity() }.toSet() != remote.map { it.syncIdentity() }.toSet()

private fun BackupCategory.syncIdentity() = listOf(uid, name, order, flags, version)

/** [BackupSourceCategory] has identity equality, and local ids and timestamps differ between devices. */
internal fun sourceCategoriesDiffer(local: List<BackupSourceCategory>, remote: List<BackupSourceCategory>): Boolean =
    local.map { it.syncIdentity() }.toSet() != remote.map { it.syncIdentity() }.toSet()

private fun BackupSourceCategory.syncIdentity() = listOf(uid, name, order, version)

/** A SyncYomi v2 answer omits the source categories unless another device changed them, so an empty list deletes nothing. */
internal fun sourceCategoriesDeletedRemotely(
    local: List<SourceCategory>,
    listed: List<BackupSourceCategory>,
): List<SourceCategory> {
    if (listed.isEmpty()) return emptyList()
    val listedUids = listed.map { it.uid }.toSet()
    val listedNames = listed.map { it.name }.toSet()
    return local.filter { it.uid !in listedUids && it.name !in listedNames }
}

internal fun extensionStoresDiffer(local: List<BackupExtensionStore>, remote: List<BackupExtensionStore>): Boolean =
    local.map { it.syncIdentity() }.toSet() != remote.map { it.syncIdentity() }.toSet()

private fun BackupExtensionStore.syncIdentity() =
    listOf(indexUrl, name, badgeLabel, signingKey, contactWebsite, contactDiscord, isLegacy, extensionListUrl)

internal class LocalMangaState(
    val manga: Manga,
    val chapters: List<Chapter>,
    val categoryOrders: Set<Long>,
    val lastReadByChapterUrl: Map<String, Long>,
    // SY -->
    /** trackerId to (lastChapterRead, status, score) of the local tracks. */
    val tracking: Map<Long, Triple<Double, Long, Double>> = emptyMap(),
    // SY <--
)

internal fun needsRestore(local: LocalMangaState, remote: BackupManga): Boolean =
    local.manga.favorite != remote.favorite ||
        local.manga.version != remote.version ||
        chaptersDiffer(local.chapters, remote.chapters) ||
        local.categoryOrders != remote.categories.toSet() ||
        remote.history.any { it.lastRead > (local.lastReadByChapterUrl[it.url] ?: 0L) } ||
        // SY -->
        // User-level edits: version bumps cover new edits, but equal-version
        // copies (concurrent edits, pre-trigger libraries) must not silently
        // keep stale notes/custom info/tracking forever.
        userFieldsDiffer(local.manga, remote) ||
        trackingDiffers(local.tracking, remote)
        // SY <--

// SY -->
private fun userFieldsDiffer(local: Manga, remote: BackupManga): Boolean {
    if (local.notes != remote.notes) return true
    if (local.viewerFlags != (remote.viewer_flags ?: remote.viewer).toLong()) return true
    if (local.chapterFlags != remote.chapterFlags.toLong()) return true
    // Custom info is only present when the sender syncs it; absent fields
    // say nothing, present-but-different fields do.
    if (remote.customTitle != null && local.userTitle != remote.customTitle) return true
    if (remote.customAuthor != null && local.userAuthor != remote.customAuthor) return true
    if (remote.customArtist != null && local.userArtist != remote.customArtist) return true
    if (remote.customDescription != null && local.userDescription != remote.customDescription) return true
    if (remote.customThumbnailUrl != null && local.userThumbnailUrl != remote.customThumbnailUrl) return true
    if (remote.customGenre != null && local.userGenre != remote.customGenre) return true
    if (remote.customStatus != 0 && local.userStatus != remote.customStatus.toLong()) return true
    return false
}

private fun trackingDiffers(
    local: Map<Long, Triple<Double, Long, Double>>,
    remote: BackupManga,
): Boolean = remote.tracking.any { track ->
    val localTrack = local[track.syncId.toLong()]
    localTrack == null ||
        localTrack.first != track.lastChapterRead.toDouble() ||
        localTrack.second != track.status.toLong() ||
        localTrack.third != track.score.toDouble()
}
// SY <--

private fun chaptersDiffer(local: List<Chapter>, remote: List<BackupChapter>): Boolean {
    val remoteVersionByUrl = remote.associate { it.url to it.version }
    return local.size != remoteVersionByUrl.size ||
        local.any { remoteVersionByUrl[it.url] != it.version }
}
