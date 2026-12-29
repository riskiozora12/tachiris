package eu.kanade.tachiyomi.network.interceptor

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import eu.kanade.tachiyomi.network.AndroidCookieJar
import eu.kanade.tachiyomi.util.system.interceptSubresourceWithHeaders
import eu.kanade.tachiyomi.util.system.isOutdated
import eu.kanade.tachiyomi.util.system.toWebViewHeaders
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.webViewUserAgent
import kotlinx.coroutines.CoroutineScope
import logcat.LogPriority
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class CloudflareInterceptor(
    private val context: Context,
    private val cookieManager: AndroidCookieJar,
    scope: CoroutineScope,
    // SY -->
    private val defaultUserAgentProvider: () -> String,
    // SY <--
) : WebViewInterceptor(context, scope, defaultUserAgentProvider) {

    private val executor = ContextCompat.getMainExecutor(context)

    // SY -->
    // Only solving a challenge is serialized per host, so concurrent requests
    // wait for one WebView instead of each opening their own. The request
    // itself runs unlocked: holding a read lock across chain.proceed and then
    // upgrading to a write lock deadlocks when an extension interceptor makes
    // a nested synchronous request to the same host (A4-01), because
    // ReentrantReadWriteLock cannot upgrade read -> write.
    private val hostSolveLocks = ConcurrentHashMap<String, ReentrantLock>()

    private fun solveLock(host: String): ReentrantLock =
        hostSolveLocks.computeIfAbsent(host) { ReentrantLock() }
    // SY <--

    private val listenerScript = """
        addEventListener("message", (event) => {
            if (event.origin !== location.origin) return;
            if (event.data?.source === "cloudflare-challenge") {
                mihon?.postMessage(event.data.event);
            }
        })
    """.trimIndent()

    override fun shouldIntercept(response: Response): Boolean {
        // Check if Cloudflare anti-bot is on
        // Checking the cf-mitigated header is the official way to detect a Cloudflare challenge:
        // https://developers.cloudflare.com/cloudflare-challenges/challenge-types/challenge-pages/detect-response/
        // D26-1: header values are case-insensitive in practice.
        return response.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true &&
            response.header("Server")?.lowercase() in SERVER_CHECK
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()

        // SY -->
        val response = chain.proceed(request)
        if (!shouldIntercept(response)) return response
        val clearance = clearance(request.url)

        solveLock(request.url.host).withLock {
            // Another request may have solved the challenge while this one waited
            if (isCleared(request.url, clearance)) {
                response.close()
            } else {
                if (!prepareWebView()) return response
                solve(request, response, clearance)
            }
        }
        // SY <--

        return retryAfterSolve(chain, request)
    }

    override fun intercept(chain: Interceptor.Chain, request: Request, response: Response): Response {
        // SY -->
        solveLock(request.url.host).withLock {
            solve(request, response, clearance(request.url))
        }
        // SY <--
        // SY -->
        return retryAfterSolve(chain, request)
    }

    // P26-303: a second challenge on the retry is a failed bypass, not a normal response.
    private fun retryAfterSolve(chain: Interceptor.Chain, request: Request): Response {
        val retry = chain.proceed(request.withWebViewUserAgent())
        if (shouldIntercept(retry)) {
            retry.close()
            cookieManager.remove(request.url, COOKIE_NAMES, 0)
            throw IOException(
                context.stringResource(MR.strings.information_cloudflare_bypass_failure),
                CloudflareBypassException(),
            )
        }
        return retry
    }

    // SY -->

    /**
     * The retry after a challenge carries the same mobile user agent the
     * WebView earned the cf_clearance under. Retrying under a source's
     * desktop user agent invalidates the clearance and loops the challenge.
     */
    private fun Request.withWebViewUserAgent(): Request {
        val userAgent = webViewUserAgent(header("User-Agent"), defaultUserAgentProvider())
        // Tagged so the network-level guard can re-apply this user agent
        // after extension interceptors run again on the retry (API5-05)
        return newBuilder()
            .header("User-Agent", userAgent)
            .tag(CloudflareRetryTag::class.java, CloudflareRetryTag)
            .build()
    }
    // SY <--

    private fun clearance(url: HttpUrl): String? {
        return cookieManager.get(url).firstOrNull { it.name == "cf_clearance" }?.value
    }

    private fun isCleared(url: HttpUrl, previousClearance: String?): Boolean {
        val clearance = clearance(url)
        return !clearance.isNullOrBlank() && clearance != previousClearance
    }

    private fun solve(request: Request, response: Response, clearance: String?) {
        try {
            response.close()
            cookieManager.remove(request.url, COOKIE_NAMES, 0)
            resolveWithWebView(request, clearance)
        }
        // Because OkHttp's enqueue only handles IOExceptions, wrap the exception so that
        // we don't crash the entire app
        catch (e: CloudflareBypassException) {
            throw IOException(context.stringResource(MR.strings.information_cloudflare_bypass_failure), e)
        } catch (e: Exception) {
            throw IOException(e)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun resolveWithWebView(originalRequest: Request, originalClearance: String?) {
        // We need to lock this thread until the WebView finds the challenge solution url, because
        // OkHttp doesn't support asynchronous interceptors.
        val latch = CountDownLatch(1)

        var webview: WebView? = null
        var listenerScriptHandler: ScriptHandler? = null
        val useIsolatedWorld = WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD)

        var challengeFound = false
        var cloudflareBypassed = false
        var challengeFailed = false
        var isRenderProcessGone = false

        val origRequestUrl = originalRequest.url.toString()
        // A WebView can only load a page with GET, and loading the url of another method usually reaches an
        // endpoint that answers GET without a challenge to solve. The clearance covers the whole site, so it's
        // earned on the site's root page instead.
        val challengeUrl = if (originalRequest.method == "GET") {
            origRequestUrl
        } else {
            originalRequest.url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString()
        }
        // SY -->
        // The loadUrl headers must not re-impose a desktop user agent over
        // the WebView's mobile one
        val headers = originalRequest.headers.toWebViewHeaders().toMutableMap().apply {
            val userAgentKey = keys.firstOrNull { it.equals("User-Agent", ignoreCase = true) } ?: "User-Agent"
            put(
                userAgentKey,
                webViewUserAgent(originalRequest.header("User-Agent"), defaultUserAgentProvider()),
            )
        }
        // SY <--

        executor.execute {
            // P26-302: any failure here must release the latch, not crash / hang.
            try {
                webview = createWebView(originalRequest)

                fun onChallengeEvent(event: String) {
                    when (event) {
                        // The challenge cannot be solved non-interactively, abort.
                        "interactiveBegin" -> latch.countDown()
                        "fail" -> {
                            challengeFailed = true
                            latch.countDown()
                        }
                    }
                }

                if (useIsolatedWorld) {
                    // An isolated world keeps the bridge out of the page's reach
                    val world = WebViewCompat.getExecutionWorld(webview, "mihon")
                    // Challenge may redirect apex<->www or http->https; allow those origins too,
                    // otherwise interactiveBegin/fail never arrive and the latch times out (P23-WV-02)
                    val host = originalRequest.url.host
                    val altHost = if (host.startsWith("www.")) host.removePrefix("www.") else "www.$host"
                    val origins = setOf(host, altHost).flatMap { h ->
                        listOf("https://$h", "http://$h")
                    }.toSet()
                    WebViewCompat.addWebMessageListener(webview, "mihon", origins, world) { _, message, _, isMainFrame, _ ->
                        if (isMainFrame) message.data?.let(::onChallengeEvent)
                    }
                    listenerScriptHandler = WebViewCompat.addJavaScriptOnEvent(
                        webview,
                        listenerScript,
                        WebViewCompat.INJECTION_EVENT_DOCUMENT_START,
                        origins,
                        world,
                    )
                } else {
                    webview.addJavascriptInterface(
                        object {
                            @Suppress("unused")
                            @JavascriptInterface
                            fun postMessage(event: String) = executor.execute { onChallengeEvent(event) }
                        },
                        "mihon",
                    )
                }

                webview.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        request: WebResourceRequest,
                    ): Boolean {
                        if (!request.isForMainFrame) return false
                        val url = request.url
                        val host = url.host?.lowercase().orEmpty()
                        val allowed = url.scheme == "https" && (
                            host == originalRequest.url.host.lowercase() ||
                                host == "challenges.cloudflare.com" ||
                                host.endsWith(".cloudflare.com")
                            )
                        if (!allowed) {
                            logcat(LogPriority.WARN) { "Blocked Cloudflare WebView navigation to $host" }
                            latch.countDown()
                        }
                        return !allowed
                    }

                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                        // P20-WV-02: source headers for same-host challenge subresources
                        return interceptSubresourceWithHeaders(request, headers, originalRequest.url.host)
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        if (!challengeFailed && isCleared(originalRequest.url, originalClearance)) {
                            cloudflareBypassed = true
                            latch.countDown()
                            return
                        }

                        if (url == challengeUrl || url?.let {
                                val u = it.toHttpUrlOrNull()
                                val c = challengeUrl.toHttpUrlOrNull()
                                u != null && c != null &&
                                    u.host.removePrefix("www.") == c.host.removePrefix("www.") &&
                                    u.encodedPath == c.encodedPath
                            } == true
                        ) {
                            if (!challengeFound) {
                                latch.countDown()
                            } else if (!useIsolatedWorld) {
                                view.evaluateJavascript(listenerScript, null)
                            }
                        } else {
                            // P20-WV-01: redirect finished elsewhere: don't wait 30s unless it is the challenge
                            // Challenge seen, then redirected. If finished page is still a challenge
                            // page, keep waiting; otherwise clearance check (incl. finished host) decides.
                            view.evaluateJavascript("document.documentElement.outerHTML") { html ->
                                val stillChallenge = html != null && ("window._cf_chl_opt" in html || "Ray ID is" in html)
                                if (stillChallenge) {
                                    challengeFound = true
                                    if (!useIsolatedWorld) view.evaluateJavascript(listenerScript, null)
                                } else {
                                    val finished = runCatching { url.toHttpUrlOrNull() }.getOrNull()
                                    if (!challengeFailed && (
                                            isCleared(originalRequest.url, originalClearance) ||
                                                (finished != null && isCleared(finished, originalClearance))
                                            )
                                    ) {
                                        cloudflareBypassed = true
                                    }
                                    latch.countDown()
                                }
                            }
                        }
                    }

                    override fun onReceivedHttpError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        errorResponse: WebResourceResponse?,
                    ) {
                        if (request?.isForMainFrame == true) {
                            if (errorResponse?.responseHeaders?.entries?.any { it.key.equals("cf-mitigated", true) && it.value.equals("challenge", true) } == true) {
                                // Found the Cloudflare challenge page.
                                challengeFound = true
                            } else {
                                // Unlock thread, the challenge wasn't found.
                                latch.countDown()
                            }
                        }
                    }

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        // Not handling it kills the app, failing the bypass is enough
                        logcat(LogPriority.ERROR) {
                            "WebView renderer gone during Cloudflare bypass: crashed=${detail.didCrash()}, " +
                                "priority=${detail.rendererPriorityAtExit()}, host=${/* SY --> */ eu.kanade.tachiyomi.util.system.redactedHost(origRequestUrl) /* SY <-- */}"
                        }
                        isRenderProcessGone = true
                        latch.countDown()
                        return true
                    }
                }

                webview.loadUrl(challengeUrl, headers)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Cloudflare WebView setup failed" }
                latch.countDown()
            }
        }

        try {
            latch.awaitFor30Seconds()
        } catch (e: InterruptedException) {
            // P26-302: still clean up below; restore the interrupt for the caller.
            Thread.currentThread().interrupt()
            logcat(LogPriority.ERROR, e) { "Cloudflare solve interrupted" }
        }

        executor.execute {
            // Only destroy can be called on a WebView whose renderer is gone
            if (!cloudflareBypassed && !isRenderProcessGone && webview?.isOutdated() == true &&
                claimWebViewToast() // P26-306
            ) {
                context.toast(MR.strings.information_webview_outdated, Toast.LENGTH_LONG)
            }

            webview?.run {
                if (!isRenderProcessGone) {
                    if (useIsolatedWorld) {
                        WebViewCompat.removeWebMessageListener(
                            this,
                            WebViewCompat.getExecutionWorld(this, "mihon"),
                            "mihon",
                        )
                    } else {
                        removeJavascriptInterface("mihon")
                    }
                    listenerScriptHandler?.remove()
                    stopLoading()
                }
                destroy()
            }
        }

        // Throw exception if we failed to bypass Cloudflare
        if (!cloudflareBypassed) {
            // A clearance from a failed challenge would only be rejected again
            cookieManager.remove(originalRequest.url, COOKIE_NAMES, 0)
            throw CloudflareBypassException()
        }
    }
}

// An origin rule without a port only matches the scheme's default one
private fun HttpUrl.origin(): String {
    return if (port == HttpUrl.defaultPort(scheme)) "$scheme://$host" else "$scheme://$host:$port"
}

private val SERVER_CHECK = arrayOf("cloudflare-nginx", "cloudflare")
private val COOKIE_NAMES = listOf("cf_clearance")

private class CloudflareBypassException : Exception()
