package eu.kanade.tachiyomi.extension

import eu.kanade.tachiyomi.extension.installer.ShizukuUninstallGate
import eu.kanade.tachiyomi.extension.model.Extension
import mihon.domain.extension.model.ContentWarning
import mihon.domain.extension.model.ExtensionStore
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The silent Shizuku uninstall path must only ever receive our own store's
 * system-installed extensions, signed with that store's key.
 */
class ShizukuUninstallGateTest {

    private val ownStore = ExtensionStore(
        indexUrl = "https://raw.githubusercontent.com/riskiozora12/tachirust-extensions/repo/index.json",
        name = "TachiRust Extensions",
        badgeLabel = "TachiRust",
        signingKey = ShizukuUninstallGate.OWN_STORE_SIGNING_KEY,
        contact = ExtensionStore.Contact("", null),
        isLegacy = false,
        extensionListUrl = null,
        iconUrl = null,
    )

    private fun extension(
        store: ExtensionStore?,
        signatures: List<String>,
        isShared: Boolean = true,
    ) = Extension.NotLoaded(
        name = "Example",
        pkgName = "eu.kanade.tachiyomi.extension.all.example",
        versionName = "1.6.1",
        versionCode = 1,
        isShared = isShared,
        contentWarning = ContentWarning.MIXED,
        signatures = signatures,
        store = store,
        reason = Extension.NotLoaded.Reason.Filtered,
    )

    private fun gate(extension: Extension.Installed): Boolean =
        ShizukuUninstallGate.isEligible(extension, ownStore.indexUrl)

    @Test
    fun `own store extension signed with own key is eligible`() {
        assertTrue(gate(extension(ownStore, listOf(ShizukuUninstallGate.OWN_STORE_SIGNING_KEY))))
    }

    @Test
    fun `other store extension is not eligible`() {
        val other = ownStore.copy(
            indexUrl = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb",
            signingKey = "keiyoushi-key",
        )
        assertFalse(gate(extension(other, listOf("keiyoushi-key"))))
    }

    @Test
    fun `own store name with wrong signature is not eligible`() {
        assertFalse(gate(extension(ownStore, listOf("someone-elses-key"))))
    }

    @Test
    fun `rewritten store row vouching for an attacker key is not eligible`() {
        // S-01: the store row in the database can be rewritten by a store
        // refresh, restored backup or sync payload. The gate must compare
        // against the pinned key, not whatever the row currently claims,
        // even when the package really is signed with the claimed key.
        val poisoned = ownStore.copy(signingKey = "attacker-key")
        assertFalse(gate(extension(poisoned, listOf("attacker-key"))))
        // Case differences in the published fingerprint still match.
        val upper = ownStore.copy(
            signingKey = ShizukuUninstallGate.OWN_STORE_SIGNING_KEY.uppercase(),
        )
        assertTrue(
            gate(
                extension(
                    upper,
                    listOf(ShizukuUninstallGate.OWN_STORE_SIGNING_KEY.uppercase()),
                ),
            ),
        )
    }

    @Test
    fun `no store and private installs are not eligible`() {
        assertFalse(gate(extension(null, listOf(ShizukuUninstallGate.OWN_STORE_SIGNING_KEY))))
        assertFalse(gate(extension(ownStore, listOf(ShizukuUninstallGate.OWN_STORE_SIGNING_KEY), isShared = false)))
    }
}
