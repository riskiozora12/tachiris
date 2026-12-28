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
import eu.kanade.tachiyomi.extension.api.ExtensionUpdateNotifier
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.extension.util.ExtensionInstallReceiver
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.util.system.isMeteredNetwork
import eu.kanade.tachiyomi.util.system.toast
import exh.log.xLogD
import exh.source.BlacklistedSources
import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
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
import mihon.domain.extension.interactor.UpdateExtensionStores
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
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
    // SY <--
) {

    private val initialized = CompletableDeferred<Unit>()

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
            seedBuiltInStores()
            applyOwnStoreDefault()
        }
        // SY <--
        scope.launch(Dispatchers.IO) {
            loadExtensions()
            ExtensionInstallReceiver(InstallationListener(), scope).register(context)

            // Everything the load decision rests on can change while running, so decide again
            merge(
                trustExtension.changes(),
                preferences.enabledContentWarnings.changes().distinctUntilChanged().drop(1).map {},
                preferences.applyContentWarningsToInstalled.changes().distinctUntilChanged().drop(1).map {},
                // SY -->
                preferences.disabledExtensionStores.changes().distinctUntilChanged().drop(1).map {},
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

    suspend fun getExtensionPackage(sourceId: Long): String? {
        return getLoadedExtensions().find { extension ->
            extension.sources.any { it.id == sourceId }
        }
            ?.pkgName
    }

    fun getExtensionPackageAsFlow(sourceId: Long): Flow<String?> {
        return loadedExtensionsFlow.map { extensions ->
            extensions.find { extension ->
                extension.sources.any { it.id == sourceId }
            }
                ?.pkgName
        }
    }

    // SY -->
    suspend fun getAppIconForSource(sourceId: Long): Drawable? {
        val pkgName = getExtensionPackage(sourceId)

        if (pkgName != null) {
            return iconMap[pkgName] ?: iconMap.getOrPut(pkgName) {
                ExtensionLoader.getExtensionPackageInfoFromPkgName(context, pkgName)!!.applicationInfo!!
                    .loadIcon(context.packageManager)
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
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to load extensions" }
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
        val extensions: List<Extension.Available> = try {
            fetchExtensions()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            withContext(Dispatchers.Main) { context.toast(MR.strings.extension_api_error) }
            return
        }

        setAvailableExtensions(extensions)
        // SY -->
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
        preferences.lastExtensionUpdateCheck.set(now)
        // SY <--
        val extensions = try {
            updateExtensionStores(preferences.disabledExtensionStores.get())
            fetchExtensions()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            return
        }

        initialized.await()
        setAvailableExtensions(extensions)

        val names = (loadedExtensionMapFlow.value.values + notLoadedExtensionMapFlow.value.values)
            .filter {
                it.hasUpdate /* SY --> */ && !it.isBlacklisted() /* SY <-- */
            }
            .map { it.name }
        if (names.isNotEmpty()) {
            extensionUpdateNotifier.promptUpdates(names)
        }
    }

    private suspend fun fetchExtensions(): List<Extension.Available> {
        // SY -->
        return extensionStoreRepository.fetchExtensions(preferences.disabledExtensionStores.get())
        // SY <--
    }

    // SY -->
    /**
     * Seeds the built-in stores once: our own TachiRust store active,
     * Keiyoushi and Yuzono present but switched off. Stores the user already
     * added are left as they are, and a failed fetch (e.g. offline first
     * launch) retries on the next launch. Our own store has its own
     * one-shot flag so installs upgrading from before it existed (built-ins
     * already seeded) still get it added once, while deleting it afterwards
     * is respected.
     */
    private suspend fun seedBuiltInStores() {
        val seedBuiltIns = !preferences.seededExtensionStores.get()
        val seedOwnStore = !preferences.seededOwnExtensionStore.get()
        if (!seedBuiltIns && !seedOwnStore) return
        val existing = extensionStoreRepository.getAll()
        var builtInsSeeded = true
        var ownStoreSeeded = true
        for ((indexUrl, enabledByDefault) in BUILT_IN_STORES) {
            val isOwnStore = indexUrl == OWN_STORE_INDEX_URL
            if (isOwnStore && !seedOwnStore) continue
            if (!isOwnStore && !seedBuiltIns) continue
            val alreadyThere = existing.any { store ->
                store.indexUrl == indexUrl ||
                    BUILT_IN_STORE_MARKERS[indexUrl]?.any { it in store.indexUrl } == true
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
                val storedUrl = extensionStoreRepository.getAll().firstOrNull { store ->
                    store.indexUrl == indexUrl ||
                        BUILT_IN_STORE_MARKERS[indexUrl]?.any { it in store.indexUrl } == true
                }?.indexUrl
                preferences.disabledExtensionStores.set(
                    preferences.disabledExtensionStores.get() + setOfNotNull(indexUrl, storedUrl),
                )
            }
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
        if (seededAny) {
            findAvailableExtensions(force = true)
        }
    }

    /**
     * One-shot 2.0.0 default change for installs seeded under the old
     * default (own store off, Keiyoushi on): switch our store on and
     * Keiyoushi off exactly once. Later user toggles are respected. If our
     * store cannot be added yet (offline first launch), retry next launch.
     */
    private suspend fun applyOwnStoreDefault() {
        if (preferences.ownStoreDefaultApplied.get()) return
        fun matchingUrls(indexUrl: String, stores: List<ExtensionStore>): Set<String> {
            val markers = BUILT_IN_STORE_MARKERS[indexUrl].orEmpty()
            return stores
                .filter { it.indexUrl == indexUrl || markers.any { marker -> marker in it.indexUrl } }
                .map { it.indexUrl }
                .toSet() + indexUrl
        }
        var stores = extensionStoreRepository.getAll()
        if (stores.none { OWN_STORE_INDEX_URL == it.indexUrl ||
                BUILT_IN_STORE_MARKERS[OWN_STORE_INDEX_URL]?.any { marker -> marker in it.indexUrl } == true }
        ) {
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
        val available = try {
            updateExtensionStores(preferences.disabledExtensionStores.get())
            fetchExtensions()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Extension update check: failed to fetch catalogs" }
            return 0
        }
        initialized.await()
        setAvailableExtensions(available)

        val updates = (loadedExtensionMapFlow.value.values + notLoadedExtensionMapFlow.value.values)
            .filter { installed ->
                installed.hasUpdate && !installed.isBlacklisted() &&
                    installed.findUpdate(available)?.libVersion in ExtensionLoader.SUPPORTED_LIB_VERSIONS
            }
            .distinctBy { it.pkgName }

        // With Shizuku chosen and ready, updates install silently but stay
        // system-installed. Otherwise nothing installs in the background:
        // the user is notified and updates via "Update all".
        val waiting = if (
            installer.installerMode() == BasePreferences.ExtensionInstaller.SHIZUKU &&
            installer.isShizukuReady()
        ) {
            val failed = mutableListOf<String>()
            for (installed in updates.take(MAX_AUTO_UPDATES_PER_RUN)) {
                val step = withTimeoutOrNull(5.minutes) {
                    updateExtension(installed).first {
                        it == InstallStep.Installed || it == InstallStep.Error || it == InstallStep.Idle
                    }
                }
                if (step != InstallStep.Installed) {
                    logcat(LogPriority.WARN) { "Shizuku auto-update failed for ${installed.pkgName}: $step" }
                    failed += installed.name
                }
            }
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

    private fun setAvailableExtensions(extensions: List<Extension.Available>) {
        enableAdditionalSubLanguages(extensions)

        availableExtensionListFlow.value = extensions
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
        val defaultLanguages = preferences.enabledLanguages.defaultValue()
        val languagesToEnable = availableLanguages.filter {
            it != deviceLanguage && it.startsWith(deviceLanguage)
        }

        preferences.enabledLanguages.set(defaultLanguages + languagesToEnable)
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
        val update = extension.findUpdate(availableExtensionListFlow.value) ?: return emptyFlow()
        val isUpdateForPrivatelyInstalled = !extension.isShared
        return installer.downloadAndInstall(update, isUpdateForPrivatelyInstalled)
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
    /** Trusts every currently untrusted extension at once. Returns how many there were. */
    fun trustAllUntrusted(): Int {
        val untrusted = notLoadedExtensionMapFlow.value.values
            .filter { it.reason is Extension.NotLoaded.Reason.Untrusted }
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

        override suspend fun onExtensionLoaded(extension: Extension.Loaded) = loadMutex.withLock {
            registerExtension(extension)
            notLoadedExtensionMapFlow.update { it - extension.pkgName }
            refreshStatuses()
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
            loadedExtensionMapFlow.update { current ->
                current.mapValues { (_, extension) ->
                    val listing = extension.findListing(available)
                    extension.copy(
                        hasUpdate = extension.findUpdate(available) != null,
                        isObsolete = listing == null,
                        store = if (stores.isEmpty()) extension.store else extension.pickStore(),
                        // SY -->
                        isRedundant = extension.isBlacklisted(),
                        // SY <--
                    )
                }
            }
            notLoadedExtensionMapFlow.update { current ->
                current.mapValues { (_, extension) ->
                    extension.copy(
                        hasUpdate = extension.findUpdate(available) != null,
                        store = if (stores.isEmpty()) extension.store else extension.pickStore(),
                    )
                }
            }
        }
        updatePendingUpdatesCount()
    }

    /**
     * Several stores can share a signing key, so one that lists the extension names where it comes from better
     * than whichever of them was added first.
     */
    private fun Extension.Installed.pickStore(): ExtensionStore? {
        val signingStores = stores.filter { it.signingKey in signatures }
        val listedBy = availableExtensionListFlow.value
            .filter { it.pkgName == pkgName }
            .mapTo(HashSet()) { it.store.indexUrl }
        return signingStores.firstOrNull { it.indexUrl in listedBy } ?: signingStores.firstOrNull()
    }

    private fun assignStores(stores: List<ExtensionStore>) {
        this.stores = stores
        loadedExtensionMapFlow.update { extensions ->
            extensions.mapValues { (_, extension) -> extension.copy(store = extension.pickStore()) }
        }
        notLoadedExtensionMapFlow.update { extensions ->
            extensions.mapValues { (_, extension) -> extension.copy(store = extension.pickStore()) }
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
        // Silent installs are capped low per run; the rest are notified and
        // wait for the next run or a manual "Update all", instead of a
        // background run quietly installing dozens of APKs at once.
        private const val MAX_AUTO_UPDATES_PER_RUN = 5
        private const val CATALOG_FRESH_MS = 15 * 60 * 1000L
        private const val UPDATE_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

        /** Our own extension store, the active default since 2.0.0. */
        private const val OWN_STORE_INDEX_URL =
            "https://raw.githubusercontent.com/riskiozora12/tachirust-extensions/repo/index.json"

        private const val KEIYOUSHI_STORE_INDEX_URL =
            "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb"

        /** Built-in stores as index URL to enabled-by-default. Verified live 22 Dec 2026. */
        private val BUILT_IN_STORES = listOf(
            KEIYOUSHI_STORE_INDEX_URL to false,
            "https://raw.githubusercontent.com/komikku-app/extensions/repo/index.pb" to false,
            OWN_STORE_INDEX_URL to true,
        )

        /** URL fragments that mean the user already added that store under another address. */
        private val BUILT_IN_STORE_MARKERS = mapOf(
            "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb" to
                listOf("keiyoushi/extensions"),
            "https://raw.githubusercontent.com/komikku-app/extensions/repo/index.pb" to
                listOf("komikku-app/extensions", "yuzono/manga-repo", "cuong-tran/manga-repo"),
            OWN_STORE_INDEX_URL to
                listOf("riskiozora12/tachirust-extensions"),
        )
    }
    // SY <--
}
