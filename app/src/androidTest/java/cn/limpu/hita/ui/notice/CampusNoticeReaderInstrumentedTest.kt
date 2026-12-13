package cn.limpu.hita.ui.notice

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cn.limpu.hita.R
import cn.limpu.hita.data.model.notice.CampusNotice
import cn.limpu.hita.data.repository.CampusNoticeArticleResult
import cn.limpu.hita.data.repository.CampusNoticeRepository
import cn.limpu.hita.data.source.web.notice.CampusNoticeArticleParser
import cn.limpu.hita.data.source.web.notice.CampusNoticeTransport
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.main.blog.CampusNoticeRow
import com.limpu.style.ThemeTools
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CampusNoticeReaderInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = instrumentation.targetContext.applicationContext as Application

    @Test fun tableKeepsRowsAndColumnsAndRoutesAttachmentToTheReader() {
        val page = """<div id="vsb_content"><table>
            <thead><tr><th>学部</th><th>姓名</th><th>参赛课程名称</th><th>赛道</th></tr></thead>
            <tbody><tr><td rowspan="2">信息学部</td><td>张同学</td><td>操作系统</td><td>第一组</td></tr>
            <tr><td>李同学</td><td>电路与电子学</td><td>第二组</td></tr>
            <tr><td colspan="4"><a href="/files/result.pdf">表内附件.pdf</a></td></tr></tbody>
            </table><p>表后说明</p></div>"""
        val html = checkNotNull(CampusNoticeArticleParser.parse(
            page, "https://info.hitsz.edu.cn/content.jsp?wbnewsid=123",
        ))
        val clicked = AtomicReference<Pair<String, String>?>()
        ActivityScenario.launch(ComponentActivity::class.java).use { host ->
            host.onActivity { activity ->
                activity.setContent {
                    HitaComposeTheme {
                        NoticeReader("校内公示", CampusNoticeArticleResult.Ready(html),
                            {}, {}, {}, {}, false) { url, label -> clicked.set(url to label) }
                    }
                }
            }
            fun item(text: String) = checkNotNull(device.wait(Until.findObject(By.text(text)), 8_000)) { text }
            val name = item("张同学").visibleBounds
            val course = item("操作系统").visibleBounds
            val next = item("李同学").visibleBounds
            // WebView rounds adjacent accessibility bounds outwards to whole pixels.
            assertTrue("姓名 $name 课程 $course", name.centerX() < course.left && name.centerY() in course.top..course.bottom)
            assertTrue("第一行 $name 第二行 $next", name.centerY() < next.top && name.centerX() in next.left..next.right)
            assertTrue(item("表后说明").visibleBounds.top > next.bottom)
            item("表内附件.pdf").click()
            await { clicked.get() != null }
            assertEquals("https://info.hitsz.edu.cn/files/result.pdf" to "表内附件.pdf", clicked.get())
        }
    }

    @Test fun tapShenzhenRowThenCancelAndSaveAttachmentWithoutBrowser() {
        val notice = CampusNotice("SHENZHEN", "fixture", "测试校内通知",
            "http://info.hitsz.edu.cn/content.jsp?wbtreeid=1053&wbnewsid=123", 0L)
        val label = "通知附件.pdf"
        val page = """<form name="_newscontent_fromname"><div id="vsb_content"><p>原生阅读测试正文</p>
            <p><a href="/content.jsp?wbtreeid=1053&amp;wbnewsid=456">关联文章</a></p></div>
            <ul class="attach"><li><a href="/system/_content/download.jsp?wbfileid=123">$label</a></li></ul></form>"""
        val bytes = "%PDF-1.7\nfixture".toByteArray()
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.incrementAndGet()
            val body = if (request.url.encodedPath == "/content.jsp") {
                page.toResponseBody("text/html; charset=utf-8".toMediaType())
            } else {
                check(request.url.encodedPath == "/system/_content/download.jsp")
                check(request.header("Cookie") == "fixture=sample")
                check(request.header("Referer") == notice.url)
                bytes.toResponseBody("application/pdf".toMediaType())
            }
            Response.Builder().request(request).code(200).message("OK").protocol(Protocol.HTTP_1_1).body(body).build()
        }.build()
        val repo = CampusNoticeRepository(app, CampusNoticeTransport(client) { "fixture=sample" })
        val current = AtomicReference<CampusNoticeReaderActivity?>()
        val repeatBack = java.util.concurrent.atomic.AtomicBoolean(false)
        // Use the real manifest activity, list row, HTML spans and document result code. Only the
        // response transport and the destination picker are replaced. No network or student data.
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) {
                if (activity !is CampusNoticeReaderActivity) return
                current.set(activity)
                ViewModelProvider(activity, object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        CampusNoticeReaderViewModel(repo, app) as T
                })[CampusNoticeReaderViewModel::class.java]
            }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) {
                // Simulate a second back arriving as the list regains focus.
                if (activity is ComponentActivity && activity !is CampusNoticeReaderActivity &&
                    repeatBack.compareAndSet(true, false)
                ) {
                    activity.onBackPressedDispatcher.onBackPressed()
                }
            }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        val target = File.createTempFile("notice-fixture-", ".pdf", app.cacheDir)
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", target)
        val external = AtomicInteger()
        val saves = AtomicInteger()
        val name = AtomicReference<String?>()
        val picker = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action == Intent.ACTION_VIEW) {
                    external.incrementAndGet()
                    return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                }
                if (intent.action != Intent.ACTION_CREATE_DOCUMENT) return null
                name.set(intent.getStringExtra(Intent.EXTRA_TITLE))
                if (saves.incrementAndGet() == 1) return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
            }
        }
        val preferences = ThemeTools.getThemePreferences(app)
        val originalMode = preferences.getString(ThemeTools.KEY_MODE, null)
        app.registerActivityLifecycleCallbacks(lifecycle)
        instrumentation.addMonitor(picker)
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { host ->
                host.onActivity { activity ->
                    activity.setContent {
                        HitaComposeTheme {
                            // The real list has a header; this single-row host must also avoid the status bar.
                            Box(Modifier.safeDrawingPadding()) {
                                CampusNoticeRow(notice, FontFamily.Default, rememberNoticeOpener())
                            }
                        }
                    }
                }
                requireNotNull(device.wait(Until.findObject(By.text(notice.title)), 8_000)) {
                    "The campus notice row did not become visible"
                }.click()
                assertTrue(device.wait(Until.hasObject(By.textContains("原生阅读测试正文")), 10_000))
                val reader = requireNotNull(current.get())
                for (mode in listOf(ThemeTools.MODE.LIGHT, ThemeTools.MODE.DARK)) {
                    ThemeTools.setThemeMode(app, mode)
                    val light = mode == ThemeTools.MODE.LIGHT
                    await {
                        var matches = false
                        instrumentation.runOnMainSync {
                            val bars = WindowCompat.getInsetsController(reader.window, reader.window.decorView)
                            matches = bars.isAppearanceLightStatusBars == light &&
                                bars.isAppearanceLightNavigationBars == light
                        }
                        matches
                    }
                }
                tapLink(reader, label)
                await { saves.get() == 1 }
                instrumentation.waitForIdleSync()
                assertEquals(label, name.get())
                assertEquals(1, requests.get())
                assertEquals(0L, target.length())
                tapLink(reader, label)
                await { target.length() == bytes.size.toLong() }
                assertTrue(bytes.contentEquals(target.readBytes()))
                assertEquals(2, saves.get())
                assertEquals(0, external.get())
                assertEquals(2, requests.get())
                tapLink(reader, "关联文章")
                await { current.get() != reader }
                val child = requireNotNull(current.get())
                val back = By.desc(app.getString(R.string.campus_notice_reader_back))
                await { child.hasWindowFocus() }
                requireNotNull(device.wait(Until.findObject(back), 8_000)).click()
                await { reader.hasWindowFocus() && child.isFinishing }
                // Complete the child transition before deliberately exercising system Back.
                device.waitForIdle()
                repeatBack.set(true)
                assertTrue(device.pressBack())
                await { !repeatBack.get() }
                assertTrue(device.wait(Until.hasObject(By.text(notice.title)), 8_000))
                host.onActivity { assertTrue(!it.isFinishing && it.hasWindowFocus()) }
                assertEquals(0, external.get())
            }
        } finally {
            app.unregisterActivityLifecycleCallbacks(lifecycle)
            instrumentation.removeMonitor(picker)
            instrumentation.runOnMainSync { current.get()?.takeUnless { it.isFinishing }?.finish() }
            preferences.edit().putString(ThemeTools.KEY_MODE, originalMode).apply()
            target.delete()
        }
    }

    private fun await(test: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + 8_000
        while (!test() && SystemClock.uptimeMillis() < until) SystemClock.sleep(40)
        assertTrue(test())
    }

    private fun tapLink(reader: Activity, text: String) {
        fun find(view: View): TextView? {
            if (view is TextView && view.text.contains(text)) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        val location = IntArray(2)
        instrumentation.runOnMainSync {
            val view = requireNotNull(find(reader.window.decorView))
            val layout = requireNotNull(view.layout)
            val offset = view.text.indexOf(text) + 1
            val line = layout.getLineForOffset(offset)
            view.getLocationOnScreen(location)
            location[0] += view.totalPaddingLeft + layout.getPrimaryHorizontal(offset).toInt()
            location[1] += view.totalPaddingTop + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2
        }
        assertTrue(device.click(location[0], location[1]))
    }
}
