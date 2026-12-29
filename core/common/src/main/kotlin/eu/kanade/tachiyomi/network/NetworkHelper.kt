package eu.kanade.tachiyomi.network

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.CloudflareRetryGuardInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import exh.pref.DelegateSourcePreferences
import kotlinx.coroutines.CoroutineScope
import mihon.core.metro.AppCoroutineScope
import okhttp3.Cache
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import java.io.File
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Inject
@SingleIn(AppScope::class)
/* SY --> */
open /* SY <-- */ class NetworkHelper(
    @AppCoroutineScope /* SY --> */ val /* SY <-- */ scope: CoroutineScope,
    // SY -->
    val context: Context,
    val preferences: NetworkPreferences,
    val delegateSourcePreferences: DelegateSourcePreferences,
    // SY <--
) {

    /* SY --> */
    open /* SY <-- */val cookieJar = AndroidCookieJar()

    // P26-305: one cache instance so clear-cookies/WebView-data can evict it.
    val httpCache: Cache by lazy {
        Cache(directory = File(context.cacheDir, "network_cache"), maxSize = 5L * 1024 * 1024)
    }

    fun evictHttpCache() {
        runCatching { httpCache.evictAll() }
    }

    private fun clientBuilder(): OkHttpClient.Builder = run {
        val builder = OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .connectTimeout(30.seconds)
            .readTimeout(30.seconds)
            .callTimeout(2.minutes)
            .cache(httpCache)
            .addInterceptor(UncaughtExceptionInterceptor())
            .addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))
            // SY -->
            // Network level: runs after extension interceptors, guards the
            // Cloudflare retry user agent (API5-05)
            .addNetworkInterceptor(CloudflareRetryGuardInterceptor(::defaultUserAgentProvider))
            // SY <--
            // Manual Cookie/Authorization headers must not follow redirects
            // to a different host (OkHttp only strips Authorization itself
            // for its own redirect handling of that header).
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                val firstHost = request.tag(String::class.java)
                if (firstHost == null) {
                    chain.proceed(
                        request.newBuilder().tag(String::class.java, request.url.host).build(),
                    )
                } else if (firstHost != request.url.host) {
                    chain.proceed(
                        request.newBuilder()
                            .removeHeader("Cookie")
                            .removeHeader("Authorization")
                            .build(),
                    )
                } else {
                    chain.proceed(request)
                }
            }

        if (preferences.verboseLogging.get()) {
            val httpLoggingInterceptor = HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.HEADERS
                // Session cookies are credentials; they never go to the log,
                // even when the user turned sensitive-header redaction off.
                redactHeader("Cookie")
                redactHeader("Set-Cookie")
                if (preferences.redactSensitiveHeaders.get()) {
                    redactHeader("Authorization")
                    redactHeader("Auth")
                }
            }
            builder.addNetworkInterceptor(httpLoggingInterceptor)
        }

        // F4: DoH covers OkHttp only; Android WebView has no DoH API and
        // keeps system DNS (disclosed in the setting summary).
        when (preferences.dohProvider.get()) {
            PREF_DOH_CLOUDFLARE -> builder.dohCloudflare()
            PREF_DOH_GOOGLE -> builder.dohGoogle()
            PREF_DOH_ADGUARD -> builder.dohAdGuard()
            PREF_DOH_QUAD9 -> builder.dohQuad9()
            PREF_DOH_ALIDNS -> builder.dohAliDNS()
            PREF_DOH_DNSPOD -> builder.dohDNSPod()
            PREF_DOH_360 -> builder.doh360()
            PREF_DOH_QUAD101 -> builder.dohQuad101()
            PREF_DOH_MULLVAD -> builder.dohMullvad()
            PREF_DOH_CONTROLD -> builder.dohControlD()
            PREF_DOH_NJALLA -> builder.dohNajalla()
            PREF_DOH_SHECAN -> builder.dohShecan()
            else -> builder
        }
    }

    /* SY --> */
    open /* SY <-- */ val client: OkHttpClient by lazy {
        clientBuilder()
            .addInterceptor(
                CloudflareInterceptor(context, cookieJar, scope, ::defaultUserAgentProvider),
            )
            .build()
    }

    /**
     * @deprecated Since extension-lib 1.5
     */
    @Deprecated("The regular client handles Cloudflare by default")
    @Suppress("UNUSED")
    /* SY --> */
    open /* SY <-- */val cloudflareClient: OkHttpClient get() = client

    // SY -->

    /**
     * For traffic that must never go cleartext: extension store indexes
     * and APK downloads. Source traffic keeps using [client], since some
     * sources are http-only; a store index or an APK over http can be
     * swapped by anyone on the network, signing key included.
     */
    open val secureClient: OkHttpClient by lazy {
        clientBuilder()
            .addNetworkInterceptor(HttpsOnlyInterceptor)
            .build()
    }

    // A default user agent stored by an older build may claim a Chrome
    // version newer than the WebView engine; re-base it on the engine so
    // OkHttp and the WebView send one truthful mobile user agent.
    fun defaultUserAgentProvider(): String = eu.kanade.tachiyomi.util.system.sanitizedDefaultUserAgent(
        preferences.defaultUserAgent.get(),
        eu.kanade.tachiyomi.util.system.WebViewUtil.webViewChromeVersion(),
    )
    // SY <--
}

// SY -->

/** Rejects cleartext requests, including redirects down to http. */
internal object HttpsOnlyInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
        val request = chain.request()
        if (!request.url.isHttps) {
            throw java.io.IOException("Cleartext request refused: ${request.url.host}")
        }
        return chain.proceed(request)
    }
}

fun isHttpsUrl(url: String): Boolean =
    url.toHttpUrlOrNull()?.isHttps == true
// SY <--
