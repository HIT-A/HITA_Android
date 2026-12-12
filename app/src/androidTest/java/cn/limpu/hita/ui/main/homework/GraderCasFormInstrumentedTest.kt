package cn.limpu.hita.ui.main.homework

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.R
import cn.limpu.hita.data.source.preference.TodoLoginProvider
import cn.limpu.hita.data.source.web.grader.GraderCasLoginPolicy
import cn.limpu.hita.data.source.web.grader.GraderSessionPolicy
import cn.limpu.hita.ui.design.HitaComposeTheme
import java.net.URLEncoder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic HTML only. No school requests, saved credentials or real submissions. */
@RunWith(AndroidJUnit4::class)
class GraderCasFormInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @SuppressLint("SetJavaScriptEnabled")
    @Test fun probeIsReadOnlyAndFillRechecksTheSameDocument() {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            val results = LinkedBlockingQueue<String>()
            val stage = mutableStateOf(0)
            val mounted = LinkedBlockingQueue<Int>()
            lateinit var browser: WebView
            scenario.onActivity { activity ->
                browser = WebView(activity).apply {
                    settings.blockNetworkLoads = true
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            results.add("ready-page")
                        }
                    }
                }
                activity.setContent {
                    HitaComposeTheme {
                        val step = stage.value
                        TodoLoginPage(
                            provider = TodoLoginProvider.GRADER,
                            loading = step % 2 == 0,
                            error = if (step % 2 == 0) null else R.string.grader_form_changed,
                        ) {
                            // Force a new host even if Compose can otherwise reuse the subtree.
                            key(step) {
                                GraderLoginBrowser(browser, officialPage = step % 2 != 0)
                                LaunchedEffect(step) { mounted.add(step) }
                            }
                        }
                    }
                }
            }
            fun awaitHost(step: Int) {
                instrumentation.runOnMainSync { stage.value = step }
                assertEquals(step, mounted.poll(8, TimeUnit.SECONDS))
                instrumentation.waitForIdleSync()
                scenario.onActivity {
                    assertTrue(browser.isAttachedToWindow)
                    val host = browser.parent as ViewGroup
                    assertEquals(step % 2 == 0, host.descendantFocusability == ViewGroup.FOCUS_BLOCK_DESCENDANTS)
                }
            }
            fun evaluate(js: String): String {
                instrumentation.runOnMainSync { browser.evaluateJavascript(js) { results.add(it ?: "null") } }
                return checkNotNull(results.poll(8, TimeUnit.SECONDS))
            }
            try {
                awaitHost(0)
                for ((index, entry) in GraderSessionPolicy.Entry.entries.withIndex()) {
                    val origin = if (entry == GraderSessionPolicy.Entry.DIRECT) GraderCasLoginPolicy.CAS_ORIGIN
                        else GraderCasLoginPolicy.CAS_GATEWAY_ORIGIN
                    val service = "$origin/authserver/oauth2.0/callbackAuthorize?client_id=1463851627464626176" +
                        "&redirect_uri=${encode(GraderCasLoginPolicy.callback(entry))}&response_type=code&state=sample&client_name=CasOAuthClient"
                    val page = "$origin/authserver/login?service=${encode(service)}"
                    assertEquals(service, GraderCasLoginPolicy.loginService(page, entry))
                    val fixture = """
                        <!doctype html><html><body>
                        <form id="loginFromId" method="post">
                            <input type="text" name="username" id="username">
                            <input type="password" name="userPassword" id="password">
                            <input type="text" id="captcha">
                            <button type="button" id="login_submit" onclick="window.clicked=true">Log in</button>
                        </form>
                        <script>window.edits=0; document.addEventListener('input',function(){ window.edits++; });</script>
                        </body></html>
                    """.trimIndent()
                    instrumentation.runOnMainSync { browser.loadDataWithBaseURL(page, fixture, "text/html", "UTF-8", null) }
                    assertEquals("ready-page", results.poll(12, TimeUnit.SECONDS))
                    instrumentation.waitForIdleSync()
                    val probe = GraderCasLoginPolicy.probeScript(service, entry)
                    val fill = GraderCasLoginPolicy.fillScript(service, "sample", "pass", null, entry)
                    assertEquals("\"ready\"", evaluate(probe))
                    assertEquals("true", evaluate("window.edits===0 && !window.clicked && !document.getElementById('password').value"))
                    evaluate("document.forms[0].action='https://example.invalid/login'")
                    assertEquals("\"unsupported\"", evaluate(fill))
                    assertEquals("0", evaluate("window.edits"))
                    evaluate("document.forms[0].removeAttribute('action')")
                    assertEquals("\"filled\"", evaluate(fill))
                    awaitHost(index * 2 + 1)
                    assertEquals("true", evaluate("window.edits===2 && !window.clicked && document.getElementById('password').value==='pass'"))
                    assertEquals("\"unsupported\"", evaluate(probe))
                    assertTrue(evaluate("document.getElementById('captcha').value===''").toBoolean())
                    awaitHost(index * 2 + 2)
                    assertEquals("true", evaluate("window.edits===2 && !window.clicked && document.getElementById('password').value==='pass'"))
                }
            } finally {
                scenario.onActivity { activity ->
                    activity.setContentView(android.widget.FrameLayout(activity))
                    (browser.parent as? ViewGroup)?.removeView(browser)
                    browser.destroy()
                }
            }
        }
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
}
