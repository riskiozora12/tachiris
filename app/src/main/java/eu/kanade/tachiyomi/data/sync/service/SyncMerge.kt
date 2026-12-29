package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking

/**
 * SY-specific file
 *
 * Merge helpers for the client-side sync merge (Google Drive / SyncYomi v1).
 * The merge used to keep one whole manga object by version and drop the
 * other side's history, tracking, categories and merged entries, then push
 * the result over the remote file: the losing device's reading progress was
 * gone for good. These helpers union the parts that can coexist instead.
 */

/** Local wins on a shared index URL, so a remote cannot swap a store's signing key. */
internal fun mergeExtensionStores(
    local: List<BackupExtensionStore>?,
    remote: List<BackupExtensionStore>?,
): List<BackupExtensionStore> {
    val byIndexUrl = LinkedHashMap<String, BackupExtensionStore>()
    remote.orEmpty().forEach { byIndexUrl[it.indexUrl] = it }
    local.orEmpty().forEach { byIndexUrl[it.indexUrl] = it }
    return byIndexUrl.values.toList()
}

internal fun mergeFeeds(
    local: List<BackupFeed>?,
    remote: List<BackupFeed>?,
): List<BackupFeed> =
    (local.orEmpty() + remote.orEmpty())
        .distinctBy { Triple(it.source, it.global, it.savedSearchName) }

/**
 * Folds [loser]'s coexisting parts into [winner] (mutated and returned).
 * [winnerCategories] and [loserCategories] are already remapped to the
 * merged category orders by the caller. Scalar user fields keep the
 * winner's value unless it is blank, since the winner is the newer version
 * and notes/custom-info edits now bump that version.
 */
internal fun mergeLoserIntoWinner(
    winner: BackupManga,
    loser: BackupManga,
    winnerCategories: List<Long>,
    loserCategories: List<Long>,
): BackupManga {
    winner.categories = (winnerCategories + loserCategories).distinct()
    winner.history = mergeHistory(winner.history, loser.history)
    winner.tracking = mergeTracking(winner.tracking, loser.tracking)
    winner.excludedScanlators = (winner.excludedScanlators + loser.excludedScanlators).distinct()
    winner.mergedEntries = (winner.mergedEntries + loser.mergedEntries)
        .distinctBy { it.mangaSourceId to it.mangaUrl }
    if (winner.mergeSettings == null) winner.mergeSettings = loser.mergeSettings
    if (winner.notes.isBlank()) winner.notes = loser.notes
    if (winner.customTitle.isNullOrBlank()) winner.customTitle = loser.customTitle
    if (winner.customAuthor.isNullOrBlank()) winner.customAuthor = loser.customAuthor
    if (winner.customArtist.isNullOrBlank()) winner.customArtist = loser.customArtist
    if (winner.customDescription.isNullOrBlank()) winner.customDescription = loser.customDescription
    if (winner.customGenre.isNullOrEmpty()) winner.customGenre = loser.customGenre
    if (winner.customThumbnailUrl.isNullOrBlank()) winner.customThumbnailUrl = loser.customThumbnailUrl
    if (winner.customStatus == 0) winner.customStatus = loser.customStatus
    winner.version = maxOf(winner.version, loser.version)
    winner.lastModifiedAt = maxOf(winner.lastModifiedAt, loser.lastModifiedAt)
    return winner
}

private fun mergeHistory(
    winner: List<BackupHistory>,
    loser: List<BackupHistory>,
): List<BackupHistory> {
    val byUrl = LinkedHashMap<String, BackupHistory>()
    (loser + winner).forEach { entry ->
        val existing = byUrl[entry.url]
        byUrl[entry.url] = if (existing == null) {
            entry
        } else {
            BackupHistory(
                url = entry.url,
                lastRead = maxOf(existing.lastRead, entry.lastRead),
                readDuration = maxOf(existing.readDuration, entry.readDuration),
            )
        }
    }
    return byUrl.values.toList()
}

private fun mergeTracking(
    winner: List<BackupTracking>,
    loser: List<BackupTracking>,
): List<BackupTracking> {
    val bySyncId = LinkedHashMap<Int, BackupTracking>()
    loser.forEach { bySyncId[it.syncId] = it }
    winner.forEach { entry ->
        val existing = bySyncId[entry.syncId]
        // Keep whichever side read further; the winner breaks ties.
        bySyncId[entry.syncId] = if (existing == null || entry.lastChapterRead >= existing.lastChapterRead) {
            entry
        } else {
            existing
        }
    }
    return bySyncId.values.toList()
}
