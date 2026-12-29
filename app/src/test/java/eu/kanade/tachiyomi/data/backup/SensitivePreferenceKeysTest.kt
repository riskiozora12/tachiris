package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.saverFlagsToReset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference

/**
 * SY-specific file
 */
class SensitivePreferenceKeysTest {

    @Test
    fun `pin biometric and sync server keys are denied`() {
        assertTrue(SensitivePreferenceKeys.isDenied(Preference.privateKey("pin_lock_hash")))
        assertTrue(SensitivePreferenceKeys.isDenied(Preference.appStateKey("pin_lockout_until")))
        assertTrue(SensitivePreferenceKeys.isDenied("use_biometric_lock"))
        assertTrue(SensitivePreferenceKeys.isDenied("biometric_time_ranges"))
        assertTrue(SensitivePreferenceKeys.isDenied("biometric_days"))
        assertTrue(SensitivePreferenceKeys.isDenied("sync_client_host"))
        assertTrue(SensitivePreferenceKeys.isDenied("sync_client_api_key"))
        assertTrue(SensitivePreferenceKeys.isDenied(Preference.appStateKey("sync_client_extra_headers")))
        assertTrue(SensitivePreferenceKeys.isDenied(Preference.appStateKey("google_drive_refresh_token")))
        assertTrue(SensitivePreferenceKeys.isDenied(Preference.appStateKey("sql_password")))
        assertTrue(SensitivePreferenceKeys.isDenied(Preference.appStateKey("unique_device_id")))
        assertTrue(SensitivePreferenceKeys.isDenied(Preference.appStateKey("trusted_extensions")))
    }

    @Test
    fun `ordinary and tracker credential keys are allowed`() {
        assertFalse(SensitivePreferenceKeys.isDenied("theme_mode"))
        assertFalse(SensitivePreferenceKeys.isDenied("power_saving_mode"))
        assertFalse(SensitivePreferenceKeys.isDenied("data_saving_mode"))
        // Restoring tracker logins is what the private-settings option is for.
        assertFalse(SensitivePreferenceKeys.isDenied(Preference.privateKey("pref_mangasync_password_2")))
        assertFalse(SensitivePreferenceKeys.isDenied(Preference.privateKey("track_token_2")))
    }

    @Test
    fun `saver snapshots are the only app-state keys allowed through`() {
        assertFalse(SensitivePreferenceKeys.isDenied(SensitivePreferenceKeys.POWER_SAVING_SNAPSHOT_KEY))
        assertFalse(SensitivePreferenceKeys.isDenied(SensitivePreferenceKeys.DATA_SAVING_SNAPSHOT_KEY))
        assertTrue(SensitivePreferenceKeys.isDenied(Preference.appStateKey("incognito_mode")))
    }

    @Test
    fun `saver flag without snapshot is reset, with snapshot is kept`() {
        val flagOnly = listOf(
            BackupPreference("power_saving_mode", BooleanPreferenceValue(true)),
            BackupPreference("data_saving_mode", BooleanPreferenceValue(true)),
        )
        assertEquals(
            setOf("power_saving_mode", "data_saving_mode"),
            saverFlagsToReset(flagOnly),
        )

        val withSnapshots = flagOnly + listOf(
            BackupPreference(
                SensitivePreferenceKeys.POWER_SAVING_SNAPSHOT_KEY,
                StringPreferenceValue("true;true"),
            ),
            BackupPreference(
                SensitivePreferenceKeys.DATA_SAVING_SNAPSHOT_KEY,
                StringPreferenceValue("NONE;80"),
            ),
        )
        assertEquals(emptySet<String>(), saverFlagsToReset(withSnapshots))

        val flagOff = listOf(BackupPreference("power_saving_mode", BooleanPreferenceValue(false)))
        assertEquals(emptySet<String>(), saverFlagsToReset(flagOff))

        val blankSnapshot = listOf(
            BackupPreference("power_saving_mode", BooleanPreferenceValue(true)),
            BackupPreference(
                SensitivePreferenceKeys.POWER_SAVING_SNAPSHOT_KEY,
                StringPreferenceValue(""),
            ),
        )
        assertEquals(setOf("power_saving_mode"), saverFlagsToReset(blankSnapshot))
    }
}
