package cn.limpu.hita.data.source.web.eas

import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.source.preference.EasCredential
import com.limpu.component.data.DataState
import java.util.Calendar
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShenzhenExamQueryContractTest : ExamQueryContractHarness() {
    @Test
    fun apiEagerRequestKeepsBearerPriorityAndRotatesOnlyApiCookies() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val token = apiToken().apply { webCookies["SESSION"] = "local-web-session" }
        apiResponse = {
            hold(entered, release)
            json("""{"code":200,"content":{"total":200,"pageSize":20,"list":[
                {"KCMC":"课程乙","KSRQ":"原日期","KSJTSJ":"原时间","KSSJDMC":"原类型","JXLMC":"楼乙","JXCDMC":"101","XNXQMC":"远端学期","XIAOQUBMC":"远端校区"},
                7,{},
                {"KCMC":"课程乙","KSRQ":"重复日期","KSJTSJ":"重复时间"}
            ]}}""").addHeader("Set-Cookie", "api-cookie=replaced; Path=/")
        }

        val state = eagerExamResult(entered, release) { source.getExamItems(token, term) }

        assertExams(state,
            expectedExam("课程乙", "原日期", "原时间", "原类型", "楼乙 101", "远端学期", term.id, "远端校区"),
            expectedExam("", "", "", "", " ", "", term.id, ""),
            expectedExam("课程乙", "重复日期", "重复时间", "", " ", "", term.id, ""),
        )
        val request = apiRequests.single()
        assertEquals("POST", request.method)
        assertEquals(API_EXAM_PATH, request.path)
        assertEquals("bearer local-api-token", request.getHeader("authorization"))
        assertEquals("02", request.getHeader("rolecode"))
        assertEquals("cn", request.getHeader("_lang"))
        assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("application/json"))
        val body = jsonBody(request)
        assertEquals(setOf("type", "xn", "xq", "kssjddm", "kcdmorkcmc", "pageNum", "pageSize"), body.keys().asSequence().toSet())
        assertEquals("json", body.getString("type"))
        assertEquals(term.yearCode, body.getString("xn"))
        assertEquals(term.termCode, body.getString("xq"))
        assertEquals("", body.getString("kssjddm"))
        assertEquals("", body.getString("kcdmorkcmc"))
        assertEquals(1, body.getInt("pageNum"))
        assertEquals(20, body.getInt("pageSize"))
        assertEquals("replaced", token.cookies["api-cookie"])
        assertEquals("local-web-session", token.webCookies["SESSION"])
        assertFalse(request.getHeader("Cookie").orEmpty().contains("local-web-session"))
        assertEquals(0, refreshCount.get())
        assertEquals(0, credentialLookups.get())
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun expiredExamSessionRenewsOnceAndKeepsTheSameQuery() {
        val token = apiToken().apply { username = "sample"; stuId = "sample" }
        val changes = mutableListOf<String?>()
        val local = EASWebSource(
            onTokenRefreshed = { error("unexpected Web renewal") },
            credentialProvider = { campus, _ -> EasCredential(campus, "sample", "local-test-only") },
            apiHostOverride = api.url("/").toString(),
            webHostOverride = web.url("/").toString(),
            examApiHostOverride = api.url("/").toString(),
            onApiSessionChanged = { updated, _, _ -> changes.add(updated.accessToken) },
        )
        apiResponse = { request ->
            when (request.path) {
                "/component/queryApplicationSetting/rsa", "/c_raskey" -> json("{}")
                "/authentication/ldap" -> json("""{"access_token":"renewed","info":{"yhdm":"sample"}}""")
                API_EXAM_PATH -> if (request.getHeader("authorization") == "bearer renewed") {
                    json("""{"code":200,"content":{"list":[{"KCMC":"课程甲"}]}}""")
                } else json("{}", 401)
                else -> error("Unexpected path")
            }
        }
        val state = awaitState { local.getExamItems(token, term) }
        assertEquals(listOf("课程甲"), state.data?.map { it.courseName })
        val queries = apiRequests.filter { it.path == API_EXAM_PATH }
        assertEquals(2, queries.size)
        assertEquals(jsonBody(queries.first()).toString(), jsonBody(queries.last()).toString())
        assertEquals(1, apiRequests.count { it.path == "/authentication/ldap" })
        assertEquals(listOf("renewed"), changes)
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun missingStudentTypeDoesNotForceGraduateTimetable() {
        for ((profile, expected) in listOf(
            """{"info":{"yhdm":"sample"}}""" to EASToken.TYPE.UNDERGRAD,
            """{"info":{"yhdm":"sample","PYLX":"2"}}""" to EASToken.TYPE.GRAD,
            """{"data":{"pylx":"1"},"info":{"pylx":"2"}}""" to EASToken.TYPE.UNDERGRAD,
        )) {
            apiResponse = { request ->
                if (request.path.orEmpty().endsWith("/authentication/ldap")) {
                    json(org.json.JSONObject(profile).put("access_token", "local").toString())
                } else if (request.path.orEmpty().endsWith("/app/commapp/queryxnxqlist")) {
                    json("""{"code":200,"content":[]}""")
                } else json("{}")
            }
            assertEquals(expected, awaitState { source.login("sample", "local-test-only", null) }.data?.stutype)
        }
    }

    @Test
    fun apiNullTermUsesCalendarYearAndSemesterTwoWithoutTermLookup() {
        val yearBefore = Calendar.getInstance().get(Calendar.YEAR)
        apiResponse = { json("""{"code":200,"content":{"list":[{"KCMC":"甲"}]}}""") }

        val state = awaitState { source.getExamItems(apiToken(), null) }

        val yearAfter = Calendar.getInstance().get(Calendar.YEAR)
        val request = apiRequests.single()
        val body = jsonBody(request)
        assertTrue(body.getString("xn") in setOf("$yearBefore-${yearBefore + 1}", "$yearAfter-${yearAfter + 1}"))
        assertEquals("2", body.getString("xq"))
        assertExams(state, expectedExam("甲", "", "", "", " ", "", body.getString("xn") + "-2", ""))
        assertEquals(API_EXAM_PATH, request.path)
    }

    @Test
    fun apiMissingContentAndEmptyListRemainSuccessfulEmpty() {
        listOf("""{"code":200}""", """{"code":200,"content":{"list":[]}}""").forEach { body ->
            apiResponse = { json(body) }
            assertExams(awaitState { source.getExamItems(apiToken(), term) })
        }
        assertEquals(2, apiRequests.size)
    }

    @Test
    fun refusalIsNotAnExpiredAccountAndBackgroundDoesNotTryCredentials() {
        val token = apiToken().apply { username = "sample" }
        for (status in listOf(403, 200)) {
            apiResponse = { json("""{"code":403}""", status) }
            val state = awaitState { source.getExamItems(token, term) }
            assertEquals(DataState.STATE.FETCH_FAILED, state.state)
            assertEquals(ShenzhenImportApi.DENIED, state.message)
            assertFalse(token.shenzhenApiRejected)
        }
        token.allowShenzhenApiRelogin = false
        apiResponse = { json("{}", 401) }
        assertEquals(DataState.STATE.NOT_LOGGED_IN, awaitState { source.getExamItems(token, term) }.state)
        assertEquals(0, credentialLookups.get())
        assertEquals(3, apiRequests.size)
        assertEquals("local-api-token", token.accessToken)
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun failedRenewalCannotReplaceExistingBearerOrCookies() {
        val token = apiToken().apply { username = "sample"; stuId = "sample" }
        val local = EASWebSource(
            onTokenRefreshed = { error("unexpected Web renewal") },
            credentialProvider = { campus, _ -> EasCredential(campus, "sample", "local-test-only") },
            apiHostOverride = api.url("/").toString(),
            webHostOverride = web.url("/").toString(),
            examApiHostOverride = api.url("/").toString(),
            onApiSessionChanged = { _, _, _ -> refreshCount.incrementAndGet() },
        )
        apiResponse = { request ->
            when (request.path) {
                "/component/queryApplicationSetting/rsa", "/c_raskey" -> json("{}")
                "/authentication/ldap" -> json("""{"access_token":"rejected","info":{"yhdm":"sample"}}""")
                API_EXAM_PATH -> if (request.getHeader("authorization") == "bearer rejected") {
                    json("{}", 403).addHeader("Set-Cookie", "api-cookie=denied")
                } else json("{}", 401)
                else -> error("Unexpected path")
            }
        }
        assertEquals(DataState.STATE.FETCH_FAILED, awaitState { local.getExamItems(token, term) }.state)
        assertEquals(1, apiRequests.count { it.path == "/authentication/ldap" })
        assertEquals(2, apiRequests.count { it.path == API_EXAM_PATH })
        assertEquals("local-api-token", token.accessToken)
        assertEquals("local-api-cookie", token.cookies["api-cookie"])
        assertEquals(0, refreshCount.get())
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun apiExpiredResponsesWithoutWebSessionReturnNotLoggedIn() {
        val replies = listOf(
            { json("{}", 401) },
            { json("""{"code":401,"message":"unauthorized"}""") },
            { html("<html><title>登录</title><form action='/login'><input type='password' name='password'></form></html>") },
        )
        replies.forEach { reply ->
            apiResponse = { reply() }
            val state = awaitState { source.getExamItems(apiToken(), term) }
            assertEquals(DataState.STATE.NOT_LOGGED_IN, state.state)
            assertEquals("深圳教务会话已失效", state.message)
            assertNull(state.data)
        }
        assertEquals(3, apiRequests.size)
        assertEquals(0, refreshCount.get())
        assertEquals(0, credentialLookups.get())
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun expiredApiTokenReusesTheExistingWebSession() {
        val token = apiToken().apply { webCookies["SESSION"] = "local-web-session" }
        apiResponse = { json("{}", 401) }
        webResponse = { json("""{"list":[{"kcmc":"课程甲","ksrq":"2026-11-03","ksjtsj":"09:00-11:00"}]}""") }

        val state = awaitState { source.getExamItems(token, term) }

        assertEquals(DataState.STATE.SUCCESS, state.state)
        assertEquals(listOf("课程甲"), state.data.orEmpty().map { it.courseName })
        assertEquals(1, apiRequests.size)
        assertEquals(1, webRequests.size)
        assertEquals(null, webRequests.single().getHeader("authorization"))
        assertEquals(0, credentialLookups.get())
    }

    @Test
    fun apiBusinessAndHttpFailuresKeepTheirMessages() {
        apiResponse = { json("""{"code":500,"msg":"考试服务暂不可用"}""") }
        val business = awaitState { source.getExamItems(apiToken(), term) }
        assertEquals(DataState.STATE.FETCH_FAILED, business.state)
        assertEquals("考试服务暂不可用", business.message)

        apiResponse = { json("""{"code":500}""") }
        assertEquals("查询失败", awaitState { source.getExamItems(apiToken(), term) }.message)

        apiResponse = { json("{}", 503) }
        val http = awaitState { source.getExamItems(apiToken(), term) }
        assertEquals(DataState.STATE.FETCH_FAILED, http.state)
        assertEquals("网络请求失败 HTTP 503", http.message)
        assertEquals(3, apiRequests.size)
    }

    @Test
    fun apiMalformedJsonAndTransportFailureReturnFailureWithAnExceptionMessage() {
        val replies = listOf(
            { json("{\"invalid\":") },
            { json("invalid-gzip").setHeader("Content-Encoding", "gzip") },
        )
        replies.forEach { reply ->
            apiResponse = { reply() }
            val state = awaitState { source.getExamItems(apiToken(), term) }
            assertEquals(DataState.STATE.FETCH_FAILED, state.state)
            assertTrue(!state.message.isNullOrBlank())
            assertNull(state.data)
        }
        assertEquals(2, apiRequests.size)
    }

    @Test
    fun apiCookieOnlySessionOmitsBearerAndDoesNotSwitchToWeb() {
        val token = apiToken().apply { accessToken = null }
        apiResponse = { json("""{"code":200}""") }

        assertExams(awaitState { source.getExamItems(token, term) })

        val request = apiRequests.single()
        assertNull(request.getHeader("authorization"))
        assertNull(request.getHeader("rolecode"))
        assertTrue(request.getHeader("Cookie").orEmpty().contains("api-cookie=local-api-cookie"))
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun webEagerRequestKeepsFormCookiesCallbackAndItsOwnFilteringRules() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val token = webToken().apply { cookies["api-cookie"] = "local-api-cookie" }
        webResponse = {
            hold(entered, release)
            json("""{"list":[
                {"kcmc":"课程甲","ksrq":"2026-11-02T16:00:00.000+00:00","ksjtsj":"09:00-11:00","jxlmc":"一号楼","cdmc":"一号楼","zwh":"12"},
                {"KCMC":"缺时间","KSRQ":"2026-11-03"},
                {"KCMC":"无效日期","KSRQ":"invalid","KSJTSJ":"09:00-11:00"},
                7,
                {"KCMC":"课程乙","KSRQ":"2026-11-03","KSJTSJ":"13:00-15:00","KSSJDMC":"期中","JXLMC":"楼乙","JXCDMC":"201"}
            ]}""").addHeader("Set-Cookie", "exam-web=updated; Path=/")
        }

        val state = eagerExamResult(entered, release) { source.getExamItems(token, term) }

        assertExams(state,
            expectedExam(type = "考试", location = "一号楼 座位 12", campus = "深圳校区"),
            expectedExam(name = "课程乙", time = "13:00-15:00", type = "期中", location = "楼乙 201", campus = "深圳校区"),
        )
        val request = webRequests.single()
        assertEquals(WEB_EXAM_PATH, request.path)
        assertEquals("POST", request.method)
        assertEquals(mapOf("pxn" to term.yearCode, "pxq" to term.termCode, "pageNum" to "1", "pageSize" to "500"), form(request))
        assertEquals(web.url("/kscxtj/queryXsksByxh").toString(), request.getHeader("Referer"))
        assertEquals(web.url("/").toString().trimEnd('/'), request.getHeader("Origin"))
        assertEquals("01", request.getHeader("RoleCode"))
        assertEquals("XMLHttpRequest", request.getHeader("X-Requested-With"))
        assertTrue(request.getHeader("Cookie").orEmpty().contains("SESSION=local-web-session"))
        assertFalse(request.getHeader("Cookie").orEmpty().contains("api-cookie"))
        assertEquals("updated", token.webCookies["exam-web"])
        assertFalse(token.cookies.containsKey("exam-web"))
        assertSame(token, refreshedToken.get())
        assertEquals(1, refreshCount.get())
        assertTrue(apiRequests.isEmpty())
    }

    @Test
    fun webNullTermFailsWithoutAnyRequest() {
        val state = awaitState { source.getExamItems(webToken(), null) }

        assertEquals(DataState.STATE.FETCH_FAILED, state.state)
        assertEquals("请选择学期后再查询考试安排", state.message)
        assertNull(state.data)
        assertTrue(apiRequests.isEmpty())
        assertTrue(webRequests.isEmpty())
        assertEquals(0, refreshCount.get())
    }

    @Test
    fun webEmptyArrayIsSuccessfulAndExpiredSessionIsNotLoggedIn() {
        webResponse = { json("[]") }
        assertExams(awaitState { source.getExamItems(webToken(), term) })

        webResponse = { json("{}", 401) }
        val state = awaitState { source.getExamItems(webToken(), term) }
        assertEquals(DataState.STATE.NOT_LOGGED_IN, state.state)
        assertEquals("深圳 Web 会话已失效", state.message)
        assertEquals(2, refreshCount.get())
        assertEquals(2, webRequests.size)
        assertTrue(apiRequests.isEmpty())
    }

    @Test
    fun webHttpAndMalformedBodyKeepSpecificParseFailureMessage() {
        val replies = listOf({ json("[]", 503) }, { json("{\"invalid\":") })
        replies.forEach { reply ->
            webResponse = { reply() }
            val state = awaitState { source.getExamItems(webToken(), term) }
            assertEquals(DataState.STATE.FETCH_FAILED, state.state)
            assertEquals("考试数据解析失败", state.message)
            assertNull(state.data)
        }
    }

    @Test
    fun webTransportAndCallbackCancellationRemainTerminalFailures() {
        webResponse = { json("invalid-gzip").setHeader("Content-Encoding", "gzip") }
        val transport = awaitState { source.getExamItems(webToken(), term) }
        assertEquals(DataState.STATE.FETCH_FAILED, transport.state)
        assertTrue(!transport.message.isNullOrBlank())
        assertEquals(0, refreshCount.get())

        val callbackFailure = CancellationException("legacy exam callback cancelled")
        val callbackSource = EASWebSource(
            onTokenRefreshed = { throw callbackFailure },
            webHostOverride = web.url("/").toString(),
            examApiHostOverride = api.url("/").toString(),
        )
        webResponse = { json("[]") }
        val callback = awaitState { callbackSource.getExamItems(webToken(), term) }
        assertEquals(DataState.STATE.FETCH_FAILED, callback.state)
        assertEquals(callbackFailure.message, callback.message)
        assertNull(callback.data)
        assertEquals(2, webRequests.size)
    }
}
