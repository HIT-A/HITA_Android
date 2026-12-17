package cn.limpu.hita.ui.eas.login

import android.graphics.Bitmap
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 只加载本地 HTML。分别覆盖普通表单、二次验证以及两种教务入口的单次回跳。 */
@RunWith(AndroidJUnit4::class)
class ShenzhenWebNavigationInstrumentedTest {
    @Test fun proxyLoginKeepsOneUserAgent() = verifyNavigation("jw-hitsz-edu-cn.hitsz.edu.cn")
    @Test fun directLoginKeepsOneUserAgent() = verifyNavigation("jw.hitsz.edu.cn")

    private fun verifyNavigation(host: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val finished = LinkedBlockingQueue<String>()
        val starts = mutableListOf<String>()
        lateinit var browser: WebView
        lateinit var initialAgent: String
        instrumentation.runOnMainSync {
            browser = WebView(ApplicationProvider.getApplicationContext())
            browser.settings.blockNetworkLoads = true
            WebViewLoginActivity.prepareShenzhenBrowser(browser)
            initialAgent = browser.settings.userAgentString
            browser.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) {
                    starts.add(url)
                    WebViewLoginActivity.updateShenzhenRendering(view, url)
                }

                override fun onPageFinished(view: WebView, url: String) {
                    finished.add(url)
                }
            }
        }

        fun load(url: String, layer: Int, body: String) {
            instrumentation.runOnMainSync {
                starts.clear()
                browser.loadDataWithBaseURL(url, "<html><body>$body</body></html>", "text/html", "UTF-8", null)
            }
            assertEquals(url, finished.poll(15, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                assertEquals(listOf(url), starts)
                assertEquals(initialAgent, browser.settings.userAgentString)
                assertEquals(layer, browser.layerType)
            }
        }

        try {
            assertTrue(initialAgent.contains("Windows"))
            load("https://$host/authentication/main", View.LAYER_TYPE_SOFTWARE, "教务")
            if (host != "jw.hitsz.edu.cn") {
                load("https://trust.hitsz.edu.cn/portal/index", View.LAYER_TYPE_SOFTWARE, "门户")
            }
            val ids = "https://ids-hit-edu-cn-s.hitsz.edu.cn/authserver"
            load("$ids/login", View.LAYER_TYPE_NONE, "<form><input type=password></form>")
            load("$ids/reAuthCheck/verify", View.LAYER_TYPE_NONE, "<input autocomplete=one-time-code>")
            load("https://$host/cas?ticket=fixture", View.LAYER_TYPE_SOFTWARE, "教务首页")
        } finally {
            instrumentation.runOnMainSync { browser.destroy() }
        }
    }
}
