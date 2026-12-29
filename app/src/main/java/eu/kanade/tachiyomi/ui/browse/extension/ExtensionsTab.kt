package eu.kanade.tachiyomi.ui.browse.extension

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.presentation.browse.ExtensionScreen
import eu.kanade.presentation.browse.UnsupportedExtensionDialog
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import mihon.core.navigation.ExtensionDetailsRoute
import mihon.core.navigation.ExtensionFilterRoute
import mihon.core.navigation.ExtensionStoresRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.WebViewRoute
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Refresh
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun extensionsTab(
    extensionsViewModel: ExtensionsViewModel,
    // SY -->
    searchQuery: String? = null,
    // SY <--
): TabContent {
    val navigator = LocalNavigator.current

    val updatesCount by extensionsViewModel.updatesCount.collectAsStateWithLifecycle()
    // SY -->
    val uninstallQueue by extensionsViewModel.uninstallQueue.collectAsStateWithLifecycle()
    val hiddenCount by extensionsViewModel.hiddenCount.collectAsStateWithLifecycle()
    val showHidden by extensionsViewModel.showHidden.collectAsStateWithLifecycle()
    // SY <--
    var showUnsupportedDialog by remember { mutableStateOf(false) }
    val installExtension = { extension: Extension.Available ->
        if (extension.libVersion in ExtensionLoader.SUPPORTED_LIB_VERSIONS) {
            extensionsViewModel.installExtension(extension)
        } else {
            showUnsupportedDialog = true
        }
    }

    return TabContent(
        titleRes = MR.strings.label_extensions,
        badgeNumber = updatesCount.takeIf { it > 0 },
        searchEnabled = true,
        // SY -->
        searchQuery = searchQuery,
        onChangeSearchQuery = extensionsViewModel::search,
        // SY <--
        actions = listOf(
            AppBar.Action(
                title = stringResource(MR.strings.action_webview_refresh),
                icon = MaterialSymbols.Rounded.Refresh,
                onClick = { extensionsViewModel.findAvailableExtensions() },
            ),
            AppBar.OverflowAction(
                title = stringResource(MR.strings.action_filter),
                onClick = { navigator.push(ExtensionFilterRoute) },
            ),
            AppBar.OverflowAction(
                title = stringResource(MR.strings.extensionStores),
                onClick = { navigator.push(ExtensionStoresRoute) },
            ),
            // SY -->
            AppBar.OverflowAction(
                title = if (showHidden) {
                    stringResource(SYMR.strings.ext_hide_hidden)
                } else {
                    stringResource(SYMR.strings.ext_show_hidden) +
                        if (hiddenCount > 0) " ($hiddenCount)" else ""
                },
                onClick = { extensionsViewModel.toggleShowHidden() },
            ),
            // SY <--
        ),
        content = { contentPadding, _ ->
            val state by extensionsViewModel.state.collectAsStateWithLifecycle()

            BackHandler(enabled = state.searchQuery != null) {
                extensionsViewModel.search(null)
            }

            ExtensionScreen(
                state = state,
                contentPadding = contentPadding,
                searchQuery = state.searchQuery,
                onClickItemCancel = extensionsViewModel::cancelInstallUpdateExtension,
                onClickUpdateAll = extensionsViewModel::updateAllExtensions,
                onOpenWebView = { extension ->
                    (extension.sources.firstOrNull { it.lang == java.util.Locale.getDefault().language } ?: extension.sources.getOrNull(0))?.let {
                        navigator.push(
                            WebViewRoute(
                                url = it.baseUrl,
                                initialTitle = it.name,
                                sourceId = it.id,
                            ),
                        )
                    }
                },
                onInstallExtension = installExtension,
                onOpenExtension = { navigator.push(ExtensionDetailsRoute(it.pkgName)) },
                onTrustExtension = { extensionsViewModel.trustExtension(it) },
                // SY -->
                onTrustAllExtensions = extensionsViewModel::trustAllExtensions,
                // SY <--
                onUninstallExtension = { extensionsViewModel.uninstallExtension(it) },
                onUpdateExtension = extensionsViewModel::updateExtension,
                // SY -->
                onInstallExtensions = extensionsViewModel::installExtensions,
                onUninstallExtensions = extensionsViewModel::uninstallExtensions,
                onUpdateExtensions = extensionsViewModel::updateExtensions,
                uninstallQueue = uninstallQueue,
                onSkipUninstall = extensionsViewModel::skipUninstallQueue,
                onHideExtensions = extensionsViewModel::hideExtensions,
                onUnhideExtensions = extensionsViewModel::unhideExtensions,
                onStopUninstallQueue = extensionsViewModel::stopUninstallQueue,
                // SY <--
                onRefresh = extensionsViewModel::findAvailableExtensions,
            )

            if (showUnsupportedDialog) {
                UnsupportedExtensionDialog(
                    onDismissRequest = { showUnsupportedDialog = false },
                )
            }
        },
    )
}
