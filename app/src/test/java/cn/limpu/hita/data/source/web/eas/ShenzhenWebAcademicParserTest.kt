package cn.limpu.hita.data.source.web.eas

import cn.limpu.hita.data.model.eas.TermItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShenzhenWebAcademicParserTest {
    private val term = TermItem("2025-2026", "2025-2026", "2", "春季").apply {
        name = "2026春季"
    }

    @Test
    fun `week dates produce the first teaching day`() {
        val date = ShenzhenWebAcademicParser.parseStartDate(
            """{"code":0,"content":[{"xqj":"2","rq":"2026-03-10"},{"xqj":"1","rq":"2026-03-09"}]}"""
        )

        assertEquals("2026-03-09", date.toString())
    }

    @Test
    fun `week dates accept new portal date field aliases`() {
        val currentDate = ShenzhenWebAcademicParser.parseStartDate(
            """{"code":200,"content":[
                {"XQJ":2,"DQRQ":"2026-09-08T00:00:00.000+08:00"},
                {"XQJ":1,"DQRQ":"2026-09-07T00:00:00.000+08:00"}
            ]}"""
        )
        val alternateDate = ShenzhenWebAcademicParser.parseStartDate(
            """{"content":[{"xqj":1,"rq1":"2026-09-07"}]}"""
        )

        assertEquals("2026-09-07", currentDate.toString())
        assertEquals("2026-09-07", alternateDate.toString())
    }

    @Test
    fun `period response preserves official start and end times`() {
        val periods = ShenzhenWebAcademicParser.parseScheduleStructure(
            """{"code":0,"content":[
                {"ks":"2","kssj":"9:25","jssj":"10:15"},
                {"ks":"1","kssj":"8:30","jssj":"9:20"}
            ]}"""
        ).orEmpty()

        assertEquals(2, periods.size)
        assertEquals(8, periods.first().from.hour)
        assertEquals(30, periods.first().from.minute)
        assertEquals(10, periods.last().to.hour)
        assertEquals(15, periods.last().to.minute)
    }

    @Test
    fun `course selection response exposes official periods in Shenzhen local time`() {
        val periods = ShenzhenWebAcademicParser.parseScheduleStructure(
            """{"kbjclist":[
                {"XJ":2,"KSSJ":"2026-06-01T01:25:00.000+00:00","JSSJ":"2026-06-01T02:15:00.000+00:00"},
                {"XJ":1,"KSSJ":"2026-06-01T00:30:00.000+00:00","JSSJ":"2026-06-01T01:20:00.000+00:00"}
            ]}"""
        ).orEmpty()

        assertEquals(2, periods.size)
        assertEquals(8, periods.first().from.hour)
        assertEquals(30, periods.first().from.minute)
        assertEquals(10, periods.last().to.hour)
        assertEquals(15, periods.last().to.minute)
    }

    @Test
    fun `selected metadata enriches web timetable`() {
        val subjects = ShenzhenWebAcademicParser.parseSelectedSubjects(
            """{"yxkcList":[{
                "rwh":"2025-2026-2-COMP2054-003","kcdm":"COMP2054","kcmc":"机器学习",
                "dgjsmc":"史瑶","xf":"3.0","kcxzmc":"必修","kkyxmc":"计算机学院"
            }]}"""
        ).orEmpty()
        val courses = ShenzhenWebAcademicParser.parseTimetable(
            """[{
                "RWH":"2025-2026-2-COMP2054-003","KSJC":5,"JSJC":6,
                "KEY":"xq1_jc3","ZC":"0110100000000000000000000000000000",
                "SKSJ":"机器学习\n[史瑶]\n[1,2,4周][A309]\n第5-6节"
            }]""",
            subjects
        ).orEmpty()

        assertEquals(1, subjects.size)
        assertEquals(1, courses.size)
        assertEquals("COMP2054", courses.single().code)
        assertEquals("机器学习", courses.single().name)
        assertEquals("史瑶", courses.single().teacher)
        assertEquals("A309", courses.single().classroom)
        assertEquals(listOf(1, 2, 4), courses.single().weeks)
        assertEquals(1, courses.single().dow)
        assertEquals(5, courses.single().begin)
        assertEquals(2, courses.single().last)
    }

    @Test
    fun `timetable parser accepts nested data wrapper used by minor schedules`() {
        val courses = ShenzhenWebAcademicParser.parseTimetable(
            """{"data":{"rows":[{
                "RWH":"2025-2026-2-MINOR100-001","KSJC":1,"JSJC":2,
                "KEY":"xq2_jc1","ZC":"111111111111111111111111111111111",
                "SKSJ":"辅修课程\n[张老师]\n[A101]\n第1-2节"
            }]}}""",
            emptyList()
        ).orEmpty()

        assertEquals(1, courses.size)
        assertEquals("辅修课程", courses.single().name)
        assertEquals(2, courses.single().dow)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32), courses.single().weeks)
    }

    @Test
    fun `overlapping week ranges collapse only within the same teaching arrangement`() {
        val courses = ShenzhenWebAcademicParser.parseTimetable(
            """[
                {"RWH":"T1","XQJ":1,"KSJC":1,"JSJC":2,"ZC":"2-3","SKSJ":"数据结构<br>[B101]"},
                {"RWH":"T1","XQJ":1,"KSJC":1,"JSJC":2,"ZC":"1-2","SKSJ":"数据结构<br>[B101]"},
                {"RWH":"T2","XQJ":1,"KSJC":1,"JSJC":2,"ZC":"2","SKSJ":"数据结构<br>[B101]"},
                {"RWH":"T1","XQJ":1,"KSJC":1,"JSJC":2,"ZC":"3","SKSJ":"数据结构<br>[B102]"}
            ]""",
            emptyList(),
        ).orEmpty()
        assertEquals(listOf(listOf(1, 2, 3), listOf(2), listOf(3)), courses.map { it.weeks })
        assertEquals(listOf("B101", "B101", "B102"), courses.map { it.classroom })
    }

    @Test
    fun webWeekParityAndCourseCodeSurviveMissingSelectedMetadata() {
        fun parse(weeks: String, code: String = "") = ShenzhenWebAcademicParser.parseTimetable(
            """[{"RWH":"2026-2027-1-CS1001-001","KCDM":"$code","XQJ":2,"KSJC":1,
                "JSJC":2,"ZC":"$weeks","SKSJ":"数据结构<br>[B101]"}]""", emptyList()
        )?.single()
        val odd = requireNotNull(parse("1-8单周"))
        assertEquals("CS1001", odd.code)
        assertEquals(listOf(1, 3, 5, 7), odd.weeks)
        assertEquals(listOf(2, 4, 6, 8), parse("1-8双周")?.weeks)
        assertEquals(listOf(1, 3, 6, 8, 9), parse("第1-4周（单），5-8(双周)、9周")?.weeks)
        assertEquals("CS1001-001", parse("1至2周", "CS1001-001")?.code)
        assertNull(parse("1-8单周,第10-99周"))
    }

    @Test
    fun oneIncompleteLessonInvalidatesMixedWebTimetable() {
        val valid = """{"RWH":"T1","XQJ":1,"KSJC":1,"JSJC":2,"ZC":"1-2","SKSJ":"高数"}"""
        for (incomplete in listOf(
            """{"RWH":"T2","XQJ":2,"KSJC":3,"JSJC":4,"ZC":"","SKSJ":"物理"}""",
            """{"RWH":"T2","XQJ":2,"KSJC":3,"JSJC":4,"ZC":"1,5-3","SKSJ":"物理"}""",
            """{"RWH":"T2","XQJ":2,"KSJC":3,"ZC":"3","SKSJ":"物理"}""",
            """{"RWH":"T2","XQJ":2,"KSJC":3,"JSJC":4,"ZC":"3"}""",
            """{"RWH":"T2","XQJ":8,"KSJC":3,"JSJC":4,"ZC":"3","SKSJ":"物理"}""",
        )) {
            assertNull(ShenzhenWebAcademicParser.parseTimetable("[$valid,$incomplete]", emptyList()))
        }
    }

    @Test
    fun webDisplayTextRecoversMissingFieldsWithoutGuessingFromGridPosition() {
        val courses = ShenzhenWebAcademicParser.parseTimetable(
            """[
                {"KEY":"xq1_jc1","ZC":"00000000","SKSJ":"&nbsp;"},
                {"KEY":"xq3_jc3","RWH":"T1","SKSJ":"数据结构<br>[1,2,4周][B101]<br>第5-6节"},
                {"XQJ":4.0,"KSJC":3.0,"JSJC":4.0,"ZC":"第1-4周(双)","KCMC":"数学"}
            ]""", emptyList()
        )!!
        assertEquals(2, courses.size)
        assertEquals(listOf(1, 2, 4), courses[0].weeks)
        assertEquals(listOf(3, 5, 2), listOf(courses[0].dow, courses[0].begin, courses[0].last))
        assertEquals(listOf(2, 4), courses[1].weeks)
    }

    @Test
    fun row56RecoversOnlyFromAnExplicitPeriodAndKeepsTheOther55Lessons() {
        val rows = (1..55).joinToString(",") { id ->
            """{"RWH":"T$id","XQJ":1,"KSJC":1,"JSJC":2,"ZC":"1-3","SKSJ":"课程"}"""
        }
        for ((fields, expected) in listOf(
            """"KSJC":0,"JSJC":"0.00","SKSJ":"课程<br>[B101]<br>第5-6节"""" to (5 to 2),
            """"KSJC":5,"JSJC":0,"SKSJ":"课程<br>（第05节至第06节）"""" to (5 to 2),
            """"KSJC":null,"JSJC":6,"SKSJ":"课程<br>[第5、6节][B101]"""" to (5 to 2),
            """"KSJC":0,"JSJC":null,"SKSJ":"课程<br>节次：第7节"""" to (7 to 1),
            """"QSJC":"09","ZZJC":"10","SKSJ":"课程"""" to (9 to 2),
        )) {
            val row = """{"RWH":"T56","KEY":"xq4_jc3","ZC":"2,4",$fields}"""
            val courses = requireNotNull(ShenzhenWebAcademicParser.parseTimetable("[$rows,$row]", emptyList()))
            assertEquals(56, courses.size)
            val last = courses.last()
            assertEquals(4, last.dow)
            assertEquals(listOf(2, 4), last.weeks)
            assertEquals(expected, last.begin to last.last)
        }
    }

    @Test
    fun partialOrConflictingPeriodsNeverProduceAShorterTableOrRevealCourseText() {
        val valid = """{"RWH":"T1","XQJ":1,"KSJC":1,"JSJC":2,"ZC":"1-3","SKSJ":"课程"}"""
        for ((fields, text) in listOf(
            """"KSJC":0,"JSJC":0""" to "",
            """"KSJC":5,"JSJC":0""" to "第6-7节",
            """"KSJC":0,"JSJC":5""" to "第5-6节",
            """"KSJC":0,"JSJC":0""" to "第5-6节<br>第7-8节",
            """"KSJC":5,"JSJC":null""" to "第5、7节",
            """"KSJC":"5.5","JSJC":null""" to "第5-6节",
            """"KSJC":0,"JSJC":0""" to "第6-5节",
            """"KSJC":0,"JSJC":0""" to "第5-6节另行通知",
        )) {
            val row = """{"RWH":"T2","KEY":"xq4_jc3","ZC":"2,4","SKSJ":"隐私字段<br>$text",$fields}"""
            var reason = ""
            assertNull(ShenzhenWebAcademicParser.parseTimetable("[$valid,$row]", emptyList()) { reason = it })
            assertTrue(reason.startsWith("第2行节次不完整（") && "隐私字段" !in reason)
        }
    }

    @Test
    fun ambiguousWebRowsFailAsAWholeAndReportOnlyTheFieldAndRow() {
        val valid = """{"XQJ":1,"KSJC":1,"JSJC":2,"ZC":"1","SKSJ":"课程"}"""
        for (detail in listOf(
            """{"XQJ":2,"KSJC":3,"SKSJ":"隐私字段<br>[2周]<br>第5-6节"}""",
            """{"XQJ":2,"KSJC":3,"JSJC":4,"SKSJ":"隐私字段<br>[2周][3周]"}""",
            """{"XQJ":2,"KSJC":3,"JSJC":4,"ZC":"4-1","SKSJ":"隐私字段<br>[2周]"}""",
        )) {
            var reason = ""
            assertNull(ShenzhenWebAcademicParser.parseTimetable("[$valid,$detail]", emptyList()) { reason = it })
            assertTrue(reason.startsWith("第2行") && "隐私字段" !in reason)
        }
        assertNull(ShenzhenWebAcademicParser.parseTimetable("<html>maintenance</html>", emptyList()))
        assertNull(ShenzhenWebAcademicParser.parseTimetable("""{"code":500}""", emptyList()))
    }

    @Test
    fun trailingTextDoesNotInvalidate47CoursesButMissingPeriodsOnAssignedTasksStillFail() {
        val rows = (1..47).joinToString(",") { id ->
            """{"RWH":"T$id","XQJ":1,"KSJC":3,"JSJC":4,"ZC":"2","SKSJ":"课程"}"""
        }
        val footer = """{"KEY":"bz","SKSJ":"课程以学院安排为准"}"""
        assertEquals(47, ShenzhenWebAcademicParser.parseTimetable("[$rows,$footer]", emptyList())?.size)
        val note = """{"KEY":"bz","SKSJ":"第3周起实习安排另行通知"}"""
        assertEquals(47, ShenzhenWebAcademicParser.parseTimetable("[$rows,$note]", emptyList())?.size)
        val partial = """{"KEY":"bz","RWH":"T48","ZC":"3","SKSJ":"课程"}"""
        assertNull(ShenzhenWebAcademicParser.parseTimetable("[$rows,$partial]", emptyList()))
        val assigned = """{"RWH":"T48","SKSJ":"未提供节次","ZC":"1-6","KEY":"xq4_jc1"}"""
        var reason = ""
        assertNull(ShenzhenWebAcademicParser.parseTimetable("[$rows,$assigned]", emptyList()) { reason = it })
        assertTrue(reason.startsWith("第48行节次不完整"))
        val grouped = """{"RWH":"T48","SKSJ":"课程<br>[2周][5-6节][A100]","KEY":"xq4_jc3"}"""
        val extra = ShenzhenWebAcademicParser.parseTimetable("[$rows,$grouped]", emptyList())!!.last()
        assertEquals(5, extra.begin)
        assertEquals(2, extra.last)
    }

    @Test
    fun untimedTaskAtRow48IsReportedButEveryPartiallyScheduledTaskStillBlocksReplacement() {
        val rows = (1..47).joinToString(",") { id ->
            """{"RWH":"T$id","XQJ":1,"KSJC":1,"JSJC":2,"ZC":"1-3","SKSJ":"课程"}"""
        }
        val untimed = """{"RWH":"T48","KCDM":"CS1001","SKSJ":"课程","KSJC":null,"JSJC":"","ZC":null}"""
        var count = 0
        val courses = ShenzhenWebAcademicParser.parseTimetable(
            "[$rows,$untimed]", emptyList(), onUnscheduled = { count++ }
        )
        assertEquals(47, courses?.size)
        assertEquals(1, count)
        for ((field, value) in mapOf(
            "XQJ" to "1", "KEY" to "xq1_jc1", "ZC" to "2",
            "KSJC" to "1", "JSJC" to "2", "SKSJ" to "课程<br>第1-2节",
        )) {
            val partial = """{"RWH":"T48","KCMC":"课程","$field":"$value"}"""
            assertNull(ShenzhenWebAcademicParser.parseTimetable("[$rows,$partial]", emptyList()))
        }
    }

    @Test
    fun notesAndBlankCellsAreSkippedAndDistinctCodesSurvive() {
        val courses = ShenzhenWebAcademicParser.parseTimetable(
            """[
                {"SKSJ":"备注：以最新通知为准"},
                {"SKSJ":"说明<br>补课另行通知"},
                {"KEY":"xq3_jc1","SKSJ":""},
                {"KCDM":"CS1001","XQJ":1,"KSJC":1,"JSJC":2,"ZC":"1","SKSJ":"数据结构"},
                {"KCDM":"CS1002","XQJ":1,"KSJC":1,"JSJC":2,"ZC":"1","SKSJ":"数据结构"}
            ]""",
            emptyList(),
        ).orEmpty()
        assertEquals(listOf("CS1001", "CS1002"), courses.map { it.code })
    }

    @Test
    fun selectedSubjectMetadataDoesNotEraseTheWebLabProject() {
        val subjects = ShenzhenWebAcademicParser.parseSelectedSubjects(
            """{"yxkcList":[{"rwh":"T1","kcdm":"CS1001","kcmc":"数据结构"}]}""",
        ).orEmpty()
        val courses = ShenzhenWebAcademicParser.parseTimetable(
            """[{"RWH":"T1","XQJ":1,"KSJC":1,"JSJC":2,"ZC":"1","SKSJ":"【实验】排序<br>[B101]"}]""",
            subjects,
        ).orEmpty()
        assertEquals("【实验】排序", courses.single().name)
        assertEquals("CS1001", courses.single().code)
    }

    @Test
    fun `web exam timestamp is converted to Shenzhen calendar date`() {
        val exams = ShenzhenWebAcademicParser.parseExams(
            """{"total":1,"list":[{
                "KCMC":"形式语言与自动机","KSRQ":"2026-05-28T16:00:00.000+00:00",
                "KSJTSJ":"19:00-21:00","KSSJDMC":"期末","JXLMC":"教学楼V","CDMC":"T5507"
            }]}""",
            term
        ).orEmpty()

        assertEquals(1, exams.size)
        assertEquals("2026-05-29", exams.single().examDate)
        assertEquals("教学楼V T5507", exams.single().examLocation)
        assertEquals(term.id, exams.single().termId)
    }

    @Test
    fun `building array accepts official uppercase fields`() {
        val buildings = ShenzhenWebAcademicParser.parseBuildings(
            """[{"MC":"教学楼V","DM":"17"},{"MC":"主楼","DM":"19"}]"""
        ).orEmpty()

        assertEquals(2, buildings.size)
        assertEquals("17", buildings.first().id)
        assertTrue(buildings.first().name.orEmpty().contains("教学楼"))
    }

}
