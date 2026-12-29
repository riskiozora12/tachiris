package eu.kanade.tachiyomi.data.backup.create.creators

import android.content.Context
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.SensitivePreferenceKeys
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.FloatPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.LongPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.data.sync.DEVICE_SPECIFIC_PREFERENCE_KEYS
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.preferenceKey
import eu.kanade.tachiyomi.source.sourcePreferences
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.source.service.SourceManager
import java.io.File

@Inject
class PreferenceBackupCreator(
    private val sourceManager: SourceManager,
    private val preferenceStore: PreferenceStore,
    // SY -->
    private val context: Context,
    // SY <--
) {

    fun createApp(includePrivatePreferences: Boolean): List<BackupPreference> {
        return preferenceStore.getAll().toBackupPreferences()
            .withPrivatePreferences(includePrivatePreferences)
    }

    suspend fun createSource(includePrivatePreferences: Boolean): List<BackupSourcePreferences> {
        val installed = sourceManager.getAll()
            .filterIsInstance<ConfigurableSource>()
            .map {
                BackupSourcePreferences(
                    it.preferenceKey(),
                    it.sourcePreferences().all.toBackupPreferences()
                        .withPrivatePreferences(includePrivatePreferences),
                )
            }
        // SY -->
        // Preferences restored for a source that is not installed yet live
        // in their source_$id file; enumerating only installed sources
        // dropped them from the next backup (BK2-01).
        val installedKeys = installed.mapTo(HashSet()) { it.sourceKey }
        val sharedPrefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        val orphanKeys = orphanSourcePreferenceKeys(
            sharedPrefsDir.list().orEmpty().toList(),
            installedKeys,
        )
        val orphans = orphanKeys.map { key ->
            BackupSourcePreferences(
                key,
                sourcePreferences(key).all.toBackupPreferences()
                    .withPrivatePreferences(includePrivatePreferences),
            )
        }
        return (installed + orphans).filter { it.prefs.isNotEmpty() }
        // SY <--
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, *>.toBackupPreferences(): List<BackupPreference> {
        return this
            // SY -->
            // Denied keys (PIN, biometrics, sync server/API key, tokens)
            // never leave the device, even with private settings on. The
            // app-state exceptions are the saver snapshots (so a restored
            // saver mode can restore the pre-saver settings) and the user
            // choices in BACKUP_APP_STATE_KEYS (disabled stores, hidden
            // extensions, BK2-02); SensitivePreferenceKeys allows exactly
            // those app-state keys through, on create and restore alike.
            .filterKeys { !SensitivePreferenceKeys.isDenied(it) && !it.startsWith("wallpaper_photo_") }
            // SY <--
            .mapNotNull { (key, value) ->
                when (value) {
                    is Int -> BackupPreference(key, IntPreferenceValue(value))
                    is Long -> BackupPreference(key, LongPreferenceValue(value))
                    is Float -> BackupPreference(key, FloatPreferenceValue(value))
                    is String -> BackupPreference(key, StringPreferenceValue(value))
                    is Boolean -> BackupPreference(key, BooleanPreferenceValue(value))
                    is Set<*> -> (value as? Set<String>)?.let {
                        BackupPreference(key, StringSetPreferenceValue(it))
                    }
                    else -> null
                }
            }
    }

    private fun List<BackupPreference>.withPrivatePreferences(include: Boolean) =
        if (include) {
            this
        } else {
            this.filter {
                !Preference.isPrivate(it.key) && !isSensitiveKey(it.key) &&
                    it.key !in DEVICE_SPECIFIC_PREFERENCE_KEYS
            }
        }

    companion object {
        // Credentials stored under plain keys (no __PRIVATE_ prefix) would
        // otherwise ride along in every .tachibk even with private settings
        // off — notably the SyncYomi API key. They are treated as private:
        // only a backup that explicitly includes private settings carries
        // them, and restoring older backups is unaffected.
        private val SENSITIVE_KEY_PARTS = listOf("api_key", "password", "secret", "access_token", "refresh_token", "cookie", "session", "token", "auth", "credential", "private_key")

        // SY -->
        internal val BACKUP_APP_STATE_KEYS = setOf(
            Preference.appStateKey("disabled_extension_stores"),
            Preference.appStateKey("hidden_extensions"),
        )

        private val SOURCE_PREFS_FILE = Regex("""^source_-?\d+\.xml$""")

        /** `source_$id` keys present on disk but not installed (BK2-01). */
        internal fun orphanSourcePreferenceKeys(
            sharedPrefsFileNames: List<String>,
            installedKeys: Set<String>,
        ): List<String> = sharedPrefsFileNames
            .filter { SOURCE_PREFS_FILE.matches(it) }
            .map { it.removeSuffix(".xml") }
            .filterNot { it in installedKeys }
            .sorted()
        // SY <--

        internal fun isSensitiveKey(key: String): Boolean {
            val lower = key.lowercase()
            return SENSITIVE_KEY_PARTS.any { it in lower }
        }
    }
}
