package cn.limpu.hita.agent.tools

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

data class TimetableDayRange(
    val fromMs: Long,
    val toMs: Long,
    val days: Int,
    val dateLabel: String,
)

/** `get_timetable` 日期解析：优先读取模型传入的 JSON 参数，缺失时才从用户自然语言推断。 */
object TimetableQueryArgs {

    fun resolve(actionInput: String, userMessage: String, nowMs: Long = System.currentTimeMillis()): TimetableDayRange {
        val obj = ReActToolArgs.parseObject(actionInput)
        val baseStartMs = explicitStartMs(obj, nowMs) ?: run {
            val fallbackOffset = ToolHelper.parseDayOffset(userMessage)
            Calendar.getInstance().apply {
                timeInMillis = nowMs
                add(Calendar.DAY_OF_MONTH, fallbackOffset)
                startOfDay(this)
            }.timeInMillis
        }
        val days = (ReActToolArgs.optInt(obj, "days") ?: 1).coerceIn(1, 14)
        val endCal = Calendar.getInstance().apply {
            timeInMillis = baseStartMs
            add(Calendar.DAY_OF_MONTH, days)
        }
        val dateLabel = SimpleDateFormat("yyyy-MM-dd EEEE", Locale.CHINA)
            .format(java.util.Date(baseStartMs))
        return TimetableDayRange(
            fromMs = baseStartMs,
            toMs = endCal.timeInMillis,
            days = days,
            dateLabel = if (days == 1) dateLabel else "$dateLabel 起共 ${days} 天",
        )
    }

    private fun explicitStartMs(obj: org.json.JSONObject?, nowMs: Long): Long? {
        if (obj == null) return null
        val dateText = ReActToolArgs.optString(obj, "date", "day")
        if (dateText.isNotBlank()) {
            val normalized = dateText.trim().replace('/', '-')
            val formats = listOf("yyyy-MM-dd", "yyyy-M-d")
            for (pattern in formats) {
                val sdf = SimpleDateFormat(pattern, Locale.ROOT).apply { isLenient = false }
                val date = runCatching { sdf.parse(normalized) }.getOrNull()
                if (date != null) {
                    val cal = Calendar.getInstance().apply {
                        timeInMillis = date.time
                        startOfDay(this)
                    }
                    return cal.timeInMillis
                }
            }
        }
        val offset = ReActToolArgs.optInt(obj, "date_offset", "day_offset", "offset")
        if (offset != null) {
            return Calendar.getInstance().apply {
                timeInMillis = nowMs
                add(Calendar.DAY_OF_MONTH, offset)
                startOfDay(this)
            }.timeInMillis
        }
        return null
    }

    private fun startOfDay(cal: Calendar) {
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
    }
}
