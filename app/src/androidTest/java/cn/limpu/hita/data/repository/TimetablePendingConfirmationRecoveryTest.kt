package cn.limpu.hita.data.repository

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.sql.Timestamp

/** 采纳待确认变更：写库失败时待确认项与“记住忽略”必须保留，多课表同事务提交。 */
@RunWith(AndroidJUnit4::class)
class TimetablePendingConfirmationRecoveryTest {
    private class IsolatedApplication(context: Context, private val directory: File) : Application() {
        init { attachBaseContext(context) }
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = directory
    }

    private val term = TermItem("2026-2027", "2026-2027", "1", "秋季")
    private val start = 1788105600000L
    private lateinit var app: BackgroundTermConsumerHarness.IsolatedApplication
    private val directory: File get() = app.filesDir
    private lateinit var db: AppDatabase
    private lateinit var changes: TimetableChangeStore
    private lateinit var applier: TimetableSourceApplier
    private lateinit var preferences: EasPreferenceSource
    private var onScheduleChanged: () -> Unit = {}

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        app = BackgroundTermConsumerHarness.IsolatedApplication(context)
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
        changes = TimetableChangeStore(app)
        preferences = EasPreferenceSource(app).also { it.saveEasToken(BackgroundTermConsumerHarness.account()) }
        applier = TimetableSourceApplier(app, preferences, changes, TimetableMutationLock(), db) { onScheduleChanged() }
    }

    @After fun tearDown() {
        db.close()
        app.close()
    }

    private fun table(id: String): Timetable {
        val table = Timetable().apply {
            this.id = id; name = id; code = "BENBU:2026-2027-1"
            startTime = Timestamp(start)
            endTime = Timestamp(start + 120 * 86400000L)
        }
        db.timetableDao().saveTimetableSync(table)
        db.subjectDao().saveSubjectSync(TermSubject().apply {
            this.id = "subject-$id"; timetableId = id; name = "操作系统"; code = "CS101"
        })
        db.eventItemDao().insertEventSync(EventItem().apply {
            this.id = "source-$id"; timetableId = id; subjectId = "subject-$id"
            name = "操作系统"; source = EventItem.SOURCE_EAS_IMPORT; type = EventItem.TYPE.CLASS
            place = "A101"; teacher = "教师"
            from = Timestamp(start + 8 * 3600000L)
            to = Timestamp(from.time + 3600000L); fromNumber = 1; lastNumber = 1
        })
        return table
    }

    /** 每张课表的唯一课程改地点为 [place]，返回已带学期与课表归属的待确认项。 */
    private fun placeChange(table: Timetable, place: String): List<PendingCourseUpdate> {
        val local = MergeCourse("subject-${table.id}", "操作系统", "CS101",
            db.eventItemDao().getImportedClassEventsOfTimetableSync(table.id).map { it.toMergeLesson(start) })
        val incoming = local.copy(lessons = local.lessons.map { it.copy(place = place) })
        return TimetableRefreshMergePolicy.plan(listOf(local), listOf(incoming), emptyMap(), 1L)
            .pendingUpdates.map { it.withTerm(term.id, table.id) }
    }

    private fun failInsertsInto(timetableId: String? = null) {
        val condition = timetableId?.let { " WHEN NEW.timetableId = '$it'" }.orEmpty()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_event_insert BEFORE INSERT ON events$condition " +
                "BEGIN SELECT RAISE(ABORT, 'injected failure'); END"
        )
    }

    private fun places(timetableId: String): List<String> =
        db.eventItemDao().getImportedClassEventsOfTimetableSync(timetableId).map { it.place.orEmpty() }

    private fun fingerprints(updates: List<PendingCourseUpdate>) =
        updates.flatMap { it.rows }.map { it.fingerprint }.toSet()

    private fun move(table: Timetable): List<PendingCourseUpdate> {
        val old = db.eventItemDao().getImportedClassEventsOfTimetableSync(table.id).single().toMergeLesson(start)
        val local = MergeCourse("subject-${table.id}", old.name, "CS101", listOf(old))
        val next = local.copy(lessons = listOf(old.copy(
            fromMillis = old.fromMillis + 3_600_000L, toMillis = old.toMillis + 3_600_000L, fromNumber = 2,
        )))
        val owner = preferences.teachingOwner.current
        val baseline = SourceTimetableState(accepted = listOf(local), observed = listOf(local))
        val result = SourceTimetableDiff.evaluate(baseline, listOf(next), 1L, owner, table.id, term.id)
        assertEquals(PendingChangeKind.LESSON_MOVED, result.updates.single().rows.single().kind)
        SourceTimetableStore(db).save(owner, table.id, result.state)
        return result.updates
    }

    @Test fun acceptedMovesWakeRemindersOnceAfterCommitEvenIfSchedulingFails() {
        val updates = move(table("first")) + move(table("second"))
        changes.recordPendingUpdates(updates)
        var calls = 0
        onScheduleChanged = {
            assertFalse(db.inTransaction())
            assertTrue(changes.currentState().pendingUpdates.isEmpty())
            calls++
            error("simulated scheduler failure")
        }
        val ids = fingerprints(updates)
        applier.applyPendingConfirmations(ids, emptyList())
        applier.applyPendingConfirmations(ids, emptyList())
        assertEquals(1, calls)
        for (id in listOf("first", "second")) {
            val stored = db.eventItemDao().getImportedClassEventsOfTimetableSync(id).single()
            assertEquals("source-$id", stored.id)
            assertEquals(start + 9 * 3_600_000L, stored.from.time)
        }
    }

    @Test fun failedMoveDoesNotWakeReminders() {
        val updates = move(table("table"))
        changes.recordPendingUpdates(updates)
        var calls = 0
        onScheduleChanged = { calls++ }
        failInsertsInto()
        assertNotNull(runCatching { applier.applyPendingConfirmations(fingerprints(updates), emptyList()) }.exceptionOrNull())
        assertEquals(0, calls)
        assertEquals(updates, changes.currentState().pendingUpdates)
    }

    @Test fun deferredAndKeptMovesDoNotWakeReminders() {
        val updates = move(table("table"))
        changes.recordPendingUpdates(updates)
        var calls = 0
        onScheduleChanged = { calls++ }
        applier.applyPendingConfirmations(emptySet(), emptySet())
        assertEquals(updates, changes.currentState().pendingUpdates)
        applier.applyPendingConfirmations(emptySet(), fingerprints(updates))
        assertTrue(changes.currentState().pendingUpdates.isEmpty())
        assertEquals(0, calls)
    }

    private fun heldBatch(lessons: (MergeLesson) -> List<MergeLesson>): TimetableHeldBatch {
        val table = table("table")
        val old = db.eventItemDao().getImportedClassEventsOfTimetableSync(table.id).single().toMergeLesson(start)
        val local = MergeCourse("subject-table", old.name, "CS101", listOf(old))
        val owner = preferences.teachingOwner.current
        SourceTimetableStore(db).save(owner, table.id,
            SourceTimetableState(accepted = listOf(local), observed = listOf(local)))
        val batch = TimetableHeldBatch(1L, term.id, table.id, "title", table.code.orEmpty(), start,
            table.scheduleStructure, 1, 1, 0, listOf(local.copy(lessons = lessons(old))), ownerKey = owner)
        changes.recordHeldBatch(batch)
        return requireNotNull(changes.currentState().forDisplay(owner, listOf(table.id)).heldBatch)
    }

    @Test fun adoptingEarlierBatchWakesOnceAfterCommitEvenIfSchedulingFails() {
        val batch = heldBatch { old ->
            listOf(old.copy(fromMillis = old.fromMillis - 3_600_000L, toMillis = old.toMillis - 3_600_000L))
        }
        var calls = 0
        onScheduleChanged = {
            assertFalse(db.inTransaction())
            assertNull(changes.currentState().heldBatch)
            calls++
            error("simulated scheduler failure")
        }
        applier.adoptHeldBatch(batch)
        assertEquals(start + 7 * 3_600_000L,
            db.eventItemDao().getImportedClassEventsOfTimetableSync("table").single().from.time)
        assertEquals(1, calls)
        assertThrows(IllegalStateException::class.java) { applier.adoptHeldBatch(batch) }
        assertEquals(1, calls)
    }

    @Test fun changingOnlyRoomsOrKeepingBatchDoesNotWakeReminders() {
        val batch = heldBatch { listOf(it.copy(place = "B202")) }
        var calls = 0
        onScheduleChanged = { calls++ }
        applier.dismissHeldBatch(batch)
        assertEquals(listOf("A101"), places("table"))
        changes.recordHeldBatch(batch)
        applier.adoptHeldBatch(batch)
        assertEquals(listOf("B202"), places("table"))
        assertEquals(0, calls)
    }

    @Test fun changingPeriodAndAddingASimultaneousLessonEachWakeOnce() {
        val batch = heldBatch { listOf(it.copy(fromNumber = 2)) }
        var calls = 0
        onScheduleChanged = { calls++ }
        applier.adoptHeldBatch(batch)
        assertEquals(1, calls)
        val course = batch.courses.single()
        val next = batch.copy(courses = listOf(course.copy(
            lessons = course.lessons + course.lessons.single().copy(place = "B202"))))
        changes.recordHeldBatch(next)
        applier.adoptHeldBatch(next)
        assertEquals(listOf("A101", "B202"), places("table").sorted())
        assertEquals(2, calls)
    }

    @Test fun failedBatchKeepsTheDecisionAndDoesNotWakeReminders() {
        val batch = heldBatch { listOf(it.copy(fromNumber = 3, place = "B202")) }
        var calls = 0
        onScheduleChanged = { calls++ }
        failInsertsInto()
        assertTrue(runCatching { applier.adoptHeldBatch(batch) }.isFailure)
        assertEquals(listOf("A101"), places("table"))
        assertNotNull(changes.currentState().heldBatch)
        assertEquals(0, calls)
    }

    @Test fun confirmedCourseCancellationWakesRemindersOnce() {
        table("table")
        val decision = TimetableDecisionItem(term.id, "table", "CS101", "subject-table", "操作系统",
            CourseVetoReason.MISSING_FROM_SOURCE, 1, 1L, 3, null)
        changes.recordApplied(null, listOf(decision))
        var calls = 0
        onScheduleChanged = {
            assertFalse(db.inTransaction())
            assertTrue(changes.currentState().decisions.isEmpty())
            calls++
        }
        applier.adoptCourse(term.id, decision.courseKey)
        assertTrue(places("table").isEmpty())
        assertEquals(1, calls)
    }

    @Test fun failureKeepsPendingUpdatesAndIgnoredChoices() {
        val updates = placeChange(table("table"), "B202")
        changes.recordPendingUpdates(updates)
        val revision = changes.currentState().pendingRevision
        failInsertsInto()

        val error = runCatching {
            applier.applyPendingConfirmations(fingerprints(updates), listOf("ignored-fingerprint"))
        }.exceptionOrNull()

        assertNotNull("注入的写入失败应抛给调用方", error)
        assertEquals(updates, changes.currentState().pendingUpdates)
        assertEquals(revision, changes.currentState().pendingRevision)
        assertTrue("失败时不应记住忽略", changes.ignoredFingerprints().isEmpty())
        assertEquals(listOf("A101"), places("table"))
    }

    @Test fun failureInLaterTimetableRollsBackEarlierTimetable() {
        val updates = placeChange(table("table-a"), "B202") + placeChange(table("table-b"), "C303")
        changes.recordPendingUpdates(updates)
        failInsertsInto("table-b")

        assertNotNull(runCatching { applier.applyPendingConfirmations(fingerprints(updates), emptyList()) }.exceptionOrNull())

        assertEquals("同一次确认的所有课表应一起回滚", listOf("A101"), places("table-a"))
        assertEquals(listOf("A101"), places("table-b"))
        assertEquals(updates, changes.currentState().pendingUpdates)
    }

    @Test fun successAppliesRowsThenClearsPendingAndRemembersIgnored() {
        val updates = placeChange(table("table-a"), "B202") + placeChange(table("table-b"), "C303")
        changes.recordPendingUpdates(updates)

        applier.applyPendingConfirmations(fingerprints(updates), listOf("ignored-fingerprint"))

        assertEquals(listOf("B202"), places("table-a"))
        assertEquals(listOf("C303"), places("table-b"))
        assertTrue(changes.currentState().pendingUpdates.isEmpty())
        assertEquals(setOf("ignored-fingerprint"), changes.ignoredFingerprints())
    }

    @Test fun reapplyingSameUpdatesAfterInterruptedClearIsIdempotent() {
        val table = table("table")
        val updates = placeChange(table, "B202")
        changes.recordPendingUpdates(updates)
        applier.applyPendingConfirmations(fingerprints(updates), emptyList())
        val first = db.eventItemDao().getImportedClassEventsOfTimetableSync(table.id)
            .map { listOf(it.subjectId, it.place, it.from.time, it.to.time) }

        // 模拟提交后、清除待确认前进程被杀：同一批变更再次被确认
        changes.recordPendingUpdates(updates)
        applier.applyPendingConfirmations(fingerprints(updates), emptyList())

        val second = db.eventItemDao().getImportedClassEventsOfTimetableSync(table.id)
            .map { listOf(it.subjectId, it.place, it.from.time, it.to.time) }
        assertEquals(first, second)
        assertEquals(1, db.subjectDao().getSubjectsSync(table.id).size)
    }

    @Test fun clearingWithStaleRevisionKeepsNewerPendingUpdates() {
        val older = placeChange(table("table"), "B202")
        changes.recordPendingUpdates(older)
        val staleRevision = changes.currentState().pendingRevision
        val newer = placeChange(table("table-b"), "C303")
        changes.recordPendingUpdates(newer)

        changes.clearPendingUpdates(staleRevision)

        assertEquals(newer, changes.currentState().pendingUpdates)
    }

    @Test fun shownPromptsSurviveReorderingAndReloadButNotResolutionOrAccountSwitch() {
        val table = table("table")
        val first = placeChange(table, "B202").single().copy(ownerKey = "a")
        val second = placeChange(table, "C303").single().copy(ownerKey = "a")
        changes.recordPendingUpdates(listOf(first))
        val seen = changes.currentState().promptKeys()
        assertEquals(1, seen.size)
        changes.markPromptShown(seen)
        changes.recordPendingUpdates(listOf(second, first))
        val both = changes.currentState()
        assertEquals(1, (both.promptKeys() - both.shownPromptKeys).size)
        changes.markPromptShown(both.promptKeys())
        changes.recordPendingUpdates(listOf(first, second))
        changes.consumePendingRows(changes.currentState().pendingRevision, fingerprints(listOf(second)))
        assertEquals(seen, changes.currentState().shownPromptKeys)

        // 用另一目录重新加载 JSON，绕开进程内共享对象。
        val reload = File(directory, "reload")
        File(directory, "timetable_change").copyRecursively(File(reload, "timetable_change"))
        val restored = TimetableChangeStore(IsolatedApplication(ApplicationProvider.getApplicationContext(), reload))
        assertEquals(seen, restored.currentState().shownPromptKeys)
        restored.recordPendingUpdates(listOf(first.copy(ownerKey = "b")))
        restored.markPromptShown(seen) // 原账号迟到的已读回调
        assertTrue(restored.currentState().shownPromptKeys.isEmpty())

        changes.recordPendingUpdates(emptyList())
        changes.recordPendingUpdates(listOf(first))
        assertTrue(changes.currentState().shownPromptKeys.isEmpty())
        assertEquals(seen, changes.currentState().promptKeys())
    }

    @Test fun heldBatchIgnoresFetchTimeAndTransientIdsButNotChangedContents() {
        val course = placeChange(table("table"), "B202").single().incoming
        val batch = TimetableHeldBatch(1L, "term", "table", "title", "code", start, emptyList(),
            3, 1, 0, listOf(course), ownerKey = "a")
        changes.recordHeldBatch(batch)
        val keys = changes.currentState().promptKeys()
        assertEquals(1, keys.size)
        changes.markPromptShown(keys)
        changes.recordHeldBatch(batch.copy(createdAtMillis = 2L, courses = listOf(course.copy(subjectId = "new"))))
        assertEquals(keys, changes.currentState().shownPromptKeys)
        changes.recordHeldBatch(batch.copy(courses = listOf(course.copy(name = "新课程"))))
        assertTrue(changes.currentState().shownPromptKeys.isEmpty())
    }

    @Test fun oldDialogCannotApplyOrDismissReplacedBatch() {
        val course = placeChange(table("table"), "B202").single().incoming
        val old = TimetableHeldBatch(1L, "term", "table", "title", "code", start, emptyList(),
            3, 1, 0, listOf(course))
        val replacement = old.copy(startMillis = start + 86_400_000L, matchedCount = 1)
        changes.recordHeldBatch(replacement)
        assertThrows(IllegalStateException::class.java) { applier.adoptHeldBatch(old) }
        assertThrows(IllegalStateException::class.java) { applier.dismissHeldBatch(old) }
        assertEquals(replacement, changes.currentState().heldBatch)
        assertEquals(listOf("A101"), places("table"))
        val otherOwner = old.copy(ownerKey = "other")
        changes.recordHeldBatch(otherOwner)
        assertThrows(IllegalStateException::class.java) { applier.dismissHeldBatch(otherOwner) }
        assertEquals(otherOwner, changes.currentState().heldBatch)
    }

    @Test fun consecutiveRecordsGetDistinctRevisions() {
        val updates = placeChange(table("table"), "B202")
        val revisions = (1..5).map {
            changes.recordPendingUpdates(updates)
            changes.currentState().pendingRevision
        }
        assertEquals(revisions.size, revisions.toSet().size)
    }
}
