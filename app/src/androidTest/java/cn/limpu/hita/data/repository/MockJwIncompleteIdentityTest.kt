package cn.limpu.hita.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.EASToken.Campus
import cn.limpu.hita.data.model.eas.ExamItem
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.source.preference.teachingKey
import com.limpu.component.data.DataState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 旧版在身份尚未补齐时可能存在有效会话，甚至留下仅按校区区分的课表来源。 */
@RunWith(AndroidJUnit4::class)
class MockJwIncompleteIdentityTest {
    @Test fun harbinDifferentCookieOnlyUsersCannotShareOneTable() = incomplete(Campus.BENBU)
    @Test fun weihaiDifferentCookieOnlyUsersCannotShareOneTable() = incomplete(Campus.WEIHAI)
    @Test fun harbinEnrichedUserCanExplicitlyRecoverOnlyOnce() = enrich(Campus.BENBU)
    @Test fun weihaiEnrichedUserCanExplicitlyRecoverOnlyOnce() = enrich(Campus.WEIHAI)

    @Test fun harbinNewTableCanRecoverInSameSession() = fresh(Campus.BENBU, false)
    @Test fun weihaiNewTableCanRecoverInSameSession() = fresh(Campus.WEIHAI, false)
    @Test fun harbinReloginRequiresConfirmation() = fresh(Campus.BENBU, true)
    @Test fun weihaiReloginRequiresConfirmation() = fresh(Campus.WEIHAI, true)

    @Test fun harbinForeignHistoryCannotPoisonInitial() = history(Campus.BENBU, true)
    @Test fun weihaiForeignHistoryCannotPoisonInitial() = history(Campus.WEIHAI, true)
    @Test fun shenzhenForeignHistoryCannotPoisonInitial() = history(Campus.SHENZHEN, true)
    @Test fun harbinForeignHistoryCannotPoisonSource() = history(Campus.BENBU, false)
    @Test fun weihaiForeignHistoryCannotPoisonSource() = history(Campus.WEIHAI, false)
    @Test fun shenzhenForeignHistoryCannotPoisonSource() = history(Campus.SHENZHEN, false)

    private suspend fun MockJwReplay.replaceState() = f.importer.importTimetableOfTerm(
        f.session(), requireNotNull(f.fetchTerms().data).single { it.isCurrent },
        requireNotNull(f.fetchDate().data), requireNotNull(f.fetchSchedule().data), TimetableImportMode.REPLACE,
    ).state

    private fun exam() = ExamItem().apply {
        courseName = "模拟考试"
        examDate = "2026-12-31"
        examTime = "09:00-11:00"
        examLocation = "B101"
    }

    private suspend fun MockJwReplay.auto(coursesFail: Boolean): AutoImportResult {
        val fetch = f.fetchCourses
        if (coursesFail) f.fetchCourses = { DataState(DataState.STATE.FETCH_FAILED) }
        f.fetchExams = { DataState(listOf(exam())) }
        val result = CompletableDeferred<AutoImportResult>()
        return try {
            withTimeout(30_000L) {
                f.importer.startAutoImportCurrentTimetable(true) { result.complete(it) }?.join()
                result.await()
            }
        } finally {
            f.fetchCourses = fetch
        }
    }

    private fun MockJwReplay.switchCookie(cookie: String) {
        val next = f.preferences.getEasToken().apply {
            username = null
            stuId = null
            id = null
            cookies.clear()
            cookies["JSESSIONID"] = cookie
            sessionGeneration++
        }
        f.preferences.clearEasToken()
        f.preferences.saveEasToken(next)
        assertTrue(f.session().loggedIn)
        assertNull(f.session().scope.ownerKey)
    }

    /** 仅模拟存量表，不能要求新版本先允许无身份的导入。 */
    private fun MockJwReplay.seedLegacySource(): String {
        val table = f.tables().single().id
        val dao = f.database.timetableVersionDao()
        val previous = f.preferences.teachingOwner.current
        val legacy = teachingKey(EASToken().apply { campus = this@seedLegacySource.campus })
        assertNotEquals(previous, legacy)
        val baseline = requireNotNull(dao.source(previous, table))
        val versions = historyRows(previous)
        assertTrue(versions.isNotEmpty())
        f.database.runInTransaction {
            dao.deleteSourcesForTables(listOf(table))
            dao.deleteVersionsForTables(listOf(table))
            dao.saveSource(baseline.copy(ownerKey = legacy))
            versions.forEach { dao.insert(it.copy(ownerKey = legacy)) }
        }
        switchCookie("local-fixture-a")
        assertEquals(listOf(legacy), dao.removalOwners(table))
        return legacy
    }

    private fun MockJwReplay.historyRows(owner: String) = f.database.timetableVersionDao().let { dao ->
        val table = f.tables().single().id
        dao.summaries(owner, table).map { requireNotNull(dao.get(owner, table, it.id)) }
    }

    private fun MockJwReplay.events() = f.database.eventItemDao().allEventsIncludingHidden(f.tables().single().id)
    private fun MockJwReplay.snapshot() = events().associate { it.id to EventEditHistoryStore.eventCodec().toJson(it) }
    private fun MockJwReplay.colors() = f.database.subjectDao().getSubjectsSync(f.tables().single().id)
        .associate { it.id to it.color }

    private fun MockJwReplay.rejectHistoryAndHide() {
        val table = f.tables().single().id
        val current = f.events().first { it.isTeachingCourse() }
        val versions = TimetableVersionStore.forApplication(f.application, f.database)
        assertTrue(versions.list(table).isEmpty())
        val repo = TimetableRepository(f.application, f.database, DisplayScopeSelector { error("不应切表") })
        assertThrows(IllegalArgumentException::class.java) {
            repo.writeSync(TimetableWriteOperation.Delete(listOf(current.id)))
        }
    }

    private fun incomplete(campus: Campus) = replayUndergraduate(campus) {
        val table = f.tables().single().id
        val legacy = seedLegacySource()
        val dao = f.database.timetableVersionDao()
        val history = historyRows(legacy)
        val source = requireNotNull(dao.source(legacy, table))
        val original = snapshot()
        val pending = f.changes.currentState()

        switchCookie("local-fixture-b")
        assertFalse(refresh("rooms").compared)
        assertNotEquals(AutoImportResult.SUCCESS, auto(false))
        assertNotEquals(AutoImportResult.SUCCESS, auto(true))
        assertEquals(DataState.STATE.FETCH_FAILED, replaceState())
        assertThrows(IllegalArgumentException::class.java) {
            ExamImportRepository(f.database, f.application).importIntoTimetable(listOf(exam()), table)
        }
        rejectHistoryAndHide()
        assertEquals(original, snapshot())
        assertEquals(history, historyRows(legacy))
        assertEquals(source, dao.source(legacy, table))
        assertEquals(listOf(legacy), dao.removalOwners(table))
        assertEquals(pending, f.changes.currentState())
    }

    private suspend fun MockJwReplay.checkTable(request: TimetableCheck): TimetableCheckResult {
        val result = CompletableDeferred<TimetableCheckResult>()
        f.importer.checkCurrentTimetable(request) { result.complete(it) }
        return withTimeout(30_000L) { result.await() }
    }

    private fun fresh(campus: Campus, relogin: Boolean) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mockJw") == "true")
        runBlocking {
            TimetableImportFlowHarness(campus).use { harness ->
                with(MockJwReplay(harness, campus, "before")) {
                    switchCookie("session-one")
                    importInitial()
                    val table = f.tables().single().id
                    val original = snapshot()
                    val first = f.preferences.teachingOwner.current
                    assertEquals(TimetableCheckResult.IDENTITY_INCOMPLETE, refresh("rooms"))
                    assertEquals(DataState.STATE.FETCH_FAILED, replaceState())
                    if (relogin) switchCookie("session-two")
                    f.preferences.saveEasToken(f.preferences.getEasToken().apply {
                        stuId = "mock-a"
                        username = stuId
                        sessionGeneration++
                    })
                    val current = f.preferences.teachingOwner.current
                    assertNotEquals(first, current)
                    assertNotEquals(AutoImportResult.SUCCESS, auto(false))
                    assertEquals(original, snapshot())
                    if (relogin) {
                        assertEquals(DataState.STATE.FETCH_FAILED, replaceState())
                        val ask = TimetableCheck(setOf(table))
                        assertEquals(TimetableCheckResult.OWNER_MISMATCH, checkTable(ask))
                        val offer = requireNotNull(ask.offer)
                        assertTrue(offer.missingIdentity)
                        assertEquals(original, snapshot())
                        assertNull(f.changes.selectedOwner(table))
                        assertEquals(TimetableCheckResult.PENDING, checkTable(TimetableCheck(setOf(table), offer)))
                        assertEquals(original, snapshot())
                        assertEquals(current, f.changes.selectedOwner(table))
                    } else {
                        assertEquals(DataState.STATE.SUCCESS, replaceState())
                        assertEquals(setOf("INITIAL", "SOURCE"), historyRows(current).map { it.reason }.toSet())
                        assertNotEquals(original, snapshot())
                        checkSync("rooms", TimetableCheckResult.NO_PENDING)
                    }
                }
            }
        }
    }

    private fun enrich(campus: Campus) = replayUndergraduate(campus) {
        val table = f.tables().single().id
        val personal = EventItem().apply {
            id = "personal"
            type = EventItem.TYPE.OTHER
            source = EventItem.SOURCE_MANUAL
            timetableId = table
            name = "本人日程"
            from = f.events().first().from
            to = f.events().first().to
        }
        f.database.eventItemDao().insertEventSync(personal)
        colors().keys.forEachIndexed { n, id -> f.database.subjectDao().changeSubjectColorSync(id, 0xff345678.toInt() + n) }
        val palette = colors()
        val legacy = seedLegacySource()
        val oldHistory = historyRows(legacy)
        val original = snapshot()
        val pending = f.changes.currentState()
        // 旧表只有校区键，即使本次会话补齐了学号也不能直接认领。
        f.preferences.saveEasToken(f.preferences.getEasToken().apply {
            stuId = "mock-a"
            username = stuId
        })
        val ownerA = f.preferences.teachingOwner.current
        assertNotEquals(legacy, ownerA)
        assertFalse(refresh("rooms").compared)
        assertNotEquals(AutoImportResult.SUCCESS, auto(false))
        assertNotEquals(AutoImportResult.SUCCESS, auto(true))
        assertEquals(original, snapshot())
        assertEquals(pending, f.changes.currentState())
        assertNull(f.database.timetableVersionDao().source(ownerA, table))
        assertEquals(DataState.STATE.FETCH_FAILED, replaceState())
        val ask = TimetableCheck(setOf(table))
        assertEquals(TimetableCheckResult.OWNER_MISMATCH, checkTable(ask))
        val stale = requireNotNull(ask.offer)
        assertTrue(stale.missingIdentity)
        assertEquals(original, snapshot())
        assertNull(f.changes.selectedOwner(table))
        f.preferences.saveEasToken(f.preferences.getEasToken().apply { sessionGeneration++ })
        assertEquals(TimetableCheckResult.OWNER_CHANGED, checkTable(TimetableCheck(setOf(table), stale)))
        assertEquals(original, snapshot())
        assertNull(f.changes.selectedOwner(table))
        val retry = TimetableCheck(setOf(table))
        assertEquals(TimetableCheckResult.OWNER_MISMATCH, checkTable(retry))
        val accepted = TimetableCheck(setOf(table), requireNotNull(retry.offer))
        assertEquals(TimetableCheckResult.PENDING, checkTable(accepted))
        assertEquals(original, snapshot())
        assertEquals(ownerA, f.changes.selectedOwner(table))
        assertEquals(DataState.STATE.SUCCESS, replaceState())
        checkSync("rooms", TimetableCheckResult.NO_PENDING)
        assertNotNull(f.database.timetableVersionDao().source(ownerA, table))
        assertEquals(2, f.events().count { it.place == "T2102" })
        assertEquals(palette, colors())
        val after = snapshot()
        assertEquals(original.getValue(personal.id), after.getValue(personal.id))
        assertEquals(oldHistory, historyRows(legacy))

        // 旧校区键不能再次成为 B 的认领入口。
        switchCookie("local-fixture-b")
        api = source("before")
        assertEquals(DataState.STATE.FETCH_FAILED, replaceState())
        f.preferences.saveEasToken(f.preferences.getEasToken().apply {
            stuId = "mock-b"
            username = stuId
        })
        assertFalse(refresh("before").compared)
        val foreign = TimetableCheck(setOf(table))
        assertEquals(TimetableCheckResult.OWNER_MISMATCH, checkTable(foreign))
        assertNull(foreign.offer)
        assertEquals(DataState.STATE.FETCH_FAILED, replaceState())
        assertEquals(after, snapshot())
        assertEquals(oldHistory, historyRows(legacy))
        assertNull(f.database.timetableVersionDao().source(f.preferences.teachingOwner.current, table))
    }

    private fun history(campus: Campus, initialOnly: Boolean) = replayUndergraduate(campus) {
        val table = f.tables().single().id
        val dao = f.database.timetableVersionDao()
        val accountA = f.preferences.getEasToken()
        val ownerA = f.preferences.teachingOwner.current
        dao.deleteSourcesForTables(listOf(table))
        if (initialOnly) {
            dao.deleteVersionsForTables(listOf(table))
            TimetableVersionStore.forApplication(f.application, f.database).list(table)
        }
        val history = historyRows(ownerA)
        assertTrue(history.isNotEmpty())
        assertEquals(initialOnly, history.all { it.reason == "INITIAL" })
        val original = snapshot()
        val other = f.preferences.getEasToken().apply {
            stuId = "mock-b"
            username = stuId
            sessionGeneration++
        }
        f.preferences.clearEasToken()
        f.preferences.saveEasToken(other)
        val ownerB = f.preferences.teachingOwner.current
        assertNotEquals(ownerA, ownerB)
        rejectHistoryAndHide()
        assertTrue(historyRows(ownerB).isEmpty())
        assertEquals(DataState.STATE.FETCH_FAILED, replaceState())
        assertEquals(original, snapshot())
        assertEquals(listOf(ownerA), dao.removalOwners(table))
        assertTrue(dao.sourceOwners(table).isEmpty())
        assertEquals(history, historyRows(ownerA))

        f.preferences.clearEasToken()
        f.preferences.saveEasToken(accountA.apply { sessionGeneration += 2 })
        assertEquals(DataState.STATE.SUCCESS, replaceState())
        checkSync("before", TimetableCheckResult.NO_PENDING)
        assertEquals(listOf(ownerA), dao.sourceOwners(table))
    }
}
