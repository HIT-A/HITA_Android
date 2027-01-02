package cn.limpu.hita.ui.eas.login

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EasRememberMeInstrumentedTest {
    @Test fun nativeCheckboxIsCheckedOnceAndEmitsRealChange() = Page("""
        <label><input id="rememberMe" type="checkbox"
          onchange="window.changes=(window.changes||0)+1">14天免登录</label>
    """).use { page ->
        repeat(4) { page.runRememberMe() }
        assertEquals("true", page.eval("document.getElementById('rememberMe').checked"))
        assertEquals("1", page.eval("window.changes"))
    }

    @Test fun hiddenNativeCheckboxUsesItsVisibleAssociatedLabel() = Page("""
        <input id="choice" type="checkbox" style="display:none">
        <label for="choice">记住我</label>
    """).use { page ->
        repeat(4) { page.runRememberMe() }
        assertEquals("true", page.eval("document.getElementById('choice').checked"))
    }

    @Test fun ariaCheckboxIsNotToggledOffByRepeatedInjection() = Page("""
        <div id="choice" role="checkbox" aria-checked="false"
          onclick="window.clicks=(window.clicks||0)+1; this.setAttribute('aria-checked', this.getAttribute('aria-checked')==='true'?'false':'true')">
          14天免登录
        </div>
    """).use { page ->
        repeat(4) { page.runRememberMe() }
        assertEquals("\"true\"", page.eval("document.getElementById('choice').getAttribute('aria-checked')"))
        assertEquals("1", page.eval("window.clicks"))
    }

    @Test fun unknownStateControlIsNotClickedOrReportedAsChecked() = Page("""
        <span onclick="window.clicked=true">14天免登录</span>
    """).use { page ->
        repeat(4) { assertTrue(page.runRememberMe().contains("none")) }
        assertEquals("false", page.eval("window.clicked===true"))
    }

    @Test fun mfaTrustDeviceIsNeverSelected() = Page("""
        <label><input id="rememberDevice" type="checkbox">记住／信任设备</label>
        <div role="checkbox" aria-checked="false" onclick="window.clicked=true">Remember this device</div>
    """).use { page ->
        repeat(4) { page.runRememberMe() }
        assertEquals("false", page.eval("document.getElementById('rememberDevice').checked"))
        assertEquals("false", page.eval("window.clicked===true"))
    }

    @Test fun laterRetriesRespectUserUncheckingTheOption() = Page("""
        <label><input id="rememberMe" type="checkbox" checked>记住我</label>
    """).use { page ->
        page.runRememberMe()
        page.eval("document.getElementById('rememberMe').click()")
        repeat(3) { page.runRememberMe() }
        assertEquals("false", page.eval("document.getElementById('rememberMe').checked"))
    }

    @Test fun retriesWaitForLateRenderedControl() = Page("<div id='root'></div>").use { page ->
        assertTrue(page.runRememberMe().contains("none"))
        page.eval("document.getElementById('root').innerHTML='<label><input id=rememberMe type=checkbox>记住我</label>'")
        repeat(3) { page.runRememberMe() }
        assertEquals("true", page.eval("document.getElementById('rememberMe').checked"))
    }

    @Test fun delayedAutofillDoesNotReplaceManualCredentialsOrSubmitThem() = Page("""
        <form onsubmit="window.submitted=true; return false">
          <input id="username" value="manual-account"><input type="password" value="manual-password">
          <button type="submit">登录</button>
        </form>
    """).use { page ->
        page.eval(EasWebCredentialPolicy.autofillAndSubmitScript("saved-account", "saved-password"))
        assertEquals("\"manual-account\"", page.eval("document.getElementById('username').value"))
        assertEquals("\"manual-password\"", page.eval("document.querySelector('input[type=password]').value"))
        assertEquals("false", page.eval("window.submitted===true"))
    }

    @Test fun emptyLoginFormStillFillsAndSubmitsSavedCredentials() = Page("""
        <form onsubmit="window.submitted=true; return false">
          <input id="username"><input type="password"><button type="submit">登录</button>
        </form>
    """).use { page ->
        page.eval(EasWebCredentialPolicy.autofillAndSubmitScript("saved-account", "saved-password"))
        assertEquals("\"saved-account\"", page.eval("document.getElementById('username').value"))
        assertEquals("\"saved-password\"", page.eval("document.querySelector('input[type=password]').value"))
        assertEquals("true", page.eval("window.submitted===true"))
    }

    @Test fun shenzhenPortalLeavesOtpAndTrustDeviceControlsAlone() = Page("""
        <input id="code" inputmode="numeric">
        <label><input type="checkbox">设备选项</label>
        <button onclick="window.clicked=true">登录</button>
    """).use { page ->
        page.eval("location.hash='/login'")
        val script = ShenzhenTrustPortalAutoLogin.buildLoginScript()
        assertTrue(page.eval(script).contains("requiresInteraction"))
        page.eval("document.getElementById('code').remove(); document.querySelector('input').name='trustDevice'")
        assertTrue(page.eval(script).contains("requiresInteraction"))
        assertEquals("false", page.eval("document.querySelector('input').checked"))
        assertEquals("false", page.eval("window.clicked===true"))
    }

    @Test fun shenzhenPortalDoesNotToggleTheAgreementBackOff() = Page("""
        <label><input type="checkbox">同意 aTrust 用户协议</label>
        <button onclick="window.clicked=document.querySelector('input').checked">登录</button>
    """).use { page ->
        page.eval("location.hash='/login'")
        page.eval(ShenzhenTrustPortalAutoLogin.buildLoginScript())
        assertEquals("true", page.eval("window.clicked"))
    }

    @Test fun shenzhenCasFillsWithoutSubmittingAndLeavesVerificationAlone() {
        for (base in listOf(
            "https://ids-hit-edu-cn-s.hitsz.edu.cn/authserver/login",
            "https://ids.hit.edu.cn/authserver/login",
        )) {
            Page("""
                <form onsubmit="window.sent=true;return false">
                  <input name="username" id="user"><input type="password" id="pass">
                  <button type="submit" onclick="window.sent=true">登录</button>
                </form>
            """, base).use { page ->
                val fill = ShenzhenWebHandoff.autofillScript("student", "dummy")
                assertEquals("true", page.eval(fill))
                assertEquals("true", page.eval("user.value === 'student' && pass.value === 'dummy' && !window.sent"))
                page.eval("document.forms[0].reset();document.body.insertAdjacentHTML('beforeend','<input autocomplete=one-time-code>')")
                assertEquals("false", page.eval(fill))
                assertEquals("true", page.eval("!user.value && !pass.value && !window.sent"))
            }
        }
    }

    @Test fun mobileCasRememberMeSpanCheckedOnceAndTrustDeviceUntouched() = Page("""
        <input type="checkbox" name="rememberMe" id="rememberMe" value="true"
          onchange="window.changes=(window.changes||0)+1"/><span class="rememberMe_font m_font">7天免登录</span>
        <input type="checkbox" id="trustDevice"/><span>信任此设备</span>
    """).use { page ->
        repeat(3) { page.runRememberMe() }
        assertEquals("true", page.eval("document.getElementById('rememberMe').checked"))
        assertEquals("1", page.eval("window.changes"))
        assertEquals("false", page.eval("document.getElementById('trustDevice').checked"))
    }

    @Test fun shenzhenPortalShellNeedsPositiveEvidenceAndNoVisibleChallenge() = Page("""
        <div id="panel"></div>
    """).use { page ->
        val probe = ShenzhenWebHandoff.pageReadyScript("https://trust.hitsz.edu.cn/portal/index")
        assertEquals("false", page.eval(probe))
        page.eval("panel.innerHTML='<button>退出登录</button><input>'")
        assertEquals("false", page.eval(probe))
        page.eval("panel.querySelector('input').remove()")
        assertEquals("true", page.eval(probe))
    }

    @Test fun shenzhenSameUrlWaitsForOtpToDisappearWithoutClicking() = Page("""
        <div id="verify" role="dialog"><input placeholder="短信验证码"></div>
        <button onclick="window.sent=true">统一身份认证登录</button>
    """).use { page ->
        val probe = ShenzhenWebHandoff.pageReadyScript("https://trust.hitsz.edu.cn/portal/#!/service")
        val landing = ShenzhenWebHandoff.pageReadyScript("https://jw.hitsz.edu.cn/cas")
        assertEquals("false", page.eval(probe))
        assertEquals("false", page.eval(landing))
        page.eval(ShenzhenWebAutoLogin.buildClickScript("1", true, true))
        assertEquals("true", page.eval("!window.sent"))
        page.eval("document.getElementById('verify').style.display='none'")
        assertEquals("true", page.eval(probe))
        assertEquals("true", page.eval(landing))
    }

    private class Page(html: String, baseUrl: String = "https://ids.hit.edu.cn/authserver/login") : AutoCloseable {
        private val instrumentation = InstrumentationRegistry.getInstrumentation()
        private lateinit var webView: WebView

        init {
            val loaded = CountDownLatch(1)
            instrumentation.runOnMainSync {
                webView = WebView(ApplicationProvider.getApplicationContext())
                webView.settings.javaScriptEnabled = true
                webView.layout(0, 0, 800, 600)
                webView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) { loaded.countDown() }
                }
                webView.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null)
            }
            assertTrue("Fixture page must load", loaded.await(15, TimeUnit.SECONDS))
        }

        fun eval(script: String): String {
            val done = CountDownLatch(1)
            var result = "null"
            instrumentation.runOnMainSync {
                webView.evaluateJavascript(script) { result = it; done.countDown() }
            }
            assertTrue("JavaScript must finish", done.await(5, TimeUnit.SECONDS))
            return result
        }

        fun runRememberMe() = eval(EasWebCredentialPolicy.rememberMeScript())
        override fun close() = instrumentation.runOnMainSync { webView.destroy() }
    }
}
