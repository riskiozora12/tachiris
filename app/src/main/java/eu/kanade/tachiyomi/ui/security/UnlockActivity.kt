package eu.kanade.tachiyomi.ui.security

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.isAuthenticationSupported
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.startAuthentication
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.coroutines.delay
import logcat.LogPriority
import mihon.app.di.appGraph
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * App lock screen: biometric prompt and/or PIN pad, whichever the user set.
 */
class UnlockActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val securityPreferences = appGraph.securityPreferences
        val pinHash = securityPreferences.pinLockHash.get()
        val useBiometric = securityPreferences.useAuthenticator.get() && isAuthenticationSupported()

        if (pinHash.isEmpty()) {
            startBiometric()
            return
        }

        setComposeContent {
            BackHandler { finishAffinity() }
            PinPad(
                lockoutUntil = securityPreferences.pinLockoutUntil.get(),
                onPinEntered = { pin ->
                    if (PinLock.verify(pin, pinHash)) {
                        securityPreferences.pinLockoutUntil.set(0)
                        SecureActivityDelegate.unlock()
                        finish()
                        true
                    } else {
                        false
                    }
                },
                onLockout = {
                    securityPreferences.pinLockoutUntil.set(System.currentTimeMillis() + 30_000)
                },
                onBiometric = if (useBiometric) {
                    { startBiometric(fromPinPad = true) }
                } else {
                    null
                },
            )
        }
        if (useBiometric) startBiometric(fromPinPad = true)
    }

    private fun startBiometric(fromPinPad: Boolean = false) {
        startAuthentication(
            stringResource(MR.strings.unlock_app_title, stringResource(MR.strings.app_name)),
            confirmationRequired = false,
            callback = object : AuthenticatorUtil.AuthenticationCallback() {
                override fun onAuthenticationError(
                    activity: FragmentActivity?,
                    errorCode: Int,
                    errString: CharSequence,
                ) {
                    super.onAuthenticationError(activity, errorCode, errString)
                    logcat(LogPriority.ERROR) { errString.toString() }
                    // With a PIN pad behind it, cancelling biometrics just
                    // returns to the pad instead of closing the app.
                    if (!fromPinPad) finishAffinity()
                }

                override fun onAuthenticationSucceeded(
                    activity: FragmentActivity?,
                    result: BiometricPrompt.AuthenticationResult,
                ) {
                    super.onAuthenticationSucceeded(activity, result)
                    SecureActivityDelegate.unlock()
                    finish()
                }
            },
        )
    }
}

// SY -->
@Composable
private fun PinPad(
    lockoutUntil: Long,
    onPinEntered: (String) -> Boolean,
    onLockout: () -> Unit,
    onBiometric: (() -> Unit)?,
) {
    var pin by remember { mutableStateOf("") }
    var wrongTries by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var lockedUntil by remember { mutableLongStateOf(lockoutUntil) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(lockedUntil) {
        while (System.currentTimeMillis() < lockedUntil) {
            now = System.currentTimeMillis()
            delay(500)
        }
        now = System.currentTimeMillis()
    }
    val lockedSeconds = ((lockedUntil - now) / 1000).coerceAtLeast(0)

    fun submit() {
        if (lockedSeconds > 0 || pin.isEmpty()) return
        if (onPinEntered(pin)) return
        pin = ""
        wrongTries++
        if (wrongTries >= 5) {
            wrongTries = 0
            onLockout()
            lockedUntil = System.currentTimeMillis() + 30_000
            error = null
        } else {
            error = "wrong"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            // Opaque: the wallpaper photo must not show on the lock screen,
            // and PIN digits must stay readable over a bright photo (T7-02).
            // The theme background is translucent when a wallpaper is on.
            .background(MaterialTheme.colorScheme.background.copy(alpha = 1f))
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(SYMR.strings.pin_enter),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = "●".repeat(pin.length).ifEmpty { " " },
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(vertical = 16.dp),
        )
        when {
            lockedSeconds > 0 -> Text(
                text = stringResource(SYMR.strings.pin_locked_out, lockedSeconds.toInt()),
                color = MaterialTheme.colorScheme.error,
            )
            error != null -> Text(
                text = stringResource(SYMR.strings.pin_wrong),
                color = MaterialTheme.colorScheme.error,
            )
            else -> Text(text = " ")
        }
        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("⌫", "0", "OK"),
        )
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { key ->
                    OutlinedButton(
                        onClick = {
                            when (key) {
                                "⌫" -> pin = pin.dropLast(1)
                                "OK" -> submit()
                                else -> if (pin.length < 8) {
                                    pin += key
                                    error = null
                                }
                            }
                        },
                        modifier = Modifier
                            .size(72.dp)
                            .padding(vertical = 4.dp),
                        // P18-T02: opaque surface over the wallpaper.
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    ) {
                        Text(text = key, style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
        }
        if (onBiometric != null) {
            Button(
                onClick = onBiometric,
                modifier = Modifier.padding(top = 16.dp),
            ) {
                Text(text = stringResource(MR.strings.lock_with_biometrics))
            }
        }
    }
}
// SY <--
