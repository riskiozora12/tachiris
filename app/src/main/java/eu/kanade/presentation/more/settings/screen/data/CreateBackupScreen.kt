package eu.kanade.presentation.more.settings.screen.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.WarningBanner
import eu.kanade.tachiyomi.data.backup.AutoBackupPasswordStore
import eu.kanade.tachiyomi.data.backup.create.BackupCreateWorker
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.launchOrToast
import eu.kanade.tachiyomi.util.system.toast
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
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun CreateBackupScreen() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<CreateBackupViewModel>()
    val state by viewModel.state.collectAsState()
    val scope = rememberCoroutineScope()

    // SY -->
    LaunchedEffect(Unit) {
        viewModel.initEncryptAutoBackups(context)
    }
    // SY <--

    val chooseBackupDir = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/*"),
    ) {
        if (it != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    it,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (e: SecurityException) {
                // Provider without persistable grants: the temporary grant
                // still covers the immediate backup job.
            }
            viewModel.createBackup(context, it)
            navigator.pop()
        }
    }

    Scaffold(
        topBar = {
            AppBar(
                title = stringResource(MR.strings.pref_create_backup),
                navigateUp = navigator::pop,
                scrollBehavior = it,
            )
        },
    ) { contentPadding ->
        LazyColumnWithAction(
            contentPadding = contentPadding,
            actionLabel = stringResource(MR.strings.action_create),
            actionEnabled = state.options.canCreate() /* SY --> */ && state.passwordValid /* SY <-- */,
            onClickAction = {
                scope.launch {
                    if (!BackupCreateWorker.isManualJobRunning(context)) {
                        chooseBackupDir.launchOrToast(context, BackupCreator.getFilename(encrypted = state.password.isNotEmpty()))
                    } else {
                        context.toast(MR.strings.backup_in_progress)
                    }
                }
            },
        ) {
            if (DeviceUtil.isMiui && DeviceUtil.isMiuiOptimizationDisabled()) {
                item {
                    WarningBanner(MR.strings.restore_miui_warning)
                }
            }

            item {
                SectionCard(MR.strings.label_library) {
                    Options(BackupOptions.libraryOptions, state, viewModel)
                }
            }

            item {
                SectionCard(MR.strings.label_settings) {
                    Options(BackupOptions.settingsOptions, state, viewModel)
                }
            }

            // SY -->
            item {
                SectionCard(SYMR.strings.backup_encrypt_with_password) {
                    Column {
                        LabeledCheckbox(
                            label = stringResource(SYMR.strings.backup_encrypt_with_password),
                            checked = state.encrypt,
                            onCheckedChange = viewModel::setEncrypt,
                        )
                        Text(
                            text = stringResource(SYMR.strings.backup_encrypt_summary),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        if (state.encrypt) {
                            OutlinedTextField(
                                value = state.password,
                                onValueChange = viewModel::setPassword,
                                label = { Text(stringResource(SYMR.strings.backup_password)) },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                isError = state.password.isNotEmpty() && state.password.length < 8,
                                supportingText = {
                                    if (state.password.isNotEmpty() && state.password.length < 8) {
                                        Text(stringResource(SYMR.strings.backup_password_too_short))
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                            OutlinedTextField(
                                value = state.passwordConfirm,
                                onValueChange = viewModel::setPasswordConfirm,
                                label = { Text(stringResource(SYMR.strings.backup_password_confirm)) },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                isError = state.passwordConfirm.isNotEmpty() &&
                                    state.passwordConfirm != state.password,
                                supportingText = {
                                    if (state.passwordConfirm.isNotEmpty() &&
                                        state.passwordConfirm != state.password
                                    ) {
                                        Text(stringResource(SYMR.strings.backup_password_mismatch))
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                            LabeledCheckbox(
                                label = stringResource(SYMR.strings.backup_encrypt_auto),
                                checked = state.encryptAutoBackups,
                                onCheckedChange = viewModel::setEncryptAutoBackups,
                            )
                            Text(
                                text = stringResource(SYMR.strings.backup_encrypt_auto_summary),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
            // SY <--
        }
    }
}

@Composable
private fun Options(
    options: List<BackupOptions.Entry>,
    state: CreateBackupViewModel.State,
    model: CreateBackupViewModel,
) {
    options.forEach { option ->
        LabeledCheckbox(
            label = stringResource(option.label),
            checked = option.getter(state.options),
            onCheckedChange = {
                model.toggle(option.setter, it)
            },
            enabled = option.enabled(state.options),
        )
    }
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CreateBackupViewModel : ViewModel() {

    val state: StateFlow<CreateBackupViewModel.State>
        field = MutableStateFlow<CreateBackupViewModel.State>(State())

    fun toggle(setter: (BackupOptions, Boolean) -> BackupOptions, enabled: Boolean) {
        state.update {
            it.copy(
                options = setter(it.options, enabled),
            )
        }
    }

    // SY -->
    fun setEncrypt(encrypt: Boolean) {
        state.update { it.copy(encrypt = encrypt) }
    }

    fun setPassword(password: String) {
        state.update { it.copy(password = password) }
    }

    fun setPasswordConfirm(passwordConfirm: String) {
        state.update { it.copy(passwordConfirm = passwordConfirm) }
    }

    fun setEncryptAutoBackups(encryptAutoBackups: Boolean) {
        state.update { it.copy(encryptAutoBackups = encryptAutoBackups) }
    }

    fun initEncryptAutoBackups(context: Context) {
        if (state.value.encryptAutoBackupsInitialized) return
        state.update {
            it.copy(
                encryptAutoBackups = AutoBackupPasswordStore.isSet(context),
                encryptAutoBackupsInitialized = true,
            )
        }
    }
    // SY <--

    fun createBackup(context: Context, uri: Uri) {
        // SY -->
        // Remember (or forget) the password for automatic backups and
        // snapshots, wrapped by the device keystore (BK2-05)
        if (state.value.encrypt && state.value.encryptAutoBackups) {
            val autoPassword = state.value.password.toCharArray()
            try {
                AutoBackupPasswordStore.set(context, autoPassword)
            } finally {
                autoPassword.fill('\u0000')
            }
        } else if (state.value.encryptAutoBackupsInitialized && !state.value.encryptAutoBackups) {
            AutoBackupPasswordStore.clear(context)
        }
        // SY <--
        BackupCreateWorker.startNow(
            context,
            uri,
            state.value.options,
            // SY -->
            password = state.value.password.takeIf { state.value.encrypt }?.toCharArray(),
            // SY <--
        )
        // SY -->
        state.update { it.copy(password = "", passwordConfirm = "") }
        // SY <--
    }

    @Immutable
    data class State(
        val options: BackupOptions = BackupOptions(),
        // SY -->
        val encrypt: Boolean = false,
        val password: String = "",
        val passwordConfirm: String = "",
        val encryptAutoBackups: Boolean = false,
        val encryptAutoBackupsInitialized: Boolean = false,
        // SY <--
    ) {
        // SY -->
        val passwordValid: Boolean
            get() = !encrypt || (password.length >= 8 && password == passwordConfirm)
        // SY <--
    }
}
