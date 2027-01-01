package cn.limpu.hita.agent.llm

import java.util.Locale
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * OpenAI 兼容（Chat Completions `/chat/completions`）接口配置与纯函数安全校验。
 *
 * 规则参考 OpenAI 官方 SDK 与 RikkaHub/New API 约定：
 * - Base URL 不含尾斜杠；客户端在 Base 后追加 `/chat/completions` 或 `/models`（Base 本身含 `/v1` 等前缀）。
 * - 用户直接粘贴完整 `…/chat/completions` 时自动去重，不会拼出 `…/chat/completions/chat/completions`。
 * - 公网/局域网接口强制 HTTPS；HTTP 仅允许本机回环（localhost / 127.0.0.1 / ::1）用于本机模型或本地调试。
 */
data class OpenAiEndpoint private constructor(
    val baseUrl: String,
    val isLoopbackHttp: Boolean,
) {
    val chatCompletionsUrl: String get() = "$baseUrl/chat/completions"
    val modelsUrl: String get() = "$baseUrl/models"

    companion object {
        fun parse(raw: String): OpenAiEndpoint {
            val error = validateBaseUrl(raw)
            require(error == null) { error ?: "Base URL 不合法" }
            val httpUrl = raw.trim().toHttpUrlOrNull()!!
            val loopbackHttp = httpUrl.scheme == "http"
            val cleanWithoutQuery = httpUrl.newBuilder()
                .query(null)
                .fragment(null)
                .build()
                .toString()
            val trimmedPath = cleanWithoutQuery.trimEnd('/')
            val base = if (trimmedPath.endsWith("/chat/completions")) {
                trimmedPath.removeSuffix("/chat/completions").trimEnd('/')
            } else {
                trimmedPath
            }
            return OpenAiEndpoint(baseUrl = base, isLoopbackHttp = loopbackHttp)
        }

        /** 返回 null 表示合法；否则返回给用户的具体中文原因。 */
        fun validateBaseUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return "请填写接口 Base URL（例如 https://中转域名/v1）"
            if (trimmed.length > 2048) return "Base URL 过长（最多 2048 字符）"
            if (trimmed.contains(Regex("\\s"))) return "Base URL 内不能包含空格或换行"
            val url: HttpUrl = trimmed.toHttpUrlOrNull()
                ?: return "Base URL 格式不正确（示例：https://api.example.com/v1）"
            if (url.scheme != "https" && url.scheme != "http") {
                return "Base URL 仅支持 http:// 或 https:// 协议"
            }
            if (url.username.isNotEmpty() || url.password.isNotEmpty()) {
                return "Base URL 不能携带用户名/密码，请把密钥填写在 API Key 输入框"
            }
            if (url.encodedQuery != null || url.encodedFragment != null) {
                return "Base URL 不要附带 ? 查询参数或 # 锚点，请填写到 /v1 或完整 /chat/completions 路径"
            }
            if (url.scheme == "http" && !isLoopbackHost(url.host)) {
                return "公网或局域网接口必须使用 https://；明文 HTTP 仅允许本机回环地址（localhost / 127.0.0.1）"
            }
            if (url.host.isBlank()) return "Base URL 缺少有效主机名"
            return null
        }

        private fun isLoopbackHost(host: String): Boolean {
            val h = host.lowercase(Locale.ROOT).trimEnd('.')
            return h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "[::1]"
        }

        fun validateApiKey(raw: String): String? {
            val key = normalizeApiKey(raw)
            if (key.isEmpty()) return "请填写 API Key（本地无鉴权服务可填任意占位字符串，如 ollama）"
            if (key.length > 512) return "API Key 过长（最多 512 字符）"
            if (key.any { it.isWhitespace() || it.isISOControl() }) return "API Key 不能包含空格或换行，请检查是否一次粘贴了多把 Key"
            return null
        }

        fun normalizeApiKey(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.startsWith("Bearer ", ignoreCase = true)) {
                trimmed.substring(7).trim()
            } else {
                trimmed
            }
        }

        fun validateModelName(raw: String): String? {
            val model = raw.trim()
            if (model.isEmpty()) return "请填写模型名称（可点击「测试连接并拉取模型」从列表选择）"
            if (model.length > 128) return "模型名称过长（最多 128 字符）"
            if (!MODEL_PATTERN.matches(model)) return "模型名仅支持字母、数字以及 . _ / : -（例如 openai/gpt-4o、deepseek-chat）"
            return null
        }

        fun bearerHeader(apiKey: String): String = "Bearer ${normalizeApiKey(apiKey)}"

        /** 掩码展示：任何情况下都不回显完整密钥，短密钥完全不回显首尾字符。 */
        fun maskApiKey(raw: String): String {
            val key = normalizeApiKey(raw)
            if (key.isEmpty()) return "未填写"
            if (key.length < 12) return "••••••••"
            return key.take(3) + "••••••" + key.takeLast(4)
        }

        fun redactSecrets(raw: String?, apiKeys: List<String> = emptyList(), maxChars: Int = 300): String {
            if (raw.isNullOrBlank()) return ""
            var result: String = raw
            val sortedKeys = apiKeys.map { normalizeApiKey(it) }.filter { it.isNotBlank() }.sortedByDescending { it.length }
            for (key in sortedKeys) {
                if (key.isNotBlank()) result = result.replace(key, "•••")
            }
            result = result
                .replace(Regex("""sk-[A-Za-z0-9_-]{8,}"""), "sk-****")
                .replace(Regex("""(?i)bearer\s+[A-Za-z0-9._~+/=-]{8,}"""), "Bearer ****")
            return result.take(maxChars)
        }

        fun parseErrorDetail(rawBody: String?, apiKeys: List<String> = emptyList()): String? {
            val raw = rawBody?.trim().orEmpty()
            if (raw.isEmpty()) return null
            val json = runCatching { JSONObject(raw) }.getOrNull()
            val fromJson: String? = if (json != null) {
                val errObj = json.optJSONObject("error")
                val msg1 = errObj?.optString("message").orEmpty().trim().takeIf { s: String -> s.isNotEmpty() }
                val msg2 = json.optString("message").orEmpty().trim().takeIf { s: String -> s.isNotEmpty() }
                val code = errObj?.optString("code").orEmpty().trim().takeIf { s: String -> s.isNotEmpty() }
                msg1 ?: msg2 ?: code
            } else {
                null
            }
            val detail = fromJson ?: raw.takeIf { it.startsWith("<").not() && it.length <= 200 }
            return detail?.let { redactSecrets(it, apiKeys, maxChars = 200) }?.takeIf { it.isNotBlank() }
        }

        fun userMessageForHttpFailure(code: Int, rawBody: String?, apiKeys: List<String> = emptyList()): String {
            val prefix = when {
                code in 300..399 -> "接口返回重定向（HTTP $code），已阻止自动跳转保护密钥；请填写最终接口地址"
                code == 401 || code == 403 -> "接口鉴权失败（HTTP $code），请检查自定义 API Key 是否正确或额度权限"
                code == 404 -> "接口路径不存在（HTTP 404），请检查 Base URL 是否包含正确的 /v1 前缀"
                code == 429 -> "请求过于频繁或额度受限（HTTP 429）"
                code in 500..599 -> "模型服务暂时不可用（HTTP $code）"
                else -> "模型接口请求失败（HTTP $code）"
            }
            val detail = parseErrorDetail(rawBody, apiKeys)
            return if (detail != null && code !in 300..399) "$prefix：$detail".take(300) else prefix
        }

        /** 解析 OpenAI `/models` 响应（`{"object":"list","data":[{"id":"..."}]}`）；非合法结构返回 null。 */
        fun parseModelsOrNull(rawBody: String): List<String>? {
            val json = runCatching { JSONObject(rawBody.trim()) }.getOrNull() ?: return null
            val data = json.optJSONArray("data") ?: return null
            val ids = LinkedHashSet<String>()
            var i = 0
            while (i < data.length() && ids.size < MAX_MODEL_IDS) {
                val item = data.optJSONObject(i)
                val id = item?.optString("id").orEmpty().trim()
                if (id.isNotEmpty()) ids.add(id)
                i++
            }
            return ids.toList()
        }

        fun isValidModelIdValue(id: String): Boolean = MODEL_PATTERN.matches(id.trim())

        private val MODEL_PATTERN = Regex("""^[A-Za-z0-9][A-Za-z0-9._/:-]{0,127}$""")
        private const val MAX_MODEL_IDS = 500
    }
}

/** 携带已完成密钥脱敏与长度限制的用户可读错误信息。 */
class LlmUserFacingException(message: String) : IllegalStateException(message)
