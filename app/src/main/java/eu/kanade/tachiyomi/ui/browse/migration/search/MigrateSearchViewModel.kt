package eu.kanade.tachiyomi.ui.browse.migration.search

import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchViewModel
import kotlinx.coroutines.launch
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.source.service.SourceManager

@AssistedInject
class MigrateSearchViewModel(
    @Assisted val mangaId: Long,
    private val sourcePreferences: SourcePreferences,
    extensionManager: ExtensionManager,
    networkToLocalManga: NetworkToLocalManga,
    getManga: GetManga,
    preferences: SourcePreferences,
    private val sourceManager: SourceManager,
    // SY -->
    sourceCategoryRepository: SourceCategoryRepository,
    basePreferences: BasePreferences,
    // SY <--
) : SearchViewModel(
    sourcePreferences = sourcePreferences,
    sourceManager = sourceManager,
    extensionManager = extensionManager,
    networkToLocalManga = networkToLocalManga,
    getManga = getManga,
    preferences = preferences,
    // SY -->
    sourceCategoryRepository = sourceCategoryRepository,
    basePreferences = basePreferences,
    // SY <--
) {
    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(mangaId: Long): MigrateSearchViewModel
    }

    private val migrationSources get() = sourcePreferences.migrationSources.get()

    override val sortComparator = { map: Map<Source, SearchItemResult> ->
        val index = migrationSources.withIndex().associate { it.value to it.index }
        compareBy<Source>(
            { (map[it] as? SearchItemResult.Success)?.isEmpty ?: true },
            { index[it.id] ?: Int.MAX_VALUE },
        )
    }

    init {
        viewModelScope.launch {
            val manga = getManga.await(mangaId)!!
            updateState {
                it.copy(
                    from = manga,
                    searchQuery = manga.title,
                )
            }
            search()
        }
    }

    override suspend fun getEnabledSources(): List<Source> {
        // Revalidate against hidden/disabled/language state at search time (P21-GS-06):
        // a source hidden since it was picked (e.g. EH/EXH turned off) is not searched.
        val visible = sourceManager.getVisibleSources().associateBy { it.id }
        val enabled = super.getEnabledSources().mapTo(mutableSetOf()) { it.id }
        return migrationSources.mapNotNull { visible[it] }.filter { it.id in enabled }
    }
}
