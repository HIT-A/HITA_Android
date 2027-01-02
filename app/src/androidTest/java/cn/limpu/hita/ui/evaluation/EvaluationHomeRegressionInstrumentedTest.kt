package cn.limpu.hita.ui.evaluation

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cn.limpu.hita.R
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.evaluation.EvaluationUserContext
import cn.limpu.hita.data.repository.EasRepositoryWiringEntryPoint
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.repository.TeachingEvaluationSessionManager
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.data.source.web.evaluation.ShenzhenTeachingEvaluationClient
import cn.limpu.hita.data.source.web.evaluation.TeachingEvaluationCrypto
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dagger.hilt.android.EntryPointAccessors
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机反馈端到端回归测试（评教界面）：
 * 1. 期末已评课程完整展示（6 门已评明细），不再只显示软构一门或出现「已评 0/1」；StatusNew 按来源分组传递且零 Header 伪造；
 * 2. 过程性/期末选择胶囊自动换行完整显示，不依赖横向滚动，系统左边缘侧滑返回恢复；
 * 3. 右上角「打开网站」交外部浏览器走 CAS SSO，不在无会话内嵌 WebView 中卡死。
 */
@RunWith(AndroidJUnit4::class)
class EvaluationHomeRegressionInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val prefs = EasPreferenceSource(context)

    private lateinit var server: MockWebServer
    private val entryPoint: EasRepositoryWiringEntryPoint by lazy {
        EntryPointAccessors.fromApplication(context, EasRepositoryWiringEntryPoint::class.java)
    }
    private val sessionManager: TeachingEvaluationSessionManager by lazy { entryPoint.teachingEvaluationSessionManager() }
    private val easRepository: EASRepository by lazy { entryPoint.easRepository() }

    private var originalToken: EASToken? = null
    private var originalClient: ShenzhenTeachingEvaluationClient? = null
    private var storedScopeKey: String? = null

    private val statusNewByEndpoint = CopyOnWriteArrayList<Pair<String, Int>>()
    private val headerRequests = CopyOnWriteArrayList<String>()

    private fun courseJson(code: String, name: String, teacher: String, status: Int, taskStatus: Int, qName: String, qId: Int) = """
        {"Semester":"2026-2027-1","ClassCode":"C-$code","ClassName":"$name","CourseCode":"$code","CourseName":"$name",
         "ClassNo":"${name}001","TeacherNames":"$teacher","TeachingAssistantNames":"","TaskStatus":$taskStatus,
         "EvaType":1,"QuestionnaireId":$qId,"QuestionnaireName":"$qName","Status":$status,
         "StartTime":"2026-12-25 22:43:43","EndTime":"2027-01-10 23:59:59"}
    """.trimIndent()

    @Before
    fun setUp() {
        statusNewByEndpoint.clear()
        headerRequests.clear()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = runCatching { TeachingEvaluationCrypto.decryptPayload(request.body.readUtf8()) }.getOrDefault("{}")
                val envelope = runCatching { JsonParser().parse(body).asJsonObject }.getOrDefault(JsonObject())
                val params = envelope.get("RequestParams")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
                val path = request.requestUrl?.encodedPath.orEmpty()
                val apiName = request.requestUrl?.queryParameter("ApiName").orEmpty()
                val valueJson: String = when {
                    apiName.endsWith("GetMyTaskItemByAnswerStatus") -> {
                        val st = params.get("Status")?.asString
                        if (st == "UnFinished") {
                            """{"TotalCount":1,"Items":[{"TaskId":"5","QuestionnaireId":"14","QuestionnaireName":"2026-2027学年秋季学期期末学生评价（校级）","AnsweredCount":7,"TotalAnswerCount":7,"EvaType":1,"EvaCode":"Final","EvaTypeName":"期末评价","TaskStatus":2,"Status":2,"Semester":"2026-2027-1","StartTime":"2026-12-25 22:43:43","EndTime":"2027-01-10 23:59:59","IsAnonymous":0,"IsCanModify":false}]}"""
                        } else {
                            """{"TotalCount":1,"Items":[{"TaskId":"4","QuestionnaireId":"4","QuestionnaireName":"2026-2027学年秋季学期过程性评教","AnsweredCount":0,"TotalAnswerCount":7,"EvaType":5,"EvaCode":"Middle","EvaTypeName":"过程性评教","TaskStatus":3,"Status":0,"Semester":"2026-2027-1","StartTime":"2026-10-13 15:41:21","EndTime":"2026-11-15 23:59:59","IsAnonymous":0,"IsCanModify":false}]}"""
                        }
                    }
                    path.endsWith("/GetMyTaskItemDetailAsync") -> {
                        val stNew = params.get("StatusNew")?.asInt ?: -1
                        statusNewByEndpoint.add(path to stNew)
                        val isMiddle = params.get("EvaCode")?.asInt == 5
                        if (isMiddle) {
                            """{"TotalCount":6,"Items":[
                                ${courseJson("CS3002", "操作系统", "陈老师", 0, 3, "过程性评教", 4)},
                                ${courseJson("CS3001", "计算机网络", "张老师", 0, 3, "过程性评教", 4)},
                                ${courseJson("CS2001", "大数据导论", "叶老师", 0, 3, "过程性评教", 4)},
                                ${courseJson("CS3003", "计算机体系结构", "施老师", 0, 3, "过程性评教", 4)},
                                ${courseJson("COMP3060", "软件构造实践", "汪老师", 0, 3, "过程性评教", 4)},
                                ${courseJson("PE100E", "体育E", "张老师", 0, 3, "过程性评教", 4)}
                            ]}"""
                        } else {
                            """{"TotalCount":0,"Items":[]}"""
                        }
                    }
                    path.endsWith("/GetMyTaskItemDetailHadAnswerAsync") -> {
                        val stNew = params.get("StatusNew")?.asInt ?: -1
                        statusNewByEndpoint.add(path to stNew)
                        val isMiddle = params.get("EvaCode")?.asInt == 5
                        if (isMiddle) {
                            """{"TotalCount":0,"Items":[]}"""
                        } else {
                            """{"TotalCount":6,"Items":[
                                ${courseJson("COMP3060", "软件构造实践", "汪花梅", 2, 2, "2026-2027学年秋季学期实验实践类", 14)},
                                ${courseJson("PE100E", "体育E", "张文钊", 2, 2, "体育期末", 15)},
                                ${courseJson("CS3002", "操作系统", "陈芳林", 2, 2, "计算机期末", 16)},
                                ${courseJson("CS3001", "计算机网络", "张凯皓", 2, 2, "计算机期末", 16)},
                                ${courseJson("CS2001", "大数据导论", "叶允明", 2, 2, "计算机期末", 16)},
                                ${courseJson("CS3003", "计算机体系结构", "施少怀", 2, 2, "计算机期末", 16)}
                            ]}"""
                        }
                    }
                    path.endsWith("/GetFinalQuestionnaireHeaderAsync") -> {
                        headerRequests.add(path)
                        """{"CourseList":[]}"""
                    }
                    path.endsWith("FindAsync") -> """{"Id":7,"TaskId":5,"SubmitConfirmText":"确认提交"}"""
                    else -> "{}"
                }
                return MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "application/json; charset=utf-8")
                    .setBody("""{"Code":0,"Success":true,"Value":$valueJson}""")
            }
        }
        server.start()

        originalToken = prefs.getEasToken()
        originalClient = sessionManager.client

        val stuId = "mock-eval-stu"
        val gen = 771234L
        val token = EASToken().apply {
            campus = EASToken.Campus.SHENZHEN
            stutype = EASToken.TYPE.UNDERGRAD
            this.stuId = stuId
            username = stuId
            sessionGeneration = gen
            webCookies["JSESSIONID"] = "mock-eval-session"
            webCookies["route"] = "mock-route"
        }
        instrumentation.runOnMainSync {
            prefs.saveEasToken(token)
            easRepository.saveEasTokenSync(token)
        }

        val scopeKey = "SHENZHEN|$stuId|$gen"
        storedScopeKey = scopeKey
        val session = ShenzhenTeachingEvaluationClient.SessionState(
            token = "mock-eval-biz-token",
            user = EvaluationUserContext(
                userCode = stuId, userName = "测试学生", roleId = 8, roleName = "学生",
                departmentName = "", majorName = "", currentSemester = "2026-2027-1", universityCode = "40039",
            ),
            clientId = "0123456789abcdef0123456789abcdef",
            issuedAtMillis = System.currentTimeMillis(),
        )
        sessionManager.storeSession(scopeKey, session)
        val baseUrl = server.url("/").toString().trimEnd('/')
        sessionManager.client = ShenzhenTeachingEvaluationClient(
            httpClient = ShenzhenTeachingEvaluationClient.defaultHttpClient(),
            baseUrl = baseUrl,
        )
        instrumentation.waitForIdleSync()
    }

    @After
    fun tearDown() {
        storedScopeKey?.let { sessionManager.clear(it) }
        originalClient?.let { sessionManager.client = it }
        originalToken?.let { token ->
            instrumentation.runOnMainSync {
                prefs.saveEasToken(token)
                easRepository.saveEasTokenSync(token)
            }
        }
        runCatching { server.shutdown() }
        device.pressHome()
        device.waitForIdle()
    }

    @Test
    fun finalEvaluationShowsAllSixCompletedCoursesAndFlowRowCategoryChipsWithoutHeaderFallback() {
        ActivityScenario.launch<TeachingEvaluationActivity>(
            Intent(context, TeachingEvaluationActivity::class.java),
        ).use { scenario ->
            // 1. 两个任务分类胶囊完整显示在屏幕可视宽度内，不需要横向滑动即可同时看到（FlowRow 平铺）。
            assertTrue(device.wait(Until.hasObject(By.text("期末评价 7/7")), 20_000))
            assertTrue(device.wait(Until.hasObject(By.text("过程性评教 0/7")), 10_000))
            val displayWidth = context.resources.displayMetrics.widthPixels
            val chipFinal = requireNotNull(device.findObject(By.text("期末评价 7/7"))).visibleBounds
            val chipMiddle = requireNotNull(device.findObject(By.text("过程性评教 0/7"))).visibleBounds
            assertTrue("期末胶囊完整位于屏幕内: $chipFinal", chipFinal.left >= 0 && chipFinal.right <= displayWidth)
            assertTrue("过程性胶囊完整位于屏幕内: $chipMiddle", chipMiddle.left >= 0 && chipMiddle.right <= displayWidth)

            // 2. 期末 6 门已评课程全部加载并自动切到「已完成」显示，不再出现伪造的「已评 0 / 1」。
            assertTrue(
                "应自动选中带 6 门已评课程的已完成筛选",
                device.wait(Until.hasObject(By.text("已完成 (6)")), 20_000),
            )
            assertFalse("不应再出现旧 bug 的「已评 0 / 1」假进度", device.hasObject(By.text("已评 0 / 1")))
            assertTrue(device.wait(Until.hasObject(By.text("已评 7 / 7")), 10_000))

            val expectedCourses = setOf("软件构造实践", "体育E", "操作系统", "计算机网络", "大数据导论", "计算机体系结构")
            val foundCourses = mutableSetOf<String>()
            val width = context.resources.displayMetrics.widthPixels
            val height = context.resources.displayMetrics.heightPixels
            var round = 0
            while (foundCourses.size < expectedCourses.size && round < 10) {
                for (name in expectedCourses) {
                    if (device.hasObject(By.text(name))) foundCourses.add(name)
                }
                if (foundCourses.size >= expectedCourses.size) break
                device.swipe(width / 2, (height * 0.72).toInt(), width / 2, (height * 0.50).toInt(), 12)
                Thread.sleep(250)
                round++
            }
            assertEquals("6 门已评课程都应出现在列表中，缺少=${expectedCourses - foundCourses}", expectedCourses, foundCourses)
            assertEquals("不应调用 Header 伪造课程兜底", 0, headerRequests.size)
            assertTrue("期末所有详情请求 StatusNew 应为 1", statusNewByEndpoint.all { it.second == 1 })

            // 3. 切到过程性评教：先滚回列表顶部让任务胶囊重新组合可见，显示 6 门历史课程且请求 StatusNew 变为 2。
            statusNewByEndpoint.clear()
            repeat(6) {
                device.swipe(width / 2, (height * 0.45).toInt(), width / 2, (height * 0.78).toInt(), 12)
                Thread.sleep(150)
            }
            device.waitForIdle()
            val middleChip = device.wait(Until.findObject(By.text("过程性评教 0/7")), 10_000)
            assertNotNull("回顶后应能重新找到过程性评教胶囊", middleChip)
            middleChip!!.click()
            assertTrue(device.wait(Until.hasObject(By.text("已完成 (6)")), 20_000))
            val firstScreenNames = listOf("操作系统", "计算机网络", "软件构造实践")
            assertTrue(
                "过程性课程列表首屏应能看到已加载课程，实际可见任一=" + firstScreenNames.filter { device.hasObject(By.text(it)) },
                device.wait(Until.hasObject(By.text("操作系统")), 10_000) || firstScreenNames.any { device.hasObject(By.text(it)) },
            )
            assertFalse(device.hasObject(By.text("已评 0 / 1")))
            assertTrue("过程性任务详情请求 StatusNew 应为 2", statusNewByEndpoint.isNotEmpty() && statusNewByEndpoint.all { it.second == 2 })
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
    }

    @Test
    fun externalWebsiteButtonLaunchesExternalBrowserOutsideApp() {
        // 不使用阻塞型 ActivityMonitor（block=true 与 ActivityScenario 内部 monitor 同锁会死锁），
        // 直接点击让系统真实拉起外部浏览器，验证前台离开本应用、不在内嵌无会话 WebView 卡死。
        ActivityScenario.launch<TeachingEvaluationActivity>(
            Intent(context, TeachingEvaluationActivity::class.java),
        ).use {
            assertTrue(device.wait(Until.hasObject(By.text("期末评价 7/7")), 20_000))
            device.waitForIdle()
            val openWebDesc = context.getString(R.string.teaching_evaluation_web_version)
            val btn = requireNotNull(device.wait(Until.findObject(By.desc(openWebDesc)), 8_000))
            btn.click()
            val deadline = System.currentTimeMillis() + 12_000
            var foregroundPkg: String? = context.packageName
            while (System.currentTimeMillis() < deadline) {
                foregroundPkg = runCatching { device.currentPackageName }.getOrNull()
                if (foregroundPkg != null && foregroundPkg != context.packageName) break
                Thread.sleep(250)
            }
            assertTrue(
                "点击打开网站后前台应进入外部浏览器而非留在 App 内卡死，实际前台包名=$foregroundPkg",
                foregroundPkg != null && foregroundPkg != context.packageName,
            )
        }
        device.pressHome()
        device.waitForIdle()
    }

    @Test
    fun leftEdgeSwipeBackFinishesEvaluationActivityWithoutHorizontalScrollIntercept() {
        ActivityScenario.launch<TeachingEvaluationActivity>(
            Intent(context, TeachingEvaluationActivity::class.java),
        ).use { scenario ->
            assertTrue(device.wait(Until.hasObject(By.text("期末评价 7/7")), 20_000))
            assertTrue(device.wait(Until.hasObject(By.text("过程性评教 0/7")), 8_000))
            device.waitForIdle()
            val h = context.resources.displayMetrics.heightPixels
            val w = context.resources.displayMetrics.widthPixels
            // 起点 x=2 位于系统边缘返回热区；慢速滑动确保手势识别为系统返回。
            device.swipe(2, h / 2, (w * 0.45).toInt(), h / 2, 30)
            val deadline = System.currentTimeMillis() + 5_000
            while (scenario.state != Lifecycle.State.DESTROYED && System.currentTimeMillis() < deadline) {
                Thread.sleep(100)
            }
            assertEquals("左边缘侧滑返回应能正常退出评教界面", Lifecycle.State.DESTROYED, scenario.state)
        }
    }
}
