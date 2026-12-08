package cn.limpu.hita.data.source.web.atrust

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShenzhenATrustCASPayloadParserTest {

    private val shortcutUrl =
        "https://trust.hitsz.edu.cn/portal/shortcut.html" +
            "?source=auth_cas&nextService=auth%2FauthCheck&data=%7B%22ticket%22%3A%22abc%22%7D"

    @Test
    fun `shortcut url recognition matches portal callback but rejects login and foreign hosts`() {
        assertTrue(ShenzhenATrustCASPayloadParser.isShortcutUrl(shortcutUrl))
        assertTrue(
            ShenzhenATrustCASPayloadParser.isShortcutUrl(
                "https://trust.hitsz.edu.cn/portal/shortcut.html" +
                    "?data=%7B%7D&nextService=auth%2FauthCheck"
            )
        )
        assertTrue(
            ShenzhenATrustCASPayloadParser.isShortcutUrl(
                "https://TRUST.HITSZ.EDU.CN/portal/shortcut.html?source=auth_cas"
            )
        )
        assertFalse(
            ShenzhenATrustCASPayloadParser.isShortcutUrl(
                "https://trust.hitsz.edu.cn/portal/#!/login"
            )
        )
        assertFalse(
            ShenzhenATrustCASPayloadParser.isShortcutUrl(
                "https://example.com/portal/shortcut.html?source=auth_cas"
            )
        )
        assertFalse(
            ShenzhenATrustCASPayloadParser.isShortcutUrl(
                "https://trust.hitsz.edu.cn/portal/home.html?source=auth_cas"
            )
        )
        assertFalse(
            ShenzhenATrustCASPayloadParser.isShortcutUrl(
                "https://trust.hitsz.edu.cn/portal/shortcut.html?source=other"
            )
        )
        assertFalse(ShenzhenATrustCASPayloadParser.isShortcutUrl("not a url"))
    }

    @Test
    fun `unity data merges decoded data payload with top level shortcut fields`() {
        val unityData = JSONObject(ShenzhenATrustCASPayloadParser.extractUnityDataJson(shortcutUrl))
        assertEquals("abc", unityData.getString("ticket"))
        assertEquals("auth_cas", unityData.getString("source"))
        assertEquals("auth/authCheck", unityData.getString("nextService"))
    }

    @Test
    fun `unity data keeps nested payload and does not let query override data fields`() {
        val url =
            "https://trust.hitsz.edu.cn/portal/shortcut.html" +
                "?username=240000&source=auth_cas" +
                "&data=%7B%22ticket%22%3A%22T-123%22%2C%22env%22%3A%7B%22v%22%3A1%7D%2C" +
                "%22source%22%3A%22from-data%22%7D"
        val unityData = JSONObject(ShenzhenATrustCASPayloadParser.extractUnityDataJson(url))
        assertEquals("T-123", unityData.getString("ticket"))
        assertEquals("from-data", unityData.getString("source"))
        assertEquals(240000, unityData.getInt("username"))
        assertEquals(1, unityData.getJSONObject("env").getInt("v"))
    }

    @Test
    fun `unity data preserves plus signs and tolerates malformed payloads`() {
        val plusUrl =
            "https://trust.hitsz.edu.cn/portal/shortcut.html" +
                "?data=%7B%22ticket%22%3A%22a%2Bb%22%7D&nextService=auth"
        assertEquals(
            "a+b",
            JSONObject(ShenzhenATrustCASPayloadParser.extractUnityDataJson(plusUrl))
                .getString("ticket"),
        )

        val malformedUrl =
            "https://trust.hitsz.edu.cn/portal/shortcut.html?data=%7Bbroken&source=auth_cas"
        val malformed = JSONObject(
            ShenzhenATrustCASPayloadParser.extractUnityDataJson(malformedUrl)
        )
        assertEquals("auth_cas", malformed.getString("source"))
        assertFalse(malformed.has("data"))
    }

    @Test
    fun `unity data falls back to empty json when url has no query`() {
        assertEquals(
            "{}",
            ShenzhenATrustCASPayloadParser.extractUnityDataJson(
                "https://trust.hitsz.edu.cn/portal/shortcut.html"
            ),
        )
        assertEquals("{}", ShenzhenATrustCASPayloadParser.extractUnityDataJson("not a url"))
    }

    @Test
    fun `request cookie headers become netscape lines scoped to the trust host`() {
        val cookies = ShenzhenATrustCASPayloadParser.buildNetscapeCookies(
            mapOf("https://trust.hitsz.edu.cn/portal/shortcut.html" to "sid=abc123; lang=zh-CN")
        )
        val lines = cookies.split('\n').toSet()
        assertEquals(
            setOf(
                ".trust.hitsz.edu.cn\tTRUE\t/\tTRUE\t4102444800\tsid\tabc123",
                ".trust.hitsz.edu.cn\tTRUE\t/\tTRUE\t4102444800\tlang\tzh-CN",
            ),
            lines,
        )
    }

    @Test
    fun `cookie values may contain equals signs`() {
        val cookies = ShenzhenATrustCASPayloadParser.buildNetscapeCookies(
            mapOf("https://trust.hitsz.edu.cn/" to "token=abc==")
        )
        assertEquals(".trust.hitsz.edu.cn\tTRUE\t/\tTRUE\t4102444800\ttoken\tabc==", cookies)
    }

    @Test
    fun `non atrust hosts are filtered out of the cookie jar`() {
        assertEquals(
            "",
            ShenzhenATrustCASPayloadParser.buildNetscapeCookies(
                mapOf("https://ids.hit.edu.cn/login" to "CASTGC=ignored")
            ),
        )
    }

    @Test
    fun `set-cookie attributes are preserved in netscape format`() {
        val cookies = ShenzhenATrustCASPayloadParser.buildNetscapeCookies(
            mapOf(
                "https://trust.hitsz.edu.cn/portal/shortcut.html" to
                    "JSESSIONID=xyz; Path=/portal; Domain=.hitsz.edu.cn; Secure; HttpOnly;" +
                    " Expires=Wed, 01 Jan 2031 00:00:00 GMT"
            )
        )
        assertEquals(
            "#HttpOnly_.hitsz.edu.cn\tTRUE\t/portal\tTRUE\t1924992000\tJSESSIONID\txyz",
            cookies,
        )
    }

    @Test
    fun `multiple set-cookie lines and insecure urls keep their own flags`() {
        val cookies = ShenzhenATrustCASPayloadParser.buildNetscapeCookies(
            mapOf(
                "http://trust.hitsz.edu.cn/portal/shortcut.html" to
                    ("a=1; Path=/; Domain=trust.hitsz.edu.cn\n" +
                        "b=2; HttpOnly")
            )
        )
        val lines = cookies.split('\n').toSet()
        assertEquals(
            setOf(
                ".trust.hitsz.edu.cn\tTRUE\t/\tFALSE\t4102444800\ta\t1",
                "#HttpOnly_.trust.hitsz.edu.cn\tTRUE\t/\tFALSE\t4102444800\tb\t2",
            ),
            lines,
        )
    }

    @Test
    fun `later url wins for the same cookie identity`() {
        val cookies = ShenzhenATrustCASPayloadParser.buildNetscapeCookies(
            linkedMapOf(
                "https://trust.hitsz.edu.cn/portal/one" to "sid=old",
                "https://trust.hitsz.edu.cn/portal/two" to "sid=fresh",
            )
        )
        assertEquals(".trust.hitsz.edu.cn\tTRUE\t/\tTRUE\t4102444800\tsid\tfresh", cookies)
    }

    @Test
    fun `parse combines unity data and cookies`() {
        val payload = ShenzhenATrustCASPayloadParser.parse(
            shortcutUrl,
            mapOf("https://trust.hitsz.edu.cn/portal/shortcut.html" to "sid=abc"),
        )
        assertEquals("abc", JSONObject(payload.unityData).getString("ticket"))
        assertEquals(".trust.hitsz.edu.cn\tTRUE\t/\tTRUE\t4102444800\tsid\tabc", payload.netscapeCookies)
    }
}
