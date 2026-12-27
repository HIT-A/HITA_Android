package cn.limpu.hita.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.EASToken.Campus
import cn.limpu.hita.data.model.timetable.TimetableStyleSheet
import cn.limpu.hita.data.source.web.eas.BenbuEASWebSource
import cn.limpu.hita.data.source.web.eas.CampusDefaultSchedule
import cn.limpu.hita.data.source.web.eas.EASWebSource
import cn.limpu.hita.data.source.web.eas.WeihaiEASWebSource
import cn.limpu.hita.data.source.web.service.EASService
import cn.limpu.hita.ui.main.timetable.TimetableGridGeometry
import cn.limpu.hita.ui.subject.applyPeriodTime
import cn.limpu.hita.ui.subject.subjectEditCopy
import com.limpu.component.data.DataState
import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 同一份虚构课表，分别经过三个本科教务的 HTTP 客户端、解析器和同步事务。 */
@RunWith(AndroidJUnit4::class)
class MockJwUndergraduateSyncTest {
    @Test fun harbinAcceptMove() = acceptMove(Campus.BENBU)
    @Test fun weihaiAcceptMove() = acceptMove(Campus.WEIHAI)
    @Test fun shenzhenAcceptMove() = acceptMove(Campus.SHENZHEN)

    @Test fun harbinKeepMove() = keepMove(Campus.BENBU)
    @Test fun weihaiKeepMove() = keepMove(Campus.WEIHAI)
    @Test fun shenzhenKeepMove() = keepMove(Campus.SHENZHEN)

    @Test fun harbinChangeRooms() = changeRooms(Campus.BENBU)
    @Test fun weihaiChangeRooms() = changeRooms(Campus.WEIHAI)
    @Test fun shenzhenChangeRooms() = changeRooms(Campus.SHENZHEN)

    @Test fun harbinAutomaticRefresh() = automaticRefresh(Campus.BENBU)
    @Test fun weihaiAutomaticRefresh() = automaticRefresh(Campus.WEIHAI)
    @Test fun shenzhenAutomaticRefresh() = automaticRefresh(Campus.SHENZHEN)

    @Test fun harbinFailureRecovery() = failureRecovery(Campus.BENBU)
    @Test fun weihaiFailureRecovery() = failureRecovery(Campus.WEIHAI)
    @Test fun shenzhenFailureRecovery() = failureRecovery(Campus.SHENZHEN)

    @Test fun harbinEveningPeriodSelection() = eveningPeriodSelection(Campus.BENBU)
    @Test fun weihaiEveningPeriodSelection() = eveningPeriodSelection(Campus.WEIHAI)
    @Test fun shenzhenEveningPeriodSelection() = eveningPeriodSelection(Campus.SHENZHEN)

    @Test fun harbinHistoryWhileSignedOut() = historyWhileSignedOut(Campus.BENBU)
    @Test fun weihaiHistoryWhileSignedOut() = historyWhileSignedOut(Campus.WEIHAI)
    @Test fun shenzhenHistoryWhileSignedOut() = historyWhileSignedOut(Campus.SHENZHEN)

    private fun historyWhileSignedOut(campus: Campus) = replayUndergraduate(campus) {
        val table = f.tables().single().id
        val original = stored()
        val account = f.preferences.getEasToken()
        // 对照组：仅退出并登录同一模拟账号，没有打开版本历史。
        f.preferences.clearEasToken()
        f.preferences.saveEasToken(account)
        checkSync("before", TimetableCheckResult.NO_PENDING)
        // 不手工注入第二份归属记录。和版本历史页一样读取当前表的版本列表。
        f.preferences.clearEasToken()
        TimetableVersionStore.forApplication(f.application, f.database).list(table)
        f.preferences.saveEasToken(account)
        val owners = f.database.timetableVersionDao().removalOwners(table).size
        val afterHistory = refresh("before")
        assertEquals(original, stored())
        replace()
        val afterReplace = refresh("before")
        assertMath(moved = false)
        val evidence = "$campus owners=$owners, afterHistory=$afterHistory, afterReplace=$afterReplace"
        assertEquals(evidence, TimetableCheckResult.NO_PENDING, afterReplace)
        assertEquals(evidence, TimetableCheckResult.NO_PENDING, afterHistory)
    }

    private fun eveningPeriodSelection(campus: Campus) = replayUndergraduate(campus) {
        // 初次导入最晚到第 8 节。即便没有晚课，也应能直接选到第 12 节。
        val initial = f.tables().single()
        assertEquals(CampusDefaultSchedule.undergraduate(campus), initial.scheduleStructure)
        assertEquals(12, initial.scheduleStructure.size)
        assertTrue(f.events().first().subjectEditCopy().applyPeriodTime(initial, 5, 11, 12))
        checkSync("moved", TimetableCheckResult.PENDING)
        decide(adopt = true)
        checkSync("moved", TimetableCheckResult.NO_PENDING)
        val table = f.tables().single()
        val schedule = table.scheduleStructure
        val expected = CampusDefaultSchedule.undergraduate(campus)
        // 按周视图的默认纵轴，在没有课程的那一天点 18:50。三校区此时都在第 9 节。
        val style = TimetableStyleSheet()
        val hit = TimetableGridGeometry.periodAt(
            y = ((18 - style.startHour) * 60 + 50).toFloat(),
            startHour = style.startHour, endHour = style.endHour,
            unitsPerMinute = 1f, schedule = schedule,
        )
        // 使用编辑器的实际判断，只在副本上试选周五第 9–10 节，不写回数据库。
        val evening = f.events().single { it.place == "A212" && it.fromNumber == 9 }
        val editable = evening.subjectEditCopy().applyPeriodTime(table, 5, 9, 10)
        val evidence = "$campus periods=${schedule.size}, 18:50 hit=$hit, editable=$editable"
        assertEquals(evidence, expected, schedule)
        assertEquals(evidence, expected[8], hit)
        assertEquals(evidence, expected[9], schedule.getOrNull(9))
        assertTrue(evidence, editable)
    }

    @Test fun harbinShortMorningTableNeedsVerifiedUndergraduateRefresh() = replayUndergraduate(Campus.BENBU) {
        val original = stored()
        val dao = f.database.timetableDao()
        val table = f.tables().single()
        table.scheduleStructure = table.scheduleStructure.take(4)
        dao.saveTimetableSync(table)
        TimetableScheduleStructureMigration.run(f.application, f.database)
        assertEquals(4, f.tables().single().scheduleStructure.size)
        checkSync("unavailable", TimetableCheckResult.FAILED)
        assertEquals(4, f.tables().single().scheduleStructure.size)
        checkSync("before", TimetableCheckResult.NO_PENDING)
        assertEquals(CampusDefaultSchedule.undergraduate(Campus.BENBU), f.tables().single().scheduleStructure)
        assertEquals(original, stored())
    }

    private fun acceptMove(campus: Campus) = replayUndergraduate(campus) {
        val original = stored()
        checkSync("before", TimetableCheckResult.NO_PENDING)
        checkSync("moved", TimetableCheckResult.PENDING)
        val move = rows().single()
        assertEquals(PendingChangeKind.LESSON_MOVED, move.kind)
        checkSync("moved", TimetableCheckResult.PENDING)
        assertEquals(move.fingerprint, rows().single().fingerprint)
        assertEquals(original, stored())
        decide(adopt = true)
        assertMath(moved = true)
        val updated = stored()
        checkSync("moved", TimetableCheckResult.NO_PENDING)
        assertEquals(updated, stored())
    }

    private fun keepMove(campus: Campus) = replayUndergraduate(campus) {
        val original = stored()
        checkSync("moved", TimetableCheckResult.PENDING)
        assertEquals(PendingChangeKind.LESSON_MOVED, rows().single().kind)
        decide(adopt = false)
        checkSync("moved", TimetableCheckResult.NO_PENDING)
        checkSync("before", TimetableCheckResult.NO_PENDING)
        assertEquals(original, stored())
    }

    private fun changeRooms(campus: Campus) = replayUndergraduate(campus) {
        checkSync("rooms", TimetableCheckResult.PENDING)
        assertEquals(4, rows().map { it.fingerprint }.distinct().size)
        assertTrue(rows().all { it.kind == PendingChangeKind.LESSON_DETAILS })
        decide(adopt = true)
        checkSync("rooms", TimetableCheckResult.NO_PENDING)
        val events = f.events()
        assertEquals(7, events.size)
        assertEquals(0, events.count { it.place == "T5605" })
        assertEquals(2, events.count { it.place == "T2102" && it.fromNumber == 3 })
        assertEquals(2, events.count { it.place == "T2815" && it.fromNumber == 5 })
    }

    private fun automaticRefresh(campus: Campus) = replayUndergraduate(campus) {
        val original = stored()
        // 自动同步同样走课表接口。额外的考试查询由测试夹具固定返回空列表。
        api = source("changed")
        val result = CompletableDeferred<AutoImportResult>()
        f.importer.startAutoImportCurrentTimetable(true) { result.complete(it) }
        assertEquals(AutoImportResult.SUCCESS, withTimeout(30_000L) { result.await() })
        assertEquals(3, f.changes.currentState().pendingUpdates.size)
        assertEquals(1, rows().count { it.kind == PendingChangeKind.LESSON_MOVED })
        assertEquals(5, rows().count { it.kind == PendingChangeKind.LESSON_DETAILS })
        assertEquals(original, stored())
        decide(adopt = true)
        checkSync("changed", TimetableCheckResult.NO_PENDING)
        assertEquals(1, f.events().count { it.teacher == "示例教师丁" })
        assertMath(moved = true)
    }

    private fun failureRecovery(campus: Campus) = replayUndergraduate(campus) {
        val original = stored()
        val denied = if (campus == Campus.SHENZHEN) TimetableCheckResult.DENIED else TimetableCheckResult.NOT_LOGGED_IN
        for (scenario in listOf("terms403", "week403", "unavailable", "broken", "empty")) {
            checkSync(scenario, if (scenario.endsWith("403")) denied else TimetableCheckResult.FAILED)
            assertEquals(scenario, original, stored())
            assertEquals(scenario, 12, f.tables().single().scheduleStructure.size)
            assertEquals(scenario, 0, f.changes.currentState().pendingCount)
        }
        checkSync("missing", TimetableCheckResult.OBSERVING)
        assertEquals(original, stored())
        checkSync("before", TimetableCheckResult.NO_PENDING)
        assertEquals(original, stored())
    }
}

internal fun replayUndergraduate(
    campus: Campus,
    initialScenario: String = "before",
    test: suspend MockJwReplay.() -> Unit,
) {
    assumeTrue("Requires local MockJW and mockJw=true",
        InstrumentationRegistry.getArguments().getString("mockJw") == "true")
    runBlocking {
        TimetableImportFlowHarness(campus).use { f ->
            val replay = MockJwReplay(f, campus, initialScenario)
            replay.importInitial()
            if (initialScenario == "before") replay.assertMath(moved = false)
            replay.test()
        }
    }
}

internal class MockJwReplay(val f: TimetableImportFlowHarness, val campus: Campus, initialScenario: String) {
    // 内存数据库的模拟会话只做本地归属比对。HTTP 端不用它的 Cookie 或任何真实账号。
    private val fake = EASToken().apply {
        campus = this@MockJwReplay.campus
        allowShenzhenApiRelogin = false
        if (campus == Campus.SHENZHEN) {
            accessToken = "mock-jw"
            shenzhenApiRole = "01"
        }
    }
    var api = source(initialScenario)

    fun source(scenario: String): EASService {
        val base = "http://127.0.0.1:18765/case/$scenario"
        return when (campus) {
            Campus.BENBU -> {
                val host = "$base/campus/harbin"
                BenbuEASWebSource(
                    teachingBuildingsHostOverride = host, onCookiesUpdated = null,
                    termsHostOverride = host, timetableHostOverride = host, loginHostOverride = host,
                    experimentHostOverride = host, electronicExperimentHostOverride = host,
                    examHostOverride = host, classroomHostOverride = host,
                    graduateTermsHostOverride = host, graduateTimetableHostOverride = host,
                    graduateBridgeHostOverride = host,
                )
            }
            Campus.WEIHAI -> {
                val host = "$base/campus/weihai"
                WeihaiEASWebSource(
                    teachingBuildingsHostOverride = host, onCookiesUpdated = null,
                    termsHostOverride = host, timetableHostOverride = host, loginHostOverride = host,
                    examHostOverride = host, classroomHostOverride = host,
                )
            }
            Campus.SHENZHEN -> EASWebSource(
                apiHostOverride = base, webHostOverride = base,
                examApiHostOverride = base, courseSelectionHostOverride = base,
            )
        }
    }

    private lateinit var tableId: String
    lateinit var replace: suspend () -> Unit
        private set

    suspend fun importInitial() {
        val term = requireNotNull(api.getAllTermsOnce(fake).data) {
            "Check MockJW on port 18765 and adb reverse for $campus"
        }.single { it.isCurrent }
        assertEquals("2026-2027-1", term.id)
        val date = requireNotNull(api.getStartDateOnce(fake, term).data)
        assertEquals("2026-08-31", SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(date.time))
        val periods = requireNotNull(api.getScheduleStructureOnce(term, true, fake).data)
        f.fetchTerms = { api.getAllTermsOnce(fake) }
        f.fetchDate = { api.getStartDateOnce(fake, term) }
        f.fetchSchedule = { api.getScheduleStructureOnce(term, true, fake) }
        f.fetchSubjects = { api.getSubjectsOfTermOnce(fake, term) }
        f.fetchCourses = { api.getTimetableOfTermOnce(it, fake) }
        replace = {
            val imported = f.importer.importTimetableOfTerm(f.session(), term, date, periods)
            assertEquals(imported.message, DataState.STATE.SUCCESS, imported.state)
        }
        replace()
        val table = f.tables().single()
        tableId = table.id
        assertEquals("${campus.name}:2026-20271", table.code)
    }

    suspend fun refresh(scenario: String): TimetableCheckResult {
        api = source(scenario)
        val result = CompletableDeferred<TimetableCheckResult>()
        f.importer.checkCurrentTimetable(TimetableCheck(setOf(tableId))) { result.complete(it) }
        val actual = withTimeout(30_000L) { result.await() }
        assertEquals(scenario, tableId, f.tables().single().id)
        return actual
    }

    suspend fun checkSync(scenario: String, expected: TimetableCheckResult) {
        assertEquals(scenario, expected, refresh(scenario))
        if (expected == TimetableCheckResult.NO_PENDING) assertEquals(0, f.changes.currentState().pendingCount)
    }

    fun rows() = f.changes.currentState().pendingUpdates.flatMap { it.rows }

    fun stored() = f.events().associate { it.id to listOf(it.from.time, it.to.time, it.place, it.teacher) }

    fun decide(adopt: Boolean) {
        val ids = rows().map { it.fingerprint }.toSet()
        assertTrue(ids.isNotEmpty())
        TimetableSourceApplier(f.application, f.preferences, f.changes, TimetableMutationLock(), f.database)
            .applyPendingConfirmations(if (adopt) ids else emptySet(), if (adopt) emptySet() else ids)
        assertEquals(0, f.changes.currentState().pendingCount)
    }

    fun assertMath(moved: Boolean) {
        val events = f.events()
        assertEquals(7, events.size)
        val math = events.filter { it.place == "A212" }.sortedBy { it.from.time }
        val (afternoon, evening) = when (campus) {
            Campus.BENBU -> "15:45–17:30" to "18:30–20:15"
            Campus.WEIHAI -> "16:05–17:50" to "18:40–20:25"
            Campus.SHENZHEN -> "16:00–17:45" to "18:45–20:30"
        }
        val from = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
        val to = SimpleDateFormat("HH:mm", Locale.ROOT)
        val second = if (moved) "2026-12-25 $evening" else "2026-12-23 $afternoon"
        assertEquals(listOf("2026-12-21 $afternoon", second), math.map { from.format(it.from) + "–" + to.format(it.to) })
        assertEquals(listOf(7, if (moved) 9 else 7), math.map { it.fromNumber })
    }
}
