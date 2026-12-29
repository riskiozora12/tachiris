package eu.kanade.tachiyomi

import android.annotation.SuppressLint
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Process
import android.webkit.WebView
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.preference.PreferenceManager
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.util.DebugLogger
import com.elvishew.xlog.LogConfiguration
import com.elvishew.xlog.LogLevel
import com.elvishew.xlog.XLog
import com.elvishew.xlog.printer.AndroidPrinter
import com.elvishew.xlog.printer.file.backup.NeverBackupStrategy
import com.elvishew.xlog.printer.file.naming.DateFileNameGenerator
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.createGraphFactory
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.setAppCompatDelegateThemeMode
import eu.kanade.tachiyomi.core.security.PrivacyPreferences
import eu.kanade.tachiyomi.crash.CrashActivity
import eu.kanade.tachiyomi.crash.GlobalExceptionHandler
import eu.kanade.tachiyomi.data.backup.AutoBackupPasswordStore
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.PreUpdateDbSnapshot
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.EmptyBackupException
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.cache.PagePreviewCache
import eu.kanade.tachiyomi.data.coil.BufferedSourceFetcher
import eu.kanade.tachiyomi.data.coil.ChapterThumbnailImage
import eu.kanade.tachiyomi.data.coil.CoverRequestInterceptor
import eu.kanade.tachiyomi.data.coil.ExtensionIconFetcher
import eu.kanade.tachiyomi.data.coil.ImageDecoder
import eu.kanade.tachiyomi.data.coil.InstalledExtensionIconKeyer
import eu.kanade.tachiyomi.data.coil.InstalledSourceIconKeyer
import eu.kanade.tachiyomi.data.coil.MangaCoverFetcher
import eu.kanade.tachiyomi.data.coil.MangaCoverKeyer
import eu.kanade.tachiyomi.data.coil.MangaKeyer
import eu.kanade.tachiyomi.data.coil.PagePreviewFetcher
import eu.kanade.tachiyomi.data.coil.PagePreviewKeyer
import eu.kanade.tachiyomi.data.maintenance.DatabaseMaintenanceWorker
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.sync.PendingTombstones
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.util.storage.CbzCrypto
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.WebViewUtil
import eu.kanade.tachiyomi.util.system.animatorDurationScale
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import eu.kanade.tachiyomi.util.system.notify
import exh.log.EHLogLevel
import exh.log.EnhancedFilePrinter
import exh.log.XLogLogcatLogger
import exh.log.xLogD
import exh.syDebugVersion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import logcat.LogPriority
import logcat.LogcatLogger
import mihon.app.di.AppGraph
import mihon.app.di.injekt.MetroInjektRegistrar
import mihon.core.firebase.FirebaseConfig
import mihon.core.metro.AppCoroutineScope
import mihon.core.metro.GraphProvider
import mihon.core.migration.Migration
import mihon.core.migration.MigrationSelection
import mihon.core.migration.Migrator
import okio.Path.Companion.toOkioPath
import org.conscrypt.Conscrypt
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR
import tachiyomi.presentation.widget.WidgetManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import java.io.File
import java.security.Security
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.concurrent.thread
import mihon.icons.materialsymbols.R as MaterialSymbolsR

class App : Application(), DefaultLifecycleObserver, SingletonImageLoader.Factory, GraphProvider<AppGraph>, Configuration.Provider {

    override val graph: AppGraph by lazy {
        createGraphFactory<AppGraph.Factory>().create(context = this, isDebugBuild = isDebugBuildType)
    }

    // Item 3/S1+S4: WorkManager no longer initializes through the startup provider (removed from
    // the manifest) nor eagerly in onCreate. With Configuration.Provider it initializes lazily on
    // first use, in whichever process first touches WorkManager. The crash process never does.
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    @Inject private lateinit var preferenceStore: PreferenceStore

    @Inject private lateinit var basePreferences: BasePreferences

    @Inject private lateinit var privacyPreferences: PrivacyPreferences

    @Inject private lateinit var networkPreferences: NetworkPreferences

    @Inject private lateinit var uiPreferences: UiPreferences

    // Lazy: only the image loader uses these, and process starts without UI (workers, receivers) never build it
    @Inject private lateinit var coverCache: Lazy<CoverCache>

    // SY -->
    @Inject private lateinit var pagePreviewCache: Lazy<PagePreviewCache>

    @Inject private lateinit var cbzCrypto: Lazy<CbzCrypto>
    // SY <--

    @Inject private lateinit var extensionManager: Lazy<ExtensionManager>

    @Inject private lateinit var networkHelper: Lazy<NetworkHelper>

    @Inject private lateinit var sourceManager: Lazy<SourceManager>

    @Inject private lateinit var widgetManager: WidgetManager

    // Lazy: resolving every migration builds SourceManager/ExtensionManager/TrackerManager/DB;
    // a normal cold start runs no migration and must not pay for that graph.
    @Inject private lateinit var migrations: Lazy<Set<Migration>>

    // SY -->
    @Inject private lateinit var syncPreferences: SyncPreferences

    @Inject private lateinit var pendingTombstones: PendingTombstones

    // Item 3/S2: only the async file logger uses this, so it is resolved from Dispatchers.IO
    // instead of being constructed before the first frame.
    @Inject private lateinit var storageManager: Lazy<StorageManager>

    @Inject private lateinit var backupCreatorFactory: BackupCreator.Factory

    @Inject private lateinit var backupNotifier: Lazy<BackupNotifier>
    // SY <--

    @Inject @AppCoroutineScope
    private lateinit var scope: CoroutineScope

    private val disableIncognitoReceiver = DisableIncognitoReceiver()

    // SY -->
    private var preUpdateSnapshotFailed = false

    // True once Coil asks for the loader; onTrimMemory must not build it just to clear it.
    @Volatile
    private var imageLoaderCreated = false
    // SY <--

    @SuppressLint("LaunchActivityFromNotification")
    override fun onCreate() {
        super<Application>.onCreate()

        // Item 3/S1: resolve the process name once, up front. The ':error_handler' process only
        // hosts the crash screen, so everything below the crash handler that it does not need to
        // draw is skipped there.
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            readProcessNameCompat()
        }
        val isCrashProcess = processName?.endsWith(CRASH_PROCESS_SUFFIX) == true

        // SY -->
        try {
            FirebaseConfig.init(applicationContext)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        // SY <--

        // Must run before the graph is built, since injecting dependencies initializes WebView and the
        // suffix can't be set once a provider exists in the process. Secondary processes die otherwise.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && processName != null && packageName != processName) {
            WebView.setDataDirectorySuffix(processName) // D26-5: getProcessName() can be null
        }

        // The graph and the code after it read the default preferences straight away. Loading them takes a disk
        // read, so start it on another thread while the graph is built; the first read then waits less or not at all
        thread(name = "PreferencesPreload") { PreferenceManager.getDefaultSharedPreferences(this) }
        // The first use of Dispatchers.Main finds its factory with a ServiceLoader, which reads the APK
        thread(name = "MainDispatcherPreload") { Dispatchers.Main }

        Injekt = InjektScope(MetroInjektRegistrar(application = this, graphProvider = this))

        // Item 3/S1: injecting the application resolves eager bindings (widget manager, migrations,
        // storage manager, preference nodes) that the crash screen never reads. The graph object
        // itself is lazy, so the crash process only wires the few bindings CrashActivity touches.
        if (!isCrashProcess) {
            // SY -->
            // Before the graph exists: the raw database copy must precede
            // any driver use, or the schema migration runs first and there
            // is no pre-migration snapshot to fall back to (P10-101).
            snapshotPreUpdateDatabase()
            // SY <--
            graph.inject(this)
        }

        GlobalExceptionHandler.initialize(applicationContext, CrashActivity::class.java)

        // TLS 1.3 support for Android < 10
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Security.insertProviderAt(Conscrypt.newProvider(), 1)
        }

        // Item 3/S1: crash process boundary. Everything below is unnecessary to draw the crash
        // screen: no EXH/file logging, no notification channels, no lifecycle observer, no
        // incognito/analytics notification flows, no widget updates, no WorkManager, no pending
        // tombstones, no sync, no version migrations. Nothing below may run in :error_handler.
        if (isCrashProcess) return

        if (BuildConfig.DEBUG) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build(),
            )
            android.os.StrictMode.setVmPolicy(
                android.os.StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects()
                    .penaltyLog()
                    .build(),
            )
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val manager = getSystemService(android.app.ActivityManager::class.java)
                    manager.getHistoricalProcessExitReasons(packageName, 0, 3)
                        .filter {
                            it.reason == android.app.ApplicationExitInfo.REASON_ANR ||
                                it.reason == android.app.ApplicationExitInfo.REASON_CRASH
                        }
                        .forEach {
                            logcat(LogPriority.WARN) {
                                "Previous exit reason=${it.reason} status=${it.status} " +
                                    "description=${it.description}"
                            }
                        }
                }
            }
        }

        // SY -->
        setupExhLogging() // EXH logging; console printer only, zero disk I/O on the main thread
        LogcatLogger.install()
        LogcatLogger.loggers += XLogLogcatLogger() // SY Redirect Logcat to XLog
        // Item 3/S2: resolving the logs directory and building the file printer does disk I/O
        // (createDirectory + folder scan), so it happens on Dispatchers.IO after first paint.
        // Until it lands, logs still reach logcat; XLog allows re-init and replaces the printers.
        scope.launch(Dispatchers.IO) { setupExhFileLogging() }
        // SY <--

        setupNotificationChannels()

        ProcessLifecycleOwner.get().lifecycle.addObserver(this)

        // Show notification to disable Incognito Mode when it's enabled
        basePreferences.incognitoMode.changes()
            .onEach { enabled ->
                if (enabled) {
                    disableIncognitoReceiver.register()
                    showIncognitoNotification()
                } else {
                    disableIncognitoReceiver.unregister()
                    cancelNotification(Notifications.ID_INCOGNITO_MODE)
                }
            }
            .launchIn(scope)

        privacyPreferences.analytics
            .changes()
            .onEach(/* SY --> */ FirebaseConfig::setAnalyticsEnabled /* SY <-- */)
            .launchIn(scope)

        privacyPreferences.crashlytics
            .changes()
            .onEach(/* SY --> */ FirebaseConfig::setCrashlyticsEnabled /* SY <-- */)
            .launchIn(scope)

        setAppCompatDelegateThemeMode(uiPreferences.themeMode.get())

        // P18-802: widget init deferred to MainActivity (UI process only);
        // background worker/widget processes skip it.

        // SY -->
        /*if (!LogcatLogger.isInstalled && networkPreferences.verboseLogging().get()) {
            LogcatLogger.install(AndroidLogcatLogger(LogPriority.VERBOSE))
        }*/

        // P22 D22-5: migrations start before anything that reads/writes the
        // data they may change, and sync-on-start waits for them. Periodic
        // workers scheduled by an older version gate on Migrator in doWork.
        initializeMigrator()
        pendingTombstones.dropWhenServerChanges(scope)
        val syncTriggerOpt = syncPreferences.getSyncTriggerOptions()
        if (syncPreferences.isSyncEnabled() && syncTriggerOpt.syncOnAppStart) {
            scope.launch {
                Migrator.await()
                SyncDataJob.startNow(this@App)
            }
        }
        // SY <--

        // Item 4/P4: guarded by PeriodicScheduleGuard — the first launch schedules the periodic
        // database maintenance (retention + VACUUM when idle/charging); a later launch with an
        // unchanged schedule does not touch WorkManager at all. The worker re-checks the
        // idle/charging gate at run time and retries instead of rewriting the DB while the user
        // reads.
        DatabaseMaintenanceWorker.setupTask(this@App)
    }

    // SY -->
    private fun snapshotPreUpdateDatabase() {
        val oldVersion = PreferenceManager.getDefaultSharedPreferences(this)
            .getInt(Preference.appStateKey("eh_last_version_code"), 0)
        val databaseDir = getDatabasePath("tachiyomi.db").parentFile ?: return
        val result = PreUpdateDbSnapshot.snapshot(
            databaseDir = databaseDir,
            snapshotRoot = File(filesDir, "pre-update-db-snapshot"),
            oldVersion = oldVersion,
            newVersion = BuildConfig.VERSION_CODE,
        ) { e ->
            android.util.Log.e("PreUpdateSnapshot", "Raw database snapshot failed", e)
        }
        preUpdateSnapshotFailed = result == PreUpdateDbSnapshot.Result.FAILED
        if (result == PreUpdateDbSnapshot.Result.CREATED) {
            android.util.Log.i("PreUpdateSnapshot", "Raw database snapshot taken before migration")
        }
    }
    // SY <--

    private fun initializeMigrator() {
        // SY -->
        val preference = preferenceStore.getInt(Preference.appStateKey("eh_last_version_code"), 0)
        // SY <--
        val oldVersion = preference.get()
        // SY -->
        // Applied migration versions live apart from versionCode (S1-01):
        // the local versionCode jumped past upstream's migration numbering,
        // so a range check would skip future upstream migrations. Absent
        // set = pre-tracking install, seeded by MigrationSelection.
        val appliedPreference = preferenceStore.getStringSet(
            Preference.appStateKey("applied_migration_versions"),
            emptySet(),
        )
        val appliedVersions = if (appliedPreference.isSet()) {
            appliedPreference.get().mapNotNull { it.toFloatOrNull() }.toSet()
        } else {
            null
        }
        // Only an install, an upgrade, or a pre-tracking install (no applied
        // set yet, so seeding still has to happen) runs migrations;
        // resolving the set on every cold start would construct the whole
        // graph it pulls in for nothing (P7-702).
        val migrationsToRun = if (
            oldVersion == 0 || oldVersion < BuildConfig.VERSION_CODE || appliedVersions == null
        ) {
            migrations.value.toList()
        } else {
            emptyList()
        }
        // SY <--
        logcat {
            "Migration from $oldVersion to ${BuildConfig.VERSION_CODE} with ${migrationsToRun.size} migration(s)"
        }
        Migrator.initialize(
            old = oldVersion,
            new = BuildConfig.VERSION_CODE,
            migrations = migrationsToRun,
            onMigrationComplete = {
                logcat { "Updating last version to ${BuildConfig.VERSION_CODE}" }
                preference.set(BuildConfig.VERSION_CODE)
                // SY --> persist the applied set only on success (S1-01)
                appliedPreference.set(
                    MigrationSelection.appliedAfter(
                        migrationsToRun,
                        oldVersion,
                        BuildConfig.VERSION_CODE,
                        appliedVersions,
                    ).map { it.toString() }.toSet(),
                )
                // SY <--
            },
            // SY -->
            appliedMigrationVersions = appliedVersions,
            // Snapshot the library before the first launch after an update
            // migrates anything; a failed snapshot warns but does not block
            // the update.
            // Only when a real migration runs in this range (P21-COLD-01): a plain
            // versionCode bump must not hold the migrating screen for a full backup.
            beforeMigrations = if (
                oldVersion in 1 until BuildConfig.VERSION_CODE &&
                migrations.value.any { !it.isAlways && it.version.toInt() in (oldVersion + 1)..BuildConfig.VERSION_CODE }
            ) {
                { createPreUpdateBackup(oldVersion) }
            } else {
                null
            },
            onMigrationFailure = {
                logcat(LogPriority.ERROR) { "Migration from $oldVersion failed; will retry on next launch" }
                backupNotifier.value.showMigrationFailed()
            },
            // SY <--
        )
    }

    // SY -->
    private suspend fun createPreUpdateBackup(oldVersion: Int) {
        // P19-502: once per (old,new) pair. Repeating it on every launch
        // while a migration keeps failing eventually prunes the original
        // pre-update snapshot out of the automatic backups.
        val marker = preferenceStore.getString(
            Preference.appStateKey("pre_update_backup_for"),
            "",
        )
        val pair = "$oldVersion->${BuildConfig.VERSION_CODE}"
        if (marker.get() == pair) return
        if (preUpdateSnapshotFailed) {
            backupNotifier.value.showBackupError("Pre-update database snapshot failed")
        }
        // Audit fix: this used to skip the snapshot entirely when the
        // user had never picked a storage folder, leaving exactly the
        // users who never set one up unprotected. Fall back to
        // app-specific storage so the snapshot always happens.
        val dir = storageManager.value.getAutomaticBackupsDirectory()?.uri
            ?: BackupCreator.fallbackAutomaticBackupsDir(this)
        logcat { "Pre-update backup directory: $dir" }
        // Encrypted with the opt-in auto-backup password when set (BK2-05)
        val snapshotPassword = AutoBackupPasswordStore.get(this)
        try {
            backupCreatorFactory.create(isAutoBackup = true)
                .backup(dir, BackupOptions(), snapshotPassword)
            marker.set(pair)
            logcat { "Pre-update backup created" }
        } catch (e: EmptyBackupException) {
            marker.set(pair)
            logcat { "Pre-update backup skipped: library is empty" }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Pre-update backup failed" }
            backupNotifier.value.showBackupError(e.message)
        } finally {
            snapshotPassword?.fill('\u0000')
        }
    }
    // SY <--

    override fun newImageLoader(context: Context): ImageLoader {
        // The crash process skips graph.inject(), so every @Inject lateinit below is
        // unset there; a plain loader keeps the crash screen (and onTrimMemory, which
        // reaches here through SingletonImageLoader.get) from crashing on coverCache.
        if (!::coverCache.isInitialized) return ImageLoader.Builder(context).build()
        imageLoaderCreated = true
        return ImageLoader.Builder(this).apply {
            val callFactoryLazy = lazy { networkHelper.value.client }
            val coverCache = coverCache.value
            val sourceManager = sourceManager.value
            // SY -->
            val pagePreviewCache = pagePreviewCache.value
            // SY <--
            components {
                // NetworkFetcher.Factory
                add(OkHttpNetworkFetcherFactory(callFactoryLazy::value))
                // Decoder.Factory
                add(ImageDecoder.Factory(/* SY --> */ cbzCrypto.value /* SY <-- */))
                // Fetcher.Factory
                add(BufferedSourceFetcher.Factory())
                add(MangaCoverFetcher.MangaCoverFactory(callFactoryLazy, coverCache, sourceManager))
                add(MangaCoverFetcher.MangaFactory(callFactoryLazy, coverCache, sourceManager))
                add(MangaCoverFetcher.ChapterThumbnailFactory(callFactoryLazy, sourceManager))
                add(ExtensionIconFetcher.ExtensionFactory(context))
                add(ExtensionIconFetcher.SourceFactory(context, extensionManager))
                // SY -->
                add(PagePreviewFetcher.Factory(callFactoryLazy, pagePreviewCache, sourceManager))
                // SY <--
                // Keyer
                add(MangaCoverKeyer(coverCache))
                add(MangaKeyer(coverCache))
                add(Keyer<ChapterThumbnailImage> { data, _ -> data.url })
                add(InstalledExtensionIconKeyer())
                add(InstalledSourceIconKeyer())
                // SY -->
                add(PagePreviewKeyer())
                // SY <--
                // Interceptor
                add(CoverRequestInterceptor())
            }

            memoryCache(
                MemoryCache.Builder()
                    .maxSizePercent(
                        context,
                        // Item 3/S6: a 32-bit process has a small address space and 25% of a large
                        // heap crowds it; halve the bitmap cache there. 64-bit keeps 25%.
                        if (Process.is64Bit()) 0.25 else 0.15,
                    )
                    .build(),
            )

            // SY -->
            // Item 3/S5: explicit cross-session disk cache for covers, source/extension icons and
            // page previews. Coil up to 3.6 had none (imageLoader.diskCache was null, so covers
            // were re-downloaded every session); Coil 3.7 silently added a shared default sized
            // at 2% of FREE disk space (10 MB – 250 MB), which is unpredictable storage pressure
            // on a potato phone. This pins a deterministic 64 MiB in cacheDir/image_cache, so the
            // existing system "Clear cache" setting wipes it — no new in-app preference needed.
            // Stale coil3_disk_cache files from the default cache go away the same way.
            diskCache(
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache").toOkioPath())
                    .maxSizeBytes(COIL_DISK_CACHE_MAX_BYTES)
                    .build(),
            )
            // SY <--

            crossfade(false)
            allowRgb565(DeviceUtil.isLowRamDevice(this@App))
            if (networkPreferences.verboseLogging.get()) logger(DebugLogger())

            // Coil spawns a new thread for every image load by default
            fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(6))
            decoderCoroutineContext(Dispatchers.IO.limitedParallelism(2))
        }
            .build()
    }

    override fun onStart(owner: LifecycleOwner) {
        SecureActivityDelegate.onApplicationStart(this)
        // SY -->
        val syncTriggerOpt = syncPreferences.getSyncTriggerOptions()
        if (syncPreferences.isSyncEnabled() && syncTriggerOpt.syncOnAppResume) {
            SyncDataJob.startNow(this@App)
        }
        // SY <--
    }

    override fun onStop(owner: LifecycleOwner) {
        SecureActivityDelegate.onApplicationStopped(this)
    }

    // SY -->
    // B4 low-RAM guard: when Android signals memory pressure, drop Coil's bitmap
    // memory cache before the system kills the process mid-read. Covers and page
    // previews re-decode from the disk cache; a little flicker beats a force close.
    override fun onTrimMemory(level: Int) {
        super<Application>.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && imageLoaderCreated) {
            SingletonImageLoader.get(this).memoryCache?.clear()
        }
    }
    // SY <--

    // Item 3/S1: Application.getProcessName exists since API 28; minSdk is 26, so /proc/self/cmdline
    // covers 26-27. A null result falls back to the old full onCreate (safe degrade).
    private fun readProcessNameCompat(): String? = runCatching {
        File("/proc/self/cmdline").inputStream().bufferedReader().use { reader ->
            reader.readText().trim().trim('\u0000').trim()
        }
    }.getOrNull()

    override fun getPackageName(): String {
        try {
            // Override the value passed as X-Requested-With in WebView requests
            val stackTrace = Thread.currentThread().stackTrace
            val isChromiumCall = stackTrace.any { trace ->
                trace.className.lowercase() in setOf("org.chromium.base.buildinfo", "org.chromium.base.apkinfo") &&
                    trace.methodName.lowercase() in setOf("getall", "getpackagename", "<init>")
            }

            if (isChromiumCall) return WebViewUtil.spoofedPackageName(applicationContext)
        } catch (_: Exception) {
        }

        return super.getPackageName()
    }

    private fun setupNotificationChannels() {
        try {
            val prefs = getSharedPreferences("notification_channels", MODE_PRIVATE)
            val signature = BuildConfig.VERSION_CODE.toString() + "|" +
                java.util.Locale.getDefault().toLanguageTag()
            if (prefs.getString("signature", null) == signature) return
            Notifications.createChannels(this)
            prefs.edit().putString("signature", signature).apply()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to modify notification channels" }
        }
    }

    // SY -->
    // EXH
    // Item 3/S2: everything that runs before the first frame must not touch the disk. This
    // installs only the console printer; the file printer (log directory resolution plus the
    // folder scan inside EnhancedFilePrinter) is attached by setupExhFileLogging on Dispatchers.IO.
    // XLog allows a second init (it warns and replaces the printer set), so no log call can race
    // into an uninitialized logger and the "booting" header below still lands in the file.
    private fun setupExhLogging() {
        EHLogLevel.init(this)

        val logLevel = when {
            EHLogLevel.shouldLog(EHLogLevel.EXTREME) -> LogLevel.ALL
            EHLogLevel.shouldLog(EHLogLevel.EXTRA) || BuildConfig.DEBUG -> LogLevel.DEBUG
            else -> LogLevel.WARN
        }

        val logConfig = LogConfiguration.Builder()
            .logLevel(logLevel)
            .disableStackTrace()
            .disableBorder()
            .build()

        XLog.init(logConfig, AndroidPrinter())
    }

    // Item 3/S2: the disk-heavy half of EXH logging. Runs on Dispatchers.IO right after onCreate;
    // the same log level/config as setupExhLogging so console behavior is unchanged, and the file
    // printer joins the existing console printer instead of replacing it.
    private fun setupExhFileLogging() {
        val logFolder = storageManager.value.getLogsDirectory()

        val logLevel = when {
            EHLogLevel.shouldLog(EHLogLevel.EXTREME) -> LogLevel.ALL
            EHLogLevel.shouldLog(EHLogLevel.EXTRA) || BuildConfig.DEBUG -> LogLevel.DEBUG
            else -> LogLevel.WARN
        }

        val logConfig = LogConfiguration.Builder()
            .logLevel(logLevel)
            .disableStackTrace()
            .disableBorder()
            .build()

        if (logFolder != null) {
            val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())

            val filePrinter = EnhancedFilePrinter
                .Builder(logFolder) {
                    fileNameGenerator = object : DateFileNameGenerator() {
                        override fun generateFileName(logLevel: Int, timestamp: Long): String {
                            return super.generateFileName(
                                logLevel,
                                timestamp,
                            ) + "-${BuildConfig.BUILD_TYPE}.txt"
                        }
                    }
                    flattener { timeMillis, level, tag, message ->
                        "${dateFormat.format(timeMillis)} ${LogLevel.getShortLevelName(level)}/$tag: $message"
                    }
                    backupStrategy = NeverBackupStrategy()
                }

            XLog.init(logConfig, AndroidPrinter(), filePrinter)
        }

        xLogD("Application booting...")
        xLogD(
            """
                App version: ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE}, ${BuildConfig.COMMIT_SHA}, ${BuildConfig.VERSION_CODE})
                Preview build: $syDebugVersion
                Android version: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})
                Android build ID: ${Build.DISPLAY}
                Device brand: ${Build.BRAND}
                Device manufacturer: ${Build.MANUFACTURER}
                Device name: ${Build.DEVICE}
                Device model: ${Build.MODEL}
                Device product name: ${Build.PRODUCT}
            """.trimIndent(),
        )
    }
    // SY <--

    private fun showIncognitoNotification() {
        notify(
            Notifications.ID_INCOGNITO_MODE,
            Notifications.CHANNEL_INCOGNITO_MODE,
        ) {
            setContentTitle(stringResource(MR.strings.pref_incognito_mode))
            setContentText(stringResource(MR.strings.notification_incognito_text))
            setSmallIcon(MaterialSymbolsR.drawable.rounded_eyeglasses_2)
            setOngoing(true)

            val pendingIntent = PendingIntent.getBroadcast(
                this@App,
                0,
                Intent(ACTION_DISABLE_INCOGNITO_MODE).setPackage(BuildConfig.APPLICATION_ID),
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
            )
            setContentIntent(pendingIntent)
            // P19-202: since Android 14 an ongoing non-FGS notification can
            // be swiped away; repost it while incognito is still on so the
            // reminder does not silently disappear.
            setDeleteIntent(
                PendingIntent.getBroadcast(
                    this@App,
                    1,
                    Intent(ACTION_REPOST_INCOGNITO_MODE).setPackage(BuildConfig.APPLICATION_ID),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
    }

    private inner class DisableIncognitoReceiver : BroadcastReceiver() {
        private var registered = false

        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_DISABLE_INCOGNITO_MODE -> basePreferences.incognitoMode.set(false)
                ACTION_REPOST_INCOGNITO_MODE -> {
                    if (basePreferences.incognitoMode.get()) {
                        showIncognitoNotification()
                    }
                }
            }
        }

        fun register() {
            if (!registered) {
                ContextCompat.registerReceiver(
                    this@App,
                    this,
                    IntentFilter().apply {
                        addAction(ACTION_DISABLE_INCOGNITO_MODE)
                        addAction(ACTION_REPOST_INCOGNITO_MODE)
                    },
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                registered = true
            }
        }

        fun unregister() {
            if (registered) {
                unregisterReceiver(this)
                registered = false
            }
        }
    }
}

private const val ACTION_DISABLE_INCOGNITO_MODE = "tachi.action.DISABLE_INCOGNITO_MODE"
private const val ACTION_REPOST_INCOGNITO_MODE = "tachi.action.REPOST_INCOGNITO_MODE"

// Item 3/S1: the manifest hosts CrashActivity in this secondary process.
private const val CRASH_PROCESS_SUFFIX = ":error_handler"

// Item 3/S5: 64 MiB of covers, icons and page previews is plenty for a potato phone session and
// still keeps browse grids warm across launches.
private const val COIL_DISK_CACHE_MAX_BYTES = 64L * 1024 * 1024
