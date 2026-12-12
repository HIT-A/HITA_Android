package cn.limpu.hita.data.source.web.notice

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CampusNoticeTransportInstrumentedTest {
    private val page = "http://info.hitsz.edu.cn/content.jsp?wbnewsid=1"
    private val file = "http://info.hitsz.edu.cn/system/_content/download.jsp?wbfileid=2"

    private fun transport(respond: (Request) -> Response): CampusNoticeTransport {
        val client = OkHttpClient.Builder().addInterceptor { respond(it.request()) }.build()
        return CampusNoticeTransport(client) { "session=fixture" }
    }

    private fun Request.response(body: String, type: String = "application/pdf", redirect: String? = null): Response =
        Response.Builder().request(this).protocol(Protocol.HTTP_1_1)
            .code(if (redirect == null) 200 else 302).message("fixture")
            .apply { if (redirect != null) header("Location", redirect) }
            .body(body.toResponseBody(type.toMediaType())).build()

    @Test fun sessionAndRefererDoNotFollowCrossHostDownloadRedirects() = runBlocking {
        val requests = mutableListOf<Request>()
        val source = transport { request ->
            requests.add(request)
            if (requests.size == 1) request.response("", redirect = "https://files.hitsz.edu.cn/file.pdf")
            else request.response("fixture")
        }
        val sink = ByteArrayOutputStream()
        source.saveFile(page, file) { sink }
        assertEquals("fixture", sink.toString("UTF-8"))
        assertEquals(2, requests.size)
        assertEquals("session=fixture", requests.first().header("Cookie"))
        assertEquals(page, requests.first().header("Referer"))
        assertEquals(null, requests.last().header("Cookie"))
        assertEquals(null, requests.last().header("Referer"))
    }

    @Test fun redirectToLoginAndHtmlMasqueradingAsPdfNeverWriteTheFile() = runBlocking {
        val sources = listOf(
            transport { it.response("", redirect = "https://ids.hit.edu.cn/authserver/login") },
            transport { it.response("<html>登录</html>", "text/html") },
            transport { it.response("  <!DOCTYPE html><html>登录</html>") },
            transport { it.response("<!-- portal --><input type='password'>") },
            transport { it.response("", redirect = "https://ids.hit.edu.cn/authserver/reAuthentication") },
        )
        for (source in sources) {
            val failure = runCatching { source.saveFile(page, file) { error("file must stay unopened") } }.exceptionOrNull()
            assertTrue(failure is CampusNoticeLoginRequired)
        }
    }

    @Test fun externalRedirectAndCrossCampusArticleAreNotFetched() = runBlocking {
        var hits = 0
        val source = transport {
            hits++
            it.response("", redirect = "https://untrusted.example/doc.pdf")
        }
        val result = runCatching { source.saveFile(page, file) { error("cannot write") } }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(1, hits)
        val otherSchool = transport {
            hits++
            it.response("", redirect = "https://today.hit.edu.cn/article/2026/12/10/42")
        }
        assertTrue(runCatching { otherSchool.page(page, article = true) }.exceptionOrNull() is IOException)
        assertEquals(2, hits)
    }

    @Test fun portalReturningLoginWithStatus200StillRequiresAuthentication() {
        val source = transport { it.response("<form><input type='password'></form>", "text/html") }
        assertTrue(runCatching { source.page(page, article = true) }.exceptionOrNull() is CampusNoticeLoginRequired)
    }
}
