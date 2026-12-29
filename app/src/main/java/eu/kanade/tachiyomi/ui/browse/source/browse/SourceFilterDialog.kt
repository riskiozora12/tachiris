package eu.kanade.tachiyomi.ui.browse.source.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import mihon.icons.sy.materialsymbols.SYMaterialSymbols
import mihon.icons.sy.materialsymbols.roundedfilled.Save
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.source.model.EXHSavedSearch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.CheckboxItem
import tachiyomi.presentation.core.components.CollapsibleBox
import tachiyomi.presentation.core.components.HeadingItem
import tachiyomi.presentation.core.components.SelectItem
import tachiyomi.presentation.core.components.SortItem
import tachiyomi.presentation.core.components.TextItem
import tachiyomi.presentation.core.components.TriStateItem
import tachiyomi.presentation.core.components.material.Button
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun SourceFilterDialog(
    onDismissRequest: () -> Unit,
    filters: FilterList,
    onReset: () -> Unit,
    onFilter: () -> Unit,
    onUpdate: (FilterList) -> Unit,
    // SY -->
    startExpanded: Boolean,
    savedSearches: List<EXHSavedSearch>,
    onSave: () -> Unit,
    onSavedSearch: (EXHSavedSearch) -> Unit,
    onSavedSearchRename: (EXHSavedSearch) -> Unit,
    onSavedSearchUpdate: (EXHSavedSearch) -> Unit,
    onSavedSearchAddToFeed: (EXHSavedSearch) -> Unit,
    onSavedSearchDelete: (EXHSavedSearch) -> Unit,
    onSavedSearchReorder: (List<Long>) -> Unit,
    openMangaDexRandom: (() -> Unit)?,
    openMangaDexFollows: (() -> Unit)?,
    // SY <--
) {
    // Filter state is mutated in place and onUpdate hands back the same
    // FilterList, so the ViewModel state compares equal and Compose never
    // recomposes: the checkmark would stay stale. Bump a local revision on
    // every edit and read it below so this dialog redraws.
    var filterRevision by remember(filters) { mutableIntStateOf(0) }
    val updateFilters = {
        filterRevision++
        onUpdate(filters)
    }
    // Edits mutate filter state in place; snapshot so dismissing without
    // pressing Filter restores the previously applied filters.
    val snapshot = remember(filters) { snapshotFilterStates(filters) }
    var applied by remember(filters) { mutableStateOf(false) }
    val dismiss = {
        if (!applied) restoreFilterStates(filters, snapshot)
        onDismissRequest()
    }

    AdaptiveSheet(onDismissRequest = dismiss) {
        LazyColumn {
            stickyHeader {
                Row(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.background)
                        .padding(8.dp),
                ) {
                    TextButton(onClick = onReset) {
                        Text(
                            text = stringResource(MR.strings.action_reset),
                            style = LocalTextStyle.current.copy(
                                color = MaterialTheme.colorScheme.primary,
                            ),
                        )
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    // SY -->
                    IconButton(onClick = onSave) {
                        Icon(
                            SYMaterialSymbols.RoundedFilled.Save,
                            contentDescription = stringResource(MR.strings.action_save),
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    // SY <--
                    Button(onClick = {
                        applied = true
                        onFilter()
                        onDismissRequest()
                    }) {
                        Text(stringResource(MR.strings.action_filter))
                    }
                }
                HorizontalDivider()
            }

            // SY -->
            if (openMangaDexRandom != null && openMangaDexFollows != null) {
                item {
                    MangaDexFilterHeader(
                        openMangaDexRandom = openMangaDexRandom,
                        openMangaDexFollows = openMangaDexFollows,
                    )
                }
            }

            item {
                SavedSearchItem(
                    savedSearches = savedSearches,
                    onSavedSearch = onSavedSearch,
                    onRename = onSavedSearchRename,
                    onUpdate = onSavedSearchUpdate,
                    onAddToFeed = onSavedSearchAddToFeed,
                    onDelete = onSavedSearchDelete,
                    onReorder = onSavedSearchReorder,
                )
            }
            // SY <--

            itemsIndexed(filters, key = { i, f -> "$i:${f.javaClass.name}:${f.name}" }) { _, filter ->
                FilterItem(filter, filterRevision, updateFilters /* SY --> */, startExpanded /* SY <-- */)
            }
        }
    }
}

@Composable
private fun FilterItem(
    filter: Filter<*>,
    revision: Int,
    onUpdate: () -> Unit/* SY --> */,
    startExpanded: Boolean /* SY <-- */,
) {
    // Read so a revision bump recomposes this item with the mutated state.
    check(revision >= 0)
    when (filter) {
        // SY -->
        is Filter.AutoComplete -> {
            key(filter) {
                AutoCompleteItem(
                    name = filter.name,
                    state = filter.state.toList(),
                    hint = filter.hint,
                    values = filter.values,
                    skipAutoFillTags = filter.skipAutoFillTags,
                    validPrefixes = filter.validPrefixes,
                ) {
                    filter.state = it
                    onUpdate()
                }
            }
        }
        // SY <--
        is Filter.Header -> {
            HeadingItem(filter.name)
        }
        is Filter.Separator -> {
            HorizontalDivider()
        }
        is Filter.CheckBox -> {
            CheckboxItem(
                label = filter.name,
                checked = filter.state,
            ) {
                filter.state = !filter.state
                onUpdate()
            }
        }
        is Filter.TriState -> {
            TriStateItem(
                label = filter.name,
                state = filter.state.toTriStateFilter(),
            ) {
                filter.state = filter.state.toTriStateFilter().next().toTriStateInt()
                onUpdate()
            }
        }
        is Filter.Text -> {
            key(filter) {
                TextItem(
                    label = filter.name,
                    initialValue = filter.state,
                ) {
                    filter.state = it
                    onUpdate()
                }
            }
        }
        is Filter.Select<*> -> {
            SelectItem(
                label = filter.name,
                options = filter.values,
                selectedIndex = filter.state,
            ) {
                filter.state = it
                onUpdate()
            }
        }
        is Filter.Sort -> {
            CollapsibleBox(
                heading = filter.name,
                // SY -->
                startExpanded = startExpanded,
                // SY <--
            ) {
                Column {
                    filter.values.mapIndexed { index, item ->
                        val sortAscending = filter.state?.ascending
                            ?.takeIf { index == filter.state?.index }
                        SortItem(
                            label = item,
                            sortDescending = if (sortAscending != null) !sortAscending else null,
                            onClick = {
                                // P18-GS07: asc -> desc -> no sort (site default).
                                filter.state = when {
                                    index == filter.state?.index && filter.state?.ascending == false -> null
                                    index == filter.state?.index -> Filter.Sort.Selection(index, ascending = false)
                                    else -> Filter.Sort.Selection(index, ascending = true)
                                }
                                onUpdate()
                            },
                        )
                    }
                }
            }
        }
        is Filter.Group<*> -> {
            CollapsibleBox(
                heading = filter.name,
                // SY -->
                startExpanded = startExpanded,
                // SY <--
            ) {
                Column {
                    filter.state
                        .filterIsInstance<Filter<*>>()
                        .map {
                            FilterItem(
                                filter = it,
                                revision = revision,
                                onUpdate = onUpdate /* SY --> */,
                                startExpanded /* SY <-- */,
                            )
                        }
                }
            }
        }
    }
}

private fun Int.toTriStateFilter(): TriState {
    return when (this) {
        Filter.TriState.STATE_IGNORE -> TriState.DISABLED
        Filter.TriState.STATE_INCLUDE -> TriState.ENABLED_IS
        Filter.TriState.STATE_EXCLUDE -> TriState.ENABLED_NOT
        else -> TriState.DISABLED
    }
}

private fun TriState.toTriStateInt(): Int {
    return when (this) {
        TriState.DISABLED -> Filter.TriState.STATE_IGNORE
        TriState.ENABLED_IS -> Filter.TriState.STATE_INCLUDE
        TriState.ENABLED_NOT -> Filter.TriState.STATE_EXCLUDE
    }
}

private fun snapshotFilterStates(filters: List<Filter<*>>): List<Any?> = filters.map { filter ->
    when (filter) {
        is Filter.Group<*> -> snapshotFilterStates(filter.state.filterIsInstance<Filter<*>>())
        is Filter.AutoComplete -> filter.state.toList()
        is Filter.Sort -> filter.state?.copy()
        else -> filter.state
    }
}

@Suppress("UNCHECKED_CAST")
private fun restoreFilterStates(filters: List<Filter<*>>, snapshot: List<Any?>) {
    filters.zip(snapshot).forEach { (filter, state) ->
        when (filter) {
            is Filter.Group<*> -> restoreFilterStates(
                filter.state.filterIsInstance<Filter<*>>(),
                state as List<Any?>,
            )
            else -> (filter as Filter<Any?>).state = state
        }
    }
}
