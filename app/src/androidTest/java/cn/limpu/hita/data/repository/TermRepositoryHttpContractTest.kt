package cn.limpu.hita.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.model.eas.EASToken
import com.limpu.component.data.DataState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real campus sources and refresh callbacks behind the real repository facade. */
@RunWith(AndroidJUnit4::class)
class TermRepositoryHttpContractTest : TermRepositoryContractHarness() {
    @Test
    fun regularCampusesExposeNothingOnlyOnCacheMissAndThenSaveHttpTerms() {
        listOf(EASToken.Campus.BENBU, EASToken.Campus.WEIHAI).forEach { campus ->
            listOf(false, true).forEach { cacheHit ->
                apiRequests.clear()
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                apiResponse = { request -> when (request.path) {
                    SCORE_TERMS -> {
                        hold(entered, release)
                        html(singleTermPage("pageXnxq"))
                    }
                    TIMETABLE_TERMS -> html(singleTermPage("xnxq"))
                    else -> error("Unexpected term path ${request.path}")
                } }
                val fixture = fixture(accountToken(campus).apply { cookies["HIT"] = "local-term-hit" }, realHttp = true)
                val owner = "${campus.name}:student"
                if (cacheHit) fixture.seed(cachedRow(owner = owner))
                val observed = fixture.query()
                try {
                    fixture.awaitCacheRead()
                    assertTrue(entered.await(20, TimeUnit.SECONDS))
                    flushMain()
                    assertEquals(listOf(if (cacheHit) DataState.STATE.SUCCESS else DataState.STATE.NOTHING),
                        observed.states.map { it.state })
                    assertEquals(cacheHit, observed.states.single().fromCache)
                    release.countDown()
                    val remote = observed.await { it.state == DataState.STATE.SUCCESS && !it.fromCache }
                    fixture.awaitCacheSave()
                    assertEquals(listOf("2025-2026-1"), remote.data?.map { it.id })
                    assertEquals(listOf(SCORE_TERMS, TIMETABLE_TERMS), apiRequests.map { it.path })
                    apiRequests.forEach { assertLegacyGet(it, requireNotNull(it.path)) }
                    assertTrue(webRequests.isEmpty())
                    assertTrue(fixture.scripted.calls.isEmpty())
                    assertEquals(listOf("1"), fixture.rows(owner).map { it.termTermCode })
                    assertEquals(2, observed.states.size)
                } finally {
                    release.countDown()
                    observed.close()
                }
            }
        }
    }

    @Test
    fun shenzhenApiHasNoInitialStateAndUsesTheOrdinaryOwnerCache() {
        listOf(false, true).forEach { cacheHit ->
            apiRequests.clear()
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            apiResponse = { request ->
                assertEquals(API_TERMS, request.path)
                hold(entered, release)
                json("""{"content":[{"XN":"2025-2026","XQ":"2","XNXQMC":"春季","SFDQXQ":"1"}]}""")
            }
            val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN), realHttp = true)
            if (cacheHit) fixture.seed(cachedRow(owner = "SHENZHEN:student"))
            val observed = fixture.query()
            try {
                fixture.awaitCacheRead()
                assertTrue(entered.await(20, TimeUnit.SECONDS))
                flushMain()
                assertEquals(if (cacheHit) listOf(DataState.STATE.SUCCESS) else emptyList<DataState.STATE>(),
                    observed.states.map { it.state })
                if (cacheHit) assertTrue(observed.states.single().fromCache)
                release.countDown()
                val remote = observed.await { it.state == DataState.STATE.SUCCESS && !it.fromCache }
                fixture.awaitCacheSave()
                assertEquals("2025-2026-2", remote.data?.single()?.id)
                assertEquals(listOf(API_TERMS), apiRequests.map { it.path })
                assertEquals("bearer local-api-token", apiRequests.single().getHeader("Authorization"))
                assertEquals("", apiRequests.single().getHeader("RoleCode"))
                assertTrue(webRequests.isEmpty())
                assertEquals("2", fixture.rows("SHENZHEN:student").single().termTermCode)
            } finally {
                release.countDown()
                observed.close()
            }
        }
    }

    @Test
    fun shenzhenApiCookieRotationSurvivesNextQueryWithoutRollingBackOtherSessions() = kotlinx.coroutines.runBlocking {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
            cookies["JSESSIONID"] = "old"
            webCookies["SESSION"] = "web"
        }, realHttp = true)
        val repository = fixture.repository
        val delayed = repository.captureQuerySession()
        val first = repository.captureQuerySession()
        val body = """{"code":200,"content":[{"XN":"2026-2027","XQ":"1","SFDQXQ":"1"}]}"""
        apiResponse = { json(body).addHeader("Set-Cookie", "JSESSIONID=rotated; Path=/") }
        assertEquals(DataState.STATE.SUCCESS, first.service.getAllTermsOnce(first.token).state)
        assertEquals("rotated", fixture.preferences.getEasToken().cookies["JSESSIONID"])
        apiResponse = { json(body).addHeader("Set-Cookie", "JSESSIONID=late; Path=/") }
        delayed.service.getAllTermsOnce(delayed.token)
        val fresh = fixture.newFacade().captureQuerySession()
        assertEquals("rotated", fresh.token.cookies["JSESSIONID"])
        assertEquals("web", fresh.token.webCookies["SESSION"])
        apiResponse = { json(body) }
        fresh.service.getAllTermsOnce(fresh.token)
        assertTrue(apiRequests.last().getHeader("Cookie").orEmpty().contains("JSESSIONID=rotated"))
        assertFalse(apiRequests.last().getHeader("Cookie").orEmpty().contains("SESSION=web"))
    }

    @Test
    fun shenzhenAliasMustPassItsOwnTermProbeBeforeReplacingStoredSession() {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
            webCookies["SESSION"] = "unchanged"
        }, realHttp = true)
        fixture.credentials.save(EASToken.Campus.SHENZHEN, "login-name", "only-for-local-mock")
        var denied = true
        apiResponse = { request ->
            when (request.requestUrl?.encodedPath) {
                "/component/queryApplicationSetting/rsa", "/c_raskey" -> json("{}")
                "/authentication/ldap" -> json("""{"access_token":"new","info":{"yhdm":"student"}}""")
                    .addHeader("Set-Cookie", "JSESSIONID=new; Path=/")
                API_TERMS -> if (denied) json("""{"code":403}""", 403)
                    else json("""{"content":[{"XN":"2026-2027","XQ":"1"}]}""")
                else -> json("{}", 500)
            }
        }
        val failure = awaitState { fixture.repository.login("login-name", "only-for-local-mock") }
        assertEquals(DataState.STATE.FETCH_FAILED, failure.state)
        assertTrue(failure.message.orEmpty().contains("403"))
        assertEquals("local-api-token", fixture.preferences.getEasToken().accessToken)
        assertEquals(1, apiRequests.count { it.path == "/authentication/ldap" })
        assertEquals("bearer new", apiRequests.last().getHeader("Authorization"))
        assertTrue(apiRequests.last().getHeader("Cookie").orEmpty().contains("JSESSIONID=new"))
        assertTrue(webRequests.isEmpty())
        denied = false
        assertTrue(success { fixture.repository.login("login-name", "only-for-local-mock") })
        assertEquals("new", fixture.preferences.getEasToken().accessToken)
        assertEquals("unchanged", fixture.preferences.getEasToken().webCookies["SESSION"])
        assertTrue(success { fixture.repository.loginCheck() })
    }

    @Test
    fun shenzhenConfirmedStudentKeepsLoginWhenOnlyTermsAreForbidden() {
        for (status in listOf(403, 200)) {
            apiRequests.clear()
            val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
                username = "student"
                webCookies["SESSION"] = "separate-web"
            }, realHttp = true)
            apiResponse = { request ->
                when (request.path) {
                    "/authentication/ldap" -> json("""{"access_token":"new","info":{"yhdm":"student","roles":["01"]}}""")
                        .addHeader("Set-Cookie", "JSESSIONID=new; Path=/")
                    API_TERMS -> json(if (status == 403) "{}" else """{"code":403}""", status)
                        .addHeader("Set-Cookie", "JSESSIONID=denied; Path=/")
                    else -> json("{}")
                }
            }
            val result = awaitState { fixture.repository.login("student", "local-only") }
            assertEquals(DataState.STATE.SUCCESS, result.state)
            assertEquals(true, result.data)
            assertTrue(result.message.isNullOrBlank())
            val stored = fixture.preferences.getEasToken()
            assertEquals("new", stored.accessToken)
            assertEquals("01", stored.shenzhenApiRole)
            apiRequests.filter { it.path != API_TERMS }.forEach { assertEquals("", it.getHeader("RoleCode")) }
            assertEquals("01", apiRequests.single { it.path == API_TERMS }.getHeader("RoleCode"))
            assertEquals("new", stored.cookies["JSESSIONID"])
            assertEquals("separate-web", stored.webCookies["SESSION"])
            assertFalse(stored.shenzhenApiRejected)
            assertEquals(1, apiRequests.count { it.path == "/authentication/ldap" })
            assertEquals(1, apiRequests.count { it.path == API_TERMS })
            assertEquals("bearer new", apiRequests.last().getHeader("Authorization"))
            assertTrue(webRequests.isEmpty())
        }
    }

    @Test
    fun loginTermDenialUsesExistingWebTermsWithoutRepeatingProbeOrMixingSessions() = kotlinx.coroutines.runBlocking {
        for (status in listOf(403, 200)) {
            apiRequests.clear()
            webRequests.clear()
            val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
                username = "student"
                webCookies["SESSION"] = "web-only"
            }, realHttp = true)
            apiResponse = { request -> when (request.path) {
                "/authentication/ldap" -> json("""{"access_token":"fresh","info":{"yhdm":"student"}}""")
                    .addHeader("Set-Cookie", "JSESSIONID=api-only; Path=/")
                API_TERMS -> json(if (status == 403) "{}" else """{"code":403}""", status)
                else -> json("{}")
            } }
            webResponse = { request -> when (request.path) {
                WEB_TERMS -> json(WEB_LIST)
                WEB_CURRENT -> json("{}")
                else -> error("Unexpected Web path ${request.path}")
            } }
            val login = awaitState { fixture.repository.login("student", "local-only") }
            assertEquals(true, login.data)
            assertTrue(login.message.isNullOrBlank())
            assertTrue(webRequests.isEmpty())
            val session = fixture.newFacade().captureQuerySession()
            val terms = if (status == 403) session.service.getAllTermsOnce(session.token)
                else awaitState { session.service.getAllTerms(session.token) }
            assertEquals(DataState.STATE.SUCCESS, terms.state)
            assertEquals(listOf(false, true), terms.data?.map { it.isCurrent })
            assertEquals(1, apiRequests.count { it.path == API_TERMS })
            assertEquals(1, apiRequests.count { it.path == "/authentication/ldap" })
            assertEquals(listOf(WEB_TERMS), webRequests.map { it.path })
            webRequests.forEach {
                assertEquals(null, it.getHeader("Authorization"))
                assertTrue(it.getHeader("Cookie").orEmpty().contains("SESSION=web-only"))
                assertFalse(it.getHeader("Cookie").orEmpty().contains("api-only"))
            }
            assertFalse(session.token.shenzhenApiRejected)
            assertEquals("fresh", fixture.preferences.getEasToken().accessToken)
        }
    }

    @Test
    fun loginTermDenialCannotUseAnotherStudentsWebSessionOrPreventAnApiRetry() = kotlinx.coroutines.runBlocking {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
            webCookies["SESSION"] = "do-not-inherit"
        }, realHttp = true)
        apiResponse = { request -> when (request.path) {
            "/authentication/ldap" -> json("""{"access_token":"fresh","info":{"yhdm":"other"}}""")
            API_TERMS -> json("""{"code":403}""")
            else -> json("{}")
        } }
        val login = awaitState { fixture.repository.login("other", "local-only") }
        assertEquals(true, login.data)
        assertTrue(login.message.isNullOrBlank())
        val session = fixture.repository.captureQuerySession()
        assertFalse(session.token.hasShenzhenWebSession())
        val denied = session.service.getAllTermsOnce(session.token)
        assertEquals(DataState.STATE.NOT_AVAILABLE, denied.state)
        assertTrue(denied.message.orEmpty().contains("403"))
        assertTrue(denied.message.orEmpty().contains("深圳网页登录"))
        assertFalse(session.token.shenzhenApiRejected)
        apiResponse = { json("""{"code":200,"content":[{"XN":"2026-2027","XQ":"1"}]}""") }
        assertEquals(1, session.service.getAllTermsOnce(session.token).data?.size)
        assertEquals(1, apiRequests.count { it.path == "/authentication/ldap" })
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun expiredWebAfterLoginTermRefusalDoesNotLogOutAndCanRecoverOnApi() = kotlinx.coroutines.runBlocking {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
            username = "student"
            webCookies["SESSION"] = "stale"
        }, realHttp = true)
        apiResponse = { request -> when (request.path) {
            "/authentication/ldap" -> json("""{"access_token":"fresh","info":{"yhdm":"student"}}""")
            API_TERMS -> json("{}", 403)
            else -> json("{}")
        } }
        webResponse = { json("""{"code":401}""", 401) }
        assertTrue(success { fixture.repository.login("student", "local-only") })
        val session = fixture.repository.captureQuerySession()
        val denied = session.service.getAllTermsOnce(session.token)
        assertEquals(DataState.STATE.NOT_AVAILABLE, denied.state)
        assertTrue(denied.message.orEmpty().contains("网页会话已过期"))
        assertEquals(listOf(WEB_TERMS), webRequests.map { it.path })
        assertEquals(2, apiRequests.count { it.path == API_TERMS })
        assertFalse(session.token.shenzhenApiRejected)
        assertEquals(DataState.STATE.FETCH_FAILED, awaitState { fixture.repository.loginCheck() }.state)
        assertEquals("fresh", fixture.preferences.getEasToken().accessToken)
        apiResponse = { json("""{"code":200,"content":[{"XN":"2026-2027","XQ":"1"}]}""") }
        val restored = session.service.getAllTermsOnce(session.token)
        assertEquals("2026-2027-1", restored.data?.single()?.id)
        assertEquals(1, apiRequests.count { it.path == "/authentication/ldap" })
        val webCount = webRequests.size
        assertEquals(0L, session.token.shenzhenReadHints.termsUntil)
        assertEquals(DataState.STATE.SUCCESS, session.service.getAllTermsOnce(session.token).state)
        assertEquals(webCount, webRequests.size)
    }

    @Test
    fun ldapRefusalNeverStoresTokenOrProbesTerms() {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN), realHttp = true)
        for (status in listOf(403, 200)) {
            apiRequests.clear()
            apiResponse = { request ->
                if (request.path == "/authentication/ldap") {
                    json("""{"code":403,"access_token":"invalid","info":{"yhdm":"student"}}""", status)
                } else json("{}")
            }
            val failure = awaitState { fixture.repository.login("student", "local-only") }
            assertEquals(DataState.STATE.FETCH_FAILED, failure.state)
            assertTrue(failure.message.orEmpty().contains("账号认证被拒（403）"))
            assertEquals("local-api-token", fixture.preferences.getEasToken().accessToken)
            assertEquals(1, apiRequests.count { it.path == "/authentication/ldap" })
            assertTrue(apiRequests.none { it.path == API_TERMS })
            assertTrue(webRequests.isEmpty())
        }
    }

    @Test
    fun loginProbeCannotIgnoreExplicitExpiryMalformedTermsOrUnknownIdentity() {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN), realHttp = true)
        for ((identity, status, body) in listOf(
            Triple("student", 401, "{}"),
            Triple("student", 403, """{"code":401}"""),
            Triple("student", 200, """{"code":403,"message":"token expired"}"""),
            Triple("student", 403, "<form action='/login'><input name='password'></form>"),
            Triple("student", 200, """{"code":200}"""),
            Triple("student", 503, "unavailable"),
            Triple("", 403, "{}"),
            Triple("different", 403, "{}"),
        )) {
            apiRequests.clear()
            apiResponse = { request ->
                when (request.path) {
                    "/authentication/ldap" -> json("""{"access_token":"new","info":{"yhdm":"$identity"}}""")
                    API_TERMS -> json(body, status)
                    else -> json("{}")
                }
            }
            val result = awaitState { fixture.repository.login("student", "local-only") }
            assertEquals(DataState.STATE.FETCH_FAILED, result.state)
            assertEquals("local-api-token", fixture.preferences.getEasToken().accessToken)
            assertEquals(1, apiRequests.count { it.path == "/authentication/ldap" })
            assertTrue(webRequests.isEmpty())
        }
    }

    @Test
    fun queryTermRefusalReusesWebAcrossSnapshotsOnlyUntilBearerChanges() = kotlinx.coroutines.runBlocking {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
            webCookies["SESSION"] = "web"
        }, realHttp = true)
        apiResponse = { json("""{"code":403}""", 403) }
        webResponse = { if (it.path == WEB_TERMS) json(WEB_LIST) else json("{}") }
        suspend fun query() {
            val session = fixture.repository.captureQuerySession()
            assertEquals(DataState.STATE.SUCCESS, session.service.getAllTermsOnce(session.token).state)
        }
        query()
        query()
        assertEquals(1, apiRequests.size)
        assertEquals(2, webRequests.count { it.path == WEB_TERMS })
        val updated = fixture.preferences.getEasToken().apply { accessToken = "new-bearer" }
        fixture.preferences.saveEasToken(updated)
        query()
        assertEquals(2, apiRequests.size)
    }

    @Test
    fun shenzhenTermRefusalClearsPreviouslyLoadedImportSelection() {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN), realHttp = true)
        apiResponse = { json("""{"code":200,"content":[{"XN":"2026-2027","XQ":"1","SFDQXQ":"1"}]}""") }
        val store = androidx.lifecycle.ViewModelStore()
        lateinit var model: cn.limpu.hita.ui.eas.imp.ImportTimetableViewModel
        main { model = fixture.importPage(); store.put("import", model) }
        try {
            val terms = fixture.observeSource(model.termsLiveData)
            main { model.startRefreshTerms() }
            terms.await { it.state == DataState.STATE.SUCCESS }
            main { assertTrue(model.selectedTermLiveData.value != null) }
            apiResponse = { json("""{"code":403}""", 403) }
            main { model.startRefreshTerms() }
            terms.await { it.state == DataState.STATE.NOT_AVAILABLE }
            main {
                assertEquals(null, model.selectedTermLiveData.value)
                assertFalse(model.startImportTimetable())
            }
        } finally { main { store.clear() } }
    }

    @Test
    fun shenzhenCachedTermsDoNotStartImportWhileLiveApiDeniesAccess() {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN), realHttp = true)
        fixture.credentials.save(EASToken.Campus.SHENZHEN, "login-name", "only-for-local-mock")
        fixture.seed(cachedRow(owner = "SHENZHEN:student"))
        apiResponse = { json("""{"code":403}""", 403) }
        val store = androidx.lifecycle.ViewModelStore()
        lateinit var model: cn.limpu.hita.ui.eas.imp.ImportTimetableViewModel
        main { model = fixture.importPage(); store.put("import", model) }
        try {
            val terms = fixture.observeSource(model.termsLiveData)
            main { model.startRefreshTerms() }
            terms.await { it.state == DataState.STATE.NOT_AVAILABLE }
            main {
                assertEquals(null, model.selectedTermLiveData.value)
                assertFalse(model.startImportTimetable())
            }
            assertEquals(listOf(API_TERMS), apiRequests.map { it.path })
            assertEquals(1, fixture.rows("SHENZHEN:student").size)
            assertEquals(DataState.STATE.FETCH_FAILED, awaitState { fixture.repository.loginCheck() }.state)
            assertEquals(listOf(API_TERMS, API_TERMS), apiRequests.map { it.path })
        } finally { main { store.clear() } }
    }

    @Test
    fun shenzhenReloginRotatesAppSessionOnceAndNewRepositoryReusesIt() = kotlinx.coroutines.runBlocking {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
            webCookies["SESSION"] = "web"
            cookies["JSESSIONID"] = "old"
        }, realHttp = true)
        fixture.credentials.save(EASToken.Campus.SHENZHEN, "login-name", "only-for-local-mock")
        apiResponse = { request ->
            when (request.requestUrl?.encodedPath) {
                "/component/queryApplicationSetting/rsa", "/c_raskey" -> json("{}")
                "/authentication/ldap" -> json(
                    """{"access_token":"renewed","refresh_token":"new-refresh","info":{"yhdm":"student","roles":["02"]}}"""
                ).addHeader("Set-Cookie", "JSESSIONID=new; Path=/")
                "/app/commapp/queryxnxqlist" -> if (request.getHeader("authorization") == "bearer renewed") {
                    json("""{"code":200,"content":[{"XN":"2026-2027","XQ":"1","SFDQXQ":"1"}]}""")
                } else json("""{"code":401}""", 401)
                else -> json("{}", 500)
            }
        }
        val session = fixture.repository.captureQuerySession()
        assertEquals(DataState.STATE.SUCCESS, session.service.getAllTermsOnce(session.token).state)
        val fresh = fixture.newFacade().captureQuerySession()
        assertEquals("renewed", fresh.token.accessToken)
        assertEquals("02", fresh.token.shenzhenApiRole)
        assertEquals("new-refresh", fresh.token.refreshToken)
        assertEquals("new", fresh.token.cookies["JSESSIONID"])
        assertEquals("web", fresh.token.webCookies["SESSION"])
        assertEquals(DataState.STATE.SUCCESS, fresh.service.getAllTermsOnce(fresh.token).state)
        assertEquals(1, apiRequests.count { it.path == "/authentication/ldap" })
        val renewed = apiRequests.filter { it.getHeader("Authorization") == "bearer renewed" }
        assertEquals(listOf("02", "02"), renewed.map { it.getHeader("RoleCode") })
        assertTrue(webRequests.isEmpty())
    }

    @Test
    fun shenzhenSlowLoginCheckCannotRollBackRenewedSessions() {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
            cookies["JSESSIONID"] = "old"
            webCookies["SESSION"] = "web"
        }, realHttp = true)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        apiResponse = {
            hold(entered, release)
            json("""{"code":200}""")
        }
        observe { fixture.repository.loginCheck() }.use { check ->
            try {
                assertTrue(entered.await(20, TimeUnit.SECONDS))
                fixture.preferences.saveEasToken(fixture.preferences.getEasToken().apply {
                    accessToken = "new"
                    refreshToken = "new-refresh"
                    cookies["JSESSIONID"] = "new-cookie"
                    webCookies["route"] = "current-route"
                })
            } finally {
                release.countDown()
            }
            assertEquals(true, check.await { it.state == DataState.STATE.SUCCESS }.data)
        }
        val stored = fixture.preferences.getEasToken()
        assertEquals("new", stored.accessToken)
        assertEquals("new-refresh", stored.refreshToken)
        assertEquals("new-cookie", stored.cookies["JSESSIONID"])
        assertEquals("current-route", stored.webCookies["route"])
    }

    @Test
    fun shenzhenWebLoginForSameStudentPreservesApiAliasAndReplacesOldWebJar() {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
            cookies["JSESSIONID"] = "api"
            refreshToken = "refresh"
            webCookies["JSESSIONID"] = "direct"
            webCookies["route"] = "old"
        }, realHttp = true)
        webResponse = { request ->
            assertEquals("/user/me", request.path)
            json("""{"yhdm":"student","xm":"Student","pylx":"1"}""")
        }
        assertTrue(success {
            fixture.repository.loginWithWebSession(
                """{"SESSION":"proxy"}""", "https://jw-hitsz-edu-cn.hitsz.edu.cn",
                null, EASToken.Campus.SHENZHEN,
            )
        })
        val stored = fixture.preferences.getEasToken()
        assertEquals("login-name", stored.username)
        assertEquals("local-api-token", stored.accessToken)
        assertEquals("refresh", stored.refreshToken)
        assertEquals(mapOf("JSESSIONID" to "api"), stored.cookies)
        assertEquals(mapOf("SESSION" to "proxy"), stored.webCookies)
        assertEquals(1, webRequests.size)
        assertTrue(apiRequests.isEmpty())
    }

    @Test
    fun shenzhenWebLoginRejectsNameOnlyAndDoesNotOverwriteAnApiAccount() {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
            webCookies["SESSION"] = "previous"
        }, realHttp = true)
        for (body in listOf(
            """{"xm":"Anonymous","yhdm":null,"username":" "}""",
            """{"code":401,"yhdm":"student"}""",
        )) {
            webResponse = { json(body) }
            val rejected = awaitState {
                fixture.repository.loginWithWebSession(
                    """{"SESSION":"unknown"}""", "https://jw-hitsz-edu-cn.hitsz.edu.cn",
                    null, EASToken.Campus.SHENZHEN,
                )
            }
            assertEquals(DataState.STATE.FETCH_FAILED, rejected.state)
            assertEquals("previous", fixture.preferences.getEasToken().webCookies["SESSION"])
            assertEquals("local-api-token", fixture.preferences.getEasToken().accessToken)
        }
        assertEquals(2, webRequests.size)
        assertTrue(apiRequests.isEmpty())
    }

    @Test
    fun olderWebQueryCannotReplaceANewerSameAccountWebLogin() = kotlinx.coroutines.runBlocking {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
            accessToken = null
            webCookies["SESSION"] = "old"
        }, realHttp = true)
        val stale = fixture.repository.captureQuerySession()
        fixture.preferences.saveEasToken(fixture.preferences.getEasToken().apply { webCookies["SESSION"] = "new" })
        assertTrue(stale.isCurrent())
        webResponse = { request -> when (request.path) {
            WEB_TERMS -> json(WEB_LIST).addHeader("Set-Cookie", "SESSION=late; Path=/")
            WEB_CURRENT -> json("""{"p_xn":"2026-2027","p_xq":"1"}""")
            else -> error("Unexpected web path")
        } }
        assertEquals(DataState.STATE.SUCCESS, stale.service.getAllTermsOnce(stale.token).state)
        assertEquals("late", stale.token.webCookies["SESSION"])
        assertEquals("new", fixture.preferences.getEasToken().webCookies["SESSION"])
        assertTrue(apiRequests.isEmpty())
    }

    @Test
    fun rejectedApiAndWebResponsesDoNotReplaceBusinessCookies() = kotlinx.coroutines.runBlocking {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
            cookies["JSESSIONID"] = "original"
            webCookies["SESSION"] = "web"
        }, realHttp = true)
        apiResponse = { json("""{"code":401}""", 401).addHeader("Set-Cookie", "JSESSIONID=anonymous; Path=/") }
        webResponse = { json("""{"code":401}""", 401).addHeader("Set-Cookie", "SESSION=anonymous; Path=/") }
        val query = fixture.repository.captureQuerySession()
        assertEquals(DataState.STATE.NOT_LOGGED_IN, query.service.getAllTermsOnce(query.token).state)
        assertEquals("original", query.token.cookies["JSESSIONID"])
        assertEquals("web", query.token.webCookies["SESSION"])
        assertEquals("original", fixture.preferences.getEasToken().cookies["JSESSIONID"])
        assertEquals("web", fixture.preferences.getEasToken().webCookies["SESSION"])
    }

    @Test
    fun ordinaryShenzhenWebRouteHasNoInitialStateAndStillUsesOwnerCache() {
        listOf(false, true).forEach { cacheHit ->
            webRequests.clear()
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            webResponse = { request -> when (request.path) {
                WEB_TERMS -> {
                    hold(entered, release)
                    json(WEB_LIST)
                }
                WEB_CURRENT -> json("""{"p_xn":"2026-2027","p_xq":"1"}""")
                else -> error("Unexpected Web term path ${request.path}")
            } }
            val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
                accessToken = null
                webCookies["SESSION"] = "local-web-session"
            }, realHttp = true)
            if (cacheHit) fixture.seed(cachedRow(owner = "SHENZHEN:student"))
            val observed = fixture.query()
            try {
                fixture.awaitCacheRead()
                assertTrue(entered.await(20, TimeUnit.SECONDS))
                flushMain()
                assertEquals(if (cacheHit) listOf(DataState.STATE.SUCCESS) else emptyList<DataState.STATE>(),
                    observed.states.map { it.state })
                if (cacheHit) assertTrue(observed.states.single().fromCache)
                release.countDown()
                val remote = observed.await { it.state == DataState.STATE.SUCCESS && !it.fromCache }
                fixture.awaitCacheSave()
                assertEquals(listOf("2026-2027-1", "2025-2026-3"), remote.data?.map { it.id })
                assertEquals(listOf(WEB_TERMS, WEB_CURRENT), webRequests.map { it.path })
                assertTrue(apiRequests.isEmpty())
                assertEquals(listOf("1", "3"), fixture.rows("SHENZHEN:student").map { it.termTermCode })
            } finally {
                release.countDown()
                observed.close()
            }
        }
    }

    @Test
    fun webOnlyFacadeIgnoresBearerAndOrdinaryCacheAndPersistsItsRealCookieCallbacks() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        webResponse = { request -> when (request.path) {
            WEB_TERMS -> {
                hold(entered, release)
                json(WEB_LIST).addHeader("Set-Cookie", "term-first=renewed-first; Path=/")
            }
            WEB_CURRENT -> json("""{"p_xn":"2026-2027","p_xq":"1"}""")
                .addHeader("Set-Cookie", "term-last=renewed-last; Path=/")
            else -> error("Unexpected Web term path ${request.path}")
        } }
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN).apply {
            cookies["api-cookie"] = "untouched-api"
            webCookies["SESSION"] = "local-web-session"
        }, realHttp = true)
        fixture.seed(cachedRow(owner = "SHENZHEN:student"))
        fixture.clearSql()
        val observed = fixture.queryWeb()
        try {
            assertTrue(entered.await(20, TimeUnit.SECONDS))
            flushMain()
            assertTrue(observed.states.isEmpty())
            release.countDown()
            val result = observed.await { it.state == DataState.STATE.SUCCESS }
            assertFalse(result.fromCache)
            assertEquals(listOf(true, false), result.data?.map { it.isCurrent })
            assertEquals(listOf(WEB_TERMS, WEB_CURRENT), webRequests.map { it.path })
            webRequests.forEach { assertWebPost(it, requireNotNull(it.path), "/Xsxk/query/1") }
            assertTrue(webRequests.last().getHeader("Cookie").orEmpty().contains("term-first=renewed-first"))
            assertTrue(apiRequests.isEmpty())
            assertTrue("Unexpected SQL for Web-only terms: ${fixture.sql}", fixture.sql.isEmpty())
            val stored = fixture.preferences.getEasToken()
            assertEquals("renewed-first", stored.webCookies["term-first"])
            assertEquals("renewed-last", stored.webCookies["term-last"])
            assertEquals("local-web-session", stored.webCookies["SESSION"])
            assertEquals("untouched-api", stored.cookies["api-cookie"])
            assertEquals("local-api-token", stored.accessToken)
            assertEquals(211L, stored.sessionGeneration)
            assertEquals("cached", fixture.rows("SHENZHEN:student").single().termName)
        } finally {
            release.countDown()
            observed.close()
        }
    }

    @Test
    fun webOnlyFacadeWithoutWebSessionRetainsItsSpecialLoginMessageAndDoesNoIo() {
        val fixture = fixture(accountToken(EASToken.Campus.SHENZHEN), realHttp = true)
        fixture.seed(cachedRow(owner = "SHENZHEN:student"))
        fixture.clearSql()
        val observed = fixture.queryWeb()
        val result = observed.await { true }
        assertEquals(DataState.STATE.NOT_LOGGED_IN, result.state)
        assertEquals("请先连接深圳 Web 教务", result.message)
        assertFalse(result.fromCache)
        assertTrue(apiRequests.isEmpty())
        assertTrue(webRequests.isEmpty())
        assertTrue("Unexpected SQL without Web session: ${fixture.sql}", fixture.sql.isEmpty())
        assertEquals("cached", fixture.rows("SHENZHEN:student").single().termName)
    }

    @Test
    fun regularSourceCookieCallbacksReachRepositoryPreferencesAndTheSecondRequest() {
        listOf(EASToken.Campus.BENBU, EASToken.Campus.WEIHAI).forEach { campus ->
            apiRequests.clear()
            apiResponse = { request -> when (request.path) {
                SCORE_TERMS -> html(singleTermPage("pageXnxq"))
                    .addHeader("Set-Cookie", "JSESSIONID=renewed-term; Path=/")
                TIMETABLE_TERMS -> html(singleTermPage("xnxq"))
                    .addHeader("Set-Cookie", "term-extra=second-page; Path=/")
                else -> error("Unexpected term path ${request.path}")
            } }
            val fixture = fixture(accountToken(campus), realHttp = true)
            val observed = fixture.query(useCache = false)
            observed.await { it.state == DataState.STATE.SUCCESS }
            assertEquals(listOf(SCORE_TERMS, TIMETABLE_TERMS), apiRequests.map { it.path })
            assertTrue(apiRequests.last().getHeader("Cookie").orEmpty().contains("JSESSIONID=renewed-term"))
            val stored = fixture.preferences.getEasToken()
            assertEquals("renewed-term", stored.cookies["JSESSIONID"])
            assertEquals("second-page", stored.cookies["term-extra"])
            assertEquals(211L, stored.sessionGeneration)
            assertEquals(campus, stored.campus)
            assertEquals("student", stored.stuId)
            assertEquals("login-name", stored.username)
            assertTrue(fixture.sql.isEmpty())
            assertTrue(webRequests.isEmpty())
            observed.close()
        }
    }
}
