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
import eu.kanade.tachiyomi.data.backup.BackupNotifier
// SY -->
import eu.kanade.tachiyomi.data.backup.BackupPasswordStore
// SY <--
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
            withContext(Dispatchers.IO) {
                // SY -->
                // Snapshot the current library before a manual restore
                // overwrites it, so a bad restore can be rolled back from
                // the automatic backups folder. Sync restores skip this:
                // they run often and the server holds the other copy.
                if (!isSync) {
                    snapshotBeforeRestore()
                }
                // SY <--
                backupRestorerFactory.create(notifier = notifier, isSync = isSync)
                    .restore(
                        uri,
                        options,
                        /* SY --> */
                        inputData.replacesMangaCategories(),
                        password,
                        /* SY <-- */
                    )
            }
            Result.success()
        } catch (e: Exception) {
            if (e is CancellationException) {
                notifier.showRestoreError(context.stringResource(MR.strings.restoring_backup_canceled))
                Result.success()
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
     * before anything is overwritten. With no automatic backups folder there
     * is nowhere to snapshot to; the restore proceeds after a warning rather
     * than locking the user out of restoring at all.
     */
    private suspend fun snapshotBeforeRestore() {
        val dir = storageManager.getAutomaticBackupsDirectory()?.uri
        if (dir == null) {
            logcat(LogPriority.WARN) { "Restore without snapshot: no automatic backups folder" }
            notifier.showBackupError("No automatic backups folder is set; restoring without a snapshot")
            return
        }
        try {
            backupCreatorFactory.create(isAutoBackup = true).backup(dir, BackupOptions())
            logcat { "Pre-restore snapshot created" }
        } catch (e: EmptyBackupException) {
            logcat { "Pre-restore snapshot skipped: library is empty" }
        }
    }
    // SY <--

    override suspend fun getForegroundInfo(): ForegroundInfo {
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
         * succeeded. If another restore is already running (the KEEP policy drops
         * the new request), waits for that one instead — the data can't be applied
         * concurrently either way.
         */
        suspend fun startAndAwaitSuccess(
            workManager: WorkManager,
            uri: Uri,
            options: RestoreOptions,
            sync: Boolean = false,
            replacesMangaCategories: Boolean = false,
        ): Boolean {
            val request = enqueue(workManager, uri, options, sync, replacesMangaCategories)
            val own = workManager.getWorkInfoByIdFlow(request.id)
                .first { it == null || it.state.isFinished }
            if (own != null) {
                return own.state == WorkInfo.State.SUCCEEDED
            }
            val chain = workManager.getWorkInfosForUniqueWorkFlow(TAG)
                .first { infos -> infos.all { it.state.isFinished } }
            return chain.all { it.state == WorkInfo.State.SUCCEEDED }
        }

        private fun enqueue(
            workManager: WorkManager,
            uri: Uri,
            options: RestoreOptions,
            sync: Boolean,
            replacesMangaCategories: Boolean = false,
            password: CharArray? = null,
        ): OneTimeWorkRequest {
            val inputData = restoreInputData(uri.toString(), options, sync, replacesMangaCategories, password)
            val request = OneTimeWorkRequestBuilder<BackupRestoreWorker>()
                .addTag(TAG)
                .setInputData(inputData)
                .build()
            workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.KEEP, request)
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
    password: CharArray? = null,
): Data =
    workDataOf(
        LOCATION_URI_KEY to uri,
        SYNC_KEY to sync,
        REPLACES_MANGA_CATEGORIES_KEY to replacesMangaCategories,
        OPTIONS_KEY to options.asBooleanArray(),
        PASSWORD_TOKEN_KEY to password?.takeIf { it.isNotEmpty() }
            ?.let { BackupPasswordStore.put(it) },
    )

internal fun Data.replacesMangaCategories(): Boolean = getBoolean(REPLACES_MANGA_CATEGORIES_KEY, false)
// SY <--
