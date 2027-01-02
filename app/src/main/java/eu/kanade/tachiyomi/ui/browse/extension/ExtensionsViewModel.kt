package eu.kanade.tachiyomi.ui.browse.extension

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.extension.interactor.GetExtensionsByType
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.system.LocaleHelper
import eu.kanade.tachiyomi.util.system.isPackageInstalled
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class ExtensionsViewModel(
    private val preferences: SourcePreferences,
    basePreferences: BasePreferences,
    private val extensionManager: ExtensionManager,
    private val getExtensions: GetExtensionsByType,
    private val context: Context,
) : ViewModel() {

    private val currentDownloads = MutableStateFlow<Map<String, InstallStep>>(hashMapOf())

    // Public so BrowseTab's search bar can observe it without subscribing to the whole state.
    val searchQuery: StateFlow<String?>
        field = MutableStateFlow(null)

    // Public so the tab badge can observe it without subscribing to the whole state.
    val updatesCount = preferences.extensionUpdatesCount.changes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), 0)

    private val isRefreshing = MutableStateFlow(false)

    private fun extensionMapper(
        map: Map<String, InstallStep>,
        hidden: Set<String>,
    ): (Extension) -> ExtensionUiModel.Item = {
        ExtensionUiModel.Item(it, map[it.pkgName] ?: InstallStep.Idle, it.pkgName in hidden)
    }

    // SY -->
    private val _showHidden = MutableStateFlow(false)
    val showHidden: StateFlow<Boolean> = _showHidden.asStateFlow()

    val hiddenCount = preferences.hiddenExtensions.changes()
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), 0)

    fun toggleShowHidden() {
        _showHidden.update { !it }
    }

    fun hideExtensions(extensions: List<Extension>) {
        preferences.hiddenExtensions.getAndSet { it + extensions.map { ext -> ext.pkgName } }
    }

    fun unhideExtensions(extensions: List<Extension>) {
        preferences.hiddenExtensions.getAndSet { it - extensions.map { ext -> ext.pkgName }.toSet() }
    }
    // SY <--

    // SY -->
    private data class ItemsResult(
        val groups: ItemGroups,
        val untrustedPkgNames: Set<String>,
    )
    // SY <--

    @Suppress("LocalVariableName")
    private val items = combine(
        searchQuery
            // No query is the common case on every open, so don't delay it
            .debounce { if (it.isNullOrEmpty()) Duration.ZERO else 0.25.seconds }
            .map { searchQueryPredicate(it ?: "") },
        currentDownloads,
        getExtensions.subscribe(),
        // SY -->
        preferences.hiddenExtensions.changes(),
        _showHidden,
        // SY <--
    ) { predicate, downloads, (_updates, _loaded, _available, _notLoaded), hidden, showHidden ->
        // SY -->
        val visible: (Extension) -> Boolean = { predicate(it) && it.pkgName !in hidden }
        val mapper = extensionMapper(downloads, hidden)
        // SY <--
        val groups = buildMap {
            val updates = _updates.filter(visible).map(mapper)
            if (updates.isNotEmpty()) {
                put(ExtensionUiModel.Header.Resource(MR.strings.ext_updates_pending), updates)
            }

            val notLoaded = _notLoaded.filter(visible).map(mapper)
            if (notLoaded.isNotEmpty()) {
                put(ExtensionUiModel.Header.Resource(MR.strings.ext_not_loaded), notLoaded)
            }

            val loaded = _loaded.filter(visible).map(mapper)
            if (loaded.isNotEmpty()) {
                put(ExtensionUiModel.Header.Resource(MR.strings.ext_installed), loaded)
            }

            val languagesWithExtensions = _available
                .filter(visible)
                .groupBy { it.lang }
                .toSortedMap(LocaleHelper.comparator)
                .map { (lang, exts) ->
                    ExtensionUiModel.Header.Text(lang, LocaleHelper.getSourceDisplayName(lang, context)) to
                        exts.map(mapper)
                }
            if (languagesWithExtensions.isNotEmpty()) {
                putAll(languagesWithExtensions)
            }

            // SY -->
            if (showHidden && hidden.isNotEmpty()) {
                val hiddenItems = (_updates + _notLoaded + _loaded + _available)
                    .distinctBy { it.pkgName }
                    .filter { predicate(it) && it.pkgName in hidden }
                    .sortedBy { it.name.lowercase() }
                    .map(mapper)
                if (hiddenItems.isNotEmpty()) {
                    put(ExtensionUiModel.Header.Resource(SYMR.strings.ext_hidden), hiddenItems)
                }
            }
            // SY <--
        }
        // SY -->
        ItemsResult(
            groups = groups,
            // Only what the list actually shows: Trust All must never
            // vouch for an extension filtered or hidden out of sight.
            untrustedPkgNames = visibleUntrustedPkgNames(
                notLoaded = _notLoaded,
                predicate = predicate,
                hidden = hidden,
                showHidden = showHidden,
            ),
        )
        // SY <--
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), null)

    val state: StateFlow<State> = combine(
        items,
        searchQuery,
        isRefreshing,
        preferences.extensionUpdatesCount.changes(),
        basePreferences.extensionInstaller.changes(),
    ) { items, searchQuery, isRefreshing, updates, installer ->
        State(
            isLoading = items == null,
            isRefreshing = isRefreshing,
            items = items?.groups.orEmpty(),
            // SY -->
            untrustedCount = items?.untrustedPkgNames?.size ?: 0,
            untrustedPkgNames = items?.untrustedPkgNames.orEmpty(),
            // SY <--
            updates = updates,
            installer = installer,
            searchQuery = searchQuery,
        )
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), State())

    init {
        // SY -->
        // Cached catalog on tab open; pull-to-refresh forces a refetch
        viewModelScope.launch(Dispatchers.IO) { extensionManager.findAvailableExtensions() }
        // SY <--
    }

    fun searchQueryPredicate(query: String): (Extension) -> Boolean {
        val subqueries = query.split(",")
            .map { it.trim() }
            .filterNot { it.isBlank() }

        if (subqueries.isEmpty()) return { true }

        return { extension ->
            subqueries.any { subquery ->
                if (extension.name.contains(subquery, ignoreCase = true)) return@any true

                when (extension) {
                    is Extension.Loaded -> extension.sources.any { source ->
                        source.name.contains(subquery, ignoreCase = true) ||
                            // P19-604: a throwing getHomeUrl must not crash search.
                            runCatching { (source as? HttpSource)?.getHomeUrl() }
                                .getOrNull()?.contains(subquery, ignoreCase = true) == true ||
                            source.id == subquery.toLongOrNull()
                    }

                    is Extension.Available -> extension.sources.any {
                        it.name.contains(subquery, ignoreCase = true) ||
                            it.baseUrl.contains(subquery, ignoreCase = true) ||
                            it.id == subquery.toLongOrNull()
                    }

                    is Extension.NotLoaded -> extension.pkgName.contains(subquery, ignoreCase = true)
                }
            }
        }
    }

    fun search(query: String?) {
        searchQuery.update { query }
    }

    // SY -->
    private var updateAllJob: Job? = null
    private var batchJob: Job? = null

    /**
     * Runs install/update flows one extension at a time through the system
     * installer: each extension gets its own Android prompt, and prompts
     * must not pile up or cancel each other. Extensions stay
     * system-installed, so they are not lost when the app is deleted.
     * A batch started while another is running queues behind it.
     */
    private fun enqueueBatch(
        extensions: List<Extension>,
        action: (Extension) -> Flow<InstallStep>,
    ): Job {
        val previous = batchJob
        val job = viewModelScope.launch(Dispatchers.IO) {
            previous?.join()
            for (extension in extensions) {
                withTimeoutOrNull(5.minutes) {
                    action(extension)
                        .onEach { addDownloadState(extension, it) }
                        .firstOrNull {
                            it == InstallStep.Installed || it == InstallStep.Error || it == InstallStep.Idle
                        }
                }
                removeDownloadState(extension)
            }
        }
        batchJob = job
        return job
    }

    fun installExtensions(extensions: List<Extension.Available>) {
        enqueueBatch(extensions.distinctBy { it.pkgName }) { extension ->
            extensionManager.installExtension(extension as Extension.Available)
        }
    }

    fun updateExtensions(extensions: List<Extension.Installed>) {
        enqueueBatch(extensions.distinctBy { it.pkgName }) { extension ->
            extensionManager.updateExtension(extension as Extension.Installed)
        }
    }

    /** Progress of the serial batch-uninstall queue, for the waiting dialog. */
    data class UninstallQueue(
        val currentName: String,
        val index: Int,
        val total: Int,
    )

    private val _uninstallQueue = MutableStateFlow<UninstallQueue?>(null)
    val uninstallQueue: StateFlow<UninstallQueue?> = _uninstallQueue.asStateFlow()

    private var uninstallJob: Job? = null

    @Volatile private var currentPkgName: String? = null
    private val skipUninstallFor = MutableStateFlow<String?>(null)

    /**
     * Batch uninstall, strictly one at a time. Privately installed extensions
     * are deleted right away (the batch dialog warns about them first, same
     * as the single private-uninstall dialog). System-installed ones each get
     * an Android prompt; the next prompt is only launched after the previous
     * package is actually gone, so prompts never stack. If the user cancels
     * a prompt the package stays, so the queue waits for Skip (or a timeout)
     * instead of firing the next prompt over it.
     */
    fun uninstallExtensions(extensions: List<Extension.Installed>) {
        val queue = extensions.distinctBy { it.pkgName }
        if (queue.isEmpty()) return
        val previous = uninstallJob
        uninstallJob = viewModelScope.launch(Dispatchers.IO) {
            previous?.join()
            try {
                // SY -->
                // Our own store's extensions go silently through Shizuku
                // when it is available; the rest keep the dialog queue.
                val silent = extensionManager.uninstallExtensionsSilently(queue) { extension, index, total ->
                    _uninstallQueue.value = UninstallQueue(extension.name, index, total)
                }
                if (silent.removed.isNotEmpty()) {
                    context.toast(
                        context.stringResource(
                            SYMR.strings.ext_uninstall_shizuku_done,
                            silent.removed.size,
                            silent.removed.joinToString { it.name },
                        ),
                    )
                }
                val fallbackQueue = silent.fallback
                // SY <--
                fallbackQueue.forEachIndexed { index, extension ->
                    if (!context.isPackageInstalled(extension.pkgName)) {
                        uninstallExtension(extension)
                        return@forEachIndexed
                    }
                    skipUninstallFor.value = null
                    currentPkgName = extension.pkgName
                    _uninstallQueue.value = UninstallQueue(extension.name, index + 1, fallbackQueue.size)
                    uninstallExtension(extension)
                    withTimeoutOrNull(5.minutes) {
                        while (context.isPackageInstalled(extension.pkgName) &&
                            skipUninstallFor.value != extension.pkgName
                        ) {
                            delay(400)
                        }
                    }
                }
            } finally {
                _uninstallQueue.value = null
                skipUninstallFor.value = null
                currentPkgName = null
            }
        }
    }

    /** The user cancelled the system prompt for the current extension; move on. */
    fun skipUninstallQueue() {
        skipUninstallFor.value = currentPkgName
    }

    /** Stops launching further prompts. A prompt already on screen stays the user's to answer. */
    fun stopUninstallQueue() {
        uninstallJob?.cancel()
        _uninstallQueue.value = null
    }
    // SY <--

    fun updateAllExtensions() {
        // SY -->
        if (updateAllJob?.isActive == true) return
        val updates = state.value.items.values.flatten()
            .map { it.extension }
            .filterIsInstance<Extension.Installed>()
            .filter { it.hasUpdate }
        updateAllJob = enqueueBatch(updates.distinctBy { it.pkgName }) { extension ->
            extensionManager.updateExtension(extension as Extension.Installed)
        }
        // SY <--
    }

    fun installExtension(extension: Extension.Available) {
        viewModelScope.launch(Dispatchers.IO) {
            extensionManager.installExtension(extension).collectToInstallUpdate(extension)
        }
    }

    fun updateExtension(extension: Extension.Installed) {
        viewModelScope.launch(Dispatchers.IO) {
            extensionManager.updateExtension(extension).collectToInstallUpdate(extension)
        }
    }

    fun cancelInstallUpdateExtension(extension: Extension) {
        extensionManager.cancelInstallUpdateExtension(extension)
        removeDownloadState(extension)
    }

    private fun addDownloadState(extension: Extension, installStep: InstallStep) {
        currentDownloads.update { it + Pair(extension.pkgName, installStep) }
    }

    private fun removeDownloadState(extension: Extension) {
        currentDownloads.update { it - extension.pkgName }
    }

    private suspend fun Flow<InstallStep>.collectToInstallUpdate(extension: Extension) =
        this
            .onEach { installStep -> addDownloadState(extension, installStep) }
            .takeWhile { installStep -> installStep != InstallStep.Installed }
            .onCompletion { removeDownloadState(extension) }
            .collect()

    fun uninstallExtension(extension: Extension.Installed) {
        extensionManager.uninstallExtension(extension)
    }

    fun findAvailableExtensions() {
        viewModelScope.launch(Dispatchers.IO) {
            isRefreshing.update { true }

            // SY -->
            // Pull-to-refresh always refetches; tab init goes through the cache
            extensionManager.findAvailableExtensions(force = true)
            // SY <--

            // Fake slower refresh so it doesn't seem like it's not doing anything
            delay(1.seconds)

            isRefreshing.update { false }
        }
    }

    fun trustExtension(extension: Extension.NotLoaded) {
        extensionManager.trust(extension)
    }

    // SY -->
    fun trustAllExtensions() {
        val visible = state.value.untrustedPkgNames
        viewModelScope.launch(Dispatchers.IO) {
            extensionManager.trustAllUntrusted(visible)
        }
    }
    // SY <--

    @Immutable
    data class State(
        val isLoading: Boolean = true,
        val isRefreshing: Boolean = false,
        val items: ItemGroups = mutableMapOf(),
        // SY -->
        val untrustedCount: Int = 0,
        val untrustedPkgNames: Set<String> = emptySet(),
        // SY <--
        val updates: Int = 0,
        val installer: BasePreferences.ExtensionInstaller? = null,
        val searchQuery: String? = null,
    ) {
        val isEmpty = items.isEmpty()
    }
}

typealias ItemGroups = Map<ExtensionUiModel.Header, List<ExtensionUiModel.Item>>

object ExtensionUiModel {
    sealed interface Header {
        val key: String

        data class Resource(val textRes: StringResource) : Header {
            override val key: String get() = "extensionHeader-${textRes.resourceId}"
        }

        data class Text(val lang: String, val text: String) : Header {
            override val key: String get() = "extensionHeader-$lang"
        }
    }

    data class Item(
        val extension: Extension,
        val installStep: InstallStep,
        // SY -->
        val hidden: Boolean = false,
        // SY <--
    ) {
        val key: String
            get() = when (extension) {
                is Extension.NotLoaded -> "extension-not-loaded-${extension.pkgName}"
                is Extension.Loaded -> "extension-loaded-${extension.pkgName}"
                // SY -->
                is Extension.Available ->
                    "extension-available-${extension.store.indexUrl}-" +
                        "${extension.pkgName}-${extension.sources.joinToString(",") { it.id.toString() }}"
                // SY <--
            }
    }
}

// SY -->

/** Untrusted extensions the list is showing under the current filter. */
internal fun visibleUntrustedPkgNames(
    notLoaded: List<Extension.NotLoaded>,
    predicate: (Extension) -> Boolean,
    hidden: Set<String>,
    showHidden: Boolean,
): Set<String> = notLoaded
    .filter { it.reason is Extension.NotLoaded.Reason.Untrusted }
    .filter { predicate(it) && (it.pkgName !in hidden || showHidden) }
    .map { it.pkgName }
    .toSet()
// SY <--
