package eu.kanade.tachiyomi.extension.installer

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class InstallFallbackGateTest {

    @Test
    fun `missing unknown-apps grant asks for permission instead of failing silently`() {
        InstallFallbackGate.beforeInstall(
            requiresSystemPermission = true,
            canRequestPackageInstalls = false,
        ) shouldBe InstallFallbackGate.Action.REQUEST_INSTALL_PERMISSION
    }

    @Test
    fun `granted permission proceeds`() {
        InstallFallbackGate.beforeInstall(
            requiresSystemPermission = true,
            canRequestPackageInstalls = true,
        ) shouldBe InstallFallbackGate.Action.PROCEED
    }

    @Test
    fun `shizuku and private paths do not need the grant`() {
        InstallFallbackGate.beforeInstall(
            requiresSystemPermission = false,
            canRequestPackageInstalls = false,
        ) shouldBe InstallFallbackGate.Action.PROCEED
    }

    @Test
    fun `installer failure falls back once to the system prompt`() {
        InstallFallbackGate.afterFailure(alreadyFellBack = false, userAborted = false) shouldBe
            InstallFallbackGate.Action.FALLBACK_TO_LEGACY
    }

    @Test
    fun `fallback failure surfaces a message instead of looping`() {
        InstallFallbackGate.afterFailure(alreadyFellBack = true, userAborted = false) shouldBe
            InstallFallbackGate.Action.FAIL_WITH_MESSAGE
    }

    @Test
    fun `user abort is not retried`() {
        InstallFallbackGate.afterFailure(alreadyFellBack = false, userAborted = true) shouldBe
            InstallFallbackGate.Action.USER_ABORTED
    }
}
