package eu.kanade.domain.base

import android.content.Context
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.i18n.MR

@Inject
@SingleIn(AppScope::class)
class BasePreferences(
    val context: Context,
    preferenceStore: PreferenceStore,
) {

    val downloadedOnly: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("pref_downloaded_only"),
        false,
    )

    val incognitoMode: Preference<Boolean> = preferenceStore.getBoolean(Preference.appStateKey("incognito_mode"), false)

    val extensionInstaller: ExtensionInstallerPreference = ExtensionInstallerPreference(context, preferenceStore)

    val shownOnboardingFlow: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("onboarding_complete"),
        false,
    )

    /** Version code whose What's New dialog still has to be shown (P22-ONB-03). */
    val whatsNewPendingVersion: Preference<Int> = preferenceStore.getInt(
        Preference.appStateKey("whatsnew_pending_version"),
        0,
    )

    enum class ExtensionInstaller(val titleRes: StringResource, val requiresSystemPermission: Boolean) {
        LEGACY(MR.strings.ext_installer_legacy, true),
        PACKAGEINSTALLER(MR.strings.ext_installer_packageinstaller, true),
        SHIZUKU(MR.strings.ext_installer_shizuku, false),
        PRIVATE(MR.strings.ext_installer_private, false),
    }

    val highQualityRenderer: Preference<Boolean> = preferenceStore.getBoolean("pref_high_quality_renderer_key", false)

    val installationId: Preference<String> = preferenceStore.getString(Preference.appStateKey("installation_id"), "")

    val skippedAppUpdate: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("skipped_app_update"),
        "",
    )

    // SY -->

    /** Automatically check GitHub for a newer TachiRust. */
    val autoCheckAppUpdate: Preference<Boolean> = preferenceStore.getBoolean(
        "auto_check_app_update",
        true,
    )

    val lastAppUpdateCheck: Preference<Long> = preferenceStore.getLong(
        Preference.appStateKey("last_app_update_check"),
        0,
    )

    /**
     * Background update work (app update check and extension auto-update,
     * including silent installs) only runs on an unmetered network, so it
     * never spends the user's data quota. Manual checks/updates are not
     * gated. On by default: spending quota unasked was the bug.
     */
    val updatesUnmeteredOnly: Preference<Boolean> = preferenceStore.getBoolean(
        "updates_unmetered_only",
        true,
    )

    /**
     * Battery-saving update mode, off by default. When on, background
     * update checks run less often and extension auto-update additionally
     * waits until the device is charging.
     */
    val batterySaverUpdates: Preference<Boolean> = preferenceStore.getBoolean(
        "battery_saver_updates",
        false,
    )

    /** One-button power-saving profile; see PowerSavingMode. */
    val powerSavingMode: Preference<Boolean> = preferenceStore.getBoolean(
        "power_saving_mode",
        false,
    )

    /** Settings as they were before power-saving mode was switched on. */
    val powerSavingSnapshot: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("power_saving_snapshot"),
        "",
    )

    /** One-button data-saving profile; see DataSavingMode. */
    val dataSavingMode: Preference<Boolean> = preferenceStore.getBoolean(
        "data_saving_mode",
        false,
    )

    /** Settings as they were before data-saving mode was switched on. */
    val dataSavingSnapshot: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("data_saving_snapshot"),
        "",
    )
    // SY <--
}
