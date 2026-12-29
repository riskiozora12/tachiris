package exh.util

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.util.DataSaver.Companion.getImage
import exh.util.DataSaver.Companion.withImage
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * SY-specific file
 */
class DataSaverTest {

    private val originalUrl = "https://cdn.example.com/page1.jpg"
    private val proxySaver = object : DataSaver {
        override fun compress(imageUrl: String) = "https://wsrv.nl/?url=$imageUrl"
    }

    private fun okResponse(url: String) = Response.Builder()
        .request(Request.Builder().url(url).build())
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body("image".toResponseBody())
        .build()

    private fun sourceFailingOnProxy(failure: () -> Throwable): HttpSource {
        val source = mockk<HttpSource>()
        coEvery { source.getImage(any(), any()) } answers {
            val page = firstArg<Page>()
            if (page.imageUrl!!.contains("wsrv.nl")) throw failure()
            okResponse(page.imageUrl!!)
        }
        return source
    }

    @Test
    fun `proxy 404 falls back to the original image`() = runTest {
        val page = Page(0, imageUrl = originalUrl)
        val response = sourceFailingOnProxy { HttpException(404) }.getImage(page, dataSaver = proxySaver)
        response.code shouldBe 200
        page.imageUrl shouldBe originalUrl
    }

    @Test
    fun `proxy io failure falls back to the original image`() = runTest {
        val page = Page(0, imageUrl = originalUrl)
        val response = sourceFailingOnProxy { IOException("proxy down") }.getImage(page, dataSaver = proxySaver)
        response.code shouldBe 200
        page.imageUrl shouldBe originalUrl
    }

    @Test
    fun `truncated proxy body falls back to the original image`() = runTest {
        // E-NEW-001: the proxy answers 200, the failure only surfaces while
        // the body is being consumed.
        val source = mockk<HttpSource>()
        coEvery { source.getImage(any(), any()) } answers {
            okResponse(firstArg<Page>().imageUrl!!)
        }
        val page = Page(0, imageUrl = originalUrl)
        val attempts = mutableListOf<Boolean>()
        val body = source.withImage(page, dataSaver = proxySaver) { response, isFallback ->
            attempts += isFallback
            if (!isFallback) throw IOException("unexpected end of stream")
            response.body.string()
        }
        body shouldBe "image"
        attempts shouldBe listOf(false, true)
        page.imageUrl shouldBe originalUrl
    }

    @Test
    fun `original failure still surfaces after proxy fallback`() = runTest {
        val source = mockk<HttpSource>()
        coEvery { source.getImage(any(), any()) } answers {
            val page = firstArg<Page>()
            if (page.imageUrl!!.contains("wsrv.nl")) {
                okResponse(page.imageUrl!!)
            } else {
                throw HttpException(404)
            }
        }
        val page = Page(0, imageUrl = originalUrl)
        val error = runCatching {
            source.withImage(page, dataSaver = proxySaver) { _, isFallback ->
                if (!isFallback) throw IOException("truncated")
            }
        }.exceptionOrNull()
        (error as HttpException).code shouldBe 404
    }

    @Test
    fun `signed or tokenised urls are sensitive and must not go to wsrv`() {
        // C-01
        hasSensitiveUrlParts("https://cdn.example.com/page1.jpg?token=abc&exp=123") shouldBe true
        hasSensitiveUrlParts("https://user:pass@cdn.example.com/page1.jpg") shouldBe true
        hasSensitiveUrlParts("https://cdn.example.com/page1.jpg#frag") shouldBe true
        hasSensitiveUrlParts("https://cdn.example.com/page1.jpg") shouldBe false
        hasSensitiveUrlParts("not a url ::") shouldBe true
    }

    @Test
    fun `original failure still surfaces when there is no proxy`() = runTest {
        val source = mockk<HttpSource>()
        coEvery { source.getImage(any(), any()) } throws HttpException(404)
        val page = Page(0, imageUrl = originalUrl)
        val error = runCatching { source.getImage(page, dataSaver = DataSaver.NoOp) }.exceptionOrNull()
        (error as HttpException).code shouldBe 404
    }
}
