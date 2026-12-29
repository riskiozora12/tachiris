package eu.kanade.presentation.more.settings.screen.browse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class StoreDeeplinkAudit19Test {

    @Test
    fun `P19-303 userinfo disguise is rejected`() {
        assertNull(normalizeStoreDeeplinkUrl("https://raw.githubusercontent.com@evil.example/repo.json"))
    }

    @Test
    fun `P19-303 bidi and newline are rejected`() {
        assertNull(normalizeStoreDeeplinkUrl("https://example.com/\u202Erepo.json"))
        assertNull(normalizeStoreDeeplinkUrl("https://example.com/repo.json\nhttps://evil.example"))
    }

    @Test
    fun `P19-303 normal url is normalized`() {
        assertEquals(
            "https://example.com/repo.json",
            normalizeStoreDeeplinkUrl("https://EXAMPLE.com/repo.json"),
        )
    }

    @Test
    fun `P19-303 non-http scheme is rejected`() {
        assertNull(normalizeStoreDeeplinkUrl("file:///etc/passwd"))
    }
}
