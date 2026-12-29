package eu.kanade.tachiyomi.data.backup.restore.restorers

import android.content.Context
import android.util.Log
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.SensitivePreferenceKeys
import eu.kanade.tachiyomi.data.backup.create.BackupCreateWorker
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.FloatPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.LongPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.data.library.LibraryUpdateWorker
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.sourcePreferences
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.plusAssign
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.source.service.SourceManager

@Inject
class PreferenceRestorer(
    private val context: Context,
    private val getCategories: GetCategories,
    private val preferenceStore: PreferenceStore,
    // SY -->
    private val sourceManager: SourceManager,
    // SY <--
) {
    suspend fun restoreApp(
        preferences: List<BackupPreference>,
        backupCategories: List<BackupCategory>?,
        isSync: Boolean = false,
    ) {
        restorePreferences(
            preferences,
            preferenceStore,
            backupCategories,
            replaceCategorySets = isSync,
        )

        // SY -->
        // A saver flag restored without its snapshot (old backup) can never
        // put the pre-saver settings back; reset the flag instead of leaving
        // a mode whose off-switch silently does nothing.
        saverFlagsToReset(preferences).forEach { flagKey ->
            preferenceStore.getBoolean(flagKey).set(false)
        }
        // SY <--

        LibraryUpdateWorker.setupTask(context)
        BackupCreateWorker.setupTask(context)
        eu.kanade.tachiyomi.data.sync.SyncDataJob.setupTask(context)
    }

    suspend fun restoreSource(preferences: List<BackupSourcePreferences>) {
        preferences.forEach {
            // The key names a SharedPreferences file, so an unvalidated key
            // from a backup could point at the app's own preferences (or an
            // internal store) and write private settings even when the user
            // turned app-settings restore off. Only the canonical
            // "source_<id>" keys the creator writes are accepted.
            if (!isValidSourcePreferenceKey(it.sourceKey)) {
                Log.w("PreferenceRestorer", "Skipping source preferences with invalid key")
                return@forEach
            }
            // SY -->
            // An installed source may override getSourcePreferences() to a
            // different file; restore into that file, not source_$id
            // (API5-01). Uninstalled sources keep the default file, which
            // the backup creator now also enumerates (BK2-01).
            val sourceId = it.sourceKey.removePrefix("source_").toLongOrNull()
            val installed = sourceId?.let { id -> sourceManager.get(id) } as? ConfigurableSource
            val sharedPreferences = installed?.sourcePreferences() ?: sourcePreferences(it.sourceKey)
            // SY <--
            val sourcePrefs = AndroidPreferenceStore(sharedPreferences)
            restorePreferences(it.prefs, sourcePrefs)
        }
    }

    companion object {
        private val SOURCE_PREFERENCE_KEY = Regex("source_(0|-?[1-9][0-9]*)")

        internal fun isValidSourcePreferenceKey(key: String): Boolean {
            val id = SOURCE_PREFERENCE_KEY.matchEntire(key)?.groupValues?.get(1) ?: return false
            return id.toLongOrNull() != null
        }
    }

    private suspend fun restorePreferences(
        toRestore: List<BackupPreference>,
        preferenceStore: PreferenceStore,
        backupCategories: List<BackupCategory>? = null,
        replaceCategorySets: Boolean = false,
    ) {
        val allCategories = if (backupCategories != null) getCategories.await() else emptyList()
        val categoriesByName = allCategories.associateBy { it.name }
        val backupCategoriesById = backupCategories?.associateBy { it.id.toString() }.orEmpty()
        val prefs = preferenceStore.getAll()
        val batch = linkedMapOf<String, Any>() // D20-2
        toRestore.forEach { (key, value) ->
            // SY -->
            // A backup/sync payload must not plant a PIN, flip biometrics,
            // or repoint sync at another server: those keys are device-local.
            if (SensitivePreferenceKeys.isDenied(key)) return@forEach
            // SY <--
            if (key.startsWith("wallpaper_photo_")) return@forEach
            try {
                when (value) {
                    is IntPreferenceValue -> {
                        if (prefs[key] is Int?) {
                            val newValue = if (key == LibraryPreferences.DEFAULT_CATEGORY_PREF_KEY) {
                                backupCategoriesById[value.value.toString()]
                                    ?.let { categoriesByName[it.name]?.id?.toInt() }
                            } else {
                                value.value
                            }

                            newValue?.let { batch[key] = it }
                        }
                    }
                    is LongPreferenceValue -> {
                        if (prefs[key] is Long?) {
                            batch[key] = value.value
                        }
                    }
                    is FloatPreferenceValue -> {
                        if (prefs[key] is Float?) {
                            batch[key] = value.value
                        }
                    }
                    is StringPreferenceValue -> {
                        if (prefs[key] is String?) {
                            batch[key] = value.value
                        }
                    }
                    is BooleanPreferenceValue -> {
                        if (prefs[key] is Boolean?) {
                            batch[key] = value.value
                        }
                    }
                    is StringSetPreferenceValue -> {
                        if (prefs[key] is Set<*>?) {
                            val restored = restoreCategoriesPreference(
                                key,
                                value.value,
                                preferenceStore,
                                batch,
                                backupCategoriesById,
                                categoriesByName,
                                replaceCategorySets,
                            )
                            if (!restored) batch[key] = value.value
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("PreferenceRestorer", "Failed to restore preference <$key>", e)
            }
        }
        preferenceStore.setAll(batch)
    }

    private fun restoreCategoriesPreference(
        key: String,
        value: Set<String>,
        preferenceStore: PreferenceStore,
        batch: MutableMap<String, Any>,
        backupCategoriesById: Map<String, BackupCategory>,
        categoriesByName: Map<String, Category>,
        replace: Boolean = false,
    ): Boolean {
        val categoryPreferences = LibraryPreferences.categoryPreferenceKeys + DownloadPreferences.categoryPreferenceKeys
        if (key !in categoryPreferences) return false

        val ids = value.mapNotNull {
            backupCategoriesById[it]?.name?.let { name ->
                categoriesByName[name]?.id?.toString()
            }
        }

        // P18-101: sync must converge, so a category removed on the other
        // device is removed here too; a manual backup restore only adds.
        if (replace) {
            batch[key] = ids.toSet()
        } else if (ids.isNotEmpty()) {
            batch[key] = preferenceStore.getStringSet(key).get() + ids
        }
        return true
    }
}

// SY -->

/**
 * Saver mode flags that the backup turns on without carrying the matching
 * snapshot, so restoring them would strand the pre-saver settings.
 */
internal fun saverFlagsToReset(preferences: List<BackupPreference>): Set<String> {
    val byKey = preferences.associate { it.key to it.value }
    fun flagOn(key: String) = (byKey[key] as? BooleanPreferenceValue)?.value == true
    fun snapshotPresent(key: String) =
        (byKey[key] as? StringPreferenceValue)?.value?.isNotBlank() == true

    return buildSet {
        if (flagOn(SensitivePreferenceKeys.POWER_SAVING_MODE_KEY) &&
            !snapshotPresent(SensitivePreferenceKeys.POWER_SAVING_SNAPSHOT_KEY)
        ) {
            add(SensitivePreferenceKeys.POWER_SAVING_MODE_KEY)
        }
        if (flagOn(SensitivePreferenceKeys.DATA_SAVING_MODE_KEY) &&
            !snapshotPresent(SensitivePreferenceKeys.DATA_SAVING_SNAPSHOT_KEY)
        ) {
            add(SensitivePreferenceKeys.DATA_SAVING_MODE_KEY)
        }
    }
}
// SY <--
