package eu.kanade.tachiyomi.data.backup

import tachiyomi.core.common.preference.Preference

/**
 * SY-specific file
 *
 * Preference keys that must never travel in a backup or a sync payload, in
 * either direction. Creating a backup already skipped app-state keys, but
 * restoring wrote every key in the file back verbatim: a crafted .tachibk
 * (or a compromised sync remote) could plant the attacker's PIN hash, turn
 * biometrics off, or point sync at the attacker's server with their API
 * key. The same list on the create side keeps the PIN hash out of sync
 * payloads even when "private settings" sync is on.
 *
 * Tracker credentials under other private keys are deliberately not listed:
 * restoring them is what the private-settings option is for.
 */
object SensitivePreferenceKeys {

    /**
     * Saver snapshots are app-state, but they are plain settings values and
     * the saver flags themselves do travel in backups. Without the snapshot
     * a restored "mode on" could never restore the pre-saver settings, so
     * these two are the only app-state keys allowed through.
     */
    val POWER_SAVING_SNAPSHOT_KEY: String = Preference.appStateKey("power_saving_snapshot")
    val DATA_SAVING_SNAPSHOT_KEY: String = Preference.appStateKey("data_saving_snapshot")

    val SAVER_SNAPSHOT_KEYS: Set<String> = setOf(
        POWER_SAVING_SNAPSHOT_KEY,
        DATA_SAVING_SNAPSHOT_KEY,
    )

    const val POWER_SAVING_MODE_KEY = "power_saving_mode"
    const val DATA_SAVING_MODE_KEY = "data_saving_mode"

    private val DENIED_PARTS = listOf(
        "pin_lock",
        "use_biometric",
        "biometric_",
        "sync_client_host",
        "sync_client_api_key",
        "sync_client_extra_headers",
        "google_drive_access_token",
        "google_drive_refresh_token",
        "sql_password",
        "cbz_password",
        "encrypt_database",
        "password_protect_downloads",
    )

    /**
     * Disabled stores and hidden extensions are user choices, not device
     * state; they travel in backups so a restore keeps them (BK2-02).
     */
    val USER_CHOICE_APP_STATE_KEYS: Set<String> = setOf(
        Preference.appStateKey("disabled_extension_stores"),
        Preference.appStateKey("hidden_extensions"),
    )

    fun isDenied(key: String): Boolean {
        if (key in SAVER_SNAPSHOT_KEYS) return false
        if (key in USER_CHOICE_APP_STATE_KEYS) return false
        if (Preference.isAppState(key)) return true
        val lower = key.lowercase()
        return DENIED_PARTS.any { it in lower }
    }
}
