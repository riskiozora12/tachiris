package eu.kanade.presentation.browse

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.browse.components.BaseSourceItem
import eu.kanade.presentation.browse.components.ExtensionPill
import eu.kanade.presentation.browse.components.label
import eu.kanade.tachiyomi.ui.browse.source.SourcesViewModel
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.Listing
import eu.kanade.tachiyomi.util.system.LocaleHelper
import mihon.domain.extension.model.ContentWarning
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Add
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.Folder
import mihon.icons.materialsymbols.rounded.Keep
import mihon.icons.materialsymbols.rounded.MoreVert
import mihon.icons.materialsymbols.rounded.SelectAll
import mihon.icons.materialsymbols.roundedfilled.Keep
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.model.SourceCategory
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.components.fastScrollLabel
import tachiyomi.presentation.core.components.fastScrollSectionsFor
import tachiyomi.presentation.core.components.material.SECONDARY_ALPHA
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.theme.header
import tachiyomi.presentation.core.util.plus
import tachiyomi.source.local.isLocal

@Composable
fun SourcesScreen(
    state: SourcesViewModel.State,
    contentPadding: PaddingValues,
    onClickItem: (Source, Listing) -> Unit,
    onClickPin: (Source) -> Unit,
    onLongClickItem: (Source) -> Unit,
    // SY -->
    onLongClickCategoryHeader: (Long) -> Unit = {},
    onSetPinned: (List<Source>, Boolean) -> Unit = { _, _ -> },
    onHideSources: (List<Source>) -> Unit = {},
    onSetSourcesCategories: (List<Source>, Set<Long>) -> Unit = { _, _ -> },
    onUninstallSources: (List<Source>) -> Unit = {},
    uninstallQueue: SourcesViewModel.UninstallQueue? = null,
    onSkipUninstall: () -> Unit = {},
    onStopUninstallQueue: () -> Unit = {},
    // SY <--
) {
    // SY -->
    // Long-press enters selection mode, same as the Extensions tab. The old
    // single-source options dialog stays reachable from the selection bar
    // when exactly one source is selected.
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var showHideDialog by remember { mutableStateOf(false) }
    var showCategoriesDialog by remember { mutableStateOf(false) }
    var showUninstallDialog by remember { mutableStateOf(false) }
    val selectionMode = selectedIds.isNotEmpty()
    val allSources = remember(state.items) {
        state.items.filterIsInstance<SourceUiModel.Item>().map { it.source }.distinctBy { it.id }
    }
    val selectedSources = allSources.filter { it.id in selectedIds }
    LaunchedEffect(allSources) {
        val visibleIds = allSources.mapTo(mutableSetOf()) { it.id }
        if (!visibleIds.containsAll(selectedIds)) {
            selectedIds = selectedIds intersect visibleIds
        }
    }
    val toggleSelection = { id: Long ->
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }
    BackHandler(enabled = selectionMode) { selectedIds = emptySet() }
    // SY <--
    when {
        state.isLoading -> LoadingScreen(Modifier.padding(contentPadding))
        state.isEmpty -> EmptyScreen(
            // SY -->
            if (state.searchQuery.isNullOrBlank()) {
                MR.strings.source_empty_screen
            } else {
                MR.strings.no_results_found
            },
            // SY <--
            modifier = Modifier.padding(contentPadding),
        )
        else -> {
            Box(Modifier.fillMaxSize()) {
                // SY -->
                // Letter rail on the right, same as the library, once there
                // are enough sources for it to help
                val sourceTitles = remember(state.items) {
                    state.items.map { model ->
                        (model as? SourceUiModel.Item)?.source?.visualName
                    }
                }
                val sourceSections = remember(sourceTitles) { fastScrollSectionsFor(sourceTitles) }
                // SY <--
                FastScrollLazyColumn(
                    // SY -->
                    sections = sourceSections,
                    sectionLabelAt = { index ->
                        sourceTitles.getOrNull(index)?.let { fastScrollLabel(it) }
                    },
                    // SY <--
                    contentPadding = contentPadding + topSmallPaddingValues +
                        // SY -->
                        if (selectionMode) PaddingValues(bottom = 132.dp) else PaddingValues(0.dp),
                    // SY <--
                ) {
                    items(
                        items = state.items,
                        contentType = {
                            when (it) {
                                is SourceUiModel.Header -> "header"
                                is SourceUiModel.Item -> "item"
                            }
                        },
                        key = {
                            // SY -->
                            when (it) {
                                is SourceUiModel.Header -> it.key
                                is SourceUiModel.Item ->
                                    if (it.categoryId != null) {
                                        "source-${it.categoryId}-${it.source.key()}"
                                    } else {
                                        "source-${it.source.key()}"
                                    }
                            }
                            // SY <--
                        },
                    ) { model ->
                        when (model) {
                            is SourceUiModel.Header -> {
                                SourceHeader(
                                    // SY --> no animateItem: placement animation on
                                    // every row is scroll jank on low-end phones
                                    modifier = Modifier,
                                    language = model.language,
                                    // SY -->
                                    isCategory = model.isCategory,
                                    count = model.count,
                                    onLongClick = model.categoryId?.let { id -> { onLongClickCategoryHeader(id) } },
                                    // SY <--
                                )
                            }
                            is SourceUiModel.Item -> SourceItem(
                                modifier = Modifier,
                                source = model.source,
                                // SY -->
                                showLatest = state.showLatest,
                                showPin = state.showPin,
                                contentWarning = state.contentWarnings[model.source.id],
                                selected = model.source.id in selectedIds,
                                selectionMode = selectionMode,
                                // SY <--
                                onClickItem = { source, listing ->
                                    // SY -->
                                    if (selectionMode) {
                                        toggleSelection(source.id)
                                    } else {
                                        // SY <--
                                        onClickItem(source, listing)
                                        // SY -->
                                    }
                                    // SY <--
                                },
                                // SY -->
                                onLongClickItem = { toggleSelection(it.id) },
                                // SY <--
                                onClickPin = onClickPin,
                            )
                        }
                    }
                }
                // SY -->
                if (selectionMode) {
                    val allPinned = selectedSources.isNotEmpty() &&
                        selectedSources.all { Pin.Pinned in it.pin }
                    SourceSelectionBar(
                        selectedCount = selectedSources.size,
                        allPinned = allPinned,
                        showOptions = selectedSources.size == 1,
                        onSelectAll = { selectedIds = allSources.mapTo(mutableSetOf()) { it.id } },
                        onClearSelection = { selectedIds = emptySet() },
                        onTogglePin = {
                            onSetPinned(selectedSources, !allPinned)
                            selectedIds = emptySet()
                        },
                        onHide = { showHideDialog = true },
                        onUninstall = { showUninstallDialog = true },
                        onCategories = { showCategoriesDialog = true },
                        onOptions = {
                            selectedSources.singleOrNull()?.let(onLongClickItem)
                            selectedIds = emptySet()
                        },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = MaterialTheme.padding.medium)
                            .padding(
                                bottom = contentPadding.calculateBottomPadding() +
                                    MaterialTheme.padding.small,
                            ),
                    )
                }
                // SY <--
            }
        }
    }
    // SY -->
    if (showHideDialog) {
        AlertDialog(
            title = { Text(text = stringResource(SYMR.strings.source_hide_selected)) },
            text = {
                Text(
                    text = stringResource(
                        SYMR.strings.source_hide_selected_confirmation,
                        selectedSources.size,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onHideSources(selectedSources)
                        showHideDialog = false
                        selectedIds = emptySet()
                    },
                ) {
                    Text(text = stringResource(SYMR.strings.source_hide_selected))
                }
            },
            dismissButton = {
                TextButton(onClick = { showHideDialog = false }) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
            onDismissRequest = { showHideDialog = false },
        )
    }
    if (showUninstallDialog) {
        AlertDialog(
            title = { Text(text = stringResource(MR.strings.ext_uninstall)) },
            text = {
                Text(
                    text = stringResource(
                        SYMR.strings.source_uninstall_selected_confirmation,
                        selectedSources.size,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUninstallSources(selectedSources)
                        showUninstallDialog = false
                        selectedIds = emptySet()
                    },
                ) {
                    Text(text = stringResource(MR.strings.ext_uninstall))
                }
            },
            dismissButton = {
                TextButton(onClick = { showUninstallDialog = false }) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
            onDismissRequest = { showUninstallDialog = false },
        )
    }
    uninstallQueue?.let { queue ->
        AlertDialog(
            title = {
                Text(
                    text = stringResource(
                        SYMR.strings.ext_uninstall_queue_progress,
                        queue.index,
                        queue.total,
                        queue.currentName,
                    ),
                )
            },
            text = { Text(text = stringResource(SYMR.strings.ext_uninstall_queue_waiting)) },
            confirmButton = {
                TextButton(onClick = onSkipUninstall) {
                    Text(text = stringResource(SYMR.strings.ext_uninstall_queue_skip))
                }
            },
            dismissButton = {
                TextButton(onClick = onStopUninstallQueue) {
                    Text(text = stringResource(SYMR.strings.ext_uninstall_queue_stop))
                }
            },
            onDismissRequest = {},
        )
    }
    if (showCategoriesDialog) {
        BatchSourceCategoriesDialog(
            count = selectedSources.size,
            categories = state.categories,
            onClickCategories = { categoryIds ->
                onSetSourcesCategories(selectedSources, categoryIds)
                showCategoriesDialog = false
                selectedIds = emptySet()
            },
            onDismissRequest = { showCategoriesDialog = false },
        )
    }
    // SY <--
}

// SY -->
@Composable
private fun SourceSelectionBar(
    selectedCount: Int,
    allPinned: Boolean,
    showOptions: Boolean,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onTogglePin: () -> Unit,
    onHide: () -> Unit,
    onUninstall: () -> Unit,
    onCategories: () -> Unit,
    onOptions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
    ) {
        Column(modifier = Modifier.padding(MaterialTheme.padding.small)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClearSelection) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Close,
                        contentDescription = stringResource(MR.strings.action_cancel),
                    )
                }
                Text(
                    text = stringResource(SYMR.strings.ext_selected_count, selectedCount),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                if (showOptions) {
                    IconButton(onClick = onOptions) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.MoreVert,
                            contentDescription = null,
                        )
                    }
                }
                IconButton(onClick = onSelectAll) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.SelectAll,
                        contentDescription = stringResource(MR.strings.action_select_all),
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                TextButton(onClick = onTogglePin) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Keep,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(
                            if (allPinned) {
                                SYMR.strings.source_unpin_selected
                            } else {
                                SYMR.strings.source_pin_selected
                            },
                        ),
                        maxLines = 1,
                    )
                }
                TextButton(onClick = onCategories) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Folder,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(MR.strings.categories),
                        maxLines = 1,
                    )
                }
                TextButton(onClick = onHide) {
                    Text(
                        text = stringResource(SYMR.strings.source_hide_selected),
                        maxLines = 1,
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onUninstall, modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(SYMR.strings.source_uninstall_selected),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun BatchSourceCategoriesDialog(
    count: Int,
    categories: List<SourceCategory>,
    onClickCategories: (Set<Long>) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val chosen = remember { mutableStateListOf<Long>() }
    AlertDialog(
        title = {
            Text(text = stringResource(SYMR.strings.source_categories_selected, count))
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                categories.forEach { category ->
                    LabeledCheckbox(
                        label = category.name,
                        checked = category.id in chosen,
                        onCheckedChange = {
                            if (it) chosen += category.id else chosen -= category.id
                        },
                    )
                }
            }
        },
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(onClick = { onClickCategories(chosen.toSet()) }) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}
// SY <--

@Composable
private fun SourceHeader(
    language: String,
    // SY -->
    isCategory: Boolean,
    count: Int?,
    onLongClick: (() -> Unit)? = null,
    // SY <--
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val displayName = if (!isCategory) {
        LocaleHelper.getSourceDisplayName(language, context)
    } else {
        language
    }
    Text(
        // SY -->
        text = if (count != null) "$displayName · $count" else displayName,
        // SY <--
        modifier = modifier
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small)
            // SY -->
            .then(
                if (onLongClick != null) {
                    Modifier.pointerInput(Unit) {
                        detectTapGestures(onLongPress = { onLongClick() })
                    }
                } else {
                    Modifier
                },
            ),
        // SY <--
        style = MaterialTheme.typography.header,
    )
}

@Composable
private fun SourceItem(
    source: Source,
    // SY -->
    showLatest: Boolean,
    showPin: Boolean,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    contentWarning: ContentWarning? = null,
    // SY <--
    onClickItem: (Source, Listing) -> Unit,
    onLongClickItem: (Source) -> Unit,
    onClickPin: (Source) -> Unit,
    modifier: Modifier = Modifier,
) {
    BaseSourceItem(
        // SY -->
        modifier = if (selected) {
            modifier.background(MaterialTheme.colorScheme.secondaryContainer)
        } else {
            modifier
        },
        // SY <--
        source = source,
        onClickItem = { onClickItem(source, Listing.Popular) },
        onLongClickItem = { onLongClickItem(source) },
        action = {
            // SY -->
            if (selectionMode) {
                Checkbox(checked = selected, onCheckedChange = null)
            } else {
                // SY <--
                // SY -->
                contentWarning?.label?.let { label ->
                    ExtensionPill(text = stringResource(label.title), color = label.color)
                }
                // SY <--
                if (source.supportsLatest /* SY --> */ && showLatest /* SY <-- */) {
                    TextButton(onClick = { onClickItem(source, Listing.Latest) }) {
                        Text(
                            text = stringResource(MR.strings.latest),
                            style = LocalTextStyle.current.copy(
                                color = MaterialTheme.colorScheme.primary,
                            ),
                        )
                    }
                }
                // SY -->
                if (showPin) {
                    SourcePinButton(
                        isPinned = Pin.Pinned in source.pin,
                        onClick = { onClickPin(source) },
                    )
                }
                // SY -->
            }
            // SY <--
        },
    )
}

@Composable
private fun SourcePinButton(
    isPinned: Boolean,
    onClick: () -> Unit,
) {
    val icon = if (isPinned) MaterialSymbols.RoundedFilled.Keep else MaterialSymbols.Rounded.Keep
    val tint = if (isPinned) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onBackground.copy(
            alpha = SECONDARY_ALPHA,
        )
    }
    val description = if (isPinned) MR.strings.action_unpin else MR.strings.action_pin
    IconButton(onClick = onClick) {
        Icon(
            imageVector = icon,
            tint = tint,
            contentDescription = stringResource(description),
        )
    }
}

@Composable
fun SourceOptionsDialog(
    source: Source,
    onClickPin: () -> Unit,
    onClickDisable: () -> Unit,
    // SY -->
    onClickSetCategories: (() -> Unit)?,
    onClickToggleDataSaver: (() -> Unit)?,
    // SY <--
    onDismiss: () -> Unit,
) {
    AlertDialog(
        title = {
            Text(text = source.visualName)
        },
        text = {
            Column {
                val textId = if (Pin.Pinned in source.pin) MR.strings.action_unpin else MR.strings.action_pin
                Text(
                    text = stringResource(textId),
                    modifier = Modifier
                        .clickable(onClick = onClickPin)
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                )
                if (!source.isLocal()) {
                    Text(
                        text = stringResource(MR.strings.action_disable),
                        modifier = Modifier
                            .clickable(onClick = onClickDisable)
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                    )
                }
                // SY -->
                if (onClickSetCategories != null) {
                    Text(
                        text = stringResource(MR.strings.categories),
                        modifier = Modifier
                            .clickable(onClick = onClickSetCategories)
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                    )
                }
                if (onClickToggleDataSaver != null) {
                    Text(
                        text = if (source.isExcludedFromDataSaver) {
                            stringResource(SYMR.strings.data_saver_stop_exclude)
                        } else {
                            stringResource(SYMR.strings.data_saver_exclude)
                        },
                        modifier = Modifier
                            .clickable(onClick = onClickToggleDataSaver)
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                    )
                }
                // SY <--
            }
        },
        onDismissRequest = onDismiss,
        confirmButton = {},
    )
}

sealed interface SourceUiModel {
    data class Item(val source: Source, /* SY --> */ val categoryId: Long? = null /* SY <-- */) : SourceUiModel
    data class Header(
        val language: String,
        // SY -->
        val isCategory: Boolean,
        val count: Int? = null,
        val categoryId: Long? = null,
        val key: String,
        // SY <--
    ) : SourceUiModel
}

// SY -->
@Composable
fun SourceCategoriesDialog(
    source: Source,
    categories: List<SourceCategory>,
    currentCategoryIds: Set<Long>,
    onCreateCategory: (String) -> Unit,
    onClickCategories: (Set<Long>) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val newCategoryIds = remember(source) {
        mutableStateListOf<Long>().also { it += currentCategoryIds }
    }
    var newCategoryName by remember { mutableStateOf("") }
    val knownCategoryIds = remember { mutableStateOf(categories.map { it.id }.toSet()) }

    LaunchedEffect(categories) {
        val currentIds = categories.map { it.id }.toSet()
        val addedIds = currentIds - knownCategoryIds.value
        if (addedIds.isNotEmpty()) {
            newCategoryIds += addedIds
            knownCategoryIds.value = currentIds
        }
    }

    AlertDialog(
        title = {
            Text(text = source.visualName)
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                categories.forEach { category ->
                    LabeledCheckbox(
                        label = category.name,
                        checked = category.id in newCategoryIds,
                        onCheckedChange = {
                            if (it) {
                                newCategoryIds += category.id
                            } else {
                                newCategoryIds -= category.id
                            }
                        },
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = MaterialTheme.padding.small),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = newCategoryName,
                        onValueChange = { newCategoryName = it.replace("\n", "") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text(stringResource(SYMR.strings.add_category_hint)) },
                        placeholder = { Text(stringResource(SYMR.strings.add_category_hint)) },
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                        ),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onDone = {
                                if (newCategoryName.isNotBlank()) {
                                    onCreateCategory(newCategoryName)
                                    newCategoryName = ""
                                }
                            },
                        ),
                    )
                    IconButton(
                        onClick = {
                            onCreateCategory(newCategoryName)
                            newCategoryName = ""
                        },
                        enabled = newCategoryName.isNotBlank(),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Add,
                            contentDescription = stringResource(SYMR.strings.add_category_hint),
                        )
                    }
                }
            }
        },
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(onClick = { onClickCategories(newCategoryIds.toSet()) }) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}
// SY <--
