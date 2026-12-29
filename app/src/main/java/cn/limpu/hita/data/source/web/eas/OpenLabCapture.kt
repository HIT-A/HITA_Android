package cn.limpu.hita.data.source.web.eas

import cn.limpu.hita.data.model.eas.EASToken
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONObject
import org.json.JSONTokener

internal data class OpenLabLesson(
    val id: String,
    val name: String,
    val lab: String,
    val address: String,
    val seat: String,
    val start: Long,
    val end: Long,
    val first: Int,
    val count: Int,
    val week: Int?,
    val estimated: Boolean,
)

internal sealed interface OpenLabCapture {
    data class Schedule(val lessons: List<OpenLabLesson>) : OpenLabCapture
    enum class Status : OpenLabCapture { PENDING, AUTH, NETWORK, SERVER, INVALID }

    companion object {
        private val clockPattern = Regex("(?:[01]\\d|2[0-3]):[0-5]\\d(?::[0-5]\\d)?")
        private val datePattern = Regex("\\d{4}-\\d{2}-\\d{2}")
        private val spaces = Regex("[\\s\\p{Cntrl}]+")
        private val bell by lazy { CampusDefaultSchedule.undergraduate(EASToken.Campus.WEIHAI) }
        private val physicsBlocks = mapOf(
            "07:45" to (1 to "09:30"), "10:05" to (3 to "11:50"),
            "13:45" to (5 to "15:30"), "16:05" to (7 to "17:50"),
            "18:40" to (9 to "20:25"), "19:00" to (9 to "20:25"),
            "20:35" to (11 to "22:30"),
        )

        fun parse(raw: String, physics: Boolean, zone: ZoneId = ZoneId.systemDefault()): OpenLabCapture {
            if (raw.length > 1_000_000) return Status.INVALID
            return try {
                val decoded = JSONTokener(raw.trim()).nextValue()
                if (decoded == "pending") return Status.PENDING
                val result = if (decoded is String) JSONObject(decoded) else decoded as? JSONObject ?: return Status.INVALID
                when (result.optString("status")) {
                    "pending" -> Status.PENDING
                    "auth" -> Status.AUTH
                    "network" -> Status.NETWORK
                    "server" -> Status.SERVER
                    "ok", "ok_page" -> {
                        val rows = result.optJSONArray("rows") ?: return Status.INVALID
                        if (rows.length() > 300) return Status.INVALID
                        val lessons = List(rows.length()) { index ->
                            parseLesson(rows.getJSONObject(index), physics, zone) ?: return Status.INVALID
                        }
                        val ids = HashSet<String>()
                        val slots = HashSet<Triple<String, Long, String>>()
                        Schedule(lessons.filter { row ->
                            (row.id.isEmpty() || ids.add(row.id)) && slots.add(Triple(row.name, row.start, row.lab))
                        }.sortedWith(compareBy(OpenLabLesson::start, OpenLabLesson::name)))
                    }
                    else -> Status.INVALID
                }
            } catch (_: org.json.JSONException) {
                Status.INVALID
            } catch (_: java.time.DateTimeException) {
                Status.INVALID
            }
        }

        private fun JSONObject.field(key: String): String = when (val value = opt(key)) {
            is String, is Number -> value.toString().replace(spaces, " ").trim().take(240)
            else -> ""
        }

        private fun parseLesson(row: JSONObject, physics: Boolean, zone: ZoneId): OpenLabLesson? {
            if (row.opt("subjectName") !is String) return null
            val name = row.field("subjectName").takeIf(String::isNotEmpty) ?: return null
            val day = row.field("classDate").takeIf(datePattern::matches)?.let(LocalDate::parse) ?: return null
            val rawStart = row.field("startTime").takeIf(clockPattern::matches) ?: return null
            val start = LocalTime.parse(if (physics) when (val hhmm = rawStart.take(5)) {
                "08:00" -> "07:45"
                "14:00" -> "13:45"
                else -> hhmm
            } else rawStart)
            val block = physicsBlocks[start.toString()].takeIf { physics }
            var finish = block?.second?.let(LocalTime::parse)
            var first = block?.first ?: 0
            var count = if (block == null) 0 else 2
            if (!physics) {
                val firstIndex = bell.indexOfFirst { it.from.toMills() == start.toSecondOfDay() * 1000L }
                val explicit = row.field("endTime").takeIf(clockPattern::matches)?.let(LocalTime::parse)
                    ?.takeIf { it.isAfter(start) }
                if (explicit != null) {
                    finish = explicit
                    val last = bell.indexOfFirst { it.to.toMills() == explicit.toSecondOfDay() * 1000L }
                    if (firstIndex >= 0 && last >= firstIndex) {
                        first = firstIndex + 1
                        count = last - firstIndex + 1
                    }
                } else if (firstIndex >= 0) {
                    val last = (firstIndex or 1).coerceAtMost(bell.lastIndex)
                    val end = bell[last].to
                    finish = LocalTime.of(end.hour, end.minute)
                    first = firstIndex + 1
                    count = last - firstIndex + 1
                }
            }
            val estimated = finish == null
            val end = finish ?: start.plusMinutes(105).takeIf { it.isAfter(start) } ?: return null
            val from = day.atTime(start).atZone(zone).toInstant().toEpochMilli()
            val to = day.atTime(end).atZone(zone).toInstant().toEpochMilli()
            if (to <= from) return null
            return OpenLabLesson(
                id = row.field("scheduleId").takeUnless { it == "0" }.orEmpty(),
                name = name,
                lab = row.field("labName"),
                address = row.field("labAddress"),
                seat = row.field("tableNo").takeUnless { it == "0" }.orEmpty(),
                start = from, end = to, first = first, count = count,
                week = row.field("eduWeek").toIntOrNull()?.takeIf { it in 1..53 },
                estimated = estimated,
            )
        }
    }
}
