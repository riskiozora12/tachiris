package eu.kanade.presentation.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.browse.components.GlobalSearchCardRow
import eu.kanade.presentation.browse.components.GlobalSearchErrorResultItem
import eu.kanade.presentation.browse.components.GlobalSearchLoadingResultItem
import eu.kanade.presentation.browse.components.GlobalSearchResultItem
import eu.kanade.presentation.browse.components.GlobalSearchToolbar
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchEmpty
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchViewModel
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SourceFilter
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.globalSearchEmptyState
import eu.kanade.tachiyomi.util.system.LocaleHelper
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.legacyLang
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun GlobalSearchScreen(
    state: SearchViewModel.State,
    navigateUp: () -> Unit,
    onChangeSearchQuery: (String?) -> Unit,
    onSearch: (String) -> Unit,
    onChangeSearchFilter: (SourceFilter) -> Unit,
    onToggleResults: () -> Unit,
    getManga: @Composable (Manga) -> State<Manga>,
    onClickSource: (Source) -> Unit,
    onClickItem: (Manga) -> Unit,
    onLongClickItem: (Manga) -> Unit,
    // SY -->
    onCategoryFilterChange: (Long?) -> Unit = {},
    onSearchRecent: (String) -> Unit = {},
    onClearRecentSearches: () -> Unit = {},
    onClearExtensionFilter: () -> Unit = {},
    onStopSearch: () -> Unit = {},
    // SY <--
) {
    Scaffold(
        topBar = { scrollBehavior ->
            GlobalSearchToolbar(
                searchQuery = state.searchQuery,
                progress = state.progress,
                total = state.total,
                navigateUp = navigateUp,
                onChangeSearchQuery = onChangeSearchQuery,
                onSearch = onSearch,
                hideSourceFilter = false,
                sourceFilter = state.sourceFilter,
                onChangeSearchFilter = onChangeSearchFilter,
                onlyShowHasResults = state.onlyShowHasResults,
                onToggleResults = onToggleResults,
                scrollBehavior = scrollBehavior,
                // SY -->
                categoryFilter = state.categoryFilter,
                onCategoryFilterChange = onCategoryFilterChange,
                categories = state.categories,
                extensionFilterName = state.extensionFilterName ?: state.extensionFilter,
                onClearExtensionFilter = onClearExtensionFilter,
                // SY <--
            )
        },
    ) { paddingValues ->
        // SY -->
        val emptyState = globalSearchEmptyState(
            hasSearched = state.hasSearched,
            isSearching = state.isSearching,
            itemCount = state.items.size,
            filteredItemCount = state.filteredItems.size,
            progress = state.progress,
            total = state.total,
            sourceFilter = state.sourceFilter,
            hasNarrowingFilter = state.extensionFilter != null || state.categoryFilter != null,
        )
        if (emptyState != GlobalSearchEmpty.None) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(paddingValues)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(
                        when (emptyState) {
                            GlobalSearchEmpty.NoPinnedSources -> SYMR.strings.global_search_no_pinned_sources
                            GlobalSearchEmpty.NoMatchingSources -> SYMR.strings.global_search_no_matching_sources
                            else -> MR.strings.no_results_found
                        },
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (emptyState == GlobalSearchEmpty.NoPinnedSources) {
                    TextButton(onClick = { onChangeSearchFilter(SourceFilter.All) }) {
                        Text(text = stringResource(MR.strings.all))
                    }
                }
                if (state.extensionFilter != null) {
                    TextButton(onClick = onClearExtensionFilter) {
                        Text(
                            text = stringResource(MR.strings.action_remove) +
                                " " + (state.extensionFilterName ?: state.extensionFilter.orEmpty()),
                        )
                    }
                }
                if (state.categoryFilter != null) {
                    TextButton(onClick = { onCategoryFilterChange(null) }) {
                        Text(text = stringResource(SYMR.strings.source_categories) + ": " + stringResource(MR.strings.all))
                    }
                }
            }
        } else if (state.items.isEmpty() && state.recentSearches.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(paddingValues)
                    .padding(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(SYMR.strings.recent_searches),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onClearRecentSearches) {
                        Text(text = stringResource(SYMR.strings.recent_searches_clear))
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.recentSearches.forEach { query ->
                        AssistChip(
                            onClick = { onSearchRecent(query) },
                            label = { Text(text = query) },
                        )
                    }
                }
            }
        } else {
            // SY <--
            // P18-GS03: new search/filter starts at the top.
            androidx.compose.runtime.key(state.searchQuery, state.sourceFilter, state.categoryFilter) {
                GlobalSearchContent(
                    items = state.filteredItems,
                    contentPadding = paddingValues,
                    getManga = getManga,
                    onClickSource = onClickSource,
                    onClickItem = onClickItem,
                    onLongClickItem = onLongClickItem,
                )
            }
            // SY -->
        }
        // SY <--
    }
}

@Composable
internal fun GlobalSearchContent(
    items: Map<Source, SearchItemResult>,
    contentPadding: PaddingValues,
    getManga: @Composable (Manga) -> State<Manga>,
    onClickSource: (Source) -> Unit,
    onClickItem: (Manga) -> Unit,
    onLongClickItem: (Manga) -> Unit,
    fromSourceId: Long? = null,
) {
    LazyColumn(
        contentPadding = contentPadding,
    ) {
        items.forEach { (source, result) ->
            item(key = source.id) {
                GlobalSearchResultItem(
                    title = fromSourceId?.let {
                        "▶ ${source.name}".takeIf { source.id == fromSourceId }
                    } ?: source.name,
                    subtitle = LocaleHelper.getLocalizedDisplayName(source.legacyLang) +
                        if ((result as? SearchItemResult.Success)?.hasNextPage == true) " \u00b7 +" else "",
                    onClick = { onClickSource(source) },
                    modifier = Modifier.animateItem(),
                ) {
                    when (result) {
                        SearchItemResult.Loading -> {
                            GlobalSearchLoadingResultItem()
                        }
                        is SearchItemResult.Success -> {
                            GlobalSearchCardRow(
                                titles = result.result,
                                getManga = getManga,
                                onClick = onClickItem,
                                onLongClick = onLongClickItem,
                            )
                        }
                        is SearchItemResult.Error -> {
                            GlobalSearchErrorResultItem(message = with(LocalContext.current) { result.throwable.formattedMessage })
                        }
                    }
                }
            }
        }
    }
}
