package eu.kanade.tachiyomi.data.maintenance

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.maintenance.MaintenancePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.download.DownloadProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.history.service.HistoryTombstones
import tachiyomi.domain.manga.model.StaleMangaCandidate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

/**
 * Item 4: one database maintenance pass — retention rules (P2) + pragma tuning + optional VACUUM
 * (P4). Pure data work: no UI, no WorkManager knowledge, so the worker stays thin and the
 * verification script can mirror this exact order.
 *
 * Deleting data is the most dangerous part of Item 4. Every rule below deletes ONLY what its SQL
 * guards allow (see the query comments in manga.sq / history.sq); the interesting properties:
 *  - R1 (library_removal): sync log rows only; a row the configured SyncYomi server has not yet
 *    consumed (removed_at >= lastPushedAt) is never deleted regardless of age.
 *  - R2 (history): read-history rows older than the window, with SyncYomi tombstones queued in
 *    the same transaction when history sync can deliver them. Per-chapter progress (read flags,
 *    last page read) is NOT history rows and is never touched.
 *  - R3 (non-library manga): the same semantics as the manual Settings → Advanced → Clear
 *    database, narrowed by age AND by every "user still needs this" guard (favorite, merge,
 *    track, history, read/started/bookmarked chapters, notes, any user_* customization).
 *    SyncYomi tombstones are recorded exactly like the manual flow does.
 * The run order matters: R2 first so history-freeing can unlock R3 in later runs — R3 never
 * deletes a manga that still has any history row at the moment it runs.
 */
@Inject
@SingleIn(AppScope::class)
class DatabaseMaintenance(
    private val driver: SqlDriver,
    private val database: Database,
    private val mangaRepository: MangaRepository,
    private val historyRepository: HistoryRepository,
    private val historyTombstones: HistoryTombstones,
    private val syncPreferences: SyncPreferences,
    private val maintenancePreferences: MaintenancePreferences,
    private val downloadProvider: DownloadProvider,
    private val sourceManager: SourceManager,
) {

    data class Result(
        val removalsTrimmed: Long,
        val historyTrimmed: Long,
        val mangaRemoved: Long,
        val sizeBeforeBytes: Long,
        val sizeAfterBytes: Long,
        val vacuumed: Boolean,
        val vacuumReclaimedBytes: Long,
    ) {
        val freedBytes: Long get() = (sizeBeforeBytes - sizeAfterBytes).coerceAtLeast(0)
    }

    /**
     * @param manual true for the settings-screen button: retention still respects every guard and
     *   switch, but VACUUM always runs (the user asked for it). Periodic runs only vacuum when the
     *   reclaimable space clears the worth-it thresholds in [MaintenancePreferences].
     */
    suspend fun run(manual: Boolean): Result = withContext(Dispatchers.IO) {
        val sizeBefore = databaseBytes()

        // R1 — library_removal sync log
        val removalsTrimmed = if (maintenancePreferences.trimLibraryRemovals.get()) {
            val cutoffSeconds = epochSeconds() - MaintenancePreferences.LIBRARY_REMOVAL_HORIZON_DAYS.days.inWholeSeconds
            // Never synced (lastPushedAt = 0) means no removal has been consumed yet,
            // so nothing may be trimmed: removed_at < 0 is never true. Passing
            // Long.MAX_VALUE here dropped tombstones the server had never seen,
            // resurrecting removed manga on the next sync.
            val consumedBefore = syncPreferences.lastPushedAt.get()
            runCatching { mangaRepository.trimOldLibraryRemovals(cutoffSeconds, consumedBefore) }
                .onFailure { logcat(LogPriority.ERROR, it) { "Maintenance: library_removal trim failed" } }
                .getOrDefault(0L)
        } else {
            0L
        }

        // R2 — old reading history (tombstones queued by the repository when deliverable)
        // D26-702: a foreign backup's <=0 days must not wipe all history.
        val historyTrimmed = if (maintenancePreferences.trimHistory.get() && maintenancePreferences.trimHistoryDays.get() > 0) {
            val cutoffMs = epochMillis() - maintenancePreferences.trimHistoryDays.get().days.inWholeMilliseconds
            runCatching { historyRepository.deleteOldHistory(cutoffMs, historyTombstones.removalTimeMsToQueueOrNull()) }
                .onFailure { logcat(LogPriority.ERROR, it) { "Maintenance: history trim failed" } }
                .getOrDefault(0L)
        } else {
            0L
        }

        // R3 — stale, data-free non-library manga (rows + blobs + chapters via FK cascade)
        val mangaRemoved = if (maintenancePreferences.trimNonLibraryManga.get() && maintenancePreferences.trimNonLibraryMangaDays.get() > 0) {
            val cutoffSeconds = epochSeconds() - maintenancePreferences.trimNonLibraryMangaDays.get().days.inWholeSeconds
            val cutoffMs = epochMillis() - maintenancePreferences.trimNonLibraryMangaDays.get().days.inWholeMilliseconds
            runCatching {
                // The database does not know about downloaded chapters on
                // disk: a manga with a non-empty download folder is spared,
                // however stale its row is.
                val candidates = mangaRepository.getStaleNonLibraryMangaCandidates(cutoffSeconds, cutoffMs)
                val deletableIds = candidates.filterNot { candidate -> hasDownloads(candidate) }
                    .map { it.id }
                // P22-DB-04: tombstone first, delete second; reconcile after.
                val planned = mangaRepository.getRemovedMangaByIds(deletableIds)
                syncPreferences.rememberDeletedManga(planned)
                val removed = mangaRepository.deleteStaleNonLibraryManga(cutoffSeconds, cutoffMs, deletableIds)
                val removedKeys = removed.mapTo(mutableSetOf()) { it.key }
                syncPreferences.forgetRemovedManga(planned.filterNot { it.key in removedKeys })
                removed.size.toLong()
            }
                .onFailure { logcat(LogPriority.ERROR, it) { "Maintenance: non-library cleanup failed" } }
                .getOrDefault(0L)
        } else {
            0L
        }

        // P4 — pragma tuning that is safe by construction:
        //  - wal_checkpoint(TRUNCATE) bounds the -wal file (reclaims its pages to the filesystem);
        //  - PRAGMA optimize refreshes planner statistics (SQLite's own recommended routine);
        //  - VACUUM rewrites the file and returns free pages to the OS — gated below so a periodic
        //    run never rewrites a healthy database (flash wear + battery).
        checkpointTruncate()

        val autoVacuumAllowed = maintenancePreferences.autoVacuumEnabled.get()
        val reclaimable = reclaimableBytes()
        val worthIt = reclaimable >= MaintenancePreferences.VACUUM_MIN_RECLAIMABLE_BYTES &&
            reclaimable >= sizeBefore * MaintenancePreferences.VACUUM_MIN_RECLAIMABLE_RATIO
        val shouldVacuum = (manual || autoVacuumAllowed) && (manual || worthIt)

        var vacuumed = false
        var reclaimed = 0L
        if (shouldVacuum) {
            runCatching {
                driver.execute(null, "VACUUM", 0).await()
                checkpointTruncate()
                reclaimed = (sizeBefore - databaseBytes()).coerceAtLeast(0)
                vacuumed = true
            }.onFailure { logcat(LogPriority.ERROR, it) { "Maintenance: VACUUM failed" } }
        }

        runCatching { driver.execute(null, "PRAGMA optimize", 0).await() }
            .onFailure { logcat(LogPriority.ERROR, it) { "Maintenance: PRAGMA optimize failed" } }

        val sizeAfter = databaseBytes()

        Result(
            removalsTrimmed = removalsTrimmed,
            historyTrimmed = historyTrimmed,
            mangaRemoved = mangaRemoved,
            sizeBeforeBytes = sizeBefore,
            sizeAfterBytes = sizeAfter,
            vacuumed = vacuumed,
            vacuumReclaimedBytes = reclaimed,
        )
    }

    private suspend fun hasDownloads(candidate: StaleMangaCandidate): Boolean {
        val source = sourceManager.getOrStub(candidate.sourceId)
        val mangaDir = downloadProvider.findMangaDir(candidate.ogTitle, source, candidate.url)
            ?: return false
        // Fail closed: unreadable folder counts as having downloads.
        return mangaDir.listFiles()?.isNotEmpty() ?: true
    }

    /** Runs a periodic pass and records the report preferences. */
    suspend fun runPeriodic(): Result {
        val result = run(manual = false)
        record(result)
        return result
    }

    /** Runs a manual pass (settings button) and records the report preferences. */
    suspend fun runManual(): Result {
        val result = run(manual = true)
        record(result)
        return result
    }

    private fun record(result: Result) {
        with(maintenancePreferences) {
            lastRunAtMs.set(Clock.System.now().toEpochMilliseconds())
            lastSizeBeforeBytes.set(result.sizeBeforeBytes)
            lastSizeAfterBytes.set(result.sizeAfterBytes)
            lastVacuumed.set(result.vacuumed)
            lastHistoryTrimmed.set(result.historyTrimmed)
            lastMangaRemoved.set(result.mangaRemoved)
            lastRemovalsTrimmed.set(result.removalsTrimmed)
        }
    }

    /** Current database size in bytes: page_size × page_count — driver independent, WAL aside. */
    suspend fun databaseBytes(): Long = pragmaLong("PRAGMA page_size") * pragmaLong("PRAGMA page_count")

    /** Pages sitting in the free list: exactly what VACUUM would give back. */
    suspend fun reclaimableBytes(): Long = pragmaLong("PRAGMA freelist_count") * pragmaLong("PRAGMA page_size")

    private suspend fun pragmaLong(sql: String): Long {
        return runCatching {
            driver.executeQuery(null, sql, { cursor ->
                QueryResult.Value(if (cursor.next().value) cursor.getLong(0) ?: 0L else 0L)
            }, 0).await()
        }.getOrDefault(0L)
    }

    private suspend fun checkpointTruncate() {
        runCatching {
            driver.executeQuery(null, "PRAGMA wal_checkpoint(TRUNCATE)", { _ -> QueryResult.Value(Unit) }, 0).await()
        }.onFailure { logcat(LogPriority.ERROR, it) { "Maintenance: wal_checkpoint failed" } }
    }

    private fun epochSeconds(): Long = Clock.System.now().epochSeconds

    private fun epochMillis(): Long = Clock.System.now().toEpochMilliseconds()
}
