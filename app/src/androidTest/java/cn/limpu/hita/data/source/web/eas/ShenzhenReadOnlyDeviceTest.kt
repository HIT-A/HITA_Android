package cn.limpu.hita.data.source.web.eas

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.model.eas.CourseItem
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.ScoreSummaryScope
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.data.source.web.service.EASService
import com.limpu.component.data.DataState
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 仅在真机显式指定本测试与 hitaReadOnlyShenzhen=true 时运行。只读当前学期，
 * 不提交导入、不写登录态、不使用已存密码。常规 CI 不连接真实教务。
 */
@RunWith(AndroidJUnit4::class)
class ShenzhenReadOnlyDeviceTest {
    private fun readOnlyToken(test: String, apiOnly: Boolean): EASToken {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("hitaReadOnlyShenzhen") == "true" &&
            args.getString("class") == javaClass.name + "#" + test)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "cn.limpu.hita.diag")
        val token = EasPreferenceSource(context).getEasToken()
        check(token.campus == EASToken.Campus.SHENZHEN && token.isLogin())
        token.allowShenzhenApiRelogin = false
        if (apiOnly) {
            assumeTrue(args.getString("hitaApiOnly") == "true")
            // 仅修改只读快照，禁止现有 Web 会话掩盖本研失败，不写回偏好。
            check(!token.accessToken.isNullOrBlank() && token.shenzhenApiRole != null)
            token.webCookies.clear()
            check(!token.hasShenzhenWebSession())
        }
        Log.i(TAG, "session api=${!token.accessToken.isNullOrBlank()} web=${token.hasShenzhenWebSession()}")
        return token
    }

    /** 已知当前学期有选课时使用，避免将无法解析的空列表当成验证成功。 */
    @Test fun selectedSubjectsViaApi() {
        val token = readOnlyToken("selectedSubjectsViaApi", apiOnly = true)
        val source = EASWebSource()
        runBlocking {
            val terms = source.getAllTermsOnce(token)
            val current = terms.data.orEmpty().filter { it.isCurrent }
            Log.i(TAG, "terms state=${terms.state} rows=${terms.data?.size} current=${current.size}")
            check(terms.state == DataState.STATE.SUCCESS)
            val subjects = source.getSubjectsOfTermOnce(token, current.single())
            val rows = subjects.data.orEmpty()
            fun present(text: String?) = !text.isNullOrBlank() && !text.trim().equals("null", ignoreCase = true)
            val named = rows.count { present(it.name) }
            val coded = rows.count { present(it.code) }
            val credited = rows.count { it.credit > 0f }
            Log.i(TAG, "selected state=${subjects.state} rows=${rows.size} named=$named coded=$coded credited=$credited")
            check(!token.hasShenzhenWebSession() && !token.allowShenzhenApiRelogin)
            assertTrue(subjects.state == DataState.STATE.SUCCESS && rows.isNotEmpty())
            assertTrue(named == rows.size && coded == rows.size)
        }
    }

    /** 使用成绩页和考试页的网络查询，不经过缓存。不记录成绩、排名、课程或考试安排。 */
    @Test fun scoresAndExamsViaApi() {
        val token = readOnlyToken("scoresAndExamsViaApi", apiOnly = true)
        val source = EASWebSource()
        runBlocking {
            val terms = source.getAllTermsOnce(token)
            val current = terms.data.orEmpty().filter { it.isCurrent }
            Log.i(TAG, "terms state=${terms.state} rows=${terms.data?.size} current=${current.size}")
            check(terms.state == DataState.STATE.SUCCESS)
            val term = current.single()
            val scores = source.getPersonalScoresWithSummaryFlow(term, token, EASService.TestType.NORMAL).last()
            val items = scores.data?.items
            val named = items?.count { !it.courseName.isNullOrBlank() }
            val cumulative = scores.data?.summary?.scope == ScoreSummaryScope.CUMULATIVE
            Log.i(TAG, "scores state=${scores.state} rows=${items?.size} named=$named cumulative=$cumulative")

            val exams = source.getExamItemsOnce(token, term)
            val rows = exams.data
            val dated = rows?.count { !it.courseName.isNullOrBlank() && !it.examDate.isNullOrBlank() }
            Log.i(TAG, "exams state=${exams.state} rows=${rows?.size} dated=$dated")
            check(!token.hasShenzhenWebSession() && !token.allowShenzhenApiRelogin)
            assertTrue(scores.state == DataState.STATE.SUCCESS && items != null && named == items.size)
            assertTrue(exams.state == DataState.STATE.SUCCESS && rows != null && dated == rows.size)
        }
    }

    /** 只走深圳自动更新的网络读取顺序，记录各阶段耗时，不执行导入或缓存写入。 */
    @Test fun timeRefreshReadsViaApi() {
        val token = readOnlyToken("timeRefreshReadsViaApi", apiOnly = true)
        val source = EASWebSource()
        runBlocking {
            suspend fun <T> read(stage: String, fetch: suspend () -> DataState<T>): T {
                val start = android.os.SystemClock.elapsedRealtime()
                val result = fetch()
                val elapsed = android.os.SystemClock.elapsedRealtime() - start
                Log.i(TAG, "refresh stage=$stage state=${result.state} ms=$elapsed")
                check(result.state == DataState.STATE.SUCCESS)
                return requireNotNull(result.data)
            }
            val term = read("terms") { source.getAllTermsOnce(token) }.single { it.isCurrent }
            read("date") { source.getStartDateOnce(token, term) }
            check(read("schedule") {
                source.getScheduleStructureOnce(term, token.stutype == EASToken.TYPE.UNDERGRAD, token)
            }.isNotEmpty())
            val courses = read("courses") { source.getTimetableOfTermOnce(term, token) }
            val subjects = read("subjects") { source.getSubjectsOfTermOnce(token, term) }
            Log.i(TAG, "refresh courses=${courses.size} subjects=${subjects.size}")
            check(courses.isNotEmpty() && subjects.isNotEmpty())
            if (InstrumentationRegistry.getArguments().getString("hitaCompareReads") == "true") {
                // 不记录课程信息。区分合并分组变化与实际课次变化，重复课次也计数。
                fun slots(items: List<CourseItem>, withDetails: Boolean) = items.flatMap { course ->
                    course.weeks.flatMap { week ->
                        (course.begin until course.begin + course.last).map { period ->
                            listOf(week, course.dow, period, course.code) +
                                if (withDetails) listOf(course.name, course.classroom, course.teacher) else emptyList()
                        }
                    }
                }.groupingBy { it }.eachCount()
                val repeat = read("repeat") { source.getTimetableOfTermOnce(term, token) }
                val initial = slots(courses, false)
                val refreshed = slots(repeat, false)
                val matching = initial == refreshed
                val details = slots(courses, true) == slots(repeat, true)
                Log.i(TAG, "compare rows=${repeat.size} first=${initial.values.sum()} next=${refreshed.values.sum()} slots=$matching details=$details")
                check(initial.isNotEmpty() && matching && details)
            }
            check(!token.hasShenzhenWebSession() && !token.allowShenzhenApiRelogin)
        }
    }

    @Test fun previewCurrentTerm() {
        val apiOnly = InstrumentationRegistry.getArguments().getString("hitaApiOnly") == "true"
        val token = readOnlyToken("previewCurrentTerm", apiOnly)
        val source = EASWebSource()
        runBlocking {
            val terms = source.getAllTermsOnce(token)
            val current = terms.data.orEmpty().filter { it.isCurrent }
            Log.i(TAG, "terms state=${terms.state} rows=${terms.data?.size} current=${current.size}")
            check(terms.state == DataState.STATE.SUCCESS)
            val term = current.singleOrNull() ?: error("Missing unique current term")
            val building = if (apiOnly) {
                val buildings = source.getTeachingBuildingsOnce(token)
                Log.i(TAG, "buildings state=${buildings.state} rows=${buildings.data?.size}")
                assertTrue(buildings.state == DataState.STATE.SUCCESS && !buildings.data.isNullOrEmpty())
                requireNotNull(buildings.data).first { !it.id.isNullOrBlank() }
            } else null
            val date = source.getStartDateOnce(token, term)
            Log.i(TAG, "start state=${date.state} available=${date.data != null}")
            val schedule = source.getScheduleStructureOnce(term, token.stutype == EASToken.TYPE.UNDERGRAD, token)
            Log.i(TAG, "schedule state=${schedule.state} rows=${schedule.data?.size}")
            assertTrue(date.data != null && !schedule.data.isNullOrEmpty())
            val courses = source.getTimetableOfTermOnce(term, token)
            val unscheduled = Regex("""有 (\d+) 条记录未排时间""").find(courses.message.orEmpty())
                ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            Log.i(TAG, "preview state=${courses.state} rows=${courses.data?.size} unscheduled=$unscheduled")
            assertTrue(courses.state == DataState.STATE.SUCCESS && !courses.data.isNullOrEmpty())
            if (building != null) {
                val rooms = source.queryEmptyClassroomOnce(token, term, building, listOf("1"))
                Log.i(TAG, "rooms state=${rooms.state} rows=${rooms.data?.size}")
                assertTrue(rooms.state == DataState.STATE.SUCCESS)
            }
        }
    }

    private companion object {
        const val TAG = "HitaReadOnly"
    }
}
