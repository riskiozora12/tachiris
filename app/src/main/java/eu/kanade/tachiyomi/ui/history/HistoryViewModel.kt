package eu.kanade.tachiyomi.ui.history

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.insertSeparators
import androidx.paging.map
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.presentation.history.HistoryUiModel
import eu.kanade.tachiyomi.util.lang.toLocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.lang.SubscriberGate
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.RemoveHistory
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class HistoryViewModel(
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val addTracks: AddTracks,
    private val getCategories: GetCategories,
    private val getDuplicateLibraryManga: GetDuplicateLibraryManga,
    private val getHistory: GetHistory,
    private val getManga: GetManga,
    private val getNextChapters: GetNextChapters,
    private val libraryPreferences: LibraryPreferences,
    private val removeHistory: RemoveHistory,
    private val setMangaCategories: SetMangaCategories,
    private val updateManga: UpdateManga,
    private val sourceManager: SourceManager,
) : ViewModel() {

    private val subscriberGate = SubscriberGate()

    val snackbarHostState: SnackbarHostState = SnackbarHostState()

    private val _events: Channel<Event> = Channel(Channel.UNLIMITED)
    val events: Flow<Event> = _events.receiveAsFlow()

    private val searchQuery = MutableStateFlow<String?>(null)

    // SY -->
    private val onlyUnread = MutableStateFlow(false)
    // SY <--

    private val dialog = MutableStateFlow<Dialog?>(null)

    // Item 4/P1: the History screen used to receive the ENTIRE result set as a List on every
    // table change (and only after that could the app be marked ready); now it consumes a
    // PagingData flow backed by LIMIT/OFFSET windows of the same query. Date separators and the
    // item wrapper are applied on the loaded window only, and QueryPagingSource invalidates the
    // pager on history changes so visible pages stay fresh without reloading the whole table.
    val history: Flow<PagingData<HistoryUiModel>> = combine(searchQuery.debounce(300).distinctUntilChanged(), onlyUnread) { q, u -> q to u }
        .flatMapLatest { (query, onlyUnread) ->
            Pager(
                config = PagingConfig(
                    pageSize = State.HISTORY_PAGE_SIZE,
                    initialLoadSize = State.HISTORY_INITIAL_LOAD_SIZE,
                    prefetchDistance = State.HISTORY_PAGE_SIZE / 2,
                    enablePlaceholders = false,
                ),
                pagingSourceFactory = { getHistory.subscribePaged(query ?: "", onlyUnread) },
            )
                .flow
                .map { pagingData ->
                    pagingData
                        .map { HistoryUiModel.Item(it) }
                        .insertSeparators<HistoryUiModel.Item, HistoryUiModel> { before, after ->
                            val beforeDate = before?.item?.readAt?.toLocalDate()
                            val afterDate = after?.item?.readAt?.toLocalDate()
                            when {
                                beforeDate != afterDate && afterDate != null -> HistoryUiModel.Header(afterDate)
                                // Return null to avoid adding a separator between two items.
                                else -> null
                            }
                        }
                }
                .catch { error ->
                    logcat(LogPriority.ERROR, error)
                    _events.send(Event.InternalError)
                }
        }
        .cachedIn(viewModelScope + subscriberGate)

    val state: StateFlow<State> = combine(
        searchQuery,
        dialog,
        // SY -->
        onlyUnread,
        // SY <--
    ) { searchQuery, dialog, onlyUnread ->
        State(searchQuery = searchQuery, dialog = dialog, onlyUnread = onlyUnread)
    }
        .stateIn(viewModelScope + subscriberGate, subscriberGate.whileSubscribed(5.seconds), State())

    suspend fun getNextChapter(): Chapter? {
        return getNextChapters.await(onlyUnread = false).firstOrNull()
    }

    fun getNextChapterForManga(mangaId: Long, chapterId: Long) {
        viewModelScope.launch {
            sendNextChapterEvent(getNextChapters.await(mangaId, chapterId, onlyUnread = false))
        }
    }

    private suspend fun sendNextChapterEvent(chapters: List<Chapter>) {
        val chapter = chapters.firstOrNull()
        _events.send(Event.OpenChapter(chapter))
    }

    fun removeFromHistory(history: HistoryWithRelations) {
        viewModelScope.launch {
            removeHistory.await(history)
        }
    }

    fun removeAllFromHistory(mangaId: Long) {
        viewModelScope.launch {
            removeHistory.await(mangaId)
        }
    }

    fun removeAllHistory() {
        viewModelScope.launch {
            val result = removeHistory.awaitAll()
            if (!result) return@launch
            _events.send(Event.HistoryCleared)
        }
    }

    fun updateSearchQuery(query: String?) {
        searchQuery.update { query }
    }

    // SY -->
    fun toggleOnlyUnread() {
        onlyUnread.update { !it }
    }
    // SY <--

    fun setDialog(dialog: Dialog?) {
        this.dialog.update { dialog }
    }

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(): List<Category> {
        return getCategories.await().filterNot { it.isSystemCategory }
    }

    private fun moveMangaToCategory(mangaId: Long, categories: Category?) {
        val categoryIds = listOfNotNull(categories).map { it.id }
        moveMangaToCategory(mangaId, categoryIds)
    }

    private fun moveMangaToCategory(mangaId: Long, categoryIds: List<Long>) {
        appScope.launch {
            setMangaCategories.await(mangaId, categoryIds)
        }
    }

    fun moveMangaToCategoriesAndAddToLibrary(manga: Manga, categories: List<Long>) {
        moveMangaToCategory(manga.id, categories)
        if (manga.favorite) return

        viewModelScope.launch {
            // P26-702: bind trackers only after the favorite is actually saved.
            if (updateManga.awaitUpdateFavorite(manga.id, true)) {
                appScope.launch { addTracks.bindEnhancedTrackers(manga, sourceManager.getOrStub(manga.source)) }
            }
        }
    }

    private suspend fun getMangaCategoryIds(manga: Manga): List<Long> {
        return getCategories.await(manga.id)
            .map { it.id }
    }

    fun addFavorite(mangaId: Long) {
        viewModelScope.launch {
            val manga = getManga.await(mangaId) ?: return@launch

            val duplicates = getDuplicateLibraryManga(manga)
            if (duplicates.isNotEmpty()) {
                dialog.update { Dialog.DuplicateManga(manga, duplicates) }
                return@launch
            }

            addFavorite(manga)
        }
    }

    fun addFavorite(manga: Manga) {
        viewModelScope.launch {
            // Move to default category if applicable
            val categories = getCategories()
            val defaultCategoryId = libraryPreferences.defaultCategory.get().toLong()
            val defaultCategory = categories.find { it.id == defaultCategoryId }

            when {
                // Default category set
                defaultCategory != null -> {
                    val result = updateManga.awaitUpdateFavorite(manga.id, true)
                    if (!result) return@launch
                    val existingIds = getMangaCategoryIds(manga).filter { it != 0L }
                    moveMangaToCategory(manga.id, (existingIds + defaultCategory.id).distinct())
                }

                // Automatic 'Default' or no categories
                defaultCategoryId == 0L || categories.isEmpty() -> {
                    val result = updateManga.awaitUpdateFavorite(manga.id, true)
                    if (!result) return@launch
                    val existingIds = getMangaCategoryIds(manga).filter { it != 0L }
                    if (existingIds.isEmpty()) moveMangaToCategory(manga.id, null)
                }

                // Choose a category: P26-702 bind happens on confirm, not on
                // showing (or cancelling) the dialog.
                else -> {
                    showChangeCategoryDialog(manga)
                    return@launch
                }
            }

            appScope.launch { addTracks.bindEnhancedTrackers(manga, sourceManager.getOrStub(manga.source)) }
        }
    }

    fun showMigrateDialog(target: Manga, current: Manga) {
        dialog.update { Dialog.Migrate(target = target, current = current) }
    }

    fun showChangeCategoryDialog(manga: Manga) {
        viewModelScope.launch {
            val categories = getCategories()
            val selection = getMangaCategoryIds(manga)
            dialog.update {
                Dialog.ChangeCategory(
                    manga = manga,
                    initialSelection = categories.mapAsCheckboxState { it.id in selection },
                )
            }
        }
    }

    @Immutable
    data class State(
        val searchQuery: String? = null,
        val dialog: Dialog? = null,
        // SY -->
        val onlyUnread: Boolean = false,
        // SY <--
    ) {
        companion object {
            // Item 4/P1: page geometry for the History paged list. 50 rows per page, first load
            // 100 — small enough that a huge history table never materializes at once, big enough
            // that fast scrolling past the viewport stays ahead of the user.
            const val HISTORY_PAGE_SIZE = 50
            const val HISTORY_INITIAL_LOAD_SIZE = 100
        }
    }

    sealed interface Dialog {
        data object DeleteAll : Dialog
        data class Delete(val history: HistoryWithRelations) : Dialog
        data class DuplicateManga(val manga: Manga, val duplicates: List<MangaWithChapterCount>) : Dialog
        data class ChangeCategory(
            val manga: Manga,
            val initialSelection: List<CheckboxState<Category>>,
        ) : Dialog
        data class Migrate(val target: Manga, val current: Manga) : Dialog
    }

    sealed interface Event {
        data class OpenChapter(val chapter: Chapter?) : Event
        data object InternalError : Event
        data object HistoryCleared : Event
    }
}
