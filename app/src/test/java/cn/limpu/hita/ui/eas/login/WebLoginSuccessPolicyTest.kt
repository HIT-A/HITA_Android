package cn.limpu.hita.ui.eas.login

import android.webkit.WebViewClient
import cn.limpu.hita.data.source.web.eas.WeihaiEasEntryPolicy
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebLoginSuccessPolicyTest {
    @Test fun shenzhenPortalHistoryMustWaitForAnExplicitConnectedRoute() {
        val index = "https://trust.hitsz.edu.cn/portal/index"
        for (route in listOf("", "#/", "#/login", "#/verify", "#/otp")) {
            assertFalse(WebLoginSuccessPolicy.isShenzhenTrustPortalConnected(index + route, allowIndex = false))
        }
        assertTrue(WebLoginSuccessPolicy.isShenzhenTrustPortalConnected(index))
        assertTrue(WebLoginSuccessPolicy.isShenzhenTrustPortalConnected("$index#/service", allowIndex = false))
    }

    @Test fun shenzhenHashChangesOnlyProbeTheAuthenticatedOrigin() {
        val direct = "https://jw.hitsz.edu.cn"
        val proxy = "https://jw-hitsz-edu-cn.hitsz.edu.cn"
        val probes = WebLoginSuccessPolicy.shenzhenCookieProbeUrls(proxy, direct)
        for (base in listOf(proxy, direct)) {
            val entry = "$base/authentication/main"
            for (route in listOf("login", "verify", "mfa", "otp", "captcha")) {
                val url = "$entry#/$route"
                assertFalse(WebLoginSuccessPolicy.isShenzhenLanding(url))
                assertTrue(WebLoginSuccessPolicy.shenzhenLandingProbes(url, probes).isEmpty())
                assertFalse(ShenzhenWebAutoLogin.isProxyRoot("$base/#/$route", proxy))
            }
            val home = "$entry#/home"
            assertTrue(WebLoginSuccessPolicy.isShenzhenLanding(home))
            assertFalse(WebLoginSuccessPolicy.isShenzhenAuthenticatedPage(home, emptyMap()))
            assertTrue(WebLoginSuccessPolicy.isShenzhenAuthenticatedPage(home, mapOf("SESSION" to "ready")))
            assertEquals(listOf("$base/student_index", entry, "$base/user/me", "$base/"),
                WebLoginSuccessPolicy.shenzhenLandingProbes("$base/student_index#/home", probes))
            for (path in listOf("/session/invalid", "/authentication/require")) {
                assertEquals("$base/cas", ShenzhenWebAutoLogin.reauthenticationUrl(base + path, direct, proxy))
                assertEquals(null, ShenzhenWebAutoLogin.reauthenticationUrl("$base$path#/otp", direct, proxy))
            }
        }
        for (url in listOf("https://trust.hitsz.edu.cn/portal/index#/login",
            "https://jw.hitsz.edu.cn:8080/cas", "http://jw.hitsz.edu.cn/cas", "https://other.example/cas")) {
            assertTrue(WebLoginSuccessPolicy.shenzhenLandingProbes(url, probes).isEmpty())
        }
    }

    @Test fun `only a transport failure on the initial direct GET retries the official portal`() {
        val entry = "https://jw.hitsz.edu.cn/authentication/main"
        fun retry(code: Int, url: String = entry, method: String = "GET", mainFrame: Boolean = true) =
            WebLoginSuccessPolicy.canRetryShenzhenEntryViaPortal(mainFrame, method, url, entry, code)

        assertTrue(retry(WebViewClient.ERROR_CONNECT))
        assertTrue(retry(WebViewClient.ERROR_HOST_LOOKUP))
        assertTrue(retry(WebViewClient.ERROR_TIMEOUT))
        assertFalse(retry(WebViewClient.ERROR_FAILED_SSL_HANDSHAKE))
        assertFalse(retry(WebViewClient.ERROR_AUTHENTICATION))
        assertFalse(retry(WebViewClient.ERROR_CONNECT, method = "POST"))
        assertFalse(retry(WebViewClient.ERROR_CONNECT, mainFrame = false))
        assertFalse(retry(WebViewClient.ERROR_CONNECT, url = "$entry?ticket=test"))
        assertFalse(retry(WebViewClient.ERROR_CONNECT, url = "https://jw-hitsz-edu-cn.hitsz.edu.cn/authentication/main"))
    }

    private val weihaiTeachingBase =
        "https://webvpn.hitwh.edu.cn/http/77726476706e69737468656265737421fae0558f693861446900c7a99c406d3667"

    @Test
    fun `Weihai mobile portal advances to teaching login`() {
        assertTrue(
            WebLoginSuccessPolicy.shouldOpenWeihaiTeachingEntry(
                "https://webvpn.hitwh.edu.cn/m/portal/?locale=zh",
                weihaiTeachingBase
            )
        )
    }

    @Test
    fun `Weihai teaching root advances but login and foreign hosts do not`() {
        assertTrue(WebLoginSuccessPolicy.shouldOpenWeihaiTeachingEntry(weihaiTeachingBase + "/", weihaiTeachingBase))
        assertFalse(WebLoginSuccessPolicy.shouldOpenWeihaiTeachingEntry(weihaiTeachingBase + "/loginCAS", weihaiTeachingBase))
        assertFalse(
            WebLoginSuccessPolicy.shouldOpenWeihaiTeachingEntry(
                "https://other.example/m/portal",
                weihaiTeachingBase
            )
        )
    }

    @Test
    fun `Weihai undergraduate portal advances to jwts without mistaking jwts for the portal`() {
        val gateway = "https://webvpn.hitwh.edu.cn/"
        val entry = WeihaiEasEntryPolicy.Entry.VPN
        val portal = WeihaiEasEntryPolicy.loginUrl(entry, graduate = false)
        assertEquals(gateway, portal)
        assertTrue(WebLoginSuccessPolicy.shouldOpenWeihaiTeachingEntry(gateway, portal))
        assertTrue(WebLoginSuccessPolicy.shouldOpenWeihaiTeachingEntry("${gateway}m/portal/", portal))
        assertFalse(WebLoginSuccessPolicy.shouldOpenWeihaiTeachingEntry("$weihaiTeachingBase/", portal))
        assertEquals("$weihaiTeachingBase/loginCAS", WeihaiEasEntryPolicy.undergraduateTeachingLoginUrl(entry))
    }

    @Test
    fun `Shenzhen probes both proxy and direct hosts`() {
        val urls = WebLoginSuccessPolicy.shenzhenCookieProbeUrls(
            proxyBaseUrl = "https://jw-hitsz-edu-cn.hitsz.edu.cn",
            directBaseUrl = "https://jw.hitsz.edu.cn"
        )

        assertTrue(urls.any { it.startsWith("https://jw-hitsz-edu-cn.hitsz.edu.cn/") })
        assertTrue(urls.any { it.startsWith("https://jw.hitsz.edu.cn/") })
    }

    @Test
    fun `Shenzhen direct host keeps direct web base`() {
        assertEquals(
            "https://jw.hitsz.edu.cn",
            WebLoginSuccessPolicy.shenzhenWebBaseUrl(
                host = "jw.hitsz.edu.cn",
                proxyBaseUrl = "https://jw-hitsz-edu-cn.hitsz.edu.cn",
                directBaseUrl = "https://jw.hitsz.edu.cn"
            )
        )
    }

    @Test
    fun `Shenzhen new academic root with proxy session is success`() {
        assertTrue(
            WebLoginSuccessPolicy.isShenzhenAuthenticatedPage(
                "https://jw-hitsz-edu-cn.hitsz.edu.cn/",
                mapOf("SESSION" to "session")
            )
        )
    }

    @Test
    fun `Shenzhen login page is not success even with session cookie`() {
        assertFalse(
            WebLoginSuccessPolicy.isShenzhenAuthenticatedPage(
                "https://jw.hitsz.edu.cn/authentication/main/login",
                mapOf("JSESSIONID" to "session", "route" to "route")
            )
        )
    }
    @Test fun benbuMfaAndIdentityIndexesNeverCompleteLoginEvenWithStaleCookies() {
        val cookies = mapOf("JSESSIONID" to "stale", "HIT" to "stale")
        for (host in listOf("ids.hit.edu.cn", "ids-hit-edu-cn-s.vpn.hit.edu.cn", "ids-hit-edu-cn-s.ivpn.hit.edu.cn")) {
            val mfa = "https://$host/authserver/reAuthCheck/reAuthIndex.do"
            assertTrue(WebLoginSuccessPolicy.isBenbuMfaPage(mfa))
            assertFalse(WebLoginSuccessPolicy.isBenbuAuthenticatedPage(mfa, cookies))
            assertFalse(WebLoginSuccessPolicy.canCollectBenbuSession(mfa))
            assertFalse(WebLoginSuccessPolicy.isBenbuAuthenticatedPage("https://$host/authserver/index", cookies))
        }
    }

    @Test fun benbuSessionRequiresExactTeachingHostAndBothCookies() {
        val cookies = mapOf("JSESSIONID" to "session", "HIT" to "hit")
        for (host in listOf("jwts.hit.edu.cn", "jwts-hit-edu-cn.vpn.hit.edu.cn", "jwts-hit-edu-cn.ivpn.hit.edu.cn")) {
            val teaching = "http://$host:1080/index"
            assertTrue(WebLoginSuccessPolicy.isBenbuAuthenticatedPage(teaching, cookies))
            assertFalse(WebLoginSuccessPolicy.isBenbuAuthenticatedPage(teaching, emptyMap()))
            assertFalse(WebLoginSuccessPolicy.isBenbuAuthenticatedPage(teaching, cookies + ("HIT" to "")))
            assertFalse(WebLoginSuccessPolicy.isBenbuAuthenticatedPage("http://$host:1080/loginCAS", cookies))
            // loginCAS callback may still be checked by polling; the native probe validates it.
            assertTrue(WebLoginSuccessPolicy.canCollectBenbuSession("http://$host:1080/loginCAS"))
        }
        for (url in listOf(
            "https://ivpn.hit.edu.cn/index", "https://i-hit-edu-cn.vpn.hit.edu.cn:1080/portal/index",
            "https://jwts-hit-edu-cn.vpn.hit.edu.cn.evil.example/index",
            "https://ids.hit.edu.cn/cjcx/query", "https://user@jwts.hit.edu.cn/index",
        )) assertFalse(WebLoginSuccessPolicy.isBenbuAuthenticatedPage(url, cookies))
    }

    @Test fun `Shenzhen trust portal pages continue to academic login`() {
        for (url in listOf(
            "https://trust.hitsz.edu.cn/portal",
            "https://trust.hitsz.edu.cn/portal/",
            "https://trust.hitsz.edu.cn/portal/shortcut.html",
            "https://trust.hitsz.edu.cn/portal/#/page_app_handler",
            "https://TRUST.hitsz.edu.cn/portal/index",
        )) assertTrue(url, WebLoginSuccessPolicy.isShenzhenTrustPortal(url))

        for (url in listOf(
            "http://trust.hitsz.edu.cn/portal",
            "https://trust.hitsz.edu.cn/other",
            "https://trust.hitsz.edu.cn.evil.example/portal",
            "https://jw-hitsz-edu-cn.hitsz.edu.cn/authentication/main",
            "not-a-url",
            "",
        )) assertFalse(url, WebLoginSuccessPolicy.isShenzhenTrustPortal(url))
    }

    @Test fun `Shenzhen academic entry is recognised so the flow does not loop`() {
        assertTrue(WebLoginSuccessPolicy.isShenzhenAcademicEntry("https://jw-hitsz-edu-cn.hitsz.edu.cn/authentication/main"))
        assertTrue(WebLoginSuccessPolicy.isShenzhenAcademicEntry("https://jw.hitsz.edu.cn/"))
        assertFalse(WebLoginSuccessPolicy.isShenzhenAcademicEntry("https://trust.hitsz.edu.cn/portal"))
        assertFalse(WebLoginSuccessPolicy.isShenzhenAcademicEntry("https://jw.hitsz.edu.cn.evil.example/"))
    }

    /**
     * 回归防线：教务入口无会话时会被 302 到 aTrust 的 shortcut.html / #/login。
     * 这两类页面一旦被当成"已连接"就回跳教务入口，会形成
     * 门户 → 教务 → verify → 门户 的无限重定向，页面永远停在 Loading。
     */
    @Test fun `aTrust auth pages are never treated as connected`() {
        for (url in listOf(
            "https://trust.hitsz.edu.cn/portal/shortcut.html?dest=%23%21%2Flogin&appUrl=x",
            "https://trust.hitsz.edu.cn/portal/?redirectid=0.1#/login",
            "https://trust.hitsz.edu.cn/portal/#!/login",
            "https://trust.hitsz.edu.cn/portal/#/down_client_mobile",
            "https://trust.hitsz.edu.cn/portal/#/app_center/auth",
            "https://trust.hitsz.edu.cn/portal/#/login/verify",
            "https://trust.hitsz.edu.cn/portal/#/mfa?method=sms",
            "https://trust.hitsz.edu.cn/portal/#!/verify",
        )) {
            assertTrue("portal: $url", WebLoginSuccessPolicy.isShenzhenTrustPortal(url))
            assertTrue("auth page: $url", WebLoginSuccessPolicy.isShenzhenTrustPortalAuthPage(url))
            assertFalse("connected: $url", WebLoginSuccessPolicy.isShenzhenTrustPortalConnected(url))
        }
    }

    @Test fun `aTrust portal home after login is connected`() {
        for (url in listOf(
            "https://trust.hitsz.edu.cn/portal/#/service",
            "https://trust.hitsz.edu.cn/portal/#/user_info",
            "https://trust.hitsz.edu.cn/portal/index",
        )) {
            assertFalse("auth page: $url", WebLoginSuccessPolicy.isShenzhenTrustPortalAuthPage(url))
            assertTrue("connected: $url", WebLoginSuccessPolicy.isShenzhenTrustPortalConnected(url))
        }
    }

    @Test fun `unrecognized portal routes do not restart academic login`() {
        for (url in listOf(
            "https://trust.hitsz.edu.cn/portal/",
            "https://trust.hitsz.edu.cn/portal/#/waiting_for_verification",
        )) {
            assertFalse(url, WebLoginSuccessPolicy.isShenzhenTrustPortalConnected(url))
        }
    }

    @Test fun `aTrust portal auto login only fires on the login route`() {
        assertTrue(
            ShenzhenTrustPortalAutoLogin.shouldAutoLogin(
                "https://trust.hitsz.edu.cn/portal/?redirectid=0.5#/login"
            )
        )
        for (url in listOf(
            "https://trust.hitsz.edu.cn/portal/shortcut.html?dest=%23%21%2Flogin",
            "https://trust.hitsz.edu.cn/portal/#/login/verify",
            "https://trust.hitsz.edu.cn/portal/#/mfa?method=sms",
            "https://trust.hitsz.edu.cn/portal/#/service",
            "https://jw-hitsz-edu-cn.hitsz.edu.cn/authentication/main",
        )) {
            assertFalse(url, ShenzhenTrustPortalAutoLogin.shouldAutoLogin(url))
        }
    }

    @Test fun `aTrust portal login script targets the agreement checkbox`() {
        val script = ShenzhenTrustPortalAutoLogin.buildLoginScript()
        // 门户可能有「记住我」等多个勾选框：必须按协议/同意文案定位，不能盲选第一个，
        // 否则勾错框后点登录会被服务端拒绝。
        assertTrue(script.contains("isAgreementLabel"))
        assertTrue(script.contains("协议"))
        assertTrue(script.contains("同意"))
        assertTrue(script.contains("agree"))
        assertTrue(script.contains("JSON.stringify({clicked:true"))
    }

    @Test fun `cookies cannot finish Shenzhen login while a challenge is still visible`() {
        val cookies = mapOf("SESSION" to "existing")
        for (url in listOf(
            "https://jw.hitsz.edu.cn/#/mfa",
            "https://jw.hitsz.edu.cn/student_index#!/verify",
            "https://jw-hitsz-edu-cn.hitsz.edu.cn/authentication/main#/login",
            "https://trust.hitsz.edu.cn/portal/#/service",
            "https://jw.hitsz.edu.cn:8443/cas",
            "http://jw.hitsz.edu.cn/cas",
        )) assertFalse(url, WebLoginSuccessPolicy.isShenzhenAuthenticatedPage(url, cookies))
        assertFalse(WebLoginSuccessPolicy.isShenzhenTrustPortalConnected(
            "https://trust.hitsz.edu.cn/portal/verify#/service"
        ))
    }

    @Test fun `Shenzhen CAS callback landing completes login`() {
        // aTrust 放行后 jw 代理回跳到 /cas，页面已是教务首页，必须能被判定为已登录。
        assertTrue(
            WebLoginSuccessPolicy.isShenzhenAuthenticatedPage(
                "https://jw-hitsz-edu-cn.hitsz.edu.cn/cas",
                mapOf("SESSION" to "session")
            )
        )
        assertFalse(
            WebLoginSuccessPolicy.isShenzhenAuthenticatedPage(
                "https://jw-hitsz-edu-cn.hitsz.edu.cn/cas",
                emptyMap()
            )
        )
    }

    @Test fun `Shenzhen direct http landing upgrades to https while ticket callback is untouched`() {
        // 实测直连 CAS service 回跳为 http://jw.hitsz.edu.cn/casLogin?ticket=... →
        // 302 http://jw.hitsz.edu.cn/authentication/main（下发 SESSION）。
        assertEquals(
            "https://jw.hitsz.edu.cn/authentication/main",
            WebLoginSuccessPolicy.shenzhenDirectHttpsUpgrade("http://jw.hitsz.edu.cn/authentication/main")
        )
        assertEquals(
            "https://jw.hitsz.edu.cn/authentication/require",
            WebLoginSuccessPolicy.shenzhenDirectHttpsUpgrade("http://jw.hitsz.edu.cn/authentication/require")
        )
        assertEquals(
            "https://jw.hitsz.edu.cn/",
            WebLoginSuccessPolicy.shenzhenDirectHttpsUpgrade("http://jw.hitsz.edu.cn")
        )
        assertEquals(
            "https://jw.hitsz.edu.cn/student_index?a=1#tab",
            WebLoginSuccessPolicy.shenzhenDirectHttpsUpgrade("http://jw.hitsz.edu.cn/student_index?a=1#tab")
        )

        val landing = WebLoginSuccessPolicy.shenzhenDirectHttpsUpgrade("http://jw.hitsz.edu.cn/authentication/main")!!
        assertTrue(
            WebLoginSuccessPolicy.isShenzhenAuthenticatedPage(landing, mapOf("SESSION" to "s"))
        )
        assertEquals("https://jw.hitsz.edu.cn", WebLoginSuccessPolicy.shenzhenWebBaseUrl(
            host = URI(landing).host,
            proxyBaseUrl = "https://jw-hitsz-edu-cn.hitsz.edu.cn",
            directBaseUrl = "https://jw.hitsz.edu.cn",
        ))

        for (url in listOf(
            "http://jw.hitsz.edu.cn/casLogin?ticket=ST-123",
            "http://jw.hitsz.edu.cn/caslogin/",
            "https://jw.hitsz.edu.cn/authentication/main",
            "http://jw-hitsz-edu-cn.hitsz.edu.cn/authentication/main",
            "http://jw.hitsz.edu.cn.evil.invalid/authentication/main",
            "http://jw.hitsz.edu.cn:8080/authentication/main",
            "http://user@jw.hitsz.edu.cn/authentication/main",
            "javascript:alert(1)",
            "",
        )) {
            assertNull("should not upgrade $url", WebLoginSuccessPolicy.shenzhenDirectHttpsUpgrade(url))
        }
    }

    @Test fun `Shenzhen direct retry targets cas entry on network errors only`() {
        val direct = "https://jw.hitsz.edu.cn/cas"
        for (code in listOf(
            WebViewClient.ERROR_HOST_LOOKUP,
            WebViewClient.ERROR_CONNECT,
            WebViewClient.ERROR_TIMEOUT,
        )) {
            assertTrue(WebLoginSuccessPolicy.canRetryShenzhenEntryViaPortal(true, "GET", direct, direct, code))
        }
        assertFalse(
            WebLoginSuccessPolicy.canRetryShenzhenEntryViaPortal(
                true, "GET", "https://jw.hitsz.edu.cn/casLogin?ticket=ST-1", direct,
                WebViewClient.ERROR_CONNECT,
            )
        )
    }
}
