package cn.limpu.hita.data.source.web.eas

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EASWebSourceUserMeFallbackTest {
    @Test
    fun `user me falls back to direct only when configured response is unusable and no host override is set`() {
        val production = EASWebSource()
        assertTrue(production.shouldRetryShenzhenUserMeDirect(responseUsable = false))
        assertFalse(production.shouldRetryShenzhenUserMeDirect(responseUsable = true))

        // 测试显式指定 webHostOverride 时不允许触发真实外网直连请求。
        val overridden = EASWebSource(webHostOverride = "http://127.0.0.1:1")
        assertFalse(overridden.shouldRetryShenzhenUserMeDirect(responseUsable = false))
    }
}
