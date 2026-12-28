package cn.limpu.hita.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.model.eas.EASToken.Campus
import cn.limpu.hita.data.model.eas.ExamItem
import cn.limpu.hita.data.model.timetable.EventItem
import com.limpu.component.data.DataState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 同校区、同学期的两个模拟账号。每个场景使用独立的内存数据库和本机 MockJW。 */
@RunWith(AndroidJUnit4::class)
class MockJwAccountIsolationTest {
    @Test fun harbinSameOwner() = sameOwner(Campus.BENBU)
    @Test fun weihaiSameOwner() = sameOwner(Campus.WEIHAI)
    @Test fun shenzhenSameOwner() = sameOwner(Campus.SHENZHEN)

    @Test fun harbinOwnExamAfterCourseFailure() = sameOwner(Campus.BENBU, coursesFail = true)
    @Test fun weihaiOwnExamAfterCourseFailure() = sameOwner(Campus.WEIHAI, coursesFail = true)
    @Test fun shenzhenOwnExamAfterCourseFailure() = sameOwner(Campus.SHENZHEN, coursesFail = true)

    @Test fun harbinRejectsForeignAutoSync() = foreignOwner(Campus.BENBU, Attempt.AUTO)
    @Test fun weihaiRejectsForeignAutoSync() = foreignOwner(Campus.WEIHAI, Attempt.AUTO)
    @Test fun shenzhenRejectsForeignAutoSync() = foreignOwner(Campus.SHENZHEN, Attempt.AUTO)

    @Test fun harbinRejectsForeignExamAfterCourseFailure() = foreignOwner(Campus.BENBU, Attempt.EXAM_ONLY)
    @Test fun weihaiRejectsForeignExamAfterCourseFailure() = foreignOwner(Campus.WEIHAI, Attempt.EXAM_ONLY)
    @Test fun shenzhenRejectsForeignExamAfterCourseFailure() = foreignOwner(Campus.SHENZHEN, Attempt.EXAM_ONLY)

    @Test fun harbinRejectsForeignReplacement() = foreignOwner(Campus.BENBU, Attempt.REPLACE)
    @Test fun weihaiRejectsForeignReplacement() = foreignOwner(Campus.WEIHAI, Attempt.REPLACE)
    @Test fun shenzhenRejectsForeignReplacement() = foreignOwner(Campus.SHENZHEN, Attempt.REPLACE)

    @Test fun harbinHistoryCannotClaimTable() = foreignOwner(Campus.BENBU, Attempt.HISTORY_THEN_REPLACE)
    @Test fun weihaiHistoryCannotClaimTable() = foreignOwner(Campus.WEIHAI, Attempt.HISTORY_THEN_REPLACE)
    @Test fun shenzhenHistoryCannotClaimTable() = foreignOwner(Campus.SHENZHEN, Attempt.HISTORY_THEN_REPLACE)

    private enum class Attempt { AUTO, EXAM_ONLY, REPLACE, HISTORY_THEN_REPLACE }

    private suspend fun MockJwReplay.autoSync(coursesFail: Boolean): AutoImportResult {
        val fetch = f.fetchCourses
        if (coursesFail) f.fetchCourses = { DataState(DataState.STATE.FETCH_FAILED) }
        f.fetchExams = {
            DataState(listOf(ExamItem().apply {
                courseName = "模拟考试"
                examDate = "2026-12-31"
                examTime = "09:00-11:00"
                examLocation = "B101"
            }))
        }
        val result = CompletableDeferred<AutoImportResult>()
        return try {
            withTimeout(30_000L) {
                f.importer.startAutoImportCurrentTimetable(true) { result.complete(it) }?.join()
                result.await()
            }
        } finally {
            // 后续手动覆盖应收到正常课程，避免把网络失败误当成归属保护。
            f.fetchCourses = fetch
        }
    }

    // 课程暂时请求失败时，已核对来源的本人课表仍然允许独立更新考试。
    private fun sameOwner(campus: Campus, coursesFail: Boolean = false) = replayUndergraduate(campus) {
        val table = f.tables().single().id
        val owner = f.preferences.teachingOwner.current
        val original = stored()
        api = source("rooms")
        val status = autoSync(coursesFail)
        assertEquals(if (coursesFail) AutoImportResult.FAILED else AutoImportResult.SUCCESS, status)
        val exam = f.events().single { it.type == EventItem.TYPE.EXAM }
        assertEquals("B101", exam.place)
        assertEquals(original, stored() - exam.id)
        assertEquals(listOf(owner), f.database.timetableVersionDao().sourceOwners(table))
        assertEquals(if (coursesFail) 0 else 4, rows().size)
    }

    private suspend fun MockJwReplay.replaceState() = f.importer.importTimetableOfTerm(
        f.session(), requireNotNull(f.fetchTerms().data).single { it.isCurrent },
        requireNotNull(f.fetchDate().data), requireNotNull(f.fetchSchedule().data), TimetableImportMode.REPLACE,
    ).state

    private fun MockJwReplay.switchAccount(accountId: String = "mock-user-b") {
        val other = f.preferences.getEasToken().apply {
            stuId = accountId
            username = accountId
            sessionGeneration += 1
        }
        f.preferences.clearEasToken()
        f.preferences.saveEasToken(other)
        assertTrue(f.session().loggedIn)
    }

    private fun MockJwReplay.editPersonalOccurrence() {
        val original = f.events().first { it.place != "A212" }
        val edited = f.database.eventItemDao().getEventsInIdsIncludingHiddenSync(listOf(original.id))
            .single().apply { place = "个人教室" }
        val repository = TimetableRepository(f.application, f.database, DisplayScopeSelector { error("不应切表") })
        assertTrue(repository.writeSync(TimetableWriteOperation.ReplaceTeachingOccurrence(original, edited)))
    }

    private fun foreignOwner(campus: Campus, attempt: Attempt) = replayUndergraduate(campus) {
        val table = f.tables().single().id
        val ownerA = f.preferences.teachingOwner.current
        val versions = f.database.timetableVersionDao()
        val codec = EventEditHistoryStore.eventCodec()
        fun events() = f.database.eventItemDao().allEventsIncludingHidden(table)
        fun snapshot() = events().associate { it.id to codec.toJson(it) }
        fun history() = versions.summaries(ownerA, table).map { versions.get(ownerA, table, it.id) }
        fun colors() = f.database.subjectDao().getSubjectsSync(table).associate { it.id to it.color }

        // A 的原课、隐藏状态、个人副本和一条已读但尚未决定的调课都必须保留。
        editPersonalOccurrence()
        assertTrue(events().any { it.source == EventItem.SOURCE_MANUAL && it.place == "个人教室" })
        assertTrue(events().any { it.isTeachingCourse() && it.hidden != 0 })
        checkSync("moved", TimetableCheckResult.PENDING)
        assertEquals(1, rows().size)
        f.changes.markPromptShown(f.changes.currentState().promptKeys())
        val pending = f.changes.currentState()
        val original = snapshot()
        val palette = colors()
        val priorHistory = history()
        assertTrue(priorHistory.isNotEmpty())
        val baseline = requireNotNull(versions.source(ownerA, table))

        switchAccount()
        val ownerB = f.preferences.teachingOwner.current
        assertNotEquals(ownerA, ownerB)
        checkSync("rooms", TimetableCheckResult.OWNER_MISMATCH)
        if (attempt == Attempt.HISTORY_THEN_REPLACE) {
            val store = TimetableVersionStore.forApplication(f.application, f.database)
            assertTrue(store.list(table).isEmpty())
            assertTrue(versions.summaries(ownerB, table).isEmpty())
        }
        when (attempt) {
            Attempt.AUTO, Attempt.EXAM_ONLY ->
                assertEquals(AutoImportResult.FAILED, autoSync(attempt == Attempt.EXAM_ONLY))
            Attempt.REPLACE, Attempt.HISTORY_THEN_REPLACE ->
                assertEquals(DataState.STATE.FETCH_FAILED, replaceState())
        }
        assertEquals(table, f.tables().single().id)
        assertTrue(events().none { it.type == EventItem.TYPE.EXAM })
        assertEquals(original, snapshot())
        assertEquals(palette, colors())
        assertEquals(baseline, versions.source(ownerA, table))
        assertNull(versions.source(ownerB, table))
        assertEquals(listOf(ownerA), versions.removalOwners(table))
        assertEquals(priorHistory, history())
        assertEquals(pending, f.changes.currentState())
    }

    @Test fun harbinOldSourceCannotSyncBeforeSelection() = mixedOwners(Campus.BENBU, false)
    @Test fun weihaiOldSourceCannotSyncBeforeSelection() = mixedOwners(Campus.WEIHAI, false)
    @Test fun shenzhenOldSourceCannotSyncBeforeSelection() = mixedOwners(Campus.SHENZHEN, false)

    @Test fun harbinConfirmedOwnerRejectsOldSource() = mixedOwners(Campus.BENBU, true)
    @Test fun weihaiConfirmedOwnerRejectsOldSource() = mixedOwners(Campus.WEIHAI, true)
    @Test fun shenzhenConfirmedOwnerRejectsOldSource() = mixedOwners(Campus.SHENZHEN, true)

    private fun mixedOwners(campus: Campus, selectA: Boolean) = replayUndergraduate(campus) {
        // B 曾经真实导入过，留下可用的版本、旧文件快照和待处理调课。保留同一张课表的 ID。
        val table = f.tables().single()
        val term = requireNotNull(f.fetchTerms().data).single { it.isCurrent }
        val tokenB = f.preferences.getEasToken()
        val ownerB = f.preferences.teachingOwner.current
        val versions = f.database.timetableVersionDao()
        val oldStore = TimetableVersionStore.forApplication(f.application, f.database)
        val previous = versions.summaries(ownerB, table.id).first()
        val backup = requireNotNull(f.snapshots.capture(ownerB, term, table, TimetableSnapshotKind.IMPORTED))
        checkSync("moved", TimetableCheckResult.PENDING)
        val stale = rows().single().fingerprint

        // 复现升级前已存在两份导入基线的课表。A 可经过用户明确的覆盖操作确认来源。
        switchAccount("mock-user-a")
        val ownerA = f.preferences.teachingOwner.current
        assertTrue(oldStore.list(table.id).isEmpty())
        val sources = SourceTimetableStore(f.database)
        val sourceB = requireNotNull(sources.state(ownerB, table.id))
        sources.save(ownerA, table.id, sourceB)
        assertEquals(setOf(ownerA, ownerB), versions.sourceOwners(table.id).toSet())
        assertEquals(TimetableCheckResult.OWNER_CONFLICT, refresh("rooms"))
        if (selectA) {
            replace()
            assertEquals(TimetableCheckResult.NO_PENDING, refresh("rooms"))
            assertEquals(ownerA, f.changes.currentState().syncOwners[table.id])
        }
        val pending = f.changes.currentState()
        assertEquals(stale, rows().single().fingerprint)
        val sourceA = requireNotNull(sources.state(ownerA, table.id))
        val original = stored()
        val historyA = versions.summaries(ownerA, table.id)
        val historyB = versions.summaries(ownerB, table.id)

        f.preferences.clearEasToken()
        f.preferences.saveEasToken(tokenB.apply { sessionGeneration += 2 })
        assertEquals(ownerB, f.preferences.teachingOwner.current)
        val rejected = if (selectA) TimetableCheckResult.OWNER_MISMATCH else TimetableCheckResult.OWNER_CONFLICT
        assertEquals(rejected, refresh("changed"))
        assertEquals(AutoImportResult.FAILED, autoSync(coursesFail = false))
        assertEquals(AutoImportResult.FAILED, autoSync(coursesFail = true))
        val applier = TimetableSourceApplier(f.application, f.preferences, f.changes, TimetableMutationLock(), f.database)
        assertThrows(IllegalStateException::class.java) {
            applier.applyPendingConfirmations(setOf(stale), emptySet())
        }
        assertThrows(IllegalStateException::class.java) {
            applier.applyPendingConfirmations(emptySet(), setOf(stale))
        }
        if (selectA) {
            assertEquals(DataState.STATE.FETCH_FAILED, replaceState())
            val store = TimetableVersionStore.forApplication(f.application, f.database)
            assertTrue(store.list(table.id).isEmpty())
            // A 的课表不能被 B 的旧版本或文件快照覆盖，也不能凭版本 ID 恢复 A 的版本。
            for (version in listOf(previous, historyA.first())) {
                assertThrows(IllegalStateException::class.java) {
                    store.restore(table.id, version.id, version.revision)
                }
            }
            val repository = TimetableRepository(f.application, f.database, DisplayScopeSelector { error("不应切表") })
            assertThrows(IllegalArgumentException::class.java) {
                repository.writeSync(TimetableWriteOperation.Delete(listOf(original.keys.first())))
            }
            assertEquals(DataState.STATE.FETCH_FAILED, f.importer.restoreTimetableSnapshot(f.session(), backup.id).state)
        }
        assertEquals(original, stored())
        assertEquals(pending, f.changes.currentState())
        assertEquals(sourceA, sources.state(ownerA, table.id))
        assertEquals(sourceB, sources.state(ownerB, table.id))
        assertEquals(historyA, versions.summaries(ownerA, table.id))
        assertEquals(historyB, versions.summaries(ownerB, table.id))
    }

    @Test fun harbinLegacyHistoryWithoutBaseline() = legacyHistory(Campus.BENBU)
    @Test fun weihaiLegacyHistoryWithoutBaseline() = legacyHistory(Campus.WEIHAI)
    @Test fun shenzhenLegacyHistoryWithoutBaseline() = legacyHistory(Campus.SHENZHEN)

    private fun legacyHistory(campus: Campus) = replayUndergraduate(campus) {
        val table = f.tables().single().id
        val dao = f.database.timetableVersionDao()
        val original = stored()
        val login = f.preferences.getEasToken()
        val owner = f.preferences.teachingOwner.current
        dao.deleteSourcesForTables(listOf(table))
        dao.deleteVersionsForTables(listOf(table))
        f.preferences.clearEasToken()
        val anonymous = f.preferences.teachingOwner.current
        val history = TimetableVersionStore.forApplication(f.application, f.database).list(table)
        assertEquals("INITIAL", history.single().reason)
        f.preferences.saveEasToken(login)
        assertEquals(AutoImportResult.FAILED, autoSync(coursesFail = false))
        assertEquals(AutoImportResult.FAILED, autoSync(coursesFail = true))
        assertEquals(original, stored())
        assertTrue(dao.sourceOwners(table).isEmpty())
        // 退出时的 INITIAL 不授予后台写入权，也不应永久锁死旧表。
        assertEquals(DataState.STATE.SUCCESS, replaceState())
        assertEquals(listOf(owner), dao.sourceOwners(table))
        assertEquals(history, dao.summaries(anonymous, table))
        checkSync("before", TimetableCheckResult.NO_PENDING)
        assertEquals(AutoImportResult.SUCCESS, autoSync(coursesFail = false))
    }

    @Test fun aRealForeignHistoryWithoutBaselineIsNotAnAnonymousLegacyTable() =
        replayUndergraduate(Campus.BENBU) {
            val table = f.tables().single().id
            val original = stored()
            val dao = f.database.timetableVersionDao()
            dao.deleteSourcesForTables(listOf(table))
            switchAccount()
            assertEquals(DataState.STATE.FETCH_FAILED, replaceState())
            assertTrue(dao.sourceOwners(table).isEmpty())
            assertEquals(original, stored())
        }

    @Test fun changedOwnerSetRequiresTheConfirmedStudentToReplaceAgain() =
        replayUndergraduate(Campus.WEIHAI) {
            val table = f.tables().single().id
            val owner = f.preferences.teachingOwner.current
            val dao = f.database.timetableVersionDao()
            val sources = SourceTimetableStore(f.database)
            val baseline = requireNotNull(sources.state(owner, table))
            sources.save("other", table, baseline)
            replace()
            assertEquals(owner, f.changes.confirmedSource(table, dao.removalOwners(table)))
            dao.deleteSourcesForTables(listOf(table))
            sources.save(owner, table, baseline)
            assertEquals(listOf(owner), dao.removalOwners(table))
            assertEquals(TimetableCheckResult.OWNER_CONFLICT, refresh("before"))
            assertEquals(AutoImportResult.FAILED, autoSync(coursesFail = true))
            replace()
            checkSync("before", TimetableCheckResult.NO_PENDING)
            assertEquals(owner, f.changes.confirmedSource(table, dao.removalOwners(table)))
        }

    @Test fun harbinDeclinedNewCourseWithoutCodeStaysDeclined() = unnumbered(Campus.BENBU)
    @Test fun weihaiDeclinedNewCourseWithoutCodeStaysDeclined() = unnumbered(Campus.WEIHAI)

    private fun unnumbered(campus: Campus) = replayUndergraduate(campus) {
        val fetch = f.fetchCourses
        f.fetchSubjects = { DataState(mutableListOf()) }
        var omitMath = true
        f.fetchCourses = { term ->
            fetch(term).also { result ->
                result.data = requireNotNull(result.data)
                    .filterNot { omitMath && it.classroom == "A212" }.onEach { it.code = null }
            }
        }
        replace()
        assertTrue(f.events().none { it.place == "A212" })
        omitMath = false
        checkSync("before", TimetableCheckResult.PENDING)
        assertEquals(2, rows().size)
        decide(adopt = false)
        checkSync("before", TimetableCheckResult.NO_PENDING)
        assertTrue(f.events().none { it.place == "A212" })
    }
}
