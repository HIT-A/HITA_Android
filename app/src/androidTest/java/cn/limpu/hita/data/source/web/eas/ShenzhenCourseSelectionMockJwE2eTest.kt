package cn.limpu.hita.data.source.web.eas

import android.content.Context
import android.content.Intent
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cn.limpu.hita.R
import cn.limpu.hita.data.model.eas.CourseSelectionJobStatus
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogItem
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogPage
import cn.limpu.hita.data.model.eas.ShenzhenSelectionPool
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.repository.CourseSelectionJobCoordinator
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.repository.EasRepositoryWiringEntryPoint
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.data.work.CourseSelectionAlarmScheduler
import cn.limpu.hita.ui.eas.catalog.ShenzhenCourseCatalogActivity
import com.google.gson.JsonParser
import com.limpu.component.data.DataState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking

/**
 * 深圳「课程浏览和选课」在 MockJW 下的端到端测试。
 *
 * 运行条件：本机 MockJW `server.py` 监听 18765、模拟器配置 `adb reverse tcp:18765 tcp:18765`，
 * 且 instrument 参数传 `mockJw=true`。未传 `mockJw=true` 时与既有 MockJW 测试一致跳过。
 * 图书馆与校园卡不在此类做 Mock。
 */
@RunWith(AndroidJUnit4::class)
class ShenzhenCourseSelectionMockJwE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val prefs = EasPreferenceSource(context)
    private val easRepository: EASRepository by lazy {
        EntryPointAccessorsHolder.easRepository(context)
    }

    private var originalToken: EASToken? = null
    private var originalJobsPayload: String? = null
    private var originalDraftsPayload: String? = null

    @Before
    fun requireMockJwFlagAndServer() {
        assumeTrue(
            "Requires local MockJW and mockJw=true",
            InstrumentationRegistry.getArguments().getString("mockJw") == "true",
        )
        originalToken = prefs.getEasToken()
        originalJobsPayload = context.getSharedPreferences(JOB_PREFS, Context.MODE_PRIVATE)
            .getString(JOB_PAYLOAD_KEY, null)
        originalDraftsPayload = context.getSharedPreferences("course_selection_drafts", Context.MODE_PRIVATE)
            .getString("payload_v1", null)
        val state = JsonParser().parse(getJson("http://127.0.0.1:18765/state")).asJsonObject
        assertTrue(state.has("campusPeriods"))
        assertTrue(state.getAsJsonObject("scenarios").has("select_open"))
    }

    @After
    fun restoreState() {
        ShenzhenDebugWebHostOverride.setForDebugTesting(null)
        originalToken?.let { restoreToken(it) }
        val edit = context.getSharedPreferences(JOB_PREFS, Context.MODE_PRIVATE).edit()
        if (originalJobsPayload == null) edit.remove(JOB_PAYLOAD_KEY) else edit.putString(JOB_PAYLOAD_KEY, originalJobsPayload)
        edit.commit()
        val draftEdit = context.getSharedPreferences("course_selection_drafts", Context.MODE_PRIVATE).edit()
        if (originalDraftsPayload == null) draftEdit.remove("payload_v1") else draftEdit.putString("payload_v1", originalDraftsPayload)
        draftEdit.commit()
        runCatching {
            instrumentation.runOnMainSync {
                device.pressHome()
                device.waitForIdle()
            }
        }
    }

    @Test
    fun renamedEntryAndOpenQuickSelectSucceedsWithExactlyOneServerRequest() = runBlocking {
        val sessionCookie = "mock-jw-sz-" + UUID.randomUUID().toString().replace("-", "").take(12)
        withMockSession("select_open", sessionCookie) {
            ActivityScenario.launch<ShenzhenCourseCatalogActivity>(
                Intent(context, ShenzhenCourseCatalogActivity::class.java),
            ).use {
                runWithUiCapture("renamed_open_quick_select") {
                    assertEquals("课程浏览和选课", context.getString(R.string.shenzhen_course_catalog_title))
                    assertTrue(device.wait(Until.hasObject(By.text("课程浏览和选课")), 15_000))
                    assertTrue("选课开放横幅未出现", device.wait(Until.hasObject(By.res("course_selection_open_banner")), 25_000))

                    val quickTag = "quick_submit_req-cs301-a"
                    clickTagByAction(quickTag)

                    // 选课成功后列表上方会出现「最近的已结束任务」卡片，将课程卡挤到 LazyColumn 可视区下沿以下（未组合不在无障碍树中）。
                    // 因此直接断言屏幕上已组合可见的「已确认选中」结果文案（任务卡或原地结果均包含该精确文案），并核对服务端提交计数与已选集合。
                    assertTrue(
                        "选课确认后应展示已确认选中文案",
                        device.wait(Until.hasObject(By.textContains(context.getString(R.string.course_selection_result_confirmed))), 30_000),
                    )
                    device.waitForIdle()

                    val stats = getSelectionStats("select_open", sessionCookie)
                    assertEquals(1, stats.getAsJsonObject("addAttempts").get("req-cs301-a").asInt)
                    val selectedIds = stats.getAsJsonArray("selectedIds").map { it.asString }
                    assertTrue("MockJW 服务端应已选入 req-cs301-a", "req-cs301-a" in selectedIds)
                }
            }
        }
    }

    @Test
    fun businessFailureReasonShownAndUnknownResultNeverAutoResubmitsEvenAfterReadOnlyReconfirm() = runBlocking {
        val sessionCookie = "mock-jw-unk-" + UUID.randomUUID().toString().replace("-", "").take(12)
        withMockSession("select_open", sessionCookie) {
            ActivityScenario.launch<ShenzhenCourseCatalogActivity>(
                Intent(context, ShenzhenCourseCatalogActivity::class.java),
            ).use {
                runWithUiCapture("business_failure_unknown") {
                    assertTrue(device.wait(Until.hasObject(By.res("course_selection_open_banner")), 25_000))

                    // 1. 先修业务拒绝：展示教务拒绝原因，不标已选
                    // 紧凑列表刷新后滚动位置可能回到顶部导致 cs399 卡未组合，主动把其原地结果卡滚入已组合树再读取。
                    val failTag = "quick_submit_req-cs399-a"
                    clickTagByAction(failTag)
                    val failInlineTag = "inline_result_req-cs399-a"
                    assertTrue("应能将 req-cs399-a 原地结果卡滚入组合树", scrollTagIntoTree(failInlineTag))
                    var rejectText = ""
                    val rejectDeadline = System.currentTimeMillis() + 15_000
                    while (System.currentTimeMillis() < rejectDeadline) {
                        rejectText = subtreeTextForTag(failInlineTag)
                        if (rejectText.contains("未满足先修课程要求")) break
                        Thread.sleep(300)
                    }
                    assertTrue("原地结果应展示先修拒绝原因，实际文案：$rejectText", rejectText.contains("未满足先修课程要求"))
                    assertFalse(device.hasObject(By.res("selected_eas_badge_req-cs399-a")))

                    // 2. HTTP 503 模拟结果未知：先等服务端确实收到本次 503 请求（纯 HTTP 轮询，不依赖 UI 组合时机，
                    // 避免课程名「结果未知模拟课」提前误匹配「结果未知」断言）。
                    val unknownTag = "quick_submit_req-cs500-a"
                    clickTagByAction(unknownTag)
                    assertTrue(
                        "应等到 MockJW 收到一次 req-cs500-a 选课请求",
                        waitForAttemptCount("select_open", sessionCookie, "req-cs500-a", 1, 20_000),
                    )

                    // 滚到原地结果卡使其被 LazyColumn 组合，然后原地读取卡片子树文本，断言精确的不自动重发提示。
                    val inlineTag = "inline_result_req-cs500-a"
                    assertTrue("应能将 req-cs500-a 原地结果卡滚入组合树", scrollTagIntoTree(inlineTag))
                    var inlineText = ""
                    val textDeadline = System.currentTimeMillis() + 20_000
                    while (System.currentTimeMillis() < textDeadline) {
                        inlineText = subtreeTextForTag(inlineTag)
                        if (inlineText.contains("不会自动重发")) break
                        Thread.sleep(300)
                    }
                    assertTrue("原地结果应展示不自动重发提示，实际文案：$inlineText", inlineText.contains("不会自动重发"))

                    val s1 = addAttemptsValue("select_open", sessionCookie, "req-cs500-a")
                    assertEquals(1, s1)
                    Thread.sleep(1_500)
                    val s2 = addAttemptsValue("select_open", sessionCookie, "req-cs500-a")
                    assertEquals("结果未知不得自动重发", 1, s2)

                    // 3. 点原地结果里的唯一「重新查询结果」按钮（只读 confirm），服务端 addGouwuche 次数不得增加。
                    clickTagByAction("reconfirm_req-cs500-a")
                    Thread.sleep(2_500)
                    device.waitForIdle()
                    val s3 = addAttemptsValue("select_open", sessionCookie, "req-cs500-a")
                    assertEquals("核对结果绝不能再发选课 POST", 1, s3)
                }
            }
        }
    }

    @Test
    fun closedScenarioIsBrowseOnlyWithNoSelectionControlsAndZeroSubmitRequests() = runBlocking {
        val sessionCookie = "mock-jw-cls-" + UUID.randomUUID().toString().replace("-", "").take(12)
        withMockSession("select_closed", sessionCookie) {
            ActivityScenario.launch<ShenzhenCourseCatalogActivity>(
                Intent(context, ShenzhenCourseCatalogActivity::class.java),
            ).use {
                runWithUiCapture("closed_browse_only") {
                    assertTrue("未开放横幅未出现", device.wait(Until.hasObject(By.text("选课未开放，当前仅可浏览课程")), 25_000))

                    // 课程列表仍可浏览（第一门即为移动应用开发，直接断言可见，无需依赖 UiScrollable 找容器）
                    assertTrue("未开放时课程仍可浏览", device.wait(Until.hasObject(By.textContains("移动应用开发")), 15_000))

                    // 无任何提交控件
                    assertFalse(device.hasObject(By.res("course_selection_submit_now")))
                    assertFalse(device.hasObject(By.res("course_selection_schedule_submit")))
                    assertFalse(device.hasObject(By.text(context.getString(R.string.course_selection_select_for_submission))))
                    assertFalse(device.hasObject(By.text(context.getString(R.string.course_selection_selected_for_submission))))
                    assertFalse("未开放时不能出现单课选课按钮", device.hasObject(By.res("quick_submit_req-cs301-a")))
                    assertFalse("未开放时不能出现单课选课按钮", device.hasObject(By.res("quick_submit_req-cs302-a")))

                    val stats = getSelectionStats("select_closed", sessionCookie)
                    assertEquals(0, stats.getAsJsonObject("addAttempts").size())
                }
            }
        }
    }

    @Test
    fun twoCollidingCoursesDirectBatchProducesOneConfirmedAndOneConflictFailureWithoutDuplicate() = runBlocking {
        val sessionCookie = "mock-jw-bat-" + UUID.randomUUID().toString().replace("-", "").take(12)
        withMockSession("select_open", sessionCookie) {
            // 池显示名带本次运行随机后缀，使 getCachedPayload 的 cacheKey 每次唯一，绝不先返回上一轮缓存的旧页。
            val runSuffix = UUID.randomUUID().toString().take(6)
            val term = TermItem("2026-2027", "2026-2027", "1", "秋季")
            val pool = ShenzhenSelectionPool("xx-b-b", "限选-$runSuffix")
            val xxPage = awaitSuccess(easRepository.queryShenzhenAvailableCourses(term, pool, "", 1, 20))
            val bxPage = awaitSuccess(
                easRepository.queryShenzhenAvailableCourses(term, ShenzhenSelectionPool("bx-b-b", "必修-$runSuffix"), "", 1, 20),
            )
            val cs301 = xxPage.items.first { it.selectionRequestId == "req-cs301-a" }
            val ma201 = bxPage.items.first { it.selectionRequestId == "req-ma201-a" }

            val coordinator = CourseSelectionJobCoordinator(
                context.applicationContext,
                easRepository,
                CourseSelectionAlarmScheduler(context.applicationContext),
            )
            val result = coordinator.submitDirectInForeground(term, pool, listOf(cs301, ma201)) { }

            assertEquals(CourseSelectionJobStatus.PARTIAL, result.status)
            val byCode = result.results.associateBy { r ->
                result.courses.first { it.courseId == r.courseId }.requestId
            }
            val csResult = byCode["req-cs301-a"]
            val maResult = byCode["req-ma201-a"]
            assertNotNull(csResult)
            assertNotNull(maResult)

            val statuses = setOf(csResult!!.status, maResult!!.status)
            assertEquals(
                "同时间冲突的两门并发直发应恰好一门确认、一门业务冲突失败",
                setOf(cn.limpu.hita.data.model.eas.CourseSelectionCourseStatus.CONFIRMED, cn.limpu.hita.data.model.eas.CourseSelectionCourseStatus.BUSINESS_FAILURE),
                statuses,
            )
            val failure = listOf(csResult, maResult).first { it.status == cn.limpu.hita.data.model.eas.CourseSelectionCourseStatus.BUSINESS_FAILURE }
            assertTrue("冲突原因应包含教务回执", failure.message.contains("冲突"))

            val stats = getSelectionStats("select_open", sessionCookie)
            val attempts = stats.getAsJsonObject("addAttempts")
            assertEquals(1, attempts.get("req-cs301-a").asInt)
            assertEquals(1, attempts.get("req-ma201-a").asInt)
            // 初始 1 门已选 + 新选成功 1 门 = 2 门已选
            assertEquals(2, stats.getAsJsonArray("selectedIds").size())
        }
    }

    @Test
    fun ignoreSwitchesAndMultiLevelCategoryPropagateToServerQueryFormAndCompactUiRenders() {
        val sessionCookie = "mock-jw-flt-" + UUID.randomUUID().toString().replace("-", "").take(12)
        withMockSession("select_open", sessionCookie) {
            ActivityScenario.launch<ShenzhenCourseCatalogActivity>(
                Intent(context, ShenzhenCourseCatalogActivity::class.java),
            ).use {
                assertTrue("完整标题应显示", device.wait(Until.hasObject(By.text("课程浏览和选课")), 20_000))
                assertTrue("开放横幅应出现", device.wait(Until.hasObject(By.res("course_selection_open_banner")), 20_000))

                // 1. 必修小字已移除，课程类别选择框在选学期旁且全界面唯一。
                assertFalse("必修课程性质小字说明应已删除", device.hasObject(By.textContains("是课程性质")))
                assertTrue("学期旁应显示唯一的课程类别框", device.wait(Until.hasObject(By.text("课程类别：全部")), 15_000))
                assertEquals("课程类别：全部入口应全界面唯一 1 个", 1, device.findObjects(By.text("课程类别：全部")).size)
                assertTrue("选课池选择框应在教务选课池一行明确显示「选课池」字样", device.hasObject(By.textContains("选课池：")))

                // 2. 忽略冲突、忽略零余量、智能推荐、选课预览 4 个控件在同一行且左右依次排列。
                assertTrue(device.wait(Until.hasObject(By.text("忽略零余量")), 10_000))
                val labels = listOf("忽略冲突", "忽略零余量", "智能推荐", "选课预览")
                val boxes = labels.map { lbl -> requireNotNull(device.findObject(By.text(lbl))) { "缺少 $lbl" }.visibleBounds }
                val tops = boxes.map { it.top }
                assertTrue("四个控件应位于同一水平行，tops=$tops", (tops.maxOrNull()!! - tops.minOrNull()!!) <= 15)
                val centersY = boxes.map { it.centerY() }
                assertTrue("四个控件中心 Y 坐标应一致，centersY=$centersY", (centersY.maxOrNull()!! - centersY.minOrNull()!!) <= 15)
                for (i in 0 until boxes.size - 1) {
                    assertTrue("四个控件应从左到右依次排列：${labels[i]} < ${labels[i + 1]}", boxes[i].left < boxes[i + 1].left)
                }

                // 3. 忽略开关透传到服务端 queryKxrw 表单
                clickTagByAction("filter_ignore_conflict")
                assertTrue(
                    "开启忽略冲突后服务端 queryKxrw 应收到 p_sfhlctkc=1",
                    waitForLastQueryFilter(sessionCookie, "p_sfhlctkc", "1", 15_000),
                )
                clickTagByAction("filter_ignore_zero_capacity")
                assertTrue(
                    "开启忽略零余量后服务端 queryKxrw 应收到 p_sfhllrlkc=1",
                    waitForLastQueryFilter(sessionCookie, "p_sfhllrlkc", "1", 15_000),
                )

                // 4. 通过学期旁唯一入口打开完整类别树：滑动对话框列表核对非前缀 dm=14 二级与 16 下的三级心理类均可见
                clickTagByAction("filter_course_category")
                assertTrue("类别对话框应显示一级「文理通识」", device.wait(Until.hasObject(By.text("文理通识")), 10_000))
                assertTrue("三级「美育类」首屏直接可见", device.hasObject(By.text("美育类")))

                val screenW = context.resources.displayMetrics.widthPixels / 2
                val screenH = context.resources.displayMetrics.heightPixels
                val findByScrollingDialog: (String) -> Boolean = { target ->
                    var found = device.hasObject(By.text(target))
                    var tries = 0
                    while (!found && tries < 12) {
                        // 在对话框列表区域（屏幕中下部）慢速上推列表，不弹软键盘
                        device.swipe(screenW, (screenH * 0.56).toInt(), screenW, (screenH * 0.38).toInt(), 18)
                        Thread.sleep(250)
                        found = device.hasObject(By.text(target))
                        tries++
                    }
                    found
                }
                assertTrue("完整类别树中二级「创新与实践类」(dm=14, fdm=04)必须存在且可见", findByScrollingDialog("创新与实践类"))
                assertTrue("完整类别树中「社会科学类」下三级「心理类」必须存在且可见", findByScrollingDialog("心理类"))

                // 关闭后重新打开对话框回到默认展开列表顶部，在首屏点三级「美育类」
                device.pressBack()
                assertTrue("按返回键关闭类别对话框", device.wait(Until.gone(By.text("选择课程类别")), 5_000))
                clickTagByAction("filter_course_category")
                assertTrue("重开对话框后首屏直接可见「美育类」", device.wait(Until.hasObject(By.text("美育类")), 8_000))
                requireNotNull(device.findObject(By.text("美育类"))).click()
                assertTrue("点击三级类别后对话框关闭并在学期旁框回显", device.wait(Until.hasObject(By.text("课程类别：美育类")), 8_000))
                assertTrue(
                    "服务端 queryKxrw 应收到 p_kclb=040101，实际=${getSelectionStats("select_open", sessionCookie)}",
                    waitForLastQueryFilter(sessionCookie, "p_kclb", "040101", 15_000),
                )

                // 5. MockJW 按 p_kclb 真实过滤候选：美育类只含 CS301（kclb=040101），CS302（kclb=02）等被过滤掉。
                assertTrue("候选列表应刷新为只显示 1 门美育类课程", device.wait(Until.hasObject(By.text("共 1 条 · 第 1 页")), 20_000))
                assertFalse("CS302 不属于美育类，应已被过滤掉", device.hasObject(By.text("操作系统原理（模拟）")))
            }
        }
    }

    @Test
    fun coursePlanPreviewNeverImportsTimetableAndPurgesLegacyPreviewRows() {
        val db = cn.limpu.hita.data.AppDatabase.getDatabase(context)
        val legacyTable = cn.limpu.hita.data.model.timetable.Timetable().apply {
            name = "选课预览 · 2026-2027-1"
            code = "COURSE_PLAN:mock-e2e-owner:legacy-test-${UUID.randomUUID().toString().take(6)}"
        }
        try {
            db.timetableDao().saveTimetableSync(legacyTable)
            assertTrue(db.timetableDao().getTimetablesSync().any { it.id == legacyTable.id })

            val sessionCookie = "mock-jw-pln-" + UUID.randomUUID().toString().replace("-", "").take(12)
            withMockSession("select_open", sessionCookie) {
                ActivityScenario.launch<ShenzhenCourseCatalogActivity>(
                    Intent(context, ShenzhenCourseCatalogActivity::class.java),
                ).use {
                    assertTrue(device.wait(Until.hasObject(By.res("course_selection_open_banner")), 25_000))
                    // 进入选课页自动清理旧版导入的 COURSE_PLAN: 课表
                    val cleanDeadline = System.currentTimeMillis() + 12_000
                    var hasLegacy = true
                    while (System.currentTimeMillis() < cleanDeadline && hasLegacy) {
                        hasLegacy = db.timetableDao().getTimetablesSync().any { it.code?.startsWith("COURSE_PLAN:") == true }
                        if (hasLegacy) Thread.sleep(300)
                    }
                    assertFalse("旧版 COURSE_PLAN: 预览课表应被自动清理，不再残留无法删除的课表", hasLegacy)

                    // 将一门课程加入预览（只写本地草稿，不写 timetable 表）
                    clickTagByAction("preview_toggle_req-cs301-a")
                    Thread.sleep(1_000)

                    // 打开「选课预览」
                    clickTagByAction("catalog_course_plan_preview")
                    assertTrue("应进入选课预览页", device.wait(Until.hasObject(By.text("预览课表")), 12_000))
                    assertFalse("预览页不应再有「在时间表中显示」导入按钮", device.hasObject(By.textContains("在时间表中显示")))
                    assertFalse("预览页不应再有「更新时间表并打开」按钮", device.hasObject(By.textContains("更新时间表并打开")))
                    assertFalse("预览页不应再有「从时间表隐藏」按钮", device.hasObject(By.textContains("从时间表隐藏")))
                    assertFalse("存在手动预览课程时可提供清空预览草稿操作", !device.hasObject(By.text("清空预览草稿")))

                    Thread.sleep(1_500)
                    val finalTables = db.timetableDao().getTimetablesSync()
                    assertFalse(
                        "预览课程后数据库不得存在任何 COURSE_PLAN: 预览课表",
                        finalTables.any { it.code?.startsWith("COURSE_PLAN:") == true || it.name?.startsWith("选课预览 ·") == true },
                    )
                }
            }
        } finally {
            db.timetableDao().deleteTimetablesSync(listOf(legacyTable))
        }
    }

    @Test
    fun shenzhenGraduateLoginUsesGraduatePoolsCoursesCategoryDictAndCanSubmitViaMockJw() {
        val sessionCookie = "mock-jw-grad-" + UUID.randomUUID().toString().replace("-", "").take(12)
        withMockSession("select_open", sessionCookie, stutype = EASToken.TYPE.GRAD) {
            ActivityScenario.launch<ShenzhenCourseCatalogActivity>(
                Intent(context, ShenzhenCourseCatalogActivity::class.java),
            ).use {
                assertTrue("深圳研究生同站标题应为「课程浏览和选课」", device.wait(Until.hasObject(By.text("课程浏览和选课")), 20_000))
                assertTrue("开放横幅应出现", device.wait(Until.hasObject(By.res("course_selection_open_banner")), 25_000))

                // 自动池纠正：初始本科池 xx-b-b 不在研究生服务端 xkgzszList 中，自动切到研究生池并加载研究生专属课程。
                assertTrue(
                    "研究生登录应展示研究生专属课程「高等算法专题（研究生模拟）」",
                    device.wait(Until.hasObject(By.text("高等算法专题（研究生模拟）")), 35_000),
                )
                assertTrue("顶部应明确显示当前研究生选课池", device.hasObject(By.textContains("选课池：研究生公共选修")))
                assertFalse("研究生公共选修池下不应混入本科课程 CS301", device.hasObject(By.text("移动应用开发（模拟）")))

                // 研究生课程类别框展示官方研究生 52 项一级字典（如「公共课」），而非本科 37 项里的「美育类」。
                clickTagByAction("filter_course_category")
                assertTrue("研究生类别框应显示研究生一级类别「公共课」", device.wait(Until.hasObject(By.text("公共课")), 10_000))
                assertFalse("研究生类别列表不应混入本科「美育类」", device.hasObject(By.text("美育类")))
                assertFalse("研究生类别列表不应混入本科「文理通识」", device.hasObject(By.text("文理通识")))
                device.pressBack()
                device.waitForIdle()
                assertTrue(device.wait(Until.hasObject(By.text("高等算法专题（研究生模拟）")), 10_000))

                // 研究生开放时也能正常提交选课并完成已选核对闭环
                clickTagByAction("quick_submit_req-grad-701-a")
                assertTrue(
                    "MockJW 应收到研究生课程 req-grad-701-a 的 1 次提交请求",
                    waitForAttemptCount("select_open", sessionCookie, "req-grad-701-a", 1, 25_000),
                )
                val confirmDeadline = System.currentTimeMillis() + 20_000
                var confirmed = false
                while (System.currentTimeMillis() < confirmDeadline && !confirmed) {
                    val stats = getSelectionStats("select_open", sessionCookie)
                    val selected = stats.getAsJsonArray("selectedIds").map { it.asString }
                    if ("req-grad-701-a" in selected) confirmed = true else Thread.sleep(400)
                }
                assertTrue("研究生选课后服务端已选列表应包含 req-grad-701-a（提交与已选核对打通）", confirmed)
            }
        }
    }

    private fun waitForLastQueryFilter(
        sessionCookie: String,
        key: String,
        expected: String,
        timeoutMs: Long,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val filters = getSelectionStats("select_open", sessionCookie)
                .getAsJsonObject("lastQueryFilters")
            val value = filters?.get(key)?.takeIf { !it.isJsonNull }?.asString
            if (value == expected) return true
            Thread.sleep(300)
        }
        return false
    }

    private fun withMockSession(
        scenario: String,
        sessionCookie: String,
        stutype: EASToken.TYPE = EASToken.TYPE.UNDERGRAD,
        block: suspend () -> Unit,
    ) = runBlocking {
        ShenzhenDebugWebHostOverride.setForDebugTesting("http://127.0.0.1:18765/case/$scenario")
        val token = EASToken().apply {
            campus = EASToken.Campus.SHENZHEN
            this.stutype = stutype
            stuId = "mock-stu-" + sessionCookie.takeLast(8)
            username = stuId
            grade = "2024"
            sessionGeneration = System.currentTimeMillis()
            webCookies["JSESSIONID"] = sessionCookie
            webCookies["route"] = "mock-route"
        }
        instrumentation.runOnMainSync {
            prefs.saveEasToken(token)
            easRepository.saveEasTokenSync(token)
        }
        instrumentation.waitForIdleSync()
        block()
    }

    private fun restoreToken(token: EASToken) {
        instrumentation.runOnMainSync {
            prefs.saveEasToken(token)
            easRepository.saveEasTokenSync(token)
        }
        instrumentation.waitForIdleSync()
    }

    private fun runWithUiCapture(label: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            captureFailureArtifacts(label)
            throw t
        }
    }

    private fun captureFailureArtifacts(label: String) {
        runCatching {
            device.waitForIdle()
            val ui = instrumentation.uiAutomation
            val safe = label.replace(Regex("[^A-Za-z0-9_-]"), "_")
            // 不用 shell `uiautomator dump`（测试进程已占用 UiAutomation 服务，第二个服务会注册冲突崩溃）；
            // 需要节点详情时测试本身用 UiDevice.findObjects 读取。screencap 走 shell 截图已实测稳定可用。
            val commands = listOf("screencap -p /data/local/tmp/hita_e2e_$safe.png")
            for (cmd in commands) {
                val pfd = ui.executeShellCommand(cmd)
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
            }
        }
    }

    private fun findNodeByTag(node: AccessibilityNodeInfo?, tag: String): AccessibilityNodeInfo? {
        if (node == null) return null
        val id = runCatching { node.viewIdResourceName }.getOrNull()
        if (id == tag) return node
        for (i in 0 until runCatching { node.childCount }.getOrDefault(0)) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val found = findNodeByTag(child, tag)
            if (found != null) return found
        }
        return null
    }

    private fun subtreeText(node: AccessibilityNodeInfo?): String {
        if (node == null) return ""
        val own = runCatching { node.text?.toString().orEmpty() }.getOrDefault("")
        val children = StringBuilder()
        val count = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val t = subtreeText(child)
            if (t.isNotBlank()) {
                if (children.isNotEmpty()) children.append(' ')
                children.append(t)
            }
        }
        return if (own.isBlank()) children.toString() else if (children.isEmpty()) own else "$own $children"
    }

    private fun subtreeTextForTag(tag: String): String {
        val root = runCatching { instrumentation.uiAutomation.rootInActiveWindow }.getOrNull() ?: return ""
        return subtreeText(findNodeByTag(root, tag))
    }

    private fun addAttemptsValue(scenario: String, sessionCookie: String, requestId: String): Int =
        getSelectionStats(scenario, sessionCookie)
            .getAsJsonObject("addAttempts")
            .get(requestId)
            ?.asInt ?: 0

    private fun waitForAttemptCount(
        scenario: String,
        sessionCookie: String,
        requestId: String,
        expected: Int,
        timeoutMs: Long,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (addAttemptsValue(scenario, sessionCookie, requestId) == expected) return true
            Thread.sleep(300)
        }
        return false
    }

    private fun tagInRawTree(tag: String): Boolean {
        val root = runCatching { instrumentation.uiAutomation.rootInActiveWindow }.getOrNull() ?: return false
        return findNodeByTag(root, tag) != null
    }

    /** 在节点自身或祖先上执行 ACTION_CLICK 无障碍语义动作，直接调用 Compose onClick，不注入屏幕像素坐标。 */
    private fun performSemanticClick(start: AccessibilityNodeInfo?): Boolean {
        var current = start
        while (current != null) {
            val hasClick = runCatching { current.isClickable }.getOrDefault(false) ||
                runCatching {
                    current.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } == true
                }.getOrDefault(false)
            if (hasClick && runCatching { current.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                return true
            }
            current = runCatching { current.parent }.getOrNull()
        }
        return false
    }

    /**
     * 注入慢速拖动并在终点静止 250ms 后再抬起，保证松手速度为 0、不触发 Compose LazyColumn 的惯性 fling。
     * `UiDevice.swipe` 默认几十毫秒划完数百像素会形成数千 px/s 的 fling，把目标卡直接甩出屏幕并钉死在底部。
     */
    private fun slowDragY(fromY: Int, toY: Int) {
        val ui = instrumentation.uiAutomation
        val cx = context.resources.displayMetrics.widthPixels.toFloat() / 2f
        val start = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, cx, fromY.toFloat(), 0)
        ui.injectInputEvent(down, true)
        down.recycle()
        val steps = 20
        for (i in 1..steps) {
            Thread.sleep(25L)
            val now = SystemClock.uptimeMillis()
            val y = fromY + (toY - fromY) * i.toFloat() / steps.toFloat()
            val move = MotionEvent.obtain(start, now, MotionEvent.ACTION_MOVE, cx, y, 0)
            ui.injectInputEvent(move, true)
            move.recycle()
        }
        Thread.sleep(250L)
        val upTime = SystemClock.uptimeMillis()
        val up = MotionEvent.obtain(start, upTime, MotionEvent.ACTION_UP, cx, toY.toFloat(), 0)
        ui.injectInputEvent(up, true)
        up.recycle()
        Thread.sleep(200L)
    }

    /** 先把列表慢速拉回顶部（已知起点），再小步慢速单调向下扫描直至目标 tag 进入原始无障碍树。 */
    private fun scrollTagIntoTree(tag: String, maxSteps: Int = 24): Boolean {
        if (tagInRawTree(tag)) return true
        val h = context.resources.displayMetrics.heightPixels
        repeat(2) { slowDragY((h * 0.56f).toInt(), (h * 0.78f).toInt()) }
        repeat(maxSteps) {
            if (tagInRawTree(tag)) return true
            slowDragY((h * 0.76f).toInt(), (h * 0.62f).toInt())
        }
        return tagInRawTree(tag)
    }

    private fun clickTagByAction(tag: String) {
        repeat(4) {
            if (!tagInRawTree(tag)) {
                assertTrue("滚动后未在无障碍树中找到节点 $tag", scrollTagIntoTree(tag))
            }
            Thread.sleep(120)
            val root = runCatching { instrumentation.uiAutomation.rootInActiveWindow }.getOrNull()
            val node = findNodeByTag(root, tag)
            if (performSemanticClick(node)) {
                device.waitForIdle()
                return
            }
            Thread.sleep(300)
        }
        assertTrue("对节点执行 ACTION_CLICK 失败: $tag", false)
    }

    private suspend fun awaitSuccess(
        liveData: LiveData<DataState<ShenzhenCourseCatalogPage>>,
    ): ShenzhenCourseCatalogPage {
        val queue = LinkedBlockingQueue<DataState<ShenzhenCourseCatalogPage>>()
        val observer = Observer<DataState<ShenzhenCourseCatalogPage>> { state ->
            if (state.state != DataState.STATE.LOADING && state.state != DataState.STATE.NOTHING) {
                queue.offer(state)
            }
        }
        instrumentation.runOnMainSync { liveData.observeForever(observer) }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (true) {
                val remaining = deadline - System.nanoTime()
                assertTrue("等待目录查询超时", remaining > 0)
                val state = queue.poll(remaining, TimeUnit.NANOSECONDS) ?: error("目录查询超时")
                assertEquals(state.message, DataState.STATE.SUCCESS, state.state)
                return requireNotNull(state.data)
            }
        } finally {
            instrumentation.runOnMainSync { liveData.removeObserver(observer) }
        }
    }

    private fun getSelectionStats(scenario: String, sessionCookie: String): com.google.gson.JsonObject {
        val encoded = URLEncoder.encode(sessionCookie, StandardCharsets.UTF_8.toString())
        return getJson("http://127.0.0.1:18765/mock/selection-stats?scenario=$scenario&session=$encoded")
            .let { JsonParser().parse(it).asJsonObject }
    }

    private fun getJson(urlString: String): String {
        var last: Exception? = null
        repeat(3) {
            try {
                val conn = URL(urlString).openConnection() as HttpURLConnection
                conn.connectTimeout = 5_000
                conn.readTimeout = 5_000
                return try {
                    if (conn.responseCode !in 200..299) error("MockJW HTTP ${conn.responseCode}")
                    conn.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                last = e
                Thread.sleep(300)
            }
        }
        throw IllegalStateException("无法连接本机 MockJW（确认已启动 18765 且 adb reverse 已配置）", last)
    }

    private object EntryPointAccessorsHolder {
        fun easRepository(context: Context): EASRepository =
            dagger.hilt.android.EntryPointAccessors.fromApplication(
                context, EasRepositoryWiringEntryPoint::class.java,
            ).easRepository()
    }

    companion object {
        private const val JOB_PREFS = "shenzhen_course_selection_jobs"
        private const val JOB_PAYLOAD_KEY = "payload_v1"
    }
}
