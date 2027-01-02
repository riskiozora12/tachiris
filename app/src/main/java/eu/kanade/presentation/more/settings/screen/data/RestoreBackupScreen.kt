package eu.kanade.presentation.more.settings.screen.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.WarningBanner
import eu.kanade.tachiyomi.data.backup.AutomaticBackupEntry
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.WrongBackupPasswordException
import eu.kanade.tachiyomi.data.backup.automaticBackupEntries
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreWorker
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.core.navigation.LocalNavigator
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.components.LazyColumnWithAction
import tachiyomi.presentation.core.components.SectionCard
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import java.text.DateFormat
import java.util.Date

@Composable
fun RestoreBackupScreen(uri: String) {
    val navigator = LocalNavigator.current
    val viewModel =
        assistedMetroViewModel<RestoreBackupViewModel, RestoreBackupViewModel.Factory> { create(uri = uri) }
    val state by viewModel.state.collectAsState()

    Scaffold(
        topBar = {
            AppBar(
                title = stringResource(MR.strings.pref_restore_backup),
                navigateUp = navigator::pop,
                scrollBehavior = it,
            )
        },
    ) { contentPadding ->
        LazyColumnWithAction(
            contentPadding = contentPadding,
            actionLabel = stringResource(MR.strings.action_restore),
            actionEnabled = state.canRestore && state.options.canRestore(),
            onClickAction = {
                viewModel.startRestore()
                navigator.pop()
            },
        ) {
            if (DeviceUtil.isMiui && DeviceUtil.isMiuiOptimizationDisabled()) {
                item {
                    WarningBanner(MR.strings.restore_miui_warning)
                }
            }

            // SY --> Honest rollback (B6-01): restore is additive/monotonic,
            // so the pre-restore snapshot is not a full rollback. Say so
            // before the user commits, not after a bad restore.
            item {
                WarningBanner(SYMR.strings.restore_merge_warning)
            }
            // SY <--

            // SY -->
            // The screen used to show nothing but the banner while the
            // selected file was being decoded: no loading state, no file
            // info, no automatic backups, no way to pick another file.
            item {
                val context = LocalContext.current
                val pickBackup = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument(),
                ) { picked ->
                    if (picked != null) {
                        try {
                            context.contentResolver.takePersistableUriPermission(
                                picked,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION,
                            )
                        } catch (e: SecurityException) {
                            // Read access for this session is enough to validate.
                        }
                        viewModel.selectBackup(picked.toString())
                    }
                }
                SectionCard(SYMR.strings.restore_selected_file) {
                    Column(
                        modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                    ) {
                        Text(text = state.fileName ?: state.selectedUri, style = MaterialTheme.typography.bodyMedium)
                        state.fileSizeBytes?.let { size ->
                            Text(text = "${size / 1024} KB", style = MaterialTheme.typography.bodySmall)
                        }
                        if (state.isLoading) {
                            CircularProgressIndicator()
                            Text(text = stringResource(SYMR.strings.restore_validating))
                        }
                        if (!state.canRestore && !state.isLoading && !state.needsPassword) {
                            Text(text = stringResource(SYMR.strings.restore_pick_first))
                        }
                        OutlinedButton(
                            onClick = { pickBackup.launch(arrayOf("*/*")) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(SYMR.strings.restore_pick_file))
                        }
                    }
                }
            }

            item {
                SectionCard(SYMR.strings.restore_automatic_backups) {
                    Column(
                        modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                    ) {
                        if (state.autoBackups.isEmpty()) {
                            Text(text = stringResource(SYMR.strings.restore_no_automatic_backups))
                        } else {
                            state.autoBackups.forEach { entry ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.selectBackup(entry.uri) }
                                        .padding(vertical = MaterialTheme.padding.small),
                                ) {
                                    Text(text = entry.name, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        text = DateFormat.getDateTimeInstance().format(Date(entry.lastModified)) +
                                            " · ${entry.sizeBytes / 1024} KB",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // SY <--

            // SY -->
            if (state.needsPassword) {
                item {
                    SectionCard(SYMR.strings.backup_encrypt_with_password) {
                        Column(
                            modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                        ) {
                            Text(text = stringResource(SYMR.strings.backup_encrypted_password_required))
                            OutlinedTextField(
                                value = state.password,
                                onValueChange = viewModel::setPassword,
                                label = { Text(stringResource(SYMR.strings.backup_password)) },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                isError = state.wrongPassword,
                                supportingText = {
                                    if (state.wrongPassword) {
                                        Text(stringResource(SYMR.strings.backup_wrong_password))
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = viewModel::checkPassword,
                                enabled = state.password.isNotEmpty(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(SYMR.strings.backup_password_check))
                            }
                        }
                    }
                }
            }
            // SY <--

            if (state.canRestore && state.preview != null) {
                item {
                    SectionCard {
                        Column(modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium)) {
                            Text(
                                text = state.preview.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }

            if (state.canRestore) {
                item {
                    SectionCard {
                        RestoreOptions.options.forEach { option ->
                            LabeledCheckbox(
                                label = stringResource(option.label),
                                checked = option.getter(state.options),
                                onCheckedChange = {
                                    viewModel.toggle(option.setter, it)
                                },
                            )
                        }
                    }
                }
            }

            if (state.error != null) {
                errorMessageItem(state.error)
            }
        }
    }
}

private fun LazyListScope.errorMessageItem(
    error: Any?,
) {
    item {
        SectionCard {
            Column(
                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                val msg = buildAnnotatedString {
                    when (error) {
                        is MissingRestoreComponents -> {
                            appendLine(stringResource(MR.strings.backup_restore_content_full))
                            if (error.sources.isNotEmpty()) {
                                appendLine()
                                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                    appendLine(stringResource(MR.strings.backup_restore_missing_sources))
                                }
                                error.sources.joinTo(
                                    this,
                                    separator = "\n- ",
                                    prefix = "- ",
                                )
                            }
                            if (error.trackers.isNotEmpty()) {
                                appendLine()
                                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                    appendLine(stringResource(MR.strings.backup_restore_missing_trackers))
                                }
                                error.trackers.joinTo(
                                    this,
                                    separator = "\n- ",
                                    prefix = "- ",
                                )
                            }
                        }

                        is InvalidRestore -> {
                            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                appendLine(stringResource(MR.strings.invalid_backup_file))
                            }
                            appendLine(error.uri.toString())

                            appendLine()

                            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                appendLine(stringResource(MR.strings.invalid_backup_file_error))
                            }
                            appendLine(error.message)
                        }

                        else -> {
                            appendLine(error.toString())
                        }
                    }
                }

                SelectionContainer {
                    Text(text = msg)
                }
            }
        }
    }
}

@AssistedInject
class RestoreBackupViewModel(
    @Assisted private val uri: String,
    private val backupFileValidator: BackupFileValidator,
    private val context: Context,
    // SY -->
    private val backupDecoder: BackupDecoder,
    private val storageManager: StorageManager,
    // SY <--
) : ViewModel() {

    val state: StateFlow<RestoreBackupViewModel.State>
        field = MutableStateFlow<RestoreBackupViewModel.State>(State(selectedUri = uri))

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(uri: String): RestoreBackupViewModel
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            // SY -->
            loadAutomaticBackups()
            checkSelected(uri)
            // SY <--
        }
    }

    // SY -->
    fun selectBackup(newUri: String) {
        state.update {
            it.copy(
                selectedUri = newUri,
                canRestore = false,
                error = null,
                preview = null,
                needsPassword = false,
                password = "",
                wrongPassword = false,
                isLoading = true,
            )
        }
        viewModelScope.launch(Dispatchers.IO) { checkSelected(newUri) }
    }

    private suspend fun checkSelected(selected: String) {
        val file = runCatching { UniFile.fromUri(context, selected.toUri()) }.getOrNull()
        state.update {
            it.copy(
                fileName = file?.name,
                fileSizeBytes = file?.length()?.takeIf { size -> size >= 0 },
                isLoading = true,
            )
        }
        val encrypted = runCatching { backupDecoder.isEncrypted(selected.toUri()) }
            .getOrDefault(false)
        if (encrypted) {
            state.update { it.copy(needsPassword = true, isLoading = false) }
        } else {
            validate(selected.toUri())
        }
    }

    private fun loadAutomaticBackups() {
        val entries = try {
            val dirs = listOfNotNull(
                storageManager.getAutomaticBackupsDirectory(),
                UniFile.fromUri(context, BackupCreator.fallbackAutomaticBackupsDir(context)),
            )
            automaticBackupEntries(
                dirs.flatMap { dir ->
                    dir.listFiles().orEmpty()
                        .filter { it.isFile }
                        .map {
                            AutomaticBackupEntry(
                                uri = it.uri.toString(),
                                name = it.name.orEmpty(),
                                sizeBytes = it.length(),
                                lastModified = it.lastModified(),
                            )
                        }
                },
            )
        } catch (e: Exception) {
            // Inaccessible folder: show the empty message with the manual
            // picker instead of a blank screen.
            emptyList()
        }
        state.update { it.copy(autoBackups = entries) }
    }
    // SY <--

    // SY -->
    fun setPassword(password: String) {
        state.update { it.copy(password = password, wrongPassword = false) }
    }

    fun checkPassword() {
        val password = state.value.password
        if (password.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            validate(state.value.selectedUri.toUri(), password.toCharArray())
        }
    }
    // SY <--

    fun toggle(setter: (RestoreOptions, Boolean) -> RestoreOptions, enabled: Boolean) {
        state.update {
            it.copy(
                options = setter(it.options, enabled),
            )
        }
    }

    fun startRestore() {
        BackupRestoreWorker.start(
            workManager = context.workManager,
            uri = state.value.selectedUri.toUri(),
            options = state.value.options,
            // SY -->
            password = state.value.password.takeIf { state.value.needsPassword }?.toCharArray(),
            // SY <--
        )
        // SY -->
        state.update { it.copy(password = "") }
        // SY <--
    }

    private suspend fun validate(uri: Uri, /* SY --> */ password: CharArray? = null /* SY <-- */) {
        val results = try {
            backupFileValidator.validate(uri, /* SY --> */ password /* SY <-- */)
        } catch (e: Exception) {
            // SY -->
            if (e is WrongBackupPasswordException) {
                // Honest and specific: nothing was restored, data unchanged
                state.update { it.copy(wrongPassword = true, canRestore = false, error = null, isLoading = false) }
                return
            }
            // SY <--
            setError(
                error = InvalidRestore(uri, e.message.toString()),
                canRestore = false,
            )
            return
        }

        state.update { it.copy(preview = results.summary) }
        if (results.missingSources.isNotEmpty() || results.missingTrackers.isNotEmpty()) {
            setError(
                error = MissingRestoreComponents(uri, results.missingSources, results.missingTrackers),
                canRestore = true,
            )
            return
        }

        setError(error = null, canRestore = true)
    }

    private fun setError(error: Any?, canRestore: Boolean) {
        state.update {
            it.copy(
                error = error,
                canRestore = canRestore,
                // SY -->
                isLoading = false,
                // SY <--
            )
        }
    }

    @Immutable
    data class State(
        val error: Any? = null,
        val canRestore: Boolean = false,
        val options: RestoreOptions = RestoreOptions(),
        // SY -->
        val preview: String? = null,
        val needsPassword: Boolean = false,
        val password: String = "",
        val wrongPassword: Boolean = false,
        val selectedUri: String = "",
        val fileName: String? = null,
        val fileSizeBytes: Long? = null,
        val isLoading: Boolean = true,
        val autoBackups: List<AutomaticBackupEntry> = emptyList(),
        // SY <--
    )
}

private data class MissingRestoreComponents(
    val uri: Uri,
    val sources: List<String>,
    val trackers: List<String>,
)

private data class InvalidRestore(
    val uri: Uri? = null,
    val message: String,
)
