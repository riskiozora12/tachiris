package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.produceState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.preference.toggle
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.SourceCategory
import tachiyomi.domain.source.model.legacyLang
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal

abstract class SearchViewModel(
    initialState: State = State(),
    sourcePreferences: SourcePreferences,
    private val sourceManager: SourceManager,
    private val extensionManager: ExtensionManager,
    private val networkToLocalManga: NetworkToLocalManga,
    private val getManga: GetManga,
    private val preferences: SourcePreferences,
    // SY -->
    private val sourceCategoryRepository: SourceCategoryRepository,
    private val basePreferences: BasePreferences,
    // SY <--
) : ViewModel() {

    val state: StateFlow<State>
        field = MutableStateFlow<State>(initialState)

    // Subclasses can't touch the backing field (Kotlin forbids a visibility modifier on one),
    // so state writes from them go through here.
    protected fun updateState(function: (State) -> State) {
        state.update(function)
    }

    // SY -->
    // Searches are network-bound waits on different hosts, so 5 in flight
    // left most sources queued behind the slowest ones.
    private val coroutineDispatcher = Dispatchers.IO.limitedParallelism(12)
    // SY <--
    private var searchJob: Job? = null
    // SY -->
    private val searchGeneration = SearchGeneration()
    // SY <--

    private val enabledLanguages = sourcePreferences.enabledLanguages.get()
    private val disabledSources = sourcePreferences.disabledSources.get()
    protected val pinnedSources = sourcePreferences.pinnedSources.get()

    private var lastQuery: String? = null
    private var lastSourceFilter: SourceFilter? = null

    // SY -->
    private var lastCategoryFilter: Long? = null
    // SY <--

    protected var extensionFilter: String? = null

    open val sortComparator = { map: Map<Source, SearchItemResult> ->
        compareBy<Source>(
            { (map[it] as? SearchItemResult.Success)?.isEmpty ?: true },
            { "${it.id}" !in pinnedSources },
            { "${it.name.lowercase()} (${it.legacyLang})" },
        )
    }

    init {
        viewModelScope.launch {
            preferences.globalSearchFilterState.changes().collectLatest { onlyShowHasResults ->
                state.update { it.copy(onlyShowHasResults = onlyShowHasResults) }
            }
        }
        // SY -->
        state.update {
            it.copy(
                recentSearches = preferences.recentGlobalSearches.get()
                    .split("\n").filter { q -> q.isNotBlank() },
            )
        }
        viewModelScope.launch {
            sourceCategoryRepository.getCategoriesAsFlow().collectLatest { categories ->
                state.update { it.copy(categories = categories) }
            }
        }
        // SY <--
    }

    @Composable
    fun getManga(initialManga: Manga): androidx.compose.runtime.State<Manga> {
        return produceState(initialValue = initialManga) {
            getManga.subscribe(initialManga.url, initialManga.source)
                .filterNotNull()
                .collectLatest { manga ->
                    value = manga
                }
        }
    }

    open suspend fun getEnabledSources(): List<Source> {
        return sourceManager./* SY --> */getVisibleSources()/* SY <-- */
            .filter { (it.legacyLang in enabledLanguages || it.isLocal()) && "${it.id}" !in disabledSources }
            .sortedWith(
                compareBy(
                    { "${it.id}" !in pinnedSources },
                    { "${it.name.lowercase()} (${it.legacyLang})" },
                ),
            )
    }

    private suspend fun getSelectedSources(): List<Source> {
        val enabledSources = getEnabledSources()

        val filter = extensionFilter
        if (filter.isNullOrEmpty()) {
            // SY -->
            val categoryId = state.value.categoryFilter
            if (categoryId == null) return enabledSources
            val assignedSourceIds = sourceCategoryRepository.getAssignments()
                .entries
                .filter { categoryId in it.value }
                .mapTo(mutableSetOf()) { it.key }
            return enabledSources.filter { it.id in assignedSourceIds }
            // SY <--
        }

        // SY -->
        val filteredSourceIds = extensionManager.getLoadedExtensions()
            .filter { it.pkgName == filter }
            .flatMap { it.sources }
            .map { it.id }
        return enabledSources.filter { it.id in filteredSourceIds }
        // SY <--
    }

    fun updateSearchQuery(query: String?) {
        state.update { it.copy(searchQuery = query) }
    }

    fun setSourceFilter(filter: SourceFilter) {
        state.update { it.copy(sourceFilter = filter) }
        search()
    }

    // SY -->
    fun setCategoryFilter(categoryId: Long?) {
        if (categoryId != null) {
            // an active extension filter would take precedence and ignore the category filter
            extensionFilter = null
        }
        state.update {
            it.copy(
                categoryFilter = categoryId,
                // a category filter narrows the sources
                sourceFilter = if (categoryId != null) SourceFilter.All else it.sourceFilter,
            )
        }
        search()
    }
    // SY <--

    // SY -->
    fun clearRecentSearches() {
        preferences.recentGlobalSearches.set("")
        state.update { it.copy(recentSearches = emptyList()) }
    }

    fun searchRecent(query: String) {
        updateSearchQuery(query)
        // Force a fresh run even if this was the last query.
        lastQuery = null
        search()
    }
    // SY <--

    fun toggleFilterResults() {
        preferences.globalSearchFilterState.toggle()
    }

    fun search() {
        val query = state.value.searchQuery
        val sourceFilter = state.value.sourceFilter
        // SY -->
        val categoryFilter = state.value.categoryFilter
        // SY <--

        if (query.isNullOrBlank()) return

        // SY -->
        // Incognito searches leave no recent-search trace.
        if (!basePreferences.incognitoMode.get()) {
            val recent = (listOf(query.trim()) + state.value.recentSearches)
                .distinctBy { it.lowercase() }
                .take(20)
            preferences.recentGlobalSearches.set(recent.joinToString("\n"))
            state.update { it.copy(recentSearches = recent) }
        }
        // SY <--

        val sameQuery = this.lastQuery == query
        // SY -->
        if (sameQuery && this.lastSourceFilter == sourceFilter && this.lastCategoryFilter == categoryFilter) return
        // SY <--

        this.lastQuery = query
        this.lastSourceFilter = sourceFilter
        // SY -->
        this.lastCategoryFilter = categoryFilter
        // SY <--

        // SY -->
        // Bump the generation before cancelling: the old job's finally flush
        // must already be stale when it runs, or its results land in the new
        // query's state and the new search then skips those sources.
        val generation = searchGeneration.next()
        // SY <--
        searchJob?.cancel()

        searchJob = viewModelScope.launch(Dispatchers.IO) {
            val sources = getSelectedSources()
            // SY -->
            if (!searchGeneration.isCurrent(generation)) return@launch
            // SY <--

            // Reuse previous results if possible
            if (sameQuery) {
                val existingResults = state.value.items
                updateItems(
                    sources
                        .associateWith { existingResults[it] ?: SearchItemResult.Loading },
                    replace = true,
                )
            } else {
                updateItems(
                    sources
                        .associateWith { SearchItemResult.Loading },
                    replace = true,
                )
            }

            // SY -->
            // Results are batched before touching state: one re-sort and
            // recomposition per flush instead of one per source.
            val results = Channel<Pair<Source, SearchItemResult>>(Channel.UNLIMITED)
            val flushJob = launch {
                while (isActive) {
                    delay(150)
                    val batch = mutableMapOf<Source, SearchItemResult>()
                    while (true) {
                        val next = results.tryReceive().getOrNull() ?: break
                        batch[next.first] = next.second
                    }
                    // SY -->
                    if (batch.isNotEmpty() && searchGeneration.isCurrent(generation)) {
                        updateItems(batch)
                    }
                    // SY <--
                }
            }
            // SY <--
            try {
                sources.map { source ->
                    async {
                        if (state.value.items[source] !is SearchItemResult.Loading) {
                            return@async
                        }

                        try {
                            // SY -->
                            // One hung source must not hold a slot (and the
                            // progress bar) forever. The timeout starts when
                            // the search actually runs on the limited
                            // dispatcher, not while it queues for a slot.
                            val page = withContext(coroutineDispatcher) {
                                withTimeout(20_000) {
                                    source.getSearchManga(1, query, source.getFilterList())
                                }
                            }
                            // SY <--

                            val titles = page.mangas
                                .map { it.toDomainManga(source.id) }
                                .distinctBy { it.url }
                                .let { networkToLocalManga(it) }

                            if (isActive && searchGeneration.isCurrent(generation)) {
                                results.trySend(source to SearchItemResult.Success(titles))
                            }
                        } catch (e: CancellationException) {
                            // SY -->
                            // A timeout is this source failing; a cancelled
                            // search job must stay cancelled.
                            if (!isActive) throw e
                            results.trySend(source to SearchItemResult.Error(e))
                            // SY <--
                        } catch (e: Throwable) {
                            // GS-F07: a broken extension can throw an Error
                            // (NoClassDefFoundError, ExceptionInInitializerError,
                            // AbstractMethodError...), not just Exception. That
                            // must fail this source's row, not crash the whole
                            // global search. Fatal VM errors still propagate.
                            if (!isSourceSearchFailure(e)) throw e
                            if (isActive) {
                                results.trySend(source to SearchItemResult.Error(e))
                            }
                        }
                    }
                }
                    .awaitAll()
            } finally {
                // SY -->
                flushJob.cancel()
                val batch = mutableMapOf<Source, SearchItemResult>()
                while (true) {
                    val next = results.tryReceive().getOrNull() ?: break
                    batch[next.first] = next.second
                }
                // SY -->
                if (batch.isNotEmpty() && searchGeneration.isCurrent(generation)) {
                    updateItems(batch)
                }
                // SY <--
                results.close()
                // SY <--
            }
        }
    }

    private fun updateItems(items: Map<Source, SearchItemResult>, replace: Boolean = false) {
        state.update { currentState ->
            // SY -->
            // Merge by source id so batched results update the existing
            // rows; the initial call replaces the whole map so stale
            // sources from a previous filter do not linger.
            val merged = if (replace) {
                items
            } else {
                val byId = items.entries.associateBy { it.key.id }
                currentState.items.mapValues { (source, result) ->
                    byId[source.id]?.value ?: result
                }
            }
            currentState.copy(
                items = merged.sorted(),
            )
            // SY <--
        }
    }

    private fun Map<Source, SearchItemResult>.sorted(): Map<Source, SearchItemResult> {
        return toList()
            .sortedWith(compareBy(sortComparator(this)) { it.first })
            .toMap()
    }

    fun setMigrateDialog(currentId: Long, target: Manga) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = getManga.await(currentId) ?: return@launch
            state.update { it.copy(dialog = Dialog.Migrate(target, current)) }
        }
    }

    fun clearDialog() {
        state.update { it.copy(dialog = null) }
    }

    @Immutable
    data class State(
        val from: Manga? = null,
        val searchQuery: String? = null,
        val sourceFilter: SourceFilter = SourceFilter.PinnedOnly,
        val onlyShowHasResults: Boolean = false,
        val items: Map<Source, SearchItemResult> = mapOf(),
        val dialog: Dialog? = null,
        // SY -->
        val categoryFilter: Long? = null,
        val categories: List<SourceCategory> = emptyList(),
        val recentSearches: List<String> = emptyList(),
        // SY <--
    ) {
        val progress: Int = items.count { it.value !is SearchItemResult.Loading }
        val total: Int = items.size
        val filteredItems = items.filter { (_, result) -> result.isVisible(onlyShowHasResults) }
    }

    sealed interface Dialog {
        data class Migrate(val target: Manga, val current: Manga) : Dialog
    }
}

enum class SourceFilter {
    All,
    PinnedOnly,
}

sealed interface SearchItemResult {
    data object Loading : SearchItemResult

    data class Error(
        val throwable: Throwable,
    ) : SearchItemResult

    data class Success(
        val result: List<Manga>,
    ) : SearchItemResult {
        val isEmpty: Boolean
            get() = result.isEmpty()
    }

    fun isVisible(onlyShowHasResults: Boolean): Boolean {
        return !onlyShowHasResults || (this is Success && !this.isEmpty)
    }
}

/**
 * Whether [throwable] from a source search is that source failing (GS-F07)
 * rather than a fatal condition that must propagate: cancellation and VM
 * errors (OOM, stack overflow) are not a source's fault to swallow.
 */
internal fun isSourceSearchFailure(throwable: Throwable): Boolean =
    throwable !is CancellationException && throwable !is VirtualMachineError && throwable !is ThreadDeath
