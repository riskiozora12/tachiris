package eu.kanade.tachiyomi.util.system

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * Item 3/S4: kill-switch against per-launch WorkManager churn.
 *
 * A periodic schedule only reaches WorkManager when its signature (interval, flex window,
 * constraints, enabled flag — anything that changes the PeriodicWorkRequest) differs from the
 * signature that was last actually enqueued for that unique name. WorkManager persists its own
 * database across launches, so an unchanged schedule does not need to be touched again.
 *
 * The last signature is kept in an app-state preference: not user-visible in settings, never
 * part of .tachibk backups, and wiped together with WorkManager's database by "Clear data" —
 * which makes the very next guarded call re-enqueue and self-heal. If the process is killed
 * between enqueue and mark, the next launch simply re-enqueues the identical request, which is
 * idempotent under ExistingPeriodicWorkPolicy.UPDATE.
 */
object PeriodicScheduleGuard {

    fun signaturePref(store: PreferenceStore, uniqueName: String): Preference<String> =
        store.getString(Preference.appStateKey("wm_last_schedule_$uniqueName"), "")

    /** true when the schedule must reach WorkManager: first run, changed schedule, or forced. */
    fun shouldEnqueue(lastSignature: Preference<String>, signature: String, force: Boolean = false): Boolean =
        force || lastSignature.get() != signature

    fun markEnqueued(lastSignature: Preference<String>, signature: String) {
        lastSignature.set(signature)
    }
}
