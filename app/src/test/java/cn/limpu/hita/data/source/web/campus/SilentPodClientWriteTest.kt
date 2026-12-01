package cn.limpu.hita.data.source.web.campus

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class SilentPodClientWriteTest {
    @Test
    fun `gateway failure is not retried for a write request`() = runBlocking {
        var calls = 0
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                calls++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(502)
                    .message("Bad Gateway")
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()
        val client = SilentPodClient(http)

        try {
            client.createContact(
                cookieHeader = "${SilentPodSessionPolicy.SESSION_COOKIE}=fixture",
                name = "同学",
                cardNo = "123456",
                baseUrl = "https://example.invalid",
            )
            fail("expected gateway failure")
        } catch (failure: SilentPodException) {
            assertEquals(SilentPodFailureKind.GATEWAY, failure.kind)
        }

        assertEquals(1, calls)
    }
}
