package eu.kanade.tachiyomi.extension

import eu.kanade.tachiyomi.extension.model.Extension
import io.kotest.matchers.shouldBe
import mihon.domain.extension.model.ContentWarning
import mihon.domain.extension.model.ExtensionStore
import org.junit.jupiter.api.Test

class ExtensionUpdateStaleSnapshotTest {

    private val store = ExtensionStore(
        indexUrl = "https://example.com/index.json",
        name = "Example",
        badgeLabel = "Example",
        signingKey = "store-key",
        contact = ExtensionStore.Contact("", null),
        isLegacy = false,
        extensionListUrl = null,
        iconUrl = null,
    )

    private fun installed(versionCode: Long) = Extension.NotLoaded(
        name = "Example",
        pkgName = "eu.kanade.tachiyomi.extension.all.example",
        versionName = "1.0.$versionCode",
        versionCode = versionCode,
        isShared = true,
        contentWarning = ContentWarning.MIXED,
        signatures = listOf("store-key"),
        store = store,
        reason = Extension.NotLoaded.Reason.Filtered,
    )

    private fun available(versionCode: Long) = Extension.Available(
        name = "Example",
        pkgName = "eu.kanade.tachiyomi.extension.all.example",
        versionName = "1.0.$versionCode",
        versionCode = versionCode,
        libVersion = 1.6,
        lang = "all",
        contentWarning = ContentWarning.MIXED,
        sources = emptyList(),
        apkUrl = "https://example.com/example.apk",
        iconUrl = "",
        store = store,
    )

    @Test
    fun `update resolves against the currently installed extension`() {
        val update = available(versionCode = 2)
        ExtensionManager.resolveExtensionUpdate(
            snapshot = installed(versionCode = 1),
            currentInstalled = listOf(installed(versionCode = 1)),
            available = listOf(update),
        ) shouldBe update
    }

    @Test
    fun `uninstalled extension is not reinstalled from a stale snapshot`() {
        // P12-701: the user uninstalled it after the update list was built.
        ExtensionManager.resolveExtensionUpdate(
            snapshot = installed(versionCode = 1),
            currentInstalled = emptyList(),
            available = listOf(available(versionCode = 2)),
        ) shouldBe null
    }

    @Test
    fun `already updated extension has no update from a stale snapshot`() {
        ExtensionManager.resolveExtensionUpdate(
            snapshot = installed(versionCode = 1),
            currentInstalled = listOf(installed(versionCode = 2)),
            available = listOf(available(versionCode = 2)),
        ) shouldBe null
    }

    @Test
    fun `missing listing resolves to no update instead of throwing`() {
        ExtensionManager.resolveExtensionUpdate(
            snapshot = installed(versionCode = 1),
            currentInstalled = listOf(installed(versionCode = 1)),
            available = emptyList(),
        ) shouldBe null
    }
}
