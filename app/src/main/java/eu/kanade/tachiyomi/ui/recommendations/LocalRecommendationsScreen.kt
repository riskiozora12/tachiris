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
            fun genresOf(item: LibraryManga) = item.manga.genre.orEmpty()
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .distinct()
            fun authorsOf(item: LibraryManga) = listOfNotNull(item.manga.author, item.manga.artist)
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .distinct()

            // Cap both signals at the chapter count: bookmark spam (or a
            // stale read count) must not dominate genuine reading.
            fun weightOf(item: LibraryManga): Double {
                val cap = item.totalChapters.coerceAtLeast(1)
                return sqrt(item.readCount.coerceAtMost(cap).toDouble()) +
                    sqrt(item.bookmarkCount.coerceAtMost(cap).toDouble()) * 2.0
            }

            val training = library.filter { it.readCount > 0 || it.bookmarkCount > 0 }
            val genreWeights = mutableMapOf<String, Double>()
            val authorWeights = mutableMapOf<String, Double>()
            val genreDocFreq = mutableMapOf<String, Int>()
            training.forEach { item ->
                val weight = weightOf(item)
                genresOf(item).forEach { genre ->
                    genreWeights[genre] = (genreWeights[genre] ?: 0.0) + weight
                    genreDocFreq[genre] = (genreDocFreq[genre] ?: 0) + 1
                }
                authorsOf(item).forEach { author ->
                    authorWeights[author] = (authorWeights[author] ?: 0.0) + weight * 3.0
                }
            }
            if (genreWeights.isEmpty() && authorWeights.isEmpty()) return emptyList()
            fun idf(genre: String) =
                kotlin.math.ln(1.0 + training.size.toDouble() / (genreDocFreq[genre] ?: 1))

            return library
                .filter { item -> item.unreadCount > 0 && item.readCount * 2 < item.totalChapters }
                .map { item ->
                    // Leave-one-out: a title must not recommend itself from
                    // its own read/bookmark signal alone.
                    val ownWeight = if (training.any { it === item }) weightOf(item) else 0.0
                    val scoredGenres = genresOf(item)
                        .map { genre -> genre to ((genreWeights[genre] ?: 0.0) - ownWeight) * idf(genre) }
                        .filter { it.second > 0.0 }
                        .sortedByDescending { it.second }
                    val author = authorsOf(item)
                        .map { it to ((authorWeights[it] ?: 0.0) - ownWeight * 3.0) }
                        .filter { it.second > 0.0 }
                        .maxByOrNull { it.second }
                    val genreScore = if (scoredGenres.isEmpty()) {
                        0.0
                    } else {
                        scoredGenres.sumOf { it.second } / sqrt(scoredGenres.size.toDouble())
                    }
                    LocalRecommendation(
                        item,
                        genreScore + (author?.second ?: 0.0),
                        scoredGenres.take(3).map { it.first },
                        author?.let { scored ->
                            listOfNotNull(item.manga.author, item.manga.artist)
                                .map { it.trim() }
                                .firstOrNull { it.lowercase() == scored.first }
                        },
                    )
                }
                .filter { it.score > 0.0 }
                .sortedWith(
                    compareByDescending<LocalRecommendation> { it.score }
                        .thenBy { it.libraryManga.manga.title.lowercase() },
                )
                .distinctBy {
                    it.libraryManga.manga.title.trim().lowercase() + "|" +
                        (it.libraryManga.manga.author?.trim()?.lowercase() ?: "")
                }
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
