package mihon.feature.migration.list

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.result.ResultEffect
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.tachiyomi.util.system.toast
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.core.navigation.MigrateSearchRoute
import mihon.feature.migration.list.components.MigrationExitDialog
import mihon.feature.migration.list.components.MigrationMangaDialog
import mihon.feature.migration.list.components.MigrationProgressDialog
import tachiyomi.i18n.MR
// SY -->
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource
// SY <--

@Composable
fun MigrationListScreen(
    mangaIds: Collection<Long>,
    extraSearchQuery: String?,
) {
    val navigator = LocalNavigator.current
    val viewModel =
        assistedMetroViewModel<MigrationListViewModel, MigrationListViewModel.Factory> {
            create(mangaIds = mangaIds, extraSearchQuery = extraSearchQuery)
        }
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current

    ResultEffect<MatchOverrideEvent> {
        viewModel.useMangaForMigration(
            current = it.current,
            target = it.target,
            onMissingChapters = {
                context.toast(MR.strings.migrationListScreen_matchWithoutChapterToast, Toast.LENGTH_LONG)
            },
        )
    }

    LaunchedEffect(viewModel) {
        viewModel.navigateBackEvent.collect {
            navigator.pop()
        }
    }
    // SY -->
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                MigrationListViewModel.Event.MigrationFailed ->
                    context.toast(SYMR.strings.migration_smart_failed_toast, Toast.LENGTH_LONG)
                MigrationListViewModel.Event.UndoFailed ->
                    context.toast(SYMR.strings.migration_smart_undo_failed_toast, Toast.LENGTH_LONG)
            }
        }
    }
    // SY <--
    MigrationListScreenContent(
        items = state.items,
        migrationComplete = state.migrationComplete,
        finishedCount = state.finishedCount,
        onItemClick = {
            navigator.push(MangaRoute(it.id, true))
        },
        onSearchManually = { migrationItem ->
            navigator.push(MigrateSearchRoute(migrationItem.manga.id))
        },
        // SY -->
        onPickCandidate = { migrationItem, candidate ->
            viewModel.useMangaForMigration(
                current = migrationItem.manga.id,
                target = candidate.id,
                onMissingChapters = {
                    context.toast(MR.strings.migrationListScreen_matchWithoutChapterToast, Toast.LENGTH_LONG)
                },
            )
        },
        // SY <--
        onSkip = { viewModel.removeManga(it) },
        onMigrate = { viewModel.migrateNow(mangaId = it, replace = true) },
        onCopy = { viewModel.migrateNow(mangaId = it, replace = false) },
        openMigrationDialog = viewModel::showMigrateDialog,
    )

    when (val dialog = state.dialog) {
        is MigrationListViewModel.Dialog.Migrate -> {
            MigrationMangaDialog(
                onDismissRequest = viewModel::dismissDialog,
                copy = dialog.copy,
                totalCount = dialog.totalCount,
                skippedCount = dialog.skippedCount,
                onMigrate = {
                    if (dialog.copy) {
                        viewModel.copyMangas()
                    } else {
                        viewModel.migrateMangas()
                    }
                },
            )
        }
        is MigrationListViewModel.Dialog.Progress -> {
            MigrationProgressDialog(
                progress = dialog.progress,
                exitMigration = viewModel::cancelMigrate,
            )
        }
        // SY -->
        is MigrationListViewModel.Dialog.Summary -> {
            AlertDialog(
                onDismissRequest = viewModel::dismissSummary,
                title = { Text(stringResource(SYMR.strings.migration_smart_summary_title)) },
                text = {
                    Text(
                        stringResource(
                            SYMR.strings.migration_smart_summary_body,
                            dialog.successCount,
                            dialog.notFoundCount,
                            dialog.doubtfulCount,
                            dialog.failedCount,
                        ),
                    )
                },
                confirmButton = {
                    TextButton(onClick = viewModel::dismissSummary) {
                        Text(stringResource(MR.strings.action_ok))
                    }
                },
                dismissButton = if (dialog.canUndo) {
                    {
                        TextButton(onClick = viewModel::undoLastBatch) {
                            Text(stringResource(SYMR.strings.migration_smart_undo))
                        }
                    }
                } else {
                    null
                },
            )
        }
        // SY <--
        MigrationListViewModel.Dialog.Exit -> {
            MigrationExitDialog(
                onDismissRequest = viewModel::dismissDialog,
                exitMigration = navigator::pop,
            )
        }
        null -> Unit
    }

    BackHandler(true) {
        viewModel.showExitDialog()
    }
}

data class MatchOverrideEvent(val current: Long, val target: Long)
