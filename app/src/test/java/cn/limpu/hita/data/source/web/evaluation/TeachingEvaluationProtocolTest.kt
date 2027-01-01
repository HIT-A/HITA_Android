package cn.limpu.hita.data.source.web.evaluation

import cn.limpu.hita.data.model.evaluation.EvaluationAnswerDraft
import cn.limpu.hita.data.model.evaluation.EvaluationQuestionKind
import cn.limpu.hita.data.model.evaluation.EvaluationTagMode
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.util.Base64
import javax.crypto.Cipher

/** 评教加密、题型规则、问卷解析与 URL token 提取的纯 JVM 测试。 */
class TeachingEvaluationProtocolTest {

    @Test
    fun `aes payload roundtrip restores original json without salt suffix`() {
        val json = """{"SystemParams":{"Token":"abc"},"RequestParams":{"text":"课程很好，建议增加案例"}}"""
        val encrypted = TeachingEvaluationCrypto.encryptPayload(json)
        assertFalse(encrypted.contains("课程"))
        assertEquals(json, TeachingEvaluationCrypto.decryptPayload(encrypted))
    }

    @Test
    fun `rsa auth key encrypts detail and person code chunks matching MyCOS hex format`() {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val modulusHex = keyPair.public.let { (it as java.security.interfaces.RSAPublicKey).modulus.toString(16) }
        val exponentHex = keyPair.public.let { (it as java.security.interfaces.RSAPublicKey).publicExponent.toString(16) }

        val plain = "383266&2024311001"
        val authHex = TeachingEvaluationCrypto.rsaEncryptHex(plain, exponentHex, modulusHex)
        assertTrue(authHex.matches(Regex("[0-9a-f]+")))
        val decryptedBlock = BigIntHexDecoder.decryptFirstBlock(authHex, keyPair)
        assertEquals(plain, decryptedBlock)
    }

    @Test
    fun `sso token encoding mirrors encodeURIComponent of decoded token`() {
        assertEquals("abc%20def%2Bghi", TeachingEvaluationCrypto.encodeSSOTokenForUserContext("abc%20def+ghi"))
        assertEquals("token123", TeachingEvaluationCrypto.encodeSSOTokenForUserContext("token123"))
    }

    @Test
    fun `ss o token extraction reads fragment or query only on mycos host`() {
        assertEquals(
            "ssoToken123",
            ShenzhenTeachingEvaluationParser.extractSSOToken("https://hitsz.mycospxk.com/index.html?v=4.9.0/#/user/init?token=ssoToken123"),
        )
        assertEquals("qToken", ShenzhenTeachingEvaluationParser.extractSSOToken("https://hitsz.mycospxk.com/index.html?token=qToken"))
        assertNull(ShenzhenTeachingEvaluationParser.extractSSOToken("https://evil.example/index.html?token=x"))
        assertTrue(ShenzhenTeachingEvaluationParser.matchesAuthenticatedUrl("https://hitsz.mycospxk.com/index.html?v=4.9.0"))
        assertFalse(ShenzhenTeachingEvaluationParser.matchesAuthenticatedUrl("https://hitsz.mycospxk.com/DealSSO.ashx/?universitycode=40039_1"))
    }

    @Test
    fun `questionnaire parser maps subject types position order and logic rules`() {
        val qJson = """
        {
          "Id": 21, "Name": "测试理论课问卷", "Type": "Final", "Version": 71,
          "IsScore": 1, "IsFullMark": 0, "IsChoosableSameIndex": 1,
          "Props": {"TopDesc": "<p>欢迎</p>", "FinishDesc": "感谢"},
          "PositionOrder": [101, 102, 103, 104, 105, 106],
          "ReasonSetting": "{\"MinScore\":70,\"MinInclude\":true,\"MaxScore\":100,\"MaxInclude\":false,\"MaxTxtNum\":15,\"IsSetTxtNum\":true}",
          "Items": [
            {"Id": 104, "SubjectType": 7, "Score": 20, "IsSetScore": true, "CustomAttr": {"IsAllowNull": false, "DataOptions": {"MinValue": 0, "MaxValue": 20, "MinTextNumber": 0}}, "Title": "责任", "Props": {"CustomAttr": {"IsAllowNull": false, "DataOptions": {"MinValue": 0, "MaxValue": 20}}}},
            {"Id": 101, "SubjectType": 1, "Title": "<b>师德</b>", "Props": {"Items": {"Options": [{"Id": 1, "Title": "是", "SortNumber": 1, "BandScore": 0}, {"Id": 2, "Title": "否", "SortNumber": 2, "BandScore": 0}], "Logics": [{"SourceItemId": 2, "TargetSubjectId": 102}]}, "CustomAttr": {"IsAllowNull": false}}},
            {"Id": 102, "SubjectType": 4, "Title": "问题描述", "Props": {"Items": {"Options": [{"Id": 9, "Title": "填", "SortNumber": 1}]}, "CustomAttr": {"IsAllowNull": false, "DataOptions": {"MinTextNumber": 5}}}},
            {"Id": 103, "SubjectType": 2, "Title": "多选", "Props": {"Items": {"Options": [{"Id": 3, "Title": "A", "SortNumber": 1}, {"Id": 4, "Title": "全不选", "SortNumber": 2, "IsExclusive": true}]}, "CustomAttr": {"IsAllowNull": false, "DataOptions": {"MinAnswerNumber": 1, "MaxAnswerNumber": 2}}}},
            {"Id": 105, "SubjectType": 9, "Title": "说明文字", "Props": {}},
            {"Id": 106, "SubjectType": 1, "IsNotShow": true, "Title": "隐藏题", "Props": {}}
          ]
        }
        """.trimIndent()

        val q = ShenzhenTeachingEvaluationParser.parseQuestionnaire(
            JsonParser().parse(qJson), 21, "fallback", "Final", 1, null, 100,
        )
        assertEquals(5, q.questions.size)
        assertEquals(listOf(101, 102, 103, 104, 105), q.questions.map { it.id })
        assertEquals("师德", q.questions.first().title)
        assertTrue(q.questions[0].isRequired)
        assertFalse(q.questions[4].isRequired)
        val textKind = q.questions[1].kind as EvaluationQuestionKind.TextInput
        assertEquals(5, textKind.minTextLength)
        assertEquals("请具体描述情况", textKind.placeholder)
        assertTrue(textKind.isVetoFollowUp)
        val multiKind = q.questions[2].kind as EvaluationQuestionKind.MultiChoice
        assertTrue(multiKind.options[1].isExclusive)
        assertFalse(q.isFullMarkAllowed)
        assertEquals(70.0, q.reasonSetting!!.minScore, 0.0)
        assertTrue(q.reasonSetting.isSetTxtNum)
        assertEquals(15, q.reasonSetting.maxTxtNum)
    }

    @Test
    fun `rules handle logic visibility required checks multi exclusive tags and score thresholds`() {
        val q = buildTestQuestionnaire()
        val empty = EvaluationAnswerDraft()
        // 未选源单选选项 13 时隐藏题 202 不显示；可见必答为 201 和 204，202 不计入缺失
        assertEquals(listOf(201, 203, 204), TeachingEvaluationRules.visibleQuestions(q, empty).map { it.id })
        assertFalse(TeachingEvaluationRules.visibleQuestions(q, empty).any { it.id == 202 })
        assertEquals(listOf(201, 204), TeachingEvaluationRules.missingRequiredQuestionIds(q, empty))

        val withReveal = empty.copy(selectedOptions = mapOf(201 to 13))
        assertTrue(TeachingEvaluationRules.visibleQuestions(q, withReveal).any { it.id == 202 })
        assertEquals(listOf(202, 204), TeachingEvaluationRules.missingRequiredQuestionIds(q, withReveal))

        // 多选互斥：选互斥项清空其他，再选普通项移除互斥项
        val multiKind = q.questions.first { it.id == 203 }.kind as EvaluationQuestionKind.MultiChoice
        val (s1, _) = TeachingEvaluationRules.toggleMultiOption(multiKind, 31, setOf(30))
        assertEquals(setOf(31), s1)
        val (s2, _) = TeachingEvaluationRules.toggleMultiOption(multiKind, 30, s1)
        assertEquals(setOf(30), s2)

        // 标签互斥与文本插入/移除
        val tags = listOf(
            cn.limpu.hita.data.model.evaluation.EvaluationTagGroup(
                "课程内容", 1,
                positiveTags = listOf(cn.limpu.hita.data.model.evaluation.EvaluationTagItem("内容充实", 1, setOf("内容枯燥"))),
                negativeTags = listOf(cn.limpu.hita.data.model.evaluation.EvaluationTagItem("内容枯燥", 1, emptySet())),
            ),
        )
        val (d1, e1) = TeachingEvaluationRules.toggleTagInDraft(EvaluationAnswerDraft(), 205, "内容充实", EvaluationTagMode.POSITIVE, tags)
        assertEquals(null, e1)
        assertEquals("内容充实", d1.texts[205])
        val (d2, e2) = TeachingEvaluationRules.toggleTagInDraft(d1, 205, "内容枯燥", EvaluationTagMode.NEGATIVE, tags)
        assertNotNull(e2)
        assertEquals(d1, d2)
        val (d3, _) = TeachingEvaluationRules.toggleTagInDraft(d1, 205, "内容充实", EvaluationTagMode.POSITIVE, tags)
        assertEquals("", d3.texts[205])

        // 满分禁止：201 选 11(10分)、204 选 21(5分)，总分 15 等于 maxScore 15 且 isFullMarkAllowed=false
        val fullDraft = EvaluationAnswerDraft(selectedOptions = mapOf(201 to 11, 204 to 21))
        assertEquals(15, q.maxScore)
        val fullRes = TeachingEvaluationRules.validateForSubmit(q, fullDraft)
        assertTrue(fullRes is TeachingEvaluationRules.ValidationResult.Invalid)
        assertEquals("不允许提交满分评价，请认真作答！", (fullRes as TeachingEvaluationRules.ValidationResult.Invalid).message)

        // 低分理由阈值：201 选 13(2分)，阈值 50 分及以下，isSetTxtNum=true -> 最少 15 字
        val lowQ = q.copy(
            isFullMarkAllowed = true,
            maxScore = 15,
            reasonSetting = cn.limpu.hita.data.model.evaluation.EvaluationReasonSetting(50.0, true, 100.0, false, 15, true),
        )
        val lowRes = TeachingEvaluationRules.validateForSubmit(
            lowQ,
            EvaluationAnswerDraft(
                selectedOptions = mapOf(201 to 13, 204 to 21),
                texts = mapOf(202 to "低分补充说明"),
            ),
        )
        assertTrue(lowRes is TeachingEvaluationRules.ValidationResult.NeedsReason)
        assertEquals(15, (lowRes as TeachingEvaluationRules.ValidationResult.NeedsReason).minRequiredChars)

        // 提交载荷只包含可见题且文本带 defaultOptionId
        val payload = TeachingEvaluationRules.buildSubmissionPayload(
            draft = withReveal.copy(texts = mapOf(202 to "存在问题")),
            detailId = 99, task = sampleTask(), questionnaire = q, elapsedSeconds = 0, isChange = false,
        )
        assertEquals(1, payload.totalAnsweredSecond)
        assertEquals(listOf(201, 202), payload.subjects.map { it.subjectId })
        assertEquals("存在问题", payload.subjects[1].items.single().itemValue)
        assertEquals(9, payload.subjects[1].items.single().optionId)
    }

    @Test
    fun `same option index check rejects uniform answers when disabled`() {
        val q = buildTestQuestionnaire().copy(isSameOptionIndexAllowed = false, isScore = false)
        // 两题单选均选第一个选项（index 0）
        val uniform = EvaluationAnswerDraft(selectedOptions = mapOf(201 to 11, 204 to 21))
        val res = TeachingEvaluationRules.validateForSubmit(q, uniform)
        assertTrue(res is TeachingEvaluationRules.ValidationResult.Invalid)
        assertEquals("您全部选择的相同选项，请认真作答。", (res as TeachingEvaluationRules.ValidationResult.Invalid).message)
    }

    private object BigIntHexDecoder {
        fun decryptFirstBlock(authHex: String, keyPair: java.security.KeyPair): String {
            val blockSize = (keyPair.public as java.security.interfaces.RSAPublicKey).modulus.bitLength().let { (it + 7) / 8 }
            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            cipher.init(Cipher.DECRYPT_MODE, keyPair.private)
            val hex = authHex.split(" ").first()
            val big = java.math.BigInteger(hex, 16)
            val raw = big.toByteArray()
            val unsigned = if (raw.size > blockSize && raw[0].toInt() == 0) raw.copyOfRange(1, raw.size) else raw
            val padded = ByteArray(blockSize - unsigned.size) + unsigned
            return String(cipher.doFinal(padded), Charsets.UTF_8)
        }
    }

    private fun sampleTask() = cn.limpu.hita.data.model.evaluation.EvaluationTask(
        id = 5, name = "期末评价", semester = "2026-2027-1", evaType = 1, evaCode = "Final", evaTypeName = "期末评价",
        answeredCount = 0, totalAnswerCount = 1, startTime = "", endTime = "", taskStatus = 1,
        isAnonymous = true, isCanModify = false, questionnaireId = 21, ownerName = "",
    )

    private fun buildTestQuestionnaire(): cn.limpu.hita.data.model.evaluation.EvaluationQuestionnaire {
        val json = """
        {
          "Id": 21, "Name": "测试", "Type": "Final", "Version": 2, "IsScore": 1, "IsFullMark": 0, "IsChoosableSameIndex": 1,
          "Props": {"TopDesc": "", "FinishDesc": "ok"},
          "Items": [
            {"Id": 201, "SubjectType": 1, "Score": 10, "Title": "单选一", "Props": {"CustomAttr": {"IsAllowNull": false}, "Items": {"Options": [{"Id": 11, "Title": "优", "SortNumber": 1, "BandScore": 10}, {"Id": 12, "Title": "良", "SortNumber": 2, "BandScore": 8}, {"Id": 13, "Title": "差", "SortNumber": 3, "BandScore": 2}]}}},
            {"Id": 202, "SubjectType": 4, "Title": "补充", "Props": {"CustomAttr": {"IsAllowNull": false, "DataOptions": {"MinTextNumber": 1}}, "Items": {"Options": [{"Id": 9, "Title": "答", "SortNumber": 1}]}}},
            {"Id": 203, "SubjectType": 2, "Title": "多选", "Props": {"CustomAttr": {"IsAllowNull": true, "DataOptions": {"MaxAnswerNumber": 2}}, "Items": {"Options": [{"Id": 30, "Title": "A"}, {"Id": 31, "Title": "无", "IsExclusive": true}]}}},
            {"Id": 204, "SubjectType": 1, "Score": 5, "Title": "单选二", "Props": {"CustomAttr": {"IsAllowNull": false}, "Items": {"Options": [{"Id": 21, "Title": "一", "SortNumber": 1, "BandScore": 5}, {"Id": 22, "Title": "二", "SortNumber": 2, "BandScore": 3}]}}}
          ]
        }
        """.trimIndent()
        // 201 的逻辑需要手动挂在选项 13（差）上揭示 202，这里构造后用 SingleChoice 替换挂 logic
        val parsed = ShenzhenTeachingEvaluationParser.parseQuestionnaire(JsonParser().parse(json), 21, "t", "Final", 2, null, 100)
        val qs = parsed.questions.map { qu ->
            if (qu.id == 201) {
                val k = qu.kind as EvaluationQuestionKind.SingleChoice
                qu.copy(kind = k.copy(logics = listOf(cn.limpu.hita.data.model.evaluation.EvaluationLogicRule(13, 202))))
            } else qu
        }
        return parsed.copy(questions = qs)
    }
}
