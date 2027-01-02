package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.gateway.AgentCommonFreeResult
import cn.limpu.hita.agent.gateway.AgentFriendBusySlot
import cn.limpu.hita.agent.gateway.AgentFriendScheduleSnapshot
import cn.limpu.hita.agent.gateway.AgentFreeWindow
import cn.limpu.hita.agent.gateway.AgentReadGateway
import cn.limpu.hita.agent.gateway.AgentScopeSummary
import cn.limpu.hita.agent.gateway.AgentScoreResult
import cn.limpu.hita.agent.gateway.AgentScoreTerm
import cn.limpu.hita.agent.gateway.AgentSessionSnapshot
import cn.limpu.hita.agent.gateway.AgentTimetableOverview
import cn.limpu.hita.agent.gateway.AgentWeekTime
import cn.limpu.hita.agent.gateway.TermMatcher
import cn.limpu.hita.agent.gateway.courseScoreDisplayText
import cn.limpu.hita.agent.gateway.mergeTimeSpans
import cn.limpu.hita.agent.guide.AppFeatureGuide
import cn.limpu.hita.data.contacts.ContactCategory
import cn.limpu.hita.data.contacts.ContactsCampus
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.TermItem
import java.util.Calendar
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentReadToolsContractTest {

    private val nowMs = 1_785_000_000_000L // 固定测试时钟，避免真实时间漂移

    private fun session(
        loggedIn: Boolean = true,
        campus: EASToken.Campus = EASToken.Campus.SHENZHEN,
        stutype: EASToken.TYPE = EASToken.TYPE.UNDERGRAD,
        scopeToken: String = "session-A",
    ) = AgentSessionSnapshot(loggedIn, campus, stutype, scopeToken)

    private fun JSONObject.assertNoSecret(secret: String) {
        assertFalse("Response leaked forbidden private value: $secret\nActual: $this", this.toString().contains(secret))
    }

    // ── 1. GetAppContextTool ──
    @Test
    fun `get_app_context normal empty logged-out and session-switch cases`() = kotlinx.coroutines.runBlocking {
        val gateway = FakeAgentReadGateway(session(true))
        val ctx = makeToolContext(gateway)
        val tool = GetAppContextTool()

        val normal = JSONObject(tool.runWithClock(ctx, nowMs))
        assertTrue(normal.getBoolean("ok"))
        assertTrue(normal.getBoolean("logged_in"))
        assertEquals("shenzhen", normal.getString("campus"))
        assertEquals(12, normal.getInt("teaching_week"))
        assertEquals("SECRET_DISPLAY_SCOPE_NAME", normal.getJSONObject("display_scope").getString("name"))

        gateway.environmentValue = gateway.environmentValue.copy(currentWeek = null, displayScope = null)
        val emptyEnv = JSONObject(tool.runWithClock(ctx, nowMs))
        assertTrue(emptyEnv.getBoolean("ok"))
        assertTrue(emptyEnv.isNull("teaching_week"))
        assertTrue(emptyEnv.isNull("display_scope"))

        gateway.environmentCalls = 0
        gateway.currentSession = session(false, EASToken.Campus.SHENZHEN, scopeToken = "out")
        val loggedOut = JSONObject(tool.runWithClock(ctx, nowMs))
        assertFalse(loggedOut.getBoolean("logged_in"))
        assertFalse(loggedOut.has("campus"))
        assertFalse(loggedOut.has("display_scope"))
        assertFalse(loggedOut.has("teaching_week"))
        assertFalse(loggedOut.has("local_data_counts"))
        assertFalse(loggedOut.toString().contains("SECRET_DISPLAY_SCOPE_NAME"))
        assertFalse("must not query private environment counts when logged out", gateway.environmentCalls > 0)

        // 读取过程中会话被切到另一账号 → 不返回旧账号显示目标
        gateway.currentSession = session(true)
        gateway.onMethodCompleted = { method ->
            if (method == "environment") gateway.currentSession = session(true, EASToken.Campus.BENBU, scopeToken = "session-B")
        }
        val switched = JSONObject(tool.runWithClock(ctx, nowMs))
        assertEquals("session_changed", switched.getString("error"))
        switched.assertNoSecret("SECRET_DISPLAY_SCOPE_NAME")
        assertFalse(switched.has("campus"))
    }

    // ── 2. ListTimetablesAndGroupsTool ──
    @Test
    fun `list_timetables_and_groups normal empty logged-out and cross-session cases`() = kotlinx.coroutines.runBlocking {
        val gateway = FakeAgentReadGateway(session(true))
        val ctx = makeToolContext(gateway)
        val tool = ListTimetablesAndGroupsTool()

        val normal = JSONObject(tool.run(ctx, "{}"))
        assertTrue(normal.getBoolean("ok"))
        assertEquals(2, normal.getInt("timetable_count"))
        assertEquals(1, normal.getInt("group_count"))
        assertEquals("tt-1", normal.getJSONArray("timetables").getJSONObject(0).getString("timetable_id"))

        gateway.timetablesOverview = AgentTimetableOverview(null, null, emptyList(), emptyList())
        val empty = JSONObject(tool.run(ctx, "{}"))
        assertTrue(empty.getBoolean("ok"))
        assertEquals(0, empty.getJSONArray("timetables").length())
        assertTrue(empty.isNull("display_scope"))

        gateway.currentSession = session(false)
        val callsBeforeLoggedOut = gateway.timetablesCalls
        val loggedOut = JSONObject(tool.run(ctx, "{}"))
        assertEquals("login_required", loggedOut.getString("error"))
        assertEquals(callsBeforeLoggedOut, gateway.timetablesCalls)
        loggedOut.assertNoSecret("SECRET_TIMETABLE_NAME")

        gateway.currentSession = session(true)
        gateway.onMethodCompleted = { gateway.currentSession = session(true, scopeToken = "account-2") }
        val switched = JSONObject(tool.run(ctx, "{}"))
        assertEquals("session_changed", switched.getString("error"))
        switched.assertNoSecret("SECRET_TIMETABLE_NAME")
    }

    // ── 3. QueryScoresTool ──
    @Test
    fun `query_scores normal empty logged-out cross-account stale and GPA fidelity cases`() = kotlinx.coroutines.runBlocking {
        val gateway = FakeAgentReadGateway(session(true))
        val ctx = makeToolContext(gateway)
        val tool = QueryScoresTool()

        val normal = JSONObject(tool.run(ctx, "{\"term\":\"2025-2026-2\",\"online\":true}"))
        assertTrue(normal.getBoolean("ok"))
        assertFalse(normal.getBoolean("has_stale_data"))
        assertEquals("2025-2026-2", gateway.scoreRequests.first().first)
        val term = normal.getJSONArray("terms").getJSONObject(0)
        assertEquals("3.85", term.getJSONObject("summary").getString("gpa"))
        assertEquals("88.5", term.getJSONObject("summary").getString("weighted_average"))
        assertEquals("SECRET_COURSE_NAME", term.getJSONArray("courses").getJSONObject(0).getString("course_name"))

        gateway.scoreResult = AgentScoreResult(terms = emptyList())
        val empty = JSONObject(tool.run(ctx, "{}"))
        assertTrue(empty.getBoolean("ok"))
        assertEquals(0, empty.getInt("term_count"))

        gateway.scoreResult = AgentScoreResult(
            terms = listOf(normalTerm(isStale = true, source = "local_cache", gpa = "").copy(courses = emptyList())),
        )
        val staleNoGpa = JSONObject(tool.run(ctx, "{\"online\":false}"))
        assertTrue(staleNoGpa.getBoolean("has_stale_data"))
        val staleTerm = staleNoGpa.getJSONArray("terms").getJSONObject(0)
        assertEquals(0, staleTerm.getJSONArray("courses").length())
        assertFalse("Blank GPA must not be fabricated or returned as fake value", staleTerm.getJSONObject("summary").has("gpa"))
        assertTrue(staleNoGpa.getString("freshness_note").contains("缓存"))

        // 未登录：既拒绝，也从未调用底层数据方法
        gateway.currentSession = session(false)
        val callsBeforeLoggedOut = gateway.scoresCalls
        val loggedOut = JSONObject(tool.run(ctx, "{}"))
        assertEquals("login_required", loggedOut.getString("error"))
        assertEquals(callsBeforeLoggedOut, gateway.scoresCalls)
        loggedOut.assertNoSecret("SECRET_COURSE_NAME")
        loggedOut.assertNoSecret("3.85")

        // 外部 owner_key 越权参数：中央策略直接拒绝
        gateway.currentSession = session(true)
        val idor = JSONObject(tool.run(ctx, "{\"owner_key\":\"BENBU:other-person\"}"))
        assertEquals("forbidden_scope_param", idor.getString("error"))
        assertEquals(callsBeforeLoggedOut, gateway.scoresCalls)

        // 查询途中换号：即使 gateway 返回了旧账号结果也不回显
        gateway.onMethodCompleted = { method ->
            if (method == "queryScores") gateway.currentSession = session(true, campus = EASToken.Campus.BENBU, scopeToken = "other-user-B")
        }
        val crossUser = JSONObject(tool.run(ctx, "{\"online\":true}"))
        assertEquals("session_changed", crossUser.getString("error"))
        crossUser.assertNoSecret("SECRET_COURSE_NAME")
        crossUser.assertNoSecret("88.5")

        assertEquals("优秀", courseScoreDisplayText("优秀", 0))
        assertEquals("88", courseScoreDisplayText(null, 88))
        assertEquals("--", courseScoreDisplayText("", -1))
    }

    private fun normalTerm(isStale: Boolean, source: String, gpa: String) = AgentScoreTerm(
        termLabel = "2025-2026春季", yearCode = "2025-2026", termCode = "2", isCurrent = true,
        source = source, isStale = isStale, cachedAtMs = nowMs, message = null,
        weightedAverage = "88.5", gpa = gpa, rank = "12/120", earnedCredits = "72", passedCourses = "28",
        courses = listOf(cn.limpu.hita.agent.gateway.AgentCourseScore("SECRET_COURSE_NAME", "CS101", "95", 3f, "必修")),
    )

    // ── 4. QueryExamsTool ──
    @Test
    fun `query_exams normal empty filter logged-out cross-session cases`() = kotlinx.coroutines.runBlocking {
        val gateway = FakeAgentReadGateway(session(true))
        val ctx = makeToolContext(gateway)
        val tool = QueryExamsTool()

        val normal = JSONObject(tool.run(ctx, "{}"))
        assertTrue(normal.getBoolean("ok"))
        assertEquals(2, normal.getInt("returned_official_and_memo"))
        assertEquals("教务考试", normal.getJSONArray("exams").getJSONObject(0).getString("origin"))
        assertEquals("考试备忘录", normal.getJSONArray("exams").getJSONObject(1).getString("origin"))
        assertEquals(1, normal.getJSONArray("local_timetable_exams").length())

        val fullBundle = gateway.examBundle
        gateway.examBundle = fullBundle.copy(officialAndMemoExams = emptyList(), localTimetableExams = emptyList())
        val empty = JSONObject(tool.run(ctx, "{}"))
        assertTrue(empty.getBoolean("ok"))
        assertEquals(0, empty.getJSONArray("exams").length())
        assertEquals(0, empty.getJSONArray("local_timetable_exams").length())

        gateway.examBundle = fullBundle
        // 过滤与截断标记准确
        val filtered = JSONObject(tool.run(ctx, "{\"limit\":1,\"include_local_timetable\":false}"))
        assertTrue(filtered.getBoolean("truncated"))
        assertFalse(filtered.has("local_timetable_exams"))
        assertEquals(1, filtered.getJSONArray("exams").length())

        val kw = JSONObject(tool.run(ctx, "{\"keyword\":\"SECRET_EXAM_MEMO\"}"))
        assertEquals(1, kw.getInt("total_matching_official_and_memo"))

        // 恢复数据用于后续用例
        gateway.currentSession = session(false)
        val callsBeforeLoggedOut = gateway.examsCalls
        val loggedOut = JSONObject(tool.run(ctx, "{}"))
        assertEquals("login_required", loggedOut.getString("error"))
        assertEquals(callsBeforeLoggedOut, gateway.examsCalls)
        loggedOut.assertNoSecret("SECRET_EXAM")

        gateway.currentSession = session(true)
        gateway.onMethodCompleted = { gateway.currentSession = session(false, scopeToken = "logged-out-now") }
        val switched = JSONObject(tool.run(ctx, "{}"))
        assertEquals("session_changed", switched.getString("error"))
        switched.assertNoSecret("SECRET_EXAM")
        switched.assertNoSecret("T5101")
    }

    // ── 5. QueryFriendTimetablesTool ──
    @Test
    fun `query_friend_timetables list schedule BUSY privacy and common free cases`() = kotlinx.coroutines.runBlocking {
        val gateway = FakeAgentReadGateway(session(true))
        val ctx = makeToolContext(gateway)
        val tool = QueryFriendTimetablesTool()

        val list = JSONObject(tool.run(ctx, "{\"mode\":\"list\"}", nowMs))
        assertEquals(2, list.getInt("matched_friend_count"))
        assertFalse(list.getJSONArray("friends").getJSONObject(0).has("share_id"))

        val filtered = JSONObject(tool.run(ctx, "{\"mode\":\"list\",\"friend\":\"FRIEND_A\"}", nowMs))
        assertEquals(1, filtered.getInt("matched_friend_count"))

        // schedule: FULL 给课名；BUSY 即使上游错误带了课名也必须剥掉
        val weekStart = AgentWeekTime.mondayStartMs(0, nowMs)
        gateway.friendSchedules["share-A"] = AgentFriendScheduleSnapshot(
            friend = gateway.friends[0].copy(mode = "FULL"),
            weekStartMs = weekStart,
            slots = listOf(AgentFriendBusySlot(weekStart + 3_600_000L, weekStart + 7_200_000L, "FULL_VISIBLE_COURSE")),
        )
        gateway.friendSchedules["share-B"] = AgentFriendScheduleSnapshot(
            friend = gateway.friends[1].copy(mode = "BUSY"),
            weekStartMs = weekStart,
            slots = listOf(AgentFriendBusySlot(weekStart + 3_600_000L, weekStart + 7_200_000L, "BUSY_MUST_STRIP_COURSE")),
        )
        val fullSlot = JSONObject(tool.run(ctx, "{\"mode\":\"schedule\",\"friend\":\"FRIEND_A\"}", nowMs))
        assertEquals("FULL_VISIBLE_COURSE", fullSlot.getJSONArray("slots").getJSONObject(0).getString("course_name"))

        val busySlot = JSONObject(tool.run(ctx, "{\"mode\":\"schedule\",\"friend\":\"FRIEND_B\"}", nowMs))
        assertFalse(busySlot.getJSONArray("slots").getJSONObject(0).has("course_name"))
        busySlot.assertNoSecret("BUSY_MUST_STRIP_COURSE")

        // 空与未登录
        gateway.friends = emptyList()
        val emptyList = JSONObject(tool.run(ctx, "{\"mode\":\"list\"}", nowMs))
        assertEquals(0, emptyList.getJSONArray("friends").length())
        assertTrue(emptyList.getJSONArray("friends").toString().isEmpty() || emptyList.has("hint"))

        gateway.currentSession = session(false)
        val callsBeforeLoggedOut = gateway.listFriendsCalls
        val loggedOut = JSONObject(tool.run(ctx, "{\"mode\":\"list\"}", nowMs))
        assertEquals("login_required", loggedOut.getString("error"))
        assertEquals(callsBeforeLoggedOut, gateway.listFriendsCalls)
        loggedOut.assertNoSecret("SECRET_FRIEND")

        // free_time 正常与不兼容
        gateway.currentSession = session(true)
        gateway.friends = listOf(
            cn.limpu.hita.agent.gateway.AgentFriendSummary("share-A", "好友甲", "学期", "FULL", 0L, 9999999999999L, 0L),
        )
        gateway.commonFreeResults["share-A"] = AgentCommonFreeResult(
            friendName = "好友甲", mode = "FULL", weekStartMs = weekStart, status = "ok",
            freeWindows = listOf(AgentFreeWindow("2026-06-01", 510, 690, weekStart + 30_600_000L, weekStart + 41_400_000L)),
        )
        val freeOk = JSONObject(tool.run(ctx, "{\"mode\":\"free_time\",\"friend\":\"好友甲\"}", nowMs))
        assertTrue(freeOk.getBoolean("ok"))
        assertEquals(1, freeOk.getInt("free_window_count"))
        assertEquals("08:30", freeOk.getJSONArray("free_windows").getJSONObject(0).getString("start_time"))

        gateway.commonFreeResults["share-A"] = freeOkDummyIncompatible(weekStart)
        val incompat = JSONObject(tool.run(ctx, "{\"mode\":\"free_time\",\"friend\":\"好友甲\"}", nowMs))
        assertFalse(incompat.getBoolean("ok"))
        assertEquals("incompatible_periods", incompat.getString("error"))
        assertFalse(incompat.has("free_windows"))

        val badMode = JSONObject(tool.run(ctx, "{\"mode\":\"delete\"}", nowMs))
        assertEquals("invalid_param", badMode.getString("error"))

        // 跨会话隔离：listFriends 途中换号
        gateway.onMethodCompleted = { method ->
            if (method == "listFriends") gateway.currentSession = session(true, scopeToken = "other-account")
        }
        val crossSession = JSONObject(tool.run(ctx, "{\"mode\":\"list\"}", nowMs))
        assertEquals("session_changed", crossSession.getString("error"))
        crossSession.assertNoSecret("好友甲")
    }

    private fun freeOkDummyIncompatible(weekStart: Long) =
        AgentCommonFreeResult("好友甲", "FULL", weekStart, "incompatible_periods", emptyList())

    // ── 6. SearchCampusContactsTool ──
    @Test
    fun `search_campus_contacts normal operator empty logged-out cross-campus and invalid cases`() = kotlinx.coroutines.runBlocking {
        val gateway = FakeAgentReadGateway(session(true, EASToken.Campus.SHENZHEN))
        val contactsCalls = mutableListOf<ContactsCampus>()
        val ctx = makeToolContext(gateway, contactsCalls)
        val tool = SearchCampusContactsTool()

        // 正常真实数据
        val normal = JSONObject(tool.run(ctx, "{\"query\":\"李莉\"}"))
        assertTrue(normal.getBoolean("ok"))
        assertEquals("shenzhen", normal.getString("campus"))
        assertEquals("2026-12-31", normal.getString("data_updated_at"))
        assertEquals("李莉", normal.getJSONArray("people").getJSONObject(0).getString("name"))
        assertTrue(normal.toString().contains("0755-26403724"))
        assertEquals("教务与招生", ContactCategory.ACADEMIC.let { ctx.stringText(it.titleRes) })

        // 运营商查询直达电信/移动/联通细分条目
        val telecom = JSONObject(tool.run(ctx, "{\"query\":\"电信宽带\"}"))
        assertTrue(telecom.getBoolean("ok"))
        assertTrue(telecom.getJSONArray("departments").length() >= 1)
        assertTrue(telecom.toString().contains("电信"))

        // 总览模式带分类中文名与热线 options
        val overview = JSONObject(tool.run(ctx, "{}"))
        assertTrue(overview.getJSONArray("departments").getJSONObject(0).getString("category_title").isNotBlank())
        val hotlines = overview.getJSONArray("hotlines")
        assertTrue(hotlines.length() >= 5)
        val nicHotline = (0 until hotlines.length()).map { hotlines.getJSONObject(it) }.first { it.getString("title").contains("校园网") }
        assertTrue(nicHotline.getJSONArray("options").length() >= 5)

        // 无结果时不编造
        val none = JSONObject(tool.run(ctx, "{\"query\":\"zzqxx987654321不存在\"}"))
        assertTrue(none.getBoolean("ok"))
        assertEquals(0, none.getInt("matched_person_count"))
        assertEquals(0, none.getJSONArray("people").length())

        // 非法分类：在调用数据源前拒绝
        val callsBeforeInvalid = contactsCalls.size
        val badCat = JSONObject(tool.run(ctx, "{\"category\":\"not_a_category\"}"))
        assertEquals("invalid_param", badCat.getString("error"))
        assertEquals(callsBeforeInvalid, contactsCalls.size)

        // 未登录：不调用通讯录搜索，也不含任何电话数字
        gateway.currentSession = session(false, EASToken.Campus.SHENZHEN)
        val loggedOut = JSONObject(tool.run(ctx, "{\"query\":\"李莉\"}"))
        assertEquals("login_required", loggedOut.getString("error"))
        assertFalse(loggedOut.getBoolean("ok"))
        assertEquals(callsBeforeInvalid, contactsCalls.size)
        assertFalse(loggedOut.toString().contains("0755"))
        assertFalse(loggedOut.toString().contains("李莉"))

        // 跨校区参数请求：登录深圳但显式要求 benbu → 拦截，绝不查其他校区
        gateway.currentSession = session(true, EASToken.Campus.SHENZHEN)
        val crossParam = JSONObject(tool.run(ctx, "{\"query\":\"校医院\",\"campus\":\"benbu\"}"))
        assertEquals("campus_mismatch", crossParam.getString("error"))
        assertEquals(callsBeforeInvalid, contactsCalls.size)

        // 登录本部：只查 harbin 数据源，查不到深圳专属人李钊颖
        contactsCalls.clear()
        gateway.currentSession = session(true, EASToken.Campus.BENBU)
        val benbuSearch = JSONObject(tool.run(ctx, "{\"query\":\"李钊颖\"}"))
        assertEquals("benbu", benbuSearch.getString("campus"))
        assertEquals(listOf(ContactsCampus.HARBIN), contactsCalls)
        assertEquals(0, benbuSearch.getJSONArray("people").length())
        assertEquals(0, benbuSearch.getJSONArray("departments").length())
        assertEquals(0, benbuSearch.getInt("matched_person_count"))
        assertFalse(benbuSearch.toString().contains("0755-26403724"))

        // 检索途中账号切换/登出：已查到的旧校区结果不回显
        gateway.currentSession = session(true, EASToken.Campus.SHENZHEN)
        contactsCalls.clear()
        val contactsCallsLocal = contactsCalls
        val ctxSwitch = makeToolContext(
            gateway,
            contactsCallsLocal,
            onContactsBeforeReturn = {
                gateway.currentSession = session(false, EASToken.Campus.WEIHAI, scopeToken = "out-mid")
            },
        )
        val midSwitch = JSONObject(tool.run(ctxSwitch, "{\"query\":\"李莉\"}"))
        assertEquals("session_changed", midSwitch.getString("error"))
        midSwitch.assertNoSecret("0755-26403724")
        midSwitch.assertNoSecret("李莉")
    }

    // ── 7. QueryAppGuideTool 与 More 规则独立真值表 ──
    @Test
    fun `query_app_guide reports correct visibility and never leaks default campus when logged out`() = kotlinx.coroutines.runBlocking {
        val gateway = FakeAgentReadGateway(session(true, EASToken.Campus.SHENZHEN))
        val tool = QueryAppGuideTool()

        val szLoggedIn = JSONObject(tool.run(makeToolContext(gateway), "{\"query\":\"校园通讯录\"}"))
        assertTrue(szLoggedIn.getBoolean("logged_in"))
        assertEquals("shenzhen", szLoggedIn.getString("campus"))
        val contactsEntry = szLoggedIn.getJSONArray("entries").let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it) }.first { it.getString("title") == "校园通讯录" }
        }
        assertTrue(contactsEntry.getString("path").contains("更多资源"))
        assertTrue(contactsEntry.getBoolean("requires_login"))
        assertTrue(contactsEntry.getBoolean("currently_visible_to_user"))

        gateway.currentSession = session(false, EASToken.Campus.SHENZHEN)
        val loggedOut = JSONObject(tool.run(makeToolContext(gateway), "{\"query\":\"校园通讯录\"}"))
        assertFalse(loggedOut.getBoolean("logged_in"))
        assertFalse("logged-out guide output must not report default campus as user campus", loggedOut.has("campus"))
        val outEntry = loggedOut.getJSONArray("entries").getJSONObject(0)
        assertFalse(outEntry.getBoolean("currently_visible_to_user"))
        assertTrue(outEntry.getString("visibility_reason").contains("未登录"))

        // 空 query 返回非空总览
        val overview = JSONObject(tool.run(makeToolContext(gateway), "{}"))
        assertTrue(overview.getInt("returned_count") > 0)
    }

    @Test
    fun `AppFeatureGuide independent visibility truth table matches approved More policy`() {
        data class Case(
            val id: String,
            val loggedIn: Boolean,
            val campus: EASToken.Campus,
            val type: EASToken.TYPE = EASToken.TYPE.UNDERGRAD,
            val expected: Boolean,
        )

        val cases = listOf(
            Case("more_academic_root", false, EASToken.Campus.SHENZHEN, expected = false),
            Case("more_academic_root", true, EASToken.Campus.WEIHAI, expected = true),
            Case("more_resources_root", false, EASToken.Campus.WEIHAI, expected = true),
            Case("jw_exam", false, EASToken.Campus.SHENZHEN, expected = false),
            Case("jw_exam", true, EASToken.Campus.BENBU, expected = true),
            Case("jw_score", false, EASToken.Campus.WEIHAI, expected = false),
            Case("jw_score", true, EASToken.Campus.WEIHAI, expected = true),
            Case("jw_empty_classroom", false, EASToken.Campus.BENBU, expected = false),
            Case("jw_empty_classroom", true, EASToken.Campus.BENBU, expected = true),
            Case("jw_credit_plan", false, EASToken.Campus.SHENZHEN, expected = false),
            Case("jw_credit_plan", true, EASToken.Campus.WEIHAI, expected = true),
            Case("jw_sz_grade_detail", false, EASToken.Campus.SHENZHEN, expected = false),
            Case("jw_sz_grade_detail", true, EASToken.Campus.SHENZHEN, expected = true),
            Case("jw_sz_grade_detail", true, EASToken.Campus.BENBU, expected = false),
            Case("jw_sz_grade_detail", true, EASToken.Campus.WEIHAI, expected = false),
            Case("jw_catalog", true, EASToken.Campus.SHENZHEN, EASToken.TYPE.UNDERGRAD, true),
            Case("jw_catalog", true, EASToken.Campus.WEIHAI, EASToken.TYPE.GRAD, true),
            Case("jw_catalog", true, EASToken.Campus.WEIHAI, EASToken.TYPE.UNDERGRAD, false),
            Case("jw_catalog", true, EASToken.Campus.BENBU, EASToken.TYPE.UNDERGRAD, false),
            Case("jw_catalog", false, EASToken.Campus.SHENZHEN, EASToken.TYPE.UNDERGRAD, false),
            Case("jw_open_lab", true, EASToken.Campus.WEIHAI, EASToken.TYPE.UNDERGRAD, true),
            Case("jw_open_lab", true, EASToken.Campus.WEIHAI, EASToken.TYPE.GRAD, false),
            Case("jw_open_lab", true, EASToken.Campus.SHENZHEN, EASToken.TYPE.UNDERGRAD, false),
            Case("res_query", false, EASToken.Campus.BENBU, expected = true),
            Case("res_pr", false, EASToken.Campus.BENBU, expected = true),
            Case("res_useful_links", false, EASToken.Campus.SHENZHEN, expected = false),
            Case("res_useful_links", true, EASToken.Campus.WEIHAI, expected = true),
            Case("res_campus_contacts", false, EASToken.Campus.SHENZHEN, expected = false),
            Case("res_campus_contacts", true, EASToken.Campus.BENBU, expected = true),
            Case("ext_campus_card", false, EASToken.Campus.SHENZHEN, expected = false),
            Case("ext_campus_card", true, EASToken.Campus.SHENZHEN, expected = true),
            Case("ext_campus_card", true, EASToken.Campus.BENBU, expected = false),
            Case("ext_benbu_campus_card", true, EASToken.Campus.BENBU, expected = true),
            Case("ext_benbu_campus_card", true, EASToken.Campus.SHENZHEN, expected = false),
            Case("ext_benbu_campus_card", true, EASToken.Campus.WEIHAI, expected = false),
            Case("ext_benbu_campus_card", false, EASToken.Campus.BENBU, expected = false),
            Case("ext_benbu_library", true, EASToken.Campus.BENBU, expected = true),
            Case("ext_benbu_library", true, EASToken.Campus.WEIHAI, expected = false),
            Case("ext_weihai_campus_card", true, EASToken.Campus.WEIHAI, expected = true),
            Case("ext_weihai_campus_card", true, EASToken.Campus.BENBU, expected = false),
            Case("ext_weihai_library", true, EASToken.Campus.WEIHAI, expected = true),
            Case("ext_weihai_library", false, EASToken.Campus.WEIHAI, expected = false),
            Case("ext_teaching_evaluation", true, EASToken.Campus.SHENZHEN, expected = true),
            Case("ext_teaching_evaluation", false, EASToken.Campus.SHENZHEN, expected = false),
            Case("ext_teaching_evaluation", true, EASToken.Campus.BENBU, expected = false),
            Case("ext_teaching_evaluation", true, EASToken.Campus.WEIHAI, expected = false),
            Case("set_atrust", false, EASToken.Campus.SHENZHEN, expected = false),
            Case("set_atrust", true, EASToken.Campus.SHENZHEN, expected = true),
            Case("set_atrust", true, EASToken.Campus.WEIHAI, expected = false),
            Case("set_reminder", false, EASToken.Campus.WEIHAI, expected = true),
            Case("set_live_course", false, EASToken.Campus.BENBU, expected = true),
            Case("set_reset", false, EASToken.Campus.SHENZHEN, expected = true),
            Case("more_timetable_manager", false, EASToken.Campus.BENBU, expected = true),
        )

        for (c in cases) {
            val entry = AppFeatureGuide.entries.firstOrNull { it.id == c.id }
            assertNotNull("guide missing entry ${c.id}", entry)
            assertEquals("visibility mismatch for ${c.id} $c", c.expected, entry!!.isVisibleNow(c.loggedIn, c.campus, c.type))
        }
    }

    @Test
    fun `TermMatcher mergeTimeSpans and campus Monday helpers are deterministic`() {
        val t1 = TermItem("2025-2026", "2025-2026", "2", "春季").apply { isCurrent = true }
        val t2 = TermItem("2025-2026", "2025-2026", "1", "秋季")
        assertEquals(t1.id, TermMatcher.select(listOf(t2, t1), null, false).matched.single().id)
        assertTrue(TermMatcher.select(listOf(t2, t1), "2099-2100-3", false).notFoundQuery != null)

        // 前两块间隔 15 分钟（≤20 分钟）应合并；午休间隔 60 分钟（>20 分钟）应断开
        val tenMin = 600_000L
        val fifteenMin = 15 * 60_000L
        val sixtyMin = 60 * 60_000L
        val s1Start = 0L
        val s1End = tenMin // 0..10min
        val s2Start = s1End + fifteenMin // 25min 起
        val s2End = s2Start + tenMin // 25..35min
        val s3Start = s2End + sixtyMin // 95min 起（与上一段间隔 60 分钟）
        val s3End = s3Start + tenMin
        val merged = mergeTimeSpans(
            listOf(s1Start to s1End, s2Start to s2End, s3Start to s3End),
            maxGapMs = 20 * 60_000L,
        )
        assertEquals(2, merged.size)
        assertEquals(0L to s2End, merged[0])
        assertEquals(s3Start to s3End, merged[1])

        val mondayMs = AgentWeekTime.mondayStartMs(1, 1_780_000_000_000L)
        val cal = Calendar.getInstance(AgentWeekTime.campusTimeZone).apply { timeInMillis = mondayMs }
        assertEquals(Calendar.MONDAY, cal.get(Calendar.DAY_OF_WEEK))
        assertEquals(0, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, cal.get(Calendar.MINUTE))
    }
}
