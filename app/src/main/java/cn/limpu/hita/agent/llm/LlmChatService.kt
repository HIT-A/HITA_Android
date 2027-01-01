package cn.limpu.hita.agent.llm

import android.app.Application
import cn.limpu.hita.agent.core.AgentProvider
import cn.limpu.hita.agent.core.AgentTraceEvent
import cn.limpu.hita.agent.gateway.AgentEnvironmentSnapshot
import cn.limpu.hita.agent.gateway.AgentWeekTime
import cn.limpu.hita.agent.gateway.AndroidAgentReadGateway
import cn.limpu.hita.agent.tools.AgentToolAccess
import cn.limpu.hita.agent.tools.ConfirmationGate
import cn.limpu.hita.agent.tools.ConfirmationRequestCodec
import cn.limpu.hita.agent.tools.ReActToolArgs
import cn.limpu.hita.agent.tools.ReActToolCatalog
import cn.limpu.hita.agent.tools.ReActToolInput
import cn.limpu.hita.agent.tools.ReActToolRegistry
import cn.limpu.hita.agent.timetable.TimetableAgentInput
import cn.limpu.hita.agent.timetable.TimetableAgentOutput
import cn.limpu.hita.data.analytics.UsageAnalyticsClient
import cn.limpu.hita.data.analytics.UsageAnalyticsDimensions
import cn.limpu.hita.data.analytics.UsageAnalyticsEvent
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.resource.AgentResourceCard
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.utils.LogUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

object LlmChatService {

    private val defaultToolRegistry: ReActToolRegistry by lazy { ReActToolRegistry.createDefault() }

    suspend fun chat(
        history: List<ChatMessage>,
        timetableId: String?,
        application: Application,
        easRepository: EASRepository,
        agentProvider: AgentProvider<TimetableAgentInput, TimetableAgentOutput>,
        onTrace: (AgentTraceEvent) -> Unit,
        onResult: (LlmChatResult) -> Unit,
        confirmationGate: ConfirmationGate = ConfirmationGate.unavailable,
    ) {
        withContext(Dispatchers.IO) {
            try {
                val userMessage = history.lastOrNull { it.role == "user" }?.content ?: ""
                emitTraceToMain(onTrace, AgentTraceEvent(stage = "react_start", message = "分析中…", payload = ""))

                val tokenAtStart = easRepository.getEasToken()
                val initialLoggedIn = tokenAtStart.isLogin()
                // 复用 EASRepository 的会话作用域守卫：换号/换校区/会话代数变化或退出登录都会使 isCurrent 失效。
                val querySession = runCatching { easRepository.captureQuerySession() }.getOrNull()

                val hostEnv = if (initialLoggedIn) {
                    runCatching { AndroidAgentReadGateway(application, easRepository).environment() }.getOrNull()
                } else {
                    null
                }
                val initialHostContextJson = buildHostContextJson(tokenAtStart, hostEnv)

                val registry = defaultToolRegistry
                val toolsSection = ReActToolCatalog.buildPromptSection(registry.descriptors())
                val contextMessage = ReactPromptBuilder.build(
                    context = application,
                    userMessage = userMessage,
                    history = history,
                    loggedIn = initialLoggedIn,
                    hostContextJson = initialHostContextJson,
                    toolsSection = toolsSection,
                )

                val resourceCards = mutableListOf<AgentResourceCard>()
                val reactResult = runLocalReActLoop(
                    systemPrompt = contextMessage,
                    userMessage = userMessage,
                    modelRequester = { requestMessages -> requestModelWithRetry(application, requestMessages) },
                    executeTool = { actionName, actionInput ->
                        executeRegistryTool(
                            actionName = actionName,
                            actionInput = actionInput,
                            registry = registry,
                            application = application,
                            easRepository = easRepository,
                            timetableId = timetableId,
                            agentProvider = agentProvider,
                            userMessage = userMessage,
                            onTrace = onTrace,
                            onResourceCards = { cards -> resourceCards.addUnique(cards) },
                            confirmationGate = confirmationGate,
                        )
                    },
                    accessState = {
                        val currentToken = easRepository.getEasToken()
                        LoopAccessSnapshot(
                            loggedIn = currentToken.isLogin(),
                            campus = currentToken.campus,
                            sessionValid = querySession?.isCurrent() != false,
                        )
                    },
                    hostContextNow = { buildHostContextJson(easRepository.getEasToken(), env = null) },
                    emitTrace = { event -> emitTraceToMain(onTrace, event) },
                    fallbackSummarizer = { promptUserMessage, usefulObservations ->
                        synthesizeFallbackAnswer(
                            userMessage = promptUserMessage,
                            usefulObservations = usefulObservations,
                            modelRequester = { requestMessages -> requestModelWithRetry(application, requestMessages) },
                        )
                    },
                )
                if (reactResult == null) {
                    return@withContext emitResultToMain(onResult, LlmChatResult.Error(error = "本地 AI 推理失败"))
                }
                val (answer, thinking) = reactResult

                emitResultToMain(
                    onResult,
                    LlmChatResult.Success(text = answer, thinking = thinking, resourceCards = resourceCards),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                LogUtils.e("Chat failed", e)
                val safeMessage = (e as? IllegalStateException)?.message?.take(300)
                    ?: (e as? IllegalArgumentException)?.message?.take(200)
                    ?: "调用失败：模型服务异常"
                emitResultToMain(onResult, LlmChatResult.Error(error = safeMessage))
            }
        }
    }

    internal data class LoopAccessSnapshot(
        val loggedIn: Boolean,
        val campus: EASToken.Campus,
        val sessionValid: Boolean,
    )

    internal data class LocalReActLoopConfig(
        val maxSteps: Int = MAX_REACT_STEPS,
        val finalThoughtDelayMs: Long = FINAL_THOUGHT_PREVIEW_MS,
        val maxObservationCharsForModel: Int = MAX_OBSERVATION_CHARS_FOR_MODEL,
        val maxKeptContextMessages: Int = MAX_LOOP_CONTEXT_MESSAGES,
    )

    internal fun isLoopAccessUnchanged(
        initial: LoopAccessSnapshot,
        current: LoopAccessSnapshot,
    ): Boolean =
        current.sessionValid &&
            current.loggedIn == initial.loggedIn &&
            (!initial.loggedIn || current.campus == initial.campus)

    /**
     * 纯 ReAct 回路（不直接触碰 LlmClient 单例或 Dispatchers.Main，因此可用可控假模型在 JVM 上完整驱动测试）。
     *
     * 安全与稳定性不变量：
     * - 每次请求模型前、执行工具前、工具返回写入消息前都检查会话/登录态未变；一旦变化立即停止且不发起下一次模型请求，
     *   防止退出登录或换号后把上一轮工具拿到的私有结果继续外发给模型。
     * - 需要登录的工具在中央授权函数处先拦截（[AgentToolAccess.authorize]），工具本身内部仍有二次拦截。
     * - 单条工具观察按信封预算截断并给出可操作的分段提示；连续重复相同无进展调用达到上限即收尾。
     */
    internal suspend fun runLocalReActLoop(
        systemPrompt: String,
        userMessage: String,
        modelRequester: suspend (List<ChatMessage>) -> String?,
        executeTool: suspend (actionName: String, actionInput: String) -> String,
        accessState: () -> LoopAccessSnapshot,
        hostContextNow: () -> String = { "" },
        emitTrace: suspend (AgentTraceEvent) -> Unit = {},
        fallbackSummarizer: suspend (String, List<String>) -> String = { _, obs -> buildFallbackAnswer(obs) },
        config: LocalReActLoopConfig = LocalReActLoopConfig(),
    ): Pair<String, String>? {
        val initialAccess = accessState()
        val messages = mutableListOf(
            ChatMessage(role = "system", content = systemPrompt),
            ChatMessage(role = "user", content = userMessage),
        )
        val thinkingSteps = mutableListOf<String>()
        val usefulObservations = mutableListOf<String>()
        val executedToolCalls = mutableSetOf<String>()
        var consecutiveNoProgress = 0
        var forcedExploration = false

        fun sessionAbortAnswer(): Pair<String, String> = Pair(
            "检测到账号或登录状态在查询过程中发生变化，为避免串号或泄露旧账号信息，本次查询已停止。请确认当前账号后重新提问。",
            thinkingSteps.joinToString("\n"),
        )

        repeat(config.maxSteps) { step ->
            if (!isLoopAccessUnchanged(initialAccess, accessState())) return sessionAbortAnswer()

            emitTrace(
                AgentTraceEvent(
                    stage = "react_step",
                    message = "步骤 ${step + 1}/${config.maxSteps}: 正在思考…",
                    payload = "",
                ),
            )

            val content = try {
                modelRequester(messages.toList())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: IllegalStateException) {
                throw e
            } catch (e: Exception) {
                LogUtils.e("Model request failed in step ${step + 1}: ${e.javaClass.simpleName}: ${e.message}", e)
                return null
            } ?: return null

            val parsed = parseLocalReActStep(content)
            val normalizedAction = ReActToolRegistry.normalizeName(parsed.action)
            val actionLabel = when {
                parsed.action == "答案" -> "整理答案"
                parsed.action.isBlank() -> ""
                else -> ReActToolCatalog.displayNameFor(normalizedAction)
            }

            thinkingSteps.add(
                "步骤 ${step + 1}: ${parsed.thought.take(100)}${if (actionLabel.isNotBlank()) " → $actionLabel" else ""}",
            )
            emitTrace(
                AgentTraceEvent(
                    stage = "react_step",
                    message = "思考: ${parsed.thought.take(80)}${if (actionLabel.isNotBlank()) " → $actionLabel" else ""}",
                    payload = parsed.thought.take(500),
                ),
            )

            if (parsed.action == "答案" || parsed.action.isBlank()) {
                if (config.finalThoughtDelayMs > 0) delay(config.finalThoughtDelayMs)
                val thinking = thinkingSteps.joinToString("\n")
                val answer = parsed.thought.ifBlank {
                    fallbackSummarizer(userMessage, usefulObservations)
                }
                if (
                    shouldReviewExplorationBeforeAnswer(
                        executedToolCalls = executedToolCalls,
                        alreadyForced = forcedExploration,
                    )
                ) {
                    forcedExploration = true
                    messages.add(ChatMessage(role = "assistant", content = content))
                    messages.add(
                        ChatMessage(
                            role = "user",
                            content = "你只查过一个宽泛数据源就准备结束。请先判断已有观察是否已经直接回答了用户问题：如果证据足够，按证据整理最终答案；如果不足，请根据用户问题和可用工具，自行选择下一步，可以换查询词、换数据源、读取具体网页或详情页。不要指定固定流程，也不要直接回答没有。",
                        ),
                    )
                    return@repeat
                }
                return Pair(
                    answer.ifBlank { "我找到了相关资料，但模型没有生成文字总结。你可以先查看下方资料卡片。" },
                    thinking,
                )
            }

            val callKey = "$normalizedAction:${parsed.actionInput.trim()}"
            if (!isLoopAccessUnchanged(initialAccess, accessState())) return sessionAbortAnswer()

            // 重复相同调用：第一次温和提醒模型换策略，连续第二次直接收尾（借鉴 iOS noProgressLimit=2）。
            if (callKey in executedToolCalls) {
                consecutiveNoProgress++
                if (consecutiveNoProgress >= MAX_CONSECUTIVE_NO_PROGRESS) {
                    val summary = fallbackSummarizer(userMessage, usefulObservations).ifBlank {
                        "已经用相同条件多次查询且没有新信息，建议换一个更具体的关键词或补充限定条件后再试。"
                    }
                    return Pair(summary, thinkingSteps.joinToString("\n"))
                }
                messages.add(ChatMessage(role = "assistant", content = content))
                messages.add(
                    ChatMessage(
                        role = "user",
                        content = "观察结果: 相同工具与参数刚刚已调用过，没有执行重复请求。请不要重复相同输入，换关键词/日期/范围，或基于已有结果直接给出答案。",
                    ),
                )
                return@repeat
            }
            consecutiveNoProgress = 0
            executedToolCalls.add(callKey)

            // 中央授权中间件：需要登录的工具在未登录时根本不下发给工具实现。
            val currentAccess = accessState()
            val refusal = AgentToolAccess.authorize(
                action = normalizedAction,
                loggedIn = currentAccess.loggedIn,
                currentCampus = currentAccess.campus,
                actionInput = parsed.actionInput,
            )

            val observation: String = if (refusal != null) {
                refusal
            } else {
                try {
                    executeTool(normalizedAction, parsed.actionInput).ifBlank { "工具未返回文本结果" }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    "工具执行失败（$actionLabel）：${e.message ?: e.javaClass.simpleName}。可换参数重试或换其他工具。"
                }
            }

            // 工具执行期间若发生退出登录/换号，绝不把刚拿到的观察写进下一轮发往模型的消息。
            if (!isLoopAccessUnchanged(initialAccess, accessState())) return sessionAbortAnswer()

            runCatching {
                UsageAnalyticsClient.record(
                    UsageAnalyticsEvent.AI_TOOL_INVOKED,
                    mapOf(UsageAnalyticsDimensions.TOOL to normalizedAction),
                )
            }
            collectUsefulObservation(normalizedAction, observation, usefulObservations)

            emitTrace(
                AgentTraceEvent(
                    stage = "react_step",
                    message = "观察: ${observation.take(100)}",
                    payload = observation.take(500),
                ),
            )

            val boundedObservation = boundObservationForModel(
                observation,
                config.maxObservationCharsForModel,
            )
            val liveHostContext = hostContextNow().takeIf { it.isNotBlank() }
            val observationMessage = buildString {
                append("观察结果: ").append(boundedObservation)
                if (liveHostContext != null) append("\n<host-context>").append(liveHostContext).append("</host-context>")
            }

            messages.add(ChatMessage(role = "assistant", content = content))
            messages.add(ChatMessage(role = "user", content = observationMessage))
            trimLoopMessages(messages, config.maxKeptContextMessages)
        }

        val thinking = thinkingSteps.joinToString("\n")
        val fallbackAnswer = fallbackSummarizer(userMessage, usefulObservations)
        return Pair(fallbackAnswer.ifBlank { "达到最大步骤限制（${config.maxSteps}步），请简化您的问题" }, thinking)
    }

    private suspend fun executeRegistryTool(
        actionName: String,
        actionInput: String,
        registry: ReActToolRegistry,
        application: Application,
        easRepository: EASRepository,
        timetableId: String?,
        agentProvider: AgentProvider<TimetableAgentInput, TimetableAgentOutput>,
        userMessage: String,
        onTrace: (AgentTraceEvent) -> Unit,
        onResourceCards: (List<AgentResourceCard>) -> Unit,
        confirmationGate: ConfirmationGate,
    ): String {
        val tool = registry.get(actionName)
            ?: return "未知工具：$actionName。可用工具：${registry.names().joinToString("、")}"

        val wrappingGate = ConfirmationGate { request ->
            emitTraceToMain(
                onTrace,
                AgentTraceEvent(
                    stage = ConfirmationRequestCodec.STAGE,
                    message = request.title,
                    payload = ConfirmationRequestCodec.encode(request),
                ),
            )
            confirmationGate.request(request)
        }

        return tool.execute(
            ReActToolInput(
                actionInput = actionInput,
                userMessage = userMessage,
                application = application,
                easRepository = easRepository,
                timetableId = timetableId,
                agentProvider = agentProvider,
                onTrace = onTrace,
                onResourceCards = onResourceCards,
                confirmationGate = wrappingGate,
            ),
        ) ?: ""
    }

    private suspend fun requestModelWithRetry(
        application: Application,
        requestMessages: List<ChatMessage>,
    ): String {
        val settings = cn.limpu.hita.data.repository.AiSettingsRepository(application).getSettings()
        val secretKeys = listOf(settings.customDeepSeekApiKey, settings.customOpenAiApiKey)
        val request = ChatCompletionRequest(model = LlmClient.MODEL, messages = requestMessages)
        var lastResponse: retrofit2.Response<ChatCompletionResponse>? = null
        var retryCount = 0
        val maxRetries = 3
        while (retryCount < maxRetries) {
            val currentResponse = try {
                LlmClient.chatCompletion(application, request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: IllegalStateException) {
                // 本地配置校验/用户可读错误（如未填 Key、Base URL 非法）不重试，直接交给 UI 展示。
                throw e
            } catch (e: Exception) {
                retryCount++
                if (retryCount >= maxRetries) {
                    LogUtils.w("LLM network error after $maxRetries attempts: ${e.javaClass.simpleName}")
                    throw LlmUserFacingException("模型接口网络连接失败或超时，请检查网络连接与接口 Base URL")
                }
                delay(2000L * retryCount)
                continue
            }
            lastResponse = currentResponse
            if (currentResponse.isSuccessful) break
            val code = currentResponse.code()
            if (code == 529 || code == 503 || code == 429) {
                retryCount++
                if (retryCount < maxRetries) {
                    delay(3000L * retryCount)
                }
            } else {
                break
            }
        }
        val finalResponse = lastResponse
            ?: throw LlmUserFacingException("模型接口请求失败，请检查接口配置与网络")
        if (!finalResponse.isSuccessful) {
            val errorBodyPreview = runCatching { readBoundedUtf8Body(finalResponse.errorBody(), 65_536) }.getOrNull()
            val safeBody = OpenAiEndpoint.redactSecrets(errorBodyPreview, secretKeys)
            throw LlmUserFacingException(
                OpenAiEndpoint.userMessageForHttpFailure(finalResponse.code(), safeBody, secretKeys),
            )
        }
        return finalResponse.body()?.choices?.firstOrNull()?.message?.content
            ?: throw LlmUserFacingException("模型接口返回内容为空（缺少有效的 choices.message.content），请确认渠道兼容 OpenAI Chat Completions 格式")
    }

    internal data class ParsedStep(val thought: String, val action: String, val actionInput: String)

    internal fun parseLocalReActStep(text: String): ParsedStep {
        // 修复历史 bug：原正则字面量 "<think>" 含零宽空格，导致真实 <think> 标签从未被剥离。
        val cleanedText = text
            .replace(Regex("(?is)<\\s*think\\s*>.*?</\\s*think\\s*>"), "")
            .removePrefix("```text")
            .removePrefix("```markdown")
            .trim()

        val thoughtRegex = Regex(
            """(?is)\*{0,2}(?:思考|Thought)\*{0,2}\s*[：:]\s*(.+?)(?=\r?\n[ \t]*\*{0,2}(?:动作|动作输入|答案|Action|Action Input|Final Answer)\*{0,2}\s*[：:]|$)""",
        )
        val actionRegex = Regex(
            """(?im)^[ \t]*\*{0,2}(?:动作|Action)\*{0,2}[ \t]*[：:][ \t]*([A-Za-z_][A-Za-z0-9_.-]*|[一-龥]+)""",
        )
        val actionLineFallbackRegex = Regex("""(?im)^[ \t]*\*{0,2}(?:动作|Action)\*{0,2}[ \t]*[：:][ \t]*(\S+)""")
        val actionInputRegex = Regex(
            """(?is)\*{0,2}(?:动作输入|Action Input)\*{0,2}\s*[：:]\s*(.+?)(?=\r?\n[ \t]*\*{0,2}(?:思考|动作|答案|Thought|Action|Final Answer)\*{0,2}\s*[：:]|$)""",
        )
        val answerRegex = Regex("""(?is)\*{0,2}(?:答案|Final Answer)\*{0,2}\s*[：:]\s*(.+)""")

        val thought = thoughtRegex.find(cleanedText)?.groupValues?.get(1)?.trim() ?: ""
        val action = (
            actionRegex.find(cleanedText)?.groupValues?.get(1)
                ?: actionLineFallbackRegex.find(cleanedText)?.groupValues?.get(1)
            )?.trim().orEmpty()
        val rawInput = actionInputRegex.find(cleanedText)?.groupValues?.get(1)?.trim() ?: ""
        // 若模型把 JSON 直接跟在工具名后（如「动作：get_timetable {"date_offset":1}」且无动作输入行），也提取出来。
        // 必须整行匹配取值，不能只取 (\S+) 匹配子串（后者会在空格处截止而丢掉后面的 JSON）。
        val inlineJson = if (rawInput.isBlank() && action.isNotBlank()) {
            Regex("""(?im)^[ \t]*\*{0,2}(?:动作|Action)\*{0,2}[ \t]*[：:][^\r\n]*?(\{[^\r\n]+)""")
                .find(cleanedText)
                ?.groupValues
                ?.get(1)
                ?.trim()
                .orEmpty()
        } else {
            ""
        }
        val actionInput = ReActToolArgs.cleanJsonText(rawInput.ifBlank { inlineJson })

        if (action.isBlank() && thought.isNotBlank()) {
            val answerMatch = answerRegex.find(cleanedText)
            if (answerMatch != null) {
                return ParsedStep(thought = answerMatch.groupValues[1].trim(), action = "答案", actionInput = "")
            }
        }

        if (thought.isBlank() && action.isBlank()) {
            val answerOnly = answerRegex.find(cleanedText)
            if (answerOnly != null) {
                return ParsedStep(thought = answerOnly.groupValues[1].trim(), action = "答案", actionInput = "")
            }
            return ParsedStep(thought = cleanedText.trim(), action = "答案", actionInput = "")
        }

        return ParsedStep(thought = thought, action = action, actionInput = actionInput)
    }

    private fun boundObservationForModel(observation: String, maxChars: Int): String {
        if (maxChars <= 0 || observation.length <= maxChars) return observation
        return observation.take(maxChars) +
            "\n…[工具结果共 ${observation.length} 字符，已按上下文预算截断前 $maxChars 字符；请用更精确的筛选条件或 start/end 分页参数分段读取]"
    }

    private fun trimLoopMessages(messages: MutableList<ChatMessage>, maxKept: Int) {
        if (maxKept <= 0 || messages.size <= maxKept + 2) return
        val head = messages.take(2)
        val tail = messages.takeLast(maxKept)
        messages.clear()
        messages.addAll(head)
        messages.addAll(tail)
    }

    private fun collectUsefulObservation(
        action: String,
        observation: String,
        usefulObservations: MutableList<String>,
    ) {
        val trimmed = observation.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("未知工具")) return
        if (trimmed.startsWith("{\"ok\":false")) return
        val spec = ReActToolCatalog.specFor(action)
        if (spec != null && !spec.keepInSummary) return
        usefulObservations.add(
            buildString {
                append("【")
                append(ReActToolCatalog.displayNameFor(action))
                append("】\n")
                append(trimmed.take(MAX_OBSERVATION_CHARS))
            },
        )
        while (usefulObservations.size > MAX_FALLBACK_OBSERVATIONS * 2) {
            usefulObservations.removeAt(0)
        }
    }

    private fun shouldReviewExplorationBeforeAnswer(
        executedToolCalls: Set<String>,
        alreadyForced: Boolean,
    ): Boolean {
        if (alreadyForced) return false
        val informationToolCalls = executedToolCalls.count { call ->
            val tool = call.substringBefore(":")
            tool in BROAD_DISCOVERY_TOOLS
        }
        return informationToolCalls in 1 until MIN_DISCOVERY_TOOL_CALLS_BEFORE_UNCHECKED_ANSWER
    }

    private suspend fun synthesizeFallbackAnswer(
        userMessage: String,
        usefulObservations: List<String>,
        modelRequester: suspend (List<ChatMessage>) -> String?,
    ): String {
        if (usefulObservations.isEmpty()) return ""
        val rawFallback = buildFallbackAnswer(usefulObservations)
        val prompt = buildString {
            append("请根据下面已经查到的工具结果，直接回答用户问题。")
            append("要求：不要原样粘贴工具输出；先筛选相关信息，再按条目整理；")
            append("如果资料不足以回答，要明确说明缺口；不要编造，不要输出英文状态码。\n\n")
            append("用户问题：").append(userMessage)
            append("\n\n工具结果：\n").append(rawFallback)
        }
        return try {
            modelRequester(listOf(ChatMessage(role = "user", content = prompt)))?.trim()?.takeIf { it.isNotBlank() }
                ?: rawFallback
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            rawFallback
        }
    }

    private fun buildFallbackAnswer(usefulObservations: List<String>): String {
        if (usefulObservations.isEmpty()) return ""
        return buildString {
            append("根据已查到的信息：\n\n")
            usefulObservations.takeLast(MAX_FALLBACK_OBSERVATIONS).forEachIndexed { index, observation ->
                if (index > 0) append("\n\n")
                append(observation)
            }
        }
    }

    internal fun buildHostContextJson(
        token: EASToken,
        env: AgentEnvironmentSnapshot?,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val loggedIn = token.isLogin()
        val timeStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
            .apply { timeZone = AgentWeekTime.campusTimeZone }
            .format(Date(nowMs))
        val root = JSONObject()
            .put("current_time", timeStr)
            .put("time_zone", AgentWeekTime.campusTimeZone.id)
            .put("logged_in", loggedIn)
        if (loggedIn) {
            root.put("campus", AgentToolAccess.agentCampusCode(token.campus))
                .put("campus_title", AgentToolAccess.agentCampusTitle(token.campus))
                .put("student_type", if (token.stutype == EASToken.TYPE.UNDERGRAD) "本科" else "研究生")
            if (env != null) {
                root.put("teaching_week", env.currentWeek ?: JSONObject.NULL)
                root.put(
                    "display_scope",
                    env.displayScope?.let { scope ->
                        JSONObject().put("type", scope.kind).put("name", scope.name)
                    } ?: JSONObject.NULL,
                )
            }
        }
        return root.toString()
    }

    private suspend fun emitTraceToMain(
        onTrace: (AgentTraceEvent) -> Unit,
        event: AgentTraceEvent,
    ) {
        withContext(Dispatchers.Main.immediate) {
            onTrace(event)
        }
    }

    private suspend fun emitResultToMain(
        onResult: (LlmChatResult) -> Unit,
        result: LlmChatResult,
    ) {
        withContext(Dispatchers.Main.immediate) {
            onResult(result)
        }
    }

    private const val FINAL_THOUGHT_PREVIEW_MS = 120L
    private const val MAX_REACT_STEPS = 30
    private const val MAX_OBSERVATION_CHARS = 1800
    private const val MAX_OBSERVATION_CHARS_FOR_MODEL = 8_000
    private const val MAX_LOOP_CONTEXT_MESSAGES = 24
    private const val MAX_FALLBACK_OBSERVATIONS = 6
    private const val MAX_CONSECUTIVE_NO_PROGRESS = 2
    private const val MIN_DISCOVERY_TOOL_CALLS_BEFORE_UNCHECKED_ANSWER = 2
    private val BROAD_DISCOVERY_TOOLS = setOf(
        "search_course",
        "search_external_resource",
        "web_search",
        "rag_search",
        "crawl_page",
        "crawl_site",
    )
}

private fun MutableList<AgentResourceCard>.addUnique(newCards: List<AgentResourceCard>) {
    val existingKeys = map { "${it.source}|${it.path}|${it.title}" }.toMutableSet()
    newCards.forEach { card ->
        val key = "${card.source}|${card.path}|${card.title}"
        if (existingKeys.add(key)) {
            add(card)
        }
    }
}

/**
 * 处理带附件的消息，使用智谱多模态API理解附件内容后将理解结果交给 DeepSeek ReAct 对话。
 * 透传 confirmationGate，避免含图片的对话在后续调用写工具时丢失确认通道。
 */
suspend fun LlmChatService.chatWithAttachment(
    history: List<ChatMessage>,
    attachmentBase64: String,
    attachmentMimeType: String,
    timetableId: String?,
    application: Application,
    easRepository: EASRepository,
    agentProvider: AgentProvider<TimetableAgentInput, TimetableAgentOutput>,
    onTrace: (AgentTraceEvent) -> Unit,
    onResult: (LlmChatResult) -> Unit,
    confirmationGate: ConfirmationGate = ConfirmationGate.unavailable,
) {
    withContext(Dispatchers.IO) {
        try {
            emitAttachmentTraceToMain(
                onTrace,
                AgentTraceEvent(stage = "react_start", message = "正在理解附件内容…", payload = ""),
            )

            val contentType = when {
                attachmentMimeType.startsWith("image/") -> "image_url"
                attachmentMimeType.startsWith("video/") -> "video_url"
                else -> {
                    LogUtils.e("Unsupported attachment type: $attachmentMimeType")
                    return@withContext emitAttachmentResultToMain(
                        onResult,
                        LlmChatResult.Error(
                            "不支持的附件类型：$attachmentMimeType\n\n支持的类型：\n- 图片：JPG、PNG、GIF、WebP\n- 视频：MP4、MOV\n\n注意：PDF、Word、Excel、PowerPoint 请直接上传，系统会自动本地解析",
                        ),
                    )
                }
            }

            val userMessage = history.lastOrNull { it.role == "user" }?.content ?: ""
            val textQuestion = userMessage.lines().filterNot {
                it.startsWith("[") || it.startsWith("[附件") || it.startsWith("[文件")
            }.joinToString("\n").trim()

            val attachmentContent: ZhipuContent = when (contentType) {
                "image_url" -> {
                    val imageType = when {
                        attachmentMimeType.contains("jpeg") || attachmentMimeType.contains("jpg") -> "image/jpeg"
                        attachmentMimeType.contains("png") -> "image/png"
                        attachmentMimeType.contains("gif") -> "image/gif"
                        attachmentMimeType.contains("webp") -> "image/webp"
                        else -> "image/jpeg"
                    }
                    ZhipuContent(
                        type = "image_url",
                        image_url = ZhipuImageUrl("data:$imageType;base64,$attachmentBase64"),
                    )
                }
                else -> ZhipuContent(
                    type = "video_url",
                    video_url = ZhipuVideoUrl("data:$attachmentMimeType;base64,$attachmentBase64"),
                )
            }

            val promptText = if (contentType == "image_url") {
                "请详细描述这张图片的内容，包括主要物体、场景、文字、颜色等细节。"
            } else {
                "请详细描述这个视频的主要内容，包括场景、人物、动作、关键信息等。"
            }
            val zhipuRequest = ZhipuChatRequest(
                model = "glm-4.6v-flash",
                messages = listOf(
                    ZhipuMessage(
                        role = "user",
                        content = listOf(attachmentContent, ZhipuContent(type = "text", text = promptText)),
                    ),
                ),
                stream = false,
            )

            val attachmentDescription = try {
                val response = ZhipuClient.service.chatCompletion(
                    ZhipuClient.authHeader(application),
                    zhipuRequest,
                ).awaitCancellable()

                if (!response.isSuccessful) {
                    return@withContext emitAttachmentResultToMain(
                        onResult,
                        LlmChatResult.Error("附件理解失败：HTTP ${response.code()}"),
                    )
                }
                response.body()?.choices?.firstOrNull()?.message?.content ?: "无法理解附件内容"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                LogUtils.e("chatWithAttachment error: ${e.message}", e)
                return@withContext emitAttachmentResultToMain(
                    onResult,
                    LlmChatResult.Error("附件理解失败：${e.message}"),
                )
            }

            val enhancedUserMessage = "$textQuestion\n\n[附件内容理解]\n$attachmentDescription"
            val newHistory = history.toMutableList()
            if (newHistory.isNotEmpty() && newHistory.last().role == "user") {
                newHistory[newHistory.size - 1] = ChatMessage(role = "user", content = enhancedUserMessage)
            }

            LlmChatService.chat(
                history = newHistory,
                timetableId = timetableId,
                application = application,
                easRepository = easRepository,
                agentProvider = agentProvider,
                onTrace = onTrace,
                onResult = onResult,
                confirmationGate = confirmationGate,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            LogUtils.e("chatWithAttachment error: ${e.message}", e)
            emitAttachmentResultToMain(onResult, LlmChatResult.Error("处理失败：${e.message}"))
        }
    }
}

private suspend fun emitAttachmentTraceToMain(
    onTrace: (AgentTraceEvent) -> Unit,
    event: AgentTraceEvent,
) {
    withContext(Dispatchers.Main.immediate) {
        onTrace(event)
    }
}

private suspend fun emitAttachmentResultToMain(
    onResult: (LlmChatResult) -> Unit,
    result: LlmChatResult,
) {
    withContext(Dispatchers.Main.immediate) {
        onResult(result)
    }
}

sealed class LlmChatResult {
    data class Success(
        val text: String,
        val thinking: String? = null,
        val resourceCards: List<AgentResourceCard> = emptyList(),
    ) : LlmChatResult()

    data class Error(val error: String) : LlmChatResult()
}
