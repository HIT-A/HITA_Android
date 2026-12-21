package cn.limpu.hita.data.repository

import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.source.web.eas.AcademicCalendarPeriod
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Unknown/outside a personal timetable is not evidence of a university vacation. */
object TimetableCalendarTitle {
    data class Result(val week: Int? = null, val vacation: Boolean = false)
    private val zone = ZoneId.of("Asia/Shanghai")

    private fun matchingTerm(table: Timetable, periods: List<AcademicCalendarPeriod>): AcademicCalendarPeriod? {
        val campus = table.code?.substringBefore(':')
        if (campus !in setOf("BENBU", "SHENZHEN", "WEIHAI")) return null
        val start = Instant.ofEpochMilli(table.startTime.time).atZone(zone).toLocalDate().toEpochDay()
        return periods.firstOrNull { it.campus == campus && !it.vacation && it.startDay == start }
    }

    // 选周与深圳标题共用官方校历。表尾可能是最后一节课，也可能是寒假中的个人日程。
    internal fun displayEndMillis(table: Timetable, periods: List<AcademicCalendarPeriod>): Long {
        val term = matchingTerm(table, periods)
        if (term == null || term.campus != "SHENZHEN") return table.endTime.time
        return LocalDate.ofEpochDay(term.endDay + 1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
    }

    fun resolve(timetables: List<Timetable>, atMillis: Long, periods: List<AcademicCalendarPeriod>): Result {
        val day = Instant.ofEpochMilli(atMillis).atZone(zone).toLocalDate().toEpochDay()
        for (table in timetables.sortedBy { it.startTime.time }) {
            val term = matchingTerm(table, periods)
            if (term != null) {
                if (term.contains(day)) return Result(week = ((day - term.startDay) / 7 + 1).toInt())
                continue
            }
            // 周次判定与今日页共用 getWeekNumber：原样比较毫秒边界时，
            // 表起点残留的秒会让同一页被判「非所选学期」而今日显示「第1周」。
            val week = table.getWeekNumber(atMillis)
            if (week > 0) return Result(week = week)
        }
        val campuses = timetables.map { it.code?.substringBefore(':') }.toSet()
        val knownCampuses = campuses.isNotEmpty() && campuses.all { it in setOf("BENBU", "SHENZHEN", "WEIHAI") }
        return Result(vacation = knownCampuses && campuses.all { campus ->
            periods.any { it.campus == campus && it.vacation && it.contains(day) } &&
                periods.none { it.campus == campus && !it.vacation && it.contains(day) }
        })
    }
}
