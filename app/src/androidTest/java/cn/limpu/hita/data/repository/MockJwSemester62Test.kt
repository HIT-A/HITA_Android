package cn.limpu.hita.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.model.eas.EASToken.Campus
import cn.limpu.hita.ui.main.timetable.TimetableChangeReview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 从 MockJW 导入六门课，经过生产解析、变更选择和确认事务，再从独立 Room 库回读。 */
@RunWith(AndroidJUnit4::class)
class MockJwSemester62Test {
    @Test fun harbinBulkAndWithdrawal() = bulkAndWithdrawal(Campus.BENBU)
    @Test fun weihaiBulkAndWithdrawal() = bulkAndWithdrawal(Campus.WEIHAI)
    @Test fun shenzhenBulkAndWithdrawal() = bulkAndWithdrawal(Campus.SHENZHEN)

    @Test fun harbinSixEdited() = preserveEdits(Campus.BENBU, all = false)
    @Test fun weihaiSixEdited() = preserveEdits(Campus.WEIHAI, all = false)
    @Test fun shenzhenSixEdited() = preserveEdits(Campus.SHENZHEN, all = false)

    @Test fun harbinAllEdited() = preserveEdits(Campus.BENBU, all = true)
    @Test fun weihaiAllEdited() = preserveEdits(Campus.WEIHAI, all = true)
    @Test fun shenzhenAllEdited() = preserveEdits(Campus.SHENZHEN, all = true)

    @Test fun harbinLegacyWeeksAndWhitespace() = legacyWeeksAndWhitespace(Campus.BENBU)
    @Test fun weihaiLegacyWeeksAndWhitespace() = legacyWeeksAndWhitespace(Campus.WEIHAI)
    @Test fun shenzhenLegacyWeeksAndWhitespace() = legacyWeeksAndWhitespace(Campus.SHENZHEN)

    // 深圳科目接口有稳定课程号，能区分整门改名和不同的新课。
    @Test fun shenzhenNamesOnly() = semester(Campus.SHENZHEN) {
        val original = stored()
        val baseline = lessons()
        checkSync("names62", TimetableCheckResult.PENDING)
        val review = review()
        assertEquals(6, review.courses.size)
        assertEquals(62, review.rows.size)
        for (row in review.rows) {
            val old = requireNotNull(row.beforeLesson)
            assertEquals(PendingChangeKind.LESSON_DETAILS, row.kind)
            assertEquals(old.copy(name = "修订版" + old.name), row.afterLesson)
        }
        review.keepAll()
        applyChoices(review)
        checkSync("names62", TimetableCheckResult.NO_PENDING)
        assertEquals(original, stored())
        assertEquals(baseline, lessons())
    }

    private fun semester(campus: Campus, test: suspend MockJwReplay.() -> Unit) =
        replayUndergraduate(campus, initialScenario = "semester62") {
            val events = f.events()
            assertEquals(62, events.size)
            assertEquals(6, events.map { it.subjectId }.distinct().size)
            assertEquals(
                mapOf("T2803" to 16, "T2804" to 12, "T2805" to 12, "T2806" to 10, "T2807" to 6, "T2808" to 6),
                events.groupingBy { it.place.orEmpty() }.eachCount(),
            )
            val first = events.filter { it.place == "T2803" }.minBy { it.from.time }
            assertEquals(2, first.getDow())
            assertEquals(9, first.fromNumber)
            assertEquals(2, first.lastNumber)
            assertEquals(0, f.changes.currentState().pendingCount)
            test()
        }

    private fun MockJwReplay.review() = TimetableChangeReview(f.changes.currentState().pendingUpdates, mutableMapOf())

    private fun MockJwReplay.applyChoices(review: TimetableChangeReview) {
        TimetableSourceApplier(f.application, f.preferences, f.changes, TimetableMutationLock(), f.database)
            .applyPendingConfirmations(review.selected(true), review.selected(false))
    }

    private fun MockJwReplay.lessons() = f.tables().single().let { table ->
        f.events().sortedBy { it.from.time }.map { it.subjectId to it.toMergeLesson(table.startTime.time) }
    }

    private fun MockJwReplay.assertUpdated(original: List<Pair<String, MergeLesson>>) {
        val actual = lessons()
        assertEquals(62, actual.size)
        original.forEachIndexed { i, (subject, old) ->
            val expected = if (old.place.startsWith("T2")) old.copy(place = "T3" + old.place.drop(2)) else old
            assertEquals(subject to expected, actual[i])
        }
    }

    private fun MockJwReplay.acceptOrdinary(expected: Int) {
        val review = review()
        assertEquals(6, review.courses.size)
        assertEquals(62, review.rows.size)
        if (expected == 62) assertEquals(6, review.courses.sumOf { it.groups.size })
        assertEquals(62, review.rows.map { it.fingerprint }.distinct().size)
        assertTrue(review.rows.all { it.kind == PendingChangeKind.LESSON_DETAILS })
        assertEquals(expected, review.ordinary.size)
        review.choose(review.ordinary, true)
        assertEquals(expected, review.selected(true).size)
        assertTrue(review.selected(false).isEmpty())
        if (expected > 0) applyChoices(review)
        assertEquals(62 - expected, f.changes.currentState().pendingCount)
    }

    private fun bulkAndWithdrawal(campus: Campus) = semester(campus) {
        val original = stored()
        val baseline = lessons()
        checkSync("rooms62", TimetableCheckResult.PENDING)
        val ids = rows().map { it.fingerprint }.toSet()
        assertEquals(62, ids.size)
        checkSync("rooms62", TimetableCheckResult.PENDING)
        assertEquals(62, rows().size)
        assertEquals(ids, rows().map { it.fingerprint }.toSet())
        checkSync("semester62", TimetableCheckResult.NO_PENDING)
        assertEquals(original, stored())

        checkSync("rooms62", TimetableCheckResult.PENDING)
        acceptOrdinary(62)
        assertUpdated(baseline)
        checkSync("rooms62", TimetableCheckResult.NO_PENDING)
        assertUpdated(baseline)
    }

    private fun preserveEdits(campus: Campus, all: Boolean) = semester(campus) {
        val events = f.events()
        val edits = if (all) events else events.groupBy { it.subjectId }.values.map { group ->
            group.minBy { it.from.time }
        }
        val protectedCount = if (all) 62 else 6
        assertEquals(protectedCount, edits.size)
        edits.forEach { it.place = "手改-" + it.place }
        f.database.eventItemDao().saveEvents(edits)
        val editedIds = edits.associate { it.id to it.createdAt.time }
        val table = f.tables().single().id
        val subjects = f.database.subjectDao()
        fun colors() = subjects.getSubjectsSync(table).associate { it.id to it.color }
        colors().keys.forEachIndexed { index, id -> subjects.changeSubjectColorSync(id, 0xff345678.toInt() + index) }
        val palette = colors()
        assertEquals(6, palette.size)
        val local = lessons()
        fun assertPersonalChanges() {
            assertUpdated(local)
            val kept = f.events().filter { it.place?.startsWith("手改-") == true }
            assertEquals(editedIds, kept.associate { it.id to it.createdAt.time })
            assertEquals(palette, colors())
        }

        checkSync("semester62", TimetableCheckResult.NO_PENDING)
        checkSync("rooms62", TimetableCheckResult.PENDING)
        val before = review()
        // 即使把所有行传给批量接受，也不能选中用户改过的那些时段。
        before.choose(before.rows, true)
        assertEquals(62 - protectedCount, before.selected(true).size)
        val protectedRows = before.rows.filterNot { it in before.ordinary }
        assertEquals(edits.map { it.from.time }.toSet(), protectedRows.map { requireNotNull(it.beforeLesson).fromMillis }.toSet())
        acceptOrdinary(62 - protectedCount)
        assertPersonalChanges()

        checkSync("rooms62", TimetableCheckResult.PENDING)
        val remaining = review()
        assertEquals(protectedCount, remaining.rows.size)
        assertTrue(remaining.ordinary.isEmpty())
        remaining.keepAll()
        assertTrue(remaining.selected(true).isEmpty())
        assertEquals(protectedCount, remaining.selected(false).size)
        applyChoices(remaining)
        assertEquals(0, f.changes.currentState().pendingCount)
        checkSync("rooms62", TimetableCheckResult.NO_PENDING)
        assertPersonalChanges()
    }

    @Test fun harbinStaleBulkSelection() = staleBulkSelection(Campus.BENBU)
    @Test fun weihaiStaleBulkSelection() = staleBulkSelection(Campus.WEIHAI)
    @Test fun shenzhenStaleBulkSelection() = staleBulkSelection(Campus.SHENZHEN)

    private fun staleBulkSelection(campus: Campus) = semester(campus) {
        checkSync("rooms62", TimetableCheckResult.PENDING)
        val old = review()
        old.choose(old.ordinary, true)
        val events = f.events().sortedBy { it.from.time }
        val dao = f.database.eventItemDao()
        // 打开弹窗后才移动一节、删除一节。旧选择必须整体回滚，不允许恢复删除或覆盖调课。
        val moved = events.last()
        moved.from = java.sql.Timestamp(moved.from.time + 30 * 60_000L)
        moved.to = java.sql.Timestamp(moved.to.time + 30 * 60_000L)
        dao.updateEventSync(moved)
        dao.deleteEventsInIdsSync(listOf(events.first().id))
        val original = stored()
        assertEquals(61, original.size)
        assertThrows(IllegalStateException::class.java) { applyChoices(old) }
        assertEquals(original, stored())
        assertEquals(62, f.changes.currentState().pendingCount)

        checkSync("rooms62", TimetableCheckResult.PENDING)
        val fresh = review()
        assertEquals(60, fresh.ordinary.size)
        assertEquals(2, fresh.rows.count { !it.canAdopt })
        fresh.keepAll()
        fresh.choose(fresh.ordinary, true)
        applyChoices(fresh)
        checkSync("rooms62", TimetableCheckResult.NO_PENDING)
        val result = stored()
        assertEquals(original.keys, result.keys)
        assertEquals(original[moved.id], result[moved.id])
        assertEquals(60, f.events().count { it.place?.startsWith("T3") == true })
    }

    private fun legacyWeeksAndWhitespace(campus: Campus) = semester(campus) {
        val original = stored()
        checkSync("whitespace62", TimetableCheckResult.NO_PENDING)
        val store = SourceTimetableStore(f.database)
        val owner = f.preferences.teachingOwner.current
        val table = f.tables().single().id
        val state = requireNotNull(store.state(owner, table))
        // 模拟旧版只记录了时间戳，缺失派生周次。只变动源快照，不修改本地课表。
        val legacy = state.accepted.map { course ->
            course.copy(lessons = course.lessons.map { it.copy(weekOfTerm = 0) })
        }
        assertEquals(62, legacy.sumOf { it.lessons.size })
        store.save(owner, table, state.copy(accepted = legacy, observed = legacy))
        checkSync("semester62", TimetableCheckResult.NO_PENDING)
        assertEquals(original, stored())
        val baseline = lessons()
        checkSync("rooms62", TimetableCheckResult.PENDING)
        acceptOrdinary(62)
        checkSync("rooms62", TimetableCheckResult.NO_PENDING)
        assertUpdated(baseline)
    }
}
