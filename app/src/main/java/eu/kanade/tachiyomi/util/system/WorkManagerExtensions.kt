package eu.kanade.tachiyomi.util.system

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import kotlin.time.Duration.Companion.seconds

val Context.workManager: WorkManager
    get() = WorkManager.getInstance(this)

suspend fun WorkManager.isRunning(tag: String): Boolean {
    val list = getWorkInfosByTagFlow(tag).first()
    return list.any { it.state == WorkInfo.State.RUNNING }
}

// SY -->

/**
 * True for work that has not finished: running, queued, or blocked behind
 * another worker in a chain. Guards that only looked at RUNNING let an auto
 * run start while the manual run was still BLOCKED behind a sync (and vice
 * versa). Only use with tags that no periodic work carries — periodic work
 * sits ENQUEUED between runs and would read as permanently active.
 */
fun isPendingOrRunningState(state: WorkInfo.State): Boolean =
    state == WorkInfo.State.RUNNING ||
        state == WorkInfo.State.ENQUEUED ||
        state == WorkInfo.State.BLOCKED

suspend fun WorkManager.isPendingOrRunning(tag: String): Boolean {
    val list = getWorkInfosByTagFlow(tag).first()
    return list.any { isPendingOrRunningState(it.state) }
}
// SY <--

/**
 * Makes this worker run in the context of a foreground service.
 *
 * Note that this function is a no-op if the process is subject to foreground
 * service restrictions.
 *
 * Moving to foreground service context requires the worker to run a bit longer,
 * allowing Service.startForeground() to be called and avoiding system crash.
 */
suspend fun CoroutineWorker.setForegroundSafely() {
    try {
        setForeground(getForegroundInfo())
        delay(0.5.seconds)
    } catch (e: IllegalStateException) {
        logcat(LogPriority.ERROR, e) { "Not allowed to set foreground job" }
    }
}
