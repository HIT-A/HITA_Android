package cn.limpu.hita.data.source.web.eas

import kotlinx.coroutines.async
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.model.eas.CourseItem
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import com.limpu.component.data.DataState
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.URLDecoder
import java.util.Calendar
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 固定深圳课表入口的请求与业务结果，供拆分类接入前后运行同一组回归。
 * 响应均为合成夹具；API 与 Web 使用不同端口，禁止请求真实教务。
 */
@RunWith(AndroidJUnit4::class)
class ShenzhenTimetableContractTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val api = MockWebServer()
    private val web = MockWebServer()
    private val apiRequests = CopyOnWriteArrayList<RecordedRequest>()
    private val webRequests = CopyOnWriteArrayList<RecordedRequest>()
    private val unexpectedRequests = CopyOnWriteArrayList<String>()
    private val refreshedToken = AtomicReference<EASToken>()
    private var apiResponse: (RecordedRequest) -> MockResponse = { unexpected("API", it) }
    private var webResponse: (RecordedRequest) -> MockResponse = { unexpected("Web", it) }
    private lateinit var source: EASWebSource
    private val term = TermItem("2026-2027", "2026-2027", "1", "秋季")

    @Before
    fun setUp() {
        api.dispatcher = dispatcher(apiRequests) { apiResponse(it) }
        web.dispatcher = dispatcher(webRequests) { webResponse(it) }
        val loopback = InetAddress.getByName("127.0.0.1")
        api.start(loopback, 0)
        web.start(loopback, 0)
        source = EASWebSource(
            onTokenRefreshed = { refreshedToken.set(it) },
            apiHostOverride = api.url("/").toString(),
            webHostOverride = web.url("/").toString(),
        )
    }

    @After
    fun tearDown() {
        try {
            api.shutdown()
        } finally {
            web.shutdown()
        }
        assertTrue("未配置的请求：" + unexpectedRequests, unexpectedRequests.isEmpty())
    }

    @Test
    fun subjectsPreferApiWhenBothSessionsExist() {
        apiResponse = { json(fixture("selected.json")) }
        val token = apiToken().apply { webCookies["SESSION"] = "expired-local-web" }

        val subjects = success { source.getSubjectsOfTerm(token, term) }

        val subject = subjects.single()
        assertEquals("CS1001", subject.code)
        assertEquals("数据结构", subject.name)
        assertEquals("测试教师甲", subject.teacher)
        assertEquals("测试学院", subject.school)
        assertEquals("selection-local-1", subject.key)
        assertEquals(3f, subject.credit, 0f)
        assertTrue(webRequests.isEmpty())
        val request = apiRequests.single()
        assertEquals("/app/Xsxk/queryYxkc?_lang=zh_CN", request.path)
        assertEquals("POST", request.method)
        assertEquals("bearer local-api-token", request.getHeader("authorization"))
        assertEquals("01", request.getHeader("rolecode"))
        assertTrue(request.getHeader("Cookie").orEmpty().contains("api-cookie=local-api-cookie"))
        assertTrue(!request.getHeader("Cookie").orEmpty().contains("SESSION"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("2026-2027", body.getString("p_xn"))
        assertEquals("1", body.getString("p_xq"))
        assertEquals(term.getCode(), body.getString("p_xnxq"))
        assertEquals("yixuan", body.getString("p_xkfsdm"))
        assertTrue(body.keys().asSequence().none { it.equals("rolecode", ignoreCase = true) })
    }

    @Test
    fun subjectsUseWebFallbackAndPreserveCookieRefreshCallback() {
        webResponse = {
            json(fixture("selected.json")).addHeader("Set-Cookie", "SESSION=renewed-local-web; Path=/")
        }
        val token = webToken()

        val subjects = success { source.getSubjectsOfTerm(token, term) }

        assertEquals("CS1001", subjects.single().code)
        assertEquals("数据结构", subjects.single().name)
        assertEquals("测试教师甲", subjects.single().teacher)
        assertEquals("renewed-local-web", token.webCookies["SESSION"])
        assertSame(token, refreshedToken.get())
        assertTrue(apiRequests.isEmpty())
        assertSelectedRequest(webRequests.single())
    }

    @Test
    fun webSubjectsDistinguishHttpFailureFromEmptySuccess() {
        webResponse = { json("""{"code":500,"message":"upstream unavailable"}""", 500) }
        assertEquals(
            DataState.STATE.FETCH_FAILED,
            awaitState { source.getSubjectsOfTerm(webToken(), term) }.state,
        )
        webResponse = { json("""{"yxkcList":[]}""") }
        assertTrue(success { source.getSubjectsOfTerm(webToken(), term) }.isEmpty())
    }

    @Test
    fun webSubjectsRecognizeHttpAndHtmlAuthenticationFailures() {
        for (status in listOf(401, 200)) {
            webResponse = {
                json("""<html><form action="/authentication/login"><input name="password"></form></html>""", status)
                    .setHeader("Content-Type", "text/html; charset=utf-8")
            }
            assertEquals(
                DataState.STATE.NOT_LOGGED_IN,
                awaitState { source.getSubjectsOfTerm(webToken(), term) }.state,
            )
        }
        assertEquals(2, webRequests.size)
        assertTrue(apiRequests.isEmpty())
    }

    @Test
    fun apiTimetablePreservesActualWeeksAndDeduplicatesRepeatedLessons() {
        weekFallback { week ->
            when (week) {
                1 -> matrix(listOf(row(1, 2), row(1, 2)))
                3 -> matrix(listOf(row(1, 2)))
                else -> matrix(emptyList())
            }
        }
        val token = apiToken().apply { webCookies["SESSION"] = "expired-local-web" }
        val courses = success { source.getTimetableOfTerm(term, token) }

        assertEquals(
            listOf(CourseView("数据结构", "CS1001", "测试教师甲", "B101", 1, 1, 2, listOf(1, 3))),
            courses.map(::courseView),
        )
        assertEquals(25, apiRequests.size)
        assertTrue(apiRequests.all { it.path == "/app/Kbcx/query" })
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun allCourseGroupsAreReadAndDifferentCodesAreKeptSeparate() {
        weekFallback { week ->
            if (week == 2) {
                val response = JSONObject(matrix(listOf(row(1, 2))))
                val rows = JSONArray().put(row(1, 2)).put(row(1, 2).put("KCDM", "CS1002"))
                response.getJSONArray("content").put(JSONObject().put("kcxxList", rows))
                response.toString()
            } else matrix(emptyList())
        }
        val courses = success { source.getTimetableOfTerm(term, apiToken()) }

        assertEquals(listOf("CS1001", "CS1002"), courses.map { it.code }.sortedBy { it })
        assertTrue(courses.all { it.weeks == listOf(2) })
    }

    @Test
    fun aTransientGatewayFailureOnlyRetriesTheMissingWeek() {
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        apiResponse = { request ->
            val week = JSONObject(request.body.readUtf8()).getInt("zc")
            when {
                week == 2 && attempts.incrementAndGet() == 1 -> json("{}", 503)
                week == 2 -> json(matrix(listOf(row(1, 2))))
                else -> json(matrix(emptyList()))
            }
        }
        val courses = success { source.getTimetableOfTerm(term, apiToken()) }
        assertEquals(listOf(2), courses.single().weeks)
        assertEquals(26, apiRequests.size)
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun weekBodyTimeoutRetriesOnceButOtherReadErrorsDoNotRetry() = kotlinx.coroutines.runBlocking {
        for ((cause, expected) in listOf(
            java.net.SocketTimeoutException() to 2,
            java.io.IOException() to 1,
        )) {
            var attempts = 0
            val failing = ShenzhenTimetableWebSource(
                jwFormPost = { _, _, _, _ -> error("unexpected web fallback") },
                jsonPost = { _, path, _ ->
                    assertEquals(ShenzhenImportApi.WEEK, path)
                    attempts++
                    throw java.io.UncheckedIOException(cause)
                },
                isJwAuthenticationExpired = { false },
            )
            val result = failing.getTimetableOfTermOnce(term, apiToken())
            assertEquals(DataState.STATE.FETCH_FAILED, result.state)
            assertEquals(null, result.data)
            assertEquals(expected, attempts)
        }
    }

    @Test
    fun incompleteApiTimetableCanOnlyBeReplacedByANonemptyWebTimetable() {
        weekFallback { week ->
            if (week == 2) """{"code":500}""" else matrix(listOf(row(1, 2)))
        }
        val token = apiToken().apply { webCookies["SESSION"] = "local-web-session" }
        for (body in listOf(fixture("web-timetable.json"), "[]")) {
            webResponse = { request -> when (request.path) {
                "/xszykb/queryxszykbzong" -> json(body)
                SELECTED_PATH -> json(fixture("selected.json"))
                else -> unexpected("Web", request)
            } }
            val state = awaitState { source.getTimetableOfTerm(term, token) }
            if (body == "[]") {
                assertEquals(DataState.STATE.FETCH_FAILED, state.state)
                assertEquals(null, state.data)
            } else {
                assertEquals(DataState.STATE.SUCCESS, state.state)
                assertEquals(listOf(1, 2, 4), state.data!!.single().weeks)
                assertEquals(5, state.data!!.single().begin)
            }
        }
    }

    @Test
    fun failedWeekIsNotReturnedAsACompleteTimetable() {
        weekFallback { week ->
            if (week == 2) """{"code":500,"content":[]}""" else matrix(listOf(row(1, 2)))
        }
        val state = awaitState { source.getTimetableOfTerm(term, apiToken()) }
        assertEquals(DataState.STATE.FETCH_FAILED, state.state)
        assertEquals(null, state.data)
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun missingTeachingDatesNeverDefaultToToday() {
        apiResponse = { json(matrix(emptyList())) }
        val state = awaitState { source.getStartDate(apiToken(), term) }
        assertEquals(DataState.STATE.FETCH_FAILED, state.state)
        assertEquals(null, state.data)
    }

    @Test
    fun sparseFirstWeekResolvesTheMondayEvenWhenOnlyWednesdayIsReturned() {
        apiResponse = { json(matrix(emptyList(), listOf("bad-date", "2026-09-09 00:00:00"))) }
        assertEquals(listOf(2026, 9, 7), dateParts(success { source.getStartDate(apiToken(), term) }))
    }

    @Test
    fun missingMatrixDateCanUseTheWebCalendarWithoutChangingSessionPreference() {
        apiResponse = { json(matrix(emptyList())) }
        webResponse = { json("""{"content":[{"RQ":"2026-09-07"}]}""") }
        val token = apiToken().apply { webCookies["SESSION"] = "local-web" }
        assertEquals(listOf(2026, 9, 7), dateParts(success { source.getStartDate(token, term) }))
        assertEquals("/component/queryRlZcSj", webRequests.single().path)
        assertTrue(!token.shenzhenApiRejected)
    }

    @Test
    fun unavailableFirstWeekMayUseWebCalendarWithoutRejectingApiSession() {
        apiResponse = { json("{}", 503) }
        webResponse = { json("""{"content":[{"RQ":"2026-09-07"}]}""") }
        val token = apiToken().apply { webCookies["SESSION"] = "local-web" }
        assertEquals(listOf(2026, 9, 7), dateParts(success { source.getStartDate(token, term) }))
        assertEquals(2, apiRequests.size)
        assertEquals("/component/queryRlZcSj", webRequests.single().path)
        assertTrue(!token.shenzhenApiRejected)
    }

    @Test
    fun invalidFirstWeekStopsBeforeRemainingRequests() {
        apiResponse = { json("""{"code":401}""", 401) }
        val state = awaitState { source.getTimetableOfTerm(term, apiToken()) }
        assertEquals(DataState.STATE.NOT_LOGGED_IN, state.state)
        assertEquals(1, apiRequests.size)
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun expiredPreferredWebTriesApiExactlyOnceWithoutLooping() = kotlinx.coroutines.runBlocking {
        for (recovered in listOf(true, false)) {
            val token = apiToken().apply { webCookies["SESSION"] = "web" }
            val beforeApi = apiRequests.size
            val beforeWeb = webRequests.size
            apiResponse = { json("{}", 403) }
            webResponse = { json("""{"content":[{"RQ":"2026-09-07"}]}""") }
            assertEquals(DataState.STATE.SUCCESS, source.getStartDateOnce(token, term).state)
            webResponse = { json("{}", 401) }
            if (recovered) apiResponse = { json(matrix(emptyList(), listOf("2026-09-07"))) }
            val expected = if (recovered) DataState.STATE.SUCCESS else DataState.STATE.NOT_AVAILABLE
            assertEquals(expected, source.getStartDateOnce(token, term).state)
            assertEquals(beforeWeb + 2, webRequests.size)
            assertEquals(beforeApi + 2, apiRequests.size)
            assertTrue(!token.shenzhenApiRejected)
        }
    }

    @Test
    fun firstWeekRefusalStaysWithTermAndBearerAcrossConcurrentReads() = kotlinx.coroutines.runBlocking {
        apiResponse = { json("""{"code":403}""", 403) }
        webResponse = { request -> when (request.path) {
            "/component/queryRlZcSj" -> json("""{"content":[{"RQ":"2026-09-07"}]}""")
            "/component/queryKbjg" -> json(fixture("periods.json"))
            "/xszykb/queryxszykbzong" -> json(fixture("web-timetable.json"))
            SELECTED_PATH -> json("[]")
            else -> unexpected("Web", request)
        } }
        val token = apiToken().apply { webCookies["SESSION"] = "web" }
        val date = async { source.getStartDateOnce(token, term) }
        val periods = async { source.getScheduleStructureOnce(term, true, token) }
        assertEquals(DataState.STATE.SUCCESS, date.await().state)
        assertEquals(DataState.STATE.SUCCESS, periods.await().state)
        assertEquals(DataState.STATE.SUCCESS, source.getTimetableOfTermOnce(term, token).state)
        assertEquals(1, apiRequests.size)
        assertTrue(!token.shenzhenApiRejected)
        assertTrue(!ShenzhenCoreDataSourcePolicy.shouldUseWebFallback(token))
        val other = TermItem(term.yearCode, term.yearCode, "2", "春季")
        assertEquals(DataState.STATE.SUCCESS, source.getStartDateOnce(token, other).state)
        assertEquals(2, apiRequests.size)
        token.accessToken = "replacement"
        assertEquals(DataState.STATE.SUCCESS, source.getStartDateOnce(token, other).state)
        assertEquals(3, apiRequests.size)
        token.webCookies.clear()
        assertEquals(DataState.STATE.NOT_AVAILABLE, source.getStartDateOnce(token, other).state)
        assertEquals(4, apiRequests.size)
    }

    @Test
    fun forbiddenApiUsesOnlyVerifiedWebRouteOrOffersManualRecovery() {
        apiResponse = { json("""{"code":403}""", 403) }
        val rejected = awaitState { source.getTimetableOfTerm(term, apiToken()) }
        assertEquals(DataState.STATE.NOT_AVAILABLE, rejected.state)
        assertEquals(ShenzhenImportApi.WEEK_DENIED, rejected.message)
        assertEquals(1, apiRequests.size)
        assertTrue(webRequests.isEmpty())
        webResponse = { request ->
            when (request.path) {
                "/xszykb/queryxszykbzong" -> json(
                    """[{"KEY":"xq3_jc3","SKSJ":"课程<br>[2,4周]<br>第5-6节"}]"""
                )
                SELECTED_PATH -> json("[]")
                else -> unexpected("Web", request)
            }
        }
        val token = apiToken().apply { webCookies["SESSION"] = "local-web-session" }
        val course = success { source.getTimetableOfTerm(term, token) }.single()
        assertEquals(listOf(2, 4), course.weeks)
        assertEquals(5, course.begin)
        assertEquals(2, apiRequests.size)
        assertTrue(webRequests.none { it.getHeader("authorization") != null })
    }

    @Test
    fun forbiddenApiFollowedByWebRowsWithoutAnyTimeKeepsScheduledRowsAndProtectsExistingTable() {
        apiResponse = { json("""{"code":403}""", 403) }
        val untimed = JSONObject("""{"RWH":"T48","SKSJ":"实践课程","KSJC":null,"JSJC":null}""")
        var body = JSONArray(fixture("web-timetable.json")).put(untimed).toString()
        webResponse = { request ->
            when (request.path) {
                "/xszykb/queryxszykbzong" -> json(body)
                SELECTED_PATH -> json(fixture("selected.json"))
                else -> unexpected("Web", request)
            }
        }
        val token = apiToken().apply { webCookies["SESSION"] = "local-web-session" }
        val imported = awaitState { source.getTimetableOfTerm(term, token) }
        assertEquals(DataState.STATE.SUCCESS, imported.state)
        assertEquals(listOf(1, 2, 4), imported.data?.single()?.weeks)
        assertTrue(imported.message.orEmpty().contains("1 条记录未排时间"))
        body = JSONArray().put(untimed).toString()
        val refused = awaitState { source.getTimetableOfTerm(term, token) }
        assertEquals(DataState.STATE.FETCH_FAILED, refused.state)
        assertEquals(null, refused.data)
    }

    @Test
    fun deniedApiThenWebPeriodRecoveryDoesNotGuessOrReopenAuthentication() {
        apiResponse = { json("""{"code":403}""", 403) }
        val extra = JSONObject().put("RWH", "T56").put("KEY", "xq4_jc3").put("ZC", "2,4")
            .put("KSJC", 5).put("JSJC", 0).put("SKSJ", "隐私字段")
        webResponse = { request ->
            when (request.path) {
                "/xszykb/queryxszykbzong" -> json(JSONArray(fixture("web-timetable.json")).put(extra).toString())
                SELECTED_PATH -> json("[]")
                else -> unexpected("Web", request)
            }
        }
        val token = apiToken().apply { webCookies["SESSION"] = "local-web-session" }
        val refused = awaitState { source.getTimetableOfTerm(term, token) }
        assertEquals(DataState.STATE.FETCH_FAILED, refused.state)
        assertEquals(null, refused.data)
        val message = refused.message.orEmpty()
        assertTrue(message.contains("第2行节次不完整") && message.contains("原课表已保留"))
        assertTrue(message.contains("缺少结束节次") && !message.contains("隐私字段"))
        assertEquals(1, webRequests.count { it.path == "/xszykb/queryxszykbzong" })

        extra.put("SKSJ", "课程<br>第5节至第6节")
        val imported = success { source.getTimetableOfTerm(term, token) }
        assertEquals(2, imported.size)
        assertEquals(5, imported.last().begin)
        assertEquals(2, imported.last().last)
        assertEquals(1, apiRequests.size)
        assertEquals(2, webRequests.count { it.path == "/xszykb/queryxszykbzong" })
        assertTrue(webRequests.none { it.getHeader("authorization") != null })
    }

    @Test
    fun expiredAppSessionUsesAvailableWebSessionThroughoutImport() {
        apiResponse = { json("""{"code":401}""", 401) }
        webResponse = { request ->
            when (request.path) {
                "/component/queryRlZcSj" -> json("""{"content":[{"RQ":"2026-09-07"}]}""")
                "/xszykb/queryxszykbzong" -> json(fixture("web-timetable.json"))
                SELECTED_PATH -> json(fixture("selected.json"))
                else -> unexpected("Web", request)
            }
        }
        val token = apiToken().apply { webCookies["SESSION"] = "local-web-session" }
        assertEquals(listOf(2026, 9, 7), dateParts(success { source.getStartDate(token, term) }))
        assertEquals("数据结构", success { source.getSubjectsOfTerm(token, term) }.single().name)
        val courses = success { source.getTimetableOfTerm(term, token) }
        assertEquals(listOf(1, 2, 4), courses.single().weeks)
        assertEquals(1, apiRequests.size)
    }

    @Test
    fun deniedSubjectsDoNotScanParametersOrExpireAnUnrelatedSession() {
        for (code in listOf(200, 403)) {
            apiResponse = { json("""{"code":403}""", code) }
            val token = apiToken()
            assertEquals(DataState.STATE.NOT_AVAILABLE, awaitState { source.getSubjectsOfTerm(token, term) }.state)
            assertTrue(!token.shenzhenApiRejected)
        }
        assertEquals(2, apiRequests.size)
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun automaticImportCannotRetryExpiredWeekWithCredentialsOrMoreWeekRequests() {
        apiResponse = { json("{}", 401) }
        val token = apiToken().apply { username = "test-user"; allowShenzhenApiRelogin = false }
        assertEquals(DataState.STATE.NOT_LOGGED_IN, awaitState { source.getTimetableOfTerm(term, token) }.state)
        assertEquals(1, apiRequests.size)
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun rejectedSubjectRequestDoesNotLoopOverAllCandidateParameters() {
        apiResponse = { json("""{"code":401}""", 401) }
        val state = awaitState { source.getSubjectsOfTerm(apiToken(), term) }
        assertEquals(DataState.STATE.NOT_LOGGED_IN, state.state)
        assertEquals(1, apiRequests.size)
    }

    @Test
    fun weekFallbackSplitsAdjacentPeriodsByTheirOverlappingWeeks() {
        weekFallback { week ->
            when (week) {
                1 -> matrix(listOf(row(1, 2), row(3, 4)))
                2 -> matrix(listOf(row(1, 2)))
                else -> matrix(emptyList())
            }
        }

        val courses = success { source.getTimetableOfTerm(term, apiToken()) }

        assertEquals(
            listOf(
                CourseView("数据结构", "CS1001", "测试教师甲", "B101", 1, 1, 4, listOf(1)),
                CourseView("数据结构", "CS1001", "测试教师甲", "B101", 1, 1, 2, listOf(2)),
            ),
            courses.map(::courseView).sortedBy { it.weeks.first() },
        )
        assertEquals(25, apiRequests.count { it.path == "/app/Kbcx/query" })
        assertEquals(25, apiRequests.size)
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun emptyWeeksAreAllowedButTeacherChangesAndLabProjectsStaySeparate() {
        weekFallback { week ->
            when (week) {
                1 -> matrix(listOf(
                    row(1, 2),
                    row(3, 4).put("JSXM", "测试教师乙"),
                    row(5, 6, "【实验】查找\n[B101]").put("KCMC", "数据结构").put("JSXM", "测试教师乙"),
                    row(7, 8, "数据结构 [排序]\n[B101]").put("JSXM", "测试教师乙"),
                ))
                2 -> matrix(listOf(row(1, 2)))
                else -> """{"code":200,"content":[]}"""
            }
        }
        val courses = success { source.getTimetableOfTerm(term, apiToken()) }
        assertEquals(
            listOf(
                CourseView("数据结构", "CS1001", "测试教师甲", "B101", 1, 1, 2, listOf(1, 2)),
                CourseView("数据结构", "CS1001", "测试教师乙", "B101", 1, 3, 2, listOf(1)),
                CourseView("【实验】查找", "CS1001", "测试教师乙", "B101", 1, 5, 2, listOf(1)),
                CourseView("数据结构 [排序]", "CS1001", "测试教师乙", "B101", 1, 7, 2, listOf(1)),
            ),
            courses.map(::courseView),
        )
    }

    @Test
    fun adjacentLabTeacherAndRoomPreserveRoomChangesAndStructuredRoomWins() {
        weekFallback { week ->
            when (week) {
                1, 2 -> {
                    val room = if (week == 1) "B101" else "B202"
                    matrix(listOf(row(5, 6, "【实验】查找\n[教师甲][$room]").apply { remove("JSXM") }))
                }
                3 -> matrix(listOf(row(5, 6, "【实验】查找\n[教师甲][B202]").put("CDMC", "T2210")))
                else -> matrix(emptyList())
            }
        }
        val courses = success { source.getTimetableOfTerm(term, apiToken()) }
        assertEquals(3, courses.size)
        assertEquals(mapOf(1 to "B101", 2 to "B202", 3 to "T2210"),
            courses.associate { it.weeks.single() to it.classroom })
        assertTrue(courses.all { it.name == "【实验】查找" })
    }

    @Test
    fun labRoomFallbackLeavesAmbiguousAndNonLabRowsAlone() {
        val inputs = listOf(
            "【实验】查找\n[教师甲] [T2210]" to "T2210",
            "【实验】查找\n[教师甲]\n[B101]" to "B101",
            "【实验】查找\n[B101][教师甲]" to "B101",
            "【实验】查找\n[B101][B202]" to "B101",
            "【实验】查找\n[教师甲][CS1001]" to "教师甲",
            "【实验】查找\n[教师甲][第1组A]" to "教师甲",
            "数据结构 [排序]\n[教师甲][B101]" to "教师甲",
        )
        weekFallback { week ->
            val item = inputs.getOrNull(week - 1)
            if (item == null) matrix(emptyList()) else matrix(listOf(row(5, 6, item.first)))
        }
        val courses = success { source.getTimetableOfTerm(term, apiToken()) }
        for ((index, input) in inputs.withIndex()) {
            assertEquals(input.first, input.second, courses.single { (index + 1) in it.weeks }.classroom)
        }
    }

    @Test
    fun anErrorAfterEmptyWeeksStillRejectsTheImport() {
        weekFallback { week ->
            when (week) {
                1 -> matrix(listOf(row(1, 2)))
                25 -> """{"code":500,"content":[]}"""
                else -> """{"code":200,"content":[]}"""
            }
        }
        val state = awaitState { source.getTimetableOfTerm(term, apiToken()) }
        assertEquals(DataState.STATE.FETCH_FAILED, state.state)
        assertEquals(null, state.data)
    }

    @Test
    fun weekFallbackEnrichesTruncatedNamesFromTheMatchingDaySchedule() {
        weekFallback { week ->
            if (week == 1) {
                matrix(listOf(row(1, 2, "数据结...\n[B101]")), listOf("2026-09-09"))
            } else {
                matrix(emptyList())
            }
        }
        val fallback = apiResponse
        apiResponse = { request ->
            if (request.path == "/app/kbrcbyapp/querykbrcbyday") {
                json("""{"content":[{"KCMC":"数据结构","CDMC":"B101","KSJC":1,"JSJC":2,"DJ":1,"XQJ":1}]}""")
            } else {
                fallback(request)
            }
        }

        val courses = success { source.getTimetableOfTerm(term, apiToken()) }

        assertEquals("数据结构", courses.single().name)
        assertEquals("B101", courses.single().classroom)
        val request = apiRequests.single { it.path == "/app/kbrcbyapp/querykbrcbyday" }
        assertEquals("2026-09-07", JSONObject(request.body.readUtf8()).getString("nyr"))
    }

    @Test
    fun ambiguousDailyDetailsCannotReplaceTruncatedNameWithAnUnrelatedLesson() {
        weekFallback { week ->
            if (week == 1) matrix(listOf(row(1, 2, "数据结...\n[B101]")), listOf("2026-09-07"))
            else matrix(emptyList())
        }
        val weekly = apiResponse
        apiResponse = { request ->
            if (request.path == "/app/kbrcbyapp/querykbrcbyday") {
                json("""{"content":[
                    {"KCMC":"操作系统","CDMC":"B101","KSJC":1,"JSJC":2,"XQJ":1},
                    {"KCMC":"数据结构","CDMC":"B101","KSJC":1,"JSJC":2,"XQJ":1}
                ]}""")
            } else weekly(request)
        }
        assertEquals("数据结...", success { source.getTimetableOfTerm(term, apiToken()) }.single().name)
    }

    @Test
    fun emptyApiTimetableKeepsItsExistingFailureState() {
        weekFallback { matrix(emptyList()) }

        val result = awaitState { source.getTimetableOfTerm(term, apiToken()) }

        assertEquals(DataState.STATE.FETCH_FAILED, result.state)
        assertEquals("未获取到课表数据", result.message)
        assertEquals(25, apiRequests.count { it.path == "/app/Kbcx/query" })
    }

    @Test
    fun webTimetableUsesSelectedMetadataAndPreservesWeeksAndPeriods() {
        webResponse = { request ->
            when (request.path) {
                "/xszykb/queryxszykbzong" -> json(fixture("web-timetable.json"))
                SELECTED_PATH -> json(fixture("selected.json"))
                else -> unexpected("Web", request)
            }
        }

        val courses = success { source.getTimetableOfTerm(term, webToken()) }

        assertEquals(
            listOf(CourseView("数据结构", "CS1001", "测试教师甲", "B101", 1, 5, 2, listOf(1, 2, 4))),
            courses.map(::courseView),
        )
        val request = webRequests.first()
        assertEquals("/xszykb/queryxszykbzong", request.path)
        assertEquals(web.url("/xszykb/queryxszykb").toString(), request.getHeader("Referer"))
        assertEquals(mapOf("xn" to "2026-2027", "xq" to "1"), form(request))
        assertSelectedRequest(webRequests.last())
        assertTrue(apiRequests.isEmpty())
    }

    @Test
    fun aPartialWebTimetableNeverReturnsTheValidSubsetAsSuccess() {
        webResponse = { request ->
            when (request.path) {
                "/xszykb/queryxszykbzong" -> json(
                    JSONArray(fixture("web-timetable.json"))
                        .put(row(3, 4).put("SKSJ", "另一门课").put("ZC", ""))
                        .toString(),
                )
                SELECTED_PATH -> json(fixture("selected.json"))
                else -> unexpected("Web", request)
            }
        }
        val state = awaitState { source.getTimetableOfTerm(term, webToken()) }
        assertEquals(DataState.STATE.FETCH_FAILED, state.state)
        assertEquals(null, state.data)
    }

    @Test
    fun emptyWebTimetableKeepsItsExistingSuccessState() {
        webResponse = { request ->
            when (request.path) {
                "/xszykb/queryxszykbzong" -> json("[]")
                SELECTED_PATH -> json("""{"yxkcList":[]}""")
                else -> unexpected("Web", request)
            }
        }

        assertTrue(success { source.getTimetableOfTerm(term, webToken()) }.isEmpty())
    }

    @Test
    fun apiStartDateUsesTheFirstTeachingWeekWhileBothSessionsExist() {
        apiResponse = { json(fixture("first-week.json")) }
        val token = apiToken().apply { webCookies["SESSION"] = "expired-local-web" }

        val date = success { source.getStartDate(token, term) }

        assertEquals(listOf(2026, 9, 7), dateParts(date))
        assertEquals("/app/Kbcx/query", apiRequests.single().path)
        assertEquals("1", JSONObject(apiRequests.single().body.readUtf8()).getString("zc"))
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun webStartDateUsesTheEarliestDateAndPlanningReferer() {
        webResponse = {
            json("""{"content":[{"RQ":"2026-09-08"},{"RQ":"2026-09-07"}]}""")
        }

        val date = success { source.getStartDate(webToken(), term) }

        assertEquals(listOf(2026, 9, 7), dateParts(date))
        val request = webRequests.single()
        assertEquals("/component/queryRlZcSj", request.path)
        assertEquals(mapOf("xn" to "2026-2027", "xq" to "1", "djz" to "1"), form(request))
        assertEquals(web.url("/Xsxk/query/1").toString(), request.getHeader("Referer"))
        assertTrue(apiRequests.isEmpty())
    }

    @Test
    fun planningStartDateUsesWebEvenWhenAnApiSessionIsAvailable() {
        webResponse = { json("""{"content":[{"RQ":"2026-09-07"}]}""") }
        val token = apiToken().apply { webCookies["SESSION"] = "local-web-session" }

        val date = success { source.getShenzhenCoursePlanningStartDate(token, term) }

        assertEquals(listOf(2026, 9, 7), dateParts(date))
        assertEquals("/component/queryRlZcSj", webRequests.single().path)
        assertTrue(apiRequests.isEmpty())
    }

    @Test
    fun apiStructurePreservesUndergraduatePeriodsAndSourcePriority() {
        apiResponse = { json(fixture("first-week.json")) }
        val token = apiToken().apply { webCookies["SESSION"] = "expired-local-web" }

        val schedule = success { source.getScheduleStructure(term, true, token) }

        assertEquals(12, schedule.size)
        assertEquals(CampusDefaultSchedule.undergraduate(EASToken.Campus.SHENZHEN), schedule)
        assertEquals(listOf(listOf(8, 30, 9, 20), listOf(9, 25, 10, 15)), schedule.take(2).map(::period))
        assertEquals("/app/Kbcx/query", apiRequests.single().path)
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun apiStructurePreservesGraduateFallbackWhenTheRequestFails() {
        apiResponse = { json("""{"code":500}""", 500) }
        val token = apiToken().apply { stutype = EASToken.TYPE.GRAD }

        val schedule = success { source.getScheduleStructure(term, null, token) }

        assertEquals(12, schedule.size)
        assertEquals(listOf(8, 0, 8, 50), period(schedule.first()))
        assertEquals(listOf(21, 40, 22, 30), period(schedule.last()))
    }

    @Test
    fun webStructurePreservesPeriodOrderAndDefaultReferer() {
        webResponse = { json(fixture("periods.json")) }

        val schedule = success { source.getScheduleStructure(term, true, webToken()) }

        assertEquals(12, schedule.size)
        assertEquals(CampusDefaultSchedule.undergraduate(EASToken.Campus.SHENZHEN), schedule)
        assertEquals(listOf(listOf(8, 30, 9, 20), listOf(9, 25, 10, 15)), schedule.take(2).map(::period))
        val request = webRequests.single()
        assertEquals("/component/queryKbjg", request.path)
        assertEquals(mapOf("xn" to "2026-2027", "xq" to "1", "pylx" to "1"), form(request))
        assertEquals(web.url("/authentication/main").toString(), request.getHeader("Referer"))
    }

    @Test
    fun webStructureKeepsNonstandardHoursInsteadOfApplyingDefaultPeriods() {
        webResponse = { json(fixture("periods.json").replace("08:30", "08:25")) }

        val schedule = success { source.getScheduleStructure(term, true, webToken()) }

        assertEquals(listOf(listOf(8, 25, 9, 20), listOf(9, 25, 10, 15)), schedule.map(::period))
    }

    @Test
    fun planningStructurePrefersPeriodsIncludedWithSelectedCourses() {
        webResponse = {
            json(
                JSONObject(fixture("selected.json"))
                    .put("kbjclist", JSONObject(fixture("periods.json")).getJSONArray("content"))
                    .toString()
            )
        }

        val schedule = success { source.getShenzhenCoursePlanningScheduleStructure(webToken(), term) }

        assertEquals(2, schedule.size)
        assertEquals(listOf(8, 30, 9, 20), period(schedule.first()))
        assertSelectedRequest(webRequests.single())
    }

    @Test
    fun planningStructureFallsBackToPeriodEndpointWithItsOwnReferer() {
        webResponse = { request ->
            when (request.path) {
                SELECTED_PATH -> json(fixture("selected.json"))
                "/component/queryKbjg" -> json(fixture("periods.json"))
                else -> unexpected("Web", request)
            }
        }

        val schedule = success { source.getShenzhenCoursePlanningScheduleStructure(webToken(), term) }

        assertEquals(2, schedule.size)
        assertSelectedRequest(webRequests.first())
        assertEquals(web.url("/Xsxk/query/1").toString(), webRequests.last().getHeader("Referer"))
    }

    @Test
    fun selectedCourseCatalogPreservesTaskAndSelectionIdentity() {
        webResponse = { json(fixture("selected.json")) }

        val courses = success { source.getShenzhenSelectedCourses(webToken(), term) }

        val course = courses.single()
        assertEquals("CS1001", course.courseCode)
        assertEquals("数据结构", course.courseName)
        assertEquals("测试教师甲", course.teacher)
        assertEquals("2026-2027-1-CS1001-001", course.taskId)
        assertEquals("selection-local-1", course.selectionRequestId)
        assertSelectedRequest(webRequests.single())
    }

    @Test
    fun planningEntriesRequireWebSessionWithoutSendingRequests() {
        val token = apiToken()

        assertEquals(
            DataState.STATE.NOT_LOGGED_IN,
            awaitState { source.getShenzhenCoursePlanningStartDate(token, term) }.state,
        )
        assertEquals(
            DataState.STATE.NOT_LOGGED_IN,
            awaitState { source.getShenzhenCoursePlanningScheduleStructure(token, term) }.state,
        )
        assertEquals(
            DataState.STATE.NOT_LOGGED_IN,
            awaitState { source.getShenzhenSelectedCourses(token, term) }.state,
        )
        assertTrue(apiRequests.isEmpty())
        assertTrue(webRequests.isEmpty())
    }

    private fun weekFallback(week: (Int) -> String) {
        apiResponse = { request ->
            when (request.path) {
                "/app/Kbcx/query" -> json(week(JSONObject(request.body.readUtf8()).getInt("zc")))
                else -> unexpected("API", request)
            }
        }
    }

    private fun matrix(rows: List<JSONObject>, dates: List<String> = emptyList()): String =
        JSONObject().put("code", 200).put(
            "content",
            JSONArray().put(
                JSONObject().put("kcxxList", JSONArray(rows)).put(
                    "rqList",
                    JSONArray(dates.map { JSONObject().put("RQ", it) }),
                )
            ),
        ).toString()

    private fun row(begin: Int, end: Int, name: String = "数据结构\n[B101]") =
        JSONObject().put("XQJ", 1).put("KSJC", begin).put("JSJC", end)
            .put("KCDM", "CS1001").put("KBXX", name).put("JSXM", "测试教师甲")

    private fun assertSelectedRequest(request: RecordedRequest) {
        assertEquals(SELECTED_PATH, request.path)
        assertEquals("POST", request.method)
        assertEquals(web.url("/Xsxk/query/1").toString(), request.getHeader("Referer"))
        assertEquals("01", request.getHeader("RoleCode"))
        assertTrue(request.getHeader("Cookie").orEmpty().contains("SESSION=local-web-session"))
        assertTrue(!request.getHeader("Cookie").orEmpty().contains("api-cookie"))
        val fields = form(request)
        assertEquals("2026-2027", fields["p_xn"])
        assertEquals("1", fields["p_xq"])
        assertEquals(term.getCode(), fields["p_xnxq"])
        assertEquals("1", fields["p_pylx"])
        assertEquals("yixuan", fields["p_xkfsdm"])
        assertEquals("200", fields["pageSize"])
        assertTrue(fields.containsKey("p_kcdm_cxrw_zckc"))
    }

    private fun form(request: RecordedRequest): Map<String, String> =
        request.body.readUtf8().split("&").associate { pair ->
            val parts = pair.split("=", limit = 2)
            URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts.getOrElse(1) { "" }, "UTF-8")
        }

    private fun fixture(name: String): String =
        instrumentation.context.assets.open("shenzhen/timetable/" + name).bufferedReader().use { it.readText() }

    private fun apiToken() = EASToken().apply {
        accessToken = "local-api-token"
        shenzhenApiRole = "01"
        cookies["api-cookie"] = "local-api-cookie"
    }

    private fun webToken() = EASToken().apply {
        webCookies["SESSION"] = "local-web-session"
    }

    private fun json(body: String, status: Int = 200): MockResponse =
        MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json; charset=utf-8")
            .setBody(body)

    private fun unexpected(server: String, request: RecordedRequest): MockResponse {
        unexpectedRequests.add(server + " " + request.path)
        return json("""{"code":500,"message":"unconfigured local response"}""", 500)
    }

    private fun dispatcher(
        requests: MutableList<RecordedRequest>,
        respond: (RecordedRequest) -> MockResponse,
    ): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            requests.add(request)
            return respond(request)
        }
    }

    private fun <T> success(block: () -> LiveData<DataState<T>>): T {
        val result = awaitState(block)
        assertEquals(result.message, DataState.STATE.SUCCESS, result.state)
        return requireNotNull(result.data)
    }

    private fun <T> awaitState(block: () -> LiveData<DataState<T>>): DataState<T> {
        val done = CountDownLatch(1)
        val result = AtomicReference<DataState<T>>()
        val observer = Observer<DataState<T>> { state ->
            if (state.state != DataState.STATE.NOTHING && state.state != DataState.STATE.LOADING) {
                result.set(state)
                done.countDown()
            }
        }
        lateinit var liveData: LiveData<DataState<T>>
        instrumentation.runOnMainSync {
            liveData = block()
            liveData.observeForever(observer)
        }
        return try {
            assertTrue("等待课表结果超时", done.await(20, TimeUnit.SECONDS))
            requireNotNull(result.get())
        } finally {
            instrumentation.runOnMainSync { liveData.removeObserver(observer) }
        }
    }

    private fun period(value: TimePeriodInDay) =
        listOf(value.from.hour, value.from.minute, value.to.hour, value.to.minute)

    private fun dateParts(value: Calendar) =
        listOf(value.get(Calendar.YEAR), value.get(Calendar.MONTH) + 1, value.get(Calendar.DAY_OF_MONTH))

    private fun courseView(value: CourseItem) = CourseView(
        value.name, value.code, value.teacher, value.classroom, value.dow, value.begin, value.last, value.weeks,
    )

    private data class CourseView(
        val name: String?,
        val code: String?,
        val teacher: String?,
        val classroom: String?,
        val weekday: Int,
        val begin: Int,
        val periods: Int,
        val weeks: List<Int>,
    )

    companion object {
        private const val SELECTED_PATH = "/Xsxk/queryYxkc?sf_request_type=ajax"
    }
}
