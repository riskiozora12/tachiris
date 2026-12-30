package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.AutoBackupPasswordStore
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.BackupPasswordStore
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.EmptyBackupException
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import mihon.core.migration.Migrator
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR

class BackupRestoreWorker(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var backupRestorerFactory: BackupRestorer.Factory

    @Inject private lateinit var notifier: BackupNotifier

    // SY -->
    @Inject private lateinit var backupCreatorFactory: BackupCreator.Factory

    @Inject private lateinit var storageManager: StorageManager
    // SY <--

    override suspend fun doWork(): Result {
        // P22 D22-5: never run against pre-migration data after an update.
        Migrator.await()
        graph.inject(this)

        val uri = inputData.getString(LOCATION_URI_KEY)?.toUri()
        val options = inputData.getBooleanArray(OPTIONS_KEY)?.let { RestoreOptions.fromBooleanArray(it) }

        if (uri == null || options == null) {
            return Result.failure()
        }

        val isSync = inputData.getBoolean(SYNC_KEY, false)

        setForegroundSafely()

        // SY -->
        // Same one-time in-memory password token as backup creation;
        // the password never enters persisted WorkManager input data.
        val passwordToken = inputData.getString(PASSWORD_TOKEN_KEY)
        val password = passwordToken?.let { BackupPasswordStore.take(it) }
        if (passwordToken != null && password == null) {
            context.cancelNotification(Notifications.ID_RESTORE_PROGRESS)
            notifier.showRestoreError("Backup password expired, please start the restore again")
            return Result.failure()
        }
        // SY <--

        return try {
            val syncSectionFailed = withContext(Dispatchers.IO) {
                // SY -->
                // Snapshot the current library before a manual restore.
                // This is NOT a full rollback (B6-01): restore only adds
                // and raises state (favorites, read/bookmark OR, history
                // max, category/store/feed inserts), so restoring the
                // snapshot afterwards merges the old state back in but
                // cannot remove what the bad restore added. The restore
                // screen warns about this; the snapshot still recovers
                // anything the restore overwrote. Sync restores skip
                // this: they run often and the server holds the other copy.
                if (!isSync) {
                    snapshotBeforeRestore(uri)
                }
                // SY <--
                val sectionFailures = backupRestorerFactory.create(notifier = notifier, isSync = isSync)
                    .restore(
                        uri,
                        options,
                        /* SY --> */
                        inputData.replacesMangaCategories(),
                        // SY --> P11-102
                        inputData.replacesTracking(),
                        inputData.replacesMangaParts(),
                        // SY <--
                        password,
                        /* SY <-- */
                    )
                // A failed section means the remote data was not fully
                // applied; sync must not settle its cursor as if it was.
                isSync && sectionFailures > 0
            }
            if (syncSectionFailed) Result.failure() else Result.success()
        } catch (e: Exception) {
            if (e is CancellationException) {
                notifier.showRestoreError(context.stringResource(MR.strings.restoring_backup_canceled))
                // SY -->
                // A cancelled restore applied at most part of the data;
                // reporting success made sync settle as if it had applied.
                Result.failure()
                // SY <--
            } else {
                logcat(LogPriority.ERROR, e)
                notifier.showRestoreError(e.message)
                Result.failure()
            }
        } finally {
            // SY -->
            password?.fill('\u0000')
            // SY <--
            context.cancelNotification(Notifications.ID_RESTORE_PROGRESS)
        }
    }

    // SY -->

    /**
     * Throws when a snapshot was attempted and failed, aborting the restore
     * before anything is overwritten.
     */
    private suspend fun snapshotBeforeRestore(restoreUri: Uri) {
        // Same audit fix as the pre-update snapshot: no picked storage
        // folder means app-specific storage, not no snapshot at all.
        val dir = storageManager.getAutomaticBackupsDirectory()?.uri
            ?: BackupCreator.fallbackAutomaticBackupsDir(context)
        // Encrypted with the opt-in auto-backup password when set (BK2-05)
        val snapshotPassword = AutoBackupPasswordStore.get(context)
        try {
            backupCreatorFactory.create(isAutoBackup = true)
                .backup(dir, BackupOptions(), snapshotPassword, pruneProtectedUri = restoreUri.toString())
            logcat { "Pre-restore snapshot created" }
        } catch (e: EmptyBackupException) {
            logcat { "Pre-restore snapshot skipped: library is empty" }
        } finally {
            snapshotPassword?.fill('\u0000')
        }
    }
    // SY <--

    override suspend fun getForegroundInfo(): ForegroundInfo {
        graph.inject(this) // WM may ask before doWork on API<=30
        return ForegroundInfo(
            Notifications.ID_RESTORE_PROGRESS,
            notifier.showRestoreProgress().build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    companion object {
        suspend fun isRunning(workManager: WorkManager): Boolean {
            return workManager.isRunning(TAG)
        }

        fun start(
            workManager: WorkManager,
            uri: Uri,
            options: RestoreOptions,
            sync: Boolean = false,
            // SY -->
            password: CharArray? = null,
            // SY <--
        ) {
            // SY -->
            enqueue(workManager, uri, options, sync, password = password)
            // SY <--
        }

        // SY -->

        /**
         * Enqueues a restore and suspends until it finishes, returning whether it
         * succeeded. Requests queue behind a running restore instead of being
         * dropped: a dropped sync restore used to inherit the running manual
         * restore's success and settle as if the remote data had applied.
         */
        suspend fun startAndAwaitSuccess(
            workManager: WorkManager,
            uri: Uri,
            options: RestoreOptions,
            sync: Boolean = false,
            replacesMangaCategories: Boolean = false,
            // SY --> P11-102
            replacesTracking: Boolean = false,
            replacesMangaParts: Boolean = false,
            // SY <--
        ): Boolean {
            val request = enqueue(workManager, uri, options, sync, replacesMangaCategories, replacesTracking, replacesMangaParts)
            val own = workManager.getWorkInfoByIdFlow(request.id)
                .first { it == null || it.state.isFinished }
            // SY -->
            // Null means our request never ran; that is not a success.
            return own?.state == WorkInfo.State.SUCCEEDED
            // SY <--
        }

        private fun enqueue(
            workManager: WorkManager,
            uri: Uri,
            options: RestoreOptions,
            sync: Boolean,
            replacesMangaCategories: Boolean = false,
            // SY --> P11-102
            replacesTracking: Boolean = false,
            replacesMangaParts: Boolean = false,
            // SY <--
            password: CharArray? = null,
        ): OneTimeWorkRequest {
            val inputData = restoreInputData(uri.toString(), options, sync, replacesMangaCategories, replacesTracking, replacesMangaParts, password)
            val request = OneTimeWorkRequestBuilder<BackupRestoreWorker>()
                .setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .addTag(TAG)
                .setInputData(inputData)
                .build()
            // SY -->
            // Sync restores queue (dropping one settles falsely); a second
            // manual restore while one runs is dropped, not queued behind.
            val policy = if (sync) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
            workManager.enqueueUniqueWork(TAG, policy, request)
            // SY <--
            return request
        }
        // SY <--

        fun stop(workManager: WorkManager) {
            workManager.cancelUniqueWork(TAG)
        }
    }
}

private const val TAG = "BackupRestore"

private const val LOCATION_URI_KEY = "location_uri" // String
private const val SYNC_KEY = "sync" // Boolean
private const val REPLACES_MANGA_CATEGORIES_KEY = "replaces_manga_categories" // Boolean

// SY --> P11-102
private const val REPLACES_TRACKING_KEY = "replaces_tracking" // Boolean
private const val REPLACES_MANGA_PARTS_KEY = "replaces_manga_parts" // Boolean

// SY <--
private const val OPTIONS_KEY = "options" // BooleanArray

// SY -->
private const val PASSWORD_TOKEN_KEY = "password_token" // String, one-time in-memory token
// SY <--

// SY -->
internal fun restoreInputData(
    uri: String,
    options: RestoreOptions,
    sync: Boolean,
    replacesMangaCategories: Boolean,
    // SY --> P11-102
    replacesTracking: Boolean = false,
    replacesMangaParts: Boolean = false,
    // SY <--
    password: CharArray? = null,
): Data =
    workDataOf(
        LOCATION_URI_KEY to uri,
        SYNC_KEY to sync,
        REPLACES_MANGA_CATEGORIES_KEY to replacesMangaCategories,
        // SY --> P11-102
        REPLACES_TRACKING_KEY to replacesTracking,
        REPLACES_MANGA_PARTS_KEY to replacesMangaParts,
        // SY <--
        OPTIONS_KEY to options.asBooleanArray(),
        PASSWORD_TOKEN_KEY to password?.takeIf { it.isNotEmpty() }
            ?.let { BackupPasswordStore.put(it) },
    )

internal fun Data.replacesMangaCategories(): Boolean = getBoolean(REPLACES_MANGA_CATEGORIES_KEY, false)

// SY --> P11-102
internal fun Data.replacesTracking(): Boolean = getBoolean(REPLACES_TRACKING_KEY, false)

internal fun Data.replacesMangaParts(): Boolean = getBoolean(REPLACES_MANGA_PARTS_KEY, false)
// SY <--
// SY <--
