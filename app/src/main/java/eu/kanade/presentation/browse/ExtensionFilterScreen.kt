package eu.kanade.presentation.browse

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionFilterState
import eu.kanade.tachiyomi.util.system.LocaleHelper
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen

@Composable
fun ExtensionFilterScreen(
    navigateUp: () -> Unit,
    state: ExtensionFilterState.Success,
    onClickToggle: (String) -> Unit,
) {
    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(MR.strings.label_extensions),
                navigateUp = navigateUp,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        if (state.isEmpty) {
            EmptyScreen(
                stringRes = MR.strings.empty_screen,
                modifier = Modifier.padding(contentPadding),
            )
            return@Scaffold
        }
        ExtensionFilterContent(
            contentPadding = contentPadding,
            state = state,
            onClickLang = onClickToggle,
        )
    }
}

@Composable
private fun ExtensionFilterContent(
    contentPadding: PaddingValues,
    state: ExtensionFilterState.Success,
    onClickLang: (String) -> Unit,
) {
    val context = LocalContext.current
    // SY -->
    // The filter lists every language, so it needs a search box.
    var query by remember { mutableStateOf("") }
    val languages = remember(state.languages, query) {
        if (query.isBlank()) {
            state.languages
        } else {
            state.languages.filter { language ->
                language.contains(query, ignoreCase = true) ||
                    LocaleHelper.getSourceDisplayName(language, context)
                        .contains(query, ignoreCase = true)
            }
        }
    }
    Column(modifier = Modifier.padding(contentPadding)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = androidx.compose.material3.MaterialTheme.padding.medium),
            singleLine = true,
            label = { Text(text = stringResource(MR.strings.action_search_hint)) },
            placeholder = { Text(text = stringResource(MR.strings.action_search_hint)) },
        )
        LazyColumn {
            if (languages.isEmpty()) {
                item {
                    Text(
                        text = stringResource(MR.strings.no_results_found),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(androidx.compose.material3.MaterialTheme.padding.medium)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            items(languages, key = { it }) { language ->
                SwitchPreferenceWidget(
                    modifier = Modifier.animateItem(),
                    title = LocaleHelper.getSourceDisplayName(language, context),
                    subtitle = language,
                    checked = language in state.enabledLanguages,
                    onCheckedChanged = { onClickLang(language) },
                )
            }
        }
    }
    // SY <--
}
