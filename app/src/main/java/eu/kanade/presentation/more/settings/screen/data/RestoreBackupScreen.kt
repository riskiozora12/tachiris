package eu.kanade.presentation.more.settings.screen.data

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.WrongBackupPasswordException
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
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.components.LazyColumnWithAction
import tachiyomi.presentation.core.components.SectionCard
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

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
    // SY <--
) : ViewModel() {

    val state: StateFlow<RestoreBackupViewModel.State>
        field = MutableStateFlow<RestoreBackupViewModel.State>(State())

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(uri: String): RestoreBackupViewModel
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            // SY -->
            val encrypted = runCatching { backupDecoder.isEncrypted(uri.toUri()) }
                .getOrDefault(false)
            if (encrypted) {
                state.update { it.copy(needsPassword = true) }
            } else {
                validate(uri.toUri())
            }
            // SY <--
        }
    }

    // SY -->
    fun setPassword(password: String) {
        state.update { it.copy(password = password, wrongPassword = false) }
    }

    fun checkPassword() {
        val password = state.value.password
        if (password.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            validate(uri.toUri(), password.toCharArray())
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
            uri = uri.toUri(),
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
                state.update { it.copy(wrongPassword = true, canRestore = false, error = null) }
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
