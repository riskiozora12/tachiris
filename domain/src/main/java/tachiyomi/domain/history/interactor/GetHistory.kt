package tachiyomi.domain.history.interactor

import androidx.paging.PagingSource
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.repository.HistoryRepository

@Inject
class GetHistory(
    private val repository: HistoryRepository,
) {

    suspend fun await(mangaId: Long): List<History> {
        return repository.getHistoryByMangaId(mangaId)
    }

    // SY --> P11-404: one row per read chapter, for the CSV export.
    suspend fun awaitAllForExport(): List<HistoryWithRelations> {
        return repository.getAllHistoryForExport()
    }
    // SY <--

    fun subscribe(query: String): Flow<List<HistoryWithRelations>> {
        return repository.getHistory(query)
    }

    // Item 4/P1: the History screen consumes this instead of materializing the whole table.
    fun subscribePaged(query: String, onlyUnread: Boolean = false): PagingSource<Long, HistoryWithRelations> {
        return repository.getPagedHistory(query, onlyUnread)
    }
}
