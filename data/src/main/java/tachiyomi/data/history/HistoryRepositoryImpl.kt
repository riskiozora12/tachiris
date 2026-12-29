package tachiyomi.data.history

import androidx.paging.PagingSource
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.QueryPagingSource
import tachiyomi.data.subscribeToList
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.model.PendingHistoryDeletion
import tachiyomi.domain.history.repository.HistoryRepository
import kotlin.time.Instant

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class HistoryRepositoryImpl(
    private val database: Database,
) : HistoryRepository {

    override fun getHistory(query: String): Flow<List<HistoryWithRelations>> {
        return database.historyViewQueries
            .history(query, HistoryMapper::mapHistoryWithRelations)
            .subscribeToList()
    }

    // Item 4/P1: LIMIT/OFFSET windows over the same result set the screen used to materialize in
    // full. The paging source listens to its own queries, so any history/table change invalidates
    // it and the visible pages reload — nothing is loaded ahead of the viewport.
    // SY --> P11-404
    override suspend fun getAllHistoryForExport(): List<HistoryWithRelations> {
        return database.historyViewQueries
            .historyForExport(HistoryMapper::mapHistoryWithRelations)
            .awaitAsList()
    }
    // SY <--

    override fun getPagedHistory(query: String, onlyUnread: Boolean): PagingSource<Long, HistoryWithRelations> {
        return QueryPagingSource(
            countQuery = { database.historyViewQueries.historyCount(query, if (onlyUnread) 1L else 0L) },
            queryProvider = { limit, offset ->
                database.historyViewQueries.historyPaged(query, if (onlyUnread) 1L else 0L, limit, offset, HistoryMapper::mapHistoryWithRelations)
            },
        )
    }

    override suspend fun getLastHistory(): HistoryWithRelations? {
        return database.historyViewQueries
            .getLatestHistory(HistoryMapper::mapHistoryWithRelations)
            .awaitAsOneOrNull()
    }

    override suspend fun getTotalReadDuration(): Long {
        return database.historyQueries
            .getReadDuration()
            .awaitAsOne()
    }

    override suspend fun getHistoryByMangaId(mangaId: Long): List<History> {
        return database.historyQueries
            .getHistoryByMangaId(mangaId, HistoryMapper::mapHistory)
            .awaitAsList()
    }

    override suspend fun getHistoryByMangaIds(mangaIds: List<Long>): Map<Long, List<History>> {
        return database.historyQueries
            .getHistoryByMangaIds(mangaIds) { mangaId, id, chapterId, readAt, readDuration ->
                mangaId to HistoryMapper.mapHistory(id, chapterId, readAt, readDuration)
            }
            .awaitAsList()
            .groupBy({ it.first }, { it.second })
    }

    override suspend fun resetHistory(
        historyId: Long,
        // SY -->
        removedAtMs: Long?,
        // SY <--
    ) {
        try {
            // SY -->
            database.transaction {
                removedAtMs?.let { database.historyQueries.queuePendingHistoryDeletionByHistoryId(it, historyId) }
                database.historyQueries.resetHistoryById(historyId)
            }
            // SY <--
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    override suspend fun resetHistoryByMangaId(
        mangaId: Long,
        // SY -->
        removedAtMs: Long?,
        // SY <--
    ) {
        try {
            // SY -->
            database.transaction {
                removedAtMs?.let { database.historyQueries.queuePendingHistoryDeletionByMangaId(it, mangaId) }
                database.historyQueries.resetHistoryByMangaId(mangaId)
            }
            // SY <--
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    override suspend fun deleteAllHistory(
        // SY -->
        removedAtMs: Long?,
        // SY <--
    ): Boolean {
        return try {
            // SY -->
            database.transaction {
                removedAtMs?.let { database.historyQueries.queueAllPendingHistoryDeletions(it) }
                database.historyQueries.removeAllHistory()
            }
            // SY <--
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
            false
        }
    }

    override suspend fun deleteResetHistory() {
        database.historyQueries.removeResettedHistory()
    }

    override suspend fun upsertHistory(historyUpdate: HistoryUpdate) {
        // SY -->
        partialUpdate(historyUpdate)
        // SY <--
    }

    // SY -->
    override suspend fun upsertAllHistory(historyUpdate: List<HistoryUpdate>) {
        partialUpdate(*historyUpdate.toTypedArray())
    }

    override suspend fun deleteHistory(chapterIds: Collection<Long>, actionTimeSeconds: Long?) {
        chapterIds.chunked(500).forEach {
            database.historyQueries.deleteHistoryByChapterIds(chapterIds = it, actionTimeSeconds = actionTimeSeconds)
        }
    }

    // SY --> P11-402
    override suspend fun deleteHistoryByChapterIds(chapterIds: Collection<Long>, removedAtMs: Long?) {
        if (chapterIds.isEmpty()) return
        database.transaction {
            removedAtMs?.let {
                database.historyQueries.queuePendingHistoryDeletionByChapterIds(
                    removedAtMs = it,
                    chapterIds = chapterIds,
                )
            }
            database.historyQueries.deleteHistoryByChapterIds(chapterIds = chapterIds, actionTimeSeconds = null)
        }
    }
    // SY <--

    // Item 4/P2: retention — tombstone + delete in one transaction, the same shape as
    // deleteAllHistory, restricted to rows older than the cutoff. read_at is stored in epoch millis.
    // The count is taken just before the transaction (the transaction body matches the codebase's
    // eager statement style; a concurrent change between count and delete would only skew the
    // reported number, never the deletion set).
    override suspend fun deleteOldHistory(cutoffMs: Long, removedAtMs: Long?): Long {
        return try {
            val removed = database.historyQueries.countOldHistory(Instant.fromEpochMilliseconds(cutoffMs)).awaitAsOne()
            database.transaction {
                removedAtMs?.let {
                    database.historyQueries.queuePendingHistoryDeletionsOlderThan(cutoffMs = Instant.fromEpochMilliseconds(cutoffMs), removedAtMs = it)
                }
                database.historyQueries.deleteOldHistory(Instant.fromEpochMilliseconds(cutoffMs))
            }
            removed
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            0
        }
    }

    override suspend fun countOldHistory(cutoffMs: Long): Long {
        return database.historyQueries.countOldHistory(Instant.fromEpochMilliseconds(cutoffMs)).awaitAsOne()
    }

    override suspend fun getPendingHistoryDeletions(): List<PendingHistoryDeletion> {
        return database.historyQueries
            .getPendingHistoryDeletions { id, sourceId, mangaUrl, chapterUrl, removedAtMs ->
                PendingHistoryDeletion(id, sourceId, mangaUrl, chapterUrl, removedAtMs)
            }
            .awaitAsList()
    }

    override suspend fun clearPendingHistoryDeletion(ids: Collection<Long>) {
        database.historyQueries.clearPendingHistoryDeletion(ids)
    }

    override suspend fun clearAllPendingHistoryDeletions() {
        database.historyQueries.clearAllPendingHistoryDeletions()
    }

    private suspend fun partialUpdate(vararg historyUpdates: HistoryUpdate) {
        try {
            database.transaction {
                historyUpdates.forEach { historyUpdate ->
                    database.historyQueries.upsert(
                        chapterId = historyUpdate.chapterId,
                        readAt = historyUpdate.readAt,
                        readDuration = historyUpdate.sessionReadDuration,
                    )
                    // SY -->
                    database.historyQueries.deletePendingHistoryDeletionByChapterId(historyUpdate.chapterId)
                    // SY <--
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }
    // SY <--
}
