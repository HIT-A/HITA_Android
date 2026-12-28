package cn.limpu.hita.data.repository

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.timetable.*
import cn.limpu.hita.feature.timetable.version.VersionChangeKind
import java.sql.Timestamp
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimetableVersionsInstrumentedTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: TimetableRepository
    private lateinit var versions: TimetableVersionStore
    private val start = 1_800_000_000_000L

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
        repository = TimetableRepository(app, db, DisplayScopeSelector { error("No scope selection") })
        versions = TimetableVersionStore.forApplication(app, db)
        db.timetableDao().saveTimetableSync(Timetable().apply {
            id = "table"; name = "版本测试"; code = "BENBU:2026-2027-1"; startTime = Timestamp(start); endTime = Timestamp(start + 7 * WEEK_MILLS)
        })
        db.subjectDao().saveSubjectSync(TermSubject().apply { id = "subject"; timetableId = "table"; name = "数学"; code = "MATH" })
        db.eventItemDao().addEvents(listOf(event()))
    }
    @After fun tearDown() { db.close() }

    @Test fun unchangedSourceDoesNotRewriteEventsPreferencesOrVersionHistory() {
        db.eventItemDao().addEvents(listOf(shifted("other", 2)))
        db.eventItemDao().setHiddenSync(listOf("lesson"), 1) // Legacy row without a visibility record.
        val entries = versions.list("table")
        val preference = db.teachingVisibilityDao().all("table").single()
        val sql = db.openHelper.writableDatabase
        for (table in listOf("events", "teaching_visibility", "timetable_version")) {
            for (op in listOf("INSERT", "UPDATE", "DELETE")) {
                sql.execSQL("CREATE TRIGGER reject_${table}_$op BEFORE $op ON $table " +
                    "BEGIN SELECT RAISE(ABORT, 'unexpected $op on $table'); END")
            }
        }

        repeat(2) { versions.commit("SOURCE") { } }

        assertEquals(entries, versions.list("table"))
        assertEquals(preference, db.teachingVisibilityDao().all("table").single())
        assertEquals(1, current().hidden)
    }

    @Test fun sourceMoveOnlyUpdatesChangedHiddenFlagAndRestoreKeepsThePreference() {
        db.eventItemDao().addEvents(listOf(shifted("other", 3)))
        val visibility = TeachingVisibilityStore(db)
        db.runInTransaction { visibility.set(listOf(current()), true) }
        val first = versions.list("table").single()
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER reject_replace BEFORE INSERT ON events BEGIN SELECT RAISE(ABORT,'replace'); END")
        sql.execSQL("CREATE TRIGGER reject_redundant BEFORE UPDATE ON events " +
            "WHEN NEW.id <> 'lesson' OR NEW.hidden = OLD.hidden BEGIN SELECT RAISE(ABORT,'redundant'); END")
        versions.commit("SOURCE") { db.eventItemDao().updateEventsSync(listOf(shifted("lesson", 1))) }
        assertEquals(1, current().hidden)
        assertEquals(shifted("lesson", 1).from, current().from)
        val links = db.teachingVisibilityDao().all("table")
        assertEquals(2, links.size)
        assertEquals(1, links.map { it.preferenceId }.distinct().size)
        sql.execSQL("DROP TRIGGER reject_replace")
        sql.execSQL("DROP TRIGGER reject_redundant")

        val moved = versions.list("table").first()
        assertTrue(versions.restore("table", first.id, moved.revision))
        assertEquals(1, current().hidden)
        db.runInTransaction { visibility.set(listOf(current()), false) }
        assertTrue(versions.restore("table", moved.id, versions.list("table").first().revision))
        assertEquals(0, current().hidden)
        assertTrue(db.teachingVisibilityDao().all("table").all { it.hidden == 0 })
    }

    @Test fun mergingPreferenceIdsUpdatesHistoricalAliasesForLaterMovesInTheSameBatch() {
        val visibility = TeachingVisibilityStore(db)
        val other = shifted("other", 1)
        db.eventItemDao().addEvents(listOf(other))
        db.runInTransaction {
            visibility.set(listOf(current()), true)
            visibility.set(listOf(other), false)
            // The visible second lesson was previously moved to day 2, so days 1 and 2 share a preference.
            visibility.apply(listOf(other), listOf(shifted("other", 2)), start)
            val before = db.teachingVisibilityDao().all("table")
            assertEquals(2, before.map { it.preferenceId }.distinct().size)
            val hiddenId = before.single { it.hidden == 1 }.preferenceId
            // First row merges day 2 into the hidden preference. The next row inherits via day 1.
            val moved = visibility.apply(listOf(current(), other),
                listOf(shifted("lesson", 2), shifted("other", 3)), start)
            assertEquals(listOf(1, 1), moved.map { it.hidden })
            val after = db.teachingVisibilityDao().all("table")
            assertEquals(4, after.size)
            assertTrue(after.all { it.preferenceId == hiddenId && it.hidden == 1 })
        }
    }

    @Test fun successfulEditsRetainFiveVersionsIncludingCurrentAndNoOpDoesNotCommit() {
        assertEquals(1, versions.list("table").size)
        repeat(7) { i -> sourceEdit(event().apply { place = "教室$i" }) }
        val entries = versions.list("table")
        assertEquals(listOf(8L, 7L, 6L, 5L, 4L), entries.map { it.revision })
        sourceEdit(current())
        assertEquals(entries, versions.list("table"))
    }

    @Test fun deletingLastClassHasAnEmptyCurrentVersionAndCanRestoreAsOneNewCommit() {
        val first = versions.list("table").single()
        versions.commit("SOURCE") { db.eventItemDao().deleteCourseFromTimetable("table") }
        val comparison = versions.compare("table", first.id)
        assertEquals(1, comparison.diff.count(VersionChangeKind.REMOVED))
        assertEquals(1, comparison.restoreDiff.count(VersionChangeKind.ADDED))
        assertTrue(repository.writeSync(TimetableWriteOperation.RestoreVersion("table", first.id, comparison.currentRevision)))
        val entries = versions.list("table")
        assertEquals(listOf(3L, 2L, 1L), entries.map { it.revision })
        assertEquals("RESTORE", entries.first().reason)
        assertEquals(first.id, entries.first().restoredFrom)
        assertEquals(0, current().hidden)
    }

    @Test fun metadataOnlyChangeIsExplainedAndRestoresWithoutResettingColor() {
        val first = versions.list("table").single()
        versions.commit("SOURCE") {
            val subject = db.subjectDao().getSubjectsSync("table").single()
            db.subjectDao().saveSubjectSync(subject.apply { credit += 1; color = 123 })
        }
        val preview = versions.compare("table", first.id)
        assertTrue(preview.metadataChanged)
        assertTrue(preview.diff.changes.isEmpty())
        assertTrue(versions.restore("table", first.id, preview.currentRevision))
        assertEquals(123, db.subjectDao().getSubjectsSync("table").single().color)
    }

    @Test fun stalePreviewCannotOverwriteANewerEdit() {
        val first = versions.list("table").single()
        versions.commit("SOURCE") { db.eventItemDao().deleteCourseFromTimetable("table") }
        val preview = versions.compare("table", first.id)
        sourceEdit(event().apply { place = "新的内容" })
        assertThrows(IllegalStateException::class.java) {
            repository.writeSync(TimetableWriteOperation.RestoreVersion("table", first.id, preview.currentRevision))
        }
        assertEquals("新的内容", current().place)
        assertEquals(0, current().hidden)
    }

    @Test fun failedVersionInsertRollsBackCourseWrite() {
        versions.list("table")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_version BEFORE INSERT ON timetable_version BEGIN SELECT RAISE(ABORT,'injected'); END")
        assertTrue(runCatching { versions.commit("SOURCE") { db.eventItemDao().deleteCourseFromTimetable("table") } }.isFailure)
        assertEquals(0, current().hidden)
        assertEquals(1, versions.list("table").size)
        assertEquals(0, db.eventEditHistoryDao().countSync())
    }

    @Test fun restorationPreservesExamAndCurrentLocalDisplayManagement() {
        val first = versions.list("table").single()
        val exam = event().apply { id = "exam"; type = EventItem.TYPE.EXAM; name = "独立考试" }
        db.eventItemDao().addEvents(listOf(exam))
        sourceEdit(event().apply { place = "新教室" })
        val table = requireNotNull(db.timetableDao().getTimetableByIdSync("table"))
        table.name = "用户改名"
        db.timetableDao().saveTimetableSync(table)
        val subject = db.subjectDao().getSubjectsSync("table").single().apply { color = 123 }
        db.subjectDao().saveSubjectSync(subject)
        val preview = versions.compare("table", first.id)
        repository.writeSync(TimetableWriteOperation.RestoreVersion("table", first.id, preview.currentRevision))
        assertEquals("用户改名", db.timetableDao().getTimetableByIdSync("table")?.name)
        assertEquals(123, db.subjectDao().getSubjectsSync("table").single().color)
        assertEquals("独立考试", db.eventItemDao().getEventsInIdsIncludingHiddenSync(listOf("exam")).single().name)
    }

    @Test fun accountScopedVersionsCannotReadAnotherOwnersPayload() {
        val table = requireNotNull(db.timetableDao().getTimetableByIdSync("table")).apply { code = "SHENZHEN:2026-2027-1" }
        db.timetableDao().saveTimetableSync(table)
        val a = TimetableVersionStore(db, "a").list("table").single()
        val b = TimetableVersionStore(db, "b")
        assertEquals(1, b.list("table").size)
        assertTrue(runCatching { b.compare("table", a.id) }.isFailure)
    }

    @Test fun sourceBaselineDoesNotGetTrimmedWithVersions() {
        val owner = cn.limpu.hita.data.source.preference.EasPreferenceSource(
            ApplicationProvider.getApplicationContext<Application>()
        ).teachingOwner.current
        db.timetableVersionDao().saveSource(TimetableSourceBaselineEntity(owner, "table", "baseline"))
        versions.list("table")
        repeat(8) { i -> sourceEdit(event().apply { name = "课$i" }) }
        assertEquals(5, versions.list("table").size)
        assertEquals("baseline", db.timetableVersionDao().source(owner, "table")?.payload)
        // 版本保留上限不应允许另一个账号通过读历史复制原始版本。
        assertTrue(TimetableVersionStore(db, "other-owner").list("table").isEmpty())
        assertEquals(listOf(owner), db.timetableVersionDao().removalOwners("table"))
    }

    @Test fun colorAndNameChangesDoNotCreateCourseVersions() {
        val first = versions.list("table")
        db.subjectDao().saveSubjectSync(db.subjectDao().getSubjectsSync("table").single().apply { color = 42 })
        db.timetableDao().saveTimetableSync(requireNotNull(db.timetableDao().getTimetableByIdSync("table")).apply { name = "新课表名" })
        assertEquals(first, versions.list("table"))
    }

    private fun sourceEdit(event: EventItem) = versions.commit("SOURCE") { db.eventItemDao().saveEvents(listOf(event)) }

    private fun current() = db.eventItemDao().getEventsInIdsIncludingHiddenSync(listOf("lesson")).single()
    private fun shifted(eventId: String, days: Int) = event().apply {
        id = eventId
        from = Timestamp(from.time + days * 86_400_000L)
        to = Timestamp(to.time + days * 86_400_000L)
    }

    private fun event() = EventItem().apply {
        id = "lesson"; timetableId = "table"; subjectId = "subject"; name = "数学"; source = EventItem.SOURCE_EAS_IMPORT
        from = Timestamp(start + 3600000); to = Timestamp(start + 7200000); createdAt = Timestamp(start)
    }
}
