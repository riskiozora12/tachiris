package eu.kanade.tachiyomi.ui.recommendations

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import eu.kanade.domain.manga.interactor.SmartSearchMerge
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.manga.components.MangaCover
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import logcat.LogPriority
import logcat.logcat
import mihon.core.navigation.LocalNavigator
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen

/**
 * SY-specific file
 *
 * Library-wide duplicate finder: same normalized title from different
 * sources, merged with the existing merged-entry machinery.
 */
data class DuplicateGroup(
    val key: String,
    val entries: List<LibraryManga>,
)

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class DuplicateMergeViewModel(
    private val getLibraryManga: GetLibraryManga,
    private val smartSearchMerge: SmartSearchMerge,
    private val updateManga: UpdateManga,
) : ViewModel() {

    private val _state = MutableStateFlow<List<DuplicateGroup>?>(null)
    val state: StateFlow<List<DuplicateGroup>?> = _state.asStateFlow()

    private val _merging = MutableStateFlow(false)
    val merging: StateFlow<Boolean> = _merging.asStateFlow()

    init {
        refresh()
    }

    private fun refresh() {
        viewModelScope.launch(Dispatchers.Default) {
            _state.value = findDuplicates(getLibraryManga.await())
        }
    }

    fun mergeGroup(group: DuplicateGroup) {
        viewModelScope.launch(Dispatchers.IO) {
            _merging.value = true
            try {
                merge(group)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR) { "Merge failed for ${group.key}: $e" }
            } finally {
                _merging.value = false
                refresh()
            }
        }
    }

    fun mergeAll() {
        val groups = _state.value.orEmpty()
        viewModelScope.launch(Dispatchers.IO) {
            _merging.value = true
            try {
                groups.forEach { group ->
                    try {
                        merge(group)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR) { "Merge failed for ${group.key}: $e" }
                    }
                }
            } finally {
                _merging.value = false
                refresh()
            }
        }
    }

    private suspend fun merge(group: DuplicateGroup) {
        // Prefer an existing merged entry as the target, else the entry
        // with the most read chapters keeps its metadata/categories.
        val target = group.entries.firstOrNull { it.manga.source == MERGED_SOURCE_ID }
            ?: group.entries.maxByOrNull { it.readCount }
            ?: return
        var targetId = target.manga.id
        group.entries
            .filter { it.manga.id != targetId }
            .forEach { entry ->
                targetId = smartSearchMerge.smartSearchMerge(entry.manga, targetId).id
            }
        // Constituents must leave the library, else the same group
        // reappears and Merge All looks like it did nothing.
        updateManga.awaitAll(
            group.entries
                .filter { it.manga.source != MERGED_SOURCE_ID }
                .map { MangaUpdate(it.manga.id) { favoriteAt = null } },
        )
    }

    companion object {
        fun normalizeTitle(title: String): String = title
            .lowercase()
            .replace(Regex("\\([^)]*\\)$"), "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

        fun findDuplicates(library: List<LibraryManga>): List<DuplicateGroup> {
            return library
                .groupBy { normalizeTitle(it.manga.title) }
                .filter { (key, entries) ->
                    key.isNotEmpty() &&
                        entries.size > 1 &&
                        entries.map { it.manga.source }.distinct().size > 1
                }
                .map { (key, entries) ->
                    DuplicateGroup(
                        key,
                        entries.sortedByDescending { it.readCount },
                    )
                }
                .sortedBy { it.entries.first().manga.title.lowercase() }
        }
    }
}

@Composable
fun DuplicateMergeScreen() {
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<DuplicateMergeViewModel>()
    val groups by viewModel.state.collectAsState()
    val merging by viewModel.merging.collectAsState()
    var confirmAll by remember { mutableStateOf(false) }

    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(SYMR.strings.duplicate_merge),
                navigateUp = { navigator.pop() },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        val items = groups
        when {
            items == null -> LoadingScreen(Modifier.padding(contentPadding))
            items.isEmpty() -> EmptyScreen(
                stringRes = SYMR.strings.duplicate_merge_empty,
                modifier = Modifier.padding(contentPadding),
            )
            else -> LazyColumn(
                contentPadding = contentPadding,
                modifier = Modifier.fillMaxSize(),
            ) {
                item {
                    Button(
                        onClick = { confirmAll = true },
                        enabled = !merging,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    ) {
                        Text(text = stringResource(SYMR.strings.duplicate_merge_all, items.size))
                    }
                }
                items(items, key = { it.key }) { group ->
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = group.entries.first().manga.title,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { viewModel.mergeGroup(group) },
                                enabled = !merging,
                            ) {
                                Text(text = stringResource(SYMR.strings.duplicate_merge_action))
                            }
                        }
                        Text(
                            text = stringResource(
                                SYMR.strings.duplicate_merge_group,
                                group.entries.size,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(modifier = Modifier.padding(top = 4.dp)) {
                            group.entries.take(6).forEach { entry ->
                                MangaCover.Book(
                                    data = entry.manga,
                                    modifier = Modifier
                                        .width(44.dp)
                                        .padding(end = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmAll) {
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            title = { Text(text = stringResource(SYMR.strings.duplicate_merge)) },
            text = {
                Text(
                    text = stringResource(
                        SYMR.strings.duplicate_merge_confirm,
                        groups?.size ?: 0,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmAll = false
                        viewModel.mergeAll()
                    },
                ) {
                    Text(text = stringResource(SYMR.strings.duplicate_merge_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmAll = false }) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
        )
    }
}
