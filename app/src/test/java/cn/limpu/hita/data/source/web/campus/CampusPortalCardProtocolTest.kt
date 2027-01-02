package cn.limpu.hita.data.source.web.campus

import cn.limpu.hita.data.model.campus.BenbuCardBalanceResult
import cn.limpu.hita.data.model.campus.WeihaiCardPollResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 本部/威海校园卡纯函数测试：金额精度、JS 桥回包解码、学号匹配与 URL 白名单（无网络与接口 Mock）。 */
class CampusPortalCardProtocolTest {

    @Test
    fun `formatted yuan parser preserves exact cents and rejects malformed strings`() {
        assertEquals(123450, CampusPortalCardValueParser.parseFormattedYuanToCents("1,234.50"))
        assertEquals(310, CampusPortalCardValueParser.parseFormattedYuanToCents("￥ 3.1 元"))
        assertEquals(-520, CampusPortalCardValueParser.parseFormattedYuanToCents("-5.20"))
        assertEquals(0, CampusPortalCardValueParser.parseFormattedYuanToCents("0"))
        assertNull(CampusPortalCardValueParser.parseFormattedYuanToCents("abc"))
        assertNull(CampusPortalCardValueParser.parseFormattedYuanToCents("3.123"))
        assertNull(CampusPortalCardValueParser.parseFormattedYuanToCents("1,23.00"))
        assertNull(CampusPortalCardValueParser.parseFormattedYuanToCents(""))

        assertEquals(5260, CampusPortalCardValueParser.parsePlainYuanToCents("52.6"))
        assertEquals(-150, CampusPortalCardValueParser.parsePlainYuanToCents("-1.50"))
        assertNull(CampusPortalCardValueParser.parsePlainYuanToCents("￥12"))
    }

    @Test
    fun `js bridge decode unwraps Android evaluateJavascript json string encoding`() {
        assertEquals("money:52.60", CampusPortalCardValueParser.decodeJsBridgeValue("\"money:52.60\""))
        assertEquals("", CampusPortalCardValueParser.decodeJsBridgeValue("\"\""))
        assertEquals("", CampusPortalCardValueParser.decodeJsBridgeValue(null))
        assertEquals("", CampusPortalCardValueParser.decodeJsBridgeValue("null"))
        val arrayReply = "\"[\\\"2024001\\\",\\\"1.50\\\"]\""
        assertEquals("[\"2024001\",\"1.50\"]", CampusPortalCardValueParser.decodeJsBridgeValue(arrayReply))
    }

    @Test
    fun `benbu balance enforces owner student id and never treats malformed amount as zero`() {
        val inner = "[\"2024001\",\"12.34\"]"
        val bridgeRaw = org.json.JSONObject.quote(inner)
        val ready = BenbuCampusCardProtocol.parseBalance(bridgeRaw, "2024001")
        assertEquals(BenbuCardBalanceResult.Ready(1234, "正常"), ready)

        assertEquals(BenbuCardBalanceResult.AccountMismatch, BenbuCampusCardProtocol.parseBalance(bridgeRaw, "9999999"))
        assertEquals(BenbuCardBalanceResult.NotReady, BenbuCampusCardProtocol.parseBalance(bridgeRaw, ""))
        // 空学号时不做归属匹配，状态文案标当前门户账号
        assertEquals(BenbuCardBalanceResult.Ready(1234, "当前门户账号"), BenbuCampusCardProtocol.parseBalance(bridgeRaw, null))

        val badAmount = org.json.JSONObject.quote("[\"2024001\",\"加载中\"]")
        assertEquals(BenbuCardBalanceResult.NotReady, BenbuCampusCardProtocol.parseBalance(badAmount, "2024001"))
    }

    @Test
    fun `benbu spending validates summary invariants and negative ledger entries`() {
        // today 字段与 daily[6] 不一致时必须拒绝。
        val mismatchedToday = "[2,1250,600,0,700,1250,100,200,300,50,100,0,500]"
        assertNull(BenbuCampusCardProtocol.parseSpending(mismatchedToday))

        val valid13 = "[2,1250,500,0,700,1250,100,200,300,50,100,0,500]"
        // sum = 1250? 100+200+300+50+100+0+500 = 1250, daily[6]=500 == today 500, week 700 <= 1250
        val parsed13 = BenbuCampusCardProtocol.parseSpending(valid13)
        assertEquals(1250, parsed13?.totalCents)
        assertEquals(500, parsed13?.todayCents)
        assertEquals(0, parsed13?.transactions?.size)

        val ledger = "[{\"effectdate\":\"20261231123000\",\"tranamt\":-1250,\"tranname\":\"消费\",\"mercname\":\"一食堂\"}]"
        val valid14 = valid13.dropLast(1) + ",$ledger]"
        val parsed14 = BenbuCampusCardProtocol.parseSpending(valid14)
        assertEquals(1, parsed14?.transactions?.size)
        assertEquals(-1250, parsed14?.transactions?.first()?.amountCents)
        assertEquals("一食堂", parsed14?.transactions?.first()?.merchant)

        val positiveLedger = "[{\"effectdate\":\"20261231123000\",\"tranamt\":1250,\"tranname\":\"充值\",\"mercname\":\"\"}]"
        assertNull(BenbuCampusCardProtocol.parseSpending(valid13.dropLast(1) + ",$positiveLedger]"))
        assertEquals("近一个月流水超过 500 笔", BenbuCampusCardProtocol.spendingErrorMessage("\"limit\""))
    }

    @Test
    fun `url matchers require https exact host and expected paths without suffix spoofing`() {
        assertTrue(BenbuCampusCardProtocol.isPortalHomeUrl("https://i.hit.edu.cn/portal/home/"))
        assertTrue(BenbuCampusCardProtocol.isCardDetailUrl("https://i.hit.edu.cn/portal/card/detail"))
        assertFalse(BenbuCampusCardProtocol.isCardDetailUrl("http://i.hit.edu.cn/portal/card/detail"))
        assertFalse(BenbuCampusCardProtocol.isCardDetailUrl("https://i.hit.edu.cn.evil.example/portal/card/detail"))
        assertTrue(BenbuCampusCardProtocol.isCasAuthUrl("https://ids.hit.edu.cn/authserver/login"))
        assertFalse(BenbuCampusCardProtocol.isCasAuthUrl("https://evil.example/authserver/login"))
        assertTrue(BenbuCampusCardProtocol.isAllowedWebNavigation("https://i.hit.edu.cn/portal/card/detail"))
        assertFalse(BenbuCampusCardProtocol.isAllowedWebNavigation("http://ic.lib.hit.edu.cn/"))

        assertTrue(WeihaiCampusCardProtocol.isCardPageUrl("https://hebgydxwh.mp.sinojy.cn/main"))
        assertFalse(WeihaiCampusCardProtocol.isCardPageUrl("https://sso.mp.sinojy.cn/login"))
        assertTrue(WeihaiCampusCardProtocol.isAllowedWebNavigation("https://sso.mp.sinojy.cn/commonThirdAuthorize/CAS"))
        assertFalse(WeihaiCampusCardProtocol.isAllowedWebNavigation("https://mp.sinojy.cn/"))
    }

    @Test
    fun `weihai balance poll result decodes string replies and typed states`() {
        assertEquals(WeihaiCardPollResult.Balance(1230), WeihaiCampusCardProtocol.parseBalanceResult("\"money:12.30\""))
        assertEquals(WeihaiCardPollResult.Guest, WeihaiCampusCardProtocol.parseBalanceResult("\"guest\""))
        assertEquals(WeihaiCardPollResult.Pending, WeihaiCampusCardProtocol.parseBalanceResult("pending"))
        assertEquals(WeihaiCardPollResult.AuthExpired, WeihaiCampusCardProtocol.parseBalanceResult("\"auth\""))
        assertEquals(WeihaiCardPollResult.AccountMismatch, WeihaiCampusCardProtocol.parseBalanceResult("\"mismatch\""))
        assertEquals(WeihaiCardPollResult.Failed, WeihaiCampusCardProtocol.parseBalanceResult("\"money:abc\""))

        val script = WeihaiCampusCardProtocol.balanceScript(42, "2024\"001")
        assertFalse(script.contains("__REVISION__"))
        assertFalse(script.contains("__STUDENT_LITERAL__"))
        assertTrue(script.contains("42 + ':'"))

        val sp = BenbuCampusCardProtocol.spendingScript(7, true)
        assertFalse(sp.contains("__REVISION__"))
        assertFalse(sp.contains("__LEDGER_LITERAL__"))
        assertTrue(sp.contains("id: 7"))
        assertTrue(sp.contains("const ledger = [];"))
        assertTrue(sp.contains("\\d{8}"))
    }
}
