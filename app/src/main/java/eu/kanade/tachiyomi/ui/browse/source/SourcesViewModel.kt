package eu.kanade.tachiyomi.ui.browse.source

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.source.interactor.CreateSourceCategory
import eu.kanade.domain.source.interactor.GetEnabledSources
import eu.kanade.domain.source.interactor.GetShowLatest
import eu.kanade.domain.source.interactor.GetSourceCategories
import eu.kanade.domain.source.interactor.GetSourceCategoryAssignments
import eu.kanade.domain.source.interactor.SetSourceCategories
import eu.kanade.domain.source.interactor.ToggleExcludeFromDataSaver
import eu.kanade.domain.source.interactor.ToggleSource
import eu.kanade.domain.source.interactor.ToggleSourcePin
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.source.service.SourcePreferences.DataSaver
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.browse.SourceUiModel
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.util.system.isPackageInstalled
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.core.navigation.SmartSearchConfig
import mihon.domain.extension.model.ContentWarning
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.model.SourceCategory
import tachiyomi.i18n.sy.SYMR
import tachiyomi.source.local.isLocal
import kotlin.time.Duration.Companion.seconds

@AssistedInject
class SourcesViewModel(
    private val getEnabledSources: GetEnabledSources,
    private val toggleSource: ToggleSource,
    private val toggleSourcePin: ToggleSourcePin,
    // SY -->
    private val uiPreferences: UiPreferences,
    private val getSourceCategories: GetSourceCategories,
    private val getSourceCategoryAssignments: GetSourceCategoryAssignments,
    private val getShowLatest: GetShowLatest,
    private val toggleExcludeFromDataSaver: ToggleExcludeFromDataSaver,
    private val setSourceCategories: SetSourceCategories,
    private val createSourceCategory: CreateSourceCategory,
    private val sourcePreferences: SourcePreferences,
    private val extensionManager: ExtensionManager,
    private val context: Context,
    @Assisted val smartSearchConfig: SmartSearchConfig?,
    // SY <--
) : ViewModel() {

    private val _events = Channel<Event>(Int.MAX_VALUE)
    val events = _events.receiveAsFlow()

    private val dialog = MutableStateFlow<Dialog?>(null)

    private val enabledSources = getEnabledSources.subscribe()
        .catch {
            logcat(LogPriority.ERROR, it)
            _events.send(Event.FailedFetchingSources)
        }

    // SY -->
    // Public so the tab's search bar can observe it without the whole state.
    val searchQuery: StateFlow<String?>
        field = MutableStateFlow(null)

    fun search(query: String?) {
        searchQuery.update { query }
    }

    private val filteredSources = combine(enabledSources, searchQuery) { sources, query ->
        sources.filter { sourceMatchesQuery(it, query) } to query
    }
    // SY <--

    // SY -->
    private val sourceCategories = getSourceCategories.subscribe()
        .catch {
            logcat(LogPriority.ERROR, it)
            _events.send(Event.FailedFetchingSources)
        }
    // SY <--

    val state: StateFlow<State> = combine(
        // SY -->
        filteredSources,
        // SY <--
        dialog,
        // SY -->
        getShowLatest.subscribe(smartSearchConfig != null),
        combine(
            sourceCategories,
            getSourceCategoryAssignments.subscribe(),
            sourcePreferences.sourcesTabCategoriesFilter.changes(),
            sourcePreferences.sourcesTabShowCategoryCounts.changes(),
        ) { categories, assignments, filterCategorized, showCounts ->
            CategoryInputs(categories, assignments, filterCategorized, showCounts)
        },
        combine(
            sourcePreferences.dataSaver.changes(),
            uiPreferences.useNewSourceNavigation.changes(),
            extensionManager.loadedExtensionsFlow.map { extensions ->
                buildMap {
                    extensions.forEach { extension ->
                        extension.sources.forEach { put(it.id, extension.contentWarning) }
                    }
                    // Built-in adult sources get the same badge as extensions.
                    put(exh.source.EH_SOURCE_ID, eu.kanade.tachiyomi.extension.model.ContentWarning.NSFW)
                    put(exh.source.EXH_SOURCE_ID, eu.kanade.tachiyomi.extension.model.ContentWarning.NSFW)
                }
            },
        ) { dataSaver, useNewSourceNavigation, contentWarnings ->
            Triple(dataSaver != DataSaver.NONE, useNewSourceNavigation, contentWarnings)
        },
        // SY <--
    ) { (sources, query), dialog, showLatest, categoryInputs, (dataSaverEnabled, useNewSourceNavigation, contentWarnings) ->
        State(
            dialog = dialog,
            isLoading = false,
            // SY -->
            items = buildSourceSections(
                sources,
                categoryInputs.categories,
                categoryInputs.assignments,
                categoryInputs.filterCategorized,
                categoryInputs.showCounts,
            ),
            showLatest = showLatest,
            categories = categoryInputs.categories,
            assignments = categoryInputs.assignments,
            dataSaverEnabled = dataSaverEnabled,
            showPin = smartSearchConfig == null,
            useNewSourceNavigation = useNewSourceNavigation,
            contentWarnings = contentWarnings,
            searchQuery = query,
            // SY <--
        )
    }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), State())

    // SY -->
    private data class CategoryInputs(
        val categories: List<SourceCategory>,
        val assignments: Map<Long, Set<Long>>,
        val filterCategorized: Boolean,
        val showCounts: Boolean,
    )

    private fun buildSourceSections(
        sources: List<Source>,
        categories: List<SourceCategory>,
        assignments: Map<Long, Set<Long>>,
        filterCategorized: Boolean,
        showCounts: Boolean,
    ): List<SourceUiModel> {
        val result = mutableListOf<SourceUiModel>()

        val lastUsed = sources.filter { it.isUsedLast }
        if (lastUsed.isNotEmpty()) {
            result += SourceUiModel.Header(LAST_USED_KEY, isCategory = false, key = "last_used")
            result += lastUsed.map { SourceUiModel.Item(it) }
        }

        val pinned = sources.filter { Pin.Pinned in it.pin && !it.isUsedLast }
        if (pinned.isNotEmpty()) {
            result += SourceUiModel.Header(PINNED_KEY, isCategory = false, key = "pinned")
            result += pinned.map { SourceUiModel.Item(it) }
        }

        categories.forEach { category ->
            val categorySources = sources.filter { category.id in (assignments[it.id] ?: emptySet()) }
            if (categorySources.isNotEmpty()) {
                result += SourceUiModel.Header(
                    category.name,
                    isCategory = true,
                    count = if (showCounts) categorySources.size else null,
                    categoryId = category.id,
                    key = "category-${category.id}",
                )
                result += categorySources.map { SourceUiModel.Item(it, categoryId = category.id) }
            }
        }

        val languageSources = sources
            .filter { Pin.Pinned !in it.pin && !it.isUsedLast }
            .filter { !filterCategorized || (assignments[it.id] ?: emptySet()).isEmpty() }
            .groupBy { it.lang }
            .toSortedMap { a, b ->
                when {
                    a.isEmpty() && b.isNotEmpty() -> 1
                    b.isEmpty() && a.isNotEmpty() -> -1
                    else -> a.compareTo(b, ignoreCase = true)
                }
            }
        languageSources.forEach { (lang, langSources) ->
            result += SourceUiModel.Header(lang, isCategory = false, key = "lang-$lang")
            result += langSources.map { SourceUiModel.Item(it) }
        }

        return result
    }
    // SY <--

    fun toggleSource(source: Source) {
        toggleSource.await(source)
    }

    fun togglePin(source: Source) {
        toggleSourcePin.await(source)
    }

    // SY -->
    fun toggleExcludeFromDataSaver(source: Source) {
        toggleExcludeFromDataSaver.await(source)
    }

    fun setSourceCategories(source: Source, categoryIds: Set<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            setSourceCategories.await(source, categoryIds)
        }
    }

    fun createCategory(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            when (createSourceCategory.await(name)) {
                CreateSourceCategory.Result.InvalidName -> _events.send(Event.InvalidCategoryName)
                else -> {}
            }
        }
    }

    /** Batch pin/unpin for the selection mode; one preference write for all of them. */
    fun setPinned(sources: List<Source>, pinned: Boolean) {
        val ids = sources.map { it.id.toString() }.toSet()
        sourcePreferences.pinnedSources.getAndSet { current ->
            if (pinned) current + ids else current - ids
        }
    }

    /** Batch hide (disable) for the selection mode; local source is never hidden. */
    fun hideSources(sources: List<Source>) {
        toggleSource.await(sources.filter { !it.isLocal() }.map { it.id }, enable = false)
    }

    /** Applies one category set to every selected source. */
    fun setSourcesCategories(sources: List<Source>, categoryIds: Set<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            sources.forEach { setSourceCategories.await(it, categoryIds) }
        }
    }

    data class UninstallQueue(val currentName: String, val index: Int, val total: Int)

    private val _uninstallQueue = MutableStateFlow<UninstallQueue?>(null)
    val uninstallQueue: StateFlow<UninstallQueue?> = _uninstallQueue

    private var uninstallJob: Job? = null

    @Volatile private var currentPkgName: String? = null
    private val skipUninstallFor = MutableStateFlow<String?>(null)

    /**
     * Batch-uninstall the extensions behind the selected sources, strictly
     * one at a time (same queue as the Extensions tab): private extensions
     * go right away, system ones each get an Android prompt and the next
     * prompt only launches after the previous package is actually gone.
     * Local source has no extension and is skipped.
     */
    fun uninstallSources(sources: List<Source>) {
        val ids = sources.filter { !it.isLocal() }.map { it.id }.toSet()
        if (ids.isEmpty()) return
        val previous = uninstallJob
        uninstallJob = viewModelScope.launch(Dispatchers.IO) {
            previous?.join()
            // Only extensions whose every source was selected may go;
            // removing one for a single selected source would silently
            // delete its unselected sources too.
            val selection = UninstallSelection.select(
                extensionManager.loadedExtensionsFlow.first()
                    .filter { extension -> extension.sources.any { it.id in ids } }
                    .distinctBy { it.pkgName },
                sourceIdsOf = { extension -> extension.sources.map { it.id } },
                selectedSourceIds = ids,
            )
            val queue = selection.toUninstall
            if (selection.skipped.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    context.toast(
                        context.stringResource(
                            SYMR.strings.source_uninstall_skipped_partial,
                            selection.skipped.size,
                        ),
                    )
                }
            }
            try {
                // SY -->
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
                        extensionManager.uninstallExtension(extension)
                        return@forEachIndexed
                    }
                    skipUninstallFor.value = null
                    currentPkgName = extension.pkgName
                    _uninstallQueue.value = UninstallQueue(extension.name, index + 1, fallbackQueue.size)
                    extensionManager.uninstallExtension(extension)
                    withTimeoutOrNull(5 * 60 * 1000L) {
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

    fun skipUninstallQueue() {
        skipUninstallFor.value = currentPkgName
    }

    fun stopUninstallQueue() {
        uninstallJob?.cancel()
        _uninstallQueue.value = null
    }

    fun showSourceCategoriesDialog(source: Source) {
        dialog.update { Dialog.SourceCategories(source) }
    }
    // SY <--

    fun showSourceDialog(source: Source) {
        dialog.update {
            // SY -->
            Dialog.SourceLongClick(source)
            // SY <--
        }
    }

    fun closeDialog() {
        dialog.update { null }
    }

    sealed interface Event {
        data object FailedFetchingSources : Event

        // SY -->
        data object InvalidCategoryName : Event
        // SY <--
    }

    // SY -->
    sealed class Dialog {
        data class SourceLongClick(val source: Source) : Dialog()
        data class SourceCategories(val source: Source) : Dialog()
    }
    // SY <--

    @Immutable
    data class State(
        val dialog: Dialog? = null,
        val isLoading: Boolean = true,
        val items: List<SourceUiModel> = emptyList(),
        // SY -->
        val categories: List<SourceCategory> = emptyList(),
        val assignments: Map<Long, Set<Long>> = emptyMap(),
        val showPin: Boolean = true,
        val showLatest: Boolean = false,
        val dataSaverEnabled: Boolean = false,
        val useNewSourceNavigation: Boolean = false,
        val contentWarnings: Map<Long, ContentWarning> = emptyMap(),
        val searchQuery: String? = null,
        // SY <--
    ) {
        val isEmpty = items.isEmpty()
    }

    companion object {
        const val PINNED_KEY = "pinned"
        const val LAST_USED_KEY = "last_used"
    }

    // SY -->
    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(smartSearchConfig: SmartSearchConfig? = null): SourcesViewModel
    }
    // SY <--
}

// SY -->

/**
 * Name search for the Sources tab, mirroring the Extensions tab: comma
 * separates alternatives, matching is partial and case-insensitive, and
 * the language code matches too so "id" finds Indonesian sources.
 */
internal fun sourceMatchesQuery(source: Source, query: String?): Boolean {
    val subqueries = query.orEmpty().split(",")
        .map { it.trim() }
        .filterNot { it.isBlank() }
    if (subqueries.isEmpty()) return true
    return subqueries.any { subquery ->
        source.name.contains(subquery, ignoreCase = true) ||
            source.visualName.contains(subquery, ignoreCase = true) ||
            source.lang.equals(subquery, ignoreCase = true)
    }
}
// SY <--
