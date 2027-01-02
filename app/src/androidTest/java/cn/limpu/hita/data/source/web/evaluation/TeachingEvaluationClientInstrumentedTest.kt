package cn.limpu.hita.data.source.web.evaluation

import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.model.evaluation.EvaluationAnswerDraft
import cn.limpu.hita.data.model.evaluation.EvaluationQuestionKind
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import javax.crypto.Cipher

/**
 * 设备端评教协议全链路仪器测试：MockWebServer 在模拟器本地收到加密请求后 AES 解密、
 * 校验 SystemParams 与 RSA AuthKey（用私钥解密），按 ApiName 返回合成回包。
 */
@RunWith(AndroidJUnit4::class)
class TeachingEvaluationClientInstrumentedTest {

    private lateinit var server: MockWebServer
    private lateinit var client: ShenzhenTeachingEvaluationClient
    private val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private var currentToken = "tok-initial"
    private var draftSaved = false
    private var lastSavedSubjects: JsonArray? = null
    private var answerSubmitted = false
    private var skippedDetailId: Int? = null
    private val seenApiNames = mutableListOf<String>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val rawBody = request.body.readUtf8()
                val envelope = JsonParser().parse(TeachingEvaluationCrypto.decryptPayload(rawBody)).asJsonObject
                val sys = envelope.getAsJsonObject("SystemParams")
                val apiName = sys.get("ApiName").asString
                synchronized(seenApiNames) { seenApiNames.add(apiName) }
                val reqParams = envelope.get("RequestParams")

                // 登录换 Token 之前允许空 Token，登录之后除公开公钥接口外必须带当前 Token。
                val tokenInReq = sys.get("Token").asString
                val validToken = if (apiName == "Login/GetUserContextByToken") true else tokenInReq == currentToken
                if (!validToken) {
                    return jsonResponse(200, """{"Code":-3,"Message":"token mismatch"}""")
                }
                val responseBody = when (apiName) {
                    "Login/GetUserContextByToken" -> {
                        assertEquals("encoded-sso-token", reqParams.asString)
                        currentToken = "tok-exchanged"
                        okValue(
                            JsonObject().apply {
                                addProperty("Code", "20240001")
                                addProperty("Token", currentToken)
                                addProperty("Name", "合成学生")
                                addProperty("RoleID", 8)
                                addProperty("CurrentSemester", "2026-2027-1")
                                addProperty("UniversityCode", "40039")
                            },
                        )
                    }
                    "University/GetCurrentUniversityInfo" ->
                        okValue(JsonObject().apply { addProperty("AddtionalParams", """{"ShowIgnoreOnFinal":true}""") })
                    "Mycos.JP.MyTask.MyTask.GetMyTaskItemByAnswerStatus" -> {
                        val status = reqParams?.asJsonObject?.get("Status")?.asString
                        val items = JsonArray()
                        if (status == "UnFinished") {
                            items.add(
                                JsonObject().apply {
                                    addProperty("TaskId", 11)
                                    addProperty("QuestionnaireName", "合成期末评教任务")
                                    addProperty("Semester", "2026-2027-1")
                                    addProperty("EvaType", 1)
                                    addProperty("EvaCode", "Final")
                                    addProperty("EvaTypeName", "期末评价")
                                    addProperty("AnsweredCount", if (answerSubmitted) 1 else 0)
                                    addProperty("TotalAnswerCount", 1)
                                    addProperty("TaskStatus", 1)
                                    addProperty("QuestionnaireId", 21)
                                    addProperty("StartTime", "2026-12-25 08:00:00")
                                    addProperty("EndTime", "2027-01-10 23:59:59")
                                },
                            )
                        }
                        okValue(JsonObject().apply { add("Items", items) }, tokenInEnvelope = currentToken)
                    }
                    "FinalTaskAndQuestionnaire/FindAsync" -> okValue(
                        JsonObject().apply {
                            addProperty("HasSubmitConfirmText", false)
                            addProperty("SubmitConfirmDuration", 3)
                        },
                    )
                    "FinalMyTask/GetMyTaskItemDetailAsync" -> okValue(
                        JsonObject().apply { add("Items", if (!answerSubmitted) JsonArray().apply { add(courseRow()) } else JsonArray()) },
                    )
                    "FinalMyTask/GetMyTaskItemDetailHadAnswerAsync" -> okValue(
                        JsonObject().apply { add("Items", if (answerSubmitted) JsonArray().apply { add(courseRow()) } else JsonArray()) },
                    )
                    "FinalTaskAndQuestionnaire/GetFinalQuestionnaireHeaderAsync" -> okValue(
                        JsonObject().apply {
                            addProperty("Version", 7)
                            addProperty("MaxScore", 20)
                            add("CourseList", JsonArray().apply {
                                add(JsonObject().apply {
                                    addProperty("CourseCode", "CS9001")
                                    addProperty("CourseName", "合成操作系统")
                                    add("TeacherList", JsonArray().apply {
                                        add(JsonObject().apply {
                                            addProperty("DetailId", 501)
                                            addProperty("ClassCode", "CL-1")
                                            addProperty("TeacherCode", "T-001")
                                            addProperty("TeacherName", "合成教师")
                                            // 客户端按协议只在 answerStatus==0 且任务进行中拉服务端草稿
                                            addProperty("AnswerStatus", if (answerSubmitted) 2 else 0)
                                            addProperty("Id", 21)
                                            addProperty("TypeCode", "Final")
                                        })
                                    })
                                })
                            })
                        },
                    )
                    "FinalTaskAndQuestionnaire/GetFinalQuestionnaireAsync" -> okValue(questionnaireJson())
                    "public/textTag/GetTextTagList" -> okValue(tagJson())
                    "Login/GetPublicKey" -> {
                        val pub = keyPair.public as RSAPublicKey
                        okValue(
                            JsonObject().apply {
                                addProperty("PublicKey", pub.publicExponent.toString(16))
                                addProperty("PublicValue", pub.modulus.toString(16))
                            },
                        )
                    }
                    "Mycos.JP.Questionnaire.SaveDraftAnswer" -> {
                        val obj = reqParams!!.asJsonObject
                        assertAuthKey(obj)
                        lastSavedSubjects = obj.getAsJsonArray("Subjects")
                        draftSaved = true
                        okValue(JsonObject())
                    }
                    "Mycos.JP.Questionnaire.GetQuestionnaireDraftAnswer" -> {
                        val items = JsonArray()
                        for (subEl in (lastSavedSubjects ?: JsonArray())) {
                            val sub = subEl.asJsonObject
                            val answers = JsonArray()
                            for (itEl in sub.getAsJsonArray("SubjectItems")) {
                                val src = itEl.asJsonObject
                                val dst = JsonObject()
                                dst.add("OptionId", src.get("OptionId"))
                                src.get("ItemScore")?.let { dst.add("ItemScore", it) }
                                src.get("ItemValue")?.let { dst.add("ItemValue", it) }
                                answers.add(dst)
                            }
                            items.add(JsonObject().apply {
                                addProperty("Id", sub.get("SubjectId").asInt)
                                add("ItemAnswers", answers)
                            })
                        }
                        okValue(JsonObject().apply {
                            addProperty("AnswerStatus", 0)
                            add("Items", items)
                        })
                    }
                    "Mycos.JP.Questionnaire.SaveAnswer" -> {
                        val obj = reqParams!!.asJsonObject
                        assertAuthKey(obj)
                        answerSubmitted = true
                        draftSaved = false
                        okValue(JsonObject())
                    }
                    "Mycos.JP.Questionnaire.SkipFinalQuestionnaire" -> {
                        skippedDetailId = reqParams!!.asJsonObject.get("DetailId").asInt
                        okValue(JsonObject())
                    }
                    else -> """{"Code":404,"Message":"unhandled $apiName"}"""
                }
                return jsonResponse(200, responseBody)
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        client = ShenzhenTeachingEvaluationClient(
            httpClient = ShenzhenTeachingEvaluationClient.defaultHttpClient(),
            baseUrl = server.url("/").toString().trimEnd('/'),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun fullEvaluationFlowLoginTasksBundleDraftSubmitIgnoreAndExpiry() = runBlocking {
        val session = client.exchangeSsoToken("encoded-sso-token")
        assertEquals("tok-exchanged", session.token)
        assertEquals("20240001", session.user.userCode)
        assertTrue(session.showsIgnoreOnFinal)

        val tasks = client.fetchTasks(session)
        assertEquals(1, tasks.size)
        assertEquals(11, tasks.single().id)

        val coursesBundle = client.fetchTaskCourses(session, tasks.single())
        assertEquals(1, coursesBundle.courses.size)
        val course = coursesBundle.courses.single()
        assertEquals("CS9001", course.courseCode)

        val bundle1 = client.fetchCourseBundle(session, tasks.single(), course)
        assertEquals(1, bundle1.teachers.size)
        assertEquals(501, bundle1.teachers.single().detailId)
        assertTrue(bundle1.draftsByDetailId.isEmpty())
        val q = bundle1.questionnaire
        assertEquals("Final", q.typeCode)
        assertTrue(q.questions.isNotEmpty())
        assertEquals(1, bundle1.tagGroups.size)
        assertEquals("内容充实", bundle1.tagGroups.single().positiveTags.single().name)

        // 用真实草稿构造提交载荷并保存草稿
        val draftWithAnswer = EvaluationAnswerDraft(
            scores = q.questions.filter { it.kind is EvaluationQuestionKind.ScoreInput }.associate { it.id to 18 },
            texts = q.questions.filter { it.kind is EvaluationQuestionKind.TextInput }.associate { it.id to "课堂收获很大" },
        )
        val draftPayload = TeachingEvaluationRules.buildSubmissionPayload(
            draftWithAnswer, 501, tasks.single(), q, elapsedSeconds = 30, isChange = false,
        )
        client.saveDraft(session, draftPayload)
        assertTrue(draftSaved)

        // 重新拉取课程问卷可恢复服务端草稿
        val bundle2 = client.fetchCourseBundle(session, tasks.single(), course)
        assertEquals("课堂收获很大", bundle2.draftsByDetailId[501]?.texts?.values?.firstOrNull())

        // 提交答案
        client.submitAnswer(session, draftPayload)
        assertTrue(answerSubmitted)
        assertFalse(draftSaved)

        // 忽略另一个教师 detailId
        client.ignoreTeacher(session, 999, 21, "Final", q.version, tasks.single().semester)
        assertEquals(999, skippedDetailId)

        // 会话过期码触发类型化异常
        currentToken = "server-invalidated"
        try {
            client.fetchTasks(session)
            fail("应抛出 SESSION_EXPIRED 异常")
        } catch (e: TeachingEvaluationApiException) {
            assertEquals(TeachingEvaluationApiException.Kind.SESSION_EXPIRED, e.kind)
        }
    }

    private fun assertAuthKey(obj: JsonObject) {
        val authHex = obj.get("AuthKey").asString
        val blockSize = (keyPair.public as RSAPublicKey).modulus.bitLength().let { (it + 7) / 8 }
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.DECRYPT_MODE, keyPair.private)
        val decrypted = authHex.split(" ").joinToString("") { hex ->
            val raw = java.math.BigInteger(hex, 16).toByteArray()
            val unsigned = if (raw.size > blockSize && raw[0].toInt() == 0) raw.copyOfRange(1, raw.size) else raw
            val padded = ByteArray(blockSize - unsigned.size) + unsigned
            String(cipher.doFinal(padded), StandardCharsets.UTF_8)
        }
        assertEquals("501&20240001", decrypted)
        assertEquals(501, obj.get("DetailId").asInt)
    }

    private fun courseRow() = JsonObject().apply {
        addProperty("CourseCode", "CS9001")
        addProperty("CourseName", "合成操作系统")
        addProperty("ClassCode", "CL-1")
        addProperty("ClassNo", "合成操作系统01班")
        addProperty("TeacherNames", "合成教师")
        addProperty("Semester", "2026-2027-1")
        addProperty("QuestionnaireId", 21)
        addProperty("QuestionnaireName", "本科生理论课评价")
        addProperty("Status", if (answerSubmitted) 2 else if (draftSaved) 1 else 0)
        addProperty("TaskStatus", 1)
        addProperty("EndTime", "2027-01-10 23:59:59")
    }

    private fun questionnaireJson() = JsonObject().apply {
        addProperty("Id", 21)
        addProperty("Name", "本科生理论课评价")
        addProperty("Type", "Final")
        addProperty("Version", 7)
        addProperty("IsScore", 1)
        addProperty("IsFullMark", 1)
        add("Props", JsonObject().apply {
            addProperty("TopDesc", "<p>请认真填写</p>")
            addProperty("FinishDesc", "感谢参与")
        })
        add("Items", JsonArray().apply {
            add(JsonObject().apply {
                addProperty("Id", 601)
                addProperty("SubjectType", 7)
                addProperty("Title", "教师责任心强")
                addProperty("Score", 20)
                add("Props", JsonObject().apply {
                    add("CustomAttr", JsonObject().apply {
                        addProperty("IsAllowNull", false)
                        addProperty("IsSetScore", true)
                        add("DataOptions", JsonObject().apply {
                            addProperty("MinValue", 0)
                            addProperty("MaxValue", 20)
                        })
                    })
                })
            })
            add(JsonObject().apply {
                addProperty("Id", 602)
                addProperty("SubjectType", 4)
                addProperty("Title", "课程建议")
                add("Props", JsonObject().apply {
                    add("CustomAttr", JsonObject().apply {
                        addProperty("IsAllowNull", true)
                        add("DataOptions", JsonObject().apply {
                            addProperty("HasPositiveTag", true)
                            addProperty("HasNegativeTag", false)
                        })
                    })
                    add("Items", JsonObject().apply {
                        add("Options", JsonArray().apply {
                            add(JsonObject().apply { addProperty("Id", 9); addProperty("Title", "建议输入"); addProperty("SortNumber", 1) })
                        })
                    })
                })
            })
        })
    }

    private fun tagJson() = JsonArray().apply {
        add(JsonObject().apply {
            addProperty("SubTypeName", "课程内容")
            addProperty("SubTypeSort", 1)
            add("Data", JsonObject().apply {
                add("PositiveTagList", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("TextTagName", "内容充实")
                        addProperty("TextTagSort", 1)
                        addProperty("RestrictTagName", "")
                    })
                })
                add("NegativeTagList", JsonArray())
            })
        })
    }

    private fun okValue(value: com.google.gson.JsonElement, tokenInEnvelope: String? = null): String {
        val obj = JsonObject()
        obj.addProperty("Code", 0)
        obj.addProperty("Success", true)
        if (tokenInEnvelope != null) obj.addProperty("Token", tokenInEnvelope)
        obj.add("Value", value)
        return obj.toString()
    }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json; charset=utf-8").setBody(body)
}
