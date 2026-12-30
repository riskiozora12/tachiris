package eu.kanade.tachiyomi.data.backup.create

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.net.toUri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.AutoBackupPasswordStore
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.BackupPasswordStore
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreWorker
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.PeriodicScheduleGuard
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.app.di.appGraph
import mihon.core.metro.metroGraph
import mihon.core.migration.Migrator
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.storage.service.StorageManager
import java.util.concurrent.TimeUnit

class BackupCreateWorker(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject
    private lateinit var backupCreatorFactory: BackupCreator.Factory

    @Inject
    private lateinit var storageManager: StorageManager

    @Inject private lateinit var notifier: BackupNotifier

    override suspend fun doWork(): Result {
        // P22 D22-5: never run against pre-migration data after an update.
        Migrator.await()
        graph.inject(this)

        val isAutoBackup = inputData.getBoolean(IS_AUTO_BACKUP_KEY, true)

        if (isAutoBackup && BackupRestoreWorker.isRunning(context.workManager)) return if (runAttemptCount >= 5) Result.success() else Result.retry()

        val uri = inputData.getString(LOCATION_URI_KEY)?.toUri()
            ?: withContext(Dispatchers.IO) { getAutomaticBackupLocation() }
            ?: return if (isAutoBackup && runAttemptCount < 3) Result.retry() else Result.failure()

        setForegroundSafely()

        val options = inputData.getBooleanArray(OPTIONS_KEY)?.let { BackupOptions.fromBooleanArray(it) }
            ?: BackupOptions()

        // SY -->
        // The password itself never enters WorkManager's persisted input
        // data; only a one-time in-memory token does. If the process
        // died in between, fail honestly instead of writing a plain
        // backup the user believes is encrypted.
        val passwordToken = inputData.getString(PASSWORD_TOKEN_KEY)
        // Automatic backups use the opt-in stored password when set, so
        // they are not plain copies next to an encrypted manual backup
        // (BK2-05)
        val password = passwordToken?.let { BackupPasswordStore.take(it) }
            ?: if (isAutoBackup) AutoBackupPasswordStore.get(context) else null
        if (passwordToken != null && password == null) {
            context.cancelNotification(Notifications.ID_BACKUP_PROGRESS)
            notifier.showBackupError("Backup password expired, please create the backup again")
            return Result.failure()
        }
        // SY <--
        return try {
            val location =
                withContext(Dispatchers.IO) {
                    backupCreatorFactory.create(isAutoBackup = isAutoBackup)
                        .backup(uri, options, /* SY --> */ password /* SY <-- */)
                }
            if (!isAutoBackup) {
                notifier.showBackupComplete(UniFile.fromUri(context, location.toUri())!!)
            }
            Result.success()
        } catch (e: CancellationException) {
            // P22-NTF-01: a cancelled worker is not a failed backup.
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            // Automatic backups failing silently leaves the user believing
            // they have a recent backup when they do not.
            // Transient auto-backup failures retry with backoff (P21-BK-02);
            // only the final attempt notifies.
            if (isAutoBackup && runAttemptCount < 3) {
                Result.retry()
            } else {
                notifier.showBackupError(e.message)
                Result.failure()
            }
        } finally {
            // SY -->
            password?.fill('\u0000')
            // SY <--
            context.cancelNotification(Notifications.ID_BACKUP_PROGRESS)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        graph.inject(this) // WM may ask before doWork on API<=30
        return ForegroundInfo(
            Notifications.ID_BACKUP_PROGRESS,
            notifier.showBackupProgress().build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    private fun getAutomaticBackupLocation(): Uri? {
        // No picked folder (or its grant was revoked) must not silently
        // kill auto-backup: fall back to app-specific storage, where
        // latestAutomaticBackupUri already looks.
        return storageManager.getAutomaticBackupsDirectory()?.uri
            ?: BackupCreator.fallbackAutomaticBackupsDir(context)
    }

    companion object {
        suspend fun isManualJobRunning(context: Context): Boolean {
            return context.workManager.isRunning(TAG_MANUAL)
        }

        fun setupTask(context: Context, prefInterval: Int? = null, force: Boolean = false) {
            val backupPreferences = context.appGraph.backupPreferences
            val interval = prefInterval ?: backupPreferences.backupInterval.get()
            // Guarded (P21-COLD-05): unchanged schedule must not reset the periodic timer.
            val lastSchedule = PeriodicScheduleGuard.signaturePref(context.appGraph.preferenceStore, TAG_AUTO)
            val signature = if (interval > 0) "${interval}h|10m|batteryNotLow|EXPONENTIAL-10m" else ""
            if (!PeriodicScheduleGuard.shouldEnqueue(lastSchedule, signature, force)) return
            if (interval > 0) {
                val constraints = Constraints(
                    requiresBatteryNotLow = true,
                )

                val request = PeriodicWorkRequestBuilder<BackupCreateWorker>(
                    interval.toLong(),
                    TimeUnit.HOURS,
                    1,
                    TimeUnit.HOURS,
                )
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
                    .addTag(TAG_AUTO)
                    .setConstraints(constraints)
                    .setInputData(workDataOf(IS_AUTO_BACKUP_KEY to true))
                    .build()

                context.workManager.enqueueUniquePeriodicWork(TAG_AUTO, ExistingPeriodicWorkPolicy.UPDATE, request)
            } else {
                context.workManager.cancelUniqueWork(TAG_AUTO)
            }
            PeriodicScheduleGuard.markEnqueued(lastSchedule, signature)
        }

        fun startNow(
            context: Context,
            uri: Uri,
            options: BackupOptions,
            // SY -->
            password: CharArray? = null,
            // SY <--
        ) {
            val inputData = workDataOf(
                IS_AUTO_BACKUP_KEY to false,
                LOCATION_URI_KEY to uri.toString(),
                OPTIONS_KEY to options.asBooleanArray(),
                // SY -->
                PASSWORD_TOKEN_KEY to password?.takeIf { it.isNotEmpty() }
                    ?.let { BackupPasswordStore.put(it) },
                // SY <--
            )
            val request = OneTimeWorkRequestBuilder<BackupCreateWorker>()
                // The user is waiting on this; do not let doze park it.
                .setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .addTag(TAG_MANUAL)
                .setInputData(inputData)
                .build()
            context.workManager.enqueueUniqueWork(TAG_MANUAL, ExistingWorkPolicy.KEEP, request)
        }
    }
}

private const val TAG_AUTO = "BackupCreator"

internal val AUTO_BACKUP_INTERVALS = setOf(0, 6, 12, 24, 48, 168)
internal const val DEFAULT_AUTO_BACKUP_INTERVAL = 12
private const val TAG_MANUAL = "$TAG_AUTO:manual"

private const val IS_AUTO_BACKUP_KEY = "is_auto_backup" // Boolean
private const val LOCATION_URI_KEY = "location_uri" // String
private const val OPTIONS_KEY = "options" // BooleanArray

// SY -->
private const val PASSWORD_TOKEN_KEY = "password_token" // String, one-time in-memory token
// SY <--
