package eu.kanade.tachiyomi.network.interceptor

import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class CloudflareRetryGuardInterceptorTest {

    private val mobileUa = "Mozilla/5.0 (Linux; Android 14; Pixel) AppleWebKit/537.36 Mobile Safari/537.36"
    private val desktopUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0 Safari/537.36"

    private fun runGuard(request: Request): Request {
        var proceeded: Request? = null
        val chain = mockk<Interceptor.Chain> {
            every { request() } returns request
            every { proceed(any()) } answers {
                proceeded = firstArg()
                Response.Builder()
                    .request(firstArg())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .build()
            }
        }
        CloudflareRetryGuardInterceptor { mobileUa }.intercept(chain)
        return proceeded!!
    }

    @Test
    fun `desktop user agent from an extension interceptor is replaced on retry`() {
        val request = Request.Builder()
            .url("https://example.com/")
            .header("User-Agent", desktopUa)
            .tag(CloudflareRetryTag::class.java, CloudflareRetryTag)
            .build()

        runGuard(request).header("User-Agent") shouldBe mobileUa
    }

    @Test
    fun `ordinary requests keep their user agent`() {
        val request = Request.Builder()
            .url("https://example.com/")
            .header("User-Agent", desktopUa)
            .build()

        runGuard(request).header("User-Agent") shouldBe desktopUa
    }

    @Test
    fun `mobile user agent on retry is kept`() {
        val customMobile = "Mozilla/5.0 (Linux; Android 13) Mobile"
        val request = Request.Builder()
            .url("https://example.com/")
            .header("User-Agent", customMobile)
            .tag(CloudflareRetryTag::class.java, CloudflareRetryTag)
            .build()

        runGuard(request).header("User-Agent") shouldBe customMobile
    }
}
