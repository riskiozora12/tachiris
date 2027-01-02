package eu.kanade.tachiyomi.source.online.all

import io.kotest.matchers.shouldBe
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test

class EHentaiTitleTest {

    private fun title(html: String): String {
        val body = Jsoup.parse(html).selectFirst("tr")!!
        return EHentai.galleryTitle(
            body,
            body.selectFirst("img")!!,
            body.selectFirst("a")!!,
        )
    }

    @Test
    fun `visible title element wins`() {
        title(
            """<table><tr><td class="gl2c"><div class="glthumb"><img src="x.jpg"></div></td>""" +
                """<td class="gl3c"><a href="/g/1/abc/"><div class="glink">Real Title</div></a></td></tr></table>""",
        ) shouldBe "Real Title"
    }

    @Test
    fun `thumbnail without title attribute falls back to alt`() {
        title(
            """<table><tr><td><img src="x.jpg" alt="Alt Title"></td>""" +
                """<td><a href="/g/1/abc/"></a></td></tr></table>""",
        ) shouldBe "Alt Title"
    }

    @Test
    fun `thumbnail layout card title is read from glink`() {
        val body = Jsoup.parse(
            """<div class="itg gld"><div class="gl1t"><a href="/g/1/abc/">""" +
                """<div class="gl4t glname glink">Thumb Title</div></a>""" +
                """<div class="gl3t"><a href="/g/1/abc/"><img src="x.jpg"></a></div></div></div>""",
        ).selectFirst(".gl1t")!!
        EHentai.galleryTitle(body, body.selectFirst("img")!!, body.selectFirst("a")!!) shouldBe "Thumb Title"
    }

    @Test
    fun `minimal plus row title is read from glink`() {
        title(
            """<table><tr><td class="gl2m"><div class="glthumb"><img src="x.jpg"></div></td>""" +
                """<td class="gl3m glname"><a href="/g/1/abc/"><div class="glink">Minimal Title</div></a></td></tr></table>""",
        ) shouldBe "Minimal Title"
    }

    @Test
    fun `extended row title is read from glink`() {
        title(
            """<table><tr><td class="gl1e"><a href="/g/1/abc/"><img src="x.jpg"></a></td>""" +
                """<td class="gl2e"><div><a href="/g/1/abc/"><div class="gl4e glname">""" +
                """<div class="glink">Extended Title</div></div></a></div></td></tr></table>""",
        ) shouldBe "Extended Title"
    }

    @Test
    fun `gallery with no title anywhere gets a clear placeholder`() {
        title(
            """<table><tr><td><img src="x.jpg"></td>""" +
                """<td><a href="/g/1/abc/"></a></td></tr></table>""",
        ) shouldBe "Untitled gallery"
    }
}
