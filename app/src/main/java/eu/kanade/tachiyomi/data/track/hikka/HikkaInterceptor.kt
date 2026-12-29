package eu.kanade.tachiyomi.data.track.hikka

import eu.kanade.tachiyomi.data.track.hikka.dto.HKAuthTokenInfo
import eu.kanade.tachiyomi.data.track.hikka.dto.HKOAuth
import eu.kanade.tachiyomi.network.parseAs
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.Response

class HikkaInterceptor(
    private val hikka: Hikka,
    private val json: Json,
) : Interceptor {

    @Volatile
    private var oauth: HKOAuth? = hikka.loadOAuth()

    @Volatile
    private var refreshBackoffUntilMs: Long = 0

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()

        var currAuth = oauth ?: throw Exception("Hikka: You are not authorized")

        if (currAuth.isExpired() && System.currentTimeMillis() >= refreshBackoffUntilMs) {
            currAuth = refreshToken(chain, currAuth)
        }

        val authRequest = originalRequest.newBuilder()
            .addHeader("auth", currAuth.accessToken)
            .addHeader("accept", "application/json")
            .build()

        return chain.proceed(authRequest)
    }

    private fun refreshToken(chain: Interceptor.Chain, expired: HKOAuth): HKOAuth = synchronized(this) {
        val currAuth = oauth ?: expired
        if (!currAuth.isExpired()) return@synchronized currAuth

        val refreshTokenResponse = chain.proceed(HikkaApi.refreshTokenRequest(currAuth.accessToken))
        if (!refreshTokenResponse.isSuccessful) {
            val code = refreshTokenResponse.code
            refreshTokenResponse.close()
            if (code in 500..599) {
                // Transient server error is not proof the token died.
                refreshBackoffUntilMs = System.currentTimeMillis() + 5 * 60 * 1000
                return@synchronized currAuth
            }
            hikka.logout()
            throw Exception("Hikka: The token is expired")
        }
        refreshTokenResponse.close()

        val authTokenInfoResponse = chain.proceed(HikkaApi.authTokenInfo(currAuth.accessToken))
        if (!authTokenInfoResponse.isSuccessful) {
            authTokenInfoResponse.close()
            throw Exception("Hikka: Auth token info failed")
        }

        val authTokenInfo = with(json) {
            authTokenInfoResponse.parseAs<HKAuthTokenInfo>()
        }
        if (authTokenInfo.expiration <= currAuth.expiration) {
            // Server didn't extend it; don't pay two extra requests on
            // every call until the token really dies.
            refreshBackoffUntilMs = System.currentTimeMillis() + 30 * 60 * 1000
        }
        HKOAuth(currAuth.accessToken, authTokenInfo.expiration, authTokenInfo.created).also(::setAuth)
    }

    fun setAuth(oauth: HKOAuth?) {
        this.oauth = oauth
        hikka.saveOAuth(oauth)
    }
}
