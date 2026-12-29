package eu.kanade.tachiyomi.util.system

import io.kotest.matchers.shouldBe
import okhttp3.Headers.Companion.toHeaders
import org.junit.jupiter.api.Test

class WebViewUtilTest {

    // As Chrome 158 and WebView 157 send them
    @Test
    fun `brands follow the claimed version`() {
        chromeBrandVersions(158, "158.0.8127.42") shouldBe listOf(
            Triple("Chromium", "158", "158.0.8127.42"),
            Triple("Not.A/Brand", "24", "24.0.0.0"),
            Triple("Google Chrome", "158", "158.0.8127.42"),
        )
        chromeBrandVersions(157, "157.0.8103.50").map { it.first } shouldBe
            listOf("Not-A.Brand", "Google Chrome", "Chromium")
    }

    // SY -->
    // Regression: a floor of Chrome 149 claimed a newer engine than the
    // WebView on old phones (Redmi, Android 11) actually runs, and
    // Cloudflare looped the challenge forever on the mismatch.
    @Test
    fun `default user agent uses the real engine version, no floor`() {
        userAgentForChromeVersion(120) shouldBe
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/120.0.0.0 Mobile Safari/537.36"
        userAgentForChromeVersion(149) shouldBe
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/149.0.0.0 Mobile Safari/537.36"
        // Unknown engine: fall back to the minimum supported WebView, never above it
        userAgentForChromeVersion(null) shouldBe userAgentForChromeVersion(WebViewUtil.MINIMUM_WEBVIEW_VERSION)
        userAgentForChromeVersion(0) shouldBe userAgentForChromeVersion(WebViewUtil.MINIMUM_WEBVIEW_VERSION)
    }

    @Test
    fun `stored generated user agent from an older build is re-based on the engine`() {
        val stored149 = userAgentForChromeVersion(149)
        sanitizedDefaultUserAgent(stored149, engineChromeVersion = 120) shouldBe userAgentForChromeVersion(120)
        sanitizedDefaultUserAgent(stored149, engineChromeVersion = 149) shouldBe stored149
        sanitizedDefaultUserAgent("", engineChromeVersion = 120) shouldBe userAgentForChromeVersion(120)
        // A user-written custom user agent is theirs; never rewritten
        val custom = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/120.0.0.0 Safari/537.36"
        sanitizedDefaultUserAgent(custom, engineChromeVersion = 120) shouldBe custom
    }

    @Test
    fun `desktop source user agent never reaches the webview`() {
        val mobile = userAgentForChromeVersion(120)
        val desktop = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/149.0.0.0 Safari/537.36"
        isDesktopUserAgent(desktop) shouldBe true
        isDesktopUserAgent(mobile) shouldBe false
        isDesktopUserAgent(null) shouldBe false
        webViewUserAgent(desktop, mobile) shouldBe mobile
        webViewUserAgent(null, mobile) shouldBe mobile
        webViewUserAgent("", mobile) shouldBe mobile
        // P26-301: a desktop *default* also never reaches the WebView;
        // it is re-based on a mobile UA with the same Chrome major.
        webViewUserAgent(null, desktop) shouldBe userAgentForChromeVersion(149)
        webViewUserAgent(desktop, desktop) shouldBe userAgentForChromeVersion(149)
        // A mobile source user agent stays, so WebView and OkHttp agree
        val sourceMobile = "Mozilla/5.0 (Linux; Android 13; Pixel 7) Chrome/120.0.0.0 Mobile Safari/537.36"
        webViewUserAgent(sourceMobile, mobile) shouldBe sourceMobile
    }

    @Test
    fun `client hints agree with the claimed user agent`() {
        clientHintProfile(userAgentForChromeVersion(120)) shouldBe
            ClientHintProfile(platform = "Android", platformVersion = "10.0.0", model = "K", mobile = true)
        val desktop = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/149.0.0.0 Safari/537.36"
        clientHintProfile(desktop).mobile shouldBe false
        clientHintProfile(desktop).platform shouldBe "Windows"
        clientHintProfile(desktop).model shouldBe ""
    }

    @Test
    fun `session headers only go back to the source origin`() {
        val headers = mapOf(
            "Cookie" to "session=secret",
            "Authorization" to "Bearer secret",
            "User-Agent" to "ua",
            "Referer" to "https://example.com/",
        )
        val source = "https://example.com"
        // Same origin, explicit default port included: everything goes
        headersForUrl(headers, source, "https://example.com/manga/1") shouldBe headers
        headersForUrl(headers, source, "https://example.com:443/manga/1") shouldBe headers
        // Another host, an http downgrade, another port, a lookalike
        // subdomain and an unknown source all lose the session headers
        val stripped = mapOf("User-Agent" to "ua", "Referer" to "https://example.com/")
        headersForUrl(headers, source, "https://evil.example/manga/1") shouldBe stripped
        headersForUrl(headers, source, "http://example.com/manga/1") shouldBe stripped
        headersForUrl(headers, source, "https://example.com:8443/manga/1") shouldBe stripped
        headersForUrl(headers, source, "https://sub.example.com/manga/1") shouldBe stripped
        headersForUrl(headers, null, "https://example.com/manga/1") shouldBe stripped
        headersForUrl(headers, source, "content://example.com/x") shouldBe stripped
        headersForUrl(headers, source, null) shouldBe stripped
    }

    @Test
    fun `redacted host drops path and query`() {
        redactedHost("https://example.com/manga/1?token=secret") shouldBe "example.com"
        redactedHost(null) shouldBe "unknown"
        redactedHost("not a url") shouldBe "unknown"
    }

    @Test
    fun `only https urls are secure`() {
        eu.kanade.tachiyomi.network.isHttpsUrl("https://example.com/index.json") shouldBe true
        eu.kanade.tachiyomi.network.isHttpsUrl("http://example.com/index.json") shouldBe false
        eu.kanade.tachiyomi.network.isHttpsUrl("example.com/index.json") shouldBe false
        eu.kanade.tachiyomi.network.isHttpsUrl("") shouldBe false
    }

    @Test
    fun `non-chromium and stale chrome source user agents are re-based (F1)`() {
        val mobile = userAgentForChromeVersion(120)
        val firefox = "Mozilla/5.0 (Android 13; Mobile; rv:130.0) Gecko/130.0 Firefox/130.0"
        val iphone = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 Safari/604.1"
        val samsung = "Mozilla/5.0 (Linux; Android 13; SM-S918B) AppleWebKit/537.36 Chrome/115.0.0.0 " +
            "Mobile Safari/537.36 SamsungBrowser/23.0"
        webViewUserAgent(firefox, mobile) shouldBe mobile
        webViewUserAgent(iphone, mobile) shouldBe mobile
        webViewUserAgent(samsung, mobile) shouldBe mobile
        // Stale Chrome claim keeps the rest, version re-based on the engine
        val stale = "Mozilla/5.0 (Linux; Android 13; Pixel 7) Chrome/149.0.0.0 Mobile Safari/537.36"
        webViewUserAgent(stale, mobile) shouldBe
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) Chrome/120.0.0.0 Mobile Safari/537.36"
        clientHintProfile(iphone).platform shouldBe "iOS"
        clientHintProfile(iphone).mobile shouldBe true
    }
    // SY <--

    // P20-WV-03/04 dugaan: lowercase/tablet desktop UA + unsafe headers filtered
    @Test
    fun `desktop detection and header filter audit20`() {
        isDesktopUserAgent("mozilla/5.0 (windows nt 10.0) chrome/120 safari/537.36") shouldBe true
        isDesktopUserAgent("Mozilla/5.0 (Linux; Android 13; SM-X710) Chrome/120 Safari/537.36") shouldBe true
        isDesktopUserAgent("Mozilla/5.0 (Linux; Android 13; Pixel 7) Chrome/120 Mobile Safari/537.36") shouldBe false
        val filtered = mapOf(
            "Authorization" to "Bearer x",
            "Connection" to "Upgrade, HTTP2-Settings",
            "Sec-Fetch-Mode" to "cors",
            "Available-Dictionary" to "abc",
            "Accept-Encoding" to "gzip, shared-brotli",
            "X-Custom" to "1",
        ).toHeaders().toWebViewHeaders()
        filtered.keys shouldBe setOf("Authorization", "X-Custom")
    }
}
