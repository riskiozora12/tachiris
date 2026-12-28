package eu.kanade.tachiyomi.ui.recommendations

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.manga.components.MangaCover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import kotlin.math.sqrt

/**
 * SY-specific file
 *
 * Recommendations computed on-device from the user's own library: genres
 * and authors of what they already read score the titles they have not
 * finished yet. No network, no tracking service.
 */
data class LocalRecommendation(
    val libraryManga: LibraryManga,
    val score: Double,
    val reasonGenres: List<String>,
    val reasonAuthor: String?,
)

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class LocalRecommendationsViewModel(
    private val getLibraryManga: GetLibraryManga,
) : ViewModel() {

    private val _state = MutableStateFlow<List<LocalRecommendation>?>(null)
    val state: StateFlow<List<LocalRecommendation>?> = _state.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.Default) {
            _state.value = recommend(getLibraryManga.await())
        }
    }

    companion object {
        fun recommend(library: List<LibraryManga>): List<LocalRecommendation> {
            val genreWeights = mutableMapOf<String, Double>()
            val authorWeights = mutableMapOf<String, Double>()
            library.filter { it.readCount > 0 || it.bookmarkCount > 0 }.forEach { item ->
                val weight = sqrt(item.readCount.toDouble()) + item.bookmarkCount * 2.0
                item.manga.genre.orEmpty().forEach { genre ->
                    genreWeights[genre] = (genreWeights[genre] ?: 0.0) + weight
                }
                listOfNotNull(item.manga.author, item.manga.artist)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .forEach { author ->
                        authorWeights[author] = (authorWeights[author] ?: 0.0) + weight * 3.0
                    }
            }
            if (genreWeights.isEmpty() && authorWeights.isEmpty()) return emptyList()

            return library
                .filter { item ->
                    item.unreadCount > 0 &&
                        (item.totalChapters == 0L || item.readCount * 2 < item.totalChapters)
                }
                .map { item ->
                    val genres = item.manga.genre.orEmpty()
                        .filter { (genreWeights[it] ?: 0.0) > 0.0 }
                        .sortedByDescending { genreWeights[it] }
                    val author = listOfNotNull(item.manga.author, item.manga.artist)
                        .map { it.trim() }
                        .firstOrNull { (authorWeights[it] ?: 0.0) > 0.0 }
                    val score = genres.sumOf { genreWeights[it] ?: 0.0 } +
                        (author?.let { authorWeights[it] } ?: 0.0)
                    LocalRecommendation(item, score, genres.take(3), author)
                }
                .filter { it.score > 0.0 }
                .sortedWith(
                    compareByDescending<LocalRecommendation> { it.score }
                        .thenBy { it.libraryManga.manga.title.lowercase() },
                )
                .take(50)
        }
    }
}

@Composable
fun LocalRecommendationsScreen() {
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<LocalRecommendationsViewModel>()
    val recommendations by viewModel.state.collectAsState()

    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(SYMR.strings.local_recommendations),
                navigateUp = { navigator.pop() },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        val items = recommendations
        when {
            items == null -> LoadingScreen(Modifier.padding(contentPadding))
            items.isEmpty() -> EmptyScreen(
                stringRes = SYMR.strings.local_recommendations_empty,
                modifier = Modifier.padding(contentPadding),
            )
            else -> LazyColumn(
                contentPadding = contentPadding,
                modifier = Modifier.fillMaxSize(),
            ) {
                items(items, key = { it.libraryManga.id }) { recommendation ->
                    val manga = recommendation.libraryManga.manga
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { navigator.push(MangaRoute(manga.id)) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        MangaCover.Book(
                            data = manga,
                            modifier = Modifier.width(56.dp),
                        )
                        Column(
                            modifier = Modifier.padding(start = 12.dp),
                        ) {
                            Text(
                                text = manga.title,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            val reason = when {
                                recommendation.reasonAuthor != null -> stringResource(
                                    SYMR.strings.local_recommendations_reason_author,
                                    recommendation.reasonAuthor,
                                )
                                recommendation.reasonGenres.isNotEmpty() -> stringResource(
                                    SYMR.strings.local_recommendations_reason_genre,
                                    recommendation.reasonGenres.joinToString(", "),
                                )
                                else -> ""
                            }
                            if (reason.isNotEmpty()) {
                                Text(
                                    text = reason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = manga.genre.orEmpty().joinToString(", "),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
