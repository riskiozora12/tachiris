package eu.kanade.tachiyomi.extension

import eu.kanade.tachiyomi.extension.installer.ShizukuEntryGate
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class ShizukuEntryGateTest {

    @Test
    fun `live shell installs via shizuku`() {
        ShizukuEntryGate.decide(shellAvailable = true) shouldBe
            ShizukuEntryGate.Action.INSTALL_VIA_SHIZUKU
    }

    @Test
    fun `dead shell falls back instead of deleting the apk`() {
        ShizukuEntryGate.decide(shellAvailable = false) shouldBe
            ShizukuEntryGate.Action.FALLBACK_TO_SYSTEM_INSTALLER
    }
}
