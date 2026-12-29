package mihon.feature.migration.list

import android.content.Context
import androidx.annotation.FloatRange
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.ImageRequest
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import exh.util.ThrottleManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.feature.migration.list.models.MigratingManga
import mihon.feature.migration.list.models.MigratingManga.SearchResult
import mihon.feature.migration.list.search.CoverSimilarity
import mihon.feature.migration.list.search.SmartSourceSearchEngine
import mihon.feature.migration.list.search.runMigrationBatch
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChapterSummaryByMangaId
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

@AssistedInject
class MigrationListViewModel(
    @Assisted mangaIds: Collection<Long>,
    @Assisted extraSearchQuery: String?,
    private val preferences: SourcePreferences,
    private val sourceManager: SourceManager,
    private val getManga: GetManga,
    private val networkToLocalManga: NetworkToLocalManga,
    private val getChapterSummaryByMangaId: GetChapterSummaryByMangaId,
    private val migrateManga: MigrateMangaUseCase,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    // SY -->
    private val context: Context,
    // SY <--
) : ViewModel() {

    val state: StateFlow<MigrationListViewModel.State>
        field = MutableStateFlow<MigrationListViewModel.State>(State())

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(mangaIds: Collection<Long>, extraSearchQuery: String?): MigrationListViewModel
    }

    private val smartSearchEngine = SmartSourceSearchEngine(extraSearchQuery)

    // SY -->
    private val throttleManager = ThrottleManager()
    // SY <--

    val items
        inline get() = state.value.items

    private val hideUnmatched = preferences.migrationHideUnmatched.get()
    private val hideWithoutUpdates = preferences.migrationHideWithoutUpdates.get()

    private val navigateBackChannel = Channel<Unit>()
    val navigateBackEvent = navigateBackChannel.receiveAsFlow()

    // SY -->
    private val _events = Channel<Event>()
    val events = _events.receiveAsFlow()

    sealed interface Event {
        data object MigrationFailed : Event
        data object UndoFailed : Event
    }

    private data class UndoEntry(val current: Manga, val target: Manga)

    private var lastBatchUndo: List<UndoEntry> = emptyList()
    // SY <--

    private var migrateJob: Job? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val manga = mangaIds
                .map {
                    async {
                        val manga = getManga.await(it) ?: return@async null
                        val chapterInfo = getChapterInfo(it)
                        MigratingManga(
                            manga = manga,
                            chapterCount = chapterInfo.chapterCount,
                            latestChapter = chapterInfo.latestChapter,
                            source = sourceManager.getOrStub(manga.source).getNameForMangaInfo(preferences),
                            parentContext = viewModelScope.coroutineContext,
                        )
                    }
                }
                .awaitAll()
                .filterNotNull()
            state.update { it.copy(items = manga) }
            runMigrations(manga)
        }
    }

    private suspend fun getChapterInfo(id: Long) = getChapterSummaryByMangaId.await(id).let { summary ->
        ChapterInfo(
            latestChapter = summary.latestChapterNumber,
            chapterCount = summary.chapterCount.toInt(),
        )
    }

    private suspend fun Manga.toSuccessSearchResult(): SearchResult.Success {
        val chapterInfo = getChapterInfo(id)
        val source = sourceManager.getOrStub(source).getNameForMangaInfo(preferences)
        return SearchResult.Success(
            manga = this,
            chapterCount = chapterInfo.chapterCount,
            latestChapter = chapterInfo.latestChapter,
            source = source,
        )
    }

    private suspend fun runMigrations(mangas: List<MigratingManga>) {
        // SY -->
        throttleManager.resetThrottle()
        // SY <--
        val prioritizeByChapters = preferences.migrationPrioritizeByChapters.get()
        val deepSearchMode = preferences.migrationDeepSearchMode.get()

        val sources = preferences.migrationSources.get()
            .mapNotNull { sourceManager.get(it) }

        for (manga in mangas) {
            if (!currentCoroutineContext().isActive) break
            if (manga.manga.id !in state.value.mangaIds) continue
            if (manga.searchResult.value != SearchResult.Searching) continue
            if (!manga.migrationScope.isActive) continue

            // SY -->
            val outcome = try {
                manga.migrationScope.async {
                    if (prioritizeByChapters) {
                        val sourceSemaphore = Semaphore(5)
                        val outcomes = sources.map { source ->
                            async {
                                sourceSemaphore.withPermit {
                                    searchSource(manga.manga, source, deepSearchMode)
                                }
                            }
                        }.map { it.await() }
                        outcomes.filterIsInstance<SourceSearchOutcome.Found>()
                            .filter { it.chapterInfo.chapterCount > 0 }
                            .maxByOrNull { it.chapterInfo.latestChapter ?: 0.0 }
                            ?: outcomes.filterIsInstance<SourceSearchOutcome.Doubtful>().firstOrNull()
                            ?: SourceSearchOutcome.None
                    } else {
                        // Destination sources in the user's chosen order: a
                        // confident match wins, doubtful candidates from an
                        // earlier source are kept while later sources are
                        // still checked for a confident match.
                        var doubtful: SourceSearchOutcome.Doubtful? = null
                        for (source in sources) {
                            when (val result = searchSource(manga.manga, source, deepSearchMode)) {
                                is SourceSearchOutcome.Found -> return@async result
                                is SourceSearchOutcome.Doubtful -> if (doubtful == null) doubtful = result
                                SourceSearchOutcome.None -> Unit
                            }
                        }
                        doubtful ?: SourceSearchOutcome.None
                    }
                }
                    .await()
            } catch (_: CancellationException) {
                continue
            }

            if (outcome is SourceSearchOutcome.Found && outcome.manga.thumbnailUrl == null) {
                try {
                    val _ = updateMangaFromRemote(outcome.manga, updateDetails = true, manualFetch = true)
                        .getOrThrow()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }

            manga.searchResult.value = when (outcome) {
                is SourceSearchOutcome.Found -> outcome.manga.toSuccessSearchResult()
                is SourceSearchOutcome.Doubtful -> SearchResult.Doubtful(outcome.candidates)
                SourceSearchOutcome.None -> SearchResult.NotFound
            }

            if (outcome is SourceSearchOutcome.None && hideUnmatched) {
                removeManga(manga)
            }
            if (outcome is SourceSearchOutcome.Found &&
                hideWithoutUpdates &&
                (outcome.chapterInfo.latestChapter ?: 0.0) <= (manga.latestChapter ?: 0.0)
            ) {
                removeManga(manga)
            }
            // SY <--

            updateMigrationProgress()
        }
    }

    // SY -->
    private sealed interface SourceSearchOutcome {
        data class Found(val manga: Manga, val chapterInfo: ChapterInfo) : SourceSearchOutcome
        data class Doubtful(val candidates: List<SearchResult.Candidate>) : SourceSearchOutcome
        data object None : SourceSearchOutcome
    }
    // SY <--

    private suspend fun searchSource(
        manga: Manga,
        source: Source,
        deepSearchMode: Boolean,
    ): SourceSearchOutcome {
        return try {
            // SY -->
            val knownTitles = (listOf(manga.title, manga.ogTitle, manga.userTitle.orEmpty()) + manga.altTitles)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            // SY -->
            // Cover similarity rescues a candidate listed under a
            // completely different title: it surfaces as a doubtful
            // candidate to pick, never as an automatic merge.
            val coverHash = coverHashOf(manga)
            when (
                val searchResult = smartSearchEngine.searchSmart(
                    source = source,
                    knownTitles = knownTitles,
                    deep = deepSearchMode,
                    coverHash = coverHash,
                    candidateCoverHash = if (coverHash != null) {
                        { candidate -> coverHashOf(candidate) }
                    } else {
                        null
                    },
                )
            ) {
                // SY <--
                is SmartSourceSearchEngine.SmartSearchResult.Auto -> {
                    val found = searchResult.manga
                    if (found.url == manga.url && source.id == manga.source) {
                        return SourceSearchOutcome.None
                    }
                    val localManga = networkToLocalManga(found)
                    try {
                        val _ = updateMangaFromRemote(
                            localManga,
                            updateChapters = true,
                            throttleFunc = throttleManager::throttle,
                        ).getOrThrow()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        logcat(LogPriority.ERROR, e)
                    }
                    SourceSearchOutcome.Found(localManga, getChapterInfo(localManga.id))
                }
                is SmartSourceSearchEngine.SmartSearchResult.Doubtful -> {
                    val candidates = searchResult.candidates
                        .filterNot { (candidate, _) ->
                            candidate.url == manga.url && source.id == manga.source
                        }
                        .map { (candidate, score) ->
                            SearchResult.Candidate(
                                manga = networkToLocalManga(candidate),
                                source = source.getNameForMangaInfo(preferences),
                                score = score,
                            )
                        }
                    if (candidates.isEmpty()) {
                        SourceSearchOutcome.None
                    } else {
                        SourceSearchOutcome.Doubtful(candidates)
                    }
                }
                SmartSourceSearchEngine.SmartSearchResult.NotFound -> SourceSearchOutcome.None
            }
            // SY <--
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            SourceSearchOutcome.None
        }
    }

    // SY -->

    /**
     * Perceptual hash of [manga]'s cover, loaded small through Coil so
     * source headers and the cover cache apply. Null when there is no
     * cover or it cannot be loaded; migration then relies on titles.
     */
    private val coverHashCache = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private suspend fun coverHashOf(manga: Manga): Long? {
        val thumb = manga.thumbnailUrl ?: return null
        coverHashCache[thumb]?.let { return it }
        return try {
            val request = ImageRequest.Builder(context)
                .data(manga)
                .size(64)
                .build()
            val drawable = context.imageLoader.execute(request).image
                ?.asDrawable(context.resources) ?: return null
            val bitmap = drawable.toBitmap(64, 64)
            val pixels = IntArray(64 * 64)
            bitmap.getPixels(pixels, 0, 64, 0, 0, 64, 64)
            val luminance = IntArray(pixels.size) { index ->
                val pixel = pixels[index]
                val red = pixel shr 16 and 0xff
                val green = pixel shr 8 and 0xff
                val blue = pixel and 0xff
                (red * 299 + green * 587 + blue * 114) / 1000
            }
            CoverSimilarity.averageHash(luminance, 64, 64).also { coverHashCache[thumb] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    // SY <--

    private suspend fun updateMigrationProgress() {
        state.update { state ->
            state.copy(
                finishedCount = items.count { it.searchResult.value != SearchResult.Searching },
                migrationComplete = migrationComplete(),
            )
        }
        if (items.isEmpty()) {
            navigateBack()
        }
    }

    private fun migrationComplete() = items.all { it.searchResult.value != SearchResult.Searching } &&
        items.any { it.searchResult.value is SearchResult.Success }

    fun useMangaForMigration(current: Long, target: Long, onMissingChapters: () -> Unit) {
        val migratingManga = items.find { it.manga.id == current } ?: return
        migratingManga.searchResult.value = SearchResult.Searching
        viewModelScope.launch(Dispatchers.IO) {
            val result = migratingManga.migrationScope.async {
                val manga = getManga.await(target) ?: return@async null
                try {
                    val source = sourceManager.get(manga.source)!!
                    updateMangaFromRemote(
                        source = source,
                        manga = manga,
                        updateChapters = true,
                        // SY -->
                        throttleFunc = throttleManager::throttle,
                        // SY <--
                    ).getOrThrow().manga
                } catch (_: Exception) {
                    null
                }
            }
                .await()

            if (result == null) {
                migratingManga.searchResult.value = SearchResult.NotFound
                withContext(Dispatchers.Main) { onMissingChapters() }
                return@launch
            }

            migratingManga.searchResult.value = result.toSuccessSearchResult()
            updateMigrationProgress()
        }
    }

    fun migrateMangas() {
        migrateMangas(replace = true)
    }

    fun copyMangas() {
        migrateMangas(replace = false)
    }

    private fun migrateMangas(replace: Boolean) {
        // SY -->
        // Double-tap (or Copy then Migrate) must not run two batches over
        // the same items; the progress dialog appears from inside the
        // coroutine, so the guard has to live here, synchronously.
        if (migrateJob?.isActive == true) return
        state.update { it.copy(dialog = Dialog.Progress(0f)) }
        // SY <--
        migrateJob = viewModelScope.launch(Dispatchers.IO) {
            state.update { it.copy(dialog = Dialog.Progress(0f)) }
            val items = items
            // SY -->
            val ready = items.mapNotNull { item ->
                (item.searchResult.value as? SearchResult.Success)?.let { item to it.manga }
            }
            val notFoundCount = items.count { it.searchResult.value == SearchResult.NotFound }
            val doubtfulCount = items.count { it.searchResult.value is SearchResult.Doubtful }
            try {
                val outcomes = runMigrationBatch(
                    items = ready,
                    onProgress = { finished, total ->
                        state.update {
                            it.copy(
                                dialog = Dialog.Progress(
                                    if (total == 0) 1f else finished.toFloat() / total,
                                ),
                            )
                        }
                    },
                ) { (item, target) ->
                    migrateManga(
                        current = item.manga,
                        target = target,
                        replace = replace,
                        throttleFunc = throttleManager::throttle,
                    )
                }
                // Undo is only offered for targets that were not already in
                // the library: reversing those would otherwise remove a
                // pre-existing library entry.
                lastBatchUndo = outcomes
                    .filter { it.success && !it.item.second.favorite }
                    .map { UndoEntry(current = it.item.first.manga, target = it.item.second) }
                state.update {
                    it.copy(
                        dialog = Dialog.Summary(
                            successCount = outcomes.count { outcome -> outcome.success },
                            failedCount = outcomes.count { outcome -> !outcome.success },
                            notFoundCount = notFoundCount,
                            doubtfulCount = doubtfulCount,
                            canUndo = lastBatchUndo.isNotEmpty(),
                        ),
                    )
                }
            } catch (e: CancellationException) {
                state.update { it.copy(dialog = null) }
                throw e
            } finally {
                // SY -->
                // Only clear our own handle; a newer batch may already own it.
                if (migrateJob === currentCoroutineContext()[Job]) migrateJob = null
                // SY <--
            }
            // SY <--
        }
    }

    // SY -->

    /** Reverse the last batch through the same migration path, then leave. */
    fun undoLastBatch() {
        // SY -->
        if (migrateJob?.isActive == true) return
        // SY <--
        val entries = lastBatchUndo
        if (entries.isEmpty()) return
        lastBatchUndo = emptyList()
        migrateJob = viewModelScope.launch(Dispatchers.IO) {
            state.update { it.copy(dialog = Dialog.Progress(0f)) }
            try {
                val outcomes = runMigrationBatch(
                    items = entries,
                    onProgress = { finished, total ->
                        state.update {
                            it.copy(
                                dialog = Dialog.Progress(
                                    if (total == 0) 1f else finished.toFloat() / total,
                                ),
                            )
                        }
                    },
                ) { entry ->
                    migrateManga(
                        current = entry.target,
                        target = entry.current,
                        replace = true,
                        throttleFunc = throttleManager::throttle,
                    )
                }
                if (outcomes.any { !it.success }) {
                    _events.trySend(Event.UndoFailed)
                }
                navigateBack()
            } finally {
                state.update { it.copy(dialog = null) }
                // SY -->
                if (migrateJob === currentCoroutineContext()[Job]) migrateJob = null
                // SY <--
            }
        }
    }

    fun dismissSummary() {
        state.update { it.copy(dialog = null) }
        viewModelScope.launch { navigateBack() }
    }
    // SY <--

    fun cancelMigrate() {
        // SY -->
        // Keep the handle until the batch actually stops, so a new batch
        // cannot start while the cancelled one is still unwinding.
        migrateJob?.cancel()
        // SY <--
    }

    private suspend fun navigateBack() {
        navigateBackChannel.send(Unit)
    }

    fun migrateNow(mangaId: Long, replace: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val manga = items.find { it.manga.id == mangaId } ?: return@launch
            val target = (manga.searchResult.value as? SearchResult.Success)?.manga ?: return@launch
            // SY -->
            val success = migrateManga(current = manga.manga, target = target, replace = replace)
            if (success) {
                removeManga(mangaId)
            } else {
                // Keep the item (and the untouched original) so the user can retry.
                _events.trySend(Event.MigrationFailed)
            }
            // SY <--
        }
    }

    fun removeManga(mangaId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val item = items.find { it.manga.id == mangaId } ?: return@launch
            removeManga(item)
            item.migrationScope.cancel()
            updateMigrationProgress()
        }
    }

    private fun removeManga(item: MigratingManga) {
        state.update { it.copy(items = items.toMutableList().apply { remove(item) }) }
    }

    override fun onCleared() {
        items.forEach {
            it.migrationScope.cancel()
        }
    }

    fun showMigrateDialog(copy: Boolean) {
        state.update { state ->
            state.copy(
                dialog = Dialog.Migrate(
                    copy = copy,
                    totalCount = items.size,
                    // SY -->
                    skippedCount = items.count {
                        it.searchResult.value == SearchResult.NotFound ||
                            it.searchResult.value is SearchResult.Doubtful
                    },
                    // SY <--
                ),
            )
        }
    }

    fun showExitDialog() {
        state.update {
            it.copy(dialog = Dialog.Exit)
        }
    }

    fun dismissDialog() {
        state.update { it.copy(dialog = null) }
    }

    data class ChapterInfo(
        val latestChapter: Double?,
        val chapterCount: Int,
    )

    sealed interface Dialog {
        data class Migrate(val copy: Boolean, val totalCount: Int, val skippedCount: Int) : Dialog
        data class Progress(@FloatRange(0.0, 1.0) val progress: Float) : Dialog
        data object Exit : Dialog

        // SY -->
        data class Summary(
            val successCount: Int,
            val failedCount: Int,
            val notFoundCount: Int,
            val doubtfulCount: Int,
            val canUndo: Boolean,
        ) : Dialog
        // SY <--
    }

    data class State(
        val items: List<MigratingManga> = listOf(),
        val finishedCount: Int = 0,
        val migrationComplete: Boolean = false,
        val dialog: Dialog? = null,
    ) {
        val mangaIds: List<Long> = items.map { it.manga.id }
    }
}
