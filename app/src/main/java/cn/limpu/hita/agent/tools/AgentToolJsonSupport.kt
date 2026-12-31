package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.gateway.AgentWeekTime
import java.text.SimpleDateFormat
import java.util.Date
import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.putTextIfPresent(key: String, value: String?): JSONObject {
    if (!value.isNullOrBlank()) put(key, value)
    return this
}

internal fun stringJsonArray(values: List<String>): JSONArray {
    val arr = JSONArray()
    values.forEach { arr.put(it) }
    return arr
}

internal fun formatAgentDate(ms: Long, pattern: String): String =
    SimpleDateFormat(pattern, java.util.Locale.ROOT)
        .apply { timeZone = AgentWeekTime.campusTimeZone }
        .format(Date(ms))

internal fun formatHmFromMs(ms: Long): String = formatAgentDate(ms, "HH:mm")
