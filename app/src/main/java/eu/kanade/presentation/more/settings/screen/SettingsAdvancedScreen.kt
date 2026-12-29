package eu.kanade.presentation.more.settings.screen

import android.annotation.SuppressLint
import android.content.Intent
import android.provider.Settings
import android.text.format.DateUtils
import android.text.format.Formatter
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.core.text.HtmlCompat
import androidx.fragment.app.FragmentActivity
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.service.SourcePreferences.DataSaver
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.normalizeDirName
import eu.kanade.tachiyomi.data.maintenance.DatabaseMaintenanceWorker
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.network.PREF_DOH_360
import eu.kanade.tachiyomi.network.PREF_DOH_ADGUARD
import eu.kanade.tachiyomi.network.PREF_DOH_ALIDNS
import eu.kanade.tachiyomi.network.PREF_DOH_CLOUDFLARE
import eu.kanade.tachiyomi.network.PREF_DOH_CONTROLD
import eu.kanade.tachiyomi.network.PREF_DOH_DNSPOD
import eu.kanade.tachiyomi.network.PREF_DOH_GOOGLE
import eu.kanade.tachiyomi.network.PREF_DOH_MULLVAD
import eu.kanade.tachiyomi.network.PREF_DOH_NJALLA
import eu.kanade.tachiyomi.network.PREF_DOH_QUAD101
import eu.kanade.tachiyomi.network.PREF_DOH_QUAD9
import eu.kanade.tachiyomi.network.PREF_DOH_SHECAN
import eu.kanade.tachiyomi.source.AndroidSourceManager
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.authenticate
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import eu.kanade.tachiyomi.util.system.isPreviewBuildType
import eu.kanade.tachiyomi.util.system.isShizukuInstalled
import eu.kanade.tachiyomi.util.system.powerManager
import eu.kanade.tachiyomi.util.system.setDefaultSettings
import eu.kanade.tachiyomi.util.system.startActivityOrToast
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.workManager
import exh.log.EHLogLevel
import exh.source.BlacklistedSources
import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import exh.util.toAnnotatedString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.core.navigation.ClearDatabaseRoute
import mihon.core.navigation.DebugInfoRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.OnboardingRoute
import mihon.core.navigation.SettingsDebugRoute
import okhttp3.Headers
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import java.io.File

@Serializable
data object SettingsAdvancedScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_advanced

    @Composable
    override fun getPreferences(): List<Preference> {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        val navigator = LocalNavigator.current

        val graph = remember { context.appGraph }
        val basePreferences = remember { graph.basePreferences }
        val networkPreferences = remember { graph.networkPreferences }
        val libraryPreferences = remember { graph.libraryPreferences }
        val crashLogUtil = remember { graph.crashLogUtil }

        return listOf(
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_dump_crash_logs),
                subtitle = stringResource(MR.strings.pref_dump_crash_logs_summary),
                onClick = {
                    scope.launch {
                        crashLogUtil.dumpLogs()
                    }
                },
            ),
            // SY -->
            // Shown in every build type: a restored verbose_logging=true
            // used to keep logging headers with no way to turn it off in
            // release (P10-802).
            Preference.PreferenceItem.SwitchPreference(
                preference = networkPreferences.verboseLogging,
                title = stringResource(MR.strings.pref_verbose_logging),
                subtitle = stringResource(MR.strings.pref_verbose_logging_summary),
                onValueChanged = {
                    context.toast(MR.strings.requires_app_restart)
                    true
                },
            ),
            // SY <--
            Preference.PreferenceItem.SwitchPreference(
                preference = networkPreferences.redactSensitiveHeaders,
                title = stringResource(MR.strings.pref_redact_sensitive_headers),
                subtitle = stringResource(MR.strings.pref_redact_sensitive_headers_summary),
                onValueChanged = {
                    context.toast(MR.strings.requires_app_restart)
                    true
                },
                // SY -->
                // Headers are only logged in debug builds
                visible = BuildConfig.DEBUG,
                // SY <--
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_debug_info),
                onClick = { navigator.push(DebugInfoRoute) },
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_onboarding_guide),
                onClick = { navigator.push(OnboardingRoute) },
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_manage_notifications),
                onClick = {
                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                    context.startActivityOrToast(intent)
                },
            ),
            getBackgroundActivityGroup(),
            getDataGroup(),
            // SY -->
            // Item 4/P4: DB health — size report, manual run, retention rules with safe defaults.
            getDatabaseMaintenanceGroup(),
            // SY <--
            getNetworkGroup(networkPreferences = networkPreferences),
            getLibraryGroup(libraryPreferences = libraryPreferences),
            getReaderGroup(basePreferences = basePreferences),
            getExtensionsGroup(basePreferences = basePreferences),
            // SY -->
            // getDownloaderGroup(),
            getDataSaverGroup(),
            getDeveloperToolsGroup(),
            // SY <--
        )
    }

    @Composable
    private fun getBackgroundActivityGroup(): Preference.PreferenceGroup {
        val context = LocalContext.current
        val uriHandler = LocalUriHandler.current

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.label_background_activity),
            preferenceItems = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_disable_battery_optimization),
                    subtitle = stringResource(MR.strings.pref_disable_battery_optimization_summary),
                    onClick = {
                        val packageName: String = context.packageName
                        if (!context.powerManager.isIgnoringBatteryOptimizations(packageName)) {
                            @SuppressLint("BatteryLife")
                            val intent = Intent().apply {
                                action = Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
                                data = "package:$packageName".toUri()
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivityOrToast(
                                intent,
                                MR.strings.battery_optimization_setting_activity_not_found,
                            )
                        } else {
                            context.toast(MR.strings.battery_optimization_disabled)
                        }
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = "Don't kill my app!",
                    subtitle = stringResource(MR.strings.about_dont_kill_my_app),
                    onClick = { uriHandler.openUri("https://dontkillmyapp.com/") },
                ),
            ),
        )
    }

    @Composable
    private fun getDataGroup(): Preference.PreferenceGroup {
        val context = LocalContext.current
        val navigator = LocalNavigator.current

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.label_data),
            preferenceItems = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_invalidate_download_cache),
                    subtitle = stringResource(MR.strings.pref_invalidate_download_cache_summary),
                    onClick = {
                        context.appGraph.downloadCache.invalidateCache()
                        context.toast(MR.strings.download_cache_invalidated)
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_clear_database),
                    subtitle = stringResource(MR.strings.pref_clear_database_summary),
                    onClick = { navigator.push(ClearDatabaseRoute) },
                ),
            ),
        )
    }

    // SY -->
    // Item 4/P4: database health. The user asked to SEE the database size and the before/after of
    // maintenance — both live here, next to the retention rules, so everything about the database
    // is one place. The size is measured with PRAGMA page_size × page_count on Dispatchers.IO.
    @Composable
    private fun getDatabaseMaintenanceGroup(): Preference.PreferenceGroup {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val maintenancePreferences = remember { context.appGraph.maintenancePreferences }
        val databaseMaintenance = remember { context.appGraph.databaseMaintenance }

        var refreshKey by remember { mutableStateOf(0) }
        var sizeBytes by remember { mutableStateOf<Long?>(null) }
        var lastRunAtMs by remember { mutableStateOf(0L) }
        var sizeBefore by remember { mutableStateOf(-1L) }
        var sizeAfter by remember { mutableStateOf(-1L) }
        var vacuumed by remember { mutableStateOf(false) }
        var historyTrimmed by remember { mutableStateOf(0L) }
        var mangaRemoved by remember { mutableStateOf(0L) }
        var removalsTrimmed by remember { mutableStateOf(0L) }
        var showConfirmation by rememberSaveable { mutableStateOf(false) }

        LaunchedEffect(refreshKey) {
            withContext(Dispatchers.IO) {
                sizeBytes = runCatching { databaseMaintenance.databaseBytes() }.getOrNull()
                lastRunAtMs = maintenancePreferences.lastRunAtMs.get()
                sizeBefore = maintenancePreferences.lastSizeBeforeBytes.get()
                sizeAfter = maintenancePreferences.lastSizeAfterBytes.get()
                vacuumed = maintenancePreferences.lastVacuumed.get()
                historyTrimmed = maintenancePreferences.lastHistoryTrimmed.get()
                mangaRemoved = maintenancePreferences.lastMangaRemoved.get()
                removalsTrimmed = maintenancePreferences.lastRemovalsTrimmed.get()
            }
        }

        val lastRunText = when {
            lastRunAtMs == 0L -> stringResource(MR.strings.db_maintenance_last_run_never)
            vacuumed && sizeBefore >= 0 && sizeAfter >= 0 -> stringResource(
                MR.strings.db_maintenance_last_run,
                DateUtils.getRelativeTimeSpanString(lastRunAtMs).toString(),
                Formatter.formatShortFileSize(context, sizeBefore),
                Formatter.formatShortFileSize(context, sizeAfter),
                Formatter.formatShortFileSize(context, (sizeBefore - sizeAfter).coerceAtLeast(0)),
            )
            else -> stringResource(
                MR.strings.db_maintenance_last_run_no_vacuum,
                DateUtils.getRelativeTimeSpanString(lastRunAtMs).toString(),
                historyTrimmed,
                mangaRemoved,
                removalsTrimmed,
            )
        }

        if (showConfirmation) {
            AlertDialog(
                onDismissRequest = { showConfirmation = false },
                title = { Text(text = stringResource(MR.strings.db_maintenance_confirm_title)) },
                text = { Text(text = stringResource(MR.strings.db_maintenance_confirm_text)) },
                dismissButton = {
                    TextButton(onClick = { showConfirmation = false }) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showConfirmation = false
                            DatabaseMaintenanceWorker.runNow(context)
                            context.toast(MR.strings.db_maintenance_started)
                            // The run finishes in the background; poll the report for a while so
                            // the before/after numbers land on this screen without a re-entry.
                            scope.launch {
                                repeat(10) {
                                    delay(15_000)
                                    refreshKey++
                                }
                            }
                        },
                    ) {
                        Text(text = stringResource(MR.strings.action_ok))
                    }
                },
            )
        }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.label_db_maintenance),
            preferenceItems = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(
                        MR.strings.db_maintenance_current_size,
                        sizeBytes?.let { bytes -> Formatter.formatShortFileSize(context, bytes) } ?: "…",
                    ),
                    subtitle = lastRunText,
                    onClick = { refreshKey++ },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.db_maintenance_run_now),
                    subtitle = stringResource(MR.strings.db_maintenance_run_now_summary),
                    onClick = { showConfirmation = true },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = maintenancePreferences.autoEnabled,
                    title = stringResource(MR.strings.db_maintenance_auto),
                    subtitle = stringResource(MR.strings.db_maintenance_auto_summary),
                    onValueChanged = {
                        DatabaseMaintenanceWorker.setupTask(context)
                        true
                    },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = maintenancePreferences.autoIntervalDays,
                    title = stringResource(MR.strings.db_maintenance_auto_interval),
                    entries = mapOf(
                        7 to stringResource(MR.strings.db_maintenance_days_7),
                        14 to stringResource(MR.strings.db_maintenance_days_14),
                        30 to stringResource(MR.strings.db_maintenance_days_30),
                    ),
                    onValueChanged = {
                        DatabaseMaintenanceWorker.setupTask(context)
                        true
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = maintenancePreferences.autoVacuumEnabled,
                    title = stringResource(MR.strings.db_maintenance_vacuum),
                    subtitle = stringResource(MR.strings.db_maintenance_vacuum_summary),
                    onValueChanged = { true },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = maintenancePreferences.trimHistory,
                    title = stringResource(MR.strings.retention_trim_history),
                    subtitle = stringResource(MR.strings.retention_trim_history_summary),
                    onValueChanged = { true },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = maintenancePreferences.trimHistoryDays,
                    title = stringResource(MR.strings.retention_history_window),
                    entries = mapOf(
                        90 to stringResource(MR.strings.retention_days_90),
                        180 to stringResource(MR.strings.retention_days_180),
                        365 to stringResource(MR.strings.retention_days_365),
                        730 to stringResource(MR.strings.retention_days_730),
                    ),
                    onValueChanged = { true },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = maintenancePreferences.trimNonLibraryManga,
                    title = stringResource(MR.strings.retention_trim_non_library),
                    subtitle = stringResource(MR.strings.retention_trim_non_library_summary),
                    onValueChanged = { true },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = maintenancePreferences.trimNonLibraryMangaDays,
                    title = stringResource(MR.strings.retention_non_library_window),
                    entries = mapOf(
                        90 to stringResource(MR.strings.retention_days_90),
                        180 to stringResource(MR.strings.retention_days_180),
                        365 to stringResource(MR.strings.retention_days_365),
                    ),
                    onValueChanged = { true },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = maintenancePreferences.trimLibraryRemovals,
                    title = stringResource(MR.strings.retention_trim_removal_log),
                    subtitle = stringResource(MR.strings.retention_trim_removal_log_summary),
                    onValueChanged = { true },
                ),
            ),
        )
    }
    // SY <--

    @Composable
    private fun getNetworkGroup(
        networkPreferences: NetworkPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        val networkHelper = remember { context.appGraph.networkHelper }

        val userAgentPref = networkPreferences.defaultUserAgent
        val userAgent by userAgentPref.collectAsState()

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.label_network),
            preferenceItems = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_clear_cookies),
                    onClick = {
                        networkHelper.evictHttpCache() // P26-305
                        networkHelper.cookieJar.removeAll {
                            context.toast(MR.strings.cookies_cleared) // P26-304
                        }
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_clear_webview_data),
                    onClick = {
                        try {
                            // SY -->
                            // Destroy the temporary WebView, and do not
                            // delete app_webview under a live WebView:
                            // the clear calls above are the supported
                            // way to drop its data.
                            val webView = WebView(context)
                            try {
                                webView.setDefaultSettings()
                                webView.clearCache(true)
                                webView.clearFormData()
                                webView.clearHistory()
                                webView.clearSslPreferences()
                            } finally {
                                webView.destroy()
                            }
                            WebStorage.getInstance().deleteAllData()
                            context.toast(MR.strings.webview_data_deleted)
                            // SY <--
                        } catch (e: Throwable) {
                            logcat(LogPriority.ERROR, e)
                            context.toast(MR.strings.cache_delete_error)
                        }
                    },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = networkPreferences.dohProvider,
                    entries = mapOf(
                        -1 to stringResource(MR.strings.disabled),
                        PREF_DOH_CLOUDFLARE to "Cloudflare",
                        PREF_DOH_GOOGLE to "Google",
                        PREF_DOH_ADGUARD to "AdGuard",
                        PREF_DOH_QUAD9 to "Quad9",
                        PREF_DOH_ALIDNS to "AliDNS",
                        PREF_DOH_DNSPOD to "DNSPod",
                        PREF_DOH_360 to "360",
                        PREF_DOH_QUAD101 to "Quad 101",
                        PREF_DOH_MULLVAD to "Mullvad",
                        PREF_DOH_CONTROLD to "Control D",
                        PREF_DOH_NJALLA to "Njalla",
                        PREF_DOH_SHECAN to "Shecan",
                    ),
                    title = stringResource(MR.strings.pref_dns_over_https),
                    subtitleProvider = { v, e -> e[v] + "\n" + stringResource(MR.strings.pref_dns_over_https_summary) },
                    onValueChanged = {
                        context.toast(MR.strings.requires_app_restart)
                        true
                    },
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = userAgentPref,
                    title = stringResource(MR.strings.pref_user_agent_string),
                    onValueChanged = {
                        try {
                            // OkHttp checks for valid values internally
                            Headers.Builder().add("User-Agent", it)
                            context.toast(MR.strings.requires_app_restart)
                        } catch (_: IllegalArgumentException) {
                            context.toast(MR.strings.error_user_agent_string_invalid)
                            return@EditTextPreference false
                        }
                        true
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_reset_user_agent_string),
                    visible = remember(userAgent) { userAgent != userAgentPref.defaultValue() },
                    onClick = {
                        userAgentPref.delete()
                        context.toast(MR.strings.requires_app_restart)
                    },
                ),
            ),
        )
    }

    @Composable
    private fun getLibraryGroup(
        libraryPreferences: LibraryPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.label_library),
            preferenceItems = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_reset_viewer_flags),
                    subtitle = stringResource(MR.strings.pref_reset_viewer_flags_summary),
                    onClick = {
                        /* SY --> */ context.appGraph.appScope.launch /* SY <-- */ {
                            val success = context.appGraph.resetViewerFlags.await()
                            val message = if (success) {
                                MR.strings.pref_reset_viewer_flags_success
                            } else {
                                MR.strings.pref_reset_viewer_flags_error
                            }
                            /* SY --> */ withContext(Dispatchers.Main) { context.toast(message) } /* SY <-- */
                        }
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.updateMangaTitles,
                    title = stringResource(MR.strings.pref_update_library_manga_titles),
                    subtitle = stringResource(MR.strings.pref_update_library_manga_titles_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.disallowNonAsciiFilenames,
                    title = stringResource(MR.strings.pref_disallow_non_ascii_filenames),
                    subtitle = stringResource(MR.strings.pref_disallow_non_ascii_filenames_details),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.enableChapterNameHash,
                    title = stringResource(MR.strings.pref_enable_chapter_name_hash),
                    subtitle = stringResource(MR.strings.pref_enable_chapter_name_hash_details),
                ),
            ),
        )
    }

    @Composable
    private fun getReaderGroup(
        basePreferences: BasePreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_reader),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = basePreferences.highQualityRenderer,
                    title = stringResource(MR.strings.pref_high_quality_renderer),
                ),
            ),
        )
    }

    @Composable
    private fun getExtensionsGroup(
        basePreferences: BasePreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        val uriHandler = LocalUriHandler.current
        val extensionInstallerPref = basePreferences.extensionInstaller
        var shizukuMissing by rememberSaveable { mutableStateOf(false) }
        var revokeInstallApps by rememberSaveable { mutableStateOf(false) }
        var revokeTrustConfirm by rememberSaveable { mutableStateOf(false) }
        val trustExtension = remember { context.appGraph.trustExtension }

        if (shizukuMissing) {
            val dismiss = { shizukuMissing = false }
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text(text = stringResource(MR.strings.ext_installer_shizuku)) },
                text = { Text(text = stringResource(MR.strings.ext_installer_shizuku_unavailable_dialog)) },
                dismissButton = {
                    TextButton(onClick = dismiss) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            dismiss()
                            uriHandler.openUri("https://shizuku.rikka.app/download")
                        },
                    ) {
                        Text(text = stringResource(MR.strings.action_ok))
                    }
                },
            )
        }
        if (revokeInstallApps) {
            // P22 D22-4: Android gives no API to revoke install-apps special
            // access, so point at the system screen when the chosen installer
            // no longer needs it but the grant is still held.
            val dismiss = { revokeInstallApps = false }
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text(text = stringResource(MR.strings.ext_installer_pref)) },
                text = {
                    Text(
                        text = "Installer ini tidak butuh izin memasang aplikasi. " +
                            "Izin itu masih aktif; cabut di Pengaturan sistem bila tidak diperlukan.",
                    )
                },
                dismissButton = {
                    TextButton(onClick = dismiss) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            dismiss()
                            context.startActivityOrToast(
                                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                                    .setData("package:${context.packageName}".toUri()),
                            )
                        },
                    ) {
                        Text(text = stringResource(MR.strings.action_ok))
                    }
                },
            )
        }
        if (revokeTrustConfirm) {
            val dismiss = { revokeTrustConfirm = false }
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text(text = stringResource(MR.strings.ext_revoke_trust)) },
                text = {
                    Text(
                        text = "Kepercayaan yang pernah diberikan ke ekstensi tidak dikenal akan dicabut. " +
                            "Ekstensi itu tidak akan dimuat lagi sampai dipercaya ulang. " +
                            "Ini tidak mencabut izin Android apa pun.",
                    )
                },
                dismissButton = {
                    TextButton(onClick = dismiss) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            dismiss()
                            trustExtension.revokeAll()
                            context.toast("Kepercayaan ekstensi tidak dikenal dicabut")
                        },
                    ) {
                        Text(text = stringResource(MR.strings.ext_revoke_trust))
                    }
                },
            )
        }
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.label_extensions),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = extensionInstallerPref,
                    entries = extensionInstallerPref.entries
                        .filter {
                            // TODO: allow private option in stable versions once URL handling is more fleshed out
                            if (/* SY --> */ isPreviewBuildType || isDebugBuildType /* SY <-- */) {
                                true
                            } else {
                                it != BasePreferences.ExtensionInstaller.PRIVATE
                            }
                        }
                        .associateWith { stringResource(it.titleRes) },
                    title = stringResource(MR.strings.ext_installer_pref),
                    onValueChanged = {
                        if (it == BasePreferences.ExtensionInstaller.SHIZUKU &&
                            !context.isShizukuInstalled
                        ) {
                            shizukuMissing = true
                            false
                        } else {
                            if (!it.requiresSystemPermission &&
                                context.packageManager.canRequestPackageInstalls()
                            ) {
                                revokeInstallApps = true
                            }
                            true
                        }
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.ext_revoke_trust),
                    // P22-IDN-04: this revokes trust, not an Android
                    // permission, and must not run on a stray tap.
                    onClick = { revokeTrustConfirm = true },
                ),
            ),
        )
    }

    // SY -->
    @Composable
    fun CleanupDownloadsDialog(
        onDismissRequest: () -> Unit,
        onCleanupDownloads: (removeOrphan: Boolean, removeRead: Boolean, removeNonFavorite: Boolean) -> Unit,
    ) {
        val context = LocalContext.current
        val options = remember { context.resources.getStringArray(R.array.clean_up_downloads).toList() }
        // Destructive options start unchecked: the user must opt in to deleting
        // read chapters and non-library entries instead of opting out.
        val selection = remember {
            mutableStateListOf<String>()
        }
        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = { Text(text = stringResource(SYMR.strings.clean_up_downloaded_chapters)) },
            text = {
                LazyColumn {
                    options.forEach { option ->
                        item {
                            LabeledCheckbox(
                                label = option,
                                // Every destructive option, orphaned downloads
                                // (index 0) included, starts unchecked: deleting
                                // whole manga folders must be opted into (P10-701).
                                checked = selection.contains(option),
                                onCheckedChange = {
                                    when (it) {
                                        true -> selection.add(option)
                                        false -> selection.remove(option)
                                    }
                                },
                            )
                        }
                    }
                }
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = true,
            ),
            confirmButton = {
                TextButton(
                    onClick = {
                        val removeOrphan = options[0] in selection
                        val removeRead = options[1] in selection
                        val removeNonFavorite = options[2] in selection
                        onCleanupDownloads(removeOrphan, removeRead, removeNonFavorite)
                    },
                ) {
                    Text(text = stringResource(MR.strings.action_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissRequest) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
        )
    }

    @Composable
    private fun getDownloaderGroup(): Preference.PreferenceGroup {
        val context = LocalContext.current
        var dialogOpen by remember { mutableStateOf(false) }
        if (dialogOpen) {
            CleanupDownloadsDialog(
                onDismissRequest = { dialogOpen = false },
                onCleanupDownloads = { removeOrphan, removeRead, removeNonFavorite ->
                    dialogOpen = false
                    if (job?.isActive == true) return@CleanupDownloadsDialog
                    context.toast(SYMR.strings.starting_cleanup)
                    job = context.appGraph.appScope.launch {
                        val mangaList = context.appGraph.getAllManga.await()
                        val downloadManager: DownloadManager = context.appGraph.downloadManager
                        var foldersCleared = 0
                        // UND-17-01: sources sharing a sanitized display name share one
                        // folder; process each folder once with manga from ALL of them,
                        // or cleanup for one source deletes the other's downloads.
                        val sourcesByDir = context.appGraph.sourceManager.getOnlineSources()
                            .groupBy { downloadManager.getSourceDirName(it).lowercase() }
                        sourcesByDir.values.forEach { sources ->
                            val mangaFolders = downloadManager.getMangaFolders(sources.first())
                            val sourceIds = sources.mapTo(mutableSetOf()) { it.id }
                            // Match every folder name a manga may have downloaded
                            // under (either non-ASCII filename setting), compared
                            // case/unicode-normalized like chapter folders. Matching
                            // only the plain title deleted hex-encoded folders of
                            // manga still in the library as "orphans" (P10-701).
                            val sourceMangaByFolderName = buildMap {
                                mangaList
                                    .filter { it.source in sourceIds }
                                    .forEach { manga ->
                                        downloadManager.getMangaDirNames(manga.ogTitle).forEach { folderName ->
                                            putIfAbsent(normalizeDirName(folderName), manga)
                                        }
                                    }
                            }

                            mangaFolders.forEach mangaFolder@{ mangaFolder ->
                                val manga = mangaFolder.name?.let {
                                    sourceMangaByFolderName[normalizeDirName(it)]
                                }
                                if (manga == null) {
                                    if (!removeOrphan) return@mangaFolder
                                    // download is orphaned delete it
                                    foldersCleared += 1 + (
                                        mangaFolder.listFiles()
                                            .orEmpty().size
                                        )
                                    mangaFolder.delete()
                                } else {
                                    val chapterList = context.appGraph.getChaptersByMangaId.await(manga.id)
                                    foldersCleared += downloadManager.cleanupChapters(
                                        chapterList,
                                        manga,
                                        sources.firstOrNull { it.id == manga.source } ?: sources.first(),
                                        removeRead,
                                        removeNonFavorite,
                                    )
                                }
                              } catch (e: Exception) {
                                  if (e is kotlinx.coroutines.CancellationException) throw e
                                  failures++
                              }
                            }
                          } catch (e: Exception) {
                              if (e is kotlinx.coroutines.CancellationException) throw e
                              failures++
                          }
                        }
                        withContext(Dispatchers.Main) {
                            val cleanupString =
                                if (foldersCleared == 0) {
                                    context.stringResource(SYMR.strings.no_folders_to_cleanup)
                                } else {
                                    context.pluralStringResource(
                                        SYMR.plurals.cleanup_done,
                                        foldersCleared,
                                        foldersCleared,
                                    )
                                }
                            context.toast(
                                if (failures > 0) {
                                    "$cleanupString ($failures gagal)"
                                } else {
                                    cleanupString
                                },
                                Toast.LENGTH_LONG,
                            )
                        }
                    }
                },
            )
        }
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.download_notifier_downloader_title),
            preferenceItems = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(SYMR.strings.clean_up_downloaded_chapters),
                    subtitle = stringResource(SYMR.strings.delete_unused_chapters),
                    onClick = { dialogOpen = true },
                ),
            ),
        )
    }

    @Composable
    private fun getDataSaverGroup(): Preference.PreferenceGroup {
        val context = LocalContext.current
        val sourcePreferences = remember { context.appGraph.sourcePreferences }
        val dataSaver by sourcePreferences.dataSaver.collectAsState()
        return Preference.PreferenceGroup(
            title = stringResource(SYMR.strings.data_saver),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = sourcePreferences.dataSaver,
                    title = stringResource(SYMR.strings.data_saver),
                    subtitle = stringResource(SYMR.strings.data_saver_summary),
                    entries = mapOf(
                        DataSaver.NONE to stringResource(MR.strings.disabled),
                        DataSaver.BANDWIDTH_HERO to stringResource(SYMR.strings.bandwidth_hero),
                        DataSaver.WSRV_NL to stringResource(SYMR.strings.wsrv),
                        DataSaver.IMAGOR to stringResource(SYMR.strings.imagor),
                    ),
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = sourcePreferences.dataSaverServer,
                    title = stringResource(SYMR.strings.bandwidth_data_saver_server),
                    subtitle = stringResource(SYMR.strings.data_saver_server_summary),
                    visible = dataSaver == DataSaver.BANDWIDTH_HERO,
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = sourcePreferences.dataSaverImagorServer,
                    title = stringResource(SYMR.strings.imagor_data_saver_server),
                    subtitle = stringResource(SYMR.strings.data_saver_imagor_server_summary),
                    visible = dataSaver == DataSaver.IMAGOR,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = sourcePreferences.dataSaverDownloader,
                    title = stringResource(SYMR.strings.data_saver_downloader),
                    visible = dataSaver != DataSaver.NONE,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = sourcePreferences.dataSaverIgnoreJpeg,
                    title = stringResource(SYMR.strings.data_saver_ignore_jpeg),
                    visible = dataSaver != DataSaver.NONE,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = sourcePreferences.dataSaverIgnoreGif,
                    title = stringResource(SYMR.strings.data_saver_ignore_gif),
                    visible = dataSaver != DataSaver.NONE,
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = sourcePreferences.dataSaverImageQuality,
                    title = stringResource(SYMR.strings.data_saver_image_quality),
                    subtitle = stringResource(SYMR.strings.data_saver_image_quality_summary),
                    entries = listOf(
                        "1%",
                        "2%",
                        "3%",
                        "4%",
                        "5%",
                        "6%",
                        "7%",
                        "8%",
                        "9%",
                        "10%",
                        "20%",
                        "40%",
                        "50%",
                        "70%",
                        "80%",
                        "90%",
                        "95%",
                    ).associateBy { it.trimEnd('%').toInt() },
                    visible = dataSaver != DataSaver.NONE,
                ),
                kotlin.run {
                    val dataSaverImageFormatJpeg by sourcePreferences.dataSaverImageFormatJpeg
                        .collectAsState()
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.dataSaverImageFormatJpeg,
                        title = stringResource(SYMR.strings.data_saver_image_format),
                        subtitle = if (dataSaverImageFormatJpeg) {
                            stringResource(SYMR.strings.data_saver_image_format_summary_on)
                        } else {
                            stringResource(SYMR.strings.data_saver_image_format_summary_off)
                        },
                        visible = dataSaver != DataSaver.NONE,
                    )
                },
                Preference.PreferenceItem.SwitchPreference(
                    preference = sourcePreferences.dataSaverColorBW,
                    title = stringResource(SYMR.strings.data_saver_color_bw),
                    visible = dataSaver != DataSaver.NONE,
                ),
            ),
        )
    }

    @Composable
    private fun getDeveloperToolsGroup(): Preference.PreferenceGroup {
        val context = LocalContext.current
        val navigator = LocalNavigator.current
        val sourcePreferences = remember { context.appGraph.sourcePreferences }
        val exhPreferences = remember { context.appGraph.exhPreferences }
        val delegateSourcePreferences = remember { context.appGraph.delegateSourcePreferences }
        val securityPreferences = remember { context.appGraph.securityPreferences }
        return Preference.PreferenceGroup(
            title = stringResource(SYMR.strings.developer_tools),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = exhPreferences.isHentaiEnabled,
                    title = stringResource(SYMR.strings.toggle_hentai_features),
                    subtitle = stringResource(SYMR.strings.toggle_hentai_features_summary),
                    onValueChanged = {
                        // SY -->
                        // Enabling the feature un-hides EH/ExH; disabling hides
                        // them (same direction as the startup check). This was
                        // inverted, so the toggle did the opposite in-session.
                        if (it) {
                            BlacklistedSources.HIDDEN_SOURCES -= EH_SOURCE_ID
                            BlacklistedSources.HIDDEN_SOURCES -= EXH_SOURCE_ID
                        } else {
                            BlacklistedSources.HIDDEN_SOURCES += EH_SOURCE_ID
                            BlacklistedSources.HIDDEN_SOURCES += EXH_SOURCE_ID
                        }
                        // SY <--
                        true
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = delegateSourcePreferences.delegateSources,
                    title = stringResource(SYMR.strings.toggle_delegated_sources),
                    subtitle = stringResource(
                        SYMR.strings.toggle_delegated_sources_summary,
                        stringResource(MR.strings.app_name),
                        AndroidSourceManager.DELEGATED_SOURCES.map { it.sourceName }.distinct()
                            .joinToString(),
                    ),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = exhPreferences.logLevel,
                    title = stringResource(SYMR.strings.log_level),
                    subtitle = stringResource(SYMR.strings.log_level_summary),
                    entries = EHLogLevel.entries.mapIndexed { index, ehLogLevel ->
                        index to "${context.stringResource(ehLogLevel.nameRes)} (${
                            context.stringResource(ehLogLevel.description)
                        })"
                    }.toMap(),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = sourcePreferences.enableSourceBlacklist,
                    title = stringResource(SYMR.strings.enable_source_blacklist),
                    subtitle = stringResource(
                        SYMR.strings.enable_source_blacklist_summary,
                        stringResource(MR.strings.app_name),
                    ),
                ),
                kotlin.run {
                    var enableEncryptDatabase by rememberSaveable { mutableStateOf(false) }
                    val scope = rememberCoroutineScope()

                    if (enableEncryptDatabase) {
                        val dismiss = { enableEncryptDatabase = false }
                        AlertDialog(
                            onDismissRequest = dismiss,
                            title = { Text(text = stringResource(SYMR.strings.encrypt_database)) },
                            text = {
                                Text(
                                    text = remember {
                                        HtmlCompat.fromHtml(
                                            context.stringResource(SYMR.strings.encrypt_database_message),
                                            HtmlCompat.FROM_HTML_MODE_COMPACT,
                                        ).toAnnotatedString()
                                    },
                                )
                            },
                            dismissButton = {
                                TextButton(onClick = dismiss) {
                                    Text(text = stringResource(MR.strings.action_cancel))
                                }
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        dismiss()
                                        // Toggling database encryption re-authenticates (P10-202).
                                        scope.launch {
                                            val authenticated = (context as FragmentActivity).authenticate(
                                                title = context.stringResource(SYMR.strings.encrypt_database),
                                            )
                                            if (authenticated) {
                                                securityPreferences.encryptDatabase.set(true)
                                            }
                                        }
                                    },
                                ) {
                                    Text(text = stringResource(MR.strings.action_ok))
                                }
                            },
                        )
                    }
                    Preference.PreferenceItem.SwitchPreference(
                        title = stringResource(SYMR.strings.encrypt_database),
                        preference = securityPreferences.encryptDatabase,
                        subtitle = stringResource(SYMR.strings.encrypt_database_subtitle),
                        onValueChanged = {
                            if (it) {
                                enableEncryptDatabase = true
                                false
                            } else {
                                (context as FragmentActivity).authenticate(
                                    title = context.stringResource(SYMR.strings.encrypt_database),
                                )
                            }
                        },
                    )
                },
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(SYMR.strings.open_debug_menu),
                    subtitle = remember {
                        HtmlCompat.fromHtml(
                            context.stringResource(SYMR.strings.open_debug_menu_summary),
                            HtmlCompat.FROM_HTML_MODE_COMPACT,
                        ).toAnnotatedString()
                    },
                    onClick = { navigator.push(SettingsDebugRoute) },
                ),
            ),
        )
    }

    private var job: Job? = null
    // SY <--
}
