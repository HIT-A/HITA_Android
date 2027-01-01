package cn.limpu.hita.ui.eas.login

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 使用真实 WebView 导航，禁用联网，按请求标识返回本地手机或桌面页面。 */
@RunWith(AndroidJUnit4::class)
class ShenzhenWebNavigationInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun proxyLoginUsesMobileForm() = verifyNavigation(
        "jw-hitsz-edu-cn.hitsz.edu.cn", "ids-hit-edu-cn-s.hitsz.edu.cn"
    )

    @Test fun directLoginUsesMobileForm() = verifyNavigation("jw.hitsz.edu.cn", "ids.hit.edu.cn")

    @SuppressLint("SetJavaScriptEnabled")
    private fun verifyNavigation(host: String, ids: String) {
        val finished = LinkedBlockingQueue<String>()
        val starts = mutableListOf<String>()
        val requests = CopyOnWriteArrayList<Pair<String, String?>>()
        lateinit var browser: WebView
        lateinit var controller: ShenzhenLoginBrowser
        lateinit var mobile: String
        lateinit var desktop: String
        var closed = false
        instrumentation.runOnMainSync {
            browser = WebView(ApplicationProvider.getApplicationContext())
            browser.settings.blockNetworkLoads = true
            browser.settings.javaScriptEnabled = true
            mobile = browser.settings.userAgentString
            controller = WebViewLoginActivity.prepareShenzhenBrowser(browser) { closed }
            desktop = browser.settings.userAgentString
            browser.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    controller.shouldOverride(request)

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                    val agent = request.requestHeaders.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
                    if (request.isForMainFrame) requests.add(request.url.toString() to agent)
                    val form = if (agent == mobile) "<input type=password>" else "desktop"
                    val html = "<html><head><meta name='viewport' content='width=device-width'></head><body>$form</body></html>"
                    return WebResourceResponse("text/html", "UTF-8", html.byteInputStream())
                }

                override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) {
                    starts.add(url)
                    controller.pageStarted(url)
                }

                override fun onPageFinished(view: WebView, url: String) {
                    finished.add(url)
                }
            }
        }

        fun navigate(url: String, agent: String, software: Boolean, appEntry: Boolean = false) {
            val count = requests.size
            instrumentation.runOnMainSync {
                starts.clear()
                if (appEntry) controller.loadEntry(url)
                else browser.evaluateJavascript("location.href = '$url'", null)
            }
            assertEquals(url, finished.poll(12, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                assertEquals(listOf(url), starts)
                assertEquals(count + 1, requests.size)
                assertEquals(url, requests.last().first)
                assertEquals(agent, requests.last().second)
                assertEquals(agent, browser.settings.userAgentString)
                assertEquals(if (software) View.LAYER_TYPE_SOFTWARE else View.LAYER_TYPE_NONE, browser.layerType)
            }
        }

        try {
            assertTrue(desktop.contains("Windows"))
            assertTrue(mobile.contains("Android"))
            val entry = "https://$host/authentication/main"
            val login = "https://$ids/authserver/login?service=https%3A%2F%2F$host%2Fcas"
            navigate(entry, desktop, true, appEntry = true)
            if (host != "jw.hitsz.edu.cn") navigate("https://trust.hitsz.edu.cn/portal/index", desktop, true)
            navigate(login, mobile, false)
            navigate("https://$ids/authserver/reAuthCheck/verify", mobile, false)
            // 回跳使用当前标识自然完成，带单次票据的地址只能请求一次。
            navigate("https://$host/cas?ticket=fixture", mobile, true)
            navigate(entry, desktop, true)
            // 弹窗转发和手动重试是应用主动加载，不会回调 shouldOverrideUrlLoading。
            navigate(login, mobile, false, appEntry = true)
            navigate(entry, desktop, true, appEntry = true)
        } finally {
            instrumentation.runOnMainSync { closed = true; browser.destroy() }
        }
    }

    @Test fun directHttpLandingUpgradesToHttpsWithoutTouchingTicketCallback() {
        fun request(url: String, method: String = "GET") = object : WebResourceRequest {
            override fun getUrl() = Uri.parse(url)
            override fun getMethod() = method
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = false
            override fun getRequestHeaders() = emptyMap<String, String>()
        }
        lateinit var view: WebView
        var closed = false
        instrumentation.runOnMainSync {
            view = WebView(ApplicationProvider.getApplicationContext())
            view.settings.blockNetworkLoads = true
            val controller = WebViewLoginActivity.prepareShenzhenBrowser(view) { closed }
            assertTrue(controller.shouldOverride(request("http://jw.hitsz.edu.cn/authentication/main")))
            assertFalse(controller.shouldOverride(request("http://jw.hitsz.edu.cn/casLogin?ticket=fixture")))
            assertFalse(controller.shouldOverride(request("http://jw.hitsz.edu.cn/authentication/main", method = "POST")))
            assertFalse(controller.shouldOverride(request("http://jw-hitsz-edu-cn.hitsz.edu.cn/authentication/main")))
        }
        instrumentation.runOnMainSync {
            closed = true
            view.destroy()
        }
    }

    @Test fun verificationAndNewerNavigationCannotReplayTheLoginForm() {
        val login = "https://ids-hit-edu-cn-s.hitsz.edu.cn/authserver/login"
        fun request(url: String, method: String = "GET", mainFrame: Boolean = true) = object : WebResourceRequest {
            override fun getUrl() = Uri.parse(url)
            override fun getMethod() = method
            override fun isForMainFrame() = mainFrame
            override fun isRedirect() = false
            override fun hasGesture() = false
            override fun getRequestHeaders() = emptyMap<String, String>()
        }
        lateinit var view: WebView
        instrumentation.runOnMainSync {
            view = WebView(ApplicationProvider.getApplicationContext())
            view.settings.blockNetworkLoads = true
            val controller = WebViewLoginActivity.prepareShenzhenBrowser(view) { false }
            assertFalse(controller.shouldOverride(request(login, method = "POST")))
            assertFalse(controller.shouldOverride(request(login, mainFrame = false)))
            assertFalse(controller.shouldOverride(request("$login?ticket=fixture")))
            assertFalse(controller.shouldOverride(request("$login#/verify")))
            assertFalse(controller.shouldOverride(request("https://ids.hit.edu.cn.invalid/authserver/login")))
            assertFalse(controller.shouldOverride(request("https://ids.hit.edu.cn/authserver/reAuthCheck/verify")))
            assertTrue(controller.shouldOverride(request(login)))
            assertFalse(controller.shouldOverride(request("https://jw.hitsz.edu.cn/cas?ticket=fixture")))
        }
        instrumentation.runOnMainSync {
            try {
                assertTrue(view.settings.userAgentString.contains("Windows"))
                assertTrue(view.url.isNullOrEmpty())
            } finally {
                view.destroy()
            }
        }
    }
}
