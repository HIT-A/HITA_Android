package cn.limpu.hita.data.source.web.eas

import cn.limpu.hita.data.model.eas.CourseSelectionCourseStatus
import cn.limpu.hita.data.model.eas.CourseSelectionJob
import cn.limpu.hita.data.model.eas.CourseSelectionJobCourse
import cn.limpu.hita.data.model.eas.CourseSelectionJobStatus
import cn.limpu.hita.data.model.eas.CourseSelectionSubmissionContext
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogSource
import cn.limpu.hita.data.model.eas.ShenzhenSelectionPools
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.repository.CourseSelectionExecutor
import cn.limpu.hita.data.repository.ShenzhenCourseSelectionGateway
import cn.limpu.hita.data.source.web.LoopbackHttpServer
import cn.limpu.hita.data.source.web.LoopbackRequest
import cn.limpu.hita.data.source.web.LoopbackResponse
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 基于真实教务页面抓包协议形状的选课 JVM 测试：
 * - 窗口字段（`dqsj`/`ksrq`/`jsrq`）优先于池功能开关 `sfkt`，未开放（含窗口残缺未确认）只浏览；
 * - `jg != "1"`（限流/业务拒绝）识别为失败并透出用户可读原因，不静默当成 0 门课；
 * - 真实 `EASWebSource` + `CourseSelectionExecutor` 在回环服务上验证未开放零提交、开放提交表单与 `rwh` 已选核对闭环。
 */
class ShenzhenSelectionLiveProtocolTest {

    private fun shanghaiMillis(text: String): Long =
        LocalDateTime.parse(text.replace(' ', 'T'))
            .atOffset(ZoneOffset.ofHours(8))
            .toInstant()
            .toEpochMilli()

    @Test
    fun `server window governs closed state even when sfkt is one and ignores client clock skew`() {
        val body = """
        {
          "jg": "1", "message": "操作成功",
          "xsxkPage": {
            "p_dqxn": "2026-2027", "p_dqxq": "1", "p_dqxnxq": "2026-20271", "p_sfgldjr": "0",
            "xkgzszOne": {
              "sfkt": "1", "zksfkt": "0", "cqxzsfkt": "0",
              "dqsj": "2027-01-01 12:05:50",
              "ksrq": "2027-01-04 13:00:00", "jsrq": "2027-01-06 16:00:00",
              "ktxkkssj": "2027-01-04 13:00:00", "ktxkjssj": "2027-01-06 16:00:00"
            }
          }
        }
        """.trimIndent()
        val avail = ShenzhenCourseCatalogParser.parseSelectionAvailabilityFromBody(body)
        assertNotNull(avail)
        assertEquals(true, avail!!.allowsSelection)
        assertEquals("2027-01-04 13:00:00", avail.startsAt)
        assertEquals("2027-01-06 16:00:00", avail.endsAt)
        assertEquals("2027-01-01 12:05:50", avail.serverTime)
        assertNull("通用成功提示操作成功不能作为开放说明展示", avail.serverExplanation)
        assertEquals(false, avail.isOpenForSelection)
        // 即便本地时间参数处于窗口内，服务器 dqsj 仍在窗口前，结果仍须为未开放。
        val insideWindowLocalClock = shanghaiMillis("2027-01-05 12:00:00")
        assertEquals(false, avail.isOpenAt(insideWindowLocalClock))
    }

    @Test
    fun `window boundary instants are inclusive and inside window checks pool switch`() {
        val base = cn.limpu.hita.data.model.eas.ShenzhenSelectionAvailability(
            allowsSelection = true,
            isGloballyOpen = false,
            startsAt = "2027-01-04 13:00:00",
            endsAt = "2027-01-06 16:00:00",
        )
        assertEquals(true, base.copy(serverTime = "2027-01-04 13:00:00").isOpenForSelection)
        assertEquals(true, base.copy(serverTime = "2027-01-06 16:00:00").isOpenForSelection)
        assertEquals(false, base.copy(serverTime = "2027-01-04 12:59:59").isOpenForSelection)
        assertEquals(false, base.copy(serverTime = "2027-01-06 16:00:01").isOpenForSelection)
        assertEquals(true, base.copy(serverTime = "2027-01-05 09:00:00").isOpenForSelection)
        // 窗口内池开关显式关闭仍视为不可提交。
        assertEquals(false, base.copy(allowsSelection = false, serverTime = "2027-01-05 09:00:00").isOpenForSelection)
    }

    @Test
    fun `incomplete or unparseable window fails closed while absent window falls back to flags`() {
        val flagOnly = cn.limpu.hita.data.model.eas.ShenzhenSelectionAvailability(allowsSelection = true)
        assertEquals(true, flagOnly.isOpenAt(shanghaiMillis("2027-01-01 12:00:00")))
        assertEquals(false, flagOnly.copy(allowsSelection = false).isOpenAt(shanghaiMillis("2027-01-01 12:00:00")))
        assertNull(
            cn.limpu.hita.data.model.eas.ShenzhenSelectionAvailability().isOpenAt(shanghaiMillis("2027-01-01 12:00:00"))
        )
        val partialWindow = flagOnly.copy(startsAt = "2027-01-04 13:00:00", endsAt = null, serverTime = "2027-01-05 12:00:00")
        assertEquals(false, partialWindow.isOpenAt(shanghaiMillis("2027-01-05 12:00:00")))
        val badWindow = flagOnly.copy(startsAt = "bad", endsAt = "2027-01-06 16:00:00", serverTime = "2027-01-05 12:00:00")
        assertEquals(false, badWindow.isOpenAt(shanghaiMillis("2027-01-05 12:00:00")))
    }

    @Test
    fun `rate limit jg minus one surfaces message and never parses as empty success page`() {
        val body = """{"jg":"-1","message":"查询请求频率过高 请稍后重试！"}"""
        assertEquals("查询请求频率过高 请稍后重试！", ShenzhenCourseCatalogParser.failureMessage(body))
        assertNull(
            ShenzhenCourseCatalogParser.parsePage(
                body,
                ShenzhenCourseCatalogSource.AVAILABLE,
                "1",
            )
        )
        assertNull(ShenzhenCourseCatalogParser.failureMessage("""{"jg":"1","kxrwList":{"total":0,"list":[]}}"""))
        val secretEcho = ShenzhenCourseCatalogParser.failureMessage("""{"jg":"-1","message":"Cookie=top-secret"}""")
        assertNotNull(secretEcho)
        assertFalse(secretEcho!!.contains("top-secret"))

        val parseBody = """
        {
          "jg": "1",
          "ksrq": "2026-01-01 00:00:00",
          "kxrwList": {"pageNum":1,"pageSize":20,"total":0,"list":[]},
          "xkgzszList": [
            {"xkfsdm":"bx-b-b","xkfsmc":"必修"},
            {"xkfsdm":"ty-b-b","xkfsmc":"体育"},
            {"xkfsdm":"xzygt-b-b","xkfsmc":"写作与沟通"}
          ],
          "xsxkPage": {"xkgzszOne": {"ksrq": "2027-01-04 13:00:00", "jsrq": "2027-01-06 16:00:00", "sfkt": "0"}}
        }
        """.trimIndent()
        val page = ShenzhenCourseCatalogParser.parsePage(parseBody, ShenzhenCourseCatalogSource.AVAILABLE, "1")!!
        assertEquals("xkgzszOne.ksrq 优先于根级 ktxkkssj", "2027-01-04 13:00:00", page.selectionAvailability?.startsAt)
        assertEquals(listOf("必修", "体育", "写作与沟通"), page.availablePools.map { it.name })
        assertTrue(ShenzhenSelectionPools.all.any { it.code == "ty-b-b" && it.name == "体育" })
        assertTrue(ShenzhenSelectionPools.all.any { it.code == "xzygt-b-b" })
    }

    @Test
    fun `RequestStartPacer assigns non overlapping start slots without sleeping when due`() {
        var clock = 10_000L
        val pacer = RequestStartPacer(minIntervalMillis = 200L, nowMillis = { clock }, sleep = { ms -> clock += ms })
        val observedStarts = mutableListOf<Long>()
        pacer.awaitTurn().also { observedStarts.add(clock) }
        // 模拟两次调用之间只过去了 50ms，起点仍须间隔满 200ms。
        clock += 50L
        pacer.awaitTurn().also { observedStarts.add(clock) }
        pacer.awaitTurn().also { observedStarts.add(clock) }
        assertEquals(listOf(10_000L, 10_200L, 10_400L), observedStarts)
    }

    @Test
    fun `closed live window blocks CourseSelectionExecutor before any addGouwuche request`() = runBlocking {
        val paths = CopyOnWriteArrayList<String>()
        val server = LoopbackHttpServer { req ->
            paths.add(req.path)
            when (req.path) {
                "/Xsxk/queryYxkc" -> LoopbackResponse(
                    body = """{"sfkt":"1","zksfkt":"0","yxkcList":[],"xkgzszList":[{"xkfsdm":"xx-b-b","xkfsmc":"限选"}],"xsxkPage":{"p_dqxn":"2026-2027","p_dqxq":"1","xkgzszOne":{"sfkt":"1","zksfkt":"0"}}}"""
                )
                "/Xsxk/queryKxrw" -> LoopbackResponse(body = kxrwBody(dqsj = "2027-01-01 12:05:50"))
                else -> LoopbackResponse(body = """{"jg":"1","message":"选课成功"}""")
            }
        }
        try {
            val source = EASWebSource(
                webHostOverride = server.baseUrl,
                courseSelectionHostOverride = server.baseUrl,
                courseSelectionTimeoutMillis = 5_000,
            )
            val token = webToken()
            val term = TermItem("2026-2027", "2026-2027", "2", "")
            val batch = source.fetchSelectionBatchContextOnce(token, term, "xx-b-b")
            assertNotNull(batch)
            assertTrue(batch!!.httpOk)
            assertFalse(batch.authRequired)
            assertEquals(false, batch.availability?.isOpenForSelection)
            assertEquals("2026-2027", batch.submissionContext?.currentYearCode)
            assertEquals("1", batch.submissionContext?.currentTermCode)

            var lastCtx: CourseSelectionSubmissionContext? = null
            val gateway = object : ShenzhenCourseSelectionGateway {
                override suspend fun prepareBatch(job: CourseSelectionJob): String? {
                    val b = source.fetchSelectionBatchContextOnce(token, term, job.courses.first().poolCode)
                        ?: return "网络异常"
                    lastCtx = b.submissionContext
                    return when (b.availability?.isOpenForSelection) {
                        true -> null
                        else -> "当前不在选课开放时间内，本次未提交任何课程"
                    }
                }

                override suspend fun submitOnce(job: CourseSelectionJob, course: CourseSelectionJobCourse) =
                    source.submitShenzhenCourseOnceWithContext(token, job, course, lastCtx)

                override suspend fun selectedRequestIds(job: CourseSelectionJob): Set<String> =
                    source.getShenzhenSelectedRequestIdsOnce(token, job)
            }
            val job = buildJob()
            val result = CourseSelectionExecutor(gateway).execute(job)
            assertEquals(CourseSelectionJobStatus.FAILED, result.status)
            assertEquals(CourseSelectionCourseStatus.BUSINESS_FAILURE, result.results.single().status)
            assertEquals(0, paths.count { it == "/Xsxk/addGouwuche" })
            assertTrue(paths.contains("/Xsxk/queryYxkc"))
            assertTrue(paths.contains("/Xsxk/queryKxrw"))
        } finally {
            server.close()
        }
    }

    @Test
    fun `open live window submits once with official form and confirms via rwh despite different selected row id`() = runBlocking {
        val selected = AtomicBoolean(false)
        val addAttempts = AtomicInteger(0)
        val addForms = CopyOnWriteArrayList<Map<String, String>>()
        val server = LoopbackHttpServer { req ->
            when (req.path) {
                "/Xsxk/queryYxkc" -> {
                    val rows = StringBuilder()
                    rows.append("""{"id":"SELECTED-RECORD-DIFFERENT-ID","rwh":"RWH-PREEXISTING","kcdm":"C0","kcmc":"已选旧课"}""")
                    if (selected.get()) {
                        rows.append(""" ,{"id":"SELECTED-NEW-ROW-ID","rwid":"OTHER-UUID","rwh":"RWH-CS301","kcdm":"CS301","kcmc":"编译原理"} """)
                    }
                    LoopbackResponse(
                        body = """{"yxkcList":[$rows],"xkgzszList":[{"xkfsdm":"xx-b-b","xkfsmc":"限选"}],"xsxkPage":{"p_dqxn":"2026-2027","p_dqxq":"1","p_xn":"2026-2027","p_xq":"2"}}"""
                    )
                }
                "/Xsxk/queryKxrw" -> LoopbackResponse(body = kxrwBody(dqsj = "2027-01-05 09:00:00"))
                "/Xsxk/addGouwuche" -> {
                    addAttempts.incrementAndGet()
                    addForms.add(parseForm(req))
                    selected.set(true)
                    LoopbackResponse(body = """{"content":{"jg":"1","message":"选课成功"},"jg":"1","message":"选课成功"}""")
                }
                else -> LoopbackResponse(status = 404, body = """{"jg":"-1","message":"not found"}""")
            }
        }
        try {
            val source = EASWebSource(
                webHostOverride = server.baseUrl,
                courseSelectionHostOverride = server.baseUrl,
                courseSelectionTimeoutMillis = 5_000,
            )
            val token = webToken()
            val term = TermItem("2026-2027", "2026-2027", "2", "")
            var capturedContext: CourseSelectionSubmissionContext? = null
            val gateway = object : ShenzhenCourseSelectionGateway {
                override suspend fun prepareBatch(job: CourseSelectionJob): String? {
                    val batch = source.fetchSelectionBatchContextOnce(token, term, job.courses.first().poolCode)
                        ?: return "网络异常"
                    capturedContext = batch.submissionContext
                    return if (batch.availability?.isOpenForSelection == true) null else "未开放"
                }

                override suspend fun submitOnce(job: CourseSelectionJob, course: CourseSelectionJobCourse) =
                    source.submitShenzhenCourseOnceWithContext(token, job, course, capturedContext)

                override suspend fun selectedRequestIds(job: CourseSelectionJob): Set<String> =
                    source.getShenzhenSelectedRequestIdsOnce(token, job)
            }
            val job = CourseSelectionExecutor(gateway).execute(buildJob())
            assertEquals(CourseSelectionJobStatus.COMPLETED, job.status)
            assertEquals(CourseSelectionCourseStatus.CONFIRMED, job.results.single().status)
            assertEquals(1, addAttempts.get())
            val form = addForms.single()
            assertEquals("REQ-UUID-1", form["p_id"])
            assertEquals("rwtjzyx", form["p_xktjz"])
            assertEquals("xx-b-b", form["p_xkfsdm"])
            assertEquals("0", form["p_sfgldjr"])
            assertEquals("2026-2027", form["p_xn"])
            assertEquals("2", form["p_xq"])
            assertEquals("2026-2027", form["p_dqxn"])
            assertEquals("1", form["p_dqxq"])
            assertEquals("1", form["p_pylx"])
        } finally {
            server.close()
        }
    }

    @Test
    fun `rate limited batch context stops early at init or after queryKxrw with clear error`() = runBlocking {
        // 1) 初始化 queryYxkc 直接限流 -> 不再发 queryKxrw
        val kxrwCallsAtInitLimit = AtomicInteger(0)
        val initLimited = LoopbackHttpServer { req ->
            when (req.path) {
                "/Xsxk/queryYxkc" -> LoopbackResponse(body = """{"jg":"-1","message":"查询请求频率过高 请稍后重试！"}""")
                "/Xsxk/queryKxrw" -> {
                    kxrwCallsAtInitLimit.incrementAndGet()
                    LoopbackResponse(body = kxrwBody(dqsj = "2027-01-05 09:00:00"))
                }
                else -> LoopbackResponse(status = 404, body = "{}")
            }
        }
        try {
            val source = EASWebSource(
                webHostOverride = initLimited.baseUrl,
                courseSelectionHostOverride = initLimited.baseUrl,
                courseSelectionTimeoutMillis = 5_000,
            )
            val batch = source.fetchSelectionBatchContextOnce(
                webToken(), TermItem("2026-2027", "2026-2027", "2", ""), "xx-b-b",
            )
            assertNotNull(batch)
            assertFalse(batch!!.httpOk)
            assertTrue(batch.errorMessage.orEmpty().contains("频率过高"))
            assertEquals(0, kxrwCallsAtInitLimit.get())
        } finally {
            initLimited.close()
        }

        // 2) queryYxkc 成功但 queryKxrw 限流 -> 返回限流原因而非空上下文放行
        val kxrwLimited = LoopbackHttpServer { req ->
            when (req.path) {
                "/Xsxk/queryYxkc" -> LoopbackResponse(body = """{"yxkcList":[],"xsxkPage":{"p_dqxn":"2026-2027","p_dqxq":"1"}}""")
                "/Xsxk/queryKxrw" -> LoopbackResponse(body = """{"jg":"-1","message":"查询请求频率过高 请稍后重试！"}""")
                else -> LoopbackResponse(status = 404, body = "{}")
            }
        }
        try {
            val source = EASWebSource(
                webHostOverride = kxrwLimited.baseUrl,
                courseSelectionHostOverride = kxrwLimited.baseUrl,
                courseSelectionTimeoutMillis = 5_000,
            )
            val batch = source.fetchSelectionBatchContextOnce(
                webToken(), TermItem("2026-2027", "2026-2027", "2", ""), "xx-b-b",
            )
            assertNotNull(batch)
            assertFalse(batch!!.httpOk)
            assertTrue(batch.errorMessage.orEmpty().contains("频率过高"))
        } finally {
            kxrwLimited.close()
        }
    }

    private fun kxrwBody(dqsj: String): String = """
    {
      "jg": "1", "message": "操作成功",
      "yxkcList": [],
      "kxrwList": {
        "pageNum": 1, "pageSize": 1, "total": 1,
        "list": [{
          "id": "REQ-UUID-1", "rwh": "RWH-CS301", "kcdm": "CS301", "kcmc": "编译原理",
          "dgjsmc": "测试教师", "xf": "3", "bksrl": "120", "bksyxrs": "0",
          "pkjgmx": "<p>1-16周,星期一第3-4节 T101</p>"
        }]
      },
      "xsxkPage": {
        "p_xn": "2026-2027", "p_xq": "2", "p_xnxq": "2026-20272",
        "p_dqxn": "2026-2027", "p_dqxq": "1", "p_dqxnxq": "2026-20271",
        "p_xkfsdm": "xx-b-b", "p_sfgldjr": "0",
        "xkgzszOne": {
          "xkfsdm": "xx-b-b", "sfkt": "1", "zksfkt": "0",
          "dqsj": "$dqsj",
          "ksrq": "2027-01-04 13:00:00", "jsrq": "2027-01-06 16:00:00"
        }
      }
    }
    """.trimIndent()

    private fun buildJob() = CourseSelectionJob(
        id = "job-live-1",
        termId = "2026-2027-2",
        termYearCode = "2026-2027",
        termCode = "2",
        scheduledAtMillis = 1_000L,
        createdAtMillis = 900L,
        status = CourseSelectionJobStatus.WAITING,
        courses = listOf(
            CourseSelectionJobCourse(
                requestId = "REQ-UUID-1",
                taskId = "RWH-CS301",
                courseId = "CS301",
                courseCode = "CS301",
                courseName = "编译原理",
                teacher = "测试教师",
                poolCode = "xx-b-b",
            )
        ),
        credentialScopeGeneration = 1L,
    )

    private fun webToken() = EASToken().apply {
        campus = EASToken.Campus.SHENZHEN
        webCookies["JSESSIONID"] = "local-session"
        webCookies["route"] = "local-route"
        sessionGeneration = 1L
    }

    private fun parseForm(req: LoopbackRequest): Map<String, String> {
        if (req.body.isBlank()) return emptyMap()
        return req.body.split('&').mapNotNull { pair ->
            if (!pair.contains('=')) return@mapNotNull null
            val key = URLDecoder.decode(pair.substringBefore('='), StandardCharsets.UTF_8.name())
            val value = URLDecoder.decode(pair.substringAfter('='), StandardCharsets.UTF_8.name())
            key to value
        }.toMap()
    }
}
