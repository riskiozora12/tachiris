package eu.kanade.tachiyomi.ui.browse.source.browse

import android.content.res.Configuration
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.cachedIn
import androidx.paging.filter
import androidx.paging.map
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.core.preference.asState
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.SavedSearchFilters
import eu.kanade.domain.source.interactor.GetExhSavedSearch
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.online.MetadataSource
import eu.kanade.tachiyomi.source.online.all.MangaDex
import eu.kanade.tachiyomi.util.removeCovers
import exh.metadata.metadata.RaisedSearchMetadata
import exh.metadata.metadata.raiseMetadata
import exh.metadata.metadata.syMetadata
import exh.source.ExhPreferences
import exh.source.getMainSource
import exh.source.mangaDexSourceIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.lang.runCatchingCancellable
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.source.interactor.CountFeedSavedSearchBySourceId
import tachiyomi.domain.source.interactor.DeleteSavedSearchById
import tachiyomi.domain.source.interactor.GetRemoteManga
import tachiyomi.domain.source.interactor.GetSavedSearchById
import tachiyomi.domain.source.interactor.InsertFeedSavedSearch
import tachiyomi.domain.source.interactor.InsertSavedSearch
import tachiyomi.domain.source.interactor.ReorderSavedSearch
import tachiyomi.domain.source.interactor.UpdateSavedSearch
import tachiyomi.domain.source.interactor.UpsertSavedSearch
import tachiyomi.domain.source.model.EXHSavedSearch
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.domain.source.repository.SourcePagingSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import xyz.nulldev.ts.api.http.serializer.FilterSerializer
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import eu.kanade.tachiyomi.source.model.Filter as SourceModelFilter

@AssistedInject
/* SY --> */open/* SY <-- */ class BrowseSourceViewModel(
    @Assisted private val sourceId: Long,
    @Assisted listingQuery: String?,
    // SY -->
    @Assisted private val filtersJson: String? = null,
    @Assisted private val savedSearch: Long? = null,
    // SY <--
    private val sourceManager: SourceManager,
    sourcePreferences: SourcePreferences,
    private val libraryPreferences: LibraryPreferences,
    private val coverCache: CoverCache,
    private val getRemoteManga: GetRemoteManga,
    private val getDuplicateLibraryManga: GetDuplicateLibraryManga,
    private val getCategories: GetCategories,
    private val setMangaCategories: SetMangaCategories,
    private val setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags,
    private val getManga: GetManga,
    private val updateManga: UpdateManga,
    private val addTracks: AddTracks,
    getIncognitoState: GetIncognitoState,
    // SY -->
    exhPreferences: ExhPreferences,
    private val uiPreferences: UiPreferences,
    private val deleteSavedSearchById: DeleteSavedSearchById,
    private val insertSavedSearch: InsertSavedSearch,
    private val getSavedSearchById: GetSavedSearchById,
    private val updateSavedSearch: UpdateSavedSearch,
    private val upsertSavedSearch: UpsertSavedSearch,
    private val countFeedSavedSearchBySourceId: CountFeedSavedSearchBySourceId,
    private val insertFeedSavedSearch: InsertFeedSavedSearch,
    private val reorderSavedSearch: ReorderSavedSearch,
    private val getExhSavedSearch: GetExhSavedSearch,
    // SY <--
    @AppCoroutineScope private val appScope: CoroutineScope,
) : ViewModel() {

    val state: StateFlow<BrowseSourceViewModel.State>
        field = MutableStateFlow<BrowseSourceViewModel.State>(State(Listing.valueOf(listingQuery)))

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(
            sourceId: Long,
            listingQuery: String?,
            // SY -->
            filtersJson: String? = null,
            savedSearch: Long? = null,
            // SY <--
        ): BrowseSourceViewModel
    }

    var displayMode by sourcePreferences.sourceDisplayMode.asState(viewModelScope)

    private val source: Source? get() = state.value.source

    // SY -->
    val ehentaiBrowseDisplayMode by exhPreferences.enhancedEHentaiView.asState(viewModelScope)

    val startExpanded by uiPreferences.expandFilters.asState(viewModelScope)

    private val filterSerializer = FilterSerializer()

    val sourceIsMangaDex = sourceId in mangaDexSourceIds

    private val _savedSearches = MutableStateFlow<List<EXHSavedSearch>>(emptyList())
    val savedSearches: StateFlow<List<EXHSavedSearch>> = _savedSearches

    init {
        viewModelScope.launch {
            state.map { it.source }
                .filterNotNull()
                .distinctUntilChanged()
                .flatMapLatest { source -> getExhSavedSearch.subscribe(source.id, source::getFilterList) }
                .collect { searches -> _savedSearches.value = searches }
        }
    }
    // SY <--

    @Volatile private var userInteracted = false

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val source = sourceManager.getOrStub(sourceId)

            state.update {
                var query: String? = null
                var listing = it.listing

                if (listing is Listing.Search) {
                    query = listing.query
                    listing = Listing.Search(query, source.getFilterList())
                }

                it.copy(
                    source = source,
                    listing = listing,
                    filters = source.getFilterList(),
                    toolbarQuery = query,
                )
            }

            pendingGenre?.let { genre ->
                pendingGenre = null
                searchGenre(genre)
            }
            // SY -->
            val savedSearchFilters = savedSearch
            val jsonFilters = filtersJson
            val filters = state.value.filters
            if (savedSearchFilters != null) {
                val savedSearch = getExhSavedSearch.awaitOne(savedSearchFilters) { filters }
                if (savedSearch != null && !userInteracted) {
                    search(query = savedSearch.query, filters = savedSearch.filterList)
                }
            } else if (jsonFilters != null) {
                runCatching {
                    val filtersJson = Json.decodeFromString<JsonArray>(jsonFilters)
                    if (!userInteracted) {
                        filterSerializer.deserialize(filters, filtersJson)
                        search(filters = filters)
                    }
                }
            }
            // SY <--

            if (!getIncognitoState.await(source.id)) {
                sourcePreferences.lastUsedSource.set(source.id)
            }
        }
    }

    /**
     * Flow of Pager flow tied to [State.listing]
     */
    private val hideInLibraryItems = sourcePreferences.hideInLibraryItems.get()
    val mangaPagerFlowFlow = state.map { it.source to it.listing }
        .filter { (source, _) -> source != null }
        .map { (_, listing) -> listing }
        .distinctUntilChanged()
        .map { listing ->
            Pager(PagingConfig(pageSize = 25)) {
                // SY -->
                val pagingSource = createSourcePagingSource(listing.query ?: "", listing.filters)
                if (hideInLibraryItems) HideInLibraryPagingSource(pagingSource) else pagingSource
                // SY <--
            }.flow.map { pagingData ->
                pagingData.map { /* SY --> */(manga, metadata)/* SY <-- */ ->
                    getManga.subscribe(manga.url, manga.source)
                        .map { dbManga ->
                            // A stored row with a blank title must not hide
                            // the fresh title the source just returned.
                            val merged = dbManga?.copy(inLibraryViaMerge = manga.inLibraryViaMerge) ?: manga
                            if (merged.title.isBlank() && manga.title.isNotBlank()) {
                                merged.copy(ogTitle = manga.title, userTitle = null)
                            } else {
                                merged
                            }
                        }
                        // SY -->
                        .combineMetadata(metadata)
                        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), manga to metadata)
                    // SY <--
                }
                    .filter { !hideInLibraryItems || !(it.value.first.favorite || it.value.first.inLibraryViaMerge) }
            }
                .cachedIn(viewModelScope)
        }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyFlow())

    fun getColumnsPreference(orientation: Int): GridCells {
        val isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE
        val columns = if (isLandscape) {
            libraryPreferences.landscapeColumns
        } else {
            libraryPreferences.portraitColumns
        }.get()
        return if (columns == 0) GridCells.Adaptive(128.dp) else GridCells.Fixed(columns)
    }

    // SY -->
    open fun Flow<Manga>.combineMetadata(metadata: RaisedSearchMetadata?): Flow<Pair<Manga, RaisedSearchMetadata?>> {
        val metadataSource = source!!.getMainSource<MetadataSource<*, *>>()
        return map { manga ->
            manga to (metadataSource?.let { manga.memo.syMetadata()?.raiseMetadata(it.metaClass) ?: metadata })
        }
    }
    // SY <--

    fun resetFilters() {
        userInteracted = true
        val source = source ?: return
        state.update { it.copy(filters = source.getFilterList()) }
    }

    fun setListing(listing: Listing) {
        userInteracted = true
        state.update { it.copy(listing = listing, toolbarQuery = null) }
    }

    fun setFilters(filters: FilterList) {
        userInteracted = true
        state.update {
            it.copy(
                filters = filters,
            )
        }
    }

    fun search(query: String? = null, filters: FilterList? = null) {
        userInteracted = true
        // SY -->
        if (filters != null && filters !== state.value.filters) {
            state.update { state -> state.copy(filters = filters) }
        }
        // SY <--
        val input = state.value.listing as? Listing.Search
            ?: Listing.Search(query = null, filters = source?.getFilterList() ?: FilterList())

        state.update {
            it.copy(
                listing = input.copy(
                    query = query ?: input.query,
                    filters = filters ?: input.filters,
                ),
                toolbarQuery = query ?: input.query,
            )
        }
    }

    private var pendingGenre: String? = null

    fun searchGenre(genreName: String) {
        userInteracted = true
        // D18-GS06: queue until the source loads instead of dropping.
        val defaultFilters = source?.getFilterList() ?: run {
            pendingGenre = genreName
            return
        }
        var genreExists = false

        fun apply(filter: SourceModelFilter<*>): Boolean {
            if (!filter.name.equals(genreName, true)) {
                // Select/Text filters carry the genre as a value, not as the filter name.
                when (filter) {
                    is SourceModelFilter.Select<*> -> {
                        val index = filter.values.indexOfFirst {
                            it is String && it.equals(genreName, true)
                        }
                        if (index != -1) {
                            filter.state = index
                            return true
                        }
                    }
                    else -> {}
                }
                return false
            }
            when (filter) {
                is SourceModelFilter.TriState -> filter.state = 1
                is SourceModelFilter.CheckBox -> filter.state = true
                is SourceModelFilter.Text -> filter.state = genreName
                is SourceModelFilter.AutoComplete -> filter.state = listOf(genreName)
                is SourceModelFilter.Select<*> -> {
                    val index = filter.values.indexOfFirst {
                        it is String && it.equals(genreName, true)
                    }
                    if (index == -1) return false
                    filter.state = index
                }
                else -> return false
            }
            return true
        }

        filter@ for (sourceFilter in defaultFilters) {
            if (sourceFilter is SourceModelFilter.Group<*>) {
                for (filter in sourceFilter.state) {
                    if (filter is SourceModelFilter<*> && apply(filter)) {
                        genreExists = true
                        break@filter
                    }
                }
            } else if (apply(sourceFilter)) {
                genreExists = true
                break
            }
        }

        state.update {
            val listing = if (genreExists) {
                Listing.Search(query = null, filters = defaultFilters)
            } else {
                Listing.Search(query = genreName, filters = defaultFilters)
            }
            it.copy(
                filters = defaultFilters,
                listing = listing,
                toolbarQuery = listing.query,
            )
        }
    }

    /**
     * Adds or removes a manga from the library.
     *
     * @param manga the manga to update.
     */
    fun changeMangaFavorite(manga: Manga) {
        appScope.launch {
            val update = if (manga.favorite) {
                manga.removeCovers(coverCache)
                MangaUpdate(manga.id) { favoriteAt = null }
            } else {
                setMangaDefaultChapterFlags.await(manga)
                addTracks.bindEnhancedTrackers(manga, sourceManager.getOrStub(manga.source))
                MangaUpdate(manga.id) { favoriteAt = Clock.System.now() }
            }

            updateManga.await(update)
        }
    }

    fun addFavorite(manga: Manga) {
        viewModelScope.launch {
            val categories = getCategories()
            val defaultCategoryId = libraryPreferences.defaultCategory.get()
            val defaultCategory = categories.find { it.id == defaultCategoryId.toLong() }

            // Re-adding a previously removed manga keeps its old categories (P23-CAT-01)
            val existingIds = getCategories.await(manga.id).map { it.id }.filter { it != 0L }
            when {
                // Default category set
                defaultCategory != null -> {
                    moveMangaToCategories(manga, (existingIds + defaultCategory.id).distinct())

                    changeMangaFavorite(manga)
                }

                // Automatic 'Default' or no categories
                defaultCategoryId == 0 || categories.isEmpty() -> {
                    if (existingIds.isNotEmpty()) {
                        moveMangaToCategories(manga, existingIds)
                    }

                    changeMangaFavorite(manga)
                }

                // Choose a category
                else -> {
                    val preselectedIds = getCategories.await(manga.id).map { it.id }
                    setDialog(
                        Dialog.ChangeMangaCategory(
                            manga,
                            categories.mapAsCheckboxState { it.id in preselectedIds },
                        ),
                    )
                }
            }
        }
    }

    // SY -->
    open fun createSourcePagingSource(query: String, filters: FilterList): SourcePagingSource {
        return getRemoteManga(sourceId, query, filters)
    }
    // SY <--

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(): List<Category> {
        return getCategories.subscribe()
            .firstOrNull()
            ?.filterNot { it.isSystemCategory }
            .orEmpty()
    }

    suspend fun getDuplicateLibraryManga(manga: Manga): List<MangaWithChapterCount> {
        return getDuplicateLibraryManga.invoke(manga)
    }

    private fun moveMangaToCategories(manga: Manga, vararg categories: Category) {
        moveMangaToCategories(manga, categories.filter { it.id != 0L }.map { it.id })
    }

    fun moveMangaToCategories(manga: Manga, categoryIds: List<Long>) {
        // appScope: leaving the screen must not silently cancel the assignment (P23-CAT-02)
        appScope.launch(Dispatchers.IO) {
            setMangaCategories.await(
                mangaId = manga.id,
                categoryIds = categoryIds.toList(),
            )
        }
    }

    fun openFilterSheet() {
        setDialog(Dialog.Filter)
    }

    private var returnToFilter = false

    fun setDialog(dialog: Dialog?) {
        // P18-GS05: saved-search dialogs opened from the filter sheet
        // return to it on dismiss instead of closing everything.
        if (state.value.dialog is Dialog.Filter && dialog != null && dialog !is Dialog.Filter) {
            returnToFilter = true
        }
        if (dialog is Dialog.Filter) returnToFilter = false
        state.update { it.copy(dialog = dialog) }
    }

    fun dismissDialog() {
        if (returnToFilter && state.value.dialog !is Dialog.Filter) {
            returnToFilter = false
            state.update { it.copy(dialog = Dialog.Filter) }
        } else {
            state.update { it.copy(dialog = null) }
        }
    }

    fun showMigrateDialog(currentMangaId: Long, target: Manga) {
        viewModelScope.launch {
            val current = getManga.await(currentMangaId) ?: return@launch
            setDialog(Dialog.Migrate(target = target, current = current))
        }
    }

    fun setToolbarQuery(query: String?) {
        state.update { it.copy(toolbarQuery = query) }
    }

    sealed class Listing(open val query: String?, open val filters: FilterList) {
        data object Popular : Listing(query = GetRemoteManga.QUERY_POPULAR, filters = FilterList())
        data object Latest : Listing(query = GetRemoteManga.QUERY_LATEST, filters = FilterList())
        data class Search(
            override val query: String?,
            override val filters: FilterList,
        ) : Listing(query = query, filters = filters)

        companion object {
            fun valueOf(query: String?): Listing {
                return when (query) {
                    GetRemoteManga.QUERY_POPULAR -> Popular
                    GetRemoteManga.QUERY_LATEST -> Latest
                    else -> Search(query = query, filters = FilterList()) // filters are filled in later
                }
            }
        }
    }

    sealed interface Dialog {
        data object Filter : Dialog
        data class RemoveManga(val manga: Manga) : Dialog
        data class AddDuplicateManga(val manga: Manga, val duplicates: List<MangaWithChapterCount>) : Dialog
        data class ChangeMangaCategory(
            val manga: Manga,
            val initialSelection: List<CheckboxState.State<Category>>,
        ) : Dialog
        data class Migrate(val target: Manga, val current: Manga) : Dialog

        // SY -->
        data class DeleteSavedSearch(val idToDelete: Long, val name: String) : Dialog
        data class CreateSavedSearch(val currentSavedSearches: List<String>) : Dialog
        data class RenameSavedSearch(val id: Long, val name: String) : Dialog
        data class UpdateSavedSearch(val name: String) : Dialog
        data class AddFeed(val feedId: Long, val name: String) : Dialog
        // SY <--
    }

    @Immutable
    data class State(
        val listing: Listing,
        val source: Source? = null,
        val filters: FilterList = FilterList(),
        val toolbarQuery: String? = null,
        val dialog: Dialog? = null,
        // SY -->
        val filterable: Boolean = true,
        // SY <--
    ) {
        val isUserQuery get() = listing is Listing.Search && !listing.query.isNullOrEmpty()
    }

    // SY -->
    fun onSaveSearch() {
        viewModelScope.launch(Dispatchers.IO) {
            val names = savedSearches.value.map { it.name }
            state.update { it.copy(dialog = Dialog.CreateSavedSearch(names)) }
        }
    }

    fun onSavedSearch(
        search: EXHSavedSearch,
        onToast: (StringResource) -> Unit,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            if (search.filterList == null && state.value.filters.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    onToast(SYMR.strings.save_search_invalid)
                }
                return@launch
            }

            val allDefault = search.filterList != null && search.filterList == source!!.getFilterList()
            setDialog(null)

            val filters = search.filterList
                ?.takeUnless { allDefault }
                ?: source!!.getFilterList()

            state.update {
                it.copy(
                    listing = Listing.Search(
                        query = search.query,
                        filters = filters,
                    ),
                    filters = filters,
                    toolbarQuery = search.query,
                )
            }
        }
    }

    fun onSavedSearchRename(search: EXHSavedSearch) {
        state.update { it.copy(dialog = Dialog.RenameSavedSearch(search.id, search.name)) }
    }

    fun onSavedSearchUpdate(search: EXHSavedSearch) {
        state.update { it.copy(dialog = Dialog.UpdateSavedSearch(search.name)) }
    }

    fun updateSearch(name: String, onToast: (StringResource) -> Unit) {
        appScope.launch {
            val query = state.value.toolbarQuery?.takeUnless {
                it.isBlank() || it == GetRemoteManga.QUERY_POPULAR || it == GetRemoteManga.QUERY_LATEST
            }?.trim()
            val filterList = state.value.filters.ifEmpty { source!!.getFilterList() }
            val filtersJson = try {
                SavedSearchFilters.serialize(filterList)
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    onToast(SYMR.strings.save_search_invalid)
                }
                return@launch
            }
            upsertSavedSearch.await(
                source = source!!.id,
                name = name,
                query = query,
                filtersJson = filtersJson,
            )
        }
    }

    fun onSavedSearchDelete(search: EXHSavedSearch) {
        state.update { it.copy(dialog = Dialog.DeleteSavedSearch(search.id, search.name)) }
    }

    fun renameSearch(id: Long, name: String, onToast: (StringResource) -> Unit) {
        appScope.launch {
            val search = getSavedSearchById.awaitOrNull(id) ?: return@launch
            try {
                updateSavedSearch.await(id, name, search.query, search.filtersJson)
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    onToast(SYMR.strings.save_search_invalid_name)
                }
            }
        }
    }

    private suspend fun hasTooManyFeeds(): Boolean {
        return countFeedSavedSearchBySourceId.await(sourceId) > 10
    }

    fun onSavedSearchAddToFeed(
        search: EXHSavedSearch,
        onToast: (StringResource) -> Unit,
    ) {
        appScope.launch {
            if (hasTooManyFeeds()) {
                withContext(Dispatchers.Main) {
                    onToast(SYMR.strings.too_many_in_feed)
                }
                return@launch
            }
            openAddFeed(search.id, search.name)
        }
    }

    fun openAddFeed(feedId: Long, name: String) {
        state.update { it.copy(dialog = Dialog.AddFeed(feedId, name)) }
    }

    fun createFeed(savedSearchId: Long) {
        appScope.launch {
            insertFeedSavedSearch.await(
                FeedSavedSearch(
                    id = -1,
                    source = sourceId,
                    savedSearch = savedSearchId,
                    global = false,
                    feedOrder = 0,
                ),
            )
        }
    }

    fun saveSearch(
        name: String,
        onToast: (StringResource) -> Unit,
    ) {
        appScope.launch {
            val query = state.value.toolbarQuery?.takeUnless {
                it.isBlank() || it == GetRemoteManga.QUERY_POPULAR || it == GetRemoteManga.QUERY_LATEST
            }?.trim()
            val filterList = state.value.filters.ifEmpty { source!!.getFilterList() }
            val filtersJson = try {
                SavedSearchFilters.serialize(filterList)
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    onToast(SYMR.strings.save_search_invalid)
                }
                return@launch
            }
            insertSavedSearch.await(
                source = source!!.id,
                name = name.trim(),
                query = query,
                filtersJson = filtersJson,
            )
        }
    }

    fun deleteSearch(savedSearchId: Long) {
        appScope.launch {
            deleteSavedSearchById.await(savedSearchId)
        }
    }

    fun onSavedSearchReorder(orderedIds: List<Long>) {
        appScope.launch {
            reorderSavedSearch.changeOrder(sourceId, orderedIds)
            val byId = savedSearches.value.associateBy { it.id }
            _savedSearches.value = orderedIds.mapNotNull { byId[it] }
        }
    }

    fun onMangaDexRandom(
        onError: (StringResource) -> Unit = {},
        onRandomFound: (String) -> Unit,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            // Offline, a MangaDex 5xx or an expired token must toast, not crash.
            val random = runCatchingCancellable {
                source?.getMainSource<MangaDex>()?.fetchRandomMangaUrl()
            }.onFailure { e ->
                logcat(LogPriority.ERROR, e) { "Failed to fetch a random MangaDex manga" }
                onError(MR.strings.unknown_error)
            }.getOrNull() ?: return@launch
            onRandomFound(random)
        }
    }

    protected fun update(block: (State) -> State) {
        state.update(block)
    }
    // SY <--
}

/**
 * Filters library items inside the paging source, fetching further pages when a
 * whole page is already in the library, instead of showing "no results".
 */
private class HideInLibraryPagingSource(
    private val delegate: SourcePagingSource,
) : PagingSource<Long, Pair<tachiyomi.domain.manga.model.Manga, exh.metadata.metadata.RaisedSearchMetadata?>>() {
    override suspend fun load(
        params: LoadParams<Long>,
    ): LoadResult<Long, Pair<tachiyomi.domain.manga.model.Manga, exh.metadata.metadata.RaisedSearchMetadata?>> {
        var result = delegate.load(params)
        var pages = 0
        while (result is LoadResult.Page && pages < 10) {
            val filtered = result.data.filterNot { it.first.favorite }
            if (filtered.isNotEmpty() || result.nextKey == null) {
                return LoadResult.Page(filtered, result.prevKey, result.nextKey)
            }
            pages++
            result = delegate.load(
                LoadParams.Append(result.nextKey!!, params.loadSize, params.placeholdersEnabled),
            )
        }
        return result
    }

    override fun getRefreshKey(
        state: PagingState<Long, Pair<tachiyomi.domain.manga.model.Manga, exh.metadata.metadata.RaisedSearchMetadata?>>,
    ): Long? = delegate.getRefreshKey(state)
}
