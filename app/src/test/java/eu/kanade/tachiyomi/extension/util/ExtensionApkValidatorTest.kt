package eu.kanade.tachiyomi.extension.util

import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.ui.browse.extension.visibleUntrustedPkgNames
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionUiModel
import mihon.domain.extension.model.ContentWarning
import mihon.domain.extension.model.ExtensionStore
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class ExtensionApkValidatorTest {

    private fun rejection(
        listingPkgName: String = "eu.kanade.tachiyomi.extension.en.example",
        listingVersionCode: Long = 12,
        listingContentWarning: ContentWarning = ContentWarning.SAFE,
        storeSigningKey: String = "store-key",
        apkPkgName: String? = "eu.kanade.tachiyomi.extension.en.example",
        apkVersionCode: Long = 12,
        apkContentWarning: ContentWarning? = ContentWarning.SAFE,
        apkSignatures: List<String> = listOf("store-key"),
    ) = ExtensionApkValidator.rejection(
        listingPkgName = listingPkgName,
        listingVersionCode = listingVersionCode,
        listingContentWarning = listingContentWarning,
        storeSigningKey = storeSigningKey,
        apkPkgName = apkPkgName,
        apkVersionCode = apkVersionCode,
        apkContentWarning = apkContentWarning,
        apkSignatures = apkSignatures,
    )

    @Test
    fun `apk matching the listing is accepted`() {
        rejection() shouldBe null
        rejection(
            listingContentWarning = ContentWarning.MIXED,
            apkContentWarning = ContentWarning.MIXED,
        ) shouldBe null
    }

    @Test
    fun `apk signed with another key is rejected`() {
        rejection(apkSignatures = listOf("other-key")) shouldNotBe null
        rejection(apkSignatures = emptyList()) shouldNotBe null
    }

    @Test
    fun `apk for another package is rejected even with the store key`() {
        rejection(apkPkgName = "eu.kanade.tachiyomi.extension.en.other") shouldNotBe null
        rejection(apkPkgName = null) shouldNotBe null
    }

    @Test
    fun `apk with another version code is rejected`() {
        rejection(apkVersionCode = 11) shouldNotBe null
        rejection(apkVersionCode = 13) shouldNotBe null
    }

    @Test
    fun `apk whose manifest warning differs from the listing is rejected`() {
        // Listed safe, actually mixed/nsfw: the filter bypass from the audit
        rejection(apkContentWarning = ContentWarning.MIXED) shouldNotBe null
        rejection(apkContentWarning = ContentWarning.NSFW) shouldNotBe null
        rejection(
            listingContentWarning = ContentWarning.MIXED,
            apkContentWarning = ContentWarning.SAFE,
        ) shouldNotBe null
        rejection(apkContentWarning = null) shouldNotBe null
    }

    @Test
    fun `available rows keep the real package name and unique ui keys`() {
        // Regression: splitting a listing per source used to mutate pkgName
        // to "<pkg>-<sourceId>", and the installer validator then rejected
        // the real APK for not matching the mutated listing.
        val store = ExtensionStore(
            indexUrl = "https://example.org/index.json",
            name = "Store",
            badgeLabel = "Store",
            signingKey = "store-key",
            contact = ExtensionStore.Contact(website = "https://example.org", discord = null),
            isLegacy = false,
            extensionListUrl = null,
            iconUrl = null,
        )
        fun available(sourceId: Long) = Extension.Available(
            name = "MangaDex",
            pkgName = "eu.kanade.tachiyomi.extension.all.mangadextr",
            versionName = "1.6.2",
            versionCode = 2,
            libVersion = 1.6,
            lang = "all",
            contentWarning = ContentWarning.MIXED,
            sources = listOf(
                Extension.Available.Source(
                    id = sourceId,
                    lang = "all",
                    name = "MangaDex",
                    baseUrl = "https://mangadex.org",
                ),
            ),
            apkUrl = "https://example.org/mangadex.apk",
            iconUrl = "https://example.org/icon.png",
            store = store,
        )
        val first = available(3316094045957296703)
        val second = available(42)
        first.pkgName shouldBe "eu.kanade.tachiyomi.extension.all.mangadextr"
        rejection(
            listingPkgName = first.pkgName,
            listingVersionCode = 2,
            listingContentWarning = ContentWarning.MIXED,
            apkPkgName = "eu.kanade.tachiyomi.extension.all.mangadextr",
            apkVersionCode = 2,
            apkContentWarning = ContentWarning.MIXED,
        ) shouldBe null
        // A genuinely different package is still rejected.
        rejection(
            listingPkgName = first.pkgName,
            apkPkgName = "eu.kanade.tachiyomi.extension.all.other",
        ) shouldNotBe null
        ExtensionUiModel.Item(first, eu.kanade.tachiyomi.extension.model.InstallStep.Idle).key shouldNotBe
            ExtensionUiModel.Item(second, eu.kanade.tachiyomi.extension.model.InstallStep.Idle).key
    }

    private fun notLoaded(pkgName: String, untrusted: Boolean) = Extension.NotLoaded(
        name = pkgName,
        pkgName = pkgName,
        versionName = "1.6.1",
        versionCode = 1,
        isShared = false,
        contentWarning = ContentWarning.SAFE,
        signatures = listOf("key"),
        reason = if (untrusted) {
            Extension.NotLoaded.Reason.Untrusted("key")
        } else {
            Extension.NotLoaded.Reason.Filtered
        },
    )

    @Test
    fun `trust all only covers visible untrusted extensions`() {
        val all = listOf(
            notLoaded("pkg.visible", untrusted = true),
            notLoaded("pkg.filtered", untrusted = true),
            notLoaded("pkg.hidden", untrusted = true),
            notLoaded("pkg.loaded-reason", untrusted = false),
        )
        val predicate: (Extension) -> Boolean = { it.pkgName != "pkg.filtered" }

        visibleUntrustedPkgNames(all, predicate, hidden = setOf("pkg.hidden"), showHidden = false) shouldBe
            setOf("pkg.visible")
        // Hidden ones count only while the hidden section is shown
        visibleUntrustedPkgNames(all, predicate, hidden = setOf("pkg.hidden"), showHidden = true) shouldBe
            setOf("pkg.visible", "pkg.hidden")
        visibleUntrustedPkgNames(emptyList(), predicate, hidden = emptySet(), showHidden = false) shouldBe
            emptySet()
    }
}
