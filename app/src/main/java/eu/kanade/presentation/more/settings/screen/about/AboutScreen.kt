package eu.kanade.presentation.more.settings.screen.about

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.LogoHeader
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.util.rememberIs24HourSystem
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.lang.toDateTimestampString
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.isPreviewBuildType
import eu.kanade.tachiyomi.util.system.toast
import exh.syDebugVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.core.navigation.LocalBackButtonVisibility
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.NewUpdateRoute
import mihon.core.navigation.OpenSourceLicensesRoute
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Public
import mihon.icons.simpleicons.Discord
import mihon.icons.simpleicons.Facebook
import mihon.icons.simpleicons.Github
import mihon.icons.simpleicons.Reddit
import mihon.icons.simpleicons.SimpleIcons
import mihon.icons.simpleicons.X
import tachiyomi.core.common.Constants
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.LinkIcon
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import java.util.Locale
import kotlin.time.Instant

@Composable
fun AboutScreen() {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val backVisibility = LocalBackButtonVisibility.current
    val navigator = LocalNavigator.current
    var isCheckingUpdates by remember { mutableStateOf(false) }
    val crashLogUtil = remember { context.appGraph.crashLogUtil }
    val is24HourSystem = rememberIs24HourSystem()

    // SY -->
    var showWhatsNewDialog by remember { mutableStateOf(false) }
    val basePreferences = remember { context.appGraph.basePreferences }
    var autoCheckUpdate by remember { mutableStateOf(basePreferences.autoCheckAppUpdate.get()) }
    var updatesUnmeteredOnly by remember { mutableStateOf(basePreferences.updatesUnmeteredOnly.get()) }
    var batterySaverUpdates by remember { mutableStateOf(basePreferences.batterySaverUpdates.get()) }
    var powerSavingMode by remember { mutableStateOf(basePreferences.powerSavingMode.get()) }
    var dataSavingMode by remember { mutableStateOf(basePreferences.dataSavingMode.get()) }
    // SY <--

    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(MR.strings.pref_category_about),
                navigateUp = {
                    navigator.pop()
                    Unit
                }.takeIf { backVisibility },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        ScrollbarLazyColumn(
            contentPadding = contentPadding,
        ) {
            item {
                LogoHeader(
                    iconPadding = PaddingValues(vertical = 56.dp),
                )
            }

            item {
                TextPreferenceWidget(
                    title = stringResource(MR.strings.version),
                    // Keyed on the system 12/24h setting, which can change while the app is backgrounded.
                    // Date/time prefs only change in Appearance, which recreates this screen on return.
                    subtitle = remember(is24HourSystem) {
                        getVersionName(buildTime = getFormattedBuildTime(context))
                    },
                    onPreferenceClick = {
                        val deviceInfo = crashLogUtil.getDebugInfo()
                        context.copyToClipboard("Debug information", deviceInfo)
                    },
                )
            }

            item {
                TextPreferenceWidget(
                    title = stringResource(MR.strings.whats_new),
                    onPreferenceClick = { showWhatsNewDialog = true },
                )
            }

            // SY -->
            item {
                TextPreferenceWidget(
                    title = stringResource(MR.strings.check_for_updates),
                    widget = {
                        AnimatedVisibility(visible = isCheckingUpdates) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 3.dp,
                            )
                        }
                    },
                    onPreferenceClick = {
                        if (!isCheckingUpdates) {
                            scope.launch {
                                isCheckingUpdates = true

                                checkVersion(
                                    context = context,
                                    onAvailableUpdate = { update ->
                                        val updateRoute = NewUpdateRoute(
                                            versionName = update.version,
                                            changelogInfo = update.info,
                                            releaseLink = update.releaseLink,
                                            downloadLink = update.downloadLink,
                                            downloadDigest = update.downloadDigest,
                                            downloadSize = update.downloadSize,
                                        )
                                        navigator.push(updateRoute)
                                    },
                                    onFinish = {
                                        isCheckingUpdates = false
                                    },
                                )
                            }
                        }
                    },
                )
            }
            // SY <--

            // SY -->
            item {
                SwitchPreferenceWidget(
                    title = stringResource(SYMR.strings.app_auto_check_update),
                    subtitle = stringResource(SYMR.strings.app_auto_check_update_summary),
                    checked = autoCheckUpdate,
                    onCheckedChanged = {
                        autoCheckUpdate = it
                        basePreferences.autoCheckAppUpdate.set(it)
                    },
                )
            }

            item {
                SwitchPreferenceWidget(
                    title = stringResource(SYMR.strings.updates_unmetered_only),
                    subtitle = stringResource(SYMR.strings.updates_unmetered_only_summary),
                    checked = updatesUnmeteredOnly,
                    onCheckedChanged = {
                        updatesUnmeteredOnly = it
                        basePreferences.updatesUnmeteredOnly.set(it)
                        // The extension worker's network constraint is part
                        // of its schedule; re-enqueue so it applies now.
                        eu.kanade.tachiyomi.extension.ExtensionAutoUpdateWorker.setupTask(context)
                    },
                )
            }

            item {
                SwitchPreferenceWidget(
                    title = stringResource(SYMR.strings.power_saving_mode),
                    subtitle = stringResource(SYMR.strings.power_saving_mode_summary),
                    checked = powerSavingMode,
                    onCheckedChanged = {
                        powerSavingMode = it
                        eu.kanade.domain.base.PowerSavingMode.setEnabled(
                            enabled = it,
                            base = basePreferences,
                            source = context.appGraph.sourcePreferences,
                            library = context.appGraph.libraryPreferences,
                            download = context.appGraph.downloadPreferences,
                            ui = context.appGraph.uiPreferences,
                        )
                        // Keep the neighbouring switches honest after the profile flips them.
                        autoCheckUpdate = basePreferences.autoCheckAppUpdate.get()
                        updatesUnmeteredOnly = basePreferences.updatesUnmeteredOnly.get()
                        batterySaverUpdates = basePreferences.batterySaverUpdates.get()
                        eu.kanade.tachiyomi.extension.ExtensionAutoUpdateWorker.setupTask(context)
                        eu.kanade.tachiyomi.data.library.LibraryUpdateWorker.setupTask(context)
                    },
                )
            }

            item {
                SwitchPreferenceWidget(
                    title = stringResource(SYMR.strings.data_saving_mode),
                    subtitle = stringResource(SYMR.strings.data_saving_mode_summary),
                    checked = dataSavingMode,
                    onCheckedChanged = {
                        dataSavingMode = it
                        eu.kanade.domain.base.DataSavingMode.setEnabled(
                            enabled = it,
                            base = basePreferences,
                            source = context.appGraph.sourcePreferences,
                            library = context.appGraph.libraryPreferences,
                            download = context.appGraph.downloadPreferences,
                            ui = context.appGraph.uiPreferences,
                        )
                        autoCheckUpdate = basePreferences.autoCheckAppUpdate.get()
                        updatesUnmeteredOnly = basePreferences.updatesUnmeteredOnly.get()
                        eu.kanade.tachiyomi.extension.ExtensionAutoUpdateWorker.setupTask(context)
                        eu.kanade.tachiyomi.data.library.LibraryUpdateWorker.setupTask(context)
                    },
                )
            }

            item {
                SwitchPreferenceWidget(
                    title = stringResource(SYMR.strings.battery_saver_updates),
                    subtitle = stringResource(SYMR.strings.battery_saver_updates_summary),
                    checked = batterySaverUpdates,
                    onCheckedChanged = {
                        batterySaverUpdates = it
                        basePreferences.batterySaverUpdates.set(it)
                        eu.kanade.tachiyomi.extension.ExtensionAutoUpdateWorker.setupTask(context)
                    },
                )
            }

            item {
                TextPreferenceWidget(
                    title = "GitHub",
                    subtitle = "github.com/riskiozora12/tachiris",
                    onPreferenceClick = {
                        uriHandler.openUri("https://github.com/riskiozora12/tachiris")
                    },
                )
            }

            item {
                TextPreferenceWidget(
                    title = "Saweria",
                    subtitle = "saweria.co/Riskiozora",
                    onPreferenceClick = {
                        uriHandler.openUri("https://saweria.co/Riskiozora")
                    },
                )
            }
            // SY <--

            item {
                TextPreferenceWidget(
                    title = stringResource(MR.strings.licenses),
                    onPreferenceClick = { navigator.push(OpenSourceLicensesRoute) },
                )
            }
        }
    }

    // SY -->
    if (showWhatsNewDialog) {
        WhatsNewDialog(onDismissRequest = { showWhatsNewDialog = false })
    }
    // SY <--
}

// SY -->

/**
 * Checks our GitHub release for a newer TachiRust and prompts when found.
 */
private suspend fun checkVersion(
    context: Context,
    onAvailableUpdate: (eu.kanade.tachiyomi.data.updater.TachiRisUpdateChecker.Update) -> Unit,
    onFinish: () -> Unit,
) {
    withContext(Dispatchers.Main) {
        try {
            when (val result = context.appGraph.tachirisUpdateChecker.checkWithResult(force = true)) {
                is eu.kanade.tachiyomi.data.updater.TachiRisUpdateChecker.Result.Available ->
                    onAvailableUpdate(result.update)
                // A failed check is not "no new updates": say so, so the
                // user knows to retry instead of believing they are current.
                eu.kanade.tachiyomi.data.updater.TachiRisUpdateChecker.Result.Failed ->
                    context.toast(SYMR.strings.app_update_check_failed)
                else -> context.toast(MR.strings.update_check_no_new_updates)
            }
        } catch (e: Exception) {
            // IDN-02: localized failure, detail only in the log.
            context.toast(SYMR.strings.app_update_check_failed)
            logcat(LogPriority.ERROR, e)
        } finally {
            onFinish()
        }
    }
}
// SY <--

fun getVersionName(buildTime: String?): String {
    return when {
        BuildConfig.DEBUG -> {
            "Debug ${BuildConfig.COMMIT_SHA}".let {
                if (buildTime != null) {
                    "$it ($buildTime)"
                } else {
                    it
                }
            }
        }
        // SY -->
        isPreviewBuildType -> {
            "Preview r$syDebugVersion".let {
                if (buildTime != null) {
                    "$it (${BuildConfig.COMMIT_SHA}, $buildTime)"
                } else {
                    "$it (${BuildConfig.COMMIT_SHA})"
                }
            }
        }
        // SY <--
        else -> {
            /* SY --> */ "Stable ${BuildConfig.VERSION_NAME}" /* SY <-- */.let {
                if (buildTime != null) {
                    "$it ($buildTime)"
                } else {
                    it
                }
            }
        }
    }
}

internal fun getFormattedBuildTime(context: Context): String {
    return try {
        val uiPreferences = context.appGraph.uiPreferences
        Instant.parse(BuildConfig.BUILD_TIME)
            .toLocalDateTime(TimeZone.currentSystemDefault())
            .toDateTimestampString(
                UiPreferences.dateTimeFormat(
                    uiPreferences.dateFormat.get(),
                    uiPreferences.timeFormat.get(),
                    Locale.getDefault(),
                    DateFormat.is24HourFormat(context),
                ),
            )
    } catch (_: Exception) {
        BuildConfig.BUILD_TIME
    }
}
