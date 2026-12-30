package eu.kanade.tachiyomi.data.sync

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkQuery
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import dev.zacsweers.metro.Inject
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.PeriodicScheduleGuard
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isOnline
import eu.kanade.tachiyomi.util.system.isPendingOrRunning
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.app.di.appGraph
import mihon.core.metro.metroGraph
import mihon.core.migration.Migrator
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.sync.repository.SyncRepository
import tachiyomi.domain.track.repository.TrackRepository
import java.util.concurrent.TimeUnit

/**
 * SY-specific file
 */
class SyncDataJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var mangaRepository: MangaRepository

    @Inject private lateinit var chapterRepository: ChapterRepository

    @Inject private lateinit var historyRepository: HistoryRepository

    @Inject private lateinit var categoryRepository: CategoryRepository

    @Inject private lateinit var syncRepository: SyncRepository

    @Inject private lateinit var syncPreferences: SyncPreferences

    @Inject private lateinit var json: Json

    @Inject private lateinit var protoBuf: ProtoBuf

    @Inject private lateinit var getCategories: GetCategories

    @Inject private lateinit var backupCreatorFactory: BackupCreator.Factory

    @Inject private lateinit var notifier: SyncNotifier

    @Inject private lateinit var mangaRestorerFactory: MangaRestorer.Factory

    @Inject private lateinit var sourceCategoryRepository: SourceCategoryRepository

    @Inject private lateinit var pendingTombstones: PendingTombstones

    @Inject private lateinit var chapterActions: SyncChapterActions

    // SY -->
    @Inject private lateinit var trackRepository: TrackRepository

    override suspend fun doWork(): Result {
        // Auto/manual unique names differ, so this lock is what actually
        // keeps two syncs from writing the same DB/prefs concurrently.
        if (!syncMutex.tryLock()) return Result.retry()
        try {
            return doWorkLocked()
        } finally {
            syncMutex.unlock()
        }
    }

    private suspend fun doWorkLocked(): Result {
        graph.inject(this)
        // SY <--

        // A periodic job scheduled before sync was turned off must not build
        // a full backup (and drop tombstones) just to fail at the end.
        if (!syncPreferences.isSyncEnabled()) {
            return Result.success()
        }

        val automatic = tags.contains(TAG_AUTO)
        if (automatic) {
            if (!context.isOnline()) {
                return if (runAttemptCount >= 5) Result.success() else Result.retry()
            }
            // SY -->
            // Queued/blocked manual sync counts, not only RUNNING.
            if (context.workManager.isPendingOrRunning(TAG_MANUAL)) {
                // SY <--
                return if (runAttemptCount >= 5) Result.success() else Result.retry()
            }
        }
        graph.inject(this)

        setForegroundSafely()

        return try {
            val outcome = SyncManager(context, mangaRepository, chapterRepository, historyRepository, categoryRepository, syncRepository, syncPreferences, json, protoBuf, getCategories, backupCreatorFactory, notifier, mangaRestorerFactory, sourceCategoryRepository, pendingTombstones, chapterActions, trackRepository).syncData(manual = !automatic)
            resultOf(outcome, automatic)
        } catch (e: OutOfMemoryError) {
            logcat(LogPriority.ERROR, e)
            notifier.showSyncError("Not enough memory to sync this library")
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            notifier.showSyncError(e.message)
            Result.success()
        } finally {
            context.cancelNotification(Notifications.ID_RESTORE_PROGRESS)
        }
    }

    private fun resultOf(outcome: SyncOutcome, automatic: Boolean): Result =
        if (shouldRetrySync(outcome, automatic, runAttemptCount)) Result.retry() else Result.success()

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_RESTORE_PROGRESS,
            notifier.showSyncProgress().build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    companion object {
        const val TAG_JOB = "SyncDataJob"
        private const val TAG_AUTO = "$TAG_JOB:auto"
        const val TAG_MANUAL = "$TAG_JOB:manual"

        // SY -->
        private val syncMutex = kotlinx.coroutines.sync.Mutex()

        // SY <--
        private const val BACKOFF_DELAY_MINUTES = 1L

        private fun <B : WorkRequest.Builder<B, *>> B.retryWhenConnected(batteryNotLow: Boolean = false): B =
            setConstraints(
                Constraints(
                    requiredNetworkType = NetworkType.CONNECTED,
                    requiresBatteryNotLow = batteryNotLow,
                ),
            )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_DELAY_MINUTES, TimeUnit.MINUTES)

        internal fun oneTimeRequest(manual: Boolean): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<SyncDataJob>()
                .let { if (manual) it else it.retryWhenConnected() }
                .addTag(TAG_JOB)
                .addTag(if (manual) TAG_MANUAL else TAG_AUTO)
                .build()

        suspend fun isRunning(context: Context): Boolean {
            return context.workManager.isRunning(TAG_JOB)
        }

        fun setupTask(context: Context, prefInterval: Int? = null, force: Boolean = false) {
            val syncPreferences = context.appGraph.syncPreferences
            val interval = prefInterval ?: syncPreferences.syncInterval.get()
            val lastSchedule = PeriodicScheduleGuard.signaturePref(context.appGraph.preferenceStore, TAG_AUTO)
            val signature = if (interval > 0) "${interval}m|10m|connected|batteryNotLow" else ""
            if (!PeriodicScheduleGuard.shouldEnqueue(lastSchedule, signature, force)) return

            if (interval > 0 && syncPreferences.isSyncEnabled()) {
                val request = PeriodicWorkRequestBuilder<SyncDataJob>(
                    interval.toLong(),
                    TimeUnit.MINUTES,
                    10,
                    TimeUnit.MINUTES,
                )
                    .retryWhenConnected(batteryNotLow = true)
                    .addTag(TAG_JOB)
                    .addTag(TAG_AUTO)
                    .build()

                context.workManager.enqueueUniquePeriodicWork(TAG_AUTO, ExistingPeriodicWorkPolicy.UPDATE, request)
            } else {
                context.workManager.cancelUniqueWork(TAG_AUTO)
            }
            PeriodicScheduleGuard.markEnqueued(lastSchedule, signature)
        }

        @Volatile private var lastTriggerAt = 0L

        fun startNow(context: Context, manual: Boolean = false) {
            // Trigger syncs (resume/chapter) cool down; manual always runs.
            val now = System.currentTimeMillis()
            if (!manual && now - lastTriggerAt < 5 * 60 * 1000L) return
            lastTriggerAt = now
            // Checking the running work queries WorkManager's database
            context.appGraph.appScope.launch {
                val wm = context.workManager
                // SY -->
                if (wm.isRunning(TAG_JOB) || wm.isPendingOrRunning(TAG_MANUAL)) {
                    // SY <--
                    // Already running either as a scheduled or manual job
                    return@launch
                }
                val tag = if (manual) TAG_MANUAL else TAG_AUTO
                wm.enqueueUniqueWork(tag, ExistingWorkPolicy.KEEP, oneTimeRequest(manual))
            }
        }

        suspend fun stop(context: Context) {
            val wm = context.workManager
            val workQuery = WorkQuery.Builder.fromTags(listOf(TAG_JOB, TAG_AUTO, TAG_MANUAL))
                .addStates(listOf(WorkInfo.State.RUNNING))
                .build()
            wm.getWorkInfosFlow(workQuery).first()
                // Should only return one work but just in case
                .forEach {
                    wm.cancelWorkById(it.id)

                    // Re-enqueue cancelled scheduled work
                    if (it.tags.contains(TAG_AUTO)) {
                        setupTask(context, force = true)
                    }
                }
        }
    }
}
