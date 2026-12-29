package eu.kanade.domain.base

import android.content.Context
import eu.kanade.domain.base.BasePreferences.ExtensionInstaller
import eu.kanade.tachiyomi.util.system.hasMiuiPackageInstaller
import eu.kanade.tachiyomi.util.system.isReleaseBuildType
import eu.kanade.tachiyomi.util.system.isShizukuInstalled
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum

class ExtensionInstallerPreference(
    private val context: Context,
    preferenceStore: PreferenceStore,
) : Preference<ExtensionInstaller> {

    private val basePref = preferenceStore.getEnum(key(), defaultValue())

    override fun key() = "extension_installer"

    val entries get() = ExtensionInstaller.entries.run {
        if (context.hasMiuiPackageInstaller) {
            filter { it != ExtensionInstaller.PACKAGEINSTALLER }
        } else {
            toList()
        }
    }

    override fun defaultValue() = if (context.hasMiuiPackageInstaller) {
        ExtensionInstaller.LEGACY
    } else {
        ExtensionInstaller.PACKAGEINSTALLER
    }

    private fun check(value: ExtensionInstaller): ExtensionInstaller {
        return sanitizeExtensionInstaller(
            value = value,
            hasMiuiPackageInstaller = context.hasMiuiPackageInstaller,
            isShizukuInstalled = context.isShizukuInstalled,
            isReleaseBuild = isReleaseBuildType,
            default = defaultValue(),
        )
    }

    // P22-ONB-02: check() is a momentary environment correction (Shizuku not
    // installed yet on a restored device, MIUI installer present). It must
    // never be written back over the user's stored choice, or a restore loses
    // SHIZUKU permanently before Shizuku is even installed.
    override fun get(): ExtensionInstaller = check(basePref.get())

    override fun set(value: ExtensionInstaller) {
        basePref.set(value)
    }

    override fun isSet() = basePref.isSet()

    override fun delete() = basePref.delete()

    // Mapped through check() so a restored PRIVATE value in a stable build
    // never reaches the UI as a hidden, subtitle-less active installer.
    override fun changes() = basePref.changes().map { check(it) }

    override fun stateIn(scope: CoroutineScope) =
        changes().stateIn(scope, SharingStarted.Eagerly, get())
}

/**
 * An installer this build/device cannot offer must not stay active just
 * because a backup or sync restored it (P10-803: PRIVATE in stable builds
 * installed silently while its settings entry was hidden).
 */
internal fun sanitizeExtensionInstaller(
    value: ExtensionInstaller,
    hasMiuiPackageInstaller: Boolean,
    isShizukuInstalled: Boolean,
    isReleaseBuild: Boolean,
    default: ExtensionInstaller,
): ExtensionInstaller = when (value) {
    ExtensionInstaller.PACKAGEINSTALLER ->
        if (hasMiuiPackageInstaller) ExtensionInstaller.LEGACY else value
    ExtensionInstaller.SHIZUKU ->
        if (isShizukuInstalled) value else default
    ExtensionInstaller.PRIVATE ->
        if (isReleaseBuild) default else value
    ExtensionInstaller.LEGACY -> value
}
