package cn.limpu.hita.e2e

import android.app.Application
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.agent.core.AgentProvider
import cn.limpu.hita.agent.core.AgentSession
import cn.limpu.hita.agent.llm.ChatMessage
import cn.limpu.hita.agent.llm.LlmChatService
import cn.limpu.hita.agent.timetable.TimetableAgentInput
import cn.limpu.hita.agent.timetable.TimetableAgentOutput
import cn.limpu.hita.agent.tools.GetTimetableTool
import cn.limpu.hita.agent.tools.ReActToolInput
import cn.limpu.hita.agent.tools.ReActToolRegistry
import cn.limpu.hita.agent.tools.SearchTimetableTool
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.BackgroundTermConsumerHarness
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.repository.EasRepositoryWiringEntryPoint
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import dagger.hilt.android.EntryPointAccessors
import java.util.ArrayDeque
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 在 Android 真机运行环境（非 mock JVM）验证真实注册表、真实资产、会话拦截与 ReAct 回路。 */
@RunWith(AndroidJUnit4::class)
class AgentToolsRegistryInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val application: Application = context.applicationContext as Application
    private val prefs = EasPreferenceSource(context)
    private val easRepository: EASRepository by lazy {
        EntryPointAccessors.fromApplication(context, EasRepositoryWiringEntryPoint::class.java).easRepository()
    }

    private val noTypedAgentProvider = object : AgentProvider<TimetableAgentInput, TimetableAgentOutput> {
        override fun createSession(): AgentSession<TimetableAgentInput, TimetableAgentOutput> =
            error("Contacts/scores/exams tools must not launch typed timetable agent")
    }

    @Test
    fun contactsToolThroughRealRegistryRespectsLoginAndCampusIsolation() = runBlocking {
        withToken(loggedInToken(EASToken.Campus.BENBU)) {
            val registry = ReActToolRegistry.createDefault()
            val tool = registry.get("search_campus_contacts")
            assertNotNull(tool)
            val input = ReActToolInput(
                actionInput = "{\"query\":\"校医院\"}",
                userMessage = "校医院电话",
                application = application,
                easRepository = easRepository,
                timetableId = null,
                agentProvider = noTypedAgentProvider,
                onTrace = {},
            )
            val raw = tool!!.execute(input)
            val json = JSONObject(raw!!)
            assertTrue(json.getBoolean("ok"))
            assertEquals("benbu", json.getString("campus"))
            assertTrue("Expected official Harbin hospital phone in result: $raw", raw.contains("0451"))

            // 显式跨校区参数：中央策略直接拦截，返回不含任何部门条目的 campus_mismatch
            val crossInput = input.copy(actionInput = "{\"query\":\"校医院\",\"campus\":\"shenzhen\"}")
            val crossRaw = tool.execute(crossInput)!!
            val crossJson = JSONObject(crossRaw)
            assertFalse(crossJson.getBoolean("ok"))
            assertEquals("campus_mismatch", crossJson.getString("error"))
            assertFalse(crossJson.has("departments"))
            assertFalse(crossJson.has("people"))
        }

        withToken(loggedOutToken()) {
            val registry = ReActToolRegistry.createDefault()
            val input = ReActToolInput(
                actionInput = "{\"query\":\"校医院\"}",
                userMessage = "校医院电话",
                application = application,
                easRepository = easRepository,
                timetableId = null,
                agentProvider = noTypedAgentProvider,
                onTrace = {},
            )
            val raw = registry.get("search_campus_contacts")!!.execute(input)!!
            assertEquals("login_required", JSONObject(raw).getString("error"))
            assertFalse(raw.contains("0755") || raw.contains("0451") || raw.contains("0631"))
        }
    }

    @Test
    fun loggedOutEASAndTimetableToolsBlockBeforeAnyNetworkOrTypedAgentWork() = runBlocking {
        BackgroundTermConsumerHarness().use { harness ->
            // 先把会话替换成未登录，再调用各工具
            instrumentation.runOnMainSync {
                harness.preferences.saveEasToken(EASToken())
            }
            val registry = ReActToolRegistry.createDefault()

            val emptyClassroomResult = registry.get("search_empty_classroom")!!.execute(harness.input("{}"))
            assertEquals("login_required", JSONObject(emptyClassroomResult!!).getString("error"))
            assertTrue("Logged-out empty classroom query must not call remote terms/buildings: ${harness.calls}", harness.calls.isEmpty())

            val getTimetableResult = GetTimetableTool().execute(harness.input("{}"))
            assertEquals("login_required", JSONObject(getTimetableResult).getString("error"))

            val searchTimetableResult = SearchTimetableTool().execute(harness.input("{\"keyword\":\"数学\"}"))
            assertEquals("login_required", JSONObject(searchTimetableResult).getString("error"))
        }
    }

    @Test
    fun onDeviceReActLoopRunsThroughRealRegistryToolsAndBundledContactsData() = runBlocking {
        withToken(loggedInToken(EASToken.Campus.SHENZHEN)) {
            val registry = ReActToolRegistry.createDefault()
            val script = ArrayDeque(
                listOf(
                    "思考：先看当前登录校区\n动作：get_app_context\n动作输入：{}",
                    "思考：查本校李莉电话\n动作：search_campus_contacts\n动作输入：{\"query\":\"李莉\"}",
                    "思考：已有电话\n答案：李莉老师的电话已查到，0755-26403724。",
                ),
            )
            val observations = mutableListOf<String>()

            val result = LlmChatService.runLocalReActLoop(
                systemPrompt = "你是测试助手。工具返回 JSON 请据实回答。",
                userMessage = "帮我查李莉老师电话",
                modelRequester = { messages ->
                    // 断言第 2、3 轮消息里确实包含前序真实工具执行的结果
                    if (script.size == 2) {
                        observations.add(messages.last().content)
                    }
                    if (script.size == 1) {
                        observations.add(messages.last().content)
                    }
                    script.pollFirst()
                },
                executeTool = { action, args ->
                    val realTool = registry.get(action) ?: return@runLocalReActLoop "未知工具"
                    realTool.execute(
                        ReActToolInput(
                            actionInput = args,
                            userMessage = "帮我查李莉老师电话",
                            application = application,
                            easRepository = easRepository,
                            timetableId = null,
                            agentProvider = noTypedAgentProvider,
                            onTrace = {},
                        ),
                    ).orEmpty()
                },
                accessState = {
                    val t = easRepository.getEasToken()
                    LlmChatService.LoopAccessSnapshot(t.isLogin(), t.campus, true)
                },
                config = LlmChatService.LocalReActLoopConfig(finalThoughtDelayMs = 0L),
            )

            assertNotNull(result)
            assertTrue("First tool (get_app_context) should report logged_in=true and campus=shenzhen: ${observations.first()}",
                observations[0].contains("\"logged_in\":true") && observations[0].contains("\"campus\":\"shenzhen\""))
            assertTrue("Contacts observation should contain real phone 0755-26403724: ${observations[1]}",
                observations[1].contains("0755-26403724"))
            assertTrue(result!!.first.contains("0755-26403724"))
        }
    }

    private fun loggedOutToken() = EASToken().apply { sessionGeneration = 801L }

    private fun loggedInToken(campus: EASToken.Campus) = EASToken().apply {
        this.campus = campus
        this.stuId = "agent-test-student"
        this.username = "agent-test-student"
        this.accessToken = "synthetic-agent-registry-${campus.name}"
        sessionGeneration = 805L
    }

    private fun seedToken(token: EASToken) {
        instrumentation.runOnMainSync {
            prefs.saveEasToken(token)
            easRepository.saveEasTokenSync(token)
        }
    }

    private suspend fun <T> withToken(token: EASToken, block: suspend () -> T): T {
        val original = prefs.getEasToken()
        return try {
            seedToken(token)
            block()
        } finally {
            seedToken(original)
        }
    }
}
