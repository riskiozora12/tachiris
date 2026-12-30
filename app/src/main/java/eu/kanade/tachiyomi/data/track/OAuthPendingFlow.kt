package eu.kanade.tachiyomi.data.track

import eu.kanade.tachiyomi.util.PkceUtil
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * SY-specific file
 *
 * One in-flight OAuth login per provider, started by the user tapping
 * "login" in settings. A deep-link callback is only honoured while a
 * matching flow is pending: without this, any web page or other app could
 * fire `mihon://anilist-auth#access_token=...` (or an empty callback) at
 * the exported login activity and log the user into an attacker's account
 * or force-logout the current one.
 *
 * Providers that echo the `state` parameter back must echo it exactly.
 * Providers that do not echo it (their callback carries no state at all)
 * are still gated on a pending, unexpired, one-time flow, so an
 * unsolicited callback is ignored; the residual risk is only an attacker
 * callback racing the user's own login inside the TTL window.
 *
 * In-memory only, like the existing Comick/MangaBaka state: if the process
 * dies while the browser is open the callback is rejected and the user
 * taps login again. Failing closed is the point.
 */
class OAuthPendingFlows(
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
) {
    data class Pending(
        val state: String,
        val codeVerifier: String?,
        val codeChallenge: String?,
        val startedAtMillis: Long,
    )

    private val pending = mutableMapOf<String, Pending>()

    @Synchronized
    fun begin(provider: String, pkce: Boolean): Pending {
        val codes = if (pkce) PkceUtil.generateS256Codes() else null
        val flow = Pending(
            state = randomState(),
            codeVerifier = codes?.codeVerifier,
            codeChallenge = codes?.codeChallenge,
            startedAtMillis = clock(),
        )
        pending[provider] = flow
        return flow
    }

    /**
     * Returns and clears the pending flow if [presentedState] is acceptable:
     * either absent (provider does not echo state) or an exact match.
     * A presented-but-wrong state (including empty) rejects the callback
     * without clearing the flow, so a stray/attack callback cannot cancel
     * the user's real login that is still in flight.
     */
    @Synchronized
    fun consume(provider: String, presentedState: String?): Pending? {
        val flow = pending[provider] ?: return null
        if (clock() - flow.startedAtMillis > ttlMillis) {
            pending.remove(provider)
            return null
        }
        if (presentedState != null && !constantTimeEquals(presentedState, flow.state)) {
            return null
        }
        pending.remove(provider)
        return flow
    }

    @Synchronized
    fun cancel(provider: String) {
        pending.remove(provider)
    }

    private fun randomState(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    companion object {
        const val DEFAULT_TTL_MILLIS: Long = 10 * 60 * 1000L

        const val ANILIST = "anilist"
        const val BANGUMI = "bangumi"
        const val SHIKIMORI = "shikimori"
        const val HIKKA = "hikka"
        const val GOOGLE_DRIVE = "google_drive"
        const val MYANIMELIST = "myanimelist"
    }
}

/** Process-wide store shared by the auth-URL builders and the login activities. */
object OAuthPendingFlowStore {
    val flows = OAuthPendingFlows()
}
