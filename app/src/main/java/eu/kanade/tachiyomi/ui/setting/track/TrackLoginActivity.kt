package eu.kanade.tachiyomi.ui.setting.track

import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import eu.kanade.tachiyomi.data.track.OAuthPendingFlowStore
import eu.kanade.tachiyomi.data.track.OAuthPendingFlows
import eu.kanade.tachiyomi.data.track.comick.ComickMissingScopesException
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR

class TrackLoginActivity : BaseOAuthLoginActivity() {

    override fun handleResult(uri: Uri) {
        val data = when {
            !uri.encodedQuery.isNullOrBlank() -> uri.encodedQuery
            !uri.encodedFragment.isNullOrBlank() -> uri.encodedFragment
            else -> null
        }
            ?.split("&")
            ?.filter { it.isNotBlank() }
            ?.associate {
                val parts = it.split("=", limit = 2).map<String, String>(Uri::decode)
                parts[0] to parts.getOrNull(1)
            }
            .orEmpty()

        lifecycleScope.launch {
            // SY -->
            // This activity is exported and browsable: any page or app can
            // fire these deep links. A callback is only honoured for a login
            // the user actually started (pending flow + state where the
            // provider echoes it), and a callback with no credential is
            // ignored instead of logging the current account out.
            when (uri.host) {
                "anilist-auth" -> handleAniList(data["access_token"], data["state"])
                "comick-auth" -> handleComick(data["code"], data["state"])
                "bangumi-auth" -> handleBangumi(data["code"], data["state"])
                "mangabaka-auth" -> handleMangaBaka(data["code"], data["state"])
                "myanimelist-auth" -> handleMyAnimeList(data["code"], data["state"])
                "shikimori-auth" -> handleShikimori(data["code"], data["state"])
                "hikka-auth" -> handleHikka(data["reference"], data["state"])
            }
            // SY <--
            returnToSettings()
        }
    }

    // SY -->
    private suspend fun handleAniList(accessToken: String?, state: String?) {
        if (accessToken.isNullOrBlank()) return
        if (OAuthPendingFlowStore.flows.consume(OAuthPendingFlows.ANILIST, state) == null) {
            logcat(LogPriority.WARN) { "Ignored AniList OAuth callback without a pending login" }
            return
        }
        trackerManager.aniList.login(accessToken)
    }

    private suspend fun handleBangumi(code: String?, state: String?) {
        if (code.isNullOrBlank()) return
        val pending = OAuthPendingFlowStore.flows.consume(OAuthPendingFlows.BANGUMI, state)
        if (pending == null) {
            logcat(LogPriority.WARN) { "Ignored Bangumi OAuth callback without a pending login" }
            return
        }
        trackerManager.bangumi.loginWithCode(code, pending.codeVerifier)
    }
    // SY <--

    private suspend fun handleComick(code: String?, state: String?) {
        if (state == null) {
            logcat(LogPriority.WARN) { "Did not receive state parameter from Comick OAuth" }
            return
        }
        // SY -->
        if (code.isNullOrBlank()) return
        // SY <--
        if (code != null) {
            if (!trackerManager.comick.verifyOAuthState(state)) {
                logcat(LogPriority.WARN) { "Received wrong OAuth state back from Comick" }
                return
            }
            try {
                trackerManager.comick.login(code)
            } catch (e: ComickMissingScopesException) {
                logcat(LogPriority.ERROR, e)
                withContext(Dispatchers.Main) {
                    // IDN-02: localized tracker error, never raw/empty/null.
                    this@TrackLoginActivity.toast(
                        stringResource(
                            MR.strings.track_error,
                            "Comick",
                            e.message?.takeIf { it.isNotBlank() }
                                ?: stringResource(MR.strings.unknown_error),
                        ),
                        Toast.LENGTH_LONG,
                    )
                }
                return
            }
        }
        // SY -->
        // No credential in the callback: ignore it, never log out.
        // SY <--
    }

    private suspend fun handleMangaBaka(code: String?, state: String?) {
        if (state == null) {
            logcat(LogPriority.WARN) { "Did not receive state parameter from MangaBaka OAuth" }
            return
        }
        // SY -->
        if (code.isNullOrBlank()) return
        // SY <--
        if (code != null) {
            if (!trackerManager.mangaBaka.verifyOAuthState(state)) {
                logcat(LogPriority.WARN) { "Received wrong OAuth state back from MangaBaka" }
                return
            }
            trackerManager.mangaBaka.login(code)
        }
    }

    private suspend fun handleMyAnimeList(code: String?, state: String?) {
        // SY -->
        if (code.isNullOrBlank()) return
        if (OAuthPendingFlowStore.flows.consume(OAuthPendingFlows.MYANIMELIST, state) == null) {
            logcat(LogPriority.WARN) { "Ignored MyAnimeList OAuth callback without a pending login" }
            return
        }
        // SY <--
        if (code != null) {
            trackerManager.myAnimeList.login(code)
        }
    }

    // SY -->
    private suspend fun handleShikimori(code: String?, state: String?) {
        if (code.isNullOrBlank()) return
        val pending = OAuthPendingFlowStore.flows.consume(OAuthPendingFlows.SHIKIMORI, state)
        if (pending == null) {
            logcat(LogPriority.WARN) { "Ignored Shikimori OAuth callback without a pending login" }
            return
        }
        trackerManager.shikimori.loginWithCode(code, pending.codeVerifier)
    }

    private suspend fun handleHikka(reference: String?, state: String?) {
        if (reference.isNullOrBlank()) return
        if (OAuthPendingFlowStore.flows.consume(OAuthPendingFlows.HIKKA, state) == null) {
            logcat(LogPriority.WARN) { "Ignored Hikka OAuth callback without a pending login" }
            return
        }
        trackerManager.hikka.login(reference)
    }
    // SY <--
}
