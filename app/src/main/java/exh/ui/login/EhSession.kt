package exh.ui.login

import android.webkit.CookieManager
import exh.source.ExhPreferences

/**
 * SY-specific file
 *
 * Logging out of ExHentai: the stored credentials and the WebView
 * cookies both go, so turning the toggle back on cannot silently
 * resurrect the old session. Only EH hosts are touched.
 */
object EhSession {

    val cookieNames = listOf(
        EhLoginActivity.MEMBER_ID_COOKIE,
        EhLoginActivity.PASS_HASH_COOKIE,
        EhLoginActivity.IGNEOUS_COOKIE,
        "ipb_session_id",
        "yay",
        "nw",
        "sk",
        "hath_perks",
    )

    val hosts = listOf(
        "e-hentai.org",
        "exhentai.org",
        "forums.e-hentai.org",
    )

    /** (url, expired-cookie header) pairs that clear every EH cookie. */
    fun expiredCookies(): List<Pair<String, String>> =
        hosts.flatMap { host ->
            cookieNames.flatMap { name ->
                listOf(
                    "https://$host/" to "$name=; Max-Age=0; Path=/",
                    "https://$host/" to "$name=; Max-Age=0; Path=/; Domain=$host",
                    "https://$host/" to "$name=; Max-Age=0; Path=/; Domain=.$host",
                )
            }
        }

    fun clear(preferences: ExhPreferences) {
        preferences.enableExhentai.set(false)
        preferences.memberIdVal.delete()
        preferences.passHashVal.delete()
        preferences.igneousVal.delete()
        preferences.exhSessionCookie.delete()
        preferences.exhHathPerksCookies.delete()
        preferences.exhSettingsKey.delete()

        val cookieManager = CookieManager.getInstance()
        expiredCookies().forEach { (url, header) ->
            cookieManager.setCookie(url, header)
        }
        cookieManager.flush()
    }
}
