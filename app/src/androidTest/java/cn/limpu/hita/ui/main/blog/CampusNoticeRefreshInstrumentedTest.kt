package cn.limpu.hita.ui.main.blog

import android.content.ContextWrapper
import android.os.SystemClock
import android.view.Choreographer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cn.limpu.hita.R
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.CampusNoticeRepository
import cn.limpu.hita.data.source.preference.CampusNoticePreferenceSource
import cn.limpu.hita.data.source.web.notice.CampusNoticeTransport
import cn.limpu.hita.ui.design.HitaComposeTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CampusNoticeRefreshInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = instrumentation.targetContext.applicationContext
    private val campus = EASToken.Campus.SHENZHEN

    @Test fun forcedRefreshResetsTheProductionListOnlyWhenItsContentsChange() {
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext() = this
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("instrumented_notice_refresh_$name", mode)
        }
        val prefs = CampusNoticePreferenceSource(context, campus.name)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val reply = AtomicReference<() -> String>({ noticePage(25) })
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.url.host == "info.hitsz.edu.cn" && request.url.encodedPath == "/list.jsp")
            val html = if (request.url.queryParameter("PAGENUM") == null) reply.get()() else ""
            Response.Builder().request(request).code(200).message("OK").protocol(Protocol.HTTP_1_1)
                .body(html.toResponseBody()).build()
        }.build()
        val viewModel = CampusNoticeViewModel(
            CampusNoticeRepository(context, CampusNoticeTransport(client) { "" }, db.campusNoticeDao()),
        )
        val feed = viewModel.feedFor(campus)
        val listState = LazyListState(firstVisibleItemIndex = 12, firstVisibleItemScrollOffset = 9)

        fun awaitRefresh() = runBlocking { withTimeout(4_000) { feed.first { !it.refreshing } } }

        val pageStarted = CountDownLatch(1)
        val pageCanFinish = CountDownLatch(1)
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { host ->
                host.onActivity { activity ->
                    activity.setContent {
                        HitaComposeTheme {
                            Box(Modifier.safeDrawingPadding()) {
                                CampusNoticeScreen(viewModel, campus, onLogin = {}, listState = listState)
                            }
                        }
                    }
                }
                assertVisible(app.getString(R.string.campus_notice_empty))

                // Let the repository finish before the UI thread can observe refreshing=true.
                fun refresh() = host.onActivity {
                    viewModel.refresh(campus)
                    awaitRefresh()
                }

                refresh()
                assertVisible("Fixture notice 25")
                awaitPosition(listState, 0, 0)

                host.onActivity { listState.requestScrollToItem(10, 9) }
                awaitPosition(listState, 10, 9)
                refresh()
                val framesRendered = CountDownLatch(1)
                host.onActivity {
                    val frames = Choreographer.getInstance()
                    frames.postFrameCallback {
                        frames.postFrameCallback { framesRendered.countDown() }
                    }
                }
                assertTrue("UI did not render after the unchanged response", framesRendered.await(4, TimeUnit.SECONDS))
                awaitPosition(listState, 10, 9)

                reply.set { LOGIN_PAGE }
                refresh()
                assertVisible(app.getString(R.string.campus_notice_need_login))
                awaitPosition(listState, 10, 9)

                reply.set { noticePage(26) }
                refresh()
                assertVisible("Fixture notice 26")
                awaitPosition(listState, 0, 0)

                host.onActivity { listState.requestScrollToItem(10, 9) }
                awaitPosition(listState, 10, 9)
                prefs.lastFetchDay = ""
                reply.set {
                    pageStarted.countDown()
                    check(pageCanFinish.await(4, TimeUnit.SECONDS))
                    LOGIN_PAGE
                }
                viewModel.syncOnPageOpen(campus)
                assertTrue("Page-open request did not start", pageStarted.await(4, TimeUnit.SECONDS))

                // This is the same forced refresh the login-result callback requests.
                reply.set { noticePage(27) }
                viewModel.refresh(campus)
                pageCanFinish.countDown()
                awaitRefresh()
                assertVisible("Fixture notice 27")
                awaitPosition(listState, 0, 0)
                host.onActivity { listState.requestScrollToItem(10, 9) }
                awaitPosition(listState, 10, 9)
            }
        } finally {
            pageCanFinish.countDown()
            try {
                awaitRefresh()
            } finally {
                db.close()
            }
        }
    }

    private fun assertVisible(text: String) {
        assertTrue("Expected visible text: $text", device.wait(Until.hasObject(By.text(text)), 4_000))
    }

    private fun awaitPosition(listState: LazyListState, index: Int, offset: Int) {
        val deadline = SystemClock.uptimeMillis() + 4_000
        val expected = index to offset
        lateinit var position: Pair<Int, Int>
        do {
            instrumentation.runOnMainSync {
                position = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
            }
            if (position == expected) return
            SystemClock.sleep(25)
        } while (SystemClock.uptimeMillis() < deadline)
        assertEquals(expected, position)
    }

    private fun noticePage(count: Int) = (1..count).joinToString("", "<div class=\"Newslist\">", "</div>") { id ->
        """<div><a href="/content.jsp?wbnewsid=$id">Fixture notice $id</a><span>2026-12-$id</span></div>"""
    }

    private companion object {
        const val LOGIN_PAGE = "<form><input type=\"password\"></form>"
    }
}
