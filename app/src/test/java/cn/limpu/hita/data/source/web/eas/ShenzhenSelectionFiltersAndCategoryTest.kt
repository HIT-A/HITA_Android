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
    fun `category catalog has confirmed 37 nodes with exact fdm hierarchy 19 roots 10 level2 8 level3`() {
        assertEquals(37, ShenzhenCourseCategoryCatalog.all.size)
        assertEquals(37, ShenzhenCourseCategoryCatalog.all.map { it.code }.toSet().size)
        assertEquals("一级应为 19 个（14/15/16/17 属于二级而非一级）", 19, ShenzhenCourseCategoryCatalog.roots.size)
        assertEquals("二级应为 10 个（全部属于文理通识）", 10, ShenzhenCourseCategoryCatalog.all.count { it.level == 2 })
        assertEquals("三级应为 8 个（挂在 4 个二级分类下）", 8, ShenzhenCourseCategoryCatalog.all.count { it.level == 3 })

        val wltz = ShenzhenCourseCategoryCatalog.nodeByCode("04")
        assertEquals("文理通识", wltz?.name)
        assertEquals(
            listOf("0401", "0402", "0403", "0404", "0405", "0406", "14", "15", "16", "17"),
            ShenzhenCourseCategoryCatalog.childrenOf(wltz!!.code).map { it.code },
        )
        // 其余 18 个一级分类下均无子分类（全库子记录只挂在文理通识这棵子树下）
        assertTrue(ShenzhenCourseCategoryCatalog.roots.filter { it.code != "04" }.all {
            ShenzhenCourseCategoryCatalog.childrenOf(it.code).isEmpty()
        })
        assertEquals(
            listOf("美育类", "艺术鉴赏与创作其他"),
            ShenzhenCourseCategoryCatalog.childrenOf("0401").map { it.name },
        )
        assertEquals(listOf("心理类", "社科其他", "思政类选择性必修课程"), ShenzhenCourseCategoryCatalog.childrenOf("16").map { it.name })
        assertEquals(listOf("人文艺术其他"), ShenzhenCourseCategoryCatalog.childrenOf("17").map { it.name })
        assertEquals("文理通识 › 社会科学类 › 心理类", ShenzhenCourseCategoryCatalog.breadcrumb("23"))
        assertEquals("文理通识 › 人文与艺术类 › 人文艺术其他", ShenzhenCourseCategoryCatalog.breadcrumb("22"))
        assertEquals(3, ShenzhenCourseCategoryCatalog.nodeByCode("23")!!.level)
        assertEquals(2, ShenzhenCourseCategoryCatalog.nodeByCode("14")!!.level)
    }

    @Test
    fun `graduate dictionary has 52 top-level categories and isolates codes from undergraduate`() {
        assertEquals(52, ShenzhenCourseCategoryCatalog.gradAll.size)
        assertTrue(ShenzhenCourseCategoryCatalog.gradAll.all { it.level == 1 && it.parentCode == "-1" })
        assertEquals(ShenzhenCourseCategoryCatalog.gradAll.map { it.code }.toSet().size, 52)
        assertEquals(52, ShenzhenCourseCategoryCatalog.allForStudentType("2").size)
        assertEquals(37, ShenzhenCourseCategoryCatalog.allForStudentType("1").size)
        assertTrue("研究生能选研究生一级类别", ShenzhenCourseCategoryCatalog.isValidCodeForStudentType("122", "2"))
        assertFalse("研究生身份不应传本科专属二三级代码", ShenzhenCourseCategoryCatalog.isValidCodeForStudentType("040101", "2"))
        assertFalse("本科身份不应传研究生 1xx 代码", ShenzhenCourseCategoryCatalog.isValidCodeForStudentType("122", "1"))
        assertEquals("硕士生数学基础课或基础理论课", ShenzhenCourseCategoryCatalog.displayNameForStudentType("122", "2"))
    }

    @Test
    fun `default visible nodes include all second and third level items and fold or search works`() {
        val visible = ShenzhenCourseCategoryCatalog.visibleNodes(ShenzhenCourseCategoryCatalog.defaultExpandedCodes)
        assertEquals("默认展开全部含子类的父节点后 37 项应全部直接可见", 37, visible.size)
        for (node in ShenzhenCourseCategoryCatalog.all.filter { it.level >= 2 }) {
            assertTrue("默认展开下应可见二三级节点 ${node.name}", visible.any { it.code == node.code })
        }
        val collapsed = ShenzhenCourseCategoryCatalog.visibleNodes(ShenzhenCourseCategoryCatalog.defaultExpandedCodes - "04")
        assertFalse(collapsed.any { it.level >= 2 })
        assertEquals(19, collapsed.size)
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
