package eu.kanade.tachiyomi.core.security

import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR

@Inject
@SingleIn(AppScope::class)
class SecurityPreferences(
    preferenceStore: PreferenceStore,
) {

    val useAuthenticator: Preference<Boolean> = preferenceStore.getBoolean("use_biometric_lock", false)

    val lockAppAfter: Preference<Int> = preferenceStore.getInt("lock_app_after", 0)

    val secureScreen: Preference<SecureScreenMode> = preferenceStore.getEnum(
        "secure_screen_v2",
        SecureScreenMode.INCOGNITO,
    )

    val hideNotificationContent: Preference<Boolean> = preferenceStore.getBoolean("hide_notification_content", false)

    // SY -->
    val authenticatorTimeRanges: Preference<Set<String>> = preferenceStore.getStringSet("biometric_time_ranges", mutableSetOf())

    val authenticatorDays: Preference<Int> = preferenceStore.getInt("biometric_days", 0x7F)

    val encryptDatabase: Preference<Boolean> = preferenceStore.getBoolean(Preference.appStateKey("encrypt_database"), false)

    val sqlPassword: Preference<String> = preferenceStore.getString(Preference.appStateKey("sql_password"), "")

    val passwordProtectDownloads: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.privateKey("password_protect_downloads"),
        false,
    )

    val encryptionType: Preference<EncryptionType> = preferenceStore.getEnum("encryption_type", EncryptionType.AES_256)

    val cbzPassword: Preference<String> = preferenceStore.getString(Preference.appStateKey("cbz_password"), "")

    /** Salted PBKDF2 hash of the app-lock PIN; empty means no PIN lock. */
    val pinLockHash: Preference<String> = preferenceStore.getString(
        Preference.privateKey("pin_lock_hash"),
        "",
    )

    /** Epoch millis until which PIN entry is locked out after wrong tries. */
    val pinLockoutUntil: Preference<Long> = preferenceStore.getLong(
        Preference.appStateKey("pin_lockout_until"),
        0,
    )
    // SY <--

    /**
     * For app lock. Will be set when there is a pending timed lock.
     * Otherwise, this pref should be deleted.
     */
    val lastAppClosed: Preference<Long> = preferenceStore.getLong(
        Preference.appStateKey("last_app_closed"),
        0,
    )

    enum class SecureScreenMode(val titleRes: StringResource) {
        ALWAYS(MR.strings.lock_always),
        INCOGNITO(MR.strings.pref_incognito_mode),
        NEVER(MR.strings.lock_never),
    }

    companion object {
        /**
         * Security settings that describe this device's lock, not a portable
         * choice. They must never sync (a device without a credential
         * silently turning its lock off would switch the lock off everywhere,
         * P10-201) and only ride in a backup that includes private settings.
         */
        val DEVICE_SPECIFIC_KEYS = setOf(
            "use_biometric_lock",
            "lock_app_after",
            "secure_screen",
            "secure_screen_v2",
            "hide_notification_content",
            "encryption_type",
            "biometric_time_ranges",
            "biometric_days",
        )
    }

    // SY -->
    enum class EncryptionType(val titleRes: StringResource) {
        AES_256(SYMR.strings.aes_256),
        AES_128(SYMR.strings.aes_128),
        ZIP_STANDARD(SYMR.strings.standard_zip_encryption),
    }
    // SY <--
}
