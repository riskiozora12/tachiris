package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import eu.kanade.domain.base.DataSavingMode
import eu.kanade.domain.base.PowerSavingMode
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.widget.CustomWallpaperPhotoWidget
import kotlinx.serialization.Serializable
import mihon.app.di.appGraph
import mihon.core.navigation.ExtensionStoresRoute
import mihon.core.navigation.LocalNavigator
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * SY-specific file
 *
 * One home for the features TachiRust adds on top of the base app, so they
 * are not scattered through Appearance, Advanced and About.
 */
@Serializable
data object SettingsTachiRustScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = SYMR.strings.pref_category_tachirust

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val navigator = LocalNavigator.current
        val graph = remember { context.appGraph }
        val uiPreferences = remember { graph.uiPreferences }
        val basePreferences = remember { graph.basePreferences }

        return listOf(
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_category_theme),
                preferenceItems = listOf(
                    Preference.PreferenceItem.CustomPreference(
                        title = stringResource(SYMR.strings.wallpaper_photo_title),
                    ) {
                        CustomWallpaperPhotoWidget(uiPreferences = uiPreferences)
                    },
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(SYMR.strings.tachirust_saving_group),
                preferenceItems = listOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = basePreferences.dataSavingMode,
                        title = stringResource(SYMR.strings.data_saving_mode),
                        subtitle = stringResource(SYMR.strings.data_saving_mode_summary),
                        onValueChanged = { enabled ->
                            DataSavingMode.setEnabled(
                                enabled = enabled,
                                base = basePreferences,
                                source = graph.sourcePreferences,
                                library = graph.libraryPreferences,
                                download = graph.downloadPreferences,
                                ui = uiPreferences,
                            )
                            eu.kanade.tachiyomi.extension.ExtensionAutoUpdateWorker.setupTask(context)
                            eu.kanade.tachiyomi.data.library.LibraryUpdateWorker.setupTask(context)
                            // setEnabled already wrote the preference.
                            false
                        },
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = basePreferences.powerSavingMode,
                        title = stringResource(SYMR.strings.power_saving_mode),
                        subtitle = stringResource(SYMR.strings.power_saving_mode_summary),
                        onValueChanged = { enabled ->
                            PowerSavingMode.setEnabled(
                                enabled = enabled,
                                base = basePreferences,
                                source = graph.sourcePreferences,
                                library = graph.libraryPreferences,
                                download = graph.downloadPreferences,
                                ui = uiPreferences,
                            )
                            eu.kanade.tachiyomi.extension.ExtensionAutoUpdateWorker.setupTask(context)
                            eu.kanade.tachiyomi.data.library.LibraryUpdateWorker.setupTask(context)
                            false
                        },
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = basePreferences.batterySaverUpdates,
                        title = stringResource(SYMR.strings.battery_saver_updates),
                        subtitle = stringResource(SYMR.strings.battery_saver_updates_summary),
                        onValueChanged = { enabled ->
                            basePreferences.batterySaverUpdates.set(enabled)
                            eu.kanade.tachiyomi.extension.ExtensionAutoUpdateWorker.setupTask(context)
                            false
                        },
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = basePreferences.updatesUnmeteredOnly,
                        title = stringResource(SYMR.strings.updates_unmetered_only),
                        subtitle = stringResource(SYMR.strings.updates_unmetered_only_summary),
                        onValueChanged = { enabled ->
                            basePreferences.updatesUnmeteredOnly.set(enabled)
                            eu.kanade.tachiyomi.extension.ExtensionAutoUpdateWorker.setupTask(context)
                            false
                        },
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.lightDecodeToScreen,
                        title = stringResource(SYMR.strings.light_decode),
                        subtitle = stringResource(SYMR.strings.light_decode_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.lightPreloadTwoPages,
                        title = stringResource(SYMR.strings.light_preload),
                        subtitle = stringResource(SYMR.strings.light_preload_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.lightSmallCoverCache,
                        title = stringResource(SYMR.strings.light_cover_cache),
                        subtitle = stringResource(SYMR.strings.light_cover_cache_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.lightAnimationsOff,
                        title = stringResource(SYMR.strings.light_animations_off),
                        subtitle = stringResource(SYMR.strings.light_animations_off_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = basePreferences.autoCheckAppUpdate,
                        title = stringResource(SYMR.strings.app_auto_check_update),
                        subtitle = stringResource(SYMR.strings.app_auto_check_update_summary),
                    ),
                ),
            ),
            SettingsAdvancedScreen.getDataSaverGroup(),
            SettingsAppearanceScreen.getForkGroup(uiPreferences = uiPreferences),
            SettingsAppearanceScreen.getNavbarGroup(uiPreferences = uiPreferences),
            Preference.PreferenceGroup(
                title = stringResource(SYMR.strings.tachirust_features_group),
                preferenceItems = listOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(SYMR.strings.tachirust_extension_stores),
                        subtitle = stringResource(SYMR.strings.tachirust_extension_stores_summary),
                        onClick = { navigator.push(ExtensionStoresRoute) },
                    ),
                ),
            ),
        )
    }
}
