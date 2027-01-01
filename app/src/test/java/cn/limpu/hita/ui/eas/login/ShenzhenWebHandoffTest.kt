package cn.limpu.hita.ui.eas.login

import cn.limpu.hita.ui.eas.login.ShenzhenWebHandoff.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShenzhenWebHandoffTest {
    private val portal = "https://trust.hitsz.edu.cn/portal/"
    private val jw = "https://jw-hitsz-edu-cn.hitsz.edu.cn/authentication/main"
    private val flow = ShenzhenWebHandoff()

    @Test fun portalDoesNotFinishLoginAndInteractionResetsReadiness() {
        val url = portal + "#!/service"
        assertEquals(Action.WAIT, flow.observe(url, "true"))
        repeat(4) { assertEquals(Action.WAIT, flow.observe(url, "false")) }
        assertEquals(Action.WAIT, flow.observe(url, "true"))
        assertEquals(Action.OPEN_ACADEMIC, flow.observe(url, "true"))
        assertEquals(Action.WAIT, flow.observe(jw, "true"))
        assertEquals(Action.CHECK_SESSION, flow.observe(jw, "true"))
    }

    @Test fun noNavigationForUnknownHostsChallengesOrFailedProbes() {
        for (url in listOf(
            portal + "#/login", portal + "shortcut.html", portal + "#/waiting_for_verification",
            portal + "index#!/verify", portal + "#/service/otp", portal + "#/other",
            "https://trust.hitsz.edu.cn.example.org/portal/#/service", jw + "#/login",
            jw + "#/verify_code", jw + "#/sms_code", jw + "#!/waiting_for_verification",
        )) repeat(2) { assertEquals(url, Action.WAIT, flow.observe(url, "true")) }
        for (result in listOf(null, "null", "", "true", "false", "true", null)) {
            assertEquals(Action.WAIT, flow.observe(jw, result))
        }
    }

    @Test fun aNewDocumentOrRouteCannotInheritPreviousSample() {
        assertEquals(Action.WAIT, flow.observe(portal + "#/user_info", "true"))
        assertEquals(Action.WAIT, flow.observe(portal + "#/service", "true"))
        assertEquals(Action.WAIT, flow.observe(jw, "true"))
        assertEquals(Action.WAIT, flow.observe(jw + "#/home", "true"))
        assertEquals(Action.WAIT, ShenzhenWebHandoff().observe(jw + "#/home", "true"))
    }

    @Test fun autofillScriptAllowsBothShenzhenCasOriginsOnly() {
        val script = ShenzhenWebHandoff.autofillScript("student", "secret")
        assertTrue(script.contains("location.origin !== 'https://ids-hit-edu-cn-s.hitsz.edu.cn'"))
        assertTrue(script.contains("location.origin !== 'https://ids.hit.edu.cn'"))
        assertTrue(script.contains("endsWith('/authserver/login')"))
        assertTrue(script.contains("interactionVisible(true)"))
    }
}
