package tachiyomi.domain.history.repository

import androidx.paging.PagingSource
import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.model.PendingHistoryDeletion

interface HistoryRepository {

    fun getHistory(query: String): Flow<List<HistoryWithRelations>>

    // SY --> P11-404: every read chapter for the CSV export, not the latest per manga.
    suspend fun getAllHistoryForExport(): List<HistoryWithRelations>
    // SY <--

    /** Item 4/P1: windows over the same result set as [getHistory]; the screen loads page by page. */
    fun getPagedHistory(query: String, onlyUnread: Boolean = false): PagingSource<Long, HistoryWithRelations>

    suspend fun getLastHistory(): HistoryWithRelations?

    suspend fun getTotalReadDuration(): Long

    suspend fun getHistoryByMangaId(mangaId: Long): List<History>

    suspend fun getHistoryByMangaIds(mangaIds: List<Long>): Map<Long, List<History>>

    suspend fun resetHistory(
        historyId: Long,
        // SY -->
        removedAtMs: Long?,
        // SY <--
    )

    suspend fun resetHistoryByMangaId(
        mangaId: Long,
        // SY -->
        removedAtMs: Long?,
        // SY <--
    )

    suspend fun deleteAllHistory(
        // SY -->
        removedAtMs: Long?,
        // SY <--
    ): Boolean

    suspend fun deleteResetHistory()

    suspend fun upsertHistory(historyUpdate: HistoryUpdate)

    // SY -->
    suspend fun upsertAllHistory(historyUpdate: List<HistoryUpdate>)

    suspend fun getPendingHistoryDeletions(): List<PendingHistoryDeletion>

    suspend fun clearPendingHistoryDeletion(ids: Collection<Long>)

    suspend fun clearAllPendingHistoryDeletions()

    suspend fun deleteHistory(chapterIds: Collection<Long>, actionTimeSeconds: Long?)

    // SY --> P11-402: delete these chapters' history rows and queue sync tombstones for
    // them in the same transaction (migration moving history to the target entry).
    suspend fun deleteHistoryByChapterIds(chapterIds: Collection<Long>, removedAtMs: Long?)
    // SY <--

    /**
     * Item 4/P2: retention — deletes read-history rows older than [cutoffMs] (epoch millis).
     * Queues SyncYomi tombstones for the removed rows in the same transaction when [removedAtMs]
     * is non-null, mirroring [deleteAllHistory]. Returns the number of rows deleted.
     */
    suspend fun deleteOldHistory(cutoffMs: Long, removedAtMs: Long?): Long

    /** Item 4/P2: how many history rows [deleteOldHistory] would remove at [cutoffMs]. */
    suspend fun countOldHistory(cutoffMs: Long): Long
    // SY <--
}
