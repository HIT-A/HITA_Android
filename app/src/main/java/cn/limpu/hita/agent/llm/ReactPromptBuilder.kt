package cn.limpu.hita.agent.llm

import android.content.Context
import cn.limpu.hita.agent.tools.ReActToolCatalog
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Builds the ReAct system prompt from `assets/react_system_prompt.txt` and dynamic registry metadata. */
object ReactPromptBuilder {

    private const val TEMPLATE_PATH = "react_system_prompt.txt"

    @Volatile private var cachedTemplate: String? = null

    fun build(
        context: Context,
        userMessage: String,
        history: List<ChatMessage>,
        loggedIn: Boolean = true,
        hostContextJson: String = "",
        toolsSection: String = ReActToolCatalog.buildPromptSection(ReActToolCatalog.defaultSpecs),
    ): String {
        return render(
            template = loadTemplate(context),
            nowMillis = System.currentTimeMillis(),
            userMessage = userMessage,
            history = history,
            loggedIn = loggedIn,
            hostContextJson = hostContextJson,
            toolsSection = toolsSection,
        )
    }

    /**
     * 纯函数模板渲染（可 JVM 单测）：
     * - 工具清单来自 [toolsSection]（由注册表 descriptors 生成），不再手抄维护；
     * - 未登录（loggedIn=false）时不注入任何历史对话，防止退出登录后把旧会话里的成绩/电话等私密问答带进提示词。
     */
    internal fun render(
        template: String,
        nowMillis: Long,
        userMessage: String,
        history: List<ChatMessage>,
        loggedIn: Boolean,
        hostContextJson: String,
        toolsSection: String,
    ): String {
        val zone = TimeZone.getTimeZone("Asia/Shanghai")
        val now = Calendar.getInstance(zone).apply { timeInMillis = nowMillis }
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).apply { timeZone = zone }
        val weekdayLabel = run {
            val idx = (now.get(Calendar.DAY_OF_WEEK) - Calendar.MONDAY + 7) % 7
            listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")[idx]
        }
        val dateStr = "${dateFormat.format(Date(nowMillis))} $weekdayLabel"

        var prompt = template
            .replace("{{DATE}}", dateStr)
            .replace("{{YEAR}}", now.get(Calendar.YEAR).toString())
            .replace("{{MONTH}}", (now.get(Calendar.MONTH) + 1).toString())
            .replace("{{DAY}}", now.get(Calendar.DAY_OF_MONTH).toString())
            .replace("{{HOUR}}", now.get(Calendar.HOUR_OF_DAY).toString())
            .replace("{{MINUTE}}", now.get(Calendar.MINUTE).toString())
            .replace("{{USER_MESSAGE}}", userMessage)
            .replace("{{TOOLS}}", toolsSection)
            .replace(
                "{{HOST_CONTEXT}}",
                if (hostContextJson.isNotBlank()) "<host-context>$hostContextJson</host-context>" else "",
            )

        val historySection = if (loggedIn && history.size > 1) {
            buildString {
                append("【对话历史（同一登录会话内参考）】\n")
                history.filter { it.role == "user" || it.role == "assistant" }
                    .takeLast(6)
                    .forEach { msg ->
                        val role = if (msg.role == "user") "用户" else "助手"
                        append("$role：${msg.content.take(300)}\n")
                    }
                append("\n")
            }
        } else {
            ""
        }

        return prompt.replace("{{HISTORY}}", historySection)
    }

    private fun loadTemplate(context: Context): String {
        return cachedTemplate ?: synchronized(this) {
            cachedTemplate ?: context.assets.open(TEMPLATE_PATH).bufferedReader().use { it.readText() }.also {
                cachedTemplate = it
            }
        }
    }

    fun invalidateCache() {
        cachedTemplate = null
    }
}
