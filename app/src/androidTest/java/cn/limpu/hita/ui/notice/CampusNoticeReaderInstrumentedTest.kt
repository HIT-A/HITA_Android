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
import android.app.ActivityManager
import cn.limpu.hita.ui.main.MainActivity
import cn.limpu.hita.ui.main.blog.ArticleSection
import cn.limpu.hita.ui.main.blog.articleSection
import cn.limpu.hita.ui.main.blog.installArticleBack
import cn.limpu.hita.ui.main.blog.ArticleWebView
import cn.limpu.hita.ui.blog.BlogReaderScreen
import cn.limpu.hita.data.model.blog.BlogArticle
import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxSize
import cn.limpu.hita.ui.blog.BlogReaderActivity
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.BackgroundTermConsumerHarness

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
            val after = item("表后说明").visibleBounds
            assertTrue(after.top > next.bottom)
            // 不同版本的 WebView 会将链接名放在文本或无障碍描述中，节点也可能晚于表格更新。
            val label = "表内附件.pdf"
            val end = SystemClock.uptimeMillis() + 8_000
            var link: android.graphics.Rect? = null
            while (link == null && SystemClock.uptimeMillis() < end) {
                if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
                val node = device.findObject(By.descContains(label)) ?: device.findObject(By.textContains(label))
                link = node?.visibleBounds?.takeIf {
                    !it.isEmpty && it.centerY() > next.centerY() && it.centerY() < after.top
                }
                if (link == null) SystemClock.sleep(80)
            }
            val bounds = checkNotNull(link) { "表格内未找到可见的附件链接 $label" }
            assertTrue(device.click(bounds.centerX(), bounds.centerY()))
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
        val lifecycle = readerCallbacks(repo, current, repeatBack)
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
                // UiDevice can report false after the key was delivered. Verify both windows.
                device.pressBack()
                await { reader.isFinishing && !repeatBack.get() }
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

    private fun readerCallbacks(
        repo: CampusNoticeRepository,
        current: AtomicReference<CampusNoticeReaderActivity?>,
        repeatBack: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false),
    ): Application.ActivityLifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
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

    private val shenzhenArticle =
        "http://info.hitsz.edu.cn/content.jsp?urltype=news.NewsContentUrl&wbtreeid=1025&wbnewsid=9893"

    private fun withOfflineArticle(check: (AtomicReference<CampusNoticeReaderActivity?>) -> Unit) {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val wrapper = when (chain.request().url.host) {
                "today.hit.edu.cn" -> "class=field--name-body"
                "today.hitwh.edu.cn" -> "class=wp_articlecontent"
                else -> "id=vsb_content"
            }
            val page = "<div $wrapper><p>离线通知正文</p><table><tr><td>参赛课程名称</td></tr></table></div>"
            Response.Builder().request(chain.request()).code(200).message("OK").protocol(Protocol.HTTP_1_1)
                .body(page.toResponseBody("text/html; charset=utf-8".toMediaType())).build()
        }.build()
        val current = AtomicReference<CampusNoticeReaderActivity?>()
        val callbacks = readerCallbacks(CampusNoticeRepository(app, CampusNoticeTransport(client) { "" }), current)
        app.registerActivityLifecycleCallbacks(callbacks)
        try {
            check(current)
        } finally {
            app.unregisterActivityLifecycleCallbacks(callbacks)
            instrumentation.runOnMainSync { current.get()?.takeUnless { it.isFinishing }?.finish() }
        }
    }

    private fun awaitTable(current: AtomicReference<CampusNoticeReaderActivity?>, campus: String) {
        fun webView(view: View): WebView? {
            if (view is WebView) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) webView(view.getChildAt(i))?.let { return it }
            return null
        }

        // Test actual content/layout here: the accessibility tree may lag when switching
        // activities. Row/column semantics and the clickable link have a separate UI test.
        var status = "no reader"
        val end = SystemClock.uptimeMillis() + 10_000L
        while (SystemClock.uptimeMillis() < end) {
            var ready = false
            instrumentation.runOnMainSync {
                val activity = current.get()?.takeIf { it.hasWindowFocus() && !it.isFinishing } ?: return@runOnMainSync
                val result = ViewModelProvider(activity)[CampusNoticeReaderViewModel::class.java].article
                val html = (result as? CampusNoticeArticleResult.Ready)?.html.orEmpty()
                val web = webView(activity.window.decorView)
                status = "${result?.javaClass?.simpleName} table=${"<table" in html} height=${web?.contentHeight} progress=${web?.progress}"
                ready = "<table" in html && "参赛课程名称" in html && web != null &&
                    web.isShown && web.contentHeight > 0 && web.progress == 100
            }
            if (ready) return
            SystemClock.sleep(50)
        }
        throw AssertionError("$campus: $status")
    }

    @Test fun eachCampusReturnsToItsListAfterBackgroundAndReaderRecreation() {
        val originals = mutableListOf<String>()
        val browser = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW) return null
                originals.add(intent.dataString.orEmpty())
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(browser)
        try {
            withOfflineArticle { current ->
                for ((campus, url) in listOf(
                    "SHENZHEN" to shenzhenArticle,
                    "BENBU" to "https://today.hit.edu.cn/article/2026/12/10/123",
                    "WEIHAI" to "https://today.hitwh.edu.cn/2026/1208/c1024a223737/page.htm",
                )) {
                    val notice = CampusNotice(campus, "fixture", "$campus 公示", url, 0L)
                    current.set(null)
                    ActivityScenario.launch(ComponentActivity::class.java).use { host ->
                        host.onActivity { activity ->
                            activity.setContent {
                                HitaComposeTheme {
                                    Box(Modifier.safeDrawingPadding()) {
                                        CampusNoticeRow(notice, FontFamily.Default, rememberNoticeOpener())
                                    }
                                }
                            }
                        }
                        requireNotNull(device.wait(Until.findObject(By.text(notice.title)), 8_000)).click()
                        awaitTable(current, campus)
                        val reader = requireNotNull(current.get())
                        assertTrue(!reader.isTaskRoot)
                        val original = By.text(app.getString(R.string.campus_notice_reader_open_original))
                        requireNotNull(device.wait(Until.findObject(original), 5_000)).click()
                        instrumentation.waitForIdleSync()
                        assertEquals(url, originals.last())
                        switchOutAndBack(reader)
                        repeat(2) {
                            val previous = requireNotNull(current.get())
                            instrumentation.runOnMainSync { previous.recreate() }
                            await { current.get() !== previous && current.get()?.hasWindowFocus() == true }
                            awaitTable(current, campus)
                            instrumentation.runOnMainSync {
                                val restored = requireNotNull(current.get())
                                assertTrue(restored.findViewById<View>(android.R.id.content)?.isAttachedToWindow == true)
                            }
                        }
                        if (campus == "BENBU") {
                            val up = By.desc(app.getString(R.string.campus_notice_reader_back))
                            requireNotNull(device.wait(Until.findObject(up), 5_000)).click()
                        } else device.pressBack()
                        await { current.get()?.isFinishing == true }
                        assertTrue(device.wait(Until.hasObject(By.text(notice.title)), 8_000))
                        host.onActivity { assertTrue(!it.isFinishing && it.hasWindowFocus()) }
                    }
                }
            }
        } finally {
            instrumentation.removeMonitor(browser)
        }
    }

    @Test fun rootReaderRebuildsOnlyTheMissingParentWithTheRightSection() {
        val restored = AtomicReference<ArticleSection?>()
        val parent = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.component?.className != MainActivity::class.java.name) return null
                restored.set(intent.articleSection())
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(parent)
        try {
            withOfflineArticle {
                val intent = CampusNoticeReaderActivity.intentFor(app, shenzhenArticle, "测试公示")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                ActivityScenario.launch<CampusNoticeReaderActivity>(intent).use { scenario ->
                    scenario.onActivity { assertTrue(it.isTaskRoot) }
                    val up = By.desc(app.getString(R.string.campus_notice_reader_back))
                    requireNotNull(device.wait(Until.findObject(up), 8_000)).click()
                    await { restored.get() == ArticleSection.NOTICES }
                }
            }
            ActivityScenario.launch(ComponentActivity::class.java).use { host ->
                host.onActivity {
                    assertTrue(it.isTaskRoot)
                    it.installArticleBack(ArticleSection.BLOG)
                    it.onBackPressedDispatcher.onBackPressed()
                }
                await { restored.get() == ArticleSection.BLOG }
            }
        } finally {
            instrumentation.removeMonitor(parent)
        }
    }

    @Test fun blogSupportsTablesCodeAndTheOriginalWhenLocalContentDisappears() {
        val url = "https://hoa.moe/blog/demo/"
        val article = BlogArticle("demo", "示例文章", url, 0L, "",
            "<table><tr><th>项目名称</th><th>类别</th></tr><tr><td>作业</td><td>实验</td></tr></table>" +
                "<pre><code>println(42)</code></pre><p><a href='/about/'>关于本站</a></p>", "demo")
        val opened = AtomicReference<String?>()
        ActivityScenario.launch(ComponentActivity::class.java).use { host ->
            for (value in listOf(article, null)) {
                host.onActivity { activity ->
                    activity.setContent {
                        HitaComposeTheme {
                            BlogReaderScreen(value, url, {}, {}, { opened.set(it) }, { null })
                        }
                    }
                }
                if (value != null) {
                    assertTrue(device.wait(Until.hasObject(By.text("项目名称")), 10_000))
                    assertTrue(device.wait(Until.hasObject(By.textContains("println(42)")), 5_000))
                    requireNotNull(device.wait(Until.findObject(By.text("关于本站")), 5_000)).click()
                    await { opened.get() == "https://hoa.moe/about/" }
                } else {
                    assertTrue(device.wait(Until.hasObject(By.text(app.getString(R.string.blog_article_missing))), 5_000))
                }
                opened.set(null)
                val original = By.text(app.getString(R.string.campus_notice_reader_open_original))
                requireNotNull(device.wait(Until.findObject(original), 5_000)).click()
                await { opened.get() == url }
            }
        }
    }

    @Test fun realBlogActivityRecreatesAfterBackgroundWithEvictedArticle() {
        BackgroundTermConsumerHarness().use { isolated ->
            isolated.preferences.saveEasToken(BackgroundTermConsumerHarness.account().apply {
                campus = EASToken.Campus.SHENZHEN
            })
            // Substitute only the login check. Never write an account or an article to the device.
            val lifecycle = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, state: Bundle?) {
                    if (activity is BlogReaderActivity) activity.easRepository = isolated.repository
                }
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            }
            app.registerActivityLifecycleCallbacks(lifecycle)
            try {
                val article = BlogArticle("fixture-evicted", "示例文章", "https://hoa.moe/blog/demo/", 0L, "", "", "demo")
                val intent = BlogReaderActivity.intentFor(app, article)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                ActivityScenario.launch<BlogReaderActivity>(intent).use { scenario ->
                    val missing = By.text(app.getString(R.string.blog_article_missing))
                    assertTrue(device.wait(Until.hasObject(missing), 8_000))
                    lateinit var original: BlogReaderActivity
                    scenario.onActivity { original = it }
                    switchOutAndBack(original)
                    scenario.recreate()
                    assertTrue(device.wait(Until.hasObject(missing), 8_000))
                    val open = By.text(app.getString(R.string.campus_notice_reader_open_original))
                    assertTrue(device.hasObject(open))
                    scenario.onActivity {
                        assertTrue(it !== original && !it.isFinishing)
                        assertTrue(it.findViewById<View>(android.R.id.content)?.isAttachedToWindow == true)
                    }
                }
            } finally {
                app.unregisterActivityLifecycleCallbacks(lifecycle)
            }
        }
    }

    @Test fun aLostRendererIsDetachedAndRetryCreatesANewView() {
        val last = AtomicReference<WebView?>()
        val release = AtomicReference<((WebView) -> Unit)?>()
        ActivityScenario.launch(ComponentActivity::class.java).use { host ->
            host.onActivity { activity ->
                activity.setContent {
                    HitaComposeTheme {
                        ArticleWebView(Modifier.fillMaxSize(), factory = { context, onGone ->
                            release.set(onGone)
                            WebView(context).also(last::set)
                        })
                    }
                }
            }
            await { last.get() != null }
            val old = requireNotNull(last.get())
            instrumentation.runOnMainSync {
                requireNotNull(release.get()).invoke(old)
                assertTrue(old.parent == null)
            }
            val reload = By.text(app.getString(R.string.article_reload))
            requireNotNull(device.wait(Until.findObject(reload), 8_000)).click()
            await { last.get() !== old }
        }
    }

    @Suppress("DEPRECATION")
    private fun switchOutAndBack(reader: Activity) {
        val task = app.getSystemService(ActivityManager::class.java).appTasks
            .first { it.taskInfo.id == reader.taskId }
        device.pressHome()
        await { !reader.hasWindowFocus() }
        device.waitForIdle()
        task.moveToFront()
        await { reader.hasWindowFocus() }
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
