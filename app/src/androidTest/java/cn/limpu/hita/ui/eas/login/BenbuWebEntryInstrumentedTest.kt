package cn.limpu.hita.ui.eas.login

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.source.web.eas.BenbuGateway
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class BenbuWebEntryInstrumentedTest {
    @Test fun signOutTargetsBothHttpsHostsButNotSharedIdentity() {
        val domains = EASRepository.WEB_SESSION_COOKIE_TARGETS.getValue(EASToken.Campus.BENBU).map { it.first }
        assertTrue(BenbuGateway.TEACHING_BASE in domains)
        assertTrue(BenbuGateway.PORTAL_BASE in domains)
        assertTrue("https://ids.hit.edu.cn" !in domains)
    }

    /** 只在无账号的空白模拟器上显式开启。仅观察页面状态，不输入账号、读取表单值或保存 URL。 */
    @Test fun publicEntryShowsAuthenticationBeforeAnySubmission() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("benbuPublicEntry") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, WebViewLoginActivity::class.java).apply {
            putExtra(WebViewLoginActivity.EXTRA_CAMPUS, "BENBU")
            putExtra(WebViewLoginActivity.EXTRA_STUDENT_TYPE, "1")
        }
        val state = AtomicReference("waiting")
        ActivityScenario.launch<WebViewLoginActivity>(intent).use { scenario ->
            val until = SystemClock.elapsedRealtime() + 45_000L
            while (SystemClock.elapsedRealtime() < until && state.get() !in setOf("form", "400")) {
                SystemClock.sleep(500)
                scenario.onActivity { activity ->
                    val view = findBrowser(activity.window.decorView) ?: return@onActivity
                    val uri = Uri.parse(view.url.orEmpty())
                    if (uri.scheme != "https" || uri.host?.endsWith(".hit.edu.cn") != true) return@onActivity
                    view.evaluateJavascript(
                        """(function(){
                            if (!document.body) return "loading";
                            if (/400\s+Bad Request/i.test(document.body.innerText)) return "400";
                            if (/ERR_[A-Z_]+/.test(document.body.innerText)) return "network error";
                            var visible = Array.from(document.querySelectorAll('input[type=password],input[autocomplete=username]'))
                                .some(function(e){ return e.getBoundingClientRect().width > 0; });
                            return visible || /扫码登录|账号登录|密码登录|统一身份认证登录|验证码登录/.test(document.body.innerText)
                                ? "form" : "loading";
                        })();""".trimIndent()
                    ) { value -> state.set(value.trim('"')) }
                }
            }
            assertEquals("Public login page", "form", state.get())
        }
    }

    private fun findBrowser(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findBrowser(view.getChildAt(i))?.let { return it }
        }
        return null
    }
}
