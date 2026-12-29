package eu.kanade.tachiyomi.extension

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * P13-601/P13-604: a built-in store is only "already there" when the URL is
 * really that store's GitHub repo (exact host + owner/repo path), and a
 * seeded-off store stays off across process death during seeding.
 */
class BuiltInStoreMatcherTest {

    private val own = BuiltInStoreMatcher.OWN_STORE_INDEX_URL
    private val keiyoushi = BuiltInStoreMatcher.KEIYOUSHI_STORE_INDEX_URL
    private val komikku = BuiltInStoreMatcher.KOMIKKU_STORE_INDEX_URL

    @Test
    fun `canonical and genuine alternate addresses match`() {
        assertTrue(BuiltInStoreMatcher.isSameBuiltInStore(own, own))
        assertTrue(
            BuiltInStoreMatcher.isSameBuiltInStore(
                keiyoushi,
                "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json",
            ),
        )
        assertTrue(
            BuiltInStoreMatcher.isSameBuiltInStore(
                keiyoushi,
                "https://github.com/keiyoushi/extensions/raw/repo/index.pb",
            ),
        )
        // Legacy Komikku repo addresses the old substring markers accepted.
        assertTrue(
            BuiltInStoreMatcher.isSameBuiltInStore(
                komikku,
                "https://raw.githubusercontent.com/yuzono/manga-repo/repo/index.pb",
            ),
        )
        assertTrue(
            BuiltInStoreMatcher.isSameBuiltInStore(
                komikku,
                "https://raw.githubusercontent.com/cuong-tran/manga-repo/repo/index.pb",
            ),
        )
        // GitHub owner/repo names are case-insensitive; nobody else can own them.
        assertTrue(
            BuiltInStoreMatcher.isSameBuiltInStore(
                own,
                "https://raw.githubusercontent.com/Riskiozora12/TachiRust-Extensions/repo/index.json",
            ),
        )
    }

    @Test
    fun `foreign host carrying the marker path does not match`() {
        assertFalse(
            BuiltInStoreMatcher.isSameBuiltInStore(
                own,
                "https://evil.example/riskiozora12/tachirust-extensions/repo.json",
            ),
        )
        assertFalse(
            BuiltInStoreMatcher.isSameBuiltInStore(
                own,
                "https://raw.githubusercontent.com.evil.example/riskiozora12/tachirust-extensions/repo/index.json",
            ),
        )
        assertFalse(
            BuiltInStoreMatcher.isSameBuiltInStore(
                own,
                "https://raw.githubusercontent.com@evil.example/riskiozora12/tachirust-extensions/repo/index.json",
            ),
        )
        assertFalse(
            BuiltInStoreMatcher.isSameBuiltInStore(
                keiyoushi,
                "https://cdn.example/keiyoushi/extensions/repo/index.pb",
            ),
        )
    }

    @Test
    fun `lookalike owner repo or nested path does not match`() {
        assertFalse(
            BuiltInStoreMatcher.isSameBuiltInStore(
                own,
                "https://raw.githubusercontent.com/riskiozora12-evil/tachirust-extensions/repo/index.json",
            ),
        )
        assertFalse(
            BuiltInStoreMatcher.isSameBuiltInStore(
                own,
                "https://raw.githubusercontent.com/riskiozora12/tachirust-extensions-evil/repo/index.json",
            ),
        )
        assertFalse(
            BuiltInStoreMatcher.isSameBuiltInStore(
                own,
                "https://raw.githubusercontent.com/someone/riskiozora12/tachirust-extensions/index.json",
            ),
        )
        assertFalse(
            BuiltInStoreMatcher.isSameBuiltInStore(
                own,
                "https://raw.githubusercontent.com/riskiozora12/tachirust-extensions",
            ),
        )
    }

    @Test
    fun `scheme encoding and traversal tricks do not match`() {
        assertFalse(
            BuiltInStoreMatcher.isSameBuiltInStore(
                own,
                "http://raw.githubusercontent.com/riskiozora12/tachirust-extensions/repo/index.json",
            ),
        )
        assertFalse(
            BuiltInStoreMatcher.isSameBuiltInStore(
                own,
                "https://raw.githubusercontent.com/%72iskiozora12/tachirust-extensions/repo/index.json",
            ),
        )
        assertFalse(
            BuiltInStoreMatcher.isSameBuiltInStore(
                own,
                "https://raw.githubusercontent.com/riskiozora12/../riskiozora12/tachirust-extensions/index.json",
            ),
        )
        assertFalse(BuiltInStoreMatcher.isSameBuiltInStore(own, "not a url"))
        assertFalse(BuiltInStoreMatcher.isSameBuiltInStore(own, ""))
        assertFalse(
            BuiltInStoreMatcher.isSameBuiltInStore(
                "https://example.com/store/index.json",
                "https://example.com/store/index.json/extra",
            ),
        )
    }

    @Test
    fun `one built-in never matches another built-in`() {
        assertFalse(BuiltInStoreMatcher.isSameBuiltInStore(own, keiyoushi))
        assertFalse(BuiltInStoreMatcher.isSameBuiltInStore(keiyoushi, komikku))
        assertFalse(BuiltInStoreMatcher.isSameBuiltInStore(komikku, own))
    }

    @Test
    fun `seeded-off urls are disabled before insert and enforced while seeding is pending`() {
        val storedAlternate = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json"
        // Before any insert the canonical URL is already switched off, so a
        // process death after the DB insert cannot leave the store on.
        assertEquals(
            setOf(keiyoushi),
            BuiltInStoreMatcher.urlsToDisableBeforeInsert(keiyoushi, emptyList()),
        )
        // Death after insert under a redirected address: next launch seeding
        // is still pending, so the stored address is enforced off too.
        assertEquals(
            setOf(keiyoushi, storedAlternate),
            BuiltInStoreMatcher.urlsToEnforceDisabled(keiyoushi, listOf(storedAlternate), seedingPending = true),
        )
        // Once seeding finished, the user's own toggle wins: nothing enforced.
        assertEquals(
            emptySet<String>(),
            BuiltInStoreMatcher.urlsToEnforceDisabled(keiyoushi, listOf(storedAlternate), seedingPending = false),
        )
    }

    @Test
    fun `enforcing off never touches foreign or other stores`() {
        val foreign = "https://evil.example/keiyoushi/extensions/repo/index.pb"
        assertEquals(
            setOf(keiyoushi),
            BuiltInStoreMatcher.urlsToEnforceDisabled(
                keiyoushi,
                listOf(foreign, own, komikku),
                seedingPending = true,
            ),
        )
    }
}
