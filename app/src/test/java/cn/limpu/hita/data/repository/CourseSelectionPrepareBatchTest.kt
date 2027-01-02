package cn.limpu.hita.data.repository

import cn.limpu.hita.data.model.eas.CourseSelectionCourseResult
import cn.limpu.hita.data.model.eas.CourseSelectionCourseStatus
import cn.limpu.hita.data.model.eas.CourseSelectionJob
import cn.limpu.hita.data.model.eas.CourseSelectionJobCourse
import cn.limpu.hita.data.model.eas.CourseSelectionJobStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 批次前 prepareBatch 门禁：未开放时零提交请求、结果落拒绝原因且不进入已选核对确认。 */
class CourseSelectionPrepareBatchTest {

    @Test
    fun `blocked prepareBatch sends zero submit requests and records reason without confirmation`() = runBlocking {
        var submitCalls = 0
        var confirmCalls = 0
        var beginCalls = 0
        var endCalls = 0
        val gateway = object : ShenzhenCourseSelectionGateway {
            override suspend fun beginExecution(job: CourseSelectionJob, owner: Any) {
                beginCalls++
            }

            override suspend fun endExecution(job: CourseSelectionJob, owner: Any) {
                endCalls++
            }

            override suspend fun prepareBatch(job: CourseSelectionJob): String? =
                "当前不在选课开放时间内，本次未提交任何课程"

            override suspend fun submitOnce(job: CourseSelectionJob, course: CourseSelectionJobCourse): CourseSelectionCourseResult {
                submitCalls++
                return CourseSelectionCourseResult(course.courseId, CourseSelectionCourseStatus.UNCONFIRMED, "", 0L)
            }

            override suspend fun selectedRequestIds(job: CourseSelectionJob): Set<String> {
                confirmCalls++
                return setOf("r-1", "r-2")
            }
        }

        val snapshots = mutableListOf<CourseSelectionJob>()
        val result = CourseSelectionExecutor(gateway, nowMillis = { 5_000L }).execute(job()) { snapshots.add(it) }

        assertEquals(0, submitCalls)
        assertEquals(0, confirmCalls)
        assertEquals(1, beginCalls)
        assertEquals(1, endCalls)
        assertEquals(CourseSelectionJobStatus.FAILED, result.status)
        assertEquals(2, result.results.size)
        assertTrue(result.results.all { it.status == CourseSelectionCourseStatus.BUSINESS_FAILURE })
        assertTrue(result.results.all { it.message == "当前不在选课开放时间内，本次未提交任何课程" })
        assertEquals(2, snapshots.size)
    }

    @Test
    fun `passing prepareBatch proceeds with normal single submission and confirmation`() = runBlocking {
        var submitCalls = 0
        val gateway = object : ShenzhenCourseSelectionGateway {
            override suspend fun prepareBatch(job: CourseSelectionJob): String? = null
            override suspend fun submitOnce(job: CourseSelectionJob, course: CourseSelectionJobCourse): CourseSelectionCourseResult {
                submitCalls++
                return CourseSelectionCourseResult(course.courseId, CourseSelectionCourseStatus.UNCONFIRMED, "", 1L)
            }

            override suspend fun selectedRequestIds(job: CourseSelectionJob): Set<String> = setOf("r-1", "r-2")
        }

        val result = CourseSelectionExecutor(gateway, nowMillis = { 6_000L }).execute(job())
        assertEquals(2, submitCalls)
        assertEquals(CourseSelectionJobStatus.COMPLETED, result.status)
        assertTrue(result.results.all { it.status == CourseSelectionCourseStatus.CONFIRMED })
    }

    private fun job() = CourseSelectionJob(
        id = "job-1",
        termId = "2026-2027-1",
        termYearCode = "2026-2027",
        termCode = "1",
        scheduledAtMillis = 1_000L,
        createdAtMillis = 1_000L,
        status = CourseSelectionJobStatus.WAITING,
        courses = listOf(
            CourseSelectionJobCourse("r-1", "t-1", "c-1", "CS1", "课一", "师一", "xx-b-b"),
            CourseSelectionJobCourse("r-2", "t-2", "c-2", "CS2", "课二", "师二", "xx-b-b"),
        ),
        credentialScopeGeneration = 7L,
    )
}
