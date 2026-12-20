package cn.limpu.hita.data.repository

import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.ExamItem
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.model.timetable.TimetableGroupEntity
import cn.limpu.hita.data.repository.TimetableImportFlowHarness.Companion.course
import cn.limpu.hita.data.repository.TimetableImportFlowHarness.Companion.date
import cn.limpu.hita.data.repository.TimetableImportFlowHarness.Companion.term
import com.limpu.component.data.DataState
import java.util.Calendar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.After
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimetableImportFlowInstrumentedTest {
    // Keep a synthetic host visible: vendor background freezing otherwise suspends timed imports.
    private var host: ActivityScenario<ComponentActivity>? = null
    @Before fun keepTestProcessVisible() {
        host = ActivityScenario.launch(ComponentActivity::class.java).also { scenario ->
            scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
    }
    @After fun closeTestHost() { host?.close() }

    @Test fun hiddenTeachingOccurrencesStayHiddenAcrossRefreshAndSourceMoves() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            fixture.import()
            val table = fixture.tables().single()
            fixture.database.runInTransaction {
                TeachingVisibilityStore(fixture.database).set(fixture.events(), true)
            }
            assertEquals(DataState.STATE.SUCCESS, fixture.import(TimetableImportMode.MERGE).state)
            assertTrue(fixture.changes.currentState().pendingUpdates.isEmpty())
            fixture.fetchCourses = { DataState(listOf(course().apply { dow = 2 })) }
            assertEquals(DataState.STATE.SUCCESS, fixture.import(TimetableImportMode.REPLACE).state)
            val classes = fixture.database.eventItemDao().versionClasses(table.id)
            assertEquals(2, classes.size)
            assertTrue(classes.all { it.hidden == 1 && it.getDow() == 2 })
            assertTrue(fixture.snapshots.snapshots(FollowedTeachingSectionStore.ownerKey(fixture.token), term().id).isEmpty())
        }
    }

    @Test fun unchangedSourceNeverRecreatesLocallyDeletedLessonsAcrossCampuses() = runBlocking {
        for (campus in EASToken.Campus.entries) {
            TimetableImportFlowHarness(campus).use { fixture ->
                assertEquals(DataState.STATE.SUCCESS, fixture.import().state)
                val table = fixture.tables().single()
                val owner = FollowedTeachingSectionStore.ownerKey(fixture.token)
                assertNotNull(SourceTimetableStore(fixture.database).state(owner, table.id))
                fixture.database.eventItemDao().deleteImportedClassesFromSubjectsSync(table.id,
                    fixture.events().map { it.subjectId }.distinct())
                assertEquals(DataState.STATE.SUCCESS, fixture.import(TimetableImportMode.MERGE).state)
                assertTrue("$campus must preserve local deletion", fixture.events().isEmpty())
                assertTrue("$campus must not invent upstream additions", fixture.changes.currentState().pendingUpdates.isEmpty())
            }
        }
    }

    @Test fun rejectedImportDoesNotNormalizeTheCallersCalendar() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            fixture.preferences.saveEasToken(fixture.token.apply { cookies.clear() })
            val input = date()
            val original = input.clone() as Calendar
            val state = fixture.importer.importTimetableOfTerm(fixture.session(), term(), input, Timetable().getDefaultTimeStructure())
            assertEquals(DataState.STATE.NOT_LOGGED_IN, state.state)
            assertEquals(original, input)
            assertTrue(fixture.tables().isEmpty())
        }
    }

    @Test fun replaceKeepsManualEventsAndLocalNameGroupAndDeduplicatesLessons() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            assertEquals(DataState.STATE.SUCCESS, fixture.import().state)
            val table = fixture.tables().single()
            fixture.database.timetableGroupDao().saveGroupSync(TimetableGroupEntity().apply { id = "group"; name = "mine" })
            table.name = "Personal title"; table.groupId = "group"
            fixture.database.timetableDao().saveTimetableSync(table)
            fixture.database.eventItemDao().insertEventSync(EventItem().apply {
                id = "manual"; timetableId = table.id; source = EventItem.SOURCE_MANUAL; name = "Personal event"
            })
            fixture.fetchCourses = { DataState(listOf(course("New title").apply { classroom = "B202" }, course("New title").apply { classroom = "B202" })) }
            assertEquals(DataState.STATE.SUCCESS, fixture.import().state)
            val stored = fixture.tables().single()
            assertEquals("Personal title", stored.name); assertEquals("group", stored.groupId)
            assertEquals(3, fixture.events().size)
            assertEquals(2, fixture.events().count { it.name == "New title" })
            assertTrue(fixture.events().any { it.id == "manual" })
            assertEquals(0, fixture.snapshots.snapshots(FollowedTeachingSectionStore.ownerKey(fixture.token), term().id).size)
        }
    }

    @Test fun shenzhenParallelCoursesStaySeparateOnReplaceAndMerge() = runBlocking {
        for (firstMode in listOf(TimetableImportMode.REPLACE, TimetableImportMode.MERGE)) {
            TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { fixture ->
                var codes = listOf("CS1001", "CS1002", "CS1001")
                fixture.fetchCourses = { DataState(codes.map { value -> course().apply { code = value } }) }
                assertEquals(DataState.STATE.SUCCESS, fixture.import(firstMode).state)
                val table = fixture.tables().single()
                fun checkCourses() {
                    val subjects = fixture.database.subjectDao().getSubjectsSync(table.id).associateBy { it.id }
                    val codesByEvent = fixture.events().map { subjects.getValue(it.subjectId).code }
                    assertEquals(mapOf("CS1001" to 2, "CS1002" to 2), codesByEvent.groupingBy { it }.eachCount())
                }
                checkCourses()
                codes = listOf("CS1002", "CS1001", "CS1002")
                assertEquals(DataState.STATE.SUCCESS, fixture.import(TimetableImportMode.MERGE).state)
                assertTrue(fixture.changes.currentState().pendingUpdates.isEmpty())
                checkCourses()
            }
        }
    }

    @Test fun shenzhenMetadataAndFreeTimeExperimentsUseTheSameImportCommit() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { fixture ->
            fixture.fetchCourses = { DataState(listOf(course().apply { teacher = null }, course("Experiment").apply {
                code = "EXP"; begin = -1; last = -1; startTime = "15:40"; endTime = "18:10"; weeks = mutableListOf(1)
            })) }
            fixture.fetchSubjects = { DataState(mutableListOf(TermSubject().apply {
                name = "Algorithms"; code = "CS101"; teacher = "Metadata teacher"; credit = 3.5f; field = "major"; nature = "required"
            })) }
            assertEquals(DataState.STATE.SUCCESS, fixture.import().state)
            val table = fixture.tables().single()
            val subject = fixture.database.subjectDao().getSubjectsSync(table.id).first { it.code == "CS101" }
            assertEquals(3.5f, subject.credit); assertEquals("major", subject.field); assertEquals("required", subject.nature)
            assertEquals(listOf("timetable", "subjects"), fixture.calls.toList())
            assertTrue(fixture.events().filter { it.name == "Algorithms" }.all { it.teacher == "Metadata teacher" })
            val experiment = fixture.events().single { it.name == "Experiment" }
            val calendar = Calendar.getInstance().apply { timeInMillis = experiment.from.time }
            assertEquals(15, calendar.get(Calendar.HOUR_OF_DAY)); assertEquals(40, calendar.get(Calendar.MINUTE))
            assertEquals(0, experiment.fromNumber)
        }
    }

    private suspend fun TimetableImportFlowHarness.refreshShenzhen() {
        val outcome = CompletableDeferred<AutoImportResult>()
        withTimeout(15_000) {
            checkNotNull(importer.startAutoImportCurrentTimetable(true) { outcome.complete(it) }).join()
            assertEquals(AutoImportResult.SUCCESS, outcome.await())
        }
    }

    private fun TimetableImportFlowHarness.applyRows(vararg kinds: PendingChangeKind) {
        val rows = changes.currentState().pendingUpdates.flatMap { it.rows }
        val adopted = rows.filter { it.kind in kinds }.map { it.fingerprint }.toSet()
        val ignored = rows.map { it.fingerprint }.filterNot { it in adopted }
        TimetableSourceApplier(application, preferences, changes, TimetableMutationLock(), database)
            .applyPendingConfirmations(adopted, ignored)
    }

    private fun TimetableImportFlowHarness.labAt(room: String) {
        fetchCourses = {
            DataState(listOf(course("【实验】查找").apply {
                code = "EXP1"; classroom = room; dow = 2; begin = 5; weeks = mutableListOf(1)
            }))
        }
    }

    private suspend fun TimetableImportFlowHarness.importLab(): String {
        preferences.saveEasToken(preferences.getEasToken().apply {
            username = stuId; id = null; shenzhenApiRole = "01"
        })
        labAt("B101")
        assertEquals(DataState.STATE.SUCCESS, import().state)
        assertEquals("B101", events().single().place)
        return preferences.teachingOwner.current
    }

    private suspend fun TimetableImportFlowHarness.checkRejected(room: String = "B101") {
        val result = CompletableDeferred<AutoImportResult>()
        withTimeout(15_000) {
            importer.startAutoImportCurrentTimetable(true) { result.complete(it) }?.join()
            assertEquals(AutoImportResult.FAILED, result.await())
        }
        assertEquals(room, events().single().place)
        assertTrue(changes.currentState().pendingUpdates.isEmpty())
    }

    @Test fun enrichedShenzhenAccountKeepsOriginalLabBaselineUntilConfirmed() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            val owner = f.importLab()
            val table = f.tables().single().id
            val scope = f.session().scope
            f.preferences.saveEasToken(f.preferences.getEasToken().apply { id = "record-a" })
            assertEquals(scope, f.session().scope)
            assertNotEquals(owner, f.preferences.teachingOwner.current)
            assertTrue(TimetableVersionStore.forApplication(f.application, f.database).list(table).isEmpty())
            assertEquals(listOf(owner), f.database.timetableVersionDao().removalOwners(table))
            f.labAt("B202")
            f.refreshShenzhen()
            val update = f.changes.currentState().pendingUpdates.single()
            assertEquals(owner, update.ownerKey)
            assertEquals(PendingChangeKind.LESSON_DETAILS, update.rows.single().kind)
            assertEquals(owner, f.preferences.teachingOwner.changes.value)
            assertEquals("B101", f.events().single().place)
            f.refreshShenzhen()
            assertEquals(update.rows, f.changes.currentState().pendingUpdates.single().rows)
            f.applyRows(PendingChangeKind.LESSON_DETAILS)
            assertEquals("B202", f.events().single().place)
            f.refreshShenzhen()
            assertTrue(f.changes.currentState().pendingUpdates.isEmpty())
            assertEquals(listOf(owner), f.database.timetableVersionDao().removalOwners(table))
            val verified = f.preferences.getEasToken()
            f.preferences.clearEasToken()
            assertNotEquals(owner, f.preferences.teachingOwner.current)
            f.preferences.saveEasToken(verified)
            assertEquals(owner, f.preferences.teachingOwner.current)
            f.preferences.saveEasToken(f.preferences.getEasToken().apply { id = "record-b" })
            assertNotEquals(owner, f.preferences.teachingOwner.current)
            f.labAt("B303")
            f.checkRejected("B202")
            assertEquals("B202", f.events().single().place)
        }
    }

    @Test fun manualReplacementAfterIdentityEnrichmentKeepsOneSourceAndRetiresOnlyOldChanges() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            val owner = f.importLab()
            val table = f.tables().single().id
            f.labAt("B202")
            f.refreshShenzhen()
            val original = f.changes.currentState().pendingUpdates.single()
            assertEquals(owner, original.ownerKey)
            val unrelated = listOf(original.copy(ownerKey = "different-owner"), original.copy(timetableId = "different-table"))
            f.changes.recordPendingUpdates(unrelated + original)
            f.preferences.saveEasToken(f.preferences.getEasToken().apply { id = "record-a" })
            assertEquals(DataState.STATE.SUCCESS, f.import().state)
            assertEquals(table, f.tables().single().id)
            assertEquals(listOf(owner), f.database.timetableVersionDao().removalOwners(table))
            assertEquals(unrelated, f.changes.currentState().pendingUpdates)
            f.changes.recordPendingUpdates(emptyList())
            f.labAt("B303")
            repeat(2) { f.refreshShenzhen() }
            assertEquals("B202", f.events().single().place)
            val pending = f.changes.currentState().pendingUpdates.single()
            assertEquals(owner, pending.ownerKey)
            assertEquals(PendingChangeKind.LESSON_DETAILS, pending.rows.single().kind)
        }
    }

    @Test fun replacingPastTermDoesNotReassignTheCurrentTermAfterEnrichment() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            f.preferences.saveEasToken(f.preferences.getEasToken().apply {
                username = stuId; id = null; shenzhenApiRole = "01"
            })
            val old = f.preferences.teachingOwner.current
            val past = BackgroundTermConsumerHarness.term(year = "2024-2025")
            suspend fun replacePast() {
                val result = f.importer.importTimetableOfTerm(f.session(), past, date(), Timetable().getDefaultTimeStructure())
                assertEquals(DataState.STATE.SUCCESS, result.state)
            }
            f.labAt("B101")
            replacePast()
            val pastId = f.tables().single().id
            f.preferences.saveEasToken(f.preferences.getEasToken().apply { id = "record-a" })
            val current = f.preferences.teachingOwner.current
            assertNotEquals(old, current)
            f.labAt("B202")
            assertEquals(DataState.STATE.SUCCESS, f.import().state)
            val currentId = f.tables().single { it.id != pastId }.id
            f.labAt("B303")
            replacePast()
            assertEquals(current, f.preferences.teachingOwner.current)
            f.labAt("B404")
            f.refreshShenzhen()
            assertEquals(currentId, f.changes.currentState().pendingUpdates.single().timetableId)
            assertEquals(listOf(current), f.database.timetableVersionDao().removalOwners(currentId))
            assertEquals(listOf(old), f.database.timetableVersionDao().removalOwners(pastId))
            assertEquals("B202", f.events().single { it.timetableId == currentId }.place)
            assertEquals("B303", f.events().single { it.timetableId == pastId }.place)
        }
    }

    @Test fun pendingIdentitySurvivesProcessRecreationButNotLogout() = runBlocking {
        for (logout in listOf(false, true)) {
            TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
                val owner = f.importLab()
                val enriched = f.preferences.getEasToken().apply { id = "record-a" }
                f.preferences.saveEasToken(enriched)
                if (logout) f.preferences.clearEasToken()
                val restored = cn.limpu.hita.data.source.preference.TeachingOwner(
                    f.preferences.querySessionState.storage, enriched
                )
                assertNotEquals(owner, restored.current)
                assertFalse(restored.confirmPreviousOwner("different"))
                assertEquals(!logout, restored.confirmPreviousOwner(owner))
                assertEquals(!logout, restored.current == owner)
            }
        }
    }

    @Test fun enrichedShenzhenAccountKeepsAlreadyIgnoredLabMoveIgnored() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            val owner = f.importLab()
            f.labAt("B202")
            f.refreshShenzhen()
            f.applyRows()
            f.preferences.saveEasToken(f.preferences.getEasToken().apply { id = "record-a" })
            f.refreshShenzhen()
            assertEquals(owner, f.preferences.teachingOwner.current)
            assertTrue(f.changes.currentState().pendingUpdates.isEmpty())
            assertEquals("B101", f.events().single().place)
            f.labAt("B303")
            f.refreshShenzhen()
            assertEquals(owner, f.changes.currentState().pendingUpdates.single().ownerKey)
        }
    }

    @Test fun noOwnerInheritanceOnReloginWithoutProofOrMixedHistories() = runBlocking {
        for (mixed in listOf(false, true)) {
            TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
                val owner = f.importLab()
                val table = f.tables().single().id
                val next = f.preferences.getEasToken().apply { id = "record-a" }
                val store = SourceTimetableStore(f.database)
                val original = requireNotNull(store.state(owner, table))
                if (mixed) store.save(FollowedTeachingSectionStore.ownerKey(next), table, original)
                else f.preferences.clearEasToken()
                f.preferences.saveEasToken(next)
                f.labAt("B202")
                f.checkRejected()
                assertNotEquals(owner, f.preferences.teachingOwner.current)
                assertEquals(original, store.state(owner, table))
                assertEquals(if (mixed) 2 else 1, f.database.timetableVersionDao().sourceOwners(table).size)
            }
        }
    }

    @Test fun otherShenzhenStudentCannotSeedAnotherBaselineForTheSameTerm() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            val owner = f.importLab()
            f.preferences.saveEasToken(f.preferences.getEasToken().apply {
                username = "different"; stuId = username; id = "record-b"; sessionGeneration++
            })
            f.labAt("B202")
            f.checkRejected()
            assertEquals(listOf(owner), f.database.timetableVersionDao().sourceOwners(f.tables().single().id))
        }
    }

    private suspend fun TimetableImportFlowHarness.manualCheck(table: String) = manualCheck(TimetableCheck(setOf(table)))

    private suspend fun TimetableImportFlowHarness.manualCheck(check: TimetableCheck) = withTimeout(15_000) {
        val result = CompletableDeferred<TimetableCheckResult>()
        importer.checkCurrentTimetable(check) { result.complete(it) }
        result.await()
    }

    @Test fun legacyLabNeedsConsentThenItsMoveStillNeedsSeparateApproval() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            val old = f.importLab()
            val table = f.tables().single().id
            val login = f.preferences.getEasToken().apply { id = "record-a"; sessionGeneration++ }
            f.preferences.clearEasToken()
            f.preferences.saveEasToken(login)
            f.labAt("B202")
            val request = TimetableCheck(setOf(table))
            assertEquals(TimetableCheckResult.OWNER_MISMATCH, f.manualCheck(request))
            val offer = requireNotNull(request.offer)
            assertNotEquals(old, f.preferences.teachingOwner.current)
            f.checkRejected()
            val retry = TimetableCheck(setOf(table), offer)
            assertEquals(TimetableCheckResult.PENDING, f.manualCheck(retry))
            assertEquals(old, f.preferences.teachingOwner.current)
            assertEquals(listOf(old), f.database.timetableVersionDao().removalOwners(table))
            assertEquals("B101", f.events().single().place)
            val update = f.changes.currentState().forDisplay(old, listOf(table)).pendingUpdates.single()
            assertEquals(PendingChangeKind.LESSON_DETAILS, update.rows.single().kind)
            assertEquals(TimetableCheckResult.PENDING, f.manualCheck(table))
        }
    }

    @Test fun cancellingManualRecoveryCannotBeBypassedByAutomaticRefresh() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            val old = f.importLab()
            val table = f.tables().single().id
            f.preferences.saveEasToken(f.preferences.getEasToken().apply { id = "record-a" })
            val request = TimetableCheck(setOf(table))
            f.labAt("B202")
            assertEquals(TimetableCheckResult.OWNER_MISMATCH, f.manualCheck(request))
            assertNotNull(request.offer)
            f.checkRejected()
            assertNotEquals(old, f.preferences.teachingOwner.current)
        }
    }

    @Test fun mixedOrDeletedHistoryCannotReuseAnEarlierApproval() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            val old = f.importLab()
            val table = f.tables().single().id
            val login = f.preferences.getEasToken().apply { id = "record-a" }
            f.preferences.clearEasToken()
            f.preferences.saveEasToken(login)
            f.labAt("B202")
            val request = TimetableCheck(setOf(table))
            f.manualCheck(request)
            val offer = requireNotNull(request.offer)
            val store = SourceTimetableStore(f.database)
            store.save("other", table, requireNotNull(store.state(old, table)))
            assertEquals(TimetableCheckResult.OWNER_CHANGED, f.manualCheck(TimetableCheck(setOf(table), offer)))
            assertEquals(TimetableCheckResult.OWNER_CONFLICT, f.manualCheck(table))
            f.database.timetableVersionDao().apply {
                deleteVersionsForTables(listOf(table))
                deleteSourcesForTables(listOf(table))
            }
            assertEquals(TimetableCheckResult.OWNER_MISSING, f.manualCheck(table))
            f.checkRejected()
            // 查看过版本历史后即使出现当前账号的 INITIAL，也没有可信的旧源。
            assertTrue(TimetableVersionStore.forApplication(f.application, f.database).list(table).isNotEmpty())
            assertEquals(TimetableCheckResult.OWNER_MISSING, f.manualCheck(table))
            f.checkRejected()
            assertTrue(f.database.timetableVersionDao().sourceOwners(table).isEmpty())
            assertNotEquals(old, f.preferences.teachingOwner.current)
            assertEquals("B101", f.events().single().place)
            assertTrue(f.changes.currentState().pendingUpdates.isEmpty())
        }
    }

    @Test fun explicitCheckAfterReloginShowsMovedLabWithoutTouchingExamsOrReplacingCourses() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            val owner = f.importLab()
            val table = f.tables().single().id
            val login = f.preferences.getEasToken().apply { sessionGeneration++ }
            f.preferences.clearEasToken()
            f.preferences.saveEasToken(login)
            var exams = 0
            f.fetchExams = { exams++; DataState(emptyList()) }
            f.fetchCourses = {
                DataState(listOf(course("【实验】查找").apply {
                    code = "EXP1"; classroom = "B101"; dow = 2; begin = 3; weeks = mutableListOf(1)
                }))
            }
            assertEquals(TimetableCheckResult.NOT_DISPLAYED, f.manualCheck("another"))
            assertTrue(f.changes.currentState().pendingUpdates.isEmpty())
            assertEquals(TimetableCheckResult.PENDING, f.manualCheck(table))
            val pending = f.changes.currentState().forDisplay(owner, listOf(table))
            val row = pending.pendingUpdates.single().rows.single()
            assertEquals(PendingChangeKind.LESSON_MOVED, row.kind)
            assertEquals(TimetableCheckResult.PENDING, f.manualCheck(table))
            assertEquals(pending.promptKeys(), f.changes.currentState().forDisplay(owner, listOf(table)).promptKeys())
            assertEquals(5, f.events().single().fromNumber)
            f.applyRows(PendingChangeKind.LESSON_MOVED)
            assertEquals(3, f.events().single().fromNumber)
            assertEquals(TimetableCheckResult.NO_PENDING, f.manualCheck(table))
            assertEquals(0, exams)
        }
    }

    @Test fun comparingCoursesLeavesExistingPersonalSubjectLinksAlone() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            f.importLab()
            val original = f.events().single()
            f.database.eventItemDao().insertEventSync(EventItem().apply {
                id = "personal"; timetableId = original.timetableId; source = EventItem.SOURCE_MANUAL
                subjectId = original.subjectId; name = "Personal event"
            })
            f.labAt("B202")
            assertEquals(TimetableCheckResult.PENDING, f.manualCheck(f.tables().single().id))
            val personal = f.events().single { it.id == "personal" }
            assertEquals(original.subjectId, personal.subjectId)
            assertEquals("B101", f.events().single { it.isTeachingCourse() }.place)
        }
    }

    @Test fun explicitCheckRejectsUnprovenOwnerAndReportsTermDenial() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            val owner = f.importLab()
            val table = f.tables().single().id
            val login = f.preferences.getEasToken().apply { id = "record-a" }
            f.preferences.clearEasToken()
            f.preferences.saveEasToken(login)
            f.labAt("B202")
            assertEquals(TimetableCheckResult.OWNER_MISMATCH, f.manualCheck(table))
            f.fetchTerms = { DataState(DataState.STATE.FETCH_FAILED, "学期列表不可用（403）") }
            assertEquals(TimetableCheckResult.DENIED, f.manualCheck(table))
            assertEquals("B101", f.events().single().place)
            assertEquals(listOf(owner), f.database.timetableVersionDao().sourceOwners(table))
            assertTrue(f.changes.currentState().pendingUpdates.isEmpty())
        }
    }

    @Test fun shenzhenDetailChangesWaitForConsentAndSurviveRepeatedRefresh() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            assertEquals(DataState.STATE.SUCCESS, f.import().state)
            f.fetchCourses = { DataState(listOf(course().apply { classroom = "B202"; teacher = "Smith" })) }
            f.refreshShenzhen()
            val pending = f.changes.currentState().pendingUpdates.flatMap { it.rows }
            assertEquals(2, pending.size)
            assertTrue(pending.all { it.kind == PendingChangeKind.LESSON_DETAILS })
            f.refreshShenzhen()
            assertEquals(pending, f.changes.currentState().pendingUpdates.flatMap { it.rows })
            assertEquals(2, f.events().count { it.place == "A101" && it.teacher == "Teacher" })
            f.applyRows(PendingChangeKind.LESSON_DETAILS)
            assertEquals(2, f.events().count { it.place == "B202" && it.teacher == "Smith" })
            f.refreshShenzhen()
            assertEquals(0, f.changes.currentState().pendingCount)
            assertEquals(2, f.events().size)
        }
    }

    @Test fun shenzhenMissingCourseRecoversOrWaitsForThreeObservationsOverTwoDays() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            val full = { listOf(course(), course("Networks").apply { code = "CS205"; dow = 2 }) }
            f.fetchCourses = { DataState(full()) }
            assertEquals(DataState.STATE.SUCCESS, f.import().state)
            val table = f.tables().single().id
            val owner = FollowedTeachingSectionStore.ownerKey(f.token)
            val store = SourceTimetableStore(f.database)
            f.fetchCourses = { DataState(listOf(course())) }
            f.refreshShenzhen()
            assertEquals(4, f.events().size)
            assertEquals(0, f.changes.currentState().pendingCount)
            assertEquals(2, requireNotNull(store.state(owner, table)).missing.size)
            f.fetchCourses = { DataState(full()) }
            f.refreshShenzhen()
            assertTrue(requireNotNull(store.state(owner, table)).missing.isEmpty())
            assertEquals(0, f.changes.currentState().pendingCount)
            f.fetchCourses = { DataState(listOf(course())) }
            f.refreshShenzhen()
            val observed = requireNotNull(store.state(owner, table))
            // 只回拨内存库中的首次观测时间，不调整设备时间。
            store.save(owner, table, observed.copy(missing = observed.missing.map {
                it.copy(firstSeen = it.firstSeen - TimetableRefreshMergePolicy.DECISION_WINDOW_MILLIS)
            }))
            f.refreshShenzhen()
            assertEquals(0, f.changes.currentState().pendingCount)
            f.refreshShenzhen()
            val rows = f.changes.currentState().pendingUpdates.flatMap { it.rows }
            assertEquals(2, rows.size)
            assertTrue(rows.all { it.kind == PendingChangeKind.LESSON_REMOVED })
            assertEquals(4, f.events().size)
            f.applyRows(PendingChangeKind.LESSON_REMOVED)
            assertEquals(2, f.events().size)
            f.refreshShenzhen()
            assertEquals(0, f.changes.currentState().pendingCount)
        }
    }

    @Test fun shenzhenMoveAndAdditionCanBeDecidedSeparately() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            assertEquals(DataState.STATE.SUCCESS, f.import().state)
            f.fetchCourses = { DataState(listOf(course().apply { begin = 3 },
                course("Networks").apply { code = "CS205"; dow = 2 })) }
            f.refreshShenzhen()
            val kinds = f.changes.currentState().pendingUpdates.flatMap { it.rows }.map { it.kind }.toSet()
            assertEquals(setOf(PendingChangeKind.LESSON_MOVED, PendingChangeKind.LESSON_ADDED), kinds)
            assertEquals(2, f.events().count { it.fromNumber == 1 })
            f.applyRows(PendingChangeKind.LESSON_MOVED)
            f.refreshShenzhen()
            assertEquals(0, f.changes.currentState().pendingCount)
            assertEquals(2, f.events().size)
            assertTrue(f.events().all { it.fromNumber == 3 })
        }
    }

    @Test fun shenzhenUnrelatedBatchCannotOverwriteExistingCourses() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            assertEquals(DataState.STATE.SUCCESS, f.import().state)
            f.fetchCourses = { DataState(listOf(course("Networks").apply { code = "CS205"; dow = 2 })) }
            f.refreshShenzhen()
            assertNotNull(f.changes.currentState().heldBatch)
            assertEquals(2, f.events().count { it.name == "Algorithms" })
            f.fetchCourses = { DataState(listOf(course())) }
            f.refreshShenzhen()
            assertNull(f.changes.currentState().heldBatch)
            assertEquals(0, f.changes.currentState().pendingCount)
        }
    }

    @Test fun shenzhenFailedRefreshCannotOverwriteExistingWeeksWithPartialRows() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { fixture ->
            assertEquals(DataState.STATE.SUCCESS, fixture.import().state)
            val before = fixture.events().map { it.id to it.from.time }.sortedBy { it.second }
            assertEquals(2, before.size)
            fixture.fetchCourses = {
                DataState(listOf(course().apply { weeks = mutableListOf(1) }), DataState.STATE.FETCH_FAILED)
            }
            for (mode in listOf(TimetableImportMode.MERGE, TimetableImportMode.REPLACE)) {
                assertEquals(DataState.STATE.FETCH_FAILED, fixture.import(mode).state)
                assertEquals(before, fixture.events().map { it.id to it.from.time }.sortedBy { it.second })
            }
        }
    }

    @Test fun sqliteFailureRollsBackReplacementAndRetainsOriginalLessons() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            assertEquals(DataState.STATE.SUCCESS, fixture.import().state)
            val before = fixture.events().map { it.id to it.name }
            fixture.database.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_import BEFORE INSERT ON events BEGIN SELECT RAISE(ABORT, 'import injected failure'); END")
            fixture.fetchCourses = { DataState(listOf(course("Changed"))) }
            val result = fixture.import()
            assertEquals(DataState.STATE.FETCH_FAILED, result.state)
            assertTrue(result.message.orEmpty().contains("import injected failure"))
            assertEquals(before, fixture.events().map { it.id to it.name })
        }
    }

    @Test fun cancelledRemoteDoesNotWriteOrFetchMoreMetadata() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { fixture ->
            val started = CompletableDeferred<Unit>()
            fixture.fetchCourses = { started.complete(Unit); CompletableDeferred<DataState<List<cn.limpu.hita.data.model.eas.CourseItem>>>().await() }
            val task = launch { fixture.import() }
            started.await(); task.cancelAndJoin()
            assertTrue(fixture.tables().isEmpty())
            assertEquals(listOf("timetable"), fixture.calls.toList())
        }
    }

    @Test fun remoteDeadlineIsAFailureWithoutWriting() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            fixture.fetchCourses = { delay(10_000); DataState(listOf(course())) }
            assertEquals(DataState.STATE.FETCH_FAILED, fixture.import(timeout = 30).state)
            assertTrue(fixture.tables().isEmpty())
        }
    }

    @Test fun sessionChangeCancelsRequestBeforeLocalCommit() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            val started = CompletableDeferred<Unit>()
            fixture.fetchCourses = { started.complete(Unit); delay(10_000); DataState(listOf(course())) }
            val task = launch { fixture.import() }
            started.await(); fixture.switchAccount(); withTimeout(5_000) { task.join() }
            assertTrue(task.isCancelled)
            assertTrue(fixture.tables().isEmpty())
        }
    }

    @Test fun simultaneousFirstImportsShareOneTimetableIdentity() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            val both = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val count = java.util.concurrent.atomic.AtomicInteger()
            fixture.fetchCourses = { if (count.incrementAndGet() == 2) both.complete(Unit); release.await(); DataState(listOf(course())) }
            val first = async(Dispatchers.Default) { fixture.import() }
            val second = async(Dispatchers.Default) { fixture.import() }
            both.await(); release.complete(Unit)
            assertEquals(DataState.STATE.SUCCESS, first.await().state)
            assertEquals(DataState.STATE.SUCCESS, second.await().state)
            assertEquals(1, fixture.tables().size)
            assertEquals(2, fixture.events().size)
        }
    }

    @Test fun cancellationWhileWaitingForSQLitePreventsAllWrites() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            // Open Room before holding its real write connection from another thread.
            fixture.tables()
            val held = CountDownLatch(1); val release = CountDownLatch(1)
            val executor = Executors.newSingleThreadExecutor()
            val holder = executor.submit { fixture.database.runInTransaction { held.countDown(); assertTrue(release.await(10, TimeUnit.SECONDS)) } }
            var task: kotlinx.coroutines.Job? = null
            try {
                assertTrue(held.await(5, TimeUnit.SECONDS))
                task = launch(Dispatchers.Default) { fixture.import() }
                withTimeout(5_000) {
                    while (fixture.importThread?.stackTrace?.none {
                        it.className.contains("SQLiteConnectionPool") || (it.className.contains("RoomDatabase") && it.methodName.contains("beginTransaction"))
                    } != false) delay(5)
                }
                task.cancel(); release.countDown(); holder.get(5, TimeUnit.SECONDS); task.join()
                assertTrue(task.isCancelled)
                assertTrue(fixture.tables().isEmpty())
                assertTrue(fixture.events().isEmpty())
            } finally { release.countDown(); task?.cancelAndJoin(); holder.get(5, TimeUnit.SECONDS); executor.shutdownNow() }
        }
    }

    @Test fun cancellationAfterCommitBoundaryCompletesWholeTransactionWithoutFailureDelivery() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            val atInsert = CountDownLatch(1); val release = CountDownLatch(1); val once = AtomicBoolean()
            fixture.onSql = { sql ->
                if (sql.contains("INSERT", true) && sql.contains("`events`", true) && once.compareAndSet(false, true)) {
                    atInsert.countDown(); assertTrue(release.await(10, TimeUnit.SECONDS))
                }
            }
            var delivered: DataState<Boolean>? = null
            val task = launch(Dispatchers.Default) { delivered = fixture.import() }
            try {
                assertTrue("Actual event insert must be reached inside Room", atInsert.await(5, TimeUnit.SECONDS))
                task.cancel(); release.countDown(); task.join()
                assertNull("Cancelled UI must not receive a false failure or success", delivered)
                assertEquals(1, fixture.tables().size)
                assertEquals(2, fixture.events().size)
            } finally { release.countDown(); task.cancelAndJoin() }
        }
    }

    @Test fun automaticImportUsesSavedCalibrationScheduleAndDeduplicatesExams() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            val calibrated = date().apply { add(Calendar.DAY_OF_MONTH, 7) }
            cn.limpu.hita.data.source.preference.BenbuStartDatePreferenceSource(fixture.application)
                .saveCalibration(term().getCode(), calibrated.timeInMillis)
            val schedule = Timetable().getDefaultTimeStructure().map { it.clone() }.toMutableList()
            schedule[0].from.hour = 9
            fixture.timetablePreferences.saveSchedules(schedule)
            fixture.fetchExams = { DataState(listOf(ExamItem().apply {
                courseName = "Algorithms"; examDate = "2026-03-30"; examTime = "09:00-11:00"; examLocation = "A101"
            })) }
            repeat(2) {
                val result = CompletableDeferred<AutoImportResult>()
                fixture.importer.startAutoImportCurrentTimetable(true) { result.complete(it) }!!.join()
                assertEquals(AutoImportResult.SUCCESS, result.await())
            }
            assertEquals(1, fixture.tables().size)
            assertEquals(1, fixture.events().count { it.type == EventItem.TYPE.EXAM })
            val table = fixture.tables().single()
            val monday = calibrated.clone() as Calendar
            monday.set(Calendar.HOUR_OF_DAY, 0); monday.set(Calendar.MINUTE, 0); monday.set(Calendar.SECOND, 0); monday.set(Calendar.MILLISECOND, 0)
            assertEquals(monday.timeInMillis, table.startTime.time)
            assertEquals(9, table.scheduleStructure.first().from.hour)
            assertNull(fixture.inProgress.get())
        }
    }

    @Test fun automaticConcurrentRequestIsDeduplicatedAndCancellationReleasesGuard() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            val started = CompletableDeferred<Unit>()
            fixture.fetchTerms = { started.complete(Unit); delay(10_000); DataState(listOf(term())) }
            val completed = CompletableDeferred<AutoImportResult>()
            val running = fixture.importer.startAutoImportCurrentTimetable(true) { completed.complete(it) }!!
            started.await()
            var second: AutoImportResult? = null
            assertNull(fixture.importer.startAutoImportCurrentTimetable(true) { second = it })
            assertEquals(AutoImportResult.SKIPPED_IN_PROGRESS, second)
            running.cancelAndJoin()
            assertEquals(AutoImportResult.FAILED, completed.await())
            assertNull(fixture.inProgress.get())
            assertTrue(fixture.tables().isEmpty())
        }
    }

    @Test fun manualImportCancelsBackgroundAndKeepsPriorityUntilItFinishes() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            val started = CompletableDeferred<Unit>()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            fixture.fetchTerms = { started.complete(Unit); kotlinx.coroutines.awaitCancellation() }
            val automatic = fixture.importer.startAutoImportCurrentTimetable(true)!!
            withTimeout(10_000) { started.await() }
            fixture.fetchCourses = {
                entered.complete(Unit)
                release.await()
                DataState(listOf(course()))
            }
            val manual = async { fixture.import() }
            try {
                withTimeout(10_000) { entered.await() }
                assertTrue(automatic.isCancelled)
                assertNull(fixture.importer.startAutoImportCurrentTimetable(true))
            } finally {
                release.complete(Unit)
            }
            assertEquals(DataState.STATE.SUCCESS, withTimeout(10_000) { manual.await() }.state)
            automatic.join()
            assertEquals(1, fixture.calls.count { it == "timetable" })
        }
    }

    @Test fun shenzhenReloginReplacesStalledImportWithoutReleasingItsSuccessor() = runBlocking {
        for (webOnly in listOf(true, false)) TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { fixture ->
            val initial = fixture.preferences.getEasToken().apply {
                webCookies["SESSION"] = "web"
                if (webOnly) accessToken = null
            }
            fixture.preferences.saveEasToken(initial)
            val started = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            fixture.fetchTerms = {
                started.complete(Unit)
                check(release.await(15, TimeUnit.SECONDS))
                DataState(listOf(term()))
            }
            val old = fixture.importer.startAutoImportCurrentTimetable(true)!!
            val freshStarted = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val completed = CompletableDeferred<AutoImportResult>()
            try {
                withTimeout(10_000) { started.await() }
                fixture.importer.cancelAutomaticImport()
                fixture.preferences.saveEasToken(fixture.preferences.getEasToken().apply { accessToken = "renewed" })
                fixture.fetchTerms = {
                    freshStarted.complete(Unit)
                    finish.await()
                    DataState(listOf(term()))
                }
                val fresh = fixture.importer.startAutoImportCurrentTimetable(true) {
                    completed.complete(it)
                }!!
                withTimeout(10_000) { freshStarted.await() }
                release.countDown()
                withTimeout(10_000) { old.join() }
                assertTrue(old.isCancelled)
                assertNull(fixture.importer.startAutoImportCurrentTimetable(true))
                assertSame(fresh, fixture.inProgress.get()?.job)
                finish.complete(Unit)
                withTimeout(10_000) { fresh.join() }
                assertEquals(AutoImportResult.SUCCESS, completed.await())
                assertEquals(1, fixture.calls.count { it == "timetable" })
                assertTrue(fixture.events().isNotEmpty())
                assertNull(fixture.inProgress.get())
            } finally {
                release.countDown()
                finish.complete(Unit)
            }
        }
    }

    @Test fun snapshotsRestoreCapturedOwnerAndPreserveLocalDisplayMetadata() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            fixture.import()
            // Seed an upgrade-era backup explicitly; new imports no longer create the legacy files.
            fixture.snapshots.capture(FollowedTeachingSectionStore.ownerKey(fixture.token), term(),
                fixture.tables().single(), TimetableSnapshotKind.IMPORTED)
            val listed = fixture.importer.getTimetableSnapshots(fixture.session(), term())
            val snapshot = listed.data!!.single()
            fixture.fetchCourses = { DataState(listOf(course("Changed"))) }; fixture.import()
            val table = fixture.tables().single().apply { name = "Local title" }
            fixture.database.timetableDao().saveTimetableSync(table)
            val result = fixture.importer.restoreTimetableSnapshot(fixture.session(), snapshot.id)
            assertEquals(DataState.STATE.SUCCESS, result.state)
            assertTrue(fixture.events().all { it.name == "Algorithms" })
            assertEquals("Local title", fixture.tables().single().name)
            fixture.switchAccount()
            assertTrue(fixture.importer.getTimetableSnapshots(fixture.session(), term()).data!!.isEmpty())
            assertEquals(DataState.STATE.FETCH_FAILED, fixture.importer.restoreTimetableSnapshot(fixture.session(), snapshot.id).state)
        }
    }
    @Test fun examNetworkExceptionDoesNotReportCommittedTimetableAsFailed() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            fixture.fetchExams = { throw java.io.IOException("Synthetic exam outage") }
            val completed = CompletableDeferred<AutoImportResult>()
            fixture.importer.startAutoImportCurrentTimetable(true) { completed.complete(it) }!!.join()
            assertEquals(AutoImportResult.SUCCESS, completed.await())
            assertEquals(1, fixture.tables().size)
            assertEquals(2, fixture.events().size)
            assertNull(fixture.inProgress.get())
        }
    }

    @Test fun shenzhenOptionalExamExpiryDoesNotBlockRetryOrMaskRealCourseExpiry() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { f ->
            f.importLab()
            f.fetchExams = { DataState(DataState.STATE.TOKEN_INVALID) }
            f.fetchCourses = { DataState(DataState.STATE.FETCH_FAILED) }
            f.checkRejected()
            f.fetchCourses = { DataState(DataState.STATE.TOKEN_INVALID) }
            val result = CompletableDeferred<AutoImportResult>()
            withTimeout(15_000) {
                checkNotNull(f.importer.startAutoImportCurrentTimetable(true) { result.complete(it) }).join()
                assertEquals(AutoImportResult.NOT_LOGGED_IN, result.await())
            }
            assertEquals("B101", f.events().single().place)
        }
    }

    @Test fun shenzhenOptionalExamExpiryDoesNotInvalidateTheImportedTimetable() = runBlocking {
        TimetableImportFlowHarness(EASToken.Campus.SHENZHEN).use { fixture ->
            fixture.fetchExams = { DataState(DataState.STATE.NOT_LOGGED_IN) }
            val completed = CompletableDeferred<AutoImportResult>()
            fixture.importer.startAutoImportCurrentTimetable(true) { completed.complete(it) }!!.join()
            assertEquals(AutoImportResult.SUCCESS, completed.await())
            assertEquals(2, fixture.events().size)
            assertNull(fixture.inProgress.get())
        }
    }

    @Test fun invalidTokenAtEveryAutoImportStageRequestsLogin() = runBlocking {
        for (stage in listOf("terms", "date", "schedule", "timetable", "exams")) {
            TimetableImportFlowHarness().use { fixture ->
                when (stage) {
                    "terms" -> fixture.fetchTerms = { DataState(DataState.STATE.TOKEN_INVALID) }
                    "date" -> fixture.fetchDate = { DataState(DataState.STATE.TOKEN_INVALID) }
                    "schedule" -> fixture.fetchSchedule = { DataState(DataState.STATE.TOKEN_INVALID) }
                    "timetable" -> fixture.fetchCourses = { DataState(DataState.STATE.TOKEN_INVALID) }
                    "exams" -> fixture.fetchExams = { DataState(DataState.STATE.TOKEN_INVALID) }
                }
                val completed = CompletableDeferred<AutoImportResult>()
                fixture.importer.startAutoImportCurrentTimetable(true) { completed.complete(it) }!!.join()
                assertEquals(stage, AutoImportResult.NOT_LOGGED_IN, completed.await())
                assertEquals(stage, if (stage == "exams") 1 else 0, fixture.tables().size)
                assertNull(fixture.inProgress.get())
            }
        }
    }

    @Test fun failedExamResponseCannotImportItsStalePayload() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            fixture.fetchExams = {
                DataState(listOf(ExamItem().apply {
                    courseName = "Stale exam"
                    examDate = "2026-03-30"
                    examTime = "09:00-11:00"
                }), DataState.STATE.FETCH_FAILED)
            }
            val completed = CompletableDeferred<AutoImportResult>()
            fixture.importer.startAutoImportCurrentTimetable(true) { completed.complete(it) }!!.join()
            assertEquals(AutoImportResult.SUCCESS, completed.await())
            assertTrue(fixture.events().none { it.name == "Stale exam" })
        }
    }

    @Test fun failedMetadataWithRetainedDataCannotChooseAnImportTermOrDate() = runBlocking {
        for (stage in listOf("terms", "date")) {
            TimetableImportFlowHarness().use { fixture ->
                if (stage == "terms") fixture.fetchTerms = { DataState(listOf(term()), DataState.STATE.FETCH_FAILED) }
                else fixture.fetchDate = { DataState(date(), DataState.STATE.FETCH_FAILED) }
                val completed = CompletableDeferred<AutoImportResult>()
                fixture.importer.startAutoImportCurrentTimetable(true) { completed.complete(it) }!!.join()
                assertEquals(stage, AutoImportResult.FAILED, completed.await())
                assertTrue(stage, fixture.tables().isEmpty())
                assertFalse(stage, fixture.calls.contains("timetable"))
            }
        }
    }

    @Test fun failedSchedulePayloadUsesLocalFallbackInsteadOfStaleClockTimes() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            val expected = fixture.timetablePreferences.getSchedule(true).first().from.hour
            val stale = Timetable().getDefaultTimeStructure().toMutableList()
            stale[0].from.hour = 23
            fixture.fetchSchedule = { DataState(stale, DataState.STATE.FETCH_FAILED) }
            val completed = CompletableDeferred<AutoImportResult>()
            fixture.importer.startAutoImportCurrentTimetable(true) { completed.complete(it) }!!.join()
            assertEquals(AutoImportResult.SUCCESS, completed.await())
            assertEquals(expected, fixture.tables().single().scheduleStructure.first().from.hour)
        }
    }


}
