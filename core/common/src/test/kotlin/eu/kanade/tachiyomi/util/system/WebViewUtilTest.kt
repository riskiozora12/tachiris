package eu.kanade.tachiyomi.util.system

import io.kotest.matchers.shouldBe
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
    // SY <--
}
