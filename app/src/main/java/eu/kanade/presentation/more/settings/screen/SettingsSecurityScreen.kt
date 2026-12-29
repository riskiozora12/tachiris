package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.fragment.app.FragmentActivity
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.ui.security.PinLock
import eu.kanade.tachiyomi.util.storage.CbzCrypto
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.authenticate
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.isAuthenticationSupported
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import mihon.app.di.appGraph
import mihon.core.navigation.BiometricTimesRoute
import mihon.core.navigation.LocalNavigator
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.roundedfilled.Visibility
import mihon.icons.materialsymbols.roundedfilled.VisibilityOff
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

@Serializable
data object SettingsSecurityScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_security

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val securityPreferences = remember { context.appGraph.securityPreferences }
        // SY -->
        val cbzCrypto = remember { context.appGraph.cbzCrypto }
        // No Firebase group: Analytics/Crashlytics were removed from this
        // build (FirebaseConfig is a no-op in every build type), so showing
        // their switches would promise a control that does nothing. The
        // preferences themselves stay for backup compatibility.
        return listOf(
            getSecurityGroup(securityPreferences, cbzCrypto),
        )
        // SY <--
    }

    @Composable
    private fun getSecurityGroup(
        securityPreferences: SecurityPreferences,
        // SY -->
        cbzCrypto: CbzCrypto,
        // SY <--
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        val authSupported = remember { context.isAuthenticationSupported() }
        val useAuthPref = securityPreferences.useAuthenticator
        val useAuth by useAuthPref.collectAsState()
        // SY -->
        val pinHash by securityPreferences.pinLockHash.collectAsState()
        // SY <--

        // SY -->
        val scope = rememberCoroutineScope()
        val isCbzPasswordSet by remember { cbzCrypto.isPasswordSetState(scope) }.collectAsState()
        val passwordProtectDownloads by securityPreferences.passwordProtectDownloads.collectAsState()
        // Sensitive security changes re-authenticate first, like the
        // biometric toggle already did (P10-202). authenticate() passes
        // when the device has no credential to check against.
        val authenticate: suspend (StringResource) -> Boolean = { titleRes ->
            (context as FragmentActivity).authenticate(title = context.stringResource(titleRes))
        }
        // SY <--

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_security),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = useAuthPref,
                    title = stringResource(MR.strings.lock_with_biometrics),
                    visible = authSupported,
                    onValueChanged = {
                        (context as FragmentActivity).authenticate(
                            title = context.stringResource(MR.strings.lock_with_biometrics),
                        )
                    },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = securityPreferences.lockAppAfter,
                    entries = LockAfterValues
                        .associateWith {
                            when (it) {
                                -1 -> stringResource(MR.strings.lock_never)
                                0 -> stringResource(MR.strings.lock_always)
                                else -> pluralStringResource(MR.plurals.lock_after_mins, count = it, it)
                            }
                        },
                    title = stringResource(MR.strings.lock_when_idle),
                    visible = (authSupported && useAuth) || pinHash.isNotEmpty(),
                    onValueChanged = {
                        (context as FragmentActivity).authenticate(
                            title = context.stringResource(MR.strings.lock_when_idle),
                        )
                    },
                ),
                // SY -->
                kotlin.run {
                    var dialogOpen by remember { mutableStateOf(false) }
                    if (dialogOpen) {
                        PinLockDialog(
                            currentHash = pinHash,
                            onDismissRequest = { dialogOpen = false },
                            onSave = { newPin ->
                                val firstPin = pinHash.isEmpty() && newPin != null
                                securityPreferences.pinLockHash.set(
                                    if (newPin == null) "" else PinLock.hash(newPin),
                                )
                                if (firstPin) {
                                    // P22 D22-3: a new PIN must not inherit a stale
                                    // biometric-era schedule (lock_never, narrow
                                    // days/times) that makes it practically never
                                    // asked, and it must lock on the next resume.
                                    securityPreferences.lockAppAfter.set(0)
                                    securityPreferences.authenticatorDays.set(0x7F)
                                    securityPreferences.authenticatorTimeRanges.set(emptySet())
                                    SecureActivityDelegate.requireUnlock = true
                                }
                                dialogOpen = false
                                scope.launch {
                                    // Setting the first PIN needs re-authentication;
                                    // changing/removing already verifies the old PIN.
                                    if (pinHash.isEmpty() && newPin != null &&
                                        !authenticate(SYMR.strings.pin_lock)
                                    ) {
                                        return@launch
                                    }
                                    securityPreferences.pinLockHash.set(
                                        if (newPin == null) "" else PinLock.hash(newPin),
                                    )
                                }
                            },
                        )
                    }
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(SYMR.strings.pin_lock),
                        subtitle = stringResource(
                            if (pinHash.isEmpty()) {
                                SYMR.strings.pin_lock_summary_off
                            } else {
                                SYMR.strings.pin_lock_summary_on
                            },
                        ),
                        onClick = { dialogOpen = true },
                    )
                },
                // SY <--
                Preference.PreferenceItem.SwitchPreference(
                    preference = securityPreferences.hideNotificationContent,
                    title = stringResource(MR.strings.hide_notification_content),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = securityPreferences.secureScreen,
                    entries = SecurityPreferences.SecureScreenMode.entries
                        .associateWith { stringResource(it.titleRes) },
                    title = stringResource(MR.strings.secure_screen),
                ),
                // SY -->
                Preference.PreferenceItem.SwitchPreference(
                    preference = securityPreferences.passwordProtectDownloads,
                    title = stringResource(SYMR.strings.password_protect_downloads),
                    subtitle = stringResource(SYMR.strings.password_protect_downloads_summary),
                    // Visible while stuck on without a password on this device
                    // (P10-204), so the state can be seen and switched off.
                    visible = isCbzPasswordSet || passwordProtectDownloads,
                    onValueChanged = {
                        if (!it) authenticate(SYMR.strings.password_protect_downloads) else true
                    },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = securityPreferences.encryptionType,
                    title = stringResource(SYMR.strings.encryption_type),
                    entries = SecurityPreferences.EncryptionType.entries
                        .associateWith { stringResource(it.titleRes) },
                    visible = passwordProtectDownloads,
                    onValueChanged = { newType ->
                        if (isEncryptionDowngrade(securityPreferences.encryptionType.get(), newType)) {
                            authenticate(SYMR.strings.encryption_type)
                        } else {
                            true
                        }
                    },
                ),
                kotlin.run {
                    var dialogOpen by remember { mutableStateOf(false) }
                    if (dialogOpen) {
                        PasswordDialog(
                            onDismissRequest = { dialogOpen = false },
                            onReturnPassword = { password ->
                                dialogOpen = false

                                cbzCrypto.deleteKeyCbz()
                                securityPreferences.cbzPassword.set(cbzCrypto.encryptCbz(password.replace("\n", "")))
                            },
                        )
                    }
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(SYMR.strings.set_cbz_zip_password),
                        onClick = {
                            scope.launch {
                                if (authenticate(SYMR.strings.set_cbz_zip_password)) {
                                    dialogOpen = true
                                }
                            }
                        },
                    )
                },
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(SYMR.strings.delete_cbz_archive_password),
                    onClick = {
                        scope.launch {
                            if (authenticate(SYMR.strings.delete_cbz_archive_password)) {
                                cbzCrypto.deleteKeyCbz()
                                securityPreferences.cbzPassword.set("")
                                // DS-1: a new password later must not silently re-enable encryption
                                securityPreferences.passwordProtectDownloads.set(false)
                            }
                        }
                    },
                    visible = isCbzPasswordSet,
                ),
                kotlin.run {
                    val navigator = LocalNavigator.current
                    val count by securityPreferences.authenticatorTimeRanges.collectAsState()
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(SYMR.strings.action_edit_biometric_lock_times),
                        subtitle = pluralStringResource(
                            SYMR.plurals.num_lock_times,
                            count.size,
                            count.size,
                        ),
                        onClick = {
                            navigator.push(BiometricTimesRoute)
                        },
                        visible = useAuth,
                    )
                },
                kotlin.run {
                    val selection by securityPreferences.authenticatorDays.collectAsState()
                    var dialogOpen by remember { mutableStateOf(false) }
                    if (dialogOpen) {
                        SetLockedDaysDialog(
                            onDismissRequest = { dialogOpen = false },
                            initialSelection = selection,
                            onDaysSelected = {
                                dialogOpen = false
                                securityPreferences.authenticatorDays.set(it)
                            },
                        )
                    }
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(SYMR.strings.biometric_lock_days),
                        subtitle = stringResource(SYMR.strings.biometric_lock_days_summary),
                        onClick = { dialogOpen = true },
                        visible = useAuth,
                    )
                },
                // SY <--
                Preference.PreferenceItem.InfoPreference(stringResource(MR.strings.secure_screen_summary)),
            ),
        )
    }

    // SY -->
    enum class DayOption(val day: Int, val stringRes: StringResource) {
        Sunday(SecureActivityDelegate.LOCK_SUNDAY, SYMR.strings.sunday),
        Monday(SecureActivityDelegate.LOCK_MONDAY, SYMR.strings.monday),
        Tuesday(SecureActivityDelegate.LOCK_TUESDAY, SYMR.strings.tuesday),
        Wednesday(SecureActivityDelegate.LOCK_WEDNESDAY, SYMR.strings.wednesday),
        Thursday(SecureActivityDelegate.LOCK_THURSDAY, SYMR.strings.thursday),
        Friday(SecureActivityDelegate.LOCK_FRIDAY, SYMR.strings.friday),
        Saturday(SecureActivityDelegate.LOCK_SATURDAY, SYMR.strings.saturday),
    }

    @Composable
    fun SetLockedDaysDialog(
        onDismissRequest: () -> Unit,
        initialSelection: Int,
        onDaysSelected: (Int) -> Unit,
    ) {
        val selected = remember(initialSelection) {
            DayOption.entries.filter { it.day and initialSelection == it.day }
                .toMutableStateList()
        }
        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = { Text(text = stringResource(SYMR.strings.biometric_lock_days)) },
            text = {
                LazyColumn {
                    DayOption.entries.forEach { day ->
                        item {
                            val isSelected = selected.contains(day)
                            val onSelectionChanged = {
                                when (!isSelected) {
                                    true -> selected.add(day)
                                    false -> selected.remove(day)
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectionChanged() },
                            ) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { onSelectionChanged() },
                                )
                                Text(
                                    text = stringResource(day.stringRes),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(start = 12.dp),
                                )
                            }
                        }
                    }
                }
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = true,
            ),
            confirmButton = {
                TextButton(
                    onClick = {
                        onDaysSelected(
                            selected.fold(0) { i, day ->
                                i or day.day
                            },
                        )
                    },
                ) {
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

    // SY -->
    @Composable
    fun PinLockDialog(
        currentHash: String,
        onDismissRequest: () -> Unit,
        onSave: (String?) -> Unit,
    ) {
        var current by remember { mutableStateOf("") }
        var newPin by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        val pinField: @Composable (String, String, (String) -> Unit) -> Unit = { label, value, onChange ->
            TextField(
                value = value,
                onValueChange = { onChange(it.filter { c -> c.isDigit() }.take(8)) },
                maxLines = 1,
                label = { Text(text = label) },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Done,
                ),
                visualTransformation = PasswordVisualTransformation(),
            )
        }
        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = { Text(text = stringResource(SYMR.strings.pin_lock)) },
            text = {
                androidx.compose.foundation.layout.Column(
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                ) {
                    if (currentHash.isNotEmpty()) {
                        pinField(stringResource(SYMR.strings.pin_current), current) { current = it }
                    }
                    pinField(stringResource(SYMR.strings.pin_new), newPin) { newPin = it }
                    pinField(stringResource(SYMR.strings.pin_confirm), confirm) { confirm = it }
                    error?.let {
                        Text(
                            text = stringResource(
                                when (it) {
                                    "short" -> SYMR.strings.pin_too_short
                                    "mismatch" -> SYMR.strings.pin_mismatch
                                    else -> SYMR.strings.pin_wrong
                                },
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        error = when {
                            currentHash.isNotEmpty() && !PinLock.verify(current, currentHash) ->
                                "wrong"
                            !PinLock.isValidPin(newPin) -> "short"
                            newPin != confirm -> "mismatch"
                            else -> null
                        }
                        if (error == null) onSave(newPin)
                    },
                ) {
                    Text(
                        text = stringResource(
                            if (currentHash.isEmpty()) SYMR.strings.pin_set else SYMR.strings.pin_change,
                        ),
                    )
                }
            },
            dismissButton = {
                Row {
                    if (currentHash.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                if (PinLock.verify(current, currentHash)) {
                                    onSave(null)
                                } else {
                                    error = "wrong"
                                }
                            },
                        ) {
                            Text(text = stringResource(SYMR.strings.pin_remove))
                        }
                    }
                    TextButton(onClick = onDismissRequest) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                }
            },
        )
    }
    // SY <--

    @Composable
    fun PasswordDialog(
        onDismissRequest: () -> Unit,
        onReturnPassword: (String) -> Unit,
    ) {
        var password by remember { mutableStateOf("") }
        var confirmPassword by remember { mutableStateOf("") }
        var passwordVisibility by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = onDismissRequest,

            title = { Text(text = stringResource(SYMR.strings.cbz_archive_password)) },
            text = {
                Column {
                    TextField(
                        value = password,
                        onValueChange = { password = it },

                        maxLines = 1,
                        placeholder = { Text(text = stringResource(MR.strings.password)) },
                        label = { Text(text = stringResource(MR.strings.password)) },
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    passwordVisibility = !passwordVisibility
                                },
                            ) {
                                Icon(
                                    imageVector = if (passwordVisibility) {
                                        MaterialSymbols.RoundedFilled.Visibility
                                    } else {
                                        MaterialSymbols.RoundedFilled.VisibilityOff
                                    },
                                    contentDescription = null,
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { onReturnPassword(password) },
                        ),
                        modifier = Modifier.onKeyEvent {
                            if (it.key == Key.Enter) {
                                return@onKeyEvent true
                            }
                            false
                        },
                        visualTransformation = if (passwordVisibility) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                    )
                    TextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it },
                        maxLines = 1,
                        label = { Text(text = stringResource(MR.strings.password)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = if (passwordVisibility) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                    )
                }
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = true,
            ),
            confirmButton = {
                TextButton(
                    enabled = password.isNotEmpty() && password == confirmPassword,
                    onClick = {
                        onReturnPassword(password)
                    },
                ) {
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
}

private val LockAfterValues = listOf(
    0, // Always
    1,
    2,
    5,
    10,
    -1, // Never
)

// SY -->
internal fun encryptionStrength(type: SecurityPreferences.EncryptionType): Int = when (type) {
    SecurityPreferences.EncryptionType.AES_256 -> 3
    SecurityPreferences.EncryptionType.AES_128 -> 2
    SecurityPreferences.EncryptionType.ZIP_STANDARD -> 1
}

internal fun isEncryptionDowngrade(
    current: SecurityPreferences.EncryptionType,
    new: SecurityPreferences.EncryptionType,
): Boolean = encryptionStrength(new) < encryptionStrength(current)
// SY <--
