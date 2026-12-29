package eu.kanade.tachiyomi.ui.browse.feed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.util.fastAny
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.browse.FeedItemUI
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.util.system.LocaleHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import mihon.core.metro.AppCoroutineScope
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.util.lang.SubscriberGate
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.source.interactor.CountFeedSavedSearchGlobal
import tachiyomi.domain.source.interactor.DeleteFeedSavedSearchById
import tachiyomi.domain.source.interactor.GetFeedSavedSearchGlobal
import tachiyomi.domain.source.interactor.GetSavedSearchBySourceId
import tachiyomi.domain.source.interactor.GetSavedSearchGlobalFeed
import tachiyomi.domain.source.interactor.InsertFeedSavedSearch
import tachiyomi.domain.source.interactor.ReorderFeed
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.service.SourceManager
import xyz.nulldev.ts.api.http.serializer.FilterSerializer
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import androidx.compose.runtime.State as ComposeState
import tachiyomi.domain.manga.model.Manga as DomainManga

/**
 * SY-specific file
 *
 * Presenter of [feedTab]
 */
@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
open class FeedViewModel(
    val sourceManager: SourceManager,
    val sourcePreferences: SourcePreferences,
    private val getManga: GetManga,
    private val networkToLocalManga: NetworkToLocalManga,
    private val getFeedSavedSearchGlobal: GetFeedSavedSearchGlobal,
    private val getSavedSearchGlobalFeed: GetSavedSearchGlobalFeed,
    private val countFeedSavedSearchGlobal: CountFeedSavedSearchGlobal,
    private val getSavedSearchBySourceId: GetSavedSearchBySourceId,
    private val insertFeedSavedSearch: InsertFeedSavedSearch,
    private val deleteFeedSavedSearchById: DeleteFeedSavedSearchById,
    private val reorderFeed: ReorderFeed,
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val basePreferences: BasePreferences,
) : ViewModel() {

    /** Incognito browsing must not leave a last-used-source trace. */
    fun rememberLastUsedSource(sourceId: Long) {
        if (!basePreferences.incognitoMode.get()) {
            sourcePreferences.lastUsedSource.set(sourceId)
        }
    }

    private val subscriberGate = SubscriberGate()

    private val mutableState = MutableStateFlow(State())

    /**
     * When the feed data was last (re)fetched. Used to decide whether the feed is stale
     * whenever the Browse tab is selected again, so switching tabs no longer refires
     * every feed's HTTP request regardless of how fresh the data is.
     */
    private var lastFetchStartedAt = 0L

    /**
     * Feed data older than this is considered stale when the Browse tab is opened.
     * Pull-to-refresh always bypasses this gate.
     */
    private val STALE_AFTER = 15.minutes

    // Keeps the feed while it's hidden, but holds back database updates until it's shown again
    val state: StateFlow<State> = mutableState
        .stateIn(viewModelScope + subscriberGate, subscriberGate.whileSubscribed(5.seconds), State())

    private val _events = Channel<Event>(Int.MAX_VALUE)
    val events = _events.receiveAsFlow()

    private val coroutineDispatcher = Executors.newFixedThreadPool(1).asCoroutineDispatcher()

    init {
        addCloseable(coroutineDispatcher)
        getFeedSavedSearchGlobal.subscribe()
            .distinctUntilChanged()
            .onEach { feeds ->
                // P20-FEED-05: keep results per feed.id; fetch only new/changed feeds
                val previous = mutableState.value.items.orEmpty().associateBy { it.feed.id }
                val items = getSourcesToGetFeed(feeds).map { (feed, savedSearch) ->
                    val old = previous[feed.id]
                    val unchanged = old != null && old.feed.source == feed.source &&
                        old.feed.savedSearch == feed.savedSearch && old.results != null
                    createCatalogueSearchItem(
                        feed = feed,
                        savedSearch = savedSearch,
                        source = sourceManager.get(feed.source),
                        results = if (unchanged) old.results else null,
                    )
                }
                mutableState.update { state -> state.copy(items = items) }
                val toFetch = items.filter { it.results == null }
                if (toFetch.isNotEmpty()) getFeed(toFetch)
            }
            .catch { _events.send(Event.FailedFetchingSources) }
            .launchIn(viewModelScope + subscriberGate)
    }

    /**
     * Called when the Browse tab is selected (FeedRefreshEvent).
     *
     * Previously this unconditionally cleared all results and refetched every feed's
     * first page, so each tab visit cost one HTTP request per feed plus the matching
     * DB writes, even seconds after the previous fetch. Now it only does that when the
     * data is older than [STALE_AFTER] and no fetch is already in flight.
     */
    fun init() {
        val stale = System.currentTimeMillis() - lastFetchStartedAt >= STALE_AFTER.inWholeMilliseconds
        val busy = mutableState.value.isLoadingItems
        if (!stale || busy) return
        forceRefresh()
    }

    /**
     * Unconditional refetch, used by pull-to-refresh.
     */
    fun forceRefresh() {
        viewModelScope.launch(Dispatchers.IO) {
            val newItems = mutableState.value.items?.map { it.copy(results = null) } ?: return@launch
            mutableState.update { state ->
                state.copy(
                    items = newItems,
                )
            }
            getFeed(newItems)
        }
    }

    fun openAddDialog() {
        viewModelScope.launch(Dispatchers.IO) {
            if (hasTooManyFeeds()) {
                _events.send(Event.TooManyFeeds)
                return@launch
            }
            val enabledSources = getEnabledSources()
            mutableState.update { state ->
                state.copy(
                    dialog = Dialog.AddFeed(enabledSources),
                )
            }
        }
    }

    fun openAddSearchDialog(source: Source) {
        viewModelScope.launch(Dispatchers.IO) {
            mutableState.update { state ->
                state.copy(
                    dialog = Dialog.AddFeedSearch(
                        source,
                        (
                            (if (source.supportsLatest) listOf(null) else emptyList()) +
                                getSourceSavedSearches(source.id)
                            ),
                    ),
                )
            }
        }
    }

    fun openDeleteDialog(feed: FeedSavedSearch) {
        viewModelScope.launch(Dispatchers.IO) {
            mutableState.update { state ->
                state.copy(
                    dialog = Dialog.DeleteFeed(feed),
                )
            }
        }
    }

    private suspend fun hasTooManyFeeds(): Boolean {
        return countFeedSavedSearchGlobal.await() > 10
    }

    suspend fun getEnabledSources(): List<Source> {
        val languages = sourcePreferences.enabledLanguages.get()
        val pinnedSources = sourcePreferences.pinnedSources.get()
        val disabledSources = sourcePreferences.disabledSources.get()
            .mapNotNull { it.toLongOrNull() }

        val list = sourceManager.getVisibleSources()
            .filter { it.lang in languages }
            .filterNot { it.id in disabledSources }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { "(${it.lang}) ${it.name}" })

        return list.sortedBy { it.id.toString() !in pinnedSources }
    }

    suspend fun getSourceSavedSearches(sourceId: Long): List<SavedSearch> {
        return getSavedSearchBySourceId.await(sourceId)
    }

    fun createFeed(source: Source, savedSearch: SavedSearch?) {
        appScope.launch {
            insertFeedSavedSearch.await(
                FeedSavedSearch(
                    id = -1,
                    source = source.id,
                    savedSearch = savedSearch?.id,
                    global = true,
                    feedOrder = 0,
                ),
            )
        }
    }

    fun deleteFeed(feed: FeedSavedSearch) {
        appScope.launch {
            deleteFeedSavedSearchById.await(feed.id)
        }
    }

    fun changeOrder(feed: FeedSavedSearch, newIndex: Int) {
        appScope.launch {
            reorderFeed.changeOrder(feed, newIndex)
        }
    }

    private suspend fun getSourcesToGetFeed(feedSavedSearch: List<FeedSavedSearch>): List<Pair<FeedSavedSearch, SavedSearch?>> {
        val savedSearches = getSavedSearchGlobalFeed.await()
            .associateBy { it.id }
        return feedSavedSearch
            .map { it to savedSearches[it.savedSearch] }
    }

    /**
     * Creates a catalogue search item
     */
    private fun createCatalogueSearchItem(
        feed: FeedSavedSearch,
        savedSearch: SavedSearch?,
        source: Source?,
        results: List<DomainManga>?,
    ): FeedItemUI {
        return FeedItemUI(
            feed,
            savedSearch,
            source,
            savedSearch?.name ?: (source?.name ?: feed.source.toString()),
            if (savedSearch != null) {
                source?.name ?: feed.source.toString()
            } else {
                LocaleHelper.getLocalizedDisplayName(source?.lang)
            },
            results,
        )
    }

    /**
     * Initiates get manga per feed.
     */
    private fun getFeed(feedSavedSearch: List<FeedItemUI>) {
        viewModelScope.launch {
            var anySuccess = false
            feedSavedSearch.map { itemUI ->
                async {
                    var success = false
                    val page = try {
                        if (itemUI.source != null) {
                            withContext(coroutineDispatcher) {
                                if (itemUI.savedSearch == null) {
                                    itemUI.source.getLatestUpdates(1)
                                } else {
                                    itemUI.source.getSearchManga(
                                        1,
                                        itemUI.savedSearch.query.orEmpty(),
                                        getFilterList(itemUI.savedSearch, itemUI.source),
                                    )
                                }
                            }.mangas.also { success = true }
                        } else {
                            emptyList()
                        }
                    } catch (e: Throwable) {
                        // P19-601: extension Errors (linkage etc.) must not crash the feed.
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        emptyList()
                    }
                    if (success) anySuccess = true

                    val result = withContext(Dispatchers.IO) {
                        itemUI.copy(
                            results = networkToLocalManga(page.map { it.toDomainManga(itemUI.source!!.id) }),
                        )
                    }

                    mutableState.update { state ->
                        state.copy(
                            items = state.items?.map { if (it.feed.id == result.feed.id) result else it },
                        )
                    }
                }
            }.awaitAll()
            // P20-FEED-04: failed fetch is not fresh
            if (anySuccess) lastFetchStartedAt = System.currentTimeMillis()
        }
    }

    private val filterSerializer = FilterSerializer()

    private fun getFilterList(savedSearch: SavedSearch, source: Source): FilterList {
        // P19-603: no/invalid saved filters means the source's own defaults,
        // never an empty FilterList the extension may index into.
        val filters = savedSearch.filtersJson
            ?: return runCatching { source.getFilterList() }.getOrElse { FilterList() }
        return runCatching {
            val originalFilters = source.getFilterList()
            filterSerializer.deserialize(
                filters = originalFilters,
                json = Json.decodeFromString(filters),
            )
            originalFilters
        }.getOrElse {
            runCatching { source.getFilterList() }.getOrElse { FilterList() }
        }
    }

    @Composable
    fun getManga(initialManga: DomainManga): ComposeState<DomainManga> {
        return produceState(initialValue = initialManga) {
            getManga.subscribe(initialManga.url, initialManga.source)
                .collectLatest { manga ->
                    if (manga == null) return@collectLatest
                    value = manga
                }
        }
    }

    fun dismissDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    fun setShowingFeedOrderScreen(showing: Boolean) {
        mutableState.update { it.copy(showingFeedOrderScreen = showing) }
    }

    sealed class Dialog {
        data class AddFeed(val options: List<Source>) : Dialog()
        data class AddFeedSearch(val source: Source, val options: List<SavedSearch?>) : Dialog()
        data class DeleteFeed(val feed: FeedSavedSearch) : Dialog()
    }

    sealed class Event {
        data object FailedFetchingSources : Event()
        data object TooManyFeeds : Event()
    }

    data class State(
        val dialog: Dialog? = null,
        val items: List<FeedItemUI>? = null,
        val showingFeedOrderScreen: Boolean = false,
    ) {
        val isLoading
            get() = items == null

        val isEmpty
            get() = items.isNullOrEmpty()

        val isLoadingItems
            get() = items?.fastAny { it.results == null } != false
    }
}
