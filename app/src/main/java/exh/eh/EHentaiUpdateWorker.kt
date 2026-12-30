package exh.eh

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import com.elvishew.xlog.Logger
import com.elvishew.xlog.XLog
import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.tachiyomi.data.library.LibraryUpdateNotifier
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.source.online.all.EHentai
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.PeriodicScheduleGuard
import eu.kanade.tachiyomi.util.system.createFileInCacheDir
import eu.kanade.tachiyomi.util.system.isConnectedToWifi
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import exh.debug.DebugToggles
import exh.debug.isEnabled
import exh.eh.EHentaiUpdateWorkerConstants.UPDATES_PER_ITERATION
import exh.log.xLog
import exh.metadata.metadata.EHentaiSearchMetadata
import exh.metadata.metadata.raiseMetadata
import exh.metadata.metadata.syMetadata
import exh.metadata.metadata.toMemo
import exh.source.ExhPreferences
import exh.util.cancellable
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.Json
import mihon.app.di.AppGraph
import mihon.app.di.appGraph
import mihon.core.metro.metroGraph
import mihon.core.migration.Migrator
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_CHARGING
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_ONLY_ON_WIFI
import tachiyomi.domain.manga.interactor.GetExhFavoriteMangaWithMetadata
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.days

/**
 * SY-specific file
 */
class EHentaiUpdateWorker(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {
    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var exhPreferences: ExhPreferences

    @Inject private lateinit var libraryPreferences: LibraryPreferences

    @Inject private lateinit var sourceManager: SourceManager

    @Inject private lateinit var updateHelper: EHentaiUpdateHelper
    private val logger: Logger by lazy { xLog() }

    @Inject private lateinit var updateMangaFromRemote: UpdateMangaFromRemote

    @Inject private lateinit var syncChaptersWithSource: SyncChaptersWithSource

    @Inject private lateinit var getChaptersByMangaId: GetChaptersByMangaId

    @Inject private lateinit var mangaRepository: MangaRepository

    @Inject private lateinit var getExhFavoriteMangaWithMetadata: GetExhFavoriteMangaWithMetadata

    @Inject private lateinit var updateNotifier: EHentaiUpdateNotifier

    @Inject private lateinit var libraryUpdateNotifier: LibraryUpdateNotifier

    @Inject private lateinit var preferenceStore: PreferenceStore

    override suspend fun doWork(): Result {
        // P22 D22-5: never run against pre-migration data after an update.
        Migrator.await()
        graph.inject(this)

        return try {
            if (requiresWifiConnection(exhPreferences) && !context.isConnectedToWifi()) {
                Result.success() // retry again later
            } else {
                setForegroundSafely()
                startUpdating()
                logger.d("Update job completed!")
                Result.success()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.success() // retry again later
        } finally {
            updateNotifier.cancelProgressNotification()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        // WorkManager may ask for foreground info before doWork on the
        // expedited path; injecting here keeps the lateinit fields ready.
        graph.inject(this)
        return ForegroundInfo(
            Notifications.ID_EHENTAI_PROGRESS,
            updateNotifier.progressNotificationBuilder.build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    private suspend fun startUpdating() {
        logger.d("Update job started!")
        val startTime = System.currentTimeMillis()

        logger.d("Finding manga with metadata...")
        val metadataManga = getExhFavoriteMangaWithMetadata.await()

        logger.d("Filtering manga and raising metadata...")
        val curTime = System.currentTimeMillis()
        val allMeta = metadataManga.asFlow().cancellable().mapNotNull { manga ->
            val raisedMeta = manga.memo.syMetadata()?.raiseMetadata(EHentaiSearchMetadata::class)
                ?: return@mapNotNull null

            // Don't update galleries too frequently
            if (raisedMeta.aged ||
                (
                    curTime - raisedMeta.lastUpdateCheck < MIN_BACKGROUND_UPDATE_FREQ &&
                        DebugToggles.RESTRICT_EXH_GALLERY_UPDATE_CHECK_FREQUENCY.isEnabled(preferenceStore)
                    )
            ) {
                return@mapNotNull null
            }

            val chapter = getChaptersByMangaId.await(manga.id).minByOrNull {
                it.dateUpload?.toEpochMilliseconds() ?: 0L
            }

            UpdateEntry(manga, raisedMeta, chapter)
        }.toList().sortedBy { it.meta.lastUpdateCheck }

        logger.d("Found %s manga to update, starting updates!", allMeta.size)
        val mangaMetaToUpdateThisIter = allMeta.take(UPDATES_PER_ITERATION)

        var failuresThisIteration = 0
        val failedGalleries = mutableListOf<Pair<Manga, String?>>()
        var updatedThisIteration = 0
        val updatedManga = mutableListOf<Pair<Manga, Array<Chapter>>>()
        val modifiedThisIteration = mutableSetOf<Long>()

        try {
            for ((index, entry) in mangaMetaToUpdateThisIter.withIndex()) {
                val (manga, meta) = entry
                if (failuresThisIteration > MAX_UPDATE_FAILURES) {
                    logger.w("Too many update failures, aborting...")
                    break
                }

                logger.d(
                    "Updating gallery (index: %s, manga.id: %s, meta.gId: %s, meta.gToken: %s, failures-so-far: %s, modifiedThisIteration.size: %s)...",
                    index,
                    manga.id,
                    meta.gId,
                    meta.gToken,
                    failuresThisIteration,
                    modifiedThisIteration.size,
                )

                if (manga.id in modifiedThisIteration) {
                    // We already processed this manga!
                    logger.w("Gallery already updated this iteration, skipping...")
                    updatedThisIteration++
                    continue
                }

                val (new, chapters) = try {
                    updateNotifier.showProgressNotification(
                        manga,
                        updatedThisIteration + failuresThisIteration,
                        mangaMetaToUpdateThisIter.size,
                    )
                    updateEntryAndGetChapters(manga)
                } catch (e: GalleryNotUpdatedException) {
                    if (e.network) {
                        failuresThisIteration++
                        failedGalleries += manga to e.message

                        logger.e("> Network error while updating gallery!", e)
                        logger.e(
                            "> (manga.id: %s, meta.gId: %s, meta.gToken: %s, failures-so-far: %s)",
                            manga.id,
                            meta.gId,
                            meta.gToken,
                            failuresThisIteration,
                        )
                    }

                    continue
                }

                if (chapters.isEmpty()) {
                    logger.e(
                        "No chapters found for gallery (manga.id: %s, meta.gId: %s, meta.gToken: %s, failures-so-far: %s)!",
                        manga.id,
                        meta.gId,
                        meta.gToken,
                        failuresThisIteration,
                    )

                    continue
                }

                // Find accepted root and discard others
                val (acceptedRoot, discardedRoots, exhNew) =
                    updateHelper.findAcceptedRootAndDiscardOthers(manga.source, chapters)

                if (new.isNotEmpty() && manga.id == acceptedRoot.manga.id) {
                    synchronized(libraryPreferences.newUpdatesCount) {
                        libraryPreferences.newUpdatesCount.getAndSet { it + new.size }
                    }
                    updatedManga += acceptedRoot.manga to new.toTypedArray()
                } else if (exhNew.isNotEmpty() && updatedManga.none { it.first.id == acceptedRoot.manga.id }) {
                    synchronized(libraryPreferences.newUpdatesCount) {
                        libraryPreferences.newUpdatesCount.getAndSet { it + exhNew.size }
                    }
                    updatedManga += acceptedRoot.manga to exhNew.toTypedArray()
                }

                modifiedThisIteration += acceptedRoot.manga.id
                modifiedThisIteration += discardedRoots.map { it.manga.id }
                updatedThisIteration++
            }
        } finally {
            exhPreferences.exhAutoUpdateStats.set(
                Json.encodeToString(
                    EHentaiUpdaterStats(
                        startTime,
                        allMeta.size,
                        updatedThisIteration,
                    ),
                ),
            )

            updateNotifier.cancelProgressNotification()
            if (updatedManga.isNotEmpty()) {
                libraryUpdateNotifier.showUpdateNotifications(updatedManga)
            }
            // P22-NTF-03: EH failures used to be log-only; the error
            // notifier existed but had no caller.
            if (failedGalleries.isNotEmpty()) {
                val errorFile = try {
                    context.createFileInCacheDir(
                        "mihon_eh_update_errors_${System.currentTimeMillis()}.txt",
                    ).also { file ->
                        file.bufferedWriter().use { out ->
                            failedGalleries.forEach { (manga, error) ->
                                out.write("! $error\n    - ${manga.title}\n")
                            }
                        }
                    }
                } catch (_: Exception) {
                    java.io.File("")
                }
                updateNotifier.showUpdateErrorNotification(
                    failedGalleries.size,
                    errorFile.getUriCompat(context),
                )
            } else {
                updateNotifier.cancelErrorNotification()
            }
        }
    }

    // New, current
    private suspend fun updateEntryAndGetChapters(manga: Manga): Pair<List<Chapter>, List<Chapter>> {
        val source = sourceManager.get(manga.source) as? EHentai
            ?: throw GalleryNotUpdatedException(false, IllegalStateException("Missing EH-based source (${manga.source})!"))

        try {
            val result = updateMangaFromRemote(
                source,
                manga,
                updateDetails = true,
                updateChapters = true,
                manualFetch = false,
            ).getOrThrow()
            return result.newChapters to getChaptersByMangaId.await(manga.id)
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (t: Throwable) {
            if (t is EHentai.GalleryNotFoundException) {
                val meta = manga.memo.syMetadata()?.raiseMetadata(EHentaiSearchMetadata::class)
                if (meta != null) {
                    // Age dead galleries
                    logger.d("Aged %s - notfound", manga.id)
                    meta.aged = true
                    mangaRepository.update(MangaUpdate(manga.id) { memo = meta.toMemo() })
                }
                throw GalleryNotUpdatedException(false, t)
            }
            throw GalleryNotUpdatedException(true, t)
        }
    }

    companion object {
        private const val MAX_UPDATE_FAILURES = 5

        private val MIN_BACKGROUND_UPDATE_FREQ = 1.days.inWholeMilliseconds

        private const val TAG = "EHBackgroundUpdater"

        private val logger by lazy { XLog.tag("EHUpdaterScheduler") }

        fun launchBackgroundTest(context: Context) {
            context.workManager.enqueue(
                OneTimeWorkRequestBuilder<EHentaiUpdateWorker>()
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .addTag(TAG)
                    .build(),
            )
        }

        fun scheduleBackground(
            context: Context,
            prefInterval: Int? = null,
            prefRestrictions: Set<String>? = null,
            force: Boolean = false,
        ) {
            val exhPreferences = context.appGraph.exhPreferences
            val interval = prefInterval ?: exhPreferences.exhAutoUpdateFrequency.get()
            // Item 3/S4: only touch WorkManager when the schedule actually changed. The network
            // type and the battery gate are both derived from the same restriction list, so the
            // signature fully captures the resulting PeriodicWorkRequest.
            val lastSchedule = PeriodicScheduleGuard.signaturePref(context.appGraph.preferenceStore, TAG)
            val restrictions = prefRestrictions ?: exhPreferences.exhAutoUpdateRequirements.get()
            val signature = if (interval > 0) "$interval|${restrictions.sorted().joinToString(",")}" else ""
            if (!PeriodicScheduleGuard.shouldEnqueue(lastSchedule, signature, force)) return

            if (interval > 0) {
                val acRestriction = DEVICE_CHARGING in restrictions

                val constraints = Constraints.Builder()
                    // SY -->
                    // Honor the wifi restriction at the WorkManager level: CONNECTED alone let
                    // this worker wake up and run over metered networks (the in-worker wifi
                    // check fired only after the process was already up). Users who explicitly
                    // clear the wifi restriction in Settings → E-Hentai get CONNECTED back.
                    .setRequiredNetworkType(
                        if (DEVICE_ONLY_ON_WIFI in restrictions) NetworkType.UNMETERED else NetworkType.CONNECTED,
                    )
                    // Battery gate follows the same switch: the potato-phone defaults
                    // (wifi-only) keep it on, and clearing the whole restriction list restores
                    // the exact pre-change behavior (any network, no battery gate) for users
                    // who really rely on this worker.
                    .setRequiresBatteryNotLow(restrictions.isNotEmpty())
                    // SY <--
                    .setRequiresCharging(acRestriction)
                    .build()

                val request = PeriodicWorkRequestBuilder<EHentaiUpdateWorker>(
                    interval.toLong(),
                    TimeUnit.HOURS,
                    1,
                    TimeUnit.HOURS,
                )
                    .addTag(TAG)
                    .setConstraints(constraints)
                    .build()

                context.workManager.enqueueUniquePeriodicWork(TAG, ExistingPeriodicWorkPolicy.UPDATE, request)
                PeriodicScheduleGuard.markEnqueued(lastSchedule, signature)
                logger.d("Successfully scheduled background update job!")
            } else {
                cancelBackground(context)
                PeriodicScheduleGuard.markEnqueued(lastSchedule, "")
            }
        }

        fun cancelBackground(context: Context) {
            context.workManager.cancelAllWorkByTag(TAG)
        }
    }

    fun requiresWifiConnection(exhPreferences: ExhPreferences): Boolean {
        val restrictions = exhPreferences.exhAutoUpdateRequirements.get()
        return DEVICE_ONLY_ON_WIFI in restrictions
    }
}

data class UpdateEntry(val manga: Manga, val meta: EHentaiSearchMetadata, val rootChapter: Chapter?)

object EHentaiUpdateWorkerConstants {
    const val UPDATES_PER_ITERATION = 50

    val GALLERY_AGE_TIME = 365.days.inWholeMilliseconds
}
