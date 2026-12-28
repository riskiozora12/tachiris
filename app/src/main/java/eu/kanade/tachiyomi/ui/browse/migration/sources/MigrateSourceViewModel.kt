package eu.kanade.tachiyomi.ui.browse.migration.sources

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.source.interactor.GetSourcesWithFavoriteCount
import eu.kanade.domain.source.interactor.SetMigrateSorting
import eu.kanade.domain.source.service.SourcePreferences
// SY -->
import eu.kanade.tachiyomi.source.online.HttpSource
// SY <--
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
// SY -->
import kotlinx.coroutines.flow.flow
// SY <--
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import logcat.LogPriority
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.system.logcat
// SY -->
import tachiyomi.domain.manga.interactor.GetReadMangaNotInLibraryView
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
// SY <--
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class MigrateSourceViewModel(
    private val preferences: SourcePreferences,
    private val getSourcesWithFavoriteCount: GetSourcesWithFavoriteCount,
    // SY -->
    private val getReadMangaNotInLibraryView: GetReadMangaNotInLibraryView,
    private val sourceManager: SourceManager,
    // SY <--
) : ViewModel() {

    private val _channel = Channel<Event>(Int.MAX_VALUE)
    val channel = _channel.receiveAsFlow()

    // SY -->
    // Read-but-not-in-library counts per source, so a source whose entries
    // only exist in history still shows up for bulk migration.
    private val historyCounts = flow {
        val counts = try {
            getReadMangaNotInLibraryView.await()
                .groupingBy { it.manga.source }
                .eachCount()
                .mapValues { it.value.toLong() }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            emptyMap()
        }
        emit(counts)
    }
    // SY <--

    val state: StateFlow<State> = combine(
        getSourcesWithFavoriteCount.subscribe()
            .catch {
                logcat(LogPriority.ERROR, it)
                _channel.send(Event.FailedFetchingSourcesWithCount)
            },
        preferences.migrationSortingMode.changes(),
        preferences.migrationSortingDirection.changes(),
        // SY -->
        historyCounts,
        // SY <--
    ) { sources, sortingMode, sortingDirection, historyCounts ->
        State(
            isLoading = false,
            // SY -->
            items = mergeHistoryCounts(sources, historyCounts, sortingMode, sortingDirection),
            // SY <--
            sortingMode = sortingMode,
            sortingDirection = sortingDirection,
        )
    }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), State())

    // SY -->
    private fun mergeHistoryCounts(
        sources: List<Pair<Source, Long>>,
        historyCounts: Map<Long, Long>,
        sortingMode: SetMigrateSorting.Mode,
        sortingDirection: SetMigrateSorting.Direction,
    ): List<Pair<Source, Long>> {
        if (historyCounts.isEmpty()) return sources
        val merged = sources.map { (source, count) ->
            source to count + (historyCounts[source.id] ?: 0L)
        }.toMutableList()
        val knownIds = sources.map { it.first.id }.toSet()
        for ((sourceId, count) in historyCounts) {
            if (sourceId in knownIds) continue
            val source = sourceManager.getOrStub(sourceId)
            merged += Source(
                id = sourceId,
                lang = (source as? HttpSource)?.lang ?: "",
                name = source.name,
                supportsLatest = source.supportsLatest,
                isStub = source is StubSource,
            ) to count
        }
        val comparator = when (sortingMode) {
            SetMigrateSorting.Mode.ALPHABETICAL ->
                compareBy<Pair<Source, Long>> { it.first.name.lowercase() }
            SetMigrateSorting.Mode.TOTAL ->
                compareBy<Pair<Source, Long>> { it.second }
        }
        return merged.sortedWith(
            if (sortingDirection == SetMigrateSorting.Direction.DESCENDING) {
                comparator.reversed()
            } else {
                comparator
            },
        )
    }
    // SY <--

    fun toggleSortingMode() {
        preferences.migrationSortingMode.getAndSet { mode ->
            when (mode) {
                SetMigrateSorting.Mode.ALPHABETICAL -> SetMigrateSorting.Mode.TOTAL
                SetMigrateSorting.Mode.TOTAL -> SetMigrateSorting.Mode.ALPHABETICAL
            }
        }
    }

    fun toggleSortingDirection() {
        preferences.migrationSortingDirection.getAndSet { direction ->
            when (direction) {
                SetMigrateSorting.Direction.ASCENDING -> SetMigrateSorting.Direction.DESCENDING
                SetMigrateSorting.Direction.DESCENDING -> SetMigrateSorting.Direction.ASCENDING
            }
        }
    }

    @Immutable
    data class State(
        val isLoading: Boolean = true,
        val items: List<Pair<Source, Long>> = listOf(),
        val sortingMode: SetMigrateSorting.Mode = SetMigrateSorting.Mode.ALPHABETICAL,
        val sortingDirection: SetMigrateSorting.Direction = SetMigrateSorting.Direction.ASCENDING,
    ) {
        val isEmpty = items.isEmpty()
    }

    sealed interface Event {
        data object FailedFetchingSourcesWithCount : Event
    }
}
