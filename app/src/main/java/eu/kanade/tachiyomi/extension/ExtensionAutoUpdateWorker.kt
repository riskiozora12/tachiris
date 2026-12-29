package eu.kanade.tachiyomi.extension

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.util.system.PeriodicScheduleGuard
import eu.kanade.tachiyomi.util.system.workManager
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.core.migration.Migrator
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.TimeUnit

/**
 * SY-specific file
 *
 * Periodically checks enabled stores for extension updates. Extensions
 * stay system-installed and survive deleting the app: with Shizuku chosen
 * and ready they update silently here, otherwise the user is notified and
 * updates through the system installer ("Update all" button), which
 * prompts per extension. Bounded: one run at a time, network +
 * battery-not-low constraints, exponential backoff.
 */
class ExtensionAutoUpdateWorker(
    private val context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        // P22 D22-5: never run against pre-migration data after an update.
        Migrator.await()
        val graph = context.appGraph
        if (!graph.sourcePreferences.autoUpdateExtensions.get()) {
            return Result.success()
        }
        return try {
            val waiting = graph.extensionManager.checkExtensionUpdatesInBackground()
            logcat(LogPriority.INFO) { "Extension update check: $waiting updates waiting" }
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Extension update check failed" }
            // Bounded retry through WorkManager backoff, never a tight loop
            if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val TAG = "extension_auto_update"
        private const val MAX_ATTEMPTS = 3

        // Item 3/S4: guarded by PeriodicScheduleGuard — with an unchanged schedule this is a
        // no-op, so per-launch callers (MainActivity) and per-action callers (ExtensionStores
        // screens) stop resetting the periodic work every time. The signature is built from
        // everything the schedule is built from, including the user's unmetered-only and
        // battery-saving choices, so flipping either re-enqueues on the next guarded call.
        fun setupTask(context: Context, force: Boolean = false) {
            val lastSchedule = PeriodicScheduleGuard.signaturePref(context.appGraph.preferenceStore, TAG)
            val enabled = context.appGraph.sourcePreferences.autoUpdateExtensions.get()
            val unmeteredOnly = context.appGraph.basePreferences.updatesUnmeteredOnly.get()
            val batterySaver = context.appGraph.basePreferences.batterySaverUpdates.get()
            val intervalHours = if (batterySaver) 24L else 12L
            val signature = if (enabled) {
                "${intervalHours}h|1h|${if (unmeteredOnly) "UNMETERED" else "CONNECTED"}" +
                    "|batteryNotLow|${if (batterySaver) "charging|" else ""}EXPONENTIAL-30m"
            } else {
                ""
            }
            if (!PeriodicScheduleGuard.shouldEnqueue(lastSchedule, signature, force)) return

            if (!enabled) {
                context.workManager.cancelUniqueWork(TAG)
            } else {
                val constraints = Constraints(
                    // Background extension updates (catalog fetches and
                    // silent APK installs) must not spend mobile data
                    // unless the user turned the gate off.
                    requiredNetworkType = if (unmeteredOnly) {
                        NetworkType.UNMETERED
                    } else {
                        NetworkType.CONNECTED
                    },
                    requiresBatteryNotLow = true,
                    requiresCharging = batterySaver,
                )
                val request = PeriodicWorkRequestBuilder<ExtensionAutoUpdateWorker>(
                    intervalHours,
                    TimeUnit.HOURS,
                    1,
                    TimeUnit.HOURS,
                )
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .addTag(TAG)
                    .build()
                context.workManager.enqueueUniquePeriodicWork(
                    TAG,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request,
                )
            }
            PeriodicScheduleGuard.markEnqueued(lastSchedule, signature)
        }
    }
}
