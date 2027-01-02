package cn.limpu.hita.data.source.web.evaluation

import cn.limpu.hita.data.model.evaluation.EvaluationSubmissionPayload
import cn.limpu.hita.data.model.evaluation.EvaluationSubmitItem
import cn.limpu.hita.data.model.evaluation.EvaluationSubmitSubject
import cn.limpu.hita.data.source.web.LoopbackHttpServer
import cn.limpu.hita.data.source.web.LoopbackResponse
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.Cipher
import kotlin.math.ceil

/**
 * 评教加密 HTTP 客户端本地回环测试：真实 AES 加解密请求体、Token 轮换、错误码映射与 RSA AuthKey 验签解密。
 * 使用基于 `java.net.ServerSocket` 的回环服务器（评教允许测试夹具），不连接学校服务器。
 */
class ShenzhenTeachingEvaluationClientTest {

    private lateinit var server: LoopbackHttpServer
    private lateinit var client: ShenzhenTeachingEvaluationClient
    private lateinit var session: ShenzhenTeachingEvaluationClient.SessionState
    private val rsaKeyPair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private val routes = java.util.concurrent.ConcurrentHashMap<String, (JsonObject?) -> Pair<Int, String>>()
    private val requests = CopyOnWriteArrayList<Triple<String, JsonObject, JsonObject>>()

    @Before
    fun setUp() {
        server = LoopbackHttpServer { request ->
            try {
                val envelope = JsonParser().parse(TeachingEvaluationCrypto.decryptPayload(request.body)).asJsonObject
                val sys = envelope.getAsJsonObject("SystemParams")
                val paramsEl = envelope.get("RequestParams")
                val params: JsonObject? = paramsEl?.takeIf { it.isJsonObject }?.asJsonObject
                requests.add(Triple(request.path, envelope, sys))
                val handler = routes[request.path] ?: routes["ANY"]
                val statusAndPayload = if (handler != null) handler(params) else 200 to okEnvelope(JsonObject())
                LoopbackResponse(status = statusAndPayload.first, body = statusAndPayload.second)
            } catch (e: Exception) {
                LoopbackResponse(status = 500, body = """{"Code":-999,"Message":"bad test request"}""")
            }
        }
        val base = server.baseUrl
        client = ShenzhenTeachingEvaluationClient(
            httpClient = ShenzhenTeachingEvaluationClient.defaultHttpClient(),
            baseUrl = base,
            nowMillis = { 1_700_000_000_000L },
        )
        session = ShenzhenTeachingEvaluationClient.SessionState(
            token = "initial-token",
            user = cn.limpu.hita.data.model.evaluation.EvaluationUserContext(
                userCode = "20240001", userName = "测试学生", roleId = 8, roleName = "学生",
                departmentName = "", majorName = "", currentSemester = "2026-2027-1", universityCode = "40039",
            ),
            clientId = "abcdef0123456789abcdef0123456789",
            issuedAtMillis = 1_700_000_000_000L,
        )
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `exchange sso token posts string token and stores session token and user context`() = kotlinx.coroutines.runBlocking {
        routes["/apiservice/Login/GetUserContextByToken"] = { _ ->
            200 to okEnvelope(
                JsonObject().apply {
                    addProperty("Code", "20240001")
                    addProperty("Token", "biz-session-token-1")
                    addProperty("Name", "测试学生")
                    addProperty("RoleID", 8)
                    addProperty("CurrentSemester", "2026-2027-1")
                    addProperty("UniversityCode", "40039")
                },
                valueOverride = null,
            )
        }
        routes["/apiservice/University/GetCurrentUniversityInfo"] = {
            200 to okEnvelope("""{"ShowIgnoreOnFinal":false}""", stringValue = true)
        }

        val exchanged = client.exchangeSsoToken("sso%20token+raw")
        assertEquals("biz-session-token-1", exchanged.token)
        assertEquals("20240001", exchanged.user.userCode)
        assertEquals("2026-2027-1", exchanged.user.currentSemester)
        assertEquals(false, exchanged.showsIgnoreOnFinal)

        val sys = requests.first { it.first == "/apiservice/Login/GetUserContextByToken" }.third
        assertEquals("apiservice", sys.get("SERVICE_TYPE").asString)
        assertEquals("Login/GetUserContextByToken", sys.get("ApiName").asString)
        val ssoEnvelope = requests.first { it.first == "/apiservice/Login/GetUserContextByToken" }.second
        assertEquals("sso%20token%2Braw", ssoEnvelope.get("RequestParams").asString)
    }

    @Test
    fun `submit answer uses encrypted authKey that rsa-decrypts to detail and person code`() = kotlinx.coroutines.runBlocking {
        val pub = rsaKeyPair.public as RSAPublicKey
        routes["/apiservice/Login/GetPublicKey"] = {
            200 to okEnvelope(
                JsonObject().apply {
                    addProperty("PublicKey", pub.publicExponent.toString(16))
                    addProperty("PublicValue", pub.modulus.toString(16))
                },
            )
        }
        routes["/service/apis.do"] = { _ -> 200 to okEnvelope(JsonObject()) }

        val payload = EvaluationSubmissionPayload(
            detailId = 777, questionnaireId = 21, taskId = 5, questionnaireType = "Final",
            version = 3, semester = "2026-2027-1", totalAnsweredSecond = 12, isChange = false,
            evaluateReason = "低分改进理由",
            subjects = listOf(EvaluationSubmitSubject(101, listOf(EvaluationSubmitItem(optionId = 5, itemScore = 15)))),
        )
        client.submitAnswer(session, payload)

        val submitReq = requests.firstOrNull {
            it.third.get("ApiName")?.asString == "Mycos.JP.Questionnaire.SaveAnswer"
        }
        assertNotNull(submitReq)
        val reqParams = submitReq!!.second.getAsJsonObject("RequestParams")
        val authHex = reqParams.get("AuthKey").asString
        assertEquals("777&20240001", rsaDecryptHexBlocks(authHex))
        assertEquals(777, reqParams.get("DetailId").asInt)
        assertEquals("21", reqParams.get("QuestionnaireId").asString)
        val qt = JsonParser().parse(reqParams.get("QTResultValue").asString).asJsonObject
        assertEquals("低分改进理由", qt.get("EvaluateReason").asString)
        val subjects = reqParams.getAsJsonArray("Subjects")
        assertEquals(101, subjects[0].asJsonObject.get("SubjectId").asInt)
        assertEquals(15, subjects[0].asJsonObject.getAsJsonArray("SubjectItems")[0].asJsonObject.get("ItemScore").asInt)
        assertEquals("initial-token", session.token)
    }

    @Test
    fun `refreshed token in response updates session token for subsequent calls`() = kotlinx.coroutines.runBlocking {
        routes["/service/apis.do"] = { params ->
            val status = params?.get("Status")?.asString
            val items = if (status == "UnFinished") {
                com.google.gson.JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("TaskId", 9)
                        addProperty("QuestionnaireName", "测试任务")
                        addProperty("TaskStatus", 1)
                    })
                }
            } else com.google.gson.JsonArray()
            200 to okEnvelope(
                JsonObject().apply { add("Items", items) },
                tokenInEnvelope = "rotated-token-99",
            )
        }
        // 第一轮结束后 session.token 已轮换；再跑一轮，确认新发出的每个请求 SystemParams.Token 都是新值。
        val firstTasks = client.fetchTasks(session)
        assertEquals(listOf(9), firstTasks.map { it.id })
        assertEquals("rotated-token-99", session.token)

        requests.clear()
        client.fetchTasks(session)
        assertTrue(requests.size >= 2)
        assertTrue(requests.all { it.third.get("Token").asString == "rotated-token-99" })
    }

    @Test
    fun `business error codes map to typed exceptions`() = kotlinx.coroutines.runBlocking {
        routes["/apiservice/Login/GetPublicKey"] = {
            200 to """{"Code":-3,"Message":"token expired"}"""
        }
        try {
            client.submitAnswer(
                session,
                EvaluationSubmissionPayload(1, 1, 1, "Final", 1, "2026-2027-1", 1, false, null, emptyList()),
            )
            fail("Expected SESSION_EXPIRED exception")
        } catch (e: TeachingEvaluationApiException) {
            assertEquals(TeachingEvaluationApiException.Kind.SESSION_EXPIRED, e.kind)
        }

        routes["/apiservice/Login/GetPublicKey"] = {
            200 to """{"Code":-4,"Message":"forbidden"}"""
        }
        try {
            client.submitAnswer(
                session,
                EvaluationSubmissionPayload(1, 1, 1, "Final", 1, "2026-2027-1", 1, false, null, emptyList()),
            )
            fail("Expected NO_PERMISSION exception")
        } catch (e: TeachingEvaluationApiException) {
            assertEquals(TeachingEvaluationApiException.Kind.NO_PERMISSION, e.kind)
        }
    }

    private fun rsaDecryptHexBlocks(authHex: String): String {
        val blockSize = (rsaKeyPair.public as RSAPublicKey).modulus.bitLength().let { (it + 7) / 8 }
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.DECRYPT_MODE, rsaKeyPair.private)
        return authHex.split(" ").map { hexBlock ->
            val raw = BigInteger(hexBlock, 16).toByteArray()
            val unsigned = if (raw.size > blockSize && raw[0].toInt() == 0) raw.copyOfRange(1, raw.size) else raw
            val padded = ByteArray(blockSize - unsigned.size) + unsigned
            String(cipher.doFinal(padded), StandardCharsets.UTF_8)
        }.joinToString("")
    }

    private fun okEnvelope(
        value: Any,
        tokenInEnvelope: String? = null,
        stringValue: Boolean = false,
        valueOverride: String? = null,
    ): String {
        val obj = JsonObject()
        obj.addProperty("Code", 0)
        obj.addProperty("Success", true)
        tokenInEnvelope?.let { obj.addProperty("Token", it) }
        when {
            stringValue && value is String -> obj.addProperty("Value", value)
            value is JsonObject -> obj.add("Value", value)
            else -> obj.add("Value", JsonParser().parse(value.toString()))
        }
        return obj.toString()
    }
}
