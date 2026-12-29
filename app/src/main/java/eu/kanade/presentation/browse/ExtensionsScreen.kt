package eu.kanade.presentation.browse

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.browse.components.BaseBrowseItem
import eu.kanade.presentation.browse.components.ExtensionIcon
import eu.kanade.presentation.browse.components.ExtensionPill
import eu.kanade.presentation.browse.components.label
import eu.kanade.presentation.components.WarningBanner
import eu.kanade.presentation.util.rememberRequestPackageInstallsPermissionState
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionUiModel
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionsViewModel
import eu.kanade.tachiyomi.util.system.LocaleHelper
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.isPackageInstalled
import eu.kanade.tachiyomi.util.system.launchRequestPackageInstallsPermission
import mihon.core.navigation.ExtensionStoresRoute
import mihon.core.navigation.LocalNavigator
import mihon.domain.extension.model.ExtensionStore
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.Info
import mihon.icons.materialsymbols.rounded.Public
import mihon.icons.materialsymbols.rounded.Refresh
import mihon.icons.materialsymbols.rounded.SelectAll
import mihon.icons.materialsymbols.rounded.Settings
import mihon.icons.materialsymbols.rounded.VerifiedUser
import mihon.icons.materialsymbols.roundedfilled.Visibility
import mihon.icons.materialsymbols.roundedfilled.VisibilityOff
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.fastScrollLabel
import tachiyomi.presentation.core.components.fastScrollSectionsFor
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.theme.header
import tachiyomi.presentation.core.util.plus

@Composable
fun ExtensionScreen(
    state: ExtensionsViewModel.State,
    contentPadding: PaddingValues,
    searchQuery: String?,
    onClickItemCancel: (Extension) -> Unit,
    onOpenWebView: (Extension.Available) -> Unit,
    onInstallExtension: (Extension.Available) -> Unit,
    onUninstallExtension: (Extension.Installed) -> Unit,
    onUpdateExtension: (Extension.Installed) -> Unit,
    onTrustExtension: (Extension.NotLoaded) -> Unit,
    // SY -->
    onTrustAllExtensions: () -> Unit,
    // SY <--
    onOpenExtension: (Extension.Loaded) -> Unit,
    onClickUpdateAll: () -> Unit,
    // SY -->
    onInstallExtensions: (List<Extension.Available>) -> Unit,
    onUninstallExtensions: (List<Extension.Installed>) -> Unit,
    onUpdateExtensions: (List<Extension.Installed>) -> Unit,
    uninstallQueue: ExtensionsViewModel.UninstallQueue? = null,
    onSkipUninstall: () -> Unit = {},
    onStopUninstallQueue: () -> Unit = {},
    onHideExtensions: (List<Extension>) -> Unit = {},
    onUnhideExtensions: (List<Extension>) -> Unit = {},
    // SY <--
    onRefresh: () -> Unit,
) {
    val navigator = LocalNavigator.current

    PullRefresh(
        refreshing = state.isRefreshing,
        onRefresh = onRefresh,
        enabled = !state.isLoading,
    ) {
        when {
            state.isLoading -> LoadingScreen(Modifier.padding(contentPadding))
            state.isEmpty -> {
                val msg = if (!searchQuery.isNullOrEmpty()) {
                    MR.strings.no_results_found
                } else {
                    MR.strings.empty_screen
                }
                EmptyScreen(
                    stringRes = msg,
                    modifier = Modifier.padding(contentPadding),
                    actions = listOf(
                        EmptyScreenAction(
                            stringRes = MR.strings.extensionStores,
                            icon = MaterialSymbols.Rounded.Settings,
                            onClick = { navigator.push(ExtensionStoresRoute) },
                        ),
                    ),
                )
            }
            else -> {
                ExtensionContent(
                    state = state,
                    contentPadding = contentPadding,
                    onClickItemCancel = onClickItemCancel,
                    onOpenWebView = onOpenWebView,
                    onInstallExtension = onInstallExtension,
                    onUninstallExtension = onUninstallExtension,
                    onUpdateExtension = onUpdateExtension,
                    onTrustExtension = onTrustExtension,
                    // SY -->
                    onTrustAllExtensions = onTrustAllExtensions,
                    // SY <--
                    onOpenExtension = onOpenExtension,
                    onClickUpdateAll = onClickUpdateAll,
                    // SY -->
                    onInstallExtensions = onInstallExtensions,
                    onUninstallExtensions = onUninstallExtensions,
                    onUpdateExtensions = onUpdateExtensions,
                    uninstallQueue = uninstallQueue,
                    onSkipUninstall = onSkipUninstall,
                    onStopUninstallQueue = onStopUninstallQueue,
                    onHideExtensions = onHideExtensions,
                    onUnhideExtensions = onUnhideExtensions,
                    // SY <--
                )
            }
        }
    }
}

@Composable
private fun ExtensionContent(
    state: ExtensionsViewModel.State,
    contentPadding: PaddingValues,
    onClickItemCancel: (Extension) -> Unit,
    onOpenWebView: (Extension.Available) -> Unit,
    onInstallExtension: (Extension.Available) -> Unit,
    onUninstallExtension: (Extension.Installed) -> Unit,
    onUpdateExtension: (Extension.Installed) -> Unit,
    onTrustExtension: (Extension.NotLoaded) -> Unit,
    // SY -->
    onTrustAllExtensions: () -> Unit,
    // SY <--
    onOpenExtension: (Extension.Loaded) -> Unit,
    onClickUpdateAll: () -> Unit,
    // SY -->
    onInstallExtensions: (List<Extension.Available>) -> Unit,
    onUninstallExtensions: (List<Extension.Installed>) -> Unit,
    onUpdateExtensions: (List<Extension.Installed>) -> Unit,
    uninstallQueue: ExtensionsViewModel.UninstallQueue? = null,
    onSkipUninstall: () -> Unit = {},
    onStopUninstallQueue: () -> Unit = {},
    onHideExtensions: (List<Extension>) -> Unit = {},
    onUnhideExtensions: (List<Extension>) -> Unit = {},
    // SY <--
) {
    val context = LocalContext.current
    var notLoadedState by remember { mutableStateOf<Extension.NotLoaded?>(null) }
    // SY -->
    var showTrustAllDialog by remember { mutableStateOf(false) }
    // SY <--
    val installGranted = rememberRequestPackageInstallsPermissionState(initialValue = true)

    // SY -->
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBatchUninstallDialog by remember { mutableStateOf(false) }
    val selectionMode = selectedKeys.isNotEmpty()
    val allItems = remember(state.items) { state.items.values.flatten() }
    val selectedItems = remember(allItems, selectedKeys) { allItems.filter { it.key in selectedKeys } }
    val actionable = selectedItems.filter { it.installStep.isCompleted() }.map { it.extension }
    val installable = actionable.filterIsInstance<Extension.Available>()
        .filter { it.libVersion in ExtensionLoader.SUPPORTED_LIB_VERSIONS }
    val updatable = actionable.filterIsInstance<Extension.Installed>().filter { it.hasUpdate }
    val uninstallable = actionable.filterIsInstance<Extension.Installed>()
    val hideable = selectedItems.filter { !it.hidden }.map { it.extension }
    val unhideable = selectedItems.filter { it.hidden }.map { it.extension }

    // Drop keys whose item left the list (search filter, or it moved to
    // another section after installing), so the count stays honest.
    LaunchedEffect(state.items) {
        val visibleKeys = allItems.mapTo(mutableSetOf()) { it.key }
        if (!visibleKeys.containsAll(selectedKeys)) {
            selectedKeys = selectedKeys intersect visibleKeys
        }
    }
    val toggleSelection = { key: String ->
        selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
    }
    BackHandler(enabled = selectionMode) { selectedKeys = emptySet() }
    // SY <--

    // SY -->
    // Letter rail on the right, same as the library, once there are
    // enough extensions for it to help. Titles are aligned to the lazy
    // list indexes: the optional warning row and each group header take
    // a null slot.
    val showInstallWarning = !installGranted && state.installer?.requiresSystemPermission == true
    val extensionTitles = remember(state.items, showInstallWarning) {
        buildList<String?> {
            if (showInstallWarning) add(null)
            state.items.forEach { (_, items) ->
                add(null)
                items.forEach { add(it.extension.name) }
            }
        }
    }
    val extensionSections = remember(extensionTitles) { fastScrollSectionsFor(extensionTitles) }
    // SY <--

    Box(modifier = Modifier.fillMaxSize()) {
        FastScrollLazyColumn(
            // SY -->
            sections = extensionSections,
            sectionLabelAt = { index ->
                extensionTitles.getOrNull(index)?.let { fastScrollLabel(it) }
            },
            // SY <--
            contentPadding = contentPadding + topSmallPaddingValues +
                // SY -->
                if (selectionMode) PaddingValues(bottom = 132.dp) else PaddingValues(0.dp),
            // SY <--
        ) {
            if (showInstallWarning) {
                item(key = "extension-permissions-warning") {
                    WarningBanner(
                        textRes = MR.strings.ext_permission_install_apps_warning,
                        modifier = Modifier.clickable {
                            context.launchRequestPackageInstallsPermission()
                        },
                    )
                }
            }

            state.items.forEach { (header, items) ->
                item(
                    contentType = "header",
                    key = header.key,
                ) {
                    when (header) {
                        is ExtensionUiModel.Header.Resource -> {
                            val action: @Composable RowScope.() -> Unit =
                                // SY -->
                                if (header.textRes == MR.strings.ext_not_loaded && state.untrustedCount > 0) {
                                    {
                                        Button(onClick = { showTrustAllDialog = true }) {
                                            Text(
                                                text = stringResource(SYMR.strings.ext_trust_all),
                                                style = LocalTextStyle.current.copy(
                                                    color = MaterialTheme.colorScheme.onPrimary,
                                                ),
                                            )
                                        }
                                    }
                                } else {
                                    // SY <--
                                    if (header.textRes == MR.strings.ext_updates_pending) {
                                        {
                                            Button(onClick = { onClickUpdateAll() }) {
                                                Text(
                                                    text = stringResource(MR.strings.ext_update_all),
                                                    style = LocalTextStyle.current.copy(
                                                        color = MaterialTheme.colorScheme.onPrimary,
                                                    ),
                                                )
                                            }
                                        }
                                    } else {
                                        {}
                                    }
                                }
                            ExtensionHeader(
                                textRes = header.textRes,
                                action = action,
                            )
                        }
                        is ExtensionUiModel.Header.Text -> {
                            ExtensionHeader(
                                text = header.text,
                            )
                        }
                    }
                }

                items(
                    items = items,
                    contentType = { "item" },
                    key = { it.key },
                ) { item ->
                    ExtensionItem(
                        item = item,
                        // SY -->
                        selected = item.key in selectedKeys,
                        selectionMode = selectionMode,
                        // SY <--
                        onClickItem = { extension ->
                            // SY -->
                            if (selectionMode) {
                                toggleSelection(item.key)
                            } else {
                                // SY <--
                                when (extension) {
                                    is Extension.Available -> onInstallExtension(extension)
                                    is Extension.Loaded -> onOpenExtension(extension)
                                    is Extension.NotLoaded -> {
                                        notLoadedState = extension
                                    }
                                }
                            }
                        },
                        // SY -->
                        onLongClickItem = { toggleSelection(item.key) },
                        // SY <--
                        onClickItemSecondaryAction = {
                            when (it) {
                                is Extension.Available -> onOpenWebView(it)
                                is Extension.Loaded -> onOpenExtension(it)
                                is Extension.NotLoaded -> {
                                    notLoadedState = it
                                }
                            }
                        },
                        onClickItemCancel = onClickItemCancel,
                        onClickItemAction = {
                            when (it) {
                                is Extension.Available -> onInstallExtension(it)
                                is Extension.Loaded -> {
                                    if (it.hasUpdate) {
                                        onUpdateExtension(it)
                                    } else {
                                        onOpenExtension(it)
                                    }
                                }
                                is Extension.NotLoaded -> {
                                    if (it.hasUpdate) {
                                        onUpdateExtension(it)
                                    } else {
                                        notLoadedState = it
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
        // SY -->
        if (selectionMode) {
            ExtensionSelectionBar(
                selectedCount = selectedItems.size,
                installCount = installable.size,
                updateCount = updatable.size,
                uninstallCount = uninstallable.size,
                hideCount = hideable.size,
                unhideCount = unhideable.size,
                onSelectAll = {
                    selectedKeys = allItems.mapTo(mutableSetOf()) { it.key }
                },
                onClearSelection = { selectedKeys = emptySet() },
                onInstall = {
                    onInstallExtensions(installable)
                    selectedKeys = emptySet()
                },
                onUpdate = {
                    onUpdateExtensions(updatable)
                    selectedKeys = emptySet()
                },
                onUninstall = { showBatchUninstallDialog = true },
                onHide = {
                    onHideExtensions(hideable)
                    selectedKeys = emptySet()
                },
                onUnhide = {
                    onUnhideExtensions(unhideable)
                    selectedKeys = emptySet()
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
    notLoadedState?.let { extension ->
        val dismiss = { notLoadedState = null }
        if (extension.reason is Extension.NotLoaded.Reason.Untrusted) {
            ExtensionTrustDialog(
                onClickConfirm = {
                    onTrustExtension(extension)
                    dismiss()
                },
                onClickDismiss = {
                    onUninstallExtension(extension)
                    dismiss()
                },
                onDismissRequest = dismiss,
            )
        } else {
            ExtensionNotLoadedDialog(
                reason = extension.reason,
                onClickUninstall = {
                    onUninstallExtension(extension)
                    dismiss()
                },
                onDismissRequest = dismiss,
            )
        }
    }
    // SY -->
    if (showTrustAllDialog) {
        AlertDialog(
            title = {
                Text(text = stringResource(SYMR.strings.ext_trust_all))
            },
            text = {
                Text(
                    text = stringResource(
                        SYMR.strings.ext_trust_all_confirmation,
                        state.untrustedCount,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onTrustAllExtensions()
                        showTrustAllDialog = false
                    },
                ) {
                    Text(text = stringResource(SYMR.strings.ext_trust_all))
                }
            },
            dismissButton = {
                TextButton(onClick = { showTrustAllDialog = false }) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
            onDismissRequest = { showTrustAllDialog = false },
        )
    }
    if (showBatchUninstallDialog) {
        // Privately installed ones get no Android prompt, so warn about them
        // here too, not only in the single private-uninstall dialog.
        val privateOnes = remember(uninstallable) {
            uninstallable.filter { !context.isPackageInstalled(it.pkgName) }
        }
        AlertDialog(
            title = {
                Text(text = stringResource(MR.strings.ext_uninstall))
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                    Text(
                        text = stringResource(
                            SYMR.strings.ext_uninstall_selected_confirmation,
                            uninstallable.size,
                        ),
                    )
                    if (privateOnes.isNotEmpty()) {
                        Text(
                            text = stringResource(
                                SYMR.strings.ext_uninstall_private_warning,
                                privateOnes.size,
                                privateOnes.joinToString(", ") { it.name },
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUninstallExtensions(uninstallable)
                        showBatchUninstallDialog = false
                        selectedKeys = emptySet()
                    },
                ) {
                    Text(text = stringResource(MR.strings.ext_uninstall))
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchUninstallDialog = false }) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
            onDismissRequest = { showBatchUninstallDialog = false },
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
            text = {
                Text(text = stringResource(SYMR.strings.ext_uninstall_queue_waiting))
            },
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
            // The Android prompt sits on top of this; dismissing by tapping
            // outside must not lose the queue controls.
            onDismissRequest = {},
        )
    }
    // SY <--
}

// SY -->
@Composable
private fun ExtensionSelectionBar(
    selectedCount: Int,
    installCount: Int,
    updateCount: Int,
    uninstallCount: Int,
    hideCount: Int,
    unhideCount: Int,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onInstall: () -> Unit,
    onUpdate: () -> Unit,
    onUninstall: () -> Unit,
    onHide: () -> Unit,
    onUnhide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier.padding(MaterialTheme.padding.small),
        ) {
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
                if (installCount > 0) {
                    TextButton(
                        onClick = onInstall,
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(SYMR.strings.ext_install_count, installCount),
                            maxLines = 1,
                        )
                    }
                }
                if (updateCount > 0) {
                    TextButton(
                        onClick = onUpdate,
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(SYMR.strings.ext_update_count, updateCount),
                            maxLines = 1,
                        )
                    }
                }
                if (hideCount > 0) {
                    TextButton(onClick = onHide) {
                        Icon(
                            imageVector = MaterialSymbols.RoundedFilled.VisibilityOff,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(SYMR.strings.ext_hide_count, hideCount),
                            maxLines = 1,
                        )
                    }
                }
                if (unhideCount > 0) {
                    TextButton(onClick = onUnhide) {
                        Icon(
                            imageVector = MaterialSymbols.RoundedFilled.Visibility,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(SYMR.strings.ext_unhide_count, unhideCount),
                            maxLines = 1,
                        )
                    }
                }
                if (uninstallCount > 0) {
                    TextButton(
                        onClick = onUninstall,
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(SYMR.strings.ext_uninstall_count, uninstallCount),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
// SY <--

@Composable
private fun ExtensionItem(
    item: ExtensionUiModel.Item,
    // SY -->
    selected: Boolean,
    selectionMode: Boolean,
    // SY <--
    onClickItem: (Extension) -> Unit,
    onLongClickItem: (Extension) -> Unit,
    onClickItemCancel: (Extension) -> Unit,
    onClickItemAction: (Extension) -> Unit,
    onClickItemSecondaryAction: (Extension) -> Unit,
    modifier: Modifier = Modifier,
) {
    val (extension, installStep) = item
    val store = when (extension) {
        is Extension.Available -> extension.store
        is Extension.Installed -> extension.store
    }

    BaseBrowseItem(
        // SY -->
        modifier = if (selected) {
            modifier.background(MaterialTheme.colorScheme.secondaryContainer)
        } else {
            modifier
        },
        // SY <--
        onClickItem = { onClickItem(extension) },
        onLongClickItem = { onLongClickItem(extension) },
        icon = {
            ExtensionItemIcon(extension = extension, installStep = installStep)
        },
        action = {
            // SY -->
            if (selectionMode) {
                Checkbox(checked = selected, onCheckedChange = null)
            } else {
                // SY <--
                ExtensionItemActions(
                    extension = extension,
                    installStep = installStep,
                    onClickItemCancel = onClickItemCancel,
                    onClickItemAction = onClickItemAction,
                    onClickItemSecondaryAction = onClickItemSecondaryAction,
                )
                // SY -->
            }
            // SY <--
        },
    ) {
        ExtensionItemContent(
            extension = extension,
            installStep = installStep,
            store = store,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ExtensionItemContent(
    extension: Extension,
    installStep: InstallStep,
    store: ExtensionStore?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(start = MaterialTheme.padding.medium),
    ) {
        Text(
            text = extension.name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
        )

        if (store != null) {
            Text(
                text = store.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        ExtensionItemMetadata(extension = extension, installStep = installStep)
    }
}

@Composable
private fun ExtensionItemIcon(
    extension: Extension,
    installStep: InstallStep,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.size(48.dp),
        contentAlignment = Alignment.Center,
    ) {
        val idle = installStep.isCompleted()
        if (!idle) {
            CircularProgressIndicator(
                modifier = Modifier.size(48.dp),
                strokeWidth = 2.dp,
            )
        }

        val padding by animateDpAsState(
            targetValue = if (idle) 0.dp else 8.dp,
            label = "iconPadding",
        )
        ExtensionIcon(
            extension = extension,
            modifier = Modifier
                .matchParentSize()
                .padding(padding),
        )
    }
}

/**
 * Plain text for what an extension simply is, pills for the few things worth noticing about it.
 * Won't look good when it wraps, but it's not like overflowing content can be ellipsized.
 */
@Composable
private fun ExtensionItemMetadata(
    extension: Extension,
    installStep: InstallStep,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall / 2),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val facts = listOfNotNull(
            (extension as? Extension.Loaded)
                ?.lang
                ?.takeIf { it.isNotEmpty() }
                ?.let { LocaleHelper.getSourceDisplayName(it, LocalContext.current) },
            extension.versionName.takeIf { it.isNotEmpty() },
        )
        if (facts.isNotEmpty()) {
            Text(
                text = facts.joinToString(" \u2022 "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        val notable = listOfNotNull(
            when (installStep) {
                InstallStep.Pending -> MR.strings.ext_pending
                InstallStep.Downloading -> MR.strings.ext_downloading
                InstallStep.Installing -> MR.strings.ext_installing
                else -> null
            }?.let { it to MaterialTheme.colorScheme.primary },
            when {
                extension is Extension.NotLoaded ->
                    extension.reason.labelRes?.let { it to MaterialTheme.colorScheme.error }
                extension is Extension.Loaded && extension.isObsolete ->
                    MR.strings.ext_obsolete to MaterialTheme.colorScheme.error
                // SY -->
                extension is Extension.Loaded && extension.isRedundant ->
                    SYMR.strings.ext_redundant to MaterialTheme.colorScheme.error
                // SY <--
                else -> null
            },
            extension.contentWarning.label?.let { it.title to it.color },
            (extension as? Extension.Loaded)
                ?.takeIf { !it.isShared }
                ?.let { MR.strings.ext_installer_private to MaterialTheme.colorScheme.onSurfaceVariant },
        )
        notable.forEach { (label, color) ->
            ExtensionPill(text = stringResource(label), color = color)
        }
    }
}

@Composable
private fun ExtensionItemActions(
    extension: Extension,
    installStep: InstallStep,
    modifier: Modifier = Modifier,
    onClickItemCancel: (Extension) -> Unit = {},
    onClickItemAction: (Extension) -> Unit = {},
    onClickItemSecondaryAction: (Extension) -> Unit = {},
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!installStep.isCompleted()) {
            IconButton(onClick = { onClickItemCancel(extension) }) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Close,
                    contentDescription = stringResource(MR.strings.action_cancel),
                )
            }
            return@Row
        }

        val secondaryAction = when (extension) {
            is Extension.Available -> {
                (MaterialSymbols.Rounded.Public to MR.strings.action_open_in_web_view)
                    .takeIf { extension.sources.isNotEmpty() }
            }
            is Extension.Loaded -> MaterialSymbols.Rounded.Settings to MR.strings.action_settings
            is Extension.NotLoaded -> if (extension.reason is Extension.NotLoaded.Reason.Untrusted) {
                MaterialSymbols.Rounded.VerifiedUser to MR.strings.ext_trust
            } else {
                MaterialSymbols.Rounded.Info to MR.strings.ext_not_loaded_details
            }
        }
        secondaryAction?.let { (icon, label) ->
            IconButton(onClick = { onClickItemSecondaryAction(extension) }) {
                Icon(imageVector = icon, contentDescription = stringResource(label))
            }
        }

        val action = when {
            installStep == InstallStep.Error -> MaterialSymbols.Rounded.Refresh to MR.strings.action_retry
            extension is Extension.Available && extension.libVersion !in ExtensionLoader.SUPPORTED_LIB_VERSIONS -> {
                MaterialSymbols.Rounded.Info to MR.strings.ext_unsupported
            }
            extension is Extension.Available -> MaterialSymbols.Rounded.Download to MR.strings.ext_install
            extension is Extension.Installed && extension.hasUpdate -> {
                MaterialSymbols.Rounded.Download to MR.strings.ext_update
            }
            else -> null
        }
        action?.let { (icon, label) ->
            IconButton(onClick = { onClickItemAction(extension) }) {
                Icon(imageVector = icon, contentDescription = stringResource(label))
            }
        }
    }
}

@Composable
private fun ExtensionHeader(
    textRes: StringResource,
    modifier: Modifier = Modifier,
    action: @Composable RowScope.() -> Unit = {},
) {
    ExtensionHeader(
        text = stringResource(textRes),
        modifier = modifier,
        action = action,
    )
}

@Composable
private fun ExtensionHeader(
    text: String,
    modifier: Modifier = Modifier,
    action: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier.padding(horizontal = MaterialTheme.padding.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            modifier = Modifier
                .padding(vertical = 8.dp)
                .weight(1f),
            style = MaterialTheme.typography.header,
        )
        action()
    }
}

/**
 * Only the reasons the user can act on are worth naming in the row; the rest all mean "broken" to
 * them and are spelled out in [ExtensionNotLoadedDialog] instead.
 */
private val Extension.NotLoaded.Reason.labelRes: StringResource?
    get() = when (this) {
        is Extension.NotLoaded.Reason.Untrusted -> MR.strings.ext_untrusted
        Extension.NotLoaded.Reason.Filtered -> MR.strings.ext_filtered
        // The section header already says these aren't loaded; the dialog says why
        Extension.NotLoaded.Reason.Unsigned,
        Extension.NotLoaded.Reason.UnsupportedLibVersion,
        Extension.NotLoaded.Reason.Malformed,
        is Extension.NotLoaded.Reason.Failed,
        -> null
    }

private val Extension.NotLoaded.Reason.descriptionRes: StringResource
    get() = when (this) {
        is Extension.NotLoaded.Reason.Untrusted -> MR.strings.untrusted_extension_message
        Extension.NotLoaded.Reason.Filtered -> MR.strings.ext_filtered_message
        Extension.NotLoaded.Reason.Unsigned -> MR.strings.ext_unsigned_message
        Extension.NotLoaded.Reason.UnsupportedLibVersion -> MR.strings.ext_unsupported_message
        Extension.NotLoaded.Reason.Malformed -> MR.strings.ext_malformed_message
        is Extension.NotLoaded.Reason.Failed -> MR.strings.ext_load_failed_message
    }

@Composable
private fun ExtensionNotLoadedDialog(
    reason: Extension.NotLoaded.Reason,
    onClickUninstall: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    AlertDialog(
        title = {
            Text(text = stringResource(MR.strings.ext_not_loaded_dialog))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                Text(text = stringResource(reason.descriptionRes))

                if (reason is Extension.NotLoaded.Reason.Failed) {
                    Text(
                        text = reason.message,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    val context = LocalContext.current
                    TextButton(
                        onClick = {
                            context.copyToClipboard(
                                label = context.stringResource(MR.strings.ext_copy_stacktrace),
                                content = reason.stackTrace,
                            )
                        },
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Text(text = stringResource(MR.strings.ext_copy_stacktrace))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onClickUninstall) {
                Text(text = stringResource(MR.strings.ext_uninstall))
            }
        },
        onDismissRequest = onDismissRequest,
    )
}

@Composable
private fun ExtensionTrustDialog(
    onClickConfirm: () -> Unit,
    onClickDismiss: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    AlertDialog(
        title = {
            Text(text = stringResource(MR.strings.untrusted_extension))
        },
        text = {
            Text(text = stringResource(MR.strings.untrusted_extension_message))
        },
        confirmButton = {
            TextButton(onClick = onClickConfirm) {
                Text(text = stringResource(MR.strings.ext_trust))
            }
        },
        dismissButton = {
            TextButton(onClick = onClickDismiss) {
                Text(text = stringResource(MR.strings.ext_uninstall))
            }
        },
        onDismissRequest = onDismissRequest,
    )
}

@Composable
fun UnsupportedExtensionDialog(
    onDismissRequest: () -> Unit,
) {
    AlertDialog(
        title = {
            Text(text = stringResource(MR.strings.ext_unsupported))
        },
        text = {
            Text(text = stringResource(MR.strings.ext_unsupported_install_message))
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        onDismissRequest = onDismissRequest,
    )
}

/**
 * Confirms uninstalling a privately installed extension, laid out like the system package installer's prompt.
 */
@Composable
fun PrivateExtensionUninstallDialog(
    extension: Extension,
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    AlertDialog(
        modifier = Modifier
            .padding(horizontal = 32.dp)
            .fillMaxWidth(),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = {
            Text(text = stringResource(MR.strings.ext_confirm_uninstall))
        },
        text = {
            Row(
                modifier = Modifier.padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ExtensionIcon(
                    extension = extension,
                    modifier = Modifier.size(40.dp),
                )
                Text(
                    text = extension.name,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm()
                    onDismissRequest()
                },
            ) {
                Text(text = stringResource(MR.strings.ext_uninstall))
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismissRequest,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.primary,
                ),
            ) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        onDismissRequest = onDismissRequest,
    )
}
