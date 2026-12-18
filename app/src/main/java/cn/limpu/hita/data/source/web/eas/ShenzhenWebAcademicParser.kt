package cn.limpu.hita.data.source.web.eas

import cn.limpu.hita.data.model.eas.CourseItem
import cn.limpu.hita.data.model.eas.ExamItem
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.TimeInDay
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.data.model.classroom.BuildingItem
import cn.limpu.hita.data.model.classroom.ClassroomItem
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.json.JSONObject
import org.jsoup.Jsoup
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

/** Pure parsers for the read-only Shenzhen Web EAS endpoints. */
internal object ShenzhenWebAcademicParser {
    fun parseStartDate(body: String): LocalDate? = rows(body)
        .mapNotNull {
            first(
                it,
                "RQ", "rq",
                "DQRQ", "dqrq",
                "RQ1", "rq1",
                "KSRQ", "ksrq"
            ).toLocalDateOrNull()
        }
        .minOrNull()

    fun parseScheduleStructure(body: String): MutableList<TimePeriodInDay>? {
        val result = rows(body).mapNotNull { row ->
            val order = first(row, "XJ", "xj", "KS", "ks", "DJ", "dj").toIntOrNull()
                ?: return@mapNotNull null
            val start = parseTime(first(row, "KSSJ", "kssj")) ?: return@mapNotNull null
            val end = parseTime(first(row, "JSSJ", "jssj")) ?: return@mapNotNull null
            order to TimePeriodInDay(start, end)
        }.sortedBy { it.first }.map { it.second }.toMutableList()
        return result.takeIf { it.isNotEmpty() }
    }

    fun parseSelectedSubjects(body: String): MutableList<TermSubject>? {
        val root = parse(body) ?: return null
        val selected = when {
            root.isJsonObject && root.asJsonObject.get("yxkcList")?.isJsonArray == true ->
                root.asJsonObject.getAsJsonArray("yxkcList")
            root.isJsonObject && root.asJsonObject.get("yxkcList")?.isJsonObject == true ->
                root.asJsonObject.getAsJsonObject("yxkcList").getAsJsonArray("list") ?: JsonArray()
            else -> rowsElement(root)
        }
        return buildList<TermSubject> {
            selected.forEach { element ->
                val row = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val code = first(row, "kcdm", "KCDM")
                val name = first(row, "kcmc", "KCMC")
                if (code.isBlank() && name.isBlank()) return@forEach
                add(TermSubject().apply {
                    this.code = code.ifBlank { null }
                    this.name = name
                    this.school = first(row, "kkyxmc", "KKYXMC").ifBlank { null }
                    this.teacher = first(row, "dgjsmc", "DGJSMC", "jsmc", "JSMC").ifBlank { null }
                    this.credit = first(row, "xf", "XF").toFloatOrNull() ?: 0f
                    this.key = first(row, "rwh", "RWH", "id", "ID").ifBlank { null }
                    this.field = first(row, "kclbmc", "KCLBMC").ifBlank { null }
                    this.selectCategory = first(
                        row, "rwlxmc", "RWLXMC", "xkfsmc", "XKFSMC", "xklbmc", "XKLBMC"
                    ).ifBlank { null }
                    this.nature = first(row, "kcxzmc", "KCXZMC").ifBlank { null }
                    this.type = when {
                        first(row, "rwlxmc", "RWLXMC").contains("MOOC", true) -> TermSubject.TYPE.MOOC
                        this.nature == "必修" -> TermSubject.TYPE.COM_A
                        this.nature == "限选" -> TermSubject.TYPE.OPT_A
                        else -> TermSubject.TYPE.OPT_B
                    }
                })
            }
        }.toMutableList()
    }

    fun parseTimetable(
        body: String,
        subjects: List<TermSubject>,
        onUnscheduled: () -> Unit = {},
        onInvalid: (String) -> Unit = {},
    ): List<CourseItem>? {
        fun reject(reason: String): List<CourseItem>? {
            onInvalid(reason)
            return null
        }
        val parsed = parse(body.trimStart('\uFEFF', ' ', '\n', '\r', '\t')) ?: return reject("网页未返回课表数据")
        if (!parsed.isJsonObject && !parsed.isJsonArray) return reject("网页响应格式异常")
        val rows = rowsElement(parsed)
        if (parsed.isJsonObject && rows.size() == 0 &&
            parsed.asJsonObject.entrySet().none { it.key in setOf("data", "rows", "list", "content", "result", "resultData") && it.value.isJsonArray }
        ) return reject("网页没有返回课程列表")
        val metadata = subjects.flatMap { subject ->
            listOfNotNull(
                subject.key?.takeIf { it.isNotBlank() }?.let { it to subject },
                subject.code?.takeIf { it.isNotBlank() }?.let { it to subject }
            )
        }.toMap()

        // 同一个教学任务有时既按周段返回又按单周返回，按实际课次合并。
        data class Arrangement(
            val task: String, val code: String?, val name: String, val teacher: String?, val room: String?,
            val weekday: Int, val begin: Int, val end: Int, val notes: String?,
        )
        val courses = linkedMapOf<Arrangement, CourseItem>()
        rows.forEachIndexed { index, element ->
            val line = "第${index + 1}行"
            val row = element.takeIf { it.isJsonObject }?.asJsonObject ?: return reject("${line}不是课程记录")
            val task = first(row, "RWH", "rwh")
            val detailLines = scheduleLines(first(row, "SKSJ", "sksj"))
            val detailName = detailLines.firstOrNull()
            val meta = metadata[task]
            val code = first(row, "KCDM", "kcdm").ifBlank {
                meta?.code?.takeIf { it.isNotBlank() } ?: inferCourseCode(task)
            }
            val rawName = detailName?.takeIf { it.startsWith("【实验】") }
                ?: meta?.name?.takeIf { it.isNotBlank() }
                ?: first(row, "KCMC", "kcmc").ifBlank { detailName }
            val weekText = first(row, "ZC", "zc")
            val beginText = periodField(row, "KSJC", "ksjc", "QSJC", "qsjc")
            val endText = periodField(row, "JSJC", "jsjc", "ZZJC", "zzjc")
            val weekday = timetableWeekday(row)
            val gridKey = first(row, "KEY", "key")
            val bracketValues = detailLines.flatMap { lineText ->
                Regex("[\\[【]([^\\]】]+)[\\]】]").findAll(lineText).map { it.groupValues[1].trim() }.toList()
            }
            val descriptions = bracketValues + detailLines
            val noPeriods = beginText.isEmpty() && endText.isEmpty()
            val noWeeks = (weekText.isBlank() || weekText.all { it == '0' }) && descriptions.none { looksLikeWeeks(it) }
            val noIdentity = task.isBlank() && code == null
            val note = detailName?.substringBefore('：')?.substringBefore(':')?.trim()
            if (noIdentity && (note == "备注" || note == "说明")) return@forEachIndexed
            // 总课表的备注格也可能包含周次文字，不能把带有课程标识或节次字段的行当备注。
            if (gridKey.equals("bz", true) && noIdentity && noPeriods && weekday == null &&
                first(row, "KCMC", "kcmc").isBlank()
            ) return@forEachIndexed
            // 总课表也含有课号但完全未排时间的记录，不能生成课次或阻断其它课程。
            // 只要有星期、网格、周次或节次线索，就继续按真实课次严格校验。
            if (noPeriods && noWeeks && weekday == null && !keyedPeriod(gridKey) &&
                first(row, "XQJ", "xqj") in emptyPeriod && descriptions.none { "节" in it || "星期" in it }
            ) {
                if (!noIdentity || first(row, "KCMC", "kcmc").isNotBlank()) onUnscheduled()
                return@forEachIndexed
            }
            if (rawName == null) {
                if (noIdentity && noWeeks) return@forEachIndexed
                return reject("${line}缺少课程名称")
            }
            // KEY 的 jc 是网格序号，不是实际节次。只允许唯一且与已有字段一致的描述补齐缺项。
            fun invalidPeriod(why: String) = reject("${line}节次不完整（$why）")
            val needsPeriod = beginText.isEmpty() || endText.isEmpty()
            val periods = if (needsPeriod) descriptions.mapNotNull(::displayPeriod).distinct() else emptyList()
            if (periods.size > 1) return invalidPeriod("描述中有多个时段")
            val period = periods.singleOrNull()
            if (noPeriods && period == null) return invalidPeriod("缺少起止节次")
            val begin = if (beginText.isEmpty()) period?.first else periodNumber(beginText)
            val end = if (endText.isEmpty()) period?.last else periodNumber(endText)
            if (begin == null) return invalidPeriod(if (beginText.isEmpty()) "缺少起始节次" else "起始节次无效")
            if (end == null) return invalidPeriod(if (endText.isEmpty()) "缺少结束节次" else "结束节次无效")
            if (begin <= 0 || end < begin) return invalidPeriod("起止范围无效")
            if (period != null && (begin != period.first || end != period.last)) return invalidPeriod("与文字描述不一致")
            if (weekday == null) return reject("${line}星期无效")
            val weeks = if (weekText.isNotBlank()) {
                parseWeeks(weekText)
            } else {
                descriptions.filter { it.contains("周") }
                    .map(::parseWeeks).filter { it.isNotEmpty() }.distinct().singleOrNull().orEmpty()
            }
            if (weeks.isEmpty()) return reject("${line}周次无效")

            val arrangementTeacher = if (rawName.startsWith("【实验】")) {
                null
            } else {
                bracketValues.firstOrNull { value ->
                    !looksLikeWeeks(value) && !looksLikePeriods(value) && !looksLikeClassroom(value)
                }
            }
            val teacher = arrangementTeacher ?: meta?.teacher?.takeIf { it.isNotBlank() }
            val classroom = bracketValues.lastOrNull { value ->
                !looksLikeWeeks(value) && !looksLikePeriods(value) && value != teacher
            }

            val notes = first(row, "KCWZSM", "kcwzsm").ifBlank { null }
            val key = Arrangement(task, code, rawName, teacher, classroom, weekday, begin, end, notes)
            val course = courses.getOrPut(key) {
                CourseItem().apply {
                    this.code = code
                    name = rawName
                    this.rawName = rawName
                    this.weeks = mutableListOf()
                    this.teacher = teacher
                    this.classroom = classroom
                    this.notes = notes
                    dow = weekday
                    this.begin = begin
                    last = end - begin + 1
                }
            }
            course.weeks.addAll(weeks)
        }
        return courses.values.onEach { it.weeks = it.weeks.distinct().sorted().toMutableList() }.toList()
    }

    fun parseExams(body: String, term: TermItem): List<ExamItem>? {
        val parsed = parse(body) ?: return null
        return rowsElement(parsed).mapNotNull { element ->
            val row = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val name = first(row, "KCMC", "kcmc")
            val date = parseExamDate(first(row, "KSRQ", "ksrq"))
            val time = first(row, "KSJTSJ", "ksjtsj")
            if (name.isBlank() || date.isBlank() || time.isBlank()) return@mapNotNull null
            ExamItem().apply {
                courseName = name
                examDate = date
                examTime = time
                examType = first(row, "KSSJDMC", "kssjdmc").ifBlank { "考试" }
                examLocation = listOf(
                    first(row, "JXLMC", "jxlmc"),
                    first(row, "JXCDMC", "jxcdmc", "CDMC", "cdmc"),
                    first(row, "ZWH", "zwh").takeIf { it.isNotBlank() }?.let { "座位 $it" }.orEmpty()
                ).filter { it.isNotBlank() }.distinct().joinToString(" ")
                termName = term.name
                termId = term.id
                campusName = "深圳校区"
            }
        }
    }

    // Empty lists (including the legacy {}) are valid. A failed business response has no usable schedule.
    private fun classroomResponse(body: String): JsonElement? {
        val root = parse(body) ?: return null
        if (root.isJsonArray) return root
        if (!root.isJsonObject) return null
        val obj = root.asJsonObject
        if (first(obj, "success").equals("false", ignoreCase = true)) return null
        val code = first(obj, "code")
        if (code.isNotBlank() && code != "0" && code != "200") return null
        return root
    }

    fun parseBuildings(body: String): List<BuildingItem>? {
        val parsed = classroomResponse(body) ?: return null
        return rowsElement(parsed).mapNotNull { element ->
            val row = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val id = first(row, "DM", "dm")
            if (id.isBlank()) return@mapNotNull null
            BuildingItem().apply {
                this.id = id
                this.name = first(row, "MC", "mc").ifBlank { id }
            }
        }
    }

    fun parseClassrooms(leftBody: String, occupancyBody: String): List<ClassroomItem>? {
        val left = classroomResponse(leftBody) ?: return null
        val occupancy = classroomResponse(occupancyBody) ?: return null
        val schedules = mutableMapOf<String, MutableList<JSONObject>>()
        rowsElement(occupancy).forEach { element ->
            val row = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
            val room = first(row, "CDDM", "cddm")
            val weekday = first(row, "XQJ", "xqj").toIntOrNull()
            val period = first(row, "XJ", "xj").toIntOrNull()
            val occupied = listOf(
                first(row, "PKBJ", "pkbj"),
                first(row, "JYBJ", "jybj"),
                first(row, "PKJYBJ", "pkjybj")
            ).any { it.isNotBlank() && it != "0" && it != "否" }
            if (room.isBlank() || weekday == null || period == null || !occupied) return@forEach
            schedules.getOrPut(room) { mutableListOf() }.add(JSONObject().apply {
                put("XQJ", weekday)
                put("XJ", period)
                put("PKBJ", "占用")
            })
        }

        return rowsElement(left).mapNotNull { element ->
            val row = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val id = first(row, "DM", "dm")
            if (id.isBlank()) return@mapNotNull null
            ClassroomItem().apply {
                this.id = id
                this.name = first(row, "MC", "mc").ifBlank { id }
                capacity = first(row, "ZWS", "zws").toDoubleOrNull()?.toInt() ?: 0
                specialClassroom = first(row, "SFKJ", "sfkj", "SFJTJS", "sfjtjs").ifBlank { null }
                scheduleList.addAll(schedules[id].orEmpty().sortedWith(
                    compareBy({ it.optInt("XQJ") }, { it.optInt("XJ") })
                ))
            }
        }
    }

    private fun parse(body: String): JsonElement? =
        runCatching { JsonParser().parse(body) }.getOrNull()

    private fun rows(body: String): List<JsonObject> =
        parse(body)?.let(::rowsElement)?.mapNotNull { it.takeIf(JsonElement::isJsonObject)?.asJsonObject }.orEmpty()

    private fun rowsElement(root: JsonElement): JsonArray {
        if (root.isJsonArray) return root.asJsonArray
        if (!root.isJsonObject) return JsonArray()
        val obj = root.asJsonObject
        if (obj.get("list")?.isJsonArray == true) return obj.getAsJsonArray("list")
        val content = obj.get("content")
        if (content?.isJsonArray == true) return content.asJsonArray
        if (content?.isJsonObject == true && content.asJsonObject.get("list")?.isJsonArray == true) {
            return content.asJsonObject.getAsJsonArray("list")
        }
        listOf("data", "rows", "result", "resultData", "kbjclist").forEach { key ->
            val nested = obj.get(key) ?: return@forEach
            if (nested.isJsonArray) return nested.asJsonArray
            if (nested.isJsonObject) {
                val rows = rowsElement(nested)
                if (rows.size() > 0) return rows
            }
        }
        return JsonArray()
    }

    private fun first(row: JsonObject, vararg keys: String): String {
        keys.forEach { key ->
            val value = row.get(key) ?: return@forEach
            if (!value.isJsonPrimitive) return@forEach
            val text = runCatching { value.asString }.getOrNull()?.trim().orEmpty()
            if (text.isNotBlank() && !text.equals("null", true)) return text
        }
        return ""
    }

    private fun parseTime(raw: String): TimeInDay? {
        val timestampTime = runCatching {
            OffsetDateTime.parse(raw)
                .atZoneSameInstant(ZoneId.of("Asia/Shanghai"))
                .toLocalTime()
        }.getOrNull()
        if (timestampTime != null) {
            return TimeInDay(timestampTime.hour, timestampTime.minute)
        }
        val parts = raw.split(':')
        val hour = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val minute = parts.getOrNull(1)?.toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return TimeInDay(hour, minute)
    }

    private fun String.toLocalDateOrNull(): LocalDate? =
        runCatching { LocalDate.parse(take(10)) }.getOrNull()

    private fun parseExamDate(raw: String): String {
        if (raw.isBlank()) return ""
        return runCatching {
            OffsetDateTime.parse(raw).atZoneSameInstant(ZoneId.of("Asia/Shanghai")).toLocalDate().toString()
        }.getOrElse { raw.take(10).toLocalDateOrNull()?.toString().orEmpty() }
    }

    private val weekRange = Regex("""第?(\d+)(?:[-－–—~～至到](\d+))?周?(?:[(（]?([单双])周?[)）]?)?""")

    private fun parseWeeks(raw: String): List<Int> {
        val compact = raw.filterNot(Char::isWhitespace)
        if (compact.length >= 3 && compact.all { it == '0' || it == '1' }) {
            return compact.drop(1).mapIndexedNotNull { index, value ->
                (index + 1).takeIf { value == '1' && it <= 33 }
            }
        }
        val result = linkedSetOf<Int>()
        for (piece in compact.split(',', '，', '、', ';', '；')) {
            if (piece.isEmpty()) continue
            val match = weekRange.matchEntire(piece) ?: return emptyList()
            val start = match.groupValues[1].toIntOrNull() ?: return emptyList()
            val end = match.groupValues[2].ifEmpty { match.groupValues[1] }.toIntOrNull() ?: return emptyList()
            if (start !in 1..33 || end !in start..33) return emptyList()
            val parity = when (match.groupValues[3]) {
                "单" -> 1
                "双" -> 0
                else -> null
            }
            (start..end).filterTo(result) { parity == null || it % 2 == parity }
        }
        return result.toList()
    }

    private fun scheduleLines(raw: String): List<String> = raw
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .split('\n')
        .map { Jsoup.parse(it).text().trim() }
        .filter(String::isNotBlank)

    private fun keyedPeriod(key: String) = key.contains("_jc", ignoreCase = true)
    private val emptyPeriod = setOf("", "0", "0.0")
    // 同校区接口也使用 QSJC/ZZJC。0、0.00 和横线均为占位符，非空的异常值不能当缺失处理。
    private val periodPlaceholder = Regex("""0+(?:\.0+)?|[-—]""")
    private fun periodField(row: JsonObject, vararg keys: String): String =
        keys.asSequence().map { first(row, it) }.firstOrNull { it.isNotBlank() && !periodPlaceholder.matches(it) }.orEmpty()

    private val periodLine = Regex("""(?:节次[:：])?第?(\d{1,2})(?:节?([-－–—~～至到、,，])第?(\d{1,2}))?节课?""")

    private fun displayPeriod(text: String): IntRange? {
        val compact = text.filterNot(Char::isWhitespace).removeSurrounding("（", "）").removeSurrounding("(", ")")
        val (start, separator, finish) = periodLine.matchEntire(compact)?.destructured ?: return null
        val begin = start.toInt()
        val end = finish.toIntOrNull() ?: begin
        // 枚举节次不能跨过中间的空课，例如“第5、7节”不代表第5-7节。
        if (separator.isNotEmpty() && separator[0] in "、,，" && end != begin + 1) return IntRange.EMPTY
        return begin..end
    }

    private fun periodNumber(raw: String): Int? =
        raw.substringBefore('.').toIntOrNull()?.takeIf { raw.substringAfter('.', "").all { digit -> digit == '0' } }

    private fun timetableWeekday(row: JsonObject): Int? {
        periodNumber(first(row, "XQJ", "xqj"))?.takeIf { it in 1..7 }?.let { return it }
        return Regex("(?i)^xq(\\d+)_jc").find(first(row, "KEY", "key"))
            ?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..7 }
    }

    // 已选课接口不可用时只从标准任务号去掉末尾三位教学班号。显式 KCDM 始终优先。
    private val teachingTask = Regex("""^\d{4}-\d{4}-\d-(.+)$""")
    private val sectionSuffix = Regex("""-\d{3}$""")
    private val courseCode = Regex("""[A-Za-z]+\d+[A-Za-z]?(?:-\d+)?""")

    private fun inferCourseCode(task: String): String? {
        val course = teachingTask.matchEntire(task)?.groupValues?.get(1) ?: return null
        return course.replace(sectionSuffix, "").takeIf(courseCode::matches)
    }

    private fun looksLikeWeeks(value: String) = value.contains("周") || value.contains("Week", true)
    private fun looksLikePeriods(value: String) = value.contains("节") || value.matches(Regex("\\d+\\s*[-—]\\s*\\d+"))
    private fun looksLikeClassroom(value: String) = value.matches(
        Regex("(?i)(?:[A-Z]{1,4}|教学楼|大学城|体育馆|主楼|实训楼|经管楼).*[0-9场地]|[A-Z]{1,4}\\d{2,4}")
    )
}
