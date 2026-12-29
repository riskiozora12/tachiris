package eu.kanade.tachiyomi.data.track

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class OAuthPendingFlowTest {

    private var now = 1_000_000L
    private val flows = OAuthPendingFlows(clock = { now }, ttlMillis = 60_000)

    @Test
    fun `callback without a pending flow is rejected`() {
        assertNull(flows.consume(OAuthPendingFlows.ANILIST, presentedState = null))
        assertNull(flows.consume(OAuthPendingFlows.ANILIST, presentedState = ""))
        assertNull(flows.consume(OAuthPendingFlows.ANILIST, presentedState = "anything"))
    }

    @Test
    fun `matching state is accepted exactly once`() {
        val pending = flows.begin(OAuthPendingFlows.BANGUMI, pkce = true)

        assertNotNull(pending.codeVerifier)
        assertNotNull(pending.codeChallenge)
        assertNotEquals(pending.codeVerifier, pending.codeChallenge)

        val consumed = flows.consume(OAuthPendingFlows.BANGUMI, pending.state)
        assertEquals(pending, consumed)
        // Replay of the same callback finds no pending flow.
        assertNull(flows.consume(OAuthPendingFlows.BANGUMI, pending.state))
    }

    @Test
    fun `wrong or empty state is rejected but keeps the real flow alive`() {
        val pending = flows.begin(OAuthPendingFlows.SHIKIMORI, pkce = true)

        assertNull(flows.consume(OAuthPendingFlows.SHIKIMORI, ""))
        assertNull(flows.consume(OAuthPendingFlows.SHIKIMORI, "attacker-state"))
        // The user's own callback still works afterwards.
        assertEquals(pending, flows.consume(OAuthPendingFlows.SHIKIMORI, pending.state))
    }

    @Test
    fun `provider that does not echo state still needs a pending flow`() {
        val pending = flows.begin(OAuthPendingFlows.HIKKA, pkce = false)

        assertNull(pending.codeVerifier)
        assertEquals(pending, flows.consume(OAuthPendingFlows.HIKKA, presentedState = null))
        assertNull(flows.consume(OAuthPendingFlows.HIKKA, presentedState = null))
    }

    @Test
    fun `expired flow is rejected`() {
        val pending = flows.begin(OAuthPendingFlows.GOOGLE_DRIVE, pkce = true)
        now += 60_001

        assertNull(flows.consume(OAuthPendingFlows.GOOGLE_DRIVE, pending.state))
    }

    @Test
    fun `starting a new flow replaces the old state`() {
        val first = flows.begin(OAuthPendingFlows.ANILIST, pkce = false)
        val second = flows.begin(OAuthPendingFlows.ANILIST, pkce = false)

        assertNotEquals(first.state, second.state)
        assertNull(flows.consume(OAuthPendingFlows.ANILIST, first.state))
        assertEquals(second, flows.consume(OAuthPendingFlows.ANILIST, second.state))
    }

    @Test
    fun `flows are independent per provider`() {
        val anilist = flows.begin(OAuthPendingFlows.ANILIST, pkce = false)
        flows.begin(OAuthPendingFlows.BANGUMI, pkce = true)

        assertNull(flows.consume(OAuthPendingFlows.BANGUMI, anilist.state))
        assertEquals(anilist, flows.consume(OAuthPendingFlows.ANILIST, anilist.state))
    }
}
