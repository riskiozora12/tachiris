package eu.kanade.tachiyomi.data.maintenance

import mihon.core.migration.Migrator
import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.util.system.PeriodicScheduleGuard
import eu.kanade.tachiyomi.util.system.powerManager
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.app.di.appGraph
import mihon.core.metro.metroGraph
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.TimeUnit

/**
 * Item 4/P4: schedules and executes database maintenance — retention rules + pragma tuning +
 * VACUUM — at a time the user chose: when the app is idle or charging, never while they read.
 *
 * The periodic schedule is guarded by [PeriodicScheduleGuard] (Item 3/S4): it only reaches
 * WorkManager when the schedule (enabled flag, interval) actually changed, so a launch or a
 * settings visit costs no WorkManager writes.
 *
 * When the deferred work finally runs: the periodic worker checks the runtime gate
 * (screen off, or charging with the app in the background) and otherwise retries with backoff —
 * WorkManager keeps the request, so the run is never lost, only delayed. A manual run from the
 * settings screen skips the gate (the user pressed the button themselves).
 */
class DatabaseMaintenanceWorker(
    private val context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject lateinit var maintenance: DatabaseMaintenance

    override suspend fun doWork(): Result {
        // P22 D22-5: never run against pre-migration data after an update.
        Migrator.await()
        graph.inject(this)

        val manual = inputData.getBoolean(KEY_MANUAL, false)
        if (!manual) {
            // "Idle or charging, never while reading": reading means the screen is on and this
            // app is visible, so that combination waits (retry keeps the request alive). VACUUM's
            // brief exclusive phase can otherwise stall the reading UI for up to busy_timeout.
            val pm = context.powerManager
            val appHidden = !ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            val batteryManager = context.getSystemService(android.os.BatteryManager::class.java)
            val allowed = !pm.isInteractive || (batteryManager?.isCharging == true && appHidden)
            if (!allowed) {
                // SY --> bounded gate retries (B8-01): waiting for idle/
                // charging is legitimate, waiting forever is not. After
                // the cap this period's run fails; the next period still
                // gets its own attempts.
                return if (shouldRetryAfterGate(runAttemptCount)) {
                    Result.retry()
                } else {
                    logcat(LogPriority.WARN) {
                        "Database maintenance skipped: device never idle/charging " +
                            "after $runAttemptCount attempts"
                    }
                    Result.failure()
                }
                // SY <--
            }
        }
        // P18-803: inject only after the idle/charging gate passes.
        graph.inject(this)

        return withContext(Dispatchers.IO) {
            try {
                if (manual) {
                    maintenance.runManual()
                    logcat(LogPriority.INFO) { "Database maintenance (manual) finished" }
                } else {
                    maintenance.runPeriodic()
                    logcat(LogPriority.INFO) { "Database maintenance (periodic) finished" }
                }
                Result.success()
            } catch (e: Exception) {
                // SY --> bounded error retries (B8-01): a permanent failure
                // (disk full, corrupt DB, VACUUM always failing) used to
                // retry forever, re-running retention+VACUUM every backoff
                // with no signal to the user.
                if (e is kotlinx.coroutines.CancellationException) throw e
                logcat(LogPriority.ERROR, e) { "Database maintenance failed" }
                if (shouldRetryAfterError(runAttemptCount)) Result.retry() else Result.failure()
                // SY <--
            }
        }
    }

    companion object {
        // SY -->
        /** Error attempts per period before giving up until the next period. */
        internal const val MAX_ERROR_ATTEMPTS = 3

        /** Idle/charging gate waits per period (30m linear backoff, capped by WorkManager). */
        internal const val MAX_GATE_ATTEMPTS = 12

        internal fun shouldRetryAfterError(runAttemptCount: Int): Boolean =
            runAttemptCount < MAX_ERROR_ATTEMPTS

        internal fun shouldRetryAfterGate(runAttemptCount: Int): Boolean =
            runAttemptCount < MAX_GATE_ATTEMPTS
        // SY <--

        private const val TAG_PERIODIC = "db_maintenance_periodic"
        private const val TAG_MANUAL = "db_maintenance_manual"
        private const val KEY_MANUAL = "manual"

        /** Everything this schedule is built from — see ExtensionAutoUpdateWorker's guard. */
        private fun scheduleSignature(enabled: Boolean, intervalDays: Int) = if (enabled) "$intervalDays" else ""

        fun setupTask(context: Context) {
            val preferences = context.appGraph.maintenancePreferences
            val enabled = preferences.autoEnabled.get()
            val intervalDays = preferences.autoIntervalDays.get().coerceIn(1, 90)
            val signature = scheduleSignature(enabled, intervalDays)
            val lastSchedule = PeriodicScheduleGuard.signaturePref(context.appGraph.preferenceStore, TAG_PERIODIC)
            if (!PeriodicScheduleGuard.shouldEnqueue(lastSchedule, signature)) return

            if (!enabled) {
                context.workManager.cancelUniqueWork(TAG_PERIODIC)
            } else {
                val request = PeriodicWorkRequestBuilder<DatabaseMaintenanceWorker>(intervalDays.toLong(), TimeUnit.DAYS)
                    .addTag(TAG_PERIODIC)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiresBatteryNotLow(true)
                            .build(),
                    )
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.MINUTES)
                    .build()
                context.workManager.enqueueUniquePeriodicWork(
                    TAG_PERIODIC,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request,
                )
            }
            PeriodicScheduleGuard.markEnqueued(lastSchedule, signature)
        }

        /** Settings button: run one full pass now, without the idle/charging gate. */
        fun runNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<DatabaseMaintenanceWorker>()
                .addTag(TAG_MANUAL)
                .setInputData(workDataOf(KEY_MANUAL to true))
                .build()
            context.workManager.enqueueUniqueWork(TAG_MANUAL, ExistingWorkPolicy.KEEP, request)
        }
    }
}
