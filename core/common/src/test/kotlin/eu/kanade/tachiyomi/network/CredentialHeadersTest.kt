package eu.kanade.tachiyomi.network

import io.kotest.matchers.shouldBe
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Test

class CredentialHeadersTest {

    private val headers = Headers.Builder()
        .add("Cookie", "session=secret")
        .add("Authorization", "Bearer secret")
        .add("Referer", "https://example.com/")
        .build()

    @Test
    fun `credentials stay on the issuing domain and its subdomains`() {
        "e-hentai.org".isHostInDomains(listOf("e-hentai.org", "exhentai.org")) shouldBe true
        "api.e-hentai.org".isHostInDomains(listOf("e-hentai.org", "exhentai.org")) shouldBe true
        "EXHENTAI.ORG.".isHostInDomains(listOf("exhentai.org")) shouldBe true
    }

    @Test
    fun `credentials do not leak to CDNs or look-alike hosts`() {
        "ehgt.org".isHostInDomains(listOf("e-hentai.org", "exhentai.org")) shouldBe false
        "e-hentai.org.evil.example".isHostInDomains(listOf("e-hentai.org")) shouldBe false
        "note-hentai.org".isHostInDomains(listOf("e-hentai.org")) shouldBe false
        "".isHostInDomain("e-hentai.org") shouldBe false
        "e-hentai.org".isHostInDomain("") shouldBe false
    }

    @Test
    fun `same site covers www source with cdn subdomain and the reverse`() {
        "cdn.example.com".isSameSiteAs("www.example.com") shouldBe false
        "cdn.example.com".isSameSiteAs("example.com") shouldBe true
        "example.com".isSameSiteAs("www.example.com") shouldBe true
        "uploads.mangadex.org".isSameSiteAs("api.mangadex.org") shouldBe false
        "example.com.evil.example".isSameSiteAs("example.com") shouldBe false
    }

    @Test
    fun `stripping removes only credentials and keeps referer`() {
        val stripped = headers.withoutCredentialsUnlessSameSite(
            "https://cdn.third-party.example/cover.jpg".toHttpUrl(),
            "https://example.com",
        )
        stripped["Cookie"] shouldBe null
        stripped["Authorization"] shouldBe null
        stripped["Referer"] shouldBe "https://example.com/"
    }

    @Test
    fun `credentials are kept for a same-site image`() {
        val kept = headers.withoutCredentialsUnlessSameSite(
            "https://cdn.example.com/cover.jpg".toHttpUrl(),
            "https://example.com",
        )
        kept["Cookie"] shouldBe "session=secret"
        kept["Authorization"] shouldBe "Bearer secret"
    }

    @Test
    fun `an unparseable base url strips credentials instead of trusting them`() {
        val stripped = headers.withoutCredentialsUnlessSameSite(
            "https://example.com/cover.jpg".toHttpUrl(),
            "not a url",
        )
        stripped["Cookie"] shouldBe null
        headers.withoutCredentialsUnlessSameSite(
            "https://example.com/cover.jpg".toHttpUrl(),
            null,
        )["Authorization"] shouldBe null
    }
}
