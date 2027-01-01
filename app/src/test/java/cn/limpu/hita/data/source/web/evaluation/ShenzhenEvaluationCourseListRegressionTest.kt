package cn.limpu.hita.data.source.web.evaluation

import cn.limpu.hita.data.model.evaluation.EvaluationTask
import cn.limpu.hita.data.model.evaluation.EvaluationUserContext
import cn.limpu.hita.data.source.web.LoopbackHttpServer
import cn.limpu.hita.data.source.web.LoopbackResponse
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 真机反馈回归测试：「期末只显示软构一门，其他课程不见了」。
 * 根因：把已完成未截止（TaskStatus=2）的任务当成已结束分组传 StatusNew=2，
 * 导致已评/未评明细接口查不到数据后回退到问卷 Header 伪造出第一门课程。
 * 这里走真实 AES 加密请求与 JSON 响应解析验证客户端发出的 StatusNew 与课程合并结果。
 */
class ShenzhenEvaluationCourseListRegressionTest {

    private lateinit var server: LoopbackHttpServer
    private lateinit var client: ShenzhenTeachingEvaluationClient
    private lateinit var session: ShenzhenTeachingEvaluationClient.SessionState

    private val detailRequests = CopyOnWriteArrayList<Pair<String, JsonObject>>()
    private val headerFallbackRequests = CopyOnWriteArrayList<String>()

    @Volatile private var failBothDetailEndpoints: Boolean = false
    @Volatile private var finalPendingValue: String = """{"TotalCount":0,"Items":[]}"""
    @Volatile private var finalAnsweredValue: String = """{"TotalCount":0,"Items":[]}"""
    @Volatile private var middlePendingValue: String = """{"TotalCount":0,"Items":[]}"""
    @Volatile private var middleAnsweredValue: String = """{"TotalCount":0,"Items":[]}"""

    private fun courseRow(code: String, name: String, status: Int, taskStatus: Int, qName: String) =
        """{"CourseCode":"$code","CourseName":"$name","ClassCode":"${code}01","ClassNo":"$name","TeacherNames":"某老师","TaskStatus":$taskStatus,"Status":$status,"QuestionnaireId":14,"QuestionnaireName":"$qName","Semester":"2026-2027-1","EvaType":1,"StartTime":"2026-12-25 22:43:43","EndTime":"2027-01-10 23:59:59"}"""

    @Before
    fun setUp() {
        detailRequests.clear()
        headerFallbackRequests.clear()
        failBothDetailEndpoints = false

        finalAnsweredValue = """{"TotalCount":6,"Items":[
            ${courseRow("COMP3060", "软件构造实践", 2, 2, "2026-2027学年秋季学期实验实践类")},
            ${courseRow("PE100E", "体育E", 2, 2, "体育期末")},
            ${courseRow("CS3002", "操作系统", 2, 2, "计算机期末")},
            ${courseRow("CS3001", "计算机网络", 2, 2, "计算机期末")},
            ${courseRow("CS2001", "大数据导论", 2, 2, "计算机期末")},
            ${courseRow("CS3003", "计算机体系结构", 2, 2, "计算机期末")}
        ]}"""
        middlePendingValue = """{"TotalCount":6,"Items":[
            ${courseRow("CS3002", "操作系统", 0, 3, "过程性评教")},
            ${courseRow("CS3001", "计算机网络", 0, 3, "过程性评教")},
            ${courseRow("CS2001", "大数据导论", 0, 3, "过程性评教")},
            ${courseRow("CS3003", "计算机体系结构", 0, 3, "过程性评教")},
            ${courseRow("COMP3060", "软件构造实践", 0, 3, "过程性评教")},
            ${courseRow("PE100E", "体育E", 0, 3, "过程性评教")}
        ]}"""

        server = LoopbackHttpServer { request ->
            val path = request.path
            val envelope = JsonParser().parse(TeachingEvaluationCrypto.decryptPayload(request.body)).asJsonObject
            val sys = envelope.getAsJsonObject("SystemParams")
            val params = envelope.get("RequestParams")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
            when (path) {
                "/service/apis.do" -> {
                    val apiName = sys.get("ApiName")?.asString.orEmpty()
                    assertTrue("应命中 GetMyTaskItemByAnswerStatus，实际 $apiName", apiName.endsWith("GetMyTaskItemByAnswerStatus"))
                    val status = params.get("Status")?.asString
                    val value = if (status == "UnFinished") {
                        """{"TotalCount":1,"Items":[{"TaskId":"5","QuestionnaireId":"14","QuestionnaireName":"2026-2027学年秋季学期期末学生评价（校级）","AnsweredCount":7,"TotalAnswerCount":7,"EvaType":1,"EvaCode":"Final","EvaTypeName":"期末评价","TaskStatus":2,"Status":2,"Semester":"2026-2027-1","StartTime":"2026-12-25 22:43:43","EndTime":"2027-01-10 23:59:59"}]}"""
                    } else {
                        """{"TotalCount":1,"Items":[{"TaskId":"4","QuestionnaireId":"4","QuestionnaireName":"2026-2027学年秋季学期过程性评教","AnsweredCount":0,"TotalAnswerCount":7,"EvaType":5,"EvaCode":"Middle","EvaTypeName":"过程性评教","TaskStatus":3,"Status":0,"Semester":"2026-2027-1","StartTime":"2026-10-13 15:41:21","EndTime":"2026-11-15 23:59:59"}]}"""
                    }
                    LoopbackResponse(200, """{"Code":0,"Success":true,"Value":$value}""")
                }
                "/questionnaire/FinalMyTask/GetMyTaskItemDetailAsync" -> {
                    detailRequests.add(path to params)
                    if (failBothDetailEndpoints) {
                        LoopbackResponse(200, """{"Code":-6,"Success":false,"Message":"模拟服务器故障"}""")
                    } else {
                        val value = if (params.get("EvaCode")?.asInt == 5) middlePendingValue else finalPendingValue
                        LoopbackResponse(200, """{"Code":0,"Success":true,"Value":$value}""")
                    }
                }
                "/questionnaire/FinalMyTask/GetMyTaskItemDetailHadAnswerAsync" -> {
                    detailRequests.add(path to params)
                    if (failBothDetailEndpoints) {
                        LoopbackResponse(200, """{"Code":-6,"Success":false,"Message":"模拟服务器故障"}""")
                    } else {
                        val value = if (params.get("EvaCode")?.asInt == 5) middleAnsweredValue else finalAnsweredValue
                        LoopbackResponse(200, """{"Code":0,"Success":true,"Value":$value}""")
                    }
                }
                "/questionnaire/FinalTaskAndQuestionnaire/FindAsync" ->
                    LoopbackResponse(200, """{"Code":0,"Success":true,"Value":{"TaskId":5,"SubmitConfirmText":"确认提交"}}""")
                "/questionnaire/FinalTaskAndQuestionnaire/GetFinalQuestionnaireHeaderAsync" -> {
                    headerFallbackRequests.add(path)
                    LoopbackResponse(
                        200,
                        """{"Code":0,"Success":true,"Value":{"CourseList":[{"CourseCode":"COMP3060","CourseName":"软件构造实践","TeacherList":[{"TeacherName":"汪花梅","ClassCode":"c1","AnswerStatus":0}]}]}}""",
                    )
                }
                else -> LoopbackResponse(404, """{"Code":404,"Message":"unexpected path $path"}""")
            }
        }

        client = ShenzhenTeachingEvaluationClient(
            httpClient = ShenzhenTeachingEvaluationClient.defaultHttpClient(),
            baseUrl = server.baseUrl,
            nowMillis = { 1_700_000_000_000L },
        )
        session = ShenzhenTeachingEvaluationClient.SessionState(
            token = "biz-token",
            user = EvaluationUserContext(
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
    fun `final completed but unexpired task queries with StatusNew 1 and returns all six completed courses instead of one fake course`() = runBlocking {
        val tasks = client.fetchTasks(session)
        val finalTask = tasks.first { it.id == 5 }
        assertEquals("来自 UnFinished 的期末任务必须携带分组 StatusNew=1", 1, finalTask.statusNew)

        val bundle = client.fetchTaskCourses(session, finalTask)
        val courseNames = bundle.courses.map { it.courseName }.toSet()
        assertEquals(
            "期末已评的 6 门课程都应返回，不能只兜底显示软构一门；实际=${bundle.courses.map { it.courseName }}",
            setOf("软件构造实践", "体育E", "操作系统", "计算机网络", "大数据导论", "计算机体系结构"),
            courseNames,
        )
        assertTrue("6 门课程都应识别为已评价状态", bundle.courses.all { it.answerStatus == 2 })
        assertTrue(
            "发给服务端的所有明细请求 StatusNew 必须为 1",
            detailRequests.all { it.second.get("StatusNew").asInt == 1 },
        )
        assertEquals("已评明细非空时绝不应走 Header 伪造兜底", 0, headerFallbackRequests.size)
    }

    @Test
    fun `expired middle task uses StatusNew 2 and lists all historical courses without fabricating`() = runBlocking {
        val tasks = client.fetchTasks(session)
        val middleTask = tasks.first { it.id == 4 }
        assertEquals("过程性评教来自 Finished 分组，StatusNew 应为 2", 2, middleTask.statusNew)
        assertEquals("Middle", middleTask.evaCode)
        assertEquals(5, middleTask.evaType)

        val bundle = client.fetchTaskCourses(session, middleTask)
        assertEquals(6, bundle.courses.size)
        assertTrue("已结束未评课程应带 taskStatus=3 供状态层标为已结束", bundle.courses.all { it.taskStatus == 3 })
        assertTrue(detailRequests.all { it.second.get("StatusNew").asInt == 2 })
        assertEquals(0, headerFallbackRequests.size)
    }

    @Test
    fun `empty server course list returns honest empty list rather than one fabricated header course`() = runBlocking {
        finalPendingValue = """{"TotalCount":0,"Items":[]}"""
        finalAnsweredValue = """{"TotalCount":0,"Items":[]}"""
        val task = EvaluationTask(
            id = 5, name = "期末", semester = "2026-2027-1", evaType = 1, evaCode = "Final", evaTypeName = "期末评价",
            answeredCount = 0, totalAnswerCount = 0, startTime = "", endTime = "2027-01-10 23:59:59", taskStatus = 1,
            isAnonymous = false, isCanModify = false, questionnaireId = 14, ownerName = "", statusNew = 1,
        )
        val bundle = client.fetchTaskCourses(session, task)
        assertTrue("服务端返回 0 门时应如实返回空列表，不能伪造软构课程", bundle.courses.isEmpty())
        assertEquals(0, headerFallbackRequests.size)
    }

    @Test
    fun `both detail endpoints failing throws error instead of swallowing into fake single course`() = runBlocking {
        failBothDetailEndpoints = true
        val task = EvaluationTask(
            id = 5, name = "期末", semester = "2026-2027-1", evaType = 1, evaCode = "Final", evaTypeName = "期末评价",
            answeredCount = 7, totalAnswerCount = 7, startTime = "", endTime = "2027-01-10 23:59:59", taskStatus = 2,
            isAnonymous = false, isCanModify = false, questionnaireId = 14, ownerName = "", statusNew = 1,
        )
        try {
            client.fetchTaskCourses(session, task)
            fail("两个明细接口都失败时必须抛出异常由界面提示重试，不能静默吞掉再伪造课程")
        } catch (_: TeachingEvaluationApiException) {
            // 预期：真实接口错误透出给 ViewModel 展示错误横幅
        }
        assertEquals(0, headerFallbackRequests.size)
    }

    @Test
    fun `expired flag never overwrites submitted or ignored status`() {
        assertEquals(
            cn.limpu.hita.data.model.evaluation.EvaluationCourseStatus.SUBMITTED,
            TeachingEvaluationRules.targetStatus(1, remoteAnswerStatus = 2, isExpired = true, ignoredDetailIds = emptySet(), draft = null),
        )
        assertEquals(
            cn.limpu.hita.data.model.evaluation.EvaluationCourseStatus.IGNORED,
            TeachingEvaluationRules.targetStatus(1, remoteAnswerStatus = 3, isExpired = true, ignoredDetailIds = emptySet(), draft = null),
        )
        assertEquals(
            cn.limpu.hita.data.model.evaluation.EvaluationCourseStatus.EXPIRED,
            TeachingEvaluationRules.targetStatus(1, remoteAnswerStatus = 0, isExpired = true, ignoredDetailIds = emptySet(), draft = null),
        )
        assertEquals(
            cn.limpu.hita.data.model.evaluation.EvaluationCourseStatus.SUBMITTED,
            TeachingEvaluationRules.aggregateCourseStatus(emptyList(), fallbackRemoteStatus = 2, isExpired = true),
        )
    }
}
