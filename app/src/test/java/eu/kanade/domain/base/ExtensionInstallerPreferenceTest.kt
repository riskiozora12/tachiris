package eu.kanade.domain.base

import eu.kanade.domain.base.BasePreferences.ExtensionInstaller
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ExtensionInstallerPreferenceTest {

    private fun sanitize(
        value: ExtensionInstaller,
        hasMiui: Boolean = false,
        shizuku: Boolean = true,
        release: Boolean = false,
    ) = sanitizeExtensionInstaller(
        value = value,
        hasMiuiPackageInstaller = hasMiui,
        isShizukuInstalled = shizuku,
        isReleaseBuild = release,
        default = ExtensionInstaller.PACKAGEINSTALLER,
    )

    @Test
    fun `private installer restored into a stable build falls back`() {
        // P10-803: PRIVATE stayed active and hidden in stable builds.
        sanitize(ExtensionInstaller.PRIVATE, release = true) shouldBe
            ExtensionInstaller.PACKAGEINSTALLER
    }

    @Test
    fun `private installer stays available outside stable builds`() {
        sanitize(ExtensionInstaller.PRIVATE, release = false) shouldBe
            ExtensionInstaller.PRIVATE
    }

    @Test
    fun `existing device fallbacks still apply`() {
        sanitize(ExtensionInstaller.PACKAGEINSTALLER, hasMiui = true) shouldBe
            ExtensionInstaller.LEGACY
        sanitize(ExtensionInstaller.SHIZUKU, shizuku = false) shouldBe
            ExtensionInstaller.PACKAGEINSTALLER
        sanitize(ExtensionInstaller.SHIZUKU, shizuku = true) shouldBe
            ExtensionInstaller.SHIZUKU
        sanitize(ExtensionInstaller.LEGACY, release = true) shouldBe
            ExtensionInstaller.LEGACY
    }
}
