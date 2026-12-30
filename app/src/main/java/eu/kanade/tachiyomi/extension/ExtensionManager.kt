package eu.kanade.tachiyomi.extension

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.extension.interactor.TrustExtension
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.coil.SourceIconGeneration
import eu.kanade.tachiyomi.extension.api.ExtensionUpdateNotifier
import eu.kanade.tachiyomi.extension.installer.ShizukuUninstallGate
import eu.kanade.tachiyomi.extension.installer.ShizukuUninstaller
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.extension.util.ExtensionInstallReceiver
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.network.JavaScriptEngine
import eu.kanade.tachiyomi.util.system.isMeteredNetwork
import eu.kanade.tachiyomi.util.system.powerManager
import eu.kanade.tachiyomi.util.system.toast
import exh.log.xLogD
import exh.source.BlacklistedSources
import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.core.migration.Migrator
import mihon.domain.extension.interactor.UpdateExtensionStores
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.repository.ExtensionFetchResult
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * The manager of extensions installed as another apk which extend the available sources. It handles
 * the retrieval of remotely available extensions as well as installing, updating and removing them.
 * To avoid malicious distribution, every extension must be signed and it will only be loaded if its
 * signature is trusted, otherwise the user will be prompted with a warning to trust it before being
 * loaded.
 */
@Inject
@SingleIn(AppScope::class)
class ExtensionManager(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val context: Context,
    private val preferences: SourcePreferences,
    private val trustExtension: TrustExtension,
    private val extensionStoreRepository: ExtensionStoreRepository,
    private val updateExtensionStores: UpdateExtensionStores,
    private val installer: ExtensionInstaller,
    private val extensionUpdateNotifier: ExtensionUpdateNotifier,
    // SY -->
    private val basePreferences: BasePreferences,
    private val javaScriptEngine: JavaScriptEngine,
    // SY <--
) {

    private val initialized = CompletableDeferred<Unit>()

    private val loadSuccessState = MutableStateFlow(false)

    /** True once a full extension load has succeeded in this process. */
    val loadSuccessFlow: StateFlow<Boolean> = loadSuccessState.asStateFlow()

    fun hasLoadedSuccessfully(): Boolean = loadSuccessState.value

    // A full load replaces both maps, so install events wait for it and apply on top instead of being overwritten
    private val loadMutex = Mutex()

    // SY -->
    private val iconMap = ConcurrentHashMap<String, Drawable>()
    // SY <--

    @Volatile
    private var stores = emptyList<ExtensionStore>()

    private val loadedExtensionMapFlow = MutableStateFlow(emptyMap<String, Extension.Loaded>())
    val loadedExtensionsFlow = loadedExtensionMapFlow.mapExtensionsWhenInitialized()

    // Every store's listing, since more than one store can list the same extension
    private val availableExtensionListFlow = MutableStateFlow(emptyList<Extension.Available>())

    // Stores sharing a signing key serve the same apks, so only the newest of their listings is shown. Stores
    // with different keys offer different apks, each installable, so each keeps its own.
    val availableExtensionsFlow = availableExtensionListFlow
        .map { extensions ->
            extensions
                // SY -->
                .filterNot { it.isBlacklisted() }
                // SY <--
                .groupBy { it.pkgName to it.store.signingKey }
                .values
                .map { listings ->
                    listings.maxWith(compareBy<Extension.Available> { it.versionCode }.thenBy { it.libVersion })
                }
        }
        .stateIn(scope, SharingStarted.Lazily, emptyList())

    private val notLoadedExtensionMapFlow = MutableStateFlow(emptyMap<String, Extension.NotLoaded>())
    val notLoadedExtensionsFlow = notLoadedExtensionMapFlow.mapExtensionsWhenInitialized()

    init {
        // SY -->
        scope.launch(Dispatchers.IO) {
            // P19-501: seeding/applyOwnStoreDefault must not race the
            // preference migrations (v60/v67 can insert legacy store entries
            // after applyOwn read the list, reviving a store the one-shot
            // default meant to keep off).
            withTimeoutOrNull(60_000) {
                while (!Migrator.isInitialized) delay(50)
                Migrator.await()
            }
            seedBuiltInStores()
            applyOwnStoreDefault()
        }
        // SY <--
        scope.launch(Dispatchers.IO) {
            // A transient total failure (for example the package query
            // blowing the binder limit) must not leave the app with no
            // sources until restart: retry with backoff.
            var attempt = 0
            while (!loadExtensions() && attempt < LOAD_RETRY_DELAYS_MS.size) {
                delay(LOAD_RETRY_DELAYS_MS[attempt])
                attempt++
            }
            ExtensionInstallReceiver(InstallationListener(), scope).register(context)

            // Everything the load decision rests on can change while running, so decide again
            merge(
                trustExtension.changes(),
                preferences.enabledContentWarnings.changes().distinctUntilChanged().drop(1).map {},
                preferences.applyContentWarningsToInstalled.changes().distinctUntilChanged().drop(1).map {},
                // SY -->
                preferences.disabledExtensionStores.changes().distinctUntilChanged().drop(1).map {},
                // P22-ONB-01: trust also rests on which signing keys the enabled
                // stores in the DB vouch for (seeding finishing, a store added,
                // restored or deleted). Reload when that set changes; renames and
                // catalog refreshes keep the same keys, so they do not reload.
                extensionStoreRepository.getAllAsFlow()
                    .map { stores ->
                        val disabled = preferences.disabledExtensionStores.get()
                        stores.filter { it.indexUrl !in disabled }.map { it.signingKey }.toSet()
                    }
                    .distinctUntilChanged().drop(1).map {},
                // SY <--
            )
                .collectLatest { loadExtensions() }
        }

        // Extensions are only reloaded when the set of signing keys changes, which misses a store being
        // removed while another with the same key stays, or a store being renamed
        scope.launch(Dispatchers.IO) {
            initialized.await()
            extensionStoreRepository.getAllAsFlow().collect(::assignStores)
        }
    }

    private var subLanguagesEnabledOnFirstRun = preferences.enabledLanguages.isSet()

    suspend fun getLoadedExtensions(): List<Extension.Loaded> {
        initialized.await()
        return loadedExtensionMapFlow.value.values.toList()
    }

    suspend fun getNotLoadedExtensions(): List<Extension.NotLoaded> {
        initialized.await()
        return notLoadedExtensionMapFlow.value.values.toList()
    }

    // P20-PERF-06: sourceId -> pkgName index rebuilt only when the loaded set changes
    @Volatile private var sourcePackageIndex: Pair<List<Extension.Loaded>, Map<Long, String>>? = null

    private fun sourcePackageMap(extensions: List<Extension.Loaded>): Map<Long, String> {
        sourcePackageIndex?.let { (cachedFor, map) -> if (cachedFor === extensions) return map }
        val map = buildMap {
            extensions.forEach { extension -> extension.sources.forEach { put(it.id, extension.pkgName) } }
        }
        sourcePackageIndex = extensions to map
        return map
    }

    suspend fun getExtensionPackage(sourceId: Long): String? {
        return sourcePackageMap(getLoadedExtensions())[sourceId]
    }

    fun getExtensionPackageAsFlow(sourceId: Long): Flow<String?> {
        return loadedExtensionsFlow.map { extensions -> sourcePackageMap(extensions)[sourceId] }
            .distinctUntilChanged()
    }

    // SY -->
    suspend fun getAppIconForSource(sourceId: Long): Drawable? {
        val pkgName = getExtensionPackage(sourceId)

        if (pkgName != null) {
            val info = ExtensionLoader.getExtensionPackageInfoFromPkgName(context, pkgName)
                ?: return null
            val applicationInfo = info.applicationInfo ?: return null
            val key = "$pkgName:${info.longVersionCode}"
            return iconMap[key] ?: iconMap.getOrPut(key) {
                applicationInfo.loadIcon(context.packageManager)
            }
        }

        return when (sourceId) {
            EH_SOURCE_ID -> ContextCompat.getDrawable(context, R.mipmap.ic_ehentai_source)
            EXH_SOURCE_ID -> ContextCompat.getDrawable(context, R.mipmap.ic_exhentai_source)
            MERGED_SOURCE_ID -> ContextCompat.getDrawable(context, R.mipmap.ic_merged_source)
            else -> null
        }
    }
    // SY <--

    private var availableExtensionsSourcesData: Map<Long, StubSource> = emptyMap()

    private fun setupAvailableExtensionsSourcesDataMap(extensions: List<Extension.Available>) {
        if (extensions.isEmpty()) return
        availableExtensionsSourcesData = extensions
            .flatMap { ext -> ext.sources.map { it.toStubSource() } }
            .associateBy { it.id }
    }

    fun getSourceData(id: Long) = availableExtensionsSourcesData[id]

    /**
     * Loads and registers the installed extensions. Safe to call again: every extension is judged
     * again, so one can move between loaded and not loaded in either direction, while extensions
     * that still pass keep the instances they already had.
     */
    private suspend fun loadExtensions() = loadMutex.withLock {
        SourceIconGeneration.bump()
        try {
            val extensions = ExtensionLoader.loadExtensions(context, loadedExtensionMapFlow.value)

            loadedExtensionMapFlow.value = extensions
                .filterIsInstance<Extension.Loaded>()
                .associateBy { it.pkgName }

            notLoadedExtensionMapFlow.value = extensions
                .filterIsInstance<Extension.NotLoaded>()
                .associateBy { it.pkgName }
                // SY -->
                .filterNotBlacklisted()
            // SY <--

            // Newly loaded extensions have no status derived from the store index yet
            refreshStatuses()
            loadSuccessState.value = true
            true
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e) { "Failed to load extensions" }
            false
        } finally {
            // Release anything waiting on the extensions whether or not the load worked
            initialized.complete(Unit)
        }
    }

    // SY -->
    private fun <T : Extension> Map<String, T>.filterNotBlacklisted(): Map<String, T> {
        val blacklistEnabled = preferences.enableSourceBlacklist.get()
        return filterNot { (_, extension) ->
            extension.isBlacklisted(blacklistEnabled)
                .also {
                    if (it) this@ExtensionManager.xLogD("Removing blacklisted extension: (name: %s, pkgName: %s)!", extension.name, extension.pkgName)
                }
        }
    }

    private fun Extension.isBlacklisted(blacklistEnabled: Boolean = preferences.enableSourceBlacklist.get()): Boolean {
        return pkgName in BlacklistedSources.BLACKLISTED_EXTENSIONS && blacklistEnabled
    }
    // SY <--

    /**
     * Finds the available extensions in the stores and updates [availableExtensionListFlow].
     */
    // SY -->
    @Volatile
    private var lastCatalogFetchAt = 0L
    // SY <--

    suspend fun findAvailableExtensions(
        // SY -->
        force: Boolean = false,
        // SY <--
    ) {
        // SY -->
        // The catalog is megabytes of JSON/protobuf; refetching it on every
        // tab visit burns CPU and data on low-end phones for no new result.
        if (!force &&
            availableExtensionListFlow.value.isNotEmpty() &&
            System.currentTimeMillis() - lastCatalogFetchAt < CATALOG_FRESH_MS
        ) {
            return
        }
        // SY <--
        // SY -->
        val result = try {
            fetchExtensions()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            withContext(Dispatchers.Main) { context.toast(MR.strings.extension_api_error) }
            return
        }

        if (result.failedStores.isNotEmpty()) {
            // A dead store is an error to report, not an empty catalog.
            withContext(Dispatchers.Main) {
                context.toast(
                    context.stringResource(
                        SYMR.strings.extension_store_fetch_failed,
                        result.failedStores.joinToString { it.name },
                    ),
                )
            }
            if (result.allFailed) {
                // Keep the previous listings and retry on the next visit.
                return
            }
        }
        setAvailableExtensions(result.extensions, result.failedStores)
        lastCatalogFetchAt = System.currentTimeMillis()
        // SY <--
    }

    /**
     * Refreshes the stores and their listings like [findAvailableExtensions], then notifies about the
     * installed extensions that have an update. Stays silent when the stores can't be reached.
     */
    suspend fun checkForUpdates() {
        // SY -->
        // Startup shouldn't pay a full catalog fetch every launch; the
        // periodic auto-update worker covers the background cadence.
        val now = System.currentTimeMillis()
        if (now - preferences.lastExtensionUpdateCheck.get() < UPDATE_CHECK_INTERVAL_MS) {
            return
        }
        // SY <--
        // SY -->
        val result = try {
            updateExtensionStores(preferences.disabledExtensionStores.get())
            fetchExtensions()
        } catch (e: Exception) {
            // A failed check must not silence update checks for the whole
            // interval; only a successful fetch stamps the time (E3-12).
            logcat(LogPriority.ERROR, e)
            return
        }
        if (result.allFailed) return
        preferences.lastExtensionUpdateCheck.set(now)

        initialized.await()
        // P18-805: catalog scan off the main thread.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            setAvailableExtensions(result.extensions, result.failedStores)
        }
        // SY <--

        val names = (loadedExtensionMapFlow.value.values + notLoadedExtensionMapFlow.value.values)
            .filter {
                it.hasUpdate /* SY --> */ && !it.isBlacklisted() /* SY <-- */
            }
            .map { it.name }
        if (names.isNotEmpty()) {
            extensionUpdateNotifier.promptUpdates(names)
        }
    }

    // SY -->
    private suspend fun fetchExtensions(): ExtensionFetchResult {
        // SY <--
        // SY -->
        // One door for catalog fetches: every caller refreshes the shared
        // freshness timestamp the tab-visit throttle reads.
        val extensions = extensionStoreRepository.fetchExtensions(preferences.disabledExtensionStores.get())
        lastCatalogFetchAt = System.currentTimeMillis()
        return extensions
        // SY <--
    }

    // SY -->

    /**
     * Seeds the built-in stores once: the default store active, the
     * other built-in stores present but switched off. While seeding is
     * still pending the switched-off state is enforced (a process death
     * mid-seeding must not flip it on); once seeded, the user's own
     * toggles are left alone. A failed fetch (e.g.
     * offline first launch) retries on the next launch. The default
     * store has its own
     * one-shot flag so installs upgrading from before it existed (built-ins
     * already seeded) still get it added once, while deleting it afterwards
     * is respected.
     */
    // P22 D22-1: set when seeding just failed this launch, so applyOwnStoreDefault
    // does not immediately repeat the same fetch.
    @Volatile private var seedingFailedThisLaunch = false

    /** Exponential backoff after repeated seeding failures: 1h, 2h, 4h ... capped at 24h. */
    private fun seedingBackedOff(): Boolean {
        val failures = preferences.storeSeedingFailures.get()
        if (failures < 3) return false
        val waitMs = minOf(24L, 1L shl minOf(failures - 3, 5)) * 60 * 60 * 1000
        return System.currentTimeMillis() - preferences.storeSeedingLastFailure.get() < waitMs
    }

    private fun recordSeedingFailure() {
        val failures = preferences.storeSeedingFailures.get() + 1
        preferences.storeSeedingFailures.set(failures)
        preferences.storeSeedingLastFailure.set(System.currentTimeMillis())
        seedingFailedThisLaunch = true
        logcat(LogPriority.WARN) { "Built-in store seeding failed ($failures in a row); will retry with backoff" }
        if (failures == 3) {
            // Surface it once instead of retrying silently forever (D22-1).
            context.toast("Store ekstensi bawaan gagal dimuat. Akan dicoba lagi nanti.")
        }
    }

    private fun recordSeedingSuccess() {
        if (preferences.storeSeedingFailures.get() != 0) {
            preferences.storeSeedingFailures.set(0)
        }
    }

    private suspend fun seedBuiltInStores() {
        val seedBuiltIns = !preferences.seededExtensionStores.get()
        val seedOwnStore = !preferences.seededOwnExtensionStore.get()
        if (!seedBuiltIns && !seedOwnStore) return
        if (seedingBackedOff()) return
        val existing = extensionStoreRepository.getAll()
        var builtInsSeeded = true
        var ownStoreSeeded = true
        for ((indexUrl, enabledByDefault) in BUILT_IN_STORES) {
            val isOwnStore = indexUrl == OWN_STORE_INDEX_URL
            if (isOwnStore && !seedOwnStore) continue
            if (!isOwnStore && !seedBuiltIns) continue
            val existingUrls = existing.map { it.indexUrl }
            val alreadyThere = BuiltInStoreMatcher.matchingUrls(indexUrl, existingUrls).isNotEmpty()
            if (!enabledByDefault) {
                // Switch off before inserting, and enforce off while seeding
                // is still pending: dying between the DB insert and the
                // (async) preference write must not leave a seeded-off store
                // on for good. Only a genuine built-in address matches, so a
                // foreign store is never touched here.
                val toDisable = BuiltInStoreMatcher.urlsToEnforceDisabled(
                    indexUrl,
                    existingUrls,
                    seedingPending = true,
                )
                val disabled = preferences.disabledExtensionStores.get()
                if (!disabled.containsAll(toDisable)) {
                    preferences.disabledExtensionStores.set(disabled + toDisable)
                }
            }
            if (alreadyThere) continue
            val inserted = extensionStoreRepository.insert(indexUrl).isSuccess
            if (!inserted) {
                if (isOwnStore) ownStoreSeeded = false else builtInsSeeded = false
                continue
            }
            if (!enabledByDefault) {
                // A store index can redirect (legacy index_v2), in which
                // case it is stored under the target URL; disable that
                // address too so the seeded-off state cannot slip off.
                val storedUrls = BuiltInStoreMatcher.matchingUrls(
                    indexUrl,
                    extensionStoreRepository.getAll().map { it.indexUrl },
                )
                preferences.disabledExtensionStores.set(
                    preferences.disabledExtensionStores.get() + indexUrl + storedUrls,
                )
            }
        }
        if ((seedBuiltIns && !builtInsSeeded) || (seedOwnStore && !ownStoreSeeded)) {
            recordSeedingFailure()
        } else {
            recordSeedingSuccess()
        }
        var seededAny = false
        if (seedBuiltIns && builtInsSeeded) {
            preferences.seededExtensionStores.set(true)
            seededAny = true
        }
        if (seedOwnStore && ownStoreSeeded) {
            preferences.seededOwnExtensionStore.set(true)
            seededAny = true
        }
        if (seededAny && !context.isMeteredNetwork()) {
            findAvailableExtensions(force = true)
        }
    }

    /**
     * One-shot 2.0.0 default change for installs seeded under the old
     * default: switch the default store on and the previous default off
     * exactly once. Later user toggles are respected. If the default
     * store cannot be added yet (offline first launch), retry next launch.
     */
    private suspend fun applyOwnStoreDefault() {
        if (preferences.ownStoreDefaultApplied.get()) return
        // Only installs that already seeded built-in stores under the old
        // default get the one-shot switch. A fresh install or a restore
        // (stores arrived from backup, seeded flag unset) keeps its choice.
        if (!preferences.seededExtensionStores.get()) {
            preferences.ownStoreDefaultApplied.set(true)
            return
        }
        fun matchingUrls(indexUrl: String, stores: List<ExtensionStore>): Set<String> {
            // Exact host + owner/repo only: a foreign store carrying the
            // marker in its path must not be switched on as the default.
            return BuiltInStoreMatcher.matchingUrls(indexUrl, stores.map { it.indexUrl }) + indexUrl
        }
        var stores = extensionStoreRepository.getAll()
        if (BuiltInStoreMatcher.matchingUrls(OWN_STORE_INDEX_URL, stores.map { it.indexUrl }).isEmpty()) {
            if (!extensionStoreRepository.insert(OWN_STORE_INDEX_URL).isSuccess) return
            stores = extensionStoreRepository.getAll()
        }
        val disabled = preferences.disabledExtensionStores.get()
        val updated = disabled -
            matchingUrls(OWN_STORE_INDEX_URL, stores) +
            matchingUrls(KEIYOUSHI_STORE_INDEX_URL, stores)
        if (updated != disabled) {
            preferences.disabledExtensionStores.set(updated)
        }
        preferences.ownStoreDefaultApplied.set(true)
        findAvailableExtensions(force = true)
    }

    /**
     * Checks enabled stores for newer versions of installed extensions and
     * notifies the user. Extensions stay system-installed (so they survive
     * deleting the app): with the Shizuku installer chosen and ready they
     * update silently in the background, otherwise updating goes through
     * the system installer from the "Update all" button, which asks per
     * extension. Returns how many updates are still waiting.
     */
    suspend fun checkExtensionUpdatesInBackground(): Int {
        if (!preferences.autoUpdateExtensions.get()) return 0
        // Second gate behind the worker's UNMETERED constraint: catalog
        // fetches and silent installs never spend mobile data while the
        // unmetered-only gate is on, whoever calls this.
        if (basePreferences.updatesUnmeteredOnly.get() && context.isMeteredNetwork()) {
            logcat(LogPriority.INFO) { "Extension update check skipped: metered network" }
            return 0
        }
        val result = try {
            updateExtensionStores(preferences.disabledExtensionStores.get())
            fetchExtensions()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Extension update check: failed to fetch catalogs" }
            return 0
        }
        if (result.allFailed) return 0
        val available = result.extensions
        initialized.await()
        setAvailableExtensions(available, result.failedStores)

        val updates = (loadedExtensionMapFlow.value.values + notLoadedExtensionMapFlow.value.values)
            .filter { installed ->
                installed.hasUpdate && !installed.isBlacklisted() &&
                    installed.findUpdate(available)?.libVersion in ExtensionLoader.SUPPORTED_LIB_VERSIONS
            }
            .distinctBy { it.pkgName }

        // With Shizuku chosen and ready, updates install silently but stay
        // system-installed. Otherwise nothing installs in the background:
        // the user is notified and updates via "Update all".
        // SY -->
        // Silent installs start ExtensionInstallService as a foreground
        // service from the background. Android 12+ only allows that with a
        // battery-optimization exemption (among few others); without it
        // every run downloaded the APK, failed to start the service, and
        // repeated 12 hours later, silently if notifications were denied
        // too (K7-01). Without the exemption, don't download at all:
        // notify-only, like the non-Shizuku path.
        val canInstallSilently = installer.installerMode() == BasePreferences.ExtensionInstaller.SHIZUKU &&
            installer.isShizukuReady() &&
            context.powerManager.isIgnoringBatteryOptimizations(context.packageName)
        if (
            installer.installerMode() == BasePreferences.ExtensionInstaller.SHIZUKU &&
            installer.isShizukuReady() && !canInstallSilently
        ) {
            logcat(LogPriority.WARN) {
                "Shizuku auto-update skipped: no battery-optimization exemption, " +
                    "background foreground-service start would be refused"
            }
        }
        // SY <--
        val waiting = if (canInstallSilently) {
            val failed = mutableListOf<String>()
            // SY -->
            // Total deadline for the run (B8-02): this worker has no
            // foreground service, so the system stops it after ~10 minutes;
            // 5 installs x 5 minutes could never fit. Stop starting new
            // installs once the budget is spent, the rest wait (notified)
            // for the next run instead of being killed mid-download.
            val deadline = System.currentTimeMillis() + AUTO_UPDATE_BUDGET_MS
            val queue = updates.take(MAX_AUTO_UPDATES_PER_RUN)
            for ((index, installed) in queue.withIndex()) {
                // Uninstalled while earlier updates were installing: not a
                // failure, and never something to reinstall or prompt for.
                if (installed.pkgName !in loadedExtensionMapFlow.value &&
                    installed.pkgName !in notLoadedExtensionMapFlow.value
                ) {
                    continue
                }
                val remainingMs = deadline - System.currentTimeMillis()
                if (remainingMs <= 0) {
                    failed += queue.drop(index).map { it.name }
                    break
                }
                val step = withTimeoutOrNull(minOf(5.minutes.inWholeMilliseconds, remainingMs).milliseconds) {
                    updateExtension(installed).first {
                        it == InstallStep.Installed || it == InstallStep.Error || it == InstallStep.Idle
                    }
                }
                if (step != InstallStep.Installed) {
                    logcat(LogPriority.WARN) { "Shizuku auto-update failed for ${installed.pkgName}: $step" }
                    failed += installed.name
                }
            }
            // SY <--
            failed + updates.drop(MAX_AUTO_UPDATES_PER_RUN).map { it.name }
        } else {
            updates.map { it.name }
        }
        if (waiting.isNotEmpty()) {
            extensionUpdateNotifier.promptUpdates(waiting)
        }
        return waiting.size
    }
    // SY <--

    // SY -->
    @Volatile
    private var failedStoreSigningKeys: Set<String> = emptySet()
    // SY <--

    private fun setAvailableExtensions(
        extensions: List<Extension.Available>,
        // SY -->
        failedStores: List<ExtensionStore> = emptyList(),
        // SY <--
    ) {
        enableAdditionalSubLanguages(extensions)

        availableExtensionListFlow.value = extensions
        // SY -->
        failedStoreSigningKeys = failedStores.mapTo(HashSet()) { it.signingKey }
        // SY <--
        refreshStatuses()
        setupAvailableExtensionsSourcesDataMap(extensions)
    }

    /**
     * Enables the additional sub-languages in the app first run. This addresses
     * the issue where users still need to enable some specific languages even when
     * the device language is inside that major group. As an example, if a user
     * has a zh device language, the app will also enable zh-Hans and zh-Hant.
     *
     * If the user have already changed the enabledLanguages preference value once,
     * the new languages will not be added to respect the user enabled choices.
     */
    private fun enableAdditionalSubLanguages(extensions: List<Extension.Available>) {
        if (subLanguagesEnabledOnFirstRun || extensions.isEmpty()) {
            return
        }

        // Use the source lang as some aren't present on the extension level.
        val availableLanguages = extensions
            .flatMap(Extension.Available::sources)
            .distinctBy(Extension.Available.Source::lang)
            .map(Extension.Available.Source::lang)

        val deviceLanguage = Locale.getDefault().language
        val languagesToEnable = availableLanguages.filter {
            it != deviceLanguage && it.startsWith(deviceLanguage)
        }

        // Union with the current value: a restored/manual choice that
        // arrived before the first catalog must not be reset to default.
        preferences.enabledLanguages.set(preferences.enabledLanguages.get() + languagesToEnable)
        subLanguagesEnabledOnFirstRun = true
    }

    /**
     * Returns a flow of the installation process for the given extension. It will complete
     * once the extension is installed or throws an error. The process will be canceled if
     * unsubscribed before its completion.
     *
     * @param extension The extension to be installed.
     */
    fun installExtension(extension: Extension.Available): Flow<InstallStep> {
        return installer.downloadAndInstall(extension)
    }

    /**
     * Returns a flow of the installation process for the given extension. It will complete
     * once the extension is updated or throws an error. The process will be canceled if
     * unsubscribed before its completion.
     *
     * @param extension The extension to be updated.
     */
    fun updateExtension(extension: Extension.Installed): Flow<InstallStep> {
        // Resolve at collection time against what is installed now, not
        // against the snapshot the caller queued earlier: batch and
        // auto-update queues can sit for minutes per extension, and an
        // extension the user uninstalled (or already updated) meanwhile
        // must not be installed again. Idle ends the queue item instead
        // of an empty flow, which first {} collectors would throw on.
        return flow {
            val currentInstalled =
                loadedExtensionMapFlow.value.values + notLoadedExtensionMapFlow.value.values
            val update = resolveExtensionUpdate(
                snapshot = extension,
                currentInstalled = currentInstalled,
                available = availableExtensionListFlow.value,
            )
            if (update == null) {
                emit(InstallStep.Idle)
            } else {
                val current = currentInstalled.first { it.pkgName == extension.pkgName }
                emitAll(installer.downloadAndInstall(update, !current.isShared))
            }
        }
    }

    fun cancelInstallUpdateExtension(extension: Extension) {
        installer.cancelInstall(extension.pkgName)
    }

    /**
     * Sets to "installing" status of an extension installation.
     *
     * @param downloadId The id of the download.
     */
    fun setInstalling(downloadId: Long) {
        installer.updateInstallStep(downloadId, InstallStep.Installing)
    }

    fun updateInstallStep(downloadId: Long, step: InstallStep) {
        installer.updateInstallStep(downloadId, step)
    }

    /**
     * Uninstalls the extension that matches the given package name.
     *
     * @param extension The extension to uninstall.
     */
    fun uninstallExtension(extension: Extension.Installed) {
        installer.uninstallApk(extension.pkgName)
    }

    // SY -->

    /**
     * Only our own store's system-installed extensions may go through the
     * silent Shizuku path: the store that vouches for the apk's signing key
     * must be the built-in own store. Keiyoushi/other-store, unsigned,
     * untrusted and privately installed extensions keep the normal route
     * (Android dialog, or instant private delete), so a privileged shell
     * is never pointed at a package we did not ship.
     */
    fun isOwnStoreExtension(extension: Extension.Installed): Boolean =
        ShizukuUninstallGate.isEligible(extension, OWN_STORE_INDEX_URL)

    data class SilentUninstallResult(
        val removed: List<Extension.Installed>,
        /** Still to uninstall through the normal per-package route. */
        val fallback: List<Extension.Installed>,
        /** Why Shizuku was not used at all, when that is what happened. */
        val unavailableReason: String?,
    )

    /**
     * Tries Shizuku for the eligible part of a multi-select uninstall.
     * Everything not eligible, everything Shizuku failed on, and everything
     * when Shizuku is missing/not running/denied comes back as [fallback]
     * for the existing Android-dialog queue.
     */
    suspend fun uninstallExtensionsSilently(
        extensions: List<Extension.Installed>,
        onProgress: (extension: Extension.Installed, index: Int, total: Int) -> Unit,
    ): SilentUninstallResult {
        // Re-validate at execution time against the current registry, not
        // the (possibly stale) objects the UI selected: a package that is
        // no longer installed, or whose store/signature changed since the
        // selection, falls back to the dialog route (S-01).
        val registry: Map<String, Extension.Installed> =
            loadedExtensionMapFlow.value + notLoadedExtensionMapFlow.value
        val fresh = extensions.mapNotNull { registry[it.pkgName] }
        val eligible = fresh.filter { isOwnStoreExtension(it) }
        val eligiblePkgs = eligible.mapTo(mutableSetOf()) { it.pkgName }
        val rest = extensions.filter { it.pkgName !in eligiblePkgs }
        if (eligible.isEmpty()) {
            return SilentUninstallResult(emptyList(), extensions, null)
        }
        val byPkg = eligible.associateBy { it.pkgName }
        return when (
            val outcome = ShizukuUninstaller.uninstall(
                context,
                eligible.map { it.pkgName },
            ) { pkgName, index, total ->
                byPkg[pkgName]?.let { onProgress(it, index, total) }
            }
        ) {
            is ShizukuUninstaller.Outcome.Done -> SilentUninstallResult(
                removed = outcome.removed.mapNotNull { byPkg[it] },
                fallback = rest + outcome.failed.mapNotNull { byPkg[it] },
                unavailableReason = null,
            )
            is ShizukuUninstaller.Outcome.Unavailable -> SilentUninstallResult(
                removed = emptyList(),
                fallback = extensions,
                unavailableReason = outcome.reason,
            )
        }
    }
    // SY <--

    /**
     * Adds the given extension to the list of trusted extensions. It also loads in background the
     * now trusted extensions.
     *
     * @param extension the extension to trust
     */
    fun trust(extension: Extension.NotLoaded) {
        val reason = extension.reason as? Extension.NotLoaded.Reason.Untrusted ?: return
        notLoadedExtensionMapFlow.value[extension.pkgName] ?: return

        // Loading it again is left to the reload triggered by the trust change
        trustExtension.trust(extension.pkgName, extension.versionCode, reason.signatureHash)
    }

    // SY -->

    /**
     * Trusts the named untrusted extensions at once. The caller passes
     * only the ones currently visible, so a search filter or the hidden
     * list can never make Trust All vouch for an extension the user is
     * not looking at. Returns how many there were.
     */
    fun trustAllUntrusted(onlyPkgNames: Set<String>): Int {
        val untrusted = notLoadedExtensionMapFlow.value.values
            .filter {
                it.pkgName in onlyPkgNames &&
                    it.reason is Extension.NotLoaded.Reason.Untrusted
            }
        trustExtension.trustAll(untrusted)
        return untrusted.size
    }
    // SY <--

    /**
     * Registers the given extension in this and the source managers.
     *
     * @param extension The extension to be registered.
     */
    private fun registerExtension(extension: Extension.Loaded) {
        // SY -->
        if (extension.isBlacklisted()) {
            xLogD("Removing blacklisted extension: (name: %s, pkgName: %s)!", extension.name, extension.pkgName)
            return
        }
        // SY <--

        loadedExtensionMapFlow.update { it + extension }
    }

    /**
     * Unregisters the extension in this and the source managers given its package name. Note this
     * method is called for every uninstalled application in the system.
     *
     * @param pkgName The package name of the uninstalled application.
     */
    private fun unregisterExtension(pkgName: String) {
        loadedExtensionMapFlow.update { it - pkgName }
        notLoadedExtensionMapFlow.update { it - pkgName }
    }

    /**
     * Listener which receives events of the extensions being installed, updated or removed.
     */
    private inner class InstallationListener : ExtensionInstallReceiver.Listener {

        override suspend fun onExtensionLoaded(extension: Extension.Loaded) {
            loadMutex.withLock {
                registerExtension(extension)
                notLoadedExtensionMapFlow.update { it - extension.pkgName }
                refreshStatuses()
            }
            // SY -->
            // Warm the JS engine up after an install/update so a source's
            // first script does not pay for it. Failure is log-only inside
            // warmup, never a toast.
            scope.launch { javaScriptEngine.warmup() }
            // SY <--
        }

        override suspend fun onExtensionNotLoaded(extension: Extension.NotLoaded) = loadMutex.withLock {
            loadedExtensionMapFlow.update { it - extension.pkgName }
            notLoadedExtensionMapFlow.update { it + extension }
            refreshStatuses()
        }

        override suspend fun onPackageUninstalled(pkgName: String) = loadMutex.withLock {
            ExtensionLoader.uninstallPrivateExtension(context, pkgName)
            unregisterExtension(pkgName)
            updatePendingUpdatesCount()
        }
    }

    /**
     * Derives what the store listings say about every installed extension, loaded or not. Without any
     * listing there's nothing to derive from, so they're left as they are rather than marked obsolete.
     */
    private fun refreshStatuses() {
        val available = availableExtensionListFlow.value
        if (available.isNotEmpty()) {
            // P18-805: index the catalog once instead of scanning it per extension.
            val byPkg = available.groupBy { it.pkgName }
            loadedExtensionMapFlow.update { current ->
                val updated = current.mapValues { (_, extension) ->
                    val candidates = byPkg[extension.pkgName].orEmpty()
                    val listing = extension.findListing(candidates)
                    extension.copy(
                        hasUpdate = extension.findUpdate(available) != null,
                        // SY -->
                        // No listing because its store is unreachable is not
                        // obsolete; keep the previous verdict for those.
                        isObsolete = if (listing == null &&
                            extension.signatures.any { it in failedStoreSigningKeys }
                        ) {
                            extension.isObsolete
                        } else {
                            listing == null
                        },
                        // SY <--
                        store = if (stores.isEmpty()) extension.store else extension.pickStore(),
                        // SY -->
                        isRedundant = extension.isBlacklisted(),
                        // SY <--
                    )
                }
                if (updated.values.map { it.statusSignature() } == current.values.map { it.statusSignature() }) {
                    current
                } else {
                    updated
                }
            }
            notLoadedExtensionMapFlow.update { current ->
                val updated = current.mapValues { (_, extension) ->
                    val candidates = byPkg[extension.pkgName].orEmpty()
                    extension.copy(
                        hasUpdate = extension.findUpdate(candidates) != null,
                        store = if (stores.isEmpty()) extension.store else extension.pickStore(candidates),
                    )
                }
                if (updated.values.map { it.statusSignature() } == current.values.map { it.statusSignature() }) {
                    current
                } else {
                    updated
                }
            }
        }
        updatePendingUpdatesCount()
    }

    private fun Extension.Installed.statusSignature(): List<Any?> = listOf(
        pkgName,
        versionCode,
        hasUpdate,
        store?.indexUrl,
        (this as? Extension.Loaded)?.isObsolete,
        (this as? Extension.Loaded)?.isRedundant,
    )

    /**
     * Several stores can share a signing key, so one that lists the extension names where it comes from better
     * than whichever of them was added first.
     */
    private fun Extension.Installed.pickStore(
        candidates: List<Extension.Available> = availableExtensionListFlow.value.filter { it.pkgName == pkgName },
    ): ExtensionStore? {
        val signingStores = stores.filter { it.signingKey in signatures }
        val listedBy = candidates.mapTo(HashSet()) { it.store.indexUrl }
        return signingStores.firstOrNull { it.indexUrl in listedBy } ?: signingStores.firstOrNull()
    }

    private fun assignStores(stores: List<ExtensionStore>) {
        this.stores = stores
        val byPkg = availableExtensionListFlow.value.groupBy { it.pkgName }
        loadedExtensionMapFlow.update { extensions ->
            extensions.mapValues { (_, extension) ->
                extension.copy(store = extension.pickStore(byPkg[extension.pkgName].orEmpty()))
            }
        }
        notLoadedExtensionMapFlow.update { extensions ->
            extensions.mapValues { (_, extension) ->
                extension.copy(store = extension.pickStore(byPkg[extension.pkgName].orEmpty()))
            }
        }
    }

    private fun updatePendingUpdatesCount() {
        val pendingUpdateCount = (loadedExtensionMapFlow.value.values + notLoadedExtensionMapFlow.value.values)
            .count { it.hasUpdate }
        preferences.extensionUpdatesCount.set(pendingUpdateCount)
        if (pendingUpdateCount == 0) {
            extensionUpdateNotifier.dismiss()
        }
    }

    private operator fun <T : Extension> Map<String, T>.plus(extension: T) = plus(extension.pkgName to extension)

    /**
     * Extensions are loaded in the background, so this flow only starts emitting once that finished.
     */
    private fun <T : Extension> StateFlow<Map<String, T>>.mapExtensionsWhenInitialized(): Flow<List<T>> {
        return onStart { initialized.await() }.map { it.values.toList() }
    }

    // SY -->
    companion object {
        private val LOAD_RETRY_DELAYS_MS = longArrayOf(2_000, 5_000, 15_000, 30_000)

        /**
         * The update for [snapshot] as installed right now, or null when it
         * is no longer installed, already up to date, or no longer listed.
         */
        internal fun resolveExtensionUpdate(
            snapshot: Extension.Installed,
            currentInstalled: Collection<Extension.Installed>,
            available: Collection<Extension.Available>,
        ): Extension.Available? {
            val current = currentInstalled.firstOrNull { it.pkgName == snapshot.pkgName }
                ?: return null
            return current.findUpdate(available)
        }

        // Silent installs are capped low per run; the rest are notified and
        // wait for the next run or a manual "Update all", instead of a
        // background run quietly installing dozens of APKs at once.
        private const val MAX_AUTO_UPDATES_PER_RUN = 5

        // SY --> per-run silent-install budget, under the ~10 min non-FGS worker limit (B8-02)
        private const val AUTO_UPDATE_BUDGET_MS = 8 * 60 * 1000L
        private const val CATALOG_FRESH_MS = 15 * 60 * 1000L
        private const val UPDATE_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

        private const val OWN_STORE_INDEX_URL = BuiltInStoreMatcher.OWN_STORE_INDEX_URL

        private const val KEIYOUSHI_STORE_INDEX_URL = BuiltInStoreMatcher.KEIYOUSHI_STORE_INDEX_URL

        private val BUILT_IN_STORES = BuiltInStoreMatcher.BUILT_IN_STORES
    }
    // SY <--
}
