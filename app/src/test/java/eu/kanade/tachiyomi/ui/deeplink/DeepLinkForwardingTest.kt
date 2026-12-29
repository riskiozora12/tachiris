package eu.kanade.tachiyomi.ui.deeplink

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 *
 * P16-401 failure cases: an attacker intent aimed at DeepLinkActivity must not
 * smuggle its target/extras into MainActivity. The selector/ClipData/grant
 * flags themselves cannot exist on the fresh intent DeepLinkActivity builds;
 * these tests lock the action/extra allowlist that intent is built from.
 */
class DeepLinkForwardingTest {

    @Test
    fun `legit search actions and query survive`() {
        assertEquals(
            "android.intent.action.SEARCH",
            DeepLinkForwarding.sanitizeAction("android.intent.action.SEARCH"),
        )
        assertEquals(
            "eu.kanade.tachiyomi.SEARCH",
            DeepLinkForwarding.sanitizeAction("eu.kanade.tachiyomi.SEARCH"),
        )
        assertEquals(
            mapOf("query" to "one piece", "filter" to "all"),
            DeepLinkForwarding.filterExtras(mapOf("query" to "one piece", "filter" to "all")),
        )
        assertEquals(
            mapOf("android.intent.extra.TEXT" to "shared title"),
            DeepLinkForwarding.filterExtras(mapOf("android.intent.extra.TEXT" to "shared title")),
        )
    }

    @Test
    fun `foreign actions are dropped`() {
        // e.g. an explicit intent trying to reach VIEW/backup-restore or
        // install handling through the exported deep-link entry point.
        assertNull(DeepLinkForwarding.sanitizeAction("android.intent.action.VIEW"))
        assertNull(DeepLinkForwarding.sanitizeAction("android.intent.action.INSTALL_PACKAGE"))
        assertNull(DeepLinkForwarding.sanitizeAction(null))
    }

    @Test
    fun `internal extras are dropped`() {
        val smuggled = mapOf<String, Any?>(
            // WebViewActivity route, shortcut manga id, notification dismissal.
            "route_key" to """{"url":"https://example.invalid"}""",
            "manga" to 42L,
            "notificationId" to 7,
            "groupId" to 3,
            "query" to "kept",
        )
        assertEquals(mapOf("query" to "kept"), DeepLinkForwarding.filterExtras(smuggled))
    }

    @Test
    fun `non-string query extras are dropped instead of crashing`() {
        assertEquals(
            emptyMap<String, String>(),
            DeepLinkForwarding.filterExtras(mapOf("query" to 123, "filter" to null)),
        )
    }
}
