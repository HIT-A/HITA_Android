package cn.limpu.hita.data.source.web.eas

import cn.limpu.hita.data.model.eas.CourseSelectionCourseStatus
import cn.limpu.hita.data.model.eas.CourseSelectionSubmissionContext
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogSource
import cn.limpu.hita.data.model.eas.TermItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 选课开放状态解析、上下文回填表单、嵌套 jg 解析与回环 Host 覆盖校验。 */
class ShenzhenCourseSelectionAvailabilityTest {

    @Test
    fun `page availability merges root xsxkPage and xkgzszOne with explicit sfkt precedence`() {
        val openBody = """
        {
          "kxrwList": {"pageNum":1,"pageSize":20,"total":1,"list":[
            {"id":"R1","rwh":"T1","kcdm":"C1","kcmc":"课1","xkgzszOne":{"sfkt":"0","zksfkt":"1"}}
          ]},
          "sfkt": "1", "zksfkt": "1", "ktxkkssj": "2026-12-28 08:00", "ktxkjssj": "2027-01-08 20:00",
          "xsxkPage": {
            "xkgzszOne": {
              "p_dqxn": "2026-2027", "p_dqxq": "2", "p_dqxnxq": "2026-20272",
              "p_sfgldjr": "1", "sfhlctkc": "1", "sfhllrlkc": "0"
            }
          }
        }
        """.trimIndent()
        val page = ShenzhenCourseCatalogParser.parsePage(openBody, ShenzhenCourseCatalogSource.AVAILABLE, "1", "限选")!!
        assertEquals(true, page.selectionAvailability?.allowsSelection)
        assertEquals("2026-12-28 08:00", page.selectionAvailability?.startsAt)
        // 行级 sfkt=0 覆盖页级 sfkt=1（行级优先由 ViewModel 策略判定）
        assertEquals(false, page.items.first().selectionAvailability?.allowsSelection)

        val ctx = ShenzhenCourseCatalogParser.parseSubmissionContextFromBody(openBody)!!
        assertEquals("2026-2027", ctx.currentYearCode)
        assertEquals("2", ctx.currentTermCode)
        assertEquals("2026-20272", ctx.currentCombinedCode)
        assertEquals("1", ctx.allowsCrossGrade)
        assertEquals("1", ctx.filtersConflictingCourses)
        assertEquals("0", ctx.filtersCapacityLimitedCourses)
    }

    @Test
    fun `closed and boolean flag variants parse into null or false open state`() {
        val closed = ShenzhenCourseCatalogParser.parseSelectionAvailabilityFromBody("""{"sfkt":"0","zksfkt":false}""")
        assertEquals(false, closed?.isOpenForSelection)
        val boolOpen = ShenzhenCourseCatalogParser.parseSelectionAvailabilityFromBody("""{"sfkt":true}""")
        assertEquals(true, boolOpen?.isOpenForSelection)
        assertNull(ShenzhenCourseCatalogParser.parseSelectionAvailabilityFromBody("""{"kxrwList":{"list":[]}}""")?.isOpenForSelection)
    }

    @Test
    fun `form builder backfills current term and filter switches from server context while keeping defaults`() {
        val ctx = CourseSelectionSubmissionContext(
            currentYearCode = "2026-2027", currentTermCode = "1", currentCombinedCode = "2026-20271",
            allowsCrossGrade = "1", filtersConflictingCourses = "1", filtersCapacityLimitedCourses = "0",
        )
        val form = ShenzhenCourseSelectionForm.build(
            studentType = "2", termYearCode = "2026-2027", termCode = "2",
            poolCode = "xx-b-b", requestId = "req-1", context = ctx,
        )
        assertEquals("2026-2027", form["p_dqxn"])
        assertEquals("1", form["p_dqxq"])
        assertEquals("2026-20272", form["p_xnxq"])
        assertEquals("2", form["p_xq"])
        assertEquals("1", form["p_sfgldjr"])
        assertEquals("1", form["p_sfhlctkc"])
        assertEquals("2", form["mxpylx"])

        val defaultForm = ShenzhenCourseSelectionForm.build("1", "2026-2027", "1", "xx-b-b", "req-1")
        assertEquals("0", defaultForm["p_sfhlctkc"])
        assertEquals("2026-2027", defaultForm["p_dqxn"])
    }

    @Test
    fun `response parser prefers content jg and message while preserving root compatibility`() {
        val nested = ShenzhenCourseSelectionResponseParser.parse(
            200, "http://127.0.0.1:18765/Xsxk/addGouwuche",
            """{"content":{"jg":"-1","message":"所选课程冲突"},"jg":"1","message":"outer"}""",
        )
        assertEquals(CourseSelectionCourseStatus.BUSINESS_FAILURE, nested.status)
        assertEquals("所选课程冲突", nested.message)

        val contentConflict = ShenzhenCourseSelectionResponseParser.parse(
            200, "http://127.0.0.1:18765/Xsxk/addGouwuche",
            """{"content":{"jg":"-1","message":"所选课程与已选课程上课时间冲突"},"gjhczztm":"0"}""",
        )
        assertEquals(CourseSelectionCourseStatus.BUSINESS_FAILURE, contentConflict.status)
        assertEquals("所选课程与已选课程上课时间冲突", contentConflict.message)

        val nestedCredentialEcho = ShenzhenCourseSelectionResponseParser.parse(
            200, "http://127.0.0.1:18765/Xsxk/addGouwuche",
            """{"content":{"jg":"-1","message":"Cookie=secret"}}""",
        )
        assertEquals("", nestedCredentialEcho.message)
    }

    @Test
    fun `ui policy allows submit only when open and respects row level closed override`() {
        val pageOpen = cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogPage(
            items = emptyList(), total = 0, page = 1, pageSize = 20,
            selectionAvailability = cn.limpu.hita.data.model.eas.ShenzhenSelectionAvailability(allowsSelection = true),
        )
        val courseDefault = cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogItem(
            id = "i1", taskId = "t1", selectionRequestId = "r1", courseId = "k1",
            courseCode = "C1", courseName = "课1",
            source = cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogSource.AVAILABLE,
        )
        val courseRowClosed = courseDefault.copy(
            selectionAvailability = cn.limpu.hita.data.model.eas.ShenzhenSelectionAvailability(allowsSelection = false),
        )
        val schoolCourse = courseDefault.copy(source = cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogSource.SCHOOL)

        val policy = cn.limpu.hita.ui.eas.catalog.ShenzhenCourseSelectionUiPolicy
        assertTrue(policy.canSubmitForCourse(courseDefault, pageOpen))
        assertFalse(policy.canSubmitForCourse(courseRowClosed, pageOpen))
        assertFalse(policy.canSubmitForCourse(schoolCourse, pageOpen))

        val pageClosed = pageOpen.copy(
            selectionAvailability = cn.limpu.hita.data.model.eas.ShenzhenSelectionAvailability(allowsSelection = false),
        )
        assertFalse(policy.canSubmitForCourse(courseDefault, pageClosed))

        val pageUnknown = pageOpen.copy(selectionAvailability = null)
        assertFalse("未明确返回开放状态时也只允许浏览", policy.canSubmitForCourse(courseDefault, pageUnknown))
    }

    @Test
    fun `debug loopback override accepts only plain http loopback urls without credentials`() {
        assertEquals("http://127.0.0.1:18765/case/select_open", ShenzhenDebugWebHostOverride.sanitizeLoopback("http://127.0.0.1:18765/case/select_open/"))
        assertEquals("http://localhost:18765", ShenzhenDebugWebHostOverride.sanitizeLoopback("http://localhost:18765"))
        assertNull(ShenzhenDebugWebHostOverride.sanitizeLoopback("https://127.0.0.1:18765"))
        assertNull(ShenzhenDebugWebHostOverride.sanitizeLoopback("http://jw.hitsz.edu.cn"))
        assertNull(ShenzhenDebugWebHostOverride.sanitizeLoopback("http://127.0.0.1.evil.example:18765"))
        assertNull(ShenzhenDebugWebHostOverride.sanitizeLoopback("http://user:pw@127.0.0.1:18765"))
    }
}
