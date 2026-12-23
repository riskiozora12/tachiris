package eu.kanade.domain.maintenance

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * Item 4: database health preferences.
 *
 * Retention defaults are deliberately conservative and every rule can be switched off: the point
 * is that data the user still needs (favorites, tracked manga, merge clusters, read progress,
 * bookmarks, notes, recent history) is never touched — see the rule comments in manga.sq /
 * history.sq and the maintenance interactor for the exact conditions.
 *
 * The last-run report lives in app-state preferences: not user settings, never part of .tachibk
 * backups, wiped together with "Clear data" — exactly like the WorkManager schedule signatures.
 */
@Inject
@SingleIn(AppScope::class)
class MaintenancePreferences(
    private val preferenceStore: PreferenceStore,
) {

    // P4: automatic maintenance policy. Runs only when the device is idle or charging and the
    // user is not reading (the worker re-checks at run time and backs off otherwise).
    val autoEnabled: Preference<Boolean> = preferenceStore.getBoolean("maintenance_auto_enabled", true)

    /** Days between automatic maintenance runs. */
    val autoIntervalDays: Preference<Int> = preferenceStore.getInt("maintenance_auto_interval_days", 7)

    /**
     * P4: allow the periodic run to VACUUM the database. The manual "run now" always vacuums —
     * the user pressed the button, so reclaiming is the intent.
     */
    val autoVacuumEnabled: Preference<Boolean> = preferenceStore.getBoolean("maintenance_auto_vacuum", true)

    // P2: retention rules. library_removal is a sync log with a fixed horizon; history and
    // non-library manga data get user-selectable windows.
    val trimLibraryRemovals: Preference<Boolean> = preferenceStore.getBoolean("retention_library_removals", true)

    val trimHistory: Preference<Boolean> = preferenceStore.getBoolean("retention_old_history", true)

    val trimHistoryDays: Preference<Int> = preferenceStore.getInt("retention_old_history_days", 365)

    val trimNonLibraryManga: Preference<Boolean> = preferenceStore.getBoolean("retention_stale_non_library", true)

    val trimNonLibraryMangaDays: Preference<Int> = preferenceStore.getInt("retention_stale_non_library_days", 180)

    companion object {
        /** Fixed horizon for the library_removal log (rows still unconsumed by sync are kept anyway). */
        const val LIBRARY_REMOVAL_HORIZON_DAYS = 180L

        /**
         * Automatic VACUUM only rewrites the file when the reclaimable free pages are worth it:
         * at least 4 MiB AND at least 10% of the file, so a periodic run never rewrites a healthy
         * database for nothing (flash wear, battery) while a manual run is never throttled.
         */
        const val VACUUM_MIN_RECLAIMABLE_BYTES = 4L * 1024 * 1024
        const val VACUUM_MIN_RECLAIMABLE_RATIO = 0.1
    }

    // P4: last-run report, read by the settings screen.
    val lastRunAtMs: Preference<Long> = preferenceStore.getLong(Preference.appStateKey("maintenance_last_run_at"), 0L)
    val lastSizeBeforeBytes: Preference<Long> = preferenceStore.getLong(Preference.appStateKey("maintenance_size_before"), -1L)
    val lastSizeAfterBytes: Preference<Long> = preferenceStore.getLong(Preference.appStateKey("maintenance_size_after"), -1L)
    val lastVacuumReclaimedBytes: Preference<Long> = preferenceStore.getLong(Preference.appStateKey("maintenance_vacuum_reclaimed"), 0L)
    val lastVacuumed: Preference<Boolean> = preferenceStore.getBoolean(Preference.appStateKey("maintenance_vacuumed"), false)
    val lastHistoryTrimmed: Preference<Long> = preferenceStore.getLong(Preference.appStateKey("maintenance_history_trimmed"), 0L)
    val lastMangaRemoved: Preference<Long> = preferenceStore.getLong(Preference.appStateKey("maintenance_manga_removed"), 0L)
    val lastRemovalsTrimmed: Preference<Long> = preferenceStore.getLong(Preference.appStateKey("maintenance_removals_trimmed"), 0L)
}
