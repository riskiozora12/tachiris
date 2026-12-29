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
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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

private const val MAX_RESULTS_PER_SOURCE = 100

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

    private val enabledLanguages get() = preferences.enabledLanguages.get()
    private val disabledSources get() = preferences.disabledSources.get()
    protected val pinnedSources get() = preferences.pinnedSources.get()

    private var lastQuery: String? = null
    var submittedQuery: String? = null
        private set
    private var lastSourceFilter: SourceFilter? = null

    // SY -->
    private var lastCategoryFilter: Long? = null
    private var lastExtensionFilter: String? = null
    // SY <--

    open val sortComparator = { map: Map<Source, SearchItemResult> ->
        // Keys computed once per sort, not per comparison (P21-GS-07); errors rank
        // above empty/loading so failures are not buried (P21-GS-03).
        val keys = map.keys.associateWith {
            Triple(
                when (val r = map[it]) {
                    is SearchItemResult.Success -> if (r.isEmpty) 3 else 0
                    is SearchItemResult.Error -> 1
                    else -> 2
                },
                "${it.id}" !in pinnedSources,
                "${it.name.lowercase()} (${it.legacyLang})",
            )
        }
        compareBy<Source>({ keys[it]?.first ?: 2 }, { keys[it]?.second ?: true }, { keys[it]?.third ?: "" })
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
                // PinnedOnly with no pins searched zero sources; All is the
                // honest default there, and a chosen filter now persists.
                sourceFilter = resolveInitialSourceFilter(
                    saved = preferences.globalSearchSourceFilter.get(),
                    hasPinnedSources = pinnedSources.isNotEmpty(),
                ),
                recentSearches = preferences.recentGlobalSearches.get()
                    .split("\n").filter { q -> q.isNotBlank() },
            )
        }
        // P18-GS01: follow the preference so other instances' clear/add wins.
        viewModelScope.launch {
            preferences.recentGlobalSearches.changes().collectLatest { stored ->
                state.update {
                    it.copy(recentSearches = stored.split("\n").filter { q -> q.isNotBlank() })
                }
            }
        }
        viewModelScope.launch {
            var hadCategories = false
            sourceCategoryRepository.getCategoriesAsFlow().collectLatest { categories ->
                state.update { current ->
                    // The filtered category was deleted: drop the filter
                    // instead of searching zero sources with no way out.
                    val filterGone = hadCategories &&
                        current.categoryFilter != null &&
                        categories.none { it.id == current.categoryFilter }
                    current.copy(
                        categories = categories,
                        categoryFilter = if (filterGone) null else current.categoryFilter,
                    )
                }
                if (categories.isNotEmpty()) hadCategories = true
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

        // SY -->
        // Extension and category filters intersect; neither silently
        // overrides the other.
        val filter = state.value.extensionFilter
        val extensionSourceIds = if (filter.isNullOrEmpty()) {
            null
        } else {
            extensionManager.getLoadedExtensions()
                .filter { it.pkgName == filter }
                .flatMap { it.sources }
                .mapTo(mutableSetOf()) { it.id }
        }
        val categoryId = state.value.categoryFilter
        val categorySourceIds = if (categoryId == null) {
            null
        } else {
            sourceCategoryRepository.getAssignments()
                .entries
                .filter { categoryId in it.value }
                .mapTo(mutableSetOf()) { it.key }
        }
        return filterSearchSources(enabledSources, extensionSourceIds, categorySourceIds) { it.id }
        // SY <--
    }

    fun updateSearchQuery(query: String?) {
        state.update { it.copy(searchQuery = query) }
    }

    fun setSourceFilter(filter: SourceFilter, /* SY --> */ persist: Boolean = true /* SY <-- */) {
        // SY -->
        // Forced All for an extension/category entry is not the user's
        // saved choice and must not overwrite it.
        if (persist) {
            preferences.globalSearchSourceFilter.set(filter.name)
        }
        // SY <--
        state.update { it.copy(sourceFilter = filter) }
        // P18-GS04: chips only re-run a submitted query.
        if (lastQuery != null && state.value.searchQuery == lastQuery) search()
    }

    // SY -->

    /** Sets the extension filter shown as a chip; null clears it. */
    fun setExtensionFilter(pkgName: String?) {
        state.update {
            it.copy(
                extensionFilter = pkgName,
                extensionFilterName = null,
            )
        }
        if (!pkgName.isNullOrEmpty()) {
            viewModelScope.launch(Dispatchers.IO) {
                val name = extensionManager.getLoadedExtensions()
                    .firstOrNull { it.pkgName == pkgName }?.name
                state.update { current ->
                    if (current.extensionFilter == pkgName) {
                        current.copy(extensionFilterName = name)
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun clearExtensionFilter() {
        setExtensionFilter(null)
        search()
    }
    // SY <--

    // SY -->
    fun setCategoryFilter(categoryId: Long?) {
        state.update {
            it.copy(
                categoryFilter = categoryId,
                // a category filter narrows the sources
                sourceFilter = if (categoryId != null) SourceFilter.All else it.sourceFilter,
            )
        }
        if (lastQuery != null && state.value.searchQuery == lastQuery) search()
    }
    // SY <--

    // SY -->
    fun clearRecentSearches() {
        preferences.recentGlobalSearches.set("")
        state.update { it.copy(recentSearches = emptyList()) }
    }

    fun searchRecent(query: String) {
        updateSearchQuery(query)
        // A recent search was not necessarily run under the scope filters
        // that happen to be active now; run it unscoped.
        state.update { it.copy(extensionFilter = null, extensionFilterName = null) }
        state.update { it.copy(categoryFilter = null) }
        lastCategoryFilter = null
        // Force a fresh run even if this was the last query.
        lastQuery = null
        search()
    }
    // SY <--

    fun toggleFilterResults() {
        preferences.globalSearchFilterState.toggle()
    }

    fun search(submittedQuery: String? = null) {
        // D18-GS01: explicit query wins over async state.
        if (submittedQuery != null) updateSearchQuery(submittedQuery)
        val query = submittedQuery ?: state.value.searchQuery
        val sourceFilter = state.value.sourceFilter
        // SY -->
        val categoryFilter = state.value.categoryFilter
        val extensionFilter = state.value.extensionFilter
        // SY <--

        if (query.isNullOrBlank()) {
            searchJob?.cancel()
            lastQuery = null
            state.update { it.copy(items = emptyMap()) }
            return
        }

        // SY -->
        // Incognito searches leave no recent-search trace.
        if (!basePreferences.incognitoMode.get()) {
            // P18-GS01: read-modify-write from the preference, not a snapshot.
            val storedRecent = preferences.recentGlobalSearches.get()
                .split("\n").filter { it.isNotBlank() }
            val recent = (listOf(query.trim()) + storedRecent)
                .distinctBy { it.lowercase() }
                .take(20)
            preferences.recentGlobalSearches.set(recent.joinToString("\n"))
            state.update { it.copy(recentSearches = recent) }
        }
        // SY <--

        val sameQuery = this.lastQuery == query
        // SY -->
        if (sameQuery && this.lastSourceFilter == sourceFilter && this.lastCategoryFilter == categoryFilter &&
            this.lastExtensionFilter == extensionFilter
        ) {
            return
        }
        // SY <--

        this.lastQuery = query
        this.submittedQuery = query
        this.lastSourceFilter = sourceFilter
        // SY -->
        this.lastCategoryFilter = categoryFilter
        this.lastExtensionFilter = extensionFilter
        state.update { it.copy(hasSearched = true, isSearching = true) }
        // SY <--

        // SY -->
        // Bump the generation before cancelling: the old job's finally flush
        // must already be stale when it runs, or its results land in the new
        // query's state and the new search then skips those sources.
        val generation = searchGeneration.next()
        // SY <--
        searchJob?.cancel()
        state.update { it.copy(submittedQuery = query, isSearching = true) }

        searchJob = viewModelScope.launch(Dispatchers.IO) {
            val sources = try {
                getSelectedSources()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                updateItems(emptyMap(), replace = true)
                return@launch
            }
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
                // D18-GS04: overall deadline; unfinished rows stay Loading->Error via cancel.
                withTimeoutOrNull(180_000) {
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

                                if (!isActive) return@async
                                val domainTitles = page.mangas
                                    .take(MAX_RESULTS_PER_SOURCE)
                                    .map { it.toDomainManga(source.id) }
                                    .distinctBy { it.url }
                                // P18-GS08: one poison entry must not kill the row.
                                val titles = try {
                                    networkToLocalManga(domainTitles)
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    domainTitles.mapNotNull { manga ->
                                        try {
                                            networkToLocalManga(listOf(manga)).firstOrNull()
                                        } catch (e2: Exception) {
                                            if (e2 is CancellationException) throw e2
                                            null
                                        }
                                    }
                                }.let { inserted ->
                                    // D18-GS02: honour hide-in-library in GS too.
                                    if (preferences.hideInLibraryItems.get()) {
                                        inserted.filterNot { it.favorite }
                                    } else {
                                        inserted
                                    }
                                }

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
                }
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
            state.update { it.copy(isSearching = false) }
        }
    }

    /** Stop searching, keeping partial results (P21-GS-05). */
    fun stopSearch() {
        searchJob?.cancel()
        searchJob = null
        lastQuery = null
        state.update { current ->
            current.copy(
                isSearching = false,
                items = current.items.mapValues { (_, result) ->
                    if (result is SearchItemResult.Loading) {
                        SearchItemResult.Error(IllegalStateException("Search stopped"))
                    } else {
                        result
                    }
                },
            )
        }
        // SY -->
        val launchedJob = searchJob
        launchedJob?.invokeOnCompletion {
            // Only the current job clears the flag; a superseded search
            // must not hide the empty state of its replacement.
            if (searchJob === launchedJob) {
                state.update { it.copy(isSearching = false) }
            }
        }
        // SY <--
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
        if (target.id == currentId) return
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
        val extensionFilter: String? = null,
        val extensionFilterName: String? = null,
        val hasSearched: Boolean = false,
        val isSearching: Boolean = false,
        // SY <--
    ) {
        val progress: Int = items.count { it.value !is SearchItemResult.Loading }
        val errorCount: Int = items.count { it.value is SearchItemResult.Error }
        val total: Int = items.size
        val filteredItems = items.filter { (_, result) -> result.isVisible(onlyShowHasResults) }
    }

    sealed interface Dialog {
        data class Migrate(val target: Manga, val current: Manga) : Dialog
    }
}

private const val MAX_RECENT_QUERY_LENGTH = 200

enum class SourceFilter {
    All,
    PinnedOnly,
}

sealed interface SearchItemResult {
    data object Loading : SearchItemResult

    // Only the message is kept: an exception can pin a whole response body
    // in state until the next search.
    data class Error(
        val message: String?,
    ) : SearchItemResult

    data class Success(
        val result: List<Manga>,
        val hasNextPage: Boolean = false,
    ) : SearchItemResult {
        val isEmpty: Boolean
            get() = result.isEmpty()
    }

    fun isVisible(onlyShowHasResults: Boolean): Boolean {
        // Errors stay visible under "has results" so total failure is not hidden (P21-GS-03).
        return !onlyShowHasResults || this is Error || (this is Success && !this.isEmpty)
    }
}

/**
 * Whether [throwable] from a source search is that source failing (GS-F07)
 * rather than a fatal condition that must propagate: cancellation and VM
 * errors (OOM, stack overflow) are not a source's fault to swallow.
 */
internal fun isSourceSearchFailure(throwable: Throwable): Boolean =
    throwable !is CancellationException && throwable !is VirtualMachineError && throwable !is ThreadDeath

// SY -->

/** Saved choice wins; otherwise PinnedOnly only when pins actually exist. */
internal fun resolveInitialSourceFilter(saved: String?, hasPinnedSources: Boolean): SourceFilter {
    return when (saved) {
        SourceFilter.All.name -> SourceFilter.All
        SourceFilter.PinnedOnly.name -> SourceFilter.PinnedOnly
        else -> if (hasPinnedSources) SourceFilter.PinnedOnly else SourceFilter.All
    }
}

/** Sources kept by both narrowing filters; a null set means that filter is off. */
internal fun <T> filterSearchSources(
    sources: List<T>,
    extensionSourceIds: Set<Long>?,
    categorySourceIds: Set<Long>?,
    idOf: (T) -> Long,
): List<T> {
    return sources.filter { source ->
        (extensionSourceIds == null || idOf(source) in extensionSourceIds) &&
            (categorySourceIds == null || idOf(source) in categorySourceIds)
    }
}

internal enum class GlobalSearchEmpty {
    None,
    NoPinnedSources,
    NoMatchingSources,
    NoResults,
}

/** Which empty state a finished global search should show, if any. */
internal fun globalSearchEmptyState(
    hasSearched: Boolean,
    isSearching: Boolean,
    itemCount: Int,
    filteredItemCount: Int,
    progress: Int,
    total: Int,
    sourceFilter: SourceFilter,
    hasNarrowingFilter: Boolean,
): GlobalSearchEmpty {
    if (!hasSearched || isSearching) return GlobalSearchEmpty.None
    if (itemCount == 0) {
        return if (sourceFilter == SourceFilter.PinnedOnly && !hasNarrowingFilter) {
            GlobalSearchEmpty.NoPinnedSources
        } else {
            GlobalSearchEmpty.NoMatchingSources
        }
    }
    if (filteredItemCount == 0 && progress >= total) return GlobalSearchEmpty.NoResults
    return GlobalSearchEmpty.None
}
// SY <--
