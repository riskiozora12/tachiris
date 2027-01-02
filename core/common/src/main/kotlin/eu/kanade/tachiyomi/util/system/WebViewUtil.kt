package eu.kanade.tachiyomi.util.system

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import okhttp3.Headers
import tachiyomi.core.common.util.system.RustWave3
import tachiyomi.core.common.util.system.logcat
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.coroutines.resume

object WebViewUtil {
    private const val CHROME_PACKAGE = "com.android.chrome"
    private const val YOUTUBE_FOR_TV_PACKAGE = "com.google.android.youtube.tv"
    private const val SYSTEM_SETTINGS_PACKAGE = "com.android.settings"

    const val MINIMUM_WEBVIEW_VERSION = 118

    // SY -->

    /** Major version of the installed WebView engine, or null when it cannot be read. */
    @Volatile
    private var cachedChromeVersion: Int? = null

    @Volatile
    private var chromeVersionRead = false

    fun webViewChromeVersion(): Int? {
        // D18-4 (cold-start): cache the IPC result per process.
        if (chromeVersionRead) return cachedChromeVersion
        val version = try {
            WebView.getCurrentWebViewPackage()?.versionName?.substringBefore('.')?.toIntOrNull()
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
            null
        }
        cachedChromeVersion = version
        chromeVersionRead = true
        return version
    }

    fun getDefaultUserAgent(): String = userAgentForChromeVersion(webViewChromeVersion())
    // SY <--

    /**
     * Uses the WebView's user agent string to create something similar to what Chrome on Android
     * would return.
     *
     * Example of WebView user agent string:
     *   Mozilla/5.0 (Linux; Android 13; Pixel 7 Build/TQ3A.230901.001; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/116.0.0.0 Mobile Safari/537.36
     *
     * Example of Chrome on Android:
     *   Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/116.0.0.0 Mobile Safari/537.3
     */
    fun getInferredUserAgent(context: Context): String {
        // SY -->
        val webView = WebView(context)
        return try {
            webView.getDefaultUserAgentString()
                .replace("; Android .*?\\)".toRegex(), "; Android 10; K)")
                .replace("Version/.* Chrome/".toRegex(), "Chrome/")
        } finally {
            webView.destroy()
        }
        // SY <--
    }

    fun getVersion(context: Context): String {
        val webView = WebView.getCurrentWebViewPackage() ?: return "how did you get here?"
        val pm = context.packageManager
        val label = webView.applicationInfo?.loadLabel(pm) ?: webView.packageName
        val version = webView.versionName
        return "$label $version"
    }

    fun supportsWebView(context: Context): Boolean {
        try {
            // May throw android.webkit.WebViewFactory$MissingWebViewPackageException if WebView
            // is not installed
            CookieManager.getInstance()
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
            return false
        }

        return context.packageManager.hasSystemFeature(PackageManager.FEATURE_WEBVIEW)
    }

    fun spoofedPackageName(context: Context): String {
        return runCatching { context.packageManager.getPackageInfo(CHROME_PACKAGE, 0) }
            .recoverCatching { context.packageManager.getPackageInfo(SYSTEM_SETTINGS_PACKAGE, 0) }
            .recoverCatching { context.packageManager.getPackageInfo(YOUTUBE_FOR_TV_PACKAGE, 0) }
            .fold(
                onSuccess = { it.packageName },
                onFailure = {
                    context.packageManager.getInstalledPackages(0)
                        .random().packageName
                },
            )
    }
}

fun WebView.isOutdated(): Boolean {
    return getWebViewMajorVersion() < WebViewUtil.MINIMUM_WEBVIEW_VERSION
}

// SY -->

/**
 * Whether the page looks like a Cloudflare challenge. Asks the renderer
 * for just the markers instead of pulling the whole document HTML across
 * on every page load.
 */
suspend fun WebView.hasCloudflareChallengeMarkers(): Boolean = suspendCancellableCoroutine { continuation ->
    evaluateJavascript(
        "(function(){return !!document.querySelector('script[src*=\"/cdn-cgi/\"]')" +
            "||(document.body&&document.body.textContent.slice(0,200000).includes('Ray ID is'));})()",
    ) { result ->
        if (continuation.isActive) continuation.resume(result == "true")
    }
}

suspend fun WebView.getHtml(): String = withTimeoutOrNull(3_000) {
    // D20-WV-6 timeout/cancel/null
    suspendCancellableCoroutine { cont ->
        evaluateJavascript("document.documentElement.outerHTML") { html ->
            if (cont.isActive) cont.resume(html.orEmpty())
        }
    }
}.orEmpty()

/**
 * P20-WV-02: fetch a same-host GET subresource with source headers (WebView cannot attach
 * headers to XHR/subresources itself). Same host only; cookies from CookieManager; no logging
 * of header values. Returns null to let WebView handle it on any doubt/failure.
 */
fun interceptSubresourceWithHeaders(
    request: WebResourceRequest?,
    headers: Map<String, String>,
    allowedHost: String?,
): WebResourceResponse? {
    if (request == null || request.isForMainFrame || request.method != "GET") return null
    val uri = request.url
    if (uri.scheme !in listOf("http", "https")) return null
    if (allowedHost == null || !uri.host.equals(allowedHost, ignoreCase = true)) return null
    if (request.requestHeaders.keys.any { it.equals("Range", true) }) return null
    // Only intercept when there is a custom header beyond UA (avoid changing normal loading)
    val custom = headers.filterKeys { !it.equals("User-Agent", true) && !it.equals("Cookie", true) }
    if (custom.isEmpty()) return null
    return try {
        val conn = URL(uri.toString()).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        request.requestHeaders.forEach { (k, v) ->
            if (!k.equals("Cookie", true) && !k.equals("Accept-Encoding", true)) conn.setRequestProperty(k, v)
        }
        custom.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.let {
            conn.setRequestProperty("User-Agent", it.value)
        }
        CookieManager.getInstance().getCookie(uri.toString())?.let { conn.setRequestProperty("Cookie", it) }
        val code = conn.responseCode
        conn.headerFields["Set-Cookie"]?.forEach { CookieManager.getInstance().setCookie(uri.toString(), it) }
        if (code in 300..399) {
            // Let WebView follow redirects itself (headers re-applied on next intercept if same host)
            conn.disconnect()
            return null
        }
        val stream = if (code >= 400) conn.errorStream else conn.inputStream
        // Bounded read: an unbounded subresource body OOMs the process.
        // Over the cap, let WebView load it itself without custom headers.
        val bytes = stream?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > 32L * 1024 * 1024) {
                    conn.disconnect()
                    return null
                }
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        } ?: ByteArray(0)
        val contentType = conn.contentType ?: "application/octet-stream"
        val mime = contentType.substringBefore(';').trim().ifEmpty { "application/octet-stream" }
        val charset = contentType.substringAfter("charset=", "").substringBefore(';').trim().ifEmpty { null }
        val responseHeaders = conn.headerFields.entries
            .filter { it.key != null && !it.key.equals("Set-Cookie", true) && !it.key.equals("Content-Encoding", true) && !it.key.equals("Content-Length", true) }
            .associate { it.key to it.value.joinToString(", ") }
        WebResourceResponse(mime, charset, code, conn.responseMessage ?: "OK", responseHeaders, ByteArrayInputStream(bytes))
    } catch (_: Exception) {
        null
    }
}

/** Tears a WebView down fully; a renderer-gone view accepts only destroy. */
fun WebView.destroyFully(rendererGone: Boolean = false) {
    if (!rendererGone) {
        stopLoading()
        webViewClient = android.webkit.WebViewClient()
        webChromeClient = null
        loadUrl("about:blank")
    }
    destroy()
}

/** Host only, for logs: a full URL can carry tokens in its query. */
fun redactedHost(url: String?): String =
    url?.let { runCatching { java.net.URI(it).host }.getOrNull() } ?: "unknown"

/**
 * [headers] as they may be sent to [targetUrl]. Session headers belong to
 * the source they came from ([sourceUrl]'s origin): another host, a
 * downgrade to http, or another port gets the rest only. Without a known
 * source origin they are never sent.
 */
fun headersForUrl(
    headers: Map<String, String>,
    sourceUrl: String?,
    targetUrl: String?,
): Map<String, String> {
    val sourceOrigin = sourceUrl?.let(::originOf)
    val targetOrigin = targetUrl?.let(::originOf)
    if (sourceOrigin != null && sourceOrigin == targetOrigin) return headers
    return headers.filterKeys { it.lowercase(Locale.ENGLISH) !in sensitiveHeaderNames }
}

private fun originOf(url: String): String? {
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ENGLISH) ?: return null
    if (scheme != "http" && scheme != "https") return null
    val host = uri.host?.lowercase(Locale.ENGLISH) ?: return null
    val port = if (uri.port == -1) {
        if (scheme == "https") 443 else 80
    } else {
        uri.port
    }
    return "$scheme://$host:$port"
}

private val sensitiveHeaderNames = setOf(
    "cookie",
    "authorization",
    "proxy-authorization",
    "x-api-key",
    "x-auth-token",
    "x-access-token",
)
// SY <--

@SuppressLint("SetJavaScriptEnabled")
fun WebView.setDefaultSettings() {
    with(settings) {
        javaScriptEnabled = true
        domStorageEnabled = true
        useWideViewPort = true
        loadWithOverviewMode = true
        cacheMode = WebSettings.LOAD_DEFAULT

        // Handle popups properly
        setSupportMultipleWindows(true)

        // SY -->
        // A source page must not reach app files through content:// URLs
        allowContentAccess = false
        allowFileAccess = false
        // SY <--

        // Allow zooming
        setSupportZoom(true)
        builtInZoomControls = true
        displayZoomControls = false
    }

    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

    // Follow dark mode so light sites don't glare in a dark app (P23-WV-06)
    if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
        val night = context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK
        WebSettingsCompat.setAlgorithmicDarkeningAllowed(
            settings,
            night == android.content.res.Configuration.UI_MODE_NIGHT_YES,
        )
    }
}

/**
 * Sets the user agent along with the matching user agent metadata, which Chromium uses to populate
 * the `Sec-CH-UA` client hints. Without this the hints keep advertising the real WebView brand and
 * version, contradicting the spoofed user agent.
 */
fun WebView.setUserAgent(userAgent: String) {
    settings.userAgentString = userAgent

    if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return

    val versionMatch = CHROME_VERSION_REGEX.find(userAgent)
    if (versionMatch == null) {
        // F1: non-Chrome UA (Firefox/Safari): inherited Chrome brand hints would
        // contradict it. Clear brands and match platform to the claim.
        try {
            val metadata = WebSettingsCompat.getUserAgentMetadata(settings)
            val profile = clientHintProfile(userAgent)
            WebSettingsCompat.setUserAgentMetadata(
                settings,
                UserAgentMetadata.Builder(metadata)
                    .setBrandVersionList(emptyList())
                    .setFullVersion("")
                    .setPlatform(profile.platform)
                    .setPlatformVersion(profile.platformVersion)
                    .setModel(profile.model)
                    .setMobile(profile.mobile)
                    .setArchitecture("")
                    .setBitness(0)
                    .setWow64(false)
                    .build(),
            )
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to clear user agent metadata" }
        }
        return
    }
    val majorVersion = versionMatch.groupValues[1]
    val fullVersion = majorVersion + versionMatch.groupValues[2].ifEmpty { ".0.0.0" }

    try {
        val metadata = WebSettingsCompat.getUserAgentMetadata(settings)
        // Chrome reduces the user agent to "<major>.0.0.0", but its client hints keep the exact version
        val hintFullVersion = metadata.fullVersion?.takeIf { it.substringBefore('.') == majorVersion } ?: fullVersion
        val brandVersionList = chromeBrandVersions(majorVersion.toInt(), hintFullVersion).map { (brand, major, full) ->
            UserAgentMetadata.BrandVersion.Builder()
                .setBrand(brand)
                .setMajorVersion(major)
                .setFullVersion(full)
                .build()
        }

        // SY -->
        // The hints must describe the same device the user agent claims:
        // platform Android, model K, mobile=true for the reduced mobile UA.
        // Left inherited, they keep advertising the real device and
        // contradict the UA, which Cloudflare reads as a spoof.
        val profile = clientHintProfile(userAgent)
        // SY <--
        WebSettingsCompat.setUserAgentMetadata(
            settings,
            UserAgentMetadata.Builder(metadata)
                .setBrandVersionList(brandVersionList)
                .setFullVersion(hintFullVersion)
                // SY -->
                .setPlatform(profile.platform)
                .setPlatformVersion(profile.platformVersion)
                .setModel(profile.model)
                .setMobile(profile.mobile)
                .setArchitecture(if (profile.mobile) "" else metadata.architecture.orEmpty())
                .setBitness(if (profile.mobile) 0 else metadata.bitness)
                .setWow64(false)
                // SY <--
                .build(),
        )
    } catch (e: Exception) {
        logcat(LogPriority.ERROR, e) { "Failed to set user agent metadata" }
    }
}

fun Headers.toWebViewHeaders(): Map<String, String> {
    return this
        // Keeping unsafe header makes webview throw [net::ERR_INVALID_ARGUMENT]
        .filter { (name, value) ->
            isRequestHeaderSafe(name, value)
        }
        .groupBy(keySelector = { (name, _) -> name }) { (_, value) -> value }
        .mapValues { it.value.getOrNull(0).orEmpty() }
}

// Based on [IsRequestHeaderSafe] in
// https://source.chromium.org/chromium/chromium/src/+/main:services/network/public/cpp/header_util.cc
private fun isRequestHeaderSafe(_name: String, _value: String): Boolean {
    // SY -->
    RustWave3.isRequestHeaderSafe(_name, _value)?.let { return it }
    // SY <--
    val name = _name.lowercase(Locale.ENGLISH)
    val value = _value.lowercase(Locale.ENGLISH)
    if (name in unsafeHeaderNames || name.startsWith("proxy-") || name.startsWith("sec-")) return false
    // D20-WV-3: Connection token list / hop-by-hop tokens, dictionary & encoding negotiation
    if (name == "connection") return false
    if (name == "accept-encoding" && ("shared-" in value || "dictionary" in value)) return false
    return true
}
private val unsafeHeaderNames = listOf(
    "content-length", "host", "trailer", "te", "upgrade", "cookie2", "keep-alive", "transfer-encoding", "set-cookie",
    "available-dictionary", "dictionary-id", "use-as-dictionary", "http2-settings",
    // Renderer is killed if it doesn't match the request initiator
    "origin",
)

// SY -->

/**
 * The reduced Chrome-on-Android user agent for engine [chromeVersion]. The
 * version is the real WebView engine's: claiming a newer one than the
 * engine runs (an earlier build floored this at 149) makes Cloudflare loop
 * its challenge on phones whose WebView is older than the claim.
 */
internal fun userAgentForChromeVersion(chromeVersion: Int?): String {
    // SY -->
    RustWave3.userAgentForChromeVersion(chromeVersion)?.let { return it }
    // SY <--
    val version = chromeVersion?.takeIf { it > 0 } ?: WebViewUtil.MINIMUM_WEBVIEW_VERSION
    return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/$version.0.0.0 Mobile Safari/537.36"
}

private val GENERATED_USER_AGENT_REGEX =
    """Mozilla/5\.0 \(Linux; Android 10; K\) AppleWebKit/537\.36 \(KHTML, like Gecko\) Chrome/(\d+)\.0\.0\.0 Mobile Safari/537\.36"""
        .toRegex()

/**
 * A stored default user agent that this app generated in an older build is
 * re-based on the current engine, so a stored Chrome/149 claim does not
 * survive the update. Anything the user wrote themselves is kept as-is.
 */
internal fun sanitizedDefaultUserAgent(stored: String, engineChromeVersion: Int?): String {
    // SY -->
    RustWave3.sanitizedDefaultUserAgent(stored, engineChromeVersion)?.let { return it }
    // SY <--
    val trimmed = stored.trim()
    if (trimmed.isEmpty()) return userAgentForChromeVersion(engineChromeVersion)
    val generatedVersion = GENERATED_USER_AGENT_REGEX.matchEntire(trimmed)?.groupValues?.get(1)?.toIntOrNull()
    return if (generatedVersion != null && engineChromeVersion != null && generatedVersion != engineChromeVersion) {
        userAgentForChromeVersion(engineChromeVersion)
    } else {
        trimmed
    }
}

/** Whether [userAgent] claims a desktop browser rather than a phone. */
fun isDesktopUserAgent(userAgent: String?): Boolean {
    // SY -->
    RustWave3.isDesktopUserAgent(userAgent)?.let { return it }
    // SY <--
    if (userAgent.isNullOrBlank()) return false
    val ua = userAgent.lowercase(Locale.ENGLISH) // D20-WV-4 case-insensitive
    if ("mobile" in ua || "iphone" in ua || "ipod" in ua) return false
    if ("android" in ua) return true // Android without Mobile = tablet/desktop claim
    if ("ipad" in ua) return true
    return "windows" in ua || "macintosh" in ua || "mac os x" in ua || "x11" in ua ||
        "linux x86_64" in ua || "linux aarch64" in ua || "linux arm" in ua || "cros" in ua
}

/**
 * The user agent a WebView runs with. A source's desktop user agent is
 * never used in the WebView: the engine is a phone WebView, and a
 * cf_clearance earned under a desktop claim does not validate for the
 * mobile OkHttp requests that follow (and the other way round). One
 * mobile user agent for WebView and OkHttp keeps the clearance valid.
 */
fun webViewUserAgent(sourceUserAgent: String?, defaultUserAgent: String): String {
    // SY -->
    RustWave3.webViewUserAgent(sourceUserAgent, defaultUserAgent)?.let { return it }
    // SY <--
    // P26-301: a desktop default must not leak into the WebView either; keep its Chrome major.
    val effectiveDefault = if (isDesktopUserAgent(defaultUserAgent)) {
        val chromeMajor = CHROME_VERSION_REGEX.find(defaultUserAgent)?.groupValues?.get(1)?.toIntOrNull()
        userAgentForChromeVersion(chromeMajor)
    } else {
        defaultUserAgent
    }
    if (sourceUserAgent.isNullOrBlank() || isDesktopUserAgent(sourceUserAgent)) {
        return effectiveDefault
    }
    val nonChromium = listOf("Firefox/", "FxiOS/", "SamsungBrowser/", "iPhone", "iPad", "CriOS/")
        .any { it in sourceUserAgent }
    if (nonChromium) return effectiveDefault
    val engineMajor = CHROME_VERSION_REGEX.find(effectiveDefault)?.groupValues?.get(1)
    val claimedMajor = CHROME_VERSION_REGEX.find(sourceUserAgent)?.groupValues?.get(1)
    return if (engineMajor != null && claimedMajor != null && engineMajor != claimedMajor) {
        sourceUserAgent.replace("Chrome/$claimedMajor.", "Chrome/$engineMajor.")
    } else {
        sourceUserAgent
    }
}

/** The `Sec-CH-UA-*` values that agree with a claimed user agent. */
internal data class ClientHintProfile(
    val platform: String,
    val platformVersion: String,
    val model: String,
    val mobile: Boolean,
)

internal fun clientHintProfile(userAgent: String): ClientHintProfile {
    // SY -->
    RustWave3.clientHintProfileEncoded(userAgent)?.let { encoded ->
        val parts = encoded.split("\u0001")
        if (parts.size == 4) {
            return ClientHintProfile(parts[0], parts[1], parts[2], parts[3] == "1")
        }
    }
    // SY <--
    return if ("iPhone" in userAgent || "iPad" in userAgent) {
        ClientHintProfile(platform = "iOS", platformVersion = "", model = "iPhone", mobile = true)
    } else if (!isDesktopUserAgent(userAgent) && ("Android" in userAgent || "Mobile" in userAgent)) {
        val androidVersion = """Android (\d+)""".toRegex().find(userAgent)?.groupValues?.get(1) ?: "10"
        ClientHintProfile(
            platform = "Android",
            platformVersion = "$androidVersion.0.0",
            model = if ("; K)" in userAgent) "K" else "",
            mobile = true,
        )
    } else if ("Windows" in userAgent) {
        ClientHintProfile(platform = "Windows", platformVersion = "10.0.0", model = "", mobile = false)
    } else if ("Macintosh" in userAgent) {
        ClientHintProfile(platform = "macOS", platformVersion = "", model = "", mobile = false)
    } else {
        ClientHintProfile(platform = "Linux", platformVersion = "", model = "", mobile = false)
    }
}
// SY <--

/**
 * The brands Chrome [major] sends, as (brand, major version, full version), in Chrome's order. Chromium derives the
 * GREASE brand, its version and the order from the major version (`GenerateBrandVersionList` in
 * components/embedder_support/user_agent_utils.cc), so they can't be the engine's.
 */
internal fun chromeBrandVersions(major: Int, fullVersion: String): List<Triple<String, String, String>> {
    // SY -->
    RustWave3.chromeBrandVersionsEncoded(major, fullVersion)?.let { encoded ->
        val brands = encoded.split("\n").map { line ->
            val parts = line.split("\u0001")
            Triple(parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" }, parts.getOrElse(2) { "" })
        }
        if (brands.size == 3) return brands
    }
    // SY <--
    val greaseVersion = GREASED_VERSIONS[major % GREASED_VERSIONS.size]
    val first = GREASEY_CHARS[major % GREASEY_CHARS.size]
    val second = GREASEY_CHARS[(major + 1) % GREASEY_CHARS.size]
    val grease = "Not${first}A${second}Brand"
    val order = BRAND_ORDERS[major % BRAND_ORDERS.size]
    val brands = arrayOfNulls<Triple<String, String, String>>(3)
    brands[order[0]] = Triple(grease, greaseVersion, "$greaseVersion.0.0.0")
    brands[order[1]] = Triple("Chromium", "$major", fullVersion)
    brands[order[2]] = Triple("Google Chrome", "$major", fullVersion)
    return brands.requireNoNulls().toList()
}

private val GREASEY_CHARS = listOf(" ", "(", ":", "-", ".", "/", ")", ";", "=", "?", "_")
private val GREASED_VERSIONS = listOf("8", "99", "24")
private val BRAND_ORDERS = listOf(
    intArrayOf(0, 1, 2),
    intArrayOf(0, 2, 1),
    intArrayOf(1, 0, 2),
    intArrayOf(1, 2, 0),
    intArrayOf(2, 0, 1),
    intArrayOf(2, 1, 0),
)
private val CHROME_VERSION_REGEX = """Chrome/(\d+)(\.[\d.]+)?""".toRegex()

private fun WebView.getWebViewMajorVersion(): Int {
    val uaRegexMatch = """.*Chrome/(\d+)\..*""".toRegex().matchEntire(getDefaultUserAgentString())
    return if (uaRegexMatch != null && uaRegexMatch.groupValues.size > 1) {
        uaRegexMatch.groupValues[1].toInt()
    } else {
        0
    }
}

// Based on https://stackoverflow.com/a/29218966
private fun WebView.getDefaultUserAgentString(): String {
    val originalUA: String = settings.userAgentString

    // Next call to getUserAgentString() will get us the default
    settings.userAgentString = null
    val defaultUserAgentString = settings.userAgentString

    // Revert to original UA string
    settings.userAgentString = originalUA

    return defaultUserAgentString
}
