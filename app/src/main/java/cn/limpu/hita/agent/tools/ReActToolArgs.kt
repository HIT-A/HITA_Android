package cn.limpu.hita.agent.tools

import org.json.JSONObject

/** ReAct 工具入参解析：剥掉模型常见的 markdown 代码围栏与包裹说明，用真 JSON 解析替代脆弱正则。 */
object ReActToolArgs {

    fun cleanJsonText(raw: String): String {
        val trimmed = raw.trim()
        val unfenced = trimmed
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        return unfenced
    }

    fun parseObject(raw: String): JSONObject? {
        val cleaned = cleanJsonText(raw)
        if (cleaned.isEmpty()) return null
        runCatching { return JSONObject(cleaned) }
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start >= 0 && end > start) {
            runCatching { return JSONObject(cleaned.substring(start, end + 1)) }
        }
        return null
    }

    fun optString(obj: JSONObject?, vararg keys: String): String {
        if (obj == null) return ""
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val value = obj.opt(key)?.toString()?.trim()
            if (!value.isNullOrEmpty() && value != "null") return value
        }
        return ""
    }

    fun optInt(obj: JSONObject?, vararg keys: String): Int? {
        if (obj == null) return null
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            when (val value = obj.opt(key)) {
                is Int -> return value
                is Long -> return value.toInt()
                is Number -> return value.toInt()
                is String -> value.trim().toIntOrNull()?.let { return it }
            }
        }
        return null
    }

    fun optBoolean(obj: JSONObject?, vararg keys: String): Boolean? {
        if (obj == null) return null
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            when (val value = obj.opt(key)) {
                is Boolean -> return value
                is String -> {
                    if (value.equals("true", ignoreCase = true)) return true
                    if (value.equals("false", ignoreCase = true)) return false
                }
            }
        }
        return null
    }

    /**
     * 单关键词类工具的入参：优先按给定键取 JSON 字符串值。
     * 输入以 `{` 开头却不是合法 JSON 时返回空串（由工具返回缺少参数错误），绝不把 `{...` 残片当关键词发给远端。
     */
    fun stringParam(raw: String, keys: List<String>, allowPlainTextFallback: Boolean = true): String {
        val obj = parseObject(raw)
        if (obj != null) return optString(obj, *keys.toTypedArray())
        val trimmed = raw.trim()
        if (!allowPlainTextFallback) return ""
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) return ""
        return trimmed.trim('"').trim()
    }
}
