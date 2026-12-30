package eu.kanade.tachiyomi.ui.deeplink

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
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.ResolvableSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import logcat.logcat
import mihon.domain.manga.model.toDomainManga
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.chapter.interactor.GetChapterByUrlAndMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.legacyLang
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal

@AssistedInject
class DeepLinkViewModel(
    @Assisted query: String,
    private val sourceManager: SourceManager,
    private val networkToLocalManga: NetworkToLocalManga,
    private val getChapterByUrlAndMangaId: GetChapterByUrlAndMangaId,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    private val sourcePreferences: SourcePreferences,
) : ViewModel() {

    val state: StateFlow<DeepLinkViewModel.State>
        field = MutableStateFlow<DeepLinkViewModel.State>(State.Loading)

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(query: String): DeepLinkViewModel
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            // P19-301: only sources the user has enabled (visible + language
            // + not disabled, same rule as global search), in a deterministic
            // pinned-then-name order instead of hash-map order.
            val enabledLanguages = sourcePreferences.enabledLanguages.get()
            val disabledSources = sourcePreferences.disabledSources.get()
            val pinnedSources = sourcePreferences.pinnedSources.get()
            val source = sourceManager.getVisibleSources()
                .filter {
                    (it.legacyLang in enabledLanguages || it.isLocal()) &&
                        "${it.id}" !in disabledSources
                }
                .sortedWith(
                    compareBy(
                        { "${it.id}" !in pinnedSources },
                        { "${it.name.lowercase()} (${it.legacyLang})" },
                    ),
                )
                .firstOrNull {
                    it is ResolvableSource &&
                        runCatching { it.isResolvable(query) }.getOrDefault(false)
                }
            val resource = (source as? ResolvableSource)?.let {
                try {
                    it.resolve(query)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR) { "Deep link resolve failed: $e" }
                    null
                }
            }
            if (source == null || resource !is ResolvableSource.Resource.Manga) {
                state.update { State.NoResults }
                return@launch
            }

            val manga = networkToLocalManga(resource.manga.toDomainManga(source.id))
            val chapter = resource.chapter?.let { getChapterFromSChapter(it, manga, source) }
            state.update { State.Result(manga, chapter?.id) }
        }
    }

    private suspend fun getChapterFromSChapter(sChapter: SChapter, manga: Manga, source: Source): Chapter? {
        val localChapter = getChapterByUrlAndMangaId.await(sChapter.url, manga.id)

        if (localChapter != null) return localChapter
        val _ = updateMangaFromRemote(manga, updateChapters = true).getOrElse {
            if (it is CancellationException) throw it
            return null
        }
        return getChapterByUrlAndMangaId.await(sChapter.url, manga.id)
    }

    sealed interface State {
        @Immutable
        data object Loading : State

        @Immutable
        data object NoResults : State

        @Immutable
        data class Result(val manga: Manga, val chapterId: Long? = null) : State
    }
}
