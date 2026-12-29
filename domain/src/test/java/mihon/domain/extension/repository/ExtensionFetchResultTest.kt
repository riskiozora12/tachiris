package mihon.domain.extension.repository

import io.kotest.matchers.shouldBe
import mihon.domain.extension.model.ExtensionStore
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class ExtensionFetchResultTest {

    private val store = ExtensionStore(
        indexUrl = "https://example.com/index.json",
        name = "Example",
        badgeLabel = "Example",
        signingKey = "key",
        contact = ExtensionStore.Contact(website = "https://example.com", discord = null),
        isLegacy = false,
        extensionListUrl = null,
        iconUrl = null,
    )

    @Test
    fun `a dead store with no listings is all failed not empty`() {
        ExtensionFetchResult(emptyList(), listOf(store)).allFailed shouldBe true
    }

    @Test
    fun `no stores and no listings is not a failure`() {
        ExtensionFetchResult(emptyList(), emptyList()).allFailed shouldBe false
    }
}
