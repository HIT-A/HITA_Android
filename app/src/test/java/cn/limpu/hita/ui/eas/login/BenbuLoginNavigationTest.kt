package cn.limpu.hita.ui.eas.login

import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.source.web.eas.BenbuGateway
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenbuLoginNavigationTest {
    @Test fun portalAndTeachingUseTheirOwnHttpsAliases() {
        assertEquals("https://i-hit-edu-cn-s.vpn.hit.edu.cn:1080/portal/home/", BenbuGateway.PORTAL_HOME)
        assertEquals("https://jwts-hit-edu-cn.vpn.hit.edu.cn:1080/loginCAS", BenbuGateway.TEACHING_LOGIN)
        assertEquals(BenbuGateway.TEACHING_LOGIN, BenbuGateway.cookieUrls.first())
        val urls = BenbuGateway.cookieUrls + listOf(
            BenbuGateway.PRACTICE_BASE, BenbuGateway.ELECTRONIC_BASE,
            BenbuGateway.GRADUATE_BASE, BenbuGateway.GRADUATE_COURSE_BASE,
        )
        urls.forEach {
            assertTrue(it.startsWith("https://"))
            assertEquals(1080, java.net.URI(it).port)
            assertTrue(WebViewSecurityPolicy.isAllowedNavigation(EASToken.Campus.BENBU, it))
        }
    }

    @Test fun homeCanContinueToTeachingButCannotFinishLogin() {
        val home = BenbuGateway.PORTAL_HOME
        assertTrue(BenbuLoginNavigation.isPortalHome(home))
        assertTrue(BenbuLoginNavigation.isPortalHome(home.trimEnd('/') + "?lang=zh"))
        assertFalse(BenbuLoginNavigation.isPortalHome(home.replace("https:", "http:")))
        assertFalse(BenbuLoginNavigation.isPortalHome(home.replace(":1080", ".invalid:1080")))
        assertFalse(BenbuLoginNavigation.isPortalHome(home.replace(":1080", ":8080")))
        assertFalse(BenbuLoginNavigation.isPortalHome(BenbuGateway.TEACHING_LOGIN))
        assertFalse(WebLoginSuccessPolicy.canCollectBenbuSession(home))
        val cookies = mapOf("JSESSIONID" to "synthetic", "HIT" to "synthetic")
        assertFalse(WebLoginSuccessPolicy.isBenbuAuthenticatedPage(BenbuGateway.TEACHING_LOGIN, cookies))
        assertTrue(WebLoginSuccessPolicy.canCollectBenbuSession(BenbuGateway.TEACHING_LOGIN))
        assertTrue(WebLoginSuccessPolicy.isBenbuAuthenticatedPage(BenbuGateway.TEACHING_BASE + "/index", cookies))
        assertFalse(WebLoginSuccessPolicy.isBenbuAuthenticatedPage(BenbuGateway.TEACHING_BASE + "/index", emptyMap()))
    }

    @Test fun unsignedGatewayRedirectDoesNotInterruptIdentityChecks() {
        val base = "https://ivpn.hit.edu.cn:443/portal/"
        for (path in listOf("", "shortcut.html", "shortcut.html#/service", "#/login", "#/mfa", "index#/login")) {
            assertFalse(path, BenbuLoginNavigation.isConnectedVpnPage(base + path))
        }
        assertTrue(BenbuLoginNavigation.isConnectedVpnPage(base + "#/service"))
        assertTrue(BenbuLoginNavigation.isConnectedVpnPage(base + "index"))
        assertFalse(BenbuLoginNavigation.isConnectedVpnPage("https://ivpn.hit.edu.cn.invalid/portal/#/service"))
    }

    @Test fun lateCallbacksAreIgnoredButSameDocumentChangesAreAllowed() {
        assertTrue(BenbuLoginNavigation.isCurrentPage("https://ivpn.hit.edu.cn/portal/#/login",
            "https://ivpn.hit.edu.cn/portal/"))
        assertFalse(BenbuLoginNavigation.isCurrentPage(BenbuGateway.TEACHING_LOGIN, BenbuGateway.PORTAL_HOME))
        assertFalse(BenbuLoginNavigation.isCurrentPage(null, BenbuGateway.TEACHING_LOGIN))
    }
}
