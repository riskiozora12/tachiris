package tachiyomi.domain.history.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.history.service.HistoryTombstones

@Inject
class RemoveHistory(
    private val repository: HistoryRepository,
    // SY -->
    private val historyTombstones: HistoryTombstones,
    // SY <--
) {

    suspend fun awaitAll(): Boolean {
        return repository.deleteAllHistory(/* SY --> */ historyTombstones.removalTimeMsToQueueOrNull() /* SY <-- */)
    }

    suspend fun await(history: HistoryWithRelations) {
        repository.resetHistory(history.id, /* SY --> */ historyTombstones.removalTimeMsToQueueOrNull() /* SY <-- */)
    }

    suspend fun await(mangaId: Long) {
        repository.resetHistoryByMangaId(mangaId, /* SY --> */ historyTombstones.removalTimeMsToQueueOrNull() /* SY <-- */)
    }

    // SY --> P11-402: migration moved these chapters' history to the target entry;
    // delete the source rows (with sync tombstones) so duration is not counted twice.
    suspend fun awaitChapterIds(chapterIds: Collection<Long>) {
        repository.deleteHistoryByChapterIds(chapterIds, historyTombstones.removalTimeMsToQueueOrNull())
    }
    // SY <--

    // SY -->
    suspend fun awaitById(historyId: Long) {
        repository.resetHistory(historyId, removedAtMs = null)
    }
    // SY <--
}
