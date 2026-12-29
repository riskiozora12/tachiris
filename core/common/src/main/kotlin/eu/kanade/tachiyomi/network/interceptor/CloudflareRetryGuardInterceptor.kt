package eu.kanade.tachiyomi.network.interceptor

import eu.kanade.tachiyomi.util.system.webViewUserAgent
import okhttp3.Interceptor
import okhttp3.Response

/**
 * SY-specific file
 *
 * Marks a request as a Cloudflare-challenge retry. Extension interceptors
 * are appended after [CloudflareInterceptor], so on the retry they run again
 * and can overwrite the mobile user agent the clearance was earned under
 * with a desktop one, which Cloudflare then rejects permanently (API5-05).
 */
object CloudflareRetryTag

/**
 * Runs as a network interceptor, after every application interceptor an
 * extension may have added, and re-applies the WebView user agent on
 * challenge retries. Ordinary requests pass through untouched.
 */
class CloudflareRetryGuardInterceptor(
    private val defaultUserAgentProvider: () -> String,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.tag(CloudflareRetryTag::class.java) == null) {
            return chain.proceed(request)
        }
        val userAgent = webViewUserAgent(request.header("User-Agent"), defaultUserAgentProvider())
        val guarded = if (userAgent == request.header("User-Agent")) {
            request
        } else {
            request.newBuilder().header("User-Agent", userAgent).build()
        }
        return chain.proceed(guarded)
    }
}
