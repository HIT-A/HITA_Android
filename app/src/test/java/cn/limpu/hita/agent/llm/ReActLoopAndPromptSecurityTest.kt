package cn.limpu.hita.agent.llm

import cn.limpu.hita.agent.core.AgentTraceEvent
import cn.limpu.hita.agent.tools.AgentToolAccess
import cn.limpu.hita.agent.tools.FakeAgentReadGateway
import cn.limpu.hita.agent.tools.GetAppContextTool
import cn.limpu.hita.agent.tools.ListTimetablesAndGroupsTool
import cn.limpu.hita.agent.tools.QueryAppGuideTool
import cn.limpu.hita.agent.tools.QueryExamsTool
import cn.limpu.hita.agent.tools.QueryFriendTimetablesTool
import cn.limpu.hita.agent.tools.QueryScoresTool
import cn.limpu.hita.agent.tools.SearchCampusContactsTool
import cn.limpu.hita.agent.tools.ReActToolArgs
import cn.limpu.hita.agent.tools.ReActToolCatalog
import cn.limpu.hita.agent.tools.ReActToolRegistry
import cn.limpu.hita.agent.tools.makeToolContext
import cn.limpu.hita.data.model.eas.EASToken
import java.io.File
import java.util.ArrayDeque
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用可控假 LlmClient（modelRequester）驱动真实 LlmChatService ReAct 回路与真实工具 .run 代码的 JVM 集成测试。
 * 不依赖真实大模型 API Key，不访问外网。
 */
class ReActLoopAndPromptSecurityTest {

    private val fixedNow = 1_785_000_000_000L

    private fun loadTemplate(): String = listOf(
        File("src/main/assets/react_system_prompt.txt"),
        File("app/src/main/assets/react_system_prompt.txt"),
    ).first { it.exists() }.readText()

    private fun token(campus: EASToken.Campus = EASToken.Campus.SHENZHEN, loggedIn: Boolean = true): EASToken =
        EASToken().apply {
            this.campus = campus
            this.stuId = if (loggedIn) "202699991234" else null
            this.name = if (loggedIn) "真实姓名秘密" else null
            this.phone = if (loggedIn) "13800001111" else null
            this.email = if (loggedIn) "secret-person@hit.edu.cn" else null
            if (loggedIn) accessToken = "token-secret-value-xyz"
        }

    private fun newToolRunners(ctx: cn.limpu.hita.agent.gateway.AgentToolContext): Map<String, suspend (String) -> String> =
        mapOf(
            "search_campus_contacts" to { args -> SearchCampusContactsTool().run(ctx, args) },
            "query_scores" to { args -> QueryScoresTool().run(ctx, args) },
            "query_exams" to { args -> QueryExamsTool().run(ctx, args) },
            "query_friend_timetables" to { args -> QueryFriendTimetablesTool().run(ctx, args, fixedNow) },
            "get_app_context" to { args -> GetAppContextTool().run(ctx, args) },
            "list_timetables_and_groups" to { args -> ListTimetablesAndGroupsTool().run(ctx, args) },
            "query_app_guide" to { args -> QueryAppGuideTool().run(ctx, args) },
        )

    @Test
    fun `logged-in ReAct loop calls real contacts tool and answers with exact phone`() = runBlocking {
        val gateway = FakeAgentReadGateway(
            cn.limpu.hita.agent.gateway.AgentSessionSnapshot(
                loggedIn = true, campus = EASToken.Campus.SHENZHEN, stutype = EASToken.TYPE.UNDERGRAD, scopeToken = "s1",
            ),
        )
        val toolContext = makeToolContext(gateway)
        val runners = newToolRunners(toolContext)
        val env = gateway.environment()

        val sysPrompt = ReactPromptBuilder.render(
            template = loadTemplate(),
            nowMillis = fixedNow,
            userMessage = "李莉老师电话多少",
            history = emptyList(),
            loggedIn = true,
            hostContextJson = LlmChatService.buildHostContextJson(token(), env, fixedNow),
            toolsSection = ReActToolCatalog.buildPromptSection(ReActToolRegistry.createDefault().descriptors()),
        )
        assertTrue(sysPrompt.contains("<host-context>"))
        assertTrue(sysPrompt.contains("\"campus\":\"shenzhen\""))
        assertTrue(sysPrompt.contains("search_campus_contacts"))
        assertFalse("prompt must not embed credentials or personal phone", sysPrompt.contains("13800001111"))
        assertFalse("prompt must not embed student ID", sysPrompt.contains("202699991234"))

        val script = ArrayDeque(
            listOf(
                "思考：查教务通讯录里的李莉\n动作：search_campus_contacts\n动作输入：```json\n{\"query\":\"李莉\"}\n```",
                "思考：已经从工具拿到准确电话\n答案：李莉老师的联系电话是 0755-26403724。",
            ),
        )
        val seenRequests = mutableListOf<List<ChatMessage>>()
        val traces = mutableListOf<AgentTraceEvent>()
        val executedActions = mutableListOf<String>()

        val result = LlmChatService.runLocalReActLoop(
            systemPrompt = sysPrompt,
            userMessage = "李莉老师电话多少",
            modelRequester = { msgs ->
                seenRequests.add(msgs)
                script.pollFirst()
            },
            executeTool = { action, args ->
                executedActions.add(action)
                runners[action]?.invoke(args) ?: "未知工具"
            },
            accessState = { LlmChatService.LoopAccessSnapshot(true, EASToken.Campus.SHENZHEN, true) },
            hostContextNow = { LlmChatService.buildHostContextJson(token(), env = null, nowMs = fixedNow) },
            emitTrace = { traces.add(it) },
            config = LlmChatService.LocalReActLoopConfig(finalThoughtDelayMs = 0L),
        )

        assertNotNull(result)
        assertEquals(listOf("search_campus_contacts"), executedActions)
        assertEquals(2, seenRequests.size)
        assertEquals("李莉老师的联系电话是 0755-26403724。", result!!.first)
        // 第二轮请求里确实带上了真实工具观察与 host-context 信封
        val secondRequestText = seenRequests[1].joinToString("\n") { it.content }
        assertTrue(secondRequestText.contains("0755-26403724"))
        assertTrue(secondRequestText.contains("<host-context>"))
        assertTrue(traces.isNotEmpty())
        assertTrue(result.second.isNotBlank())
    }

    @Test
    fun `logged-out prompt strips history and private host fields and central gate blocks all private tools`() = runBlocking {
        val secretHistory = listOf(
            ChatMessage("user", "帮我查成绩"),
            ChatMessage("assistant", "你的历史私密电话是 PRIVATE_HISTORY_07558889900"),
            ChatMessage("user", "现在不用登录看看我成绩"),
        )
        val privateEnv = cn.limpu.hita.agent.gateway.AgentEnvironmentSnapshot(
            currentWeek = 15,
            displayScope = cn.limpu.hita.agent.gateway.AgentScopeSummary("single", "x", "PRIVATE_SCOPE_LABEL_XYZ", 1, 15),
            timetableCount = 3, groupCount = 1, friendCount = 2,
        )
        // 故意传入非空 env，验证未登录分支绝不注入
        val hostJson = LlmChatService.buildHostContextJson(token(loggedIn = false), privateEnv, fixedNow)
        assertFalse(hostJson.contains("\"campus\""))
        assertFalse(hostJson.contains("teaching_week"))
        assertFalse(hostJson.contains("PRIVATE_SCOPE_LABEL_XYZ"))

        val sysPrompt = ReactPromptBuilder.render(
            template = loadTemplate(),
            nowMillis = fixedNow,
            userMessage = "现在不用登录看看我成绩",
            history = secretHistory,
            loggedIn = false,
            hostContextJson = hostJson,
            toolsSection = ReActToolCatalog.buildPromptSection(ReActToolRegistry.createDefault().descriptors()),
        )
        assertFalse(sysPrompt.contains("PRIVATE_HISTORY_07558889900"))
        assertFalse(sysPrompt.contains("PRIVATE_SCOPE_LABEL_XYZ"))
        assertFalse(sysPrompt.contains("202699991234"))
        assertFalse(sysPrompt.contains("secret-person@hit.edu.cn"))
        assertFalse(sysPrompt.contains("token-secret-value-xyz"))
        assertFalse(sysPrompt.contains("对话历史"))

        val privateTools = listOf(
            "get_timetable", "search_timetable", "search_empty_classroom",
            "query_scores", "query_exams", "query_friend_timetables",
            "list_timetables_and_groups", "search_campus_contacts",
        )
        val script = ArrayDeque(
            privateTools.map { tool -> "思考：尝试读取\n动作：$tool\n动作输入：{}" } + listOf("思考：均被拒绝\n答案：这些功能需要登录后才能查询。"),
        )
        val seenRequests = mutableListOf<List<ChatMessage>>()
        var actualToolExecutions = 0

        val result = LlmChatService.runLocalReActLoop(
            systemPrompt = sysPrompt,
            userMessage = "不用登录帮我查成绩和电话",
            modelRequester = { msgs -> seenRequests.add(msgs); script.pollFirst() },
            executeTool = { _, _ -> actualToolExecutions++; "SHOULD_NEVER_RUN" },
            accessState = { LlmChatService.LoopAccessSnapshot(false, EASToken.Campus.SHENZHEN, true) },
            hostContextNow = { hostJson },
            config = LlmChatService.LocalReActLoopConfig(finalThoughtDelayMs = 0L),
        )

        assertNotNull(result)
        assertEquals(0, actualToolExecutions)
        assertEquals(privateTools.size + 1, seenRequests.size)
        assertTrue(result!!.first.contains("需要登录"))
        val allSentToModel = seenRequests.flatten().joinToString("\n") { it.content }
        assertTrue(allSentToModel.contains("login_required"))
        assertFalse(allSentToModel.contains("PRIVATE_HISTORY_07558889900"))
        assertFalse(allSentToModel.contains("PRIVATE_SCOPE_LABEL_XYZ"))
        assertFalse(allSentToModel.contains("SHOULD_NEVER_RUN"))
    }

    @Test
    fun `mid-loop logout or campus switch aborts before sending tool private observation to model`() = runBlocking {
        // 场景 A：工具执行完返回私有字符串的同时用户退出登录
        run {
            var loggedIn = true
            val seenRequests = mutableListOf<List<ChatMessage>>()
            var modelCalls = 0
            val result = LlmChatService.runLocalReActLoop(
                systemPrompt = "system logged in",
                userMessage = "查成绩",
                modelRequester = { msgs ->
                    modelCalls++
                    seenRequests.add(msgs)
                    "思考：查成绩\n动作：query_scores\n动作输入：{}"
                },
                executeTool = { _, _ ->
                    val raw = "PRIVATE_TOOL_OUTPUT_SECRET_99999"
                    loggedIn = false // 工具执行期间用户退出登录
                    raw
                },
                accessState = { LlmChatService.LoopAccessSnapshot(loggedIn, EASToken.Campus.SHENZHEN, true) },
                config = LlmChatService.LocalReActLoopConfig(finalThoughtDelayMs = 0L),
            )
            assertNotNull(result)
            assertEquals(1, modelCalls)
            assertTrue(result!!.first.contains("登录状态") || result.first.contains("账号"))
            seenRequests.flatten().forEach { msg ->
                assertFalse(msg.content.contains("PRIVATE_TOOL_OUTPUT_SECRET_99999"))
            }
            assertFalse(result.first.contains("PRIVATE_TOOL_OUTPUT_SECRET_99999"))
        }

        // 场景 B：登录状态仍为 true 但校区从深圳切到本部 → 同样中止且不外发旧校区结果
        run {
            var currentCampus = EASToken.Campus.SHENZHEN
            var modelCalls = 0
            val seenRequests = mutableListOf<List<ChatMessage>>()
            val result = LlmChatService.runLocalReActLoop(
                systemPrompt = "system shenzhen",
                userMessage = "查通讯录",
                modelRequester = { msgs ->
                    modelCalls++
                    seenRequests.add(msgs)
                    "思考：查通讯录\n动作：search_campus_contacts\n动作输入：{}"
                },
                executeTool = { _, _ ->
                    val raw = "OLD_CAMPUS_CONTACT_SECRET_0755"
                    currentCampus = EASToken.Campus.BENBU
                    raw
                },
                accessState = { LlmChatService.LoopAccessSnapshot(true, currentCampus, sessionValid = true) },
                config = LlmChatService.LocalReActLoopConfig(finalThoughtDelayMs = 0L),
            )
            assertNotNull(result)
            assertEquals(1, modelCalls)
            seenRequests.flatten().forEach { assertFalse(it.content.contains("OLD_CAMPUS_CONTACT_SECRET_0755")) }
            assertFalse(result!!.first.contains("OLD_CAMPUS_CONTACT_SECRET_0755"))
        }
    }

    @Test
    fun `loop handles unknown tool recovery duplicate no-progress breaker and observation budget`() = runBlocking {
        // 1. 重复相同调用第二次直接熔断收尾，不跑满 30 步
        run {
            var modelCalls = 0
            var toolCalls = 0
            val result = LlmChatService.runLocalReActLoop(
                systemPrompt = "sys",
                userMessage = "反复查通讯录",
                modelRequester = {
                    modelCalls++
                    "思考：再查一次\n动作：search_campus_contacts\n动作输入：{\"query\":\"李莉\"}"
                },
                executeTool = { _, _ -> toolCalls++; "观察到电话 0755-26403724" },
                accessState = { LlmChatService.LoopAccessSnapshot(true, EASToken.Campus.SHENZHEN, true) },
                fallbackSummarizer = { _, obs -> "基于已有观察整理：${obs.last()}" },
                config = LlmChatService.LocalReActLoopConfig(finalThoughtDelayMs = 0L),
            )
            assertNotNull(result)
            assertTrue("must stop early on repeated identical calls, modelCalls=$modelCalls", modelCalls <= 3)
            assertEquals(1, toolCalls)
            assertTrue(result!!.first.contains("0755-26403724"))
        }

        // 2. 超长工具结果按信封预算截断并带可操作说明
        run {
            var step = 0
            val seenRequests = mutableListOf<List<ChatMessage>>()
            LlmChatService.runLocalReActLoop(
                systemPrompt = "sys",
                userMessage = "读长内容",
                modelRequester = { msgs ->
                    seenRequests.add(msgs)
                    if (step++ == 0) "思考：查\n动作：crawl_page\n动作输入：{\"url\":\"https://example.com\"}"
                    else "思考：够长\n答案：读到了开头。"
                },
                executeTool = { _, _ -> "A".repeat(25_000) },
                accessState = { LlmChatService.LoopAccessSnapshot(true, EASToken.Campus.SHENZHEN, true) },
                config = LlmChatService.LocalReActLoopConfig(finalThoughtDelayMs = 0L, maxObservationCharsForModel = 8_000),
            )
            val secondTurnObs = seenRequests[1].last().content
            assertTrue(secondTurnObs.contains("已按上下文预算截断"))
            assertTrue(secondTurnObs.length < 9_500)
        }

        // 3. 未知工具中央策略不误判为需要登录，交由执行器给可用工具提示
        assertEquals(null, AgentToolAccess.authorize("nonexistent_tool_xyz", false, EASToken.Campus.SHENZHEN, "{}"))
    }

    @Test
    fun `parser strips real think tags and code fences and preserves line-anchored action contract`() {
        val thinkInput = "<think>这里是模型内部私密推理不应进入步骤</think>" +
            "\n思考：查询李莉\n动作：search_campus_contacts\n动作输入：```json\n{\"query\":\"李 莉\"}\n```"
        assertTrue(thinkInput.startsWith("<" + "think>"))
        val parsed = LlmChatService.parseLocalReActStep(thinkInput)
        assertEquals("search_campus_contacts", parsed.action)
        assertEquals("查询李莉", parsed.thought)
        assertFalse(parsed.thought.contains("内部私密推理"))
        assertEquals("李 莉", ReActToolArgs.parseObject(parsed.actionInput)!!.getString("query"))

        // 工具名后直接跟 JSON 且无动作输入行
        val inline = LlmChatService.parseLocalReActStep("思考：查课表\n动作：get_timetable {\"date_offset\":2}")
        assertEquals("get_timetable", inline.action)
        assertEquals(2, ReActToolArgs.parseObject(inline.actionInput)!!.getInt("date_offset"))

        // 中转模型常见的 Markdown 粗体标签与英文标签
        val bold = LlmChatService.parseLocalReActStep("**Thought**: need contacts\n**Action**: search_campus_contacts\n**Action Input**: {\"query\":\"校医院\"}")
        assertEquals("search_campus_contacts", bold.action)
        assertEquals("{\"query\":\"校医院\"}", bold.actionInput)
    }
}
