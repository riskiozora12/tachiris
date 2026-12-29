package eu.kanade.tachiyomi.extension

import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import io.kotest.matchers.collections.shouldContainExactly
import mihon.domain.extension.model.ExtensionStore
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class ExtensionLoaderVouchingTest {

    private fun store(url: String, key: String) = ExtensionStore(
        indexUrl = url,
        name = url,
        badgeLabel = "",
        signingKey = key,
        contact = ExtensionStore.Contact(website = "", discord = null),
        isLegacy = false,
        extensionListUrl = null,
        iconUrl = null,
    )

    @Test
    fun `a switched off store still vouches for installed extensions`() {
        val keiyoushi = store("https://keiyoushi.example/index.json", "key-a")
        val own = store("https://own.example/index.json", "key-b")

        val vouching = ExtensionLoader.storesThatVouchForInstalledExtensions(
            listOf(keiyoushi, own),
            disabledStoreUrls = setOf(keiyoushi.indexUrl),
        )

        vouching.shouldContainExactly(keiyoushi, own)
    }

    @Test
    fun `no stores means nothing vouches`() {
        ExtensionLoader.storesThatVouchForInstalledExtensions(
            emptyList(),
            disabledStoreUrls = setOf("https://gone.example/index.json"),
        ).shouldContainExactly()
    }
}
