package mihon.domain.extension.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class ContentWarningTest {

    @Test
    fun `manifest values map to their warning`() {
        ContentWarning.fromManifestValue(0) shouldBe ContentWarning.SAFE
        ContentWarning.fromManifestValue(1) shouldBe ContentWarning.MIXED
        ContentWarning.fromManifestValue(2) shouldBe ContentWarning.NSFW
    }

    @Test
    fun `missing or unknown manifest value is never safe`() {
        ContentWarning.fromManifestValue(null) shouldBe ContentWarning.MIXED
        ContentWarning.fromManifestValue(3) shouldBe ContentWarning.MIXED
        ContentWarning.fromManifestValue(-1) shouldBe ContentWarning.MIXED
    }

    @Test
    fun `legacy mixed flag is not shown as safe`() {
        ContentWarning.fromLegacyNsfwFlag(0) shouldBe ContentWarning.SAFE
        ContentWarning.fromLegacyNsfwFlag(1) shouldBe ContentWarning.NSFW
        ContentWarning.fromLegacyNsfwFlag(2) shouldBe ContentWarning.MIXED
        ContentWarning.fromLegacyNsfwFlag(99) shouldBe ContentWarning.MIXED
        ContentWarning.fromLegacyNsfwFlag(-1) shouldBe ContentWarning.MIXED
    }

    private fun store(
        indexUrl: String = "https://example.com/index.json",
        signingKey: String = "key-a",
    ) = ExtensionStore(
        indexUrl = indexUrl,
        name = "Store",
        badgeLabel = "Store",
        signingKey = signingKey,
        contact = ExtensionStore.Contact(website = "https://example.com", discord = null),
        isLegacy = false,
        extensionListUrl = null,
        iconUrl = null,
    )

    @Test
    fun `refresh with same key and url is accepted`() {
        store().refreshRejection(store()) shouldBe null
    }

    @Test
    fun `refresh that swaps the signing key is rejected`() {
        store().refreshRejection(store(signingKey = "key-b")) shouldBe "signing key changed"
    }

    @Test
    fun `refresh that moves the index url is rejected`() {
        store().refreshRejection(store(indexUrl = "https://evil.example/index.json")) shouldBe
            "index URL changed"
    }

    @Test
    fun `first fetch fills a migrated store without a key`() {
        store(signingKey = ExtensionStore.NO_SIGNING_KEY)
            .refreshRejection(store(signingKey = "key-a")) shouldBe null
    }
}
