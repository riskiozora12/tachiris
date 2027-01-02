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
    fun `gallery with no title anywhere gets a clear placeholder`() {
        title(
            """<table><tr><td><img src="x.jpg"></td>""" +
                """<td><a href="/g/1/abc/"></a></td></tr></table>""",
        ) shouldBe "Untitled gallery"
    }
}
