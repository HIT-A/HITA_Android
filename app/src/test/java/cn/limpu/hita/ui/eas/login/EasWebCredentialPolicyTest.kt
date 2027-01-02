package cn.limpu.hita.ui.eas.login

import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.source.preference.EasCredential
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EasWebCredentialPolicyTest {
    @Test
    fun `weihai password autofill requires HTTPS`() {
        assertFalse(
            EasWebCredentialPolicy.matchesLoginPage(
                EASToken.Campus.WEIHAI,
                "http://jwts.hitwh.edu.cn/xtgl/login_slogin.html",
                isMainFrame = true,
            )
        )
        assertTrue(
            EasWebCredentialPolicy.matchesLoginPage(
                EASToken.Campus.WEIHAI,
                "https://yjsgl.hitwh.edu.cn/xtgl/login_slogin.html",
                isMainFrame = true,
            )
        )
        // 教务系统的业务页不是登录页，不应被当作表单自动填充。
        assertFalse(
            EasWebCredentialPolicy.matchesLoginPage(
                EASToken.Campus.WEIHAI,
                "http://jwts.hitwh.edu.cn/xtgl/index_initMenu.html",
                isMainFrame = true,
            )
        )
        // 其它校区不受这条扩展影响。
        assertFalse(
            EasWebCredentialPolicy.matchesLoginPage(
                EASToken.Campus.BENBU,
                "http://jwts.hitwh.edu.cn/xtgl/login_slogin.html",
                isMainFrame = true,
            )
        )
    }

    @Test
    fun `weihai direct HTTP password form requires a VPN fallback`() {
        val direct = "http://jwts.hitwh.edu.cn"
        assertTrue(EasWebCredentialPolicy.isWeihaiUndergraduateHttpLoginPage("$direct/xtgl/login_slogin.html"))
        assertFalse(EasWebCredentialPolicy.isWeihaiUndergraduateHttpLoginPage("$direct/loginCAS"))
        assertFalse(EasWebCredentialPolicy.isWeihaiUndergraduateHttpLoginPage("$direct/xtgl/index_initMenu.html"))
        assertFalse(EasWebCredentialPolicy.matchesLoginOrigin(EASToken.Campus.WEIHAI, direct))
    }

    @Test
    fun `allows only campus login origins and main frame`() {
        assertTrue(EasWebCredentialPolicy.matchesLoginPage(
            EASToken.Campus.BENBU,
            "http://ids-hit-edu-cn-s.vpn.hit.edu.cn/authserver/login",
            true
        ))
        assertTrue(EasWebCredentialPolicy.matchesLoginPage(
            EASToken.Campus.BENBU,
            "http://ids-hit-edu-cn-s.ivpn.hit.edu.cn/authserver/login",
            true
        ))
        assertTrue(EasWebCredentialPolicy.matchesLoginPage(
            EASToken.Campus.BENBU,
            "https://ids.hit.edu.cn/authserver/login?service=jwts",
            true
        ))
        assertTrue(EasWebCredentialPolicy.matchesLoginPage(
            EASToken.Campus.WEIHAI,
            "https://webvpn.hitwh.edu.cn/authserver/login",
            true
        ))
        assertTrue(EasWebCredentialPolicy.matchesLoginPage(
            EASToken.Campus.WEIHAI,
            "https://ids.hit.edu.cn/authserver/login",
            true
        ))
        assertFalse(EasWebCredentialPolicy.matchesLoginPage(
            EASToken.Campus.WEIHAI,
            "https://webvpn.hitwh.edu.cn/authserver/login",
            false
        ))
        // 深圳 CAS 也要能拿到账号密码并自动填充：代理与直连两条 CAS 域都允许
        assertTrue(EasWebCredentialPolicy.matchesLoginPage(
            EASToken.Campus.SHENZHEN,
            "https://ids-hit-edu-cn-s.hitsz.edu.cn/authserver/login?service=x",
            true
        ))
        assertTrue(EasWebCredentialPolicy.matchesLoginPage(
            EASToken.Campus.SHENZHEN,
            "https://ids.hit.edu.cn/authserver/login?service=http%3A%2F%2Fjw.hitsz.edu.cn%2FcasLogin",
            true
        ))
        assertFalse(EasWebCredentialPolicy.matchesLoginPage(
            EASToken.Campus.SHENZHEN,
            "https://ids.hit.edu.cn/authserver/login",
            false
        ))
        assertFalse(EasWebCredentialPolicy.matchesLoginPage(
            EASToken.Campus.SHENZHEN,
            "https://trust.hitsz.edu.cn/portal/#/login",
            true
        ))
        assertFalse(EasWebCredentialPolicy.matchesLoginPage(
            EASToken.Campus.SHENZHEN,
            "https://ids-hit-edu-cn-s.hitsz.edu.cn/authserver/login",
            false
        ))
    }

    @Test
    fun `autofill and submit script is self contained and submits once`() {
        val script = EasWebCredentialPolicy.autofillAndSubmitScript("2024311228", "p@ss\"word")
        // 脚本必须是单个可执行 IIFE，且凭据被正确转义（不能拼出非法 JS）
        assertTrue(script.trimStart().startsWith("(function()"))
        assertTrue(script.trimEnd().endsWith("})();"))
        assertTrue(script.contains("p@ss\\\"word"))
        assertFalse(script.contains("${'$'}{fillFormJs}"))
        assertTrue(script.contains("fillForms(username, password)"))
        assertTrue(script.contains("requestSubmit"))
    }

    @Test
    fun `submit result parsing drives silent renewal decisions`() {
        // WebView 回调是 JSON 字面量；静默续期只有真的提交出去了才能继续等待登录结果。
        assertTrue(EasWebCredentialPolicy.submittedFromResult("""{"filled":true,"submitted":true}"""))
        assertTrue(
            EasWebCredentialPolicy.submittedFromResult(
                """"{\"filled\":true,\"submitted\":true,\"via\":\"button\"}""""
            )
        )
        assertFalse(EasWebCredentialPolicy.submittedFromResult("""{"filled":false,"submitted":false}"""))
        assertFalse(EasWebCredentialPolicy.submittedFromResult("""{"filled":true,"submitted":false}"""))
        assertFalse(EasWebCredentialPolicy.submittedFromResult("null"))
        assertFalse(EasWebCredentialPolicy.submittedFromResult(null))
    }

    @Test
    fun `rejects wrong scheme host suffix and path`() {
        listOf(
            EASToken.Campus.BENBU to "https://ids-hit-edu-cn-s.ivpn.hit.edu.cn/authserver/login",
            EASToken.Campus.BENBU to "https://ids.hit.edu.cn.attacker.invalid/authserver/login",
            EASToken.Campus.WEIHAI to "http://webvpn.hitwh.edu.cn/authserver/login",
            EASToken.Campus.WEIHAI to "https://ids.hit.edu.cn.evil/authserver/login",
            EASToken.Campus.WEIHAI to "https://ids.hit.edu.cn/not-authserver/login",
            EASToken.Campus.WEIHAI to "https://ids.hit.edu.cn:8443/authserver/login",
            EASToken.Campus.WEIHAI to "https://user@ids.hit.edu.cn/authserver/login",
            EASToken.Campus.SHENZHEN to "http://ids.hit.edu.cn/authserver/login",
            EASToken.Campus.SHENZHEN to "https://ids.hit.edu.cn:8443/authserver/login",
            EASToken.Campus.SHENZHEN to "https://user@ids.hit.edu.cn/authserver/login",
            EASToken.Campus.SHENZHEN to "https://ids.hit.edu.cn.hitsz.edu.cn.evil.invalid/authserver/login",
            EASToken.Campus.SHENZHEN to "https://ids-hit-edu-cn-s.hitsz.edu.cn.evil.invalid/authserver/login"
        ).forEach { (campus, url) ->
            assertFalse(url, EasWebCredentialPolicy.matchesLoginPage(campus, url, true))
        }
    }

    @Test
    fun `candidate commits only after success and discard prevents save`() {
        val state = EasWebCredentialCaptureState()
        val candidate = EasCredential(EASToken.Campus.BENBU, "student", "secret")
        var saved: EasCredential? = null
        state.stage(candidate)
        state.commitOnSuccess { saved = it }
        assertEquals(candidate, saved)

        state.stage(candidate)
        state.discard()
        saved = null
        state.commitOnSuccess { saved = it }
        assertNull(saved)
    }

    @Test
    fun `credential storage read errors preserve manual login`() {
        assertNull(EasWebCredentialPolicy.readOptionalCredential { error("keystore unavailable") })
    }

    @Test
    fun `autofill script never submits the login form`() {
        val script = EasWebCredentialPolicy.autofillScript("student", "secret")
        assertFalse(script.contains("requestSubmit"))
        assertFalse(script.contains(".submit()"))
        assertFalse(script.contains(".click()"))
        assertTrue(script.contains("dispatchEvent"))
        assertTrue(script.contains("getClientRects"))
        assertTrue(script.contains("HTMLInputElement.prototype"))
    }
}
