package cn.limpu.hita.ui.eas.imp

import android.app.Application
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cn.limpu.hita.R
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.model.timetable.TimetableSourceBaselineEntity
import cn.limpu.hita.data.repository.EasRepositoryWiringEntryPoint
import cn.limpu.hita.data.repository.OpenLabImportRepository
import cn.limpu.hita.data.repository.TimetableMutationLock
import cn.limpu.hita.data.repository.TimetableRepository
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.data.source.web.eas.OpenLabCapture
import cn.limpu.hita.ui.main.navigation.AcademicFunctionsActivity
import dagger.hilt.android.EntryPointAccessors
import java.sql.Timestamp
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OpenLabImportInstrumentedTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val db = AppDatabase.getDatabase(app)
    private val preferences = EasPreferenceSource(app)

    @Test fun academicDirectoryShowsExperimentEntryOnlyForWeihaiUndergraduates() {
        val original = preferences.getEasToken()
        val eas = EntryPointAccessors.fromApplication(app, EasRepositoryWiringEntryPoint::class.java).easRepository()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun replaceSession(token: EASToken) = instrumentation.runOnMainSync {
            preferences.saveEasToken(token)
            eas.saveEasTokenSync(token)
        }
        try {
            val cases = listOf(
                account() to true,
                account(EASToken.TYPE.GRAD, campus = EASToken.Campus.WEIHAI) to false,
                account(campus = EASToken.Campus.BENBU) to false,
                EASToken() to false,
                account().apply { username = null; stuId = null } to false,
            )
            for ((token, expected) in cases) {
                replaceSession(token)
                ActivityScenario.launch(AcademicFunctionsActivity::class.java).use {
                    val examLabel = app.getString(R.string.ade_exam)
                    if (token.isLogin()) {
                        assertTrue("Logged-in token must show exam entry: $token", device.wait(Until.hasObject(By.text(examLabel)), 8_000))
                    } else {
                        // 教务功能二级目录未登录隐藏：等待 Activity RESUMED 与 UI 稳定后，考试安排与开放实验导入均不可见
                        device.waitForIdle()
                        Thread.sleep(600)
                        assertFalse("Logged-out token must not show exam entry", device.hasObject(By.text(examLabel)))
                    }
                    val visible = device.hasObject(By.textContains(app.getString(R.string.weihai_lab_import_entry)))
                    assertEquals("Unexpected entry for $token", expected, visible)
                }
            }
        } finally {
            replaceSession(original)
        }
    }

    @Test fun officialPortalFixturePreviewsThenCommitsExperimentToExistingTimetable() {
        val original = preferences.getEasToken()
        val table = Timetable().apply {
            name = "仪器测试·威海学期"
            code = "WEIHAI:openlab-fixture"
            startTime = Timestamp(ms("2032-09-06T00:00"))
            endTime = Timestamp(ms("2032-12-31T23:59"))
        }
        val ordinary = EventItem().apply {
            timetableId = table.id
            name = "常规课程"
            from = Timestamp(ms("2032-10-11T09:00"))
            to = Timestamp(ms("2032-10-11T09:45"))
        }
        val timetable = TimetableRepository(app)
        try {
            preferences.saveEasToken(account())
            db.timetableDao().saveTimetableSync(table)
            db.eventItemDao().addEvents(listOf(ordinary))
            MockWebServer().use { server ->
                server.start()
                val origin = "http://127.0.0.1:${server.port}"
                val cas = "http://localhost:${server.port}/authserver/login"
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                        "/" -> html("""<button onclick="location.href='/dxwl/booking/'">大学物理实验教学中心点击进入</button>""")
                        "/dxwl/booking/" -> if (request.getHeader("Cookie")?.contains("openlab=fixture") != true) {
                            MockResponse().setResponseCode(302).addHeader("Location", "/login")
                        } else html("""
                            <button onclick="location.hash='/lesson'; readSchedule()">查看课表</button>
                            <script>function readSchedule() {
                              fetch('/dxwl/StuApi/view/lesson/ckkb', {method:'POST'}).then(r => r.json());
                            }</script>
                        """.trimIndent())
                        "/login" -> html("请登录开放式实验平台")
                        "/authserver/login" -> html("<a href='$origin/lmsAuthApi/auth/cas/loginSuccess'>完成模拟统一认证</a>")
                        "/lmsAuthApi/auth/cas/loginSuccess" -> MockResponse().setResponseCode(302)
                            .addHeader("Set-Cookie", "openlab=fixture; Path=/").addHeader("Location", "/")
                        "/dxwl/StuApi/view/lesson/ckkb" -> if (request.method == "POST") {
                            MockResponse().addHeader("Content-Type", "application/json").setBody("""{"code":0,"result":[$ROW]}""")
                        } else MockResponse().setResponseCode(405)
                        else -> MockResponse().setResponseCode(404)
                    }
                }
                ActivityScenario.launch(OpenLabImportActivity::class.java).use { scenario ->
                    scenario.onActivity { it.site = OpenLabSite(origin, cas) }
                    click(app.getString(R.string.weihai_lab_open_platform))
                    click("大学物理实验")
                    assertTrue(device.wait(Until.hasObject(By.text(app.getString(R.string.weihai_lab_login))), 8_000))
                    click("完成模拟统一认证")
                    assertTrue(device.wait(Until.hasObject(By.text(app.getString(R.string.weihai_lab_target, table.name))), 20_000))
                    assertTrue(device.hasObject(By.text("声速测量")))
                    assertTrue(device.hasObject(By.text(app.getString(R.string.weihai_lab_conflict, ordinary.name))))
                    assertEquals(listOf(ordinary.id), timetable.getEventsOfTimetableSync(table.id).map { it.id })
                    click(app.getString(R.string.weihai_lab_confirm, 1))
                    assertTrue(device.wait(Until.hasObject(By.text(app.getString(R.string.weihai_lab_done, 1, table.name))), 8_000))
                }
            }
            val imported = timetable.getEventsOfTimetableSync(table.id).single { it.id != ordinary.id }
            assertEquals("大物实验 · 声速测量", imported.name)
            assertEquals("仪器楼 · 201 · 座位 03", imported.place)
            assertEquals(ms("2032-10-11T07:45"), imported.from.time)
            assertEquals(ms("2032-10-11T09:30"), imported.to.time)
            assertEquals(1, imported.fromNumber)
            assertEquals(2, imported.lastNumber)
            runBlocking {
                val importer = OpenLabImportRepository(app, db, TimetableMutationLock())
                val lease = checkNotNull(importer.account())
                val platform = OpenLabImportRepository.Platform("dxwl", "大物实验")
                fun lessons(row: String) = (OpenLabCapture.parse("""{"status":"ok","rows":[$row]}""", true) as OpenLabCapture.Schedule).lessons
                assertEquals(0, importer.preview(lease, table.id, platform, lessons(ROW)).changed)
                val moved = importer.preview(lease, table.id, platform, lessons(ROW.replace("2032-10-11", "2032-10-12")))
                assertEquals(OpenLabImportRepository.Action.UPDATE, moved.rows.single().action)
                assertEquals(1, importer.apply(lease, moved))
                assertEquals(ms("2032-10-12T07:45"), timetable.getEventsOfTimetableSync(table.id).single { it.id == imported.id }.from.time)
                val stale = importer.preview(lease, table.id, platform, lessons(ROW))
                db.eventItemDao().updateEventsSync(listOf(timetable.getEventsOfTimetableSync(table.id).single { it.id == imported.id }.apply {
                    place = "我的备注"
                }))
                assertTrue(runCatching { importer.apply(lease, stale) }.exceptionOrNull() is IllegalStateException)
                assertEquals(OpenLabImportRepository.Action.LOCAL_EDIT, importer.preview(lease, table.id, platform, lessons(ROW)).rows.single().action)
                val versions = db.timetableVersionDao()
                versions.saveSource(TimetableSourceBaselineEntity(lease.owner, table.id, "{}"))
                assertTrue(importer.targets(lease).any { it.id == table.id })
                versions.saveSource(TimetableSourceBaselineEntity("fixture-other-owner", table.id, "{}"))
                assertTrue(importer.targets(lease).none { it.id == table.id })
                assertTrue(runCatching { importer.apply(lease, stale) }.exceptionOrNull() is IllegalStateException)
                preferences.saveEasToken(account().apply { stuId = "test-other"; username = "test-other" })
                assertTrue(runCatching { importer.apply(lease, stale) }.exceptionOrNull() is IllegalStateException)
            }
            assertEquals("我的备注", timetable.getEventsOfTimetableSync(table.id).single { it.id == imported.id }.place)
            assertFalse(timetable.getEventsOfTimetableSync(table.id).none { it.id == ordinary.id })
        } finally {
            db.runInTransaction {
                val ids = listOf(table.id)
                db.eventItemDao().deleteEventsFromTimetablesSync(ids)
                db.subjectDao().deleteSubjectsFromTimetablesSync(ids)
                db.timetableVersionDao().deleteSourcesForTables(ids)
                db.timetableDao().deleteTimetablesInIdsSync(ids)
            }
            preferences.saveEasToken(original)
        }
    }

    private fun click(text: String) {
        val node = device.wait(Until.findObject(By.text(text)), 15_000)
        assertNotNull(text, node)
        node.click()
    }

    private fun account(type: EASToken.TYPE = EASToken.TYPE.UNDERGRAD, campus: EASToken.Campus = EASToken.Campus.WEIHAI) = EASToken().apply {
        this.campus = campus
        stutype = type
        username = "openlab-fixture"
        stuId = username
        cookies["session"] = "fixture"
    }

    private fun html(body: String) = MockResponse().addHeader("Content-Type", "text/html; charset=utf-8").setBody(body)

    private companion object {
        fun ms(date: String) = LocalDateTime.parse(date).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        const val ROW = """{"scheduleId":7,"subjectName":"声速测量","classDate":"2032-10-11","startTime":"08:00:00","labName":"仪器楼","labAddress":"201","tableNo":"03"}"""
    }
}
