package cn.limpu.hita.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.source.web.eas.EASWebSource
import com.limpu.component.data.DataState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit opt-in only. See README_DEV.md. Never read an account from the app. */
@RunWith(AndroidJUnit4::class)
class MockJwLoopbackTest {
    @Test fun replayWithRealParserAndIsolatedDatabase() {
        assumeTrue(
            "Requires the standalone MockJW service and mockJw=true (see README_DEV.md)",
            InstrumentationRegistry.getArguments().getString("mockJw") == "true",
        )
        runBlocking {
            TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
                // Do not use even the harness's session cookies on the wire.
                val fake = EASToken().apply {
                    campus = EASToken.Campus.SHENZHEN
                    accessToken = "mock-jw"
                    shenzhenApiRole = "01"
                    allowShenzhenApiRelogin = false
                }
                fun source(case: String): EASWebSource {
                    val host = "http://127.0.0.1:18765/case/$case"
                    return EASWebSource(apiHostOverride = host, webHostOverride = host,
                        examApiHostOverride = host, courseSelectionHostOverride = host)
                }
                var api = source("before")
                val term = requireNotNull(api.getAllTermsOnce(fake).data) {
                    "Check the MockJW service and adb reverse on port 18765 (see README_DEV.md)"
                }.single { it.isCurrent }
                val date = requireNotNull(api.getStartDateOnce(fake, term).data)
                val periods = requireNotNull(api.getScheduleStructureOnce(term, true, fake).data)
                f.fetchTerms = { api.getAllTermsOnce(fake) }
                f.fetchDate = { api.getStartDateOnce(fake, term) }
                f.fetchSchedule = { api.getScheduleStructureOnce(term, true, fake) }
                f.fetchSubjects = { api.getSubjectsOfTermOnce(fake, term) }
                f.fetchCourses = { api.getTimetableOfTermOnce(it, fake) }
                assertEquals(DataState.STATE.SUCCESS,
                    f.importer.importTimetableOfTerm(f.session(), term, date, periods).state)
                val table = f.tables().single().id
                fun storedCourses() = f.events().associate { event ->
                    event.id to listOf(event.from.time, event.to.time, event.place, event.teacher)
                }
                val original = storedCourses()
                assertEquals(7, original.size)
                suspend fun refresh(case: String): TimetableCheckResult {
                    api = source(case)
                    val result = CompletableDeferred<TimetableCheckResult>()
                    f.importer.checkCurrentTimetable(TimetableCheck(setOf(table))) { result.complete(it) }
                    return withTimeout(30_000L) { result.await() }
                }
                for ((case, expected) in listOf(
                    "terms403" to TimetableCheckResult.DENIED,
                    "week403" to TimetableCheckResult.DENIED,
                    "broken" to TimetableCheckResult.FAILED,
                    "empty" to TimetableCheckResult.FAILED,
                    "unavailable" to TimetableCheckResult.FAILED,
                )) {
                    assertEquals(case, expected, refresh(case))
                    assertEquals(case, original, storedCourses())
                    assertEquals(case, 0, f.changes.currentState().pendingCount)
                }
                assertEquals(TimetableCheckResult.PENDING, refresh("changed"))
                val rows = f.changes.currentState().pendingUpdates.flatMap { it.rows }
                assertEquals(1, rows.count { it.kind == PendingChangeKind.LESSON_MOVED })
                assertEquals(5, rows.count { it.kind == PendingChangeKind.LESSON_DETAILS })
                assertEquals(TimetableCheckResult.PENDING, refresh("changed"))
                val repeated = f.changes.currentState().pendingUpdates.flatMap { it.rows }
                assertEquals(6, rows.map { it.fingerprint }.distinct().size)
                assertEquals(rows.sortedBy { it.fingerprint }, repeated.sortedBy { it.fingerprint })
                assertEquals(original, storedCourses())
                TimetableSourceApplier(f.application, f.preferences, f.changes, TimetableMutationLock(), f.database)
                    .applyPendingConfirmations(rows.map { it.fingerprint }.toSet(), emptySet())
                assertEquals(TimetableCheckResult.NO_PENDING, refresh("changed"))
                assertEquals(0, f.changes.currentState().pendingCount)
                val events = f.events()
                assertEquals(7, events.size)
                assertEquals(listOf(7, 9), events.filter { it.place == "A212" }.map { it.fromNumber }.sorted())
                assertEquals(2, events.count { it.place == "T2102" })
                assertEquals(2, events.count { it.place == "T2815" })
                assertEquals(1, events.count { it.teacher == "示例教师丁" })
            }
        }
    }
}
