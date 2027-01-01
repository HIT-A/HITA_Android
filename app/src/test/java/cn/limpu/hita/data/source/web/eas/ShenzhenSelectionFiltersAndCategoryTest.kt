package cn.limpu.hita.data.source.web.eas

import cn.limpu.hita.data.model.eas.CourseSelectionCourseResult
import cn.limpu.hita.data.model.eas.CourseSelectionCourseStatus
import cn.limpu.hita.data.model.eas.CourseSelectionJob
import cn.limpu.hita.data.model.eas.CourseSelectionJobCourse
import cn.limpu.hita.data.model.eas.CourseSelectionJobStatus
import cn.limpu.hita.data.model.eas.CourseSelectionSubmissionContext
import cn.limpu.hita.data.model.eas.ShenzhenCourseCategoryCatalog
import cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.repository.CourseSelectionExecutor
import cn.limpu.hita.data.repository.ShenzhenCourseSelectionGateway
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 选课忽略冲突/零余量开关透传与完整多级课程类别字典测试。 */
class ShenzhenSelectionFiltersAndCategoryTest {

    @Test
    fun `category catalog has all 37 official nodes with multi-level hierarchy`() {
        assertEquals(37, ShenzhenCourseCategoryCatalog.all.size)
        assertEquals(37, ShenzhenCourseCategoryCatalog.all.map { it.code }.toSet().size)
        assertEquals(27, ShenzhenCourseCategoryCatalog.roots.size)
        assertEquals(6, ShenzhenCourseCategoryCatalog.all.count { it.level == 2 })
        assertEquals(4, ShenzhenCourseCategoryCatalog.all.count { it.level == 3 })

        // 文理通识一级 -> 二级 -> 三级完整链路
        assertEquals("文理通识", ShenzhenCourseCategoryCatalog.nodeByCode("04")?.name)
        val wltz = ShenzhenCourseCategoryCatalog.all.first { it.name == "文理通识" }
        assertEquals("04", wltz.code)
        assertEquals(
            listOf("艺术鉴赏与创作", "科学探索与创新", "社会与当代中国", "世界文明与对话", "哲学与道德思考", "中国文史经典"),
            ShenzhenCourseCategoryCatalog.childrenOf(wltz.code).map { it.name },
        )
        assertEquals(
            listOf("美育类", "艺术鉴赏与创作其他"),
            ShenzhenCourseCategoryCatalog.childrenOf("0401").map { it.name },
        )
        assertEquals(
            listOf("社会与当代中国其他", "四史类课"),
            ShenzhenCourseCategoryCatalog.childrenOf("0403").map { it.name },
        )
        assertEquals("文理通识 › 艺术鉴赏与创作 › 美育类", ShenzhenCourseCategoryCatalog.breadcrumb("040101"))
        assertEquals("文理通识 › 社会与当代中国 › 四史类课", ShenzhenCourseCategoryCatalog.breadcrumb("040303"))
    }

    @Test
    fun `default visible nodes include all second and third level items and fold or search works`() {
        val visible = ShenzhenCourseCategoryCatalog.visibleNodes(ShenzhenCourseCategoryCatalog.defaultExpandedCodes)
        for (node in ShenzhenCourseCategoryCatalog.all.filter { it.level >= 2 }) {
            assertTrue("默认展开下应可见二三级节点 ${node.name}", visible.any { it.code == node.code })
        }
        // 折叠文理通识后其所有后代不可见
        val collapsed = ShenzhenCourseCategoryCatalog.visibleNodes(ShenzhenCourseCategoryCatalog.defaultExpandedCodes - "04")
        assertFalse(collapsed.any { it.level >= 2 })
        assertEquals(27, collapsed.size)
        // 搜索可直接定位深层分类
        val searched = ShenzhenCourseCategoryCatalog.visibleNodes(emptySet(), query = "美育")
        assertEquals(listOf("040101"), searched.map { it.code })
    }

    @Test
    fun `pool query form forwards ignore switches and category dm code with official string flags`() {
        val term = TermItem(yearCode = "2026-2027", yearName = "2026-2027", termCode = "2", termName = "春季")
        val defaults = buildShenzhenPoolQueryForm("1", term, "xx-b-b", "编程", 1, 20)
        assertEquals("", defaults["p_kclb"])
        assertEquals("0", defaults["p_sfhlctkc"])
        assertEquals("0", defaults["p_sfhllrlkc"])

        val filters = ShenzhenCourseQueryFilters(
            ignoreConflicting = true,
            ignoreZeroCapacity = true,
            courseCategoryCode = "040101",
        )
        val filtered = buildShenzhenPoolQueryForm("1", term, "xx-b-b", "编程", 2, 20, filters)
        assertEquals("040101", filtered["p_kclb"])
        assertEquals("1", filtered["p_sfhlctkc"])
        assertEquals("1", filtered["p_sfhllrlkc"])
        assertEquals("编程", filtered["p_gjz"])
        assertEquals("编程", filtered["p_kc_gjz"])
        assertEquals("2", filtered["pageNum"])
    }

    @Test
    fun `submission context override puts ignore flags into addGouwuche form`() {
        val baseCtx = CourseSelectionSubmissionContext(
            currentYearCode = "2026-2027",
            currentTermCode = "1",
            currentCombinedCode = "2026-20271",
            allowsCrossGrade = "0",
            filtersConflictingCourses = "0",
            filtersCapacityLimitedCourses = "0",
        )
        val overrides = ShenzhenCourseQueryFilters(ignoreConflicting = true, ignoreZeroCapacity = false).submissionFlagOverrides()
        val merged = baseCtx.copy(
            filtersConflictingCourses = overrides["p_sfhlctkc"] ?: baseCtx.filtersConflictingCourses,
            filtersCapacityLimitedCourses = overrides["p_sfhllrlkc"] ?: baseCtx.filtersCapacityLimitedCourses,
        )
        val form = ShenzhenCourseSelectionForm.build(
            studentType = "1",
            termYearCode = "2026-2027",
            termCode = "2",
            poolCode = "xx-b-b",
            requestId = "req-1",
            context = merged,
        )
        assertEquals("1", form["p_sfhlctkc"])
        assertEquals("0", form["p_sfhllrlkc"])
        assertEquals("rwtjzyx", form["p_xktjz"])
        assertEquals("req-1", form["p_id"])
    }

    @Test
    fun `executor propagates filter overrides to gateway submitOnceWithFilters while legacy fakes still work`() = runBlocking {
        val course = CourseSelectionJobCourse("req-1", "task-1", "course-1", "CS101", "测试课", "老师", "xx-b-b")
        val job = CourseSelectionJob(
            id = "job-1", termId = "2026-2027-2", termYearCode = "2026-2027", termCode = "2",
            status = CourseSelectionJobStatus.WAITING, scheduledAtMillis = 0L, createdAtMillis = 0L,
            credentialScopeGeneration = 1L, message = "", courses = listOf(course), results = emptyList(),
        )

        val captured = mutableListOf<Map<String, String>>()
        val modernGateway = object : ShenzhenCourseSelectionGateway {
            override suspend fun submitOnce(job: CourseSelectionJob, course: CourseSelectionJobCourse): CourseSelectionCourseResult =
                error("should call submitOnceWithFilters")

            override suspend fun submitOnceWithFilters(
                job: CourseSelectionJob,
                course: CourseSelectionJobCourse,
                filterOverrides: Map<String, String>,
            ): CourseSelectionCourseResult {
                captured.add(filterOverrides)
                return CourseSelectionCourseResult(course.courseId, CourseSelectionCourseStatus.CONFIRMED, "ok", 1L)
            }

            override suspend fun selectedRequestIds(job: CourseSelectionJob): Set<String> = setOf("req-1")
        }
        val overrides = mapOf("p_sfhlctkc" to "1", "p_sfhllrlkc" to "1")
        val finalJob = CourseSelectionExecutor(modernGateway).execute(job, filterOverrides = overrides)
        assertEquals(listOf(overrides), captured)
        assertEquals(CourseSelectionJobStatus.COMPLETED, finalJob.status)

        // 旧测试替身只重写 submitOnce：默认 submitOnceWithFilters 仍应委托旧方法正常执行
        var legacyCalled = false
        val legacyGateway = object : ShenzhenCourseSelectionGateway {
            override suspend fun submitOnce(job: CourseSelectionJob, course: CourseSelectionJobCourse): CourseSelectionCourseResult {
                legacyCalled = true
                return CourseSelectionCourseResult(course.courseId, CourseSelectionCourseStatus.CONFIRMED, "ok", 1L)
            }

            override suspend fun selectedRequestIds(job: CourseSelectionJob): Set<String> = setOf("req-1")
        }
        CourseSelectionExecutor(legacyGateway).execute(job, filterOverrides = overrides)
        assertTrue("仅实现旧 submitOnce 的网关替身在传 filterOverrides 时也必须正常工作", legacyCalled)
    }
}
