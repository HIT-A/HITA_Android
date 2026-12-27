package cn.limpu.hita.ui.main.timetable

import cn.limpu.hita.data.repository.*
import org.junit.Assert.*
import org.junit.Test

class TimetableChangeReviewTest {
    private fun room(week: Int, day: Int = 1): PendingChangeRow {
        val start = (7L * week + day) * 86_400_000
        val before = MergeLesson("Math", "A", "Lee", start, start + 3_600_000, 1, 2, week)
        return PendingChangeRow("$week-$day", "math", "Math", PendingChangeKind.LESSON_DETAILS,
            "0", 0, 1, 2, "", "", before, before.copy(place = "B"))
    }

    private fun course(vararg rows: PendingChangeRow): PendingCourseUpdate {
        val local = MergeCourse("id", "Math", "math", rows.mapNotNull { it.beforeLesson })
        return PendingCourseUpdate("term", "table", "math", "id", "Math", false, local,
            local.copy(lessons = rows.mapNotNull { it.afterLesson }), rows.toList(), "owner")
    }

    @Test fun twoWeekdaysAreGroupedIndependentlyAndKeepAllFingerprints() {
        val batch = course(room(10), room(9), room(9, 3), room(10, 3))
        val review = TimetableChangeReview(listOf(batch), mutableMapOf())
        val groups = review.courses.single().groups
        assertEquals(listOf(listOf("9-1", "10-1"), listOf("9-3", "10-3")),
            groups.map { g -> g.map { it.fingerprint } })
        assertTrue(review.selected(true).isEmpty() && review.selected(false).isEmpty())
        review.choose(groups.first(), true)
        review.choose(groups.last(), false)
        review.choose(listOf(room(10, 3)), null)
        assertEquals(setOf("9-1", "10-1"), review.selected(true))
        assertEquals(setOf("9-3"), review.selected(false))
        review.clear()
        assertTrue(review.rows.all { review.selection(it) == null })
    }

    @Test fun missingWeeksGapsAndDifferentSchedulesAreNeverCollapsed() {
        val second = room(2)
        val changed = requireNotNull(second.afterLesson)
        val rows = listOf(room(3), room(2, 2), second.copy(afterLesson = changed.copy(place = "C")),
            second.copy(afterLesson = changed.copy(teacher = "Wu")),
            second.copy(afterLesson = changed.copy(fromMillis = changed.fromMillis + 60_000)),
            second.copy(afterLesson = changed.copy(lastNumber = 3)),
            second.copy(kind = PendingChangeKind.LESSON_ADDED, beforeLesson = null),
            second.copy(sourceBeforeLesson = second.beforeLesson))
        for (other in rows) {
            assertEquals(2, TimetableChangeReview(listOf(course(room(1), other)), mutableMapOf())
                .courses.single().groups.size)
        }
        val separate = listOf(course(room(0), room(1)), course(room(2)).copy(timetableId = "other"))
        assertEquals(listOf(2, 1), TimetableChangeReview(separate, mutableMapOf()).courses.map { it.groups.size })
    }

    @Test fun aRefreshedConflictOrClearCannotReviveAnEarlierBulkChoice() {
        val saved = mutableMapOf<Pair<String, Boolean>, Boolean>()
        val initial = course(room(1), room(2))
        val ordinary = TimetableChangeReview(listOf(initial), saved)
        val conflict = TimetableChangeReview(listOf(initial.copy(localChanged = true)), saved)
        ordinary.choose(ordinary.ordinary, true)
        conflict.discardStaleChoices()
        assertTrue(ordinary.selected(true).isEmpty())
        conflict.choose(listOf(room(2)), false)
        ordinary.clear()
        assertTrue(saved.isEmpty())
    }

    @Test fun sixHandEditsProtectOnlyThoseOccurrencesInASemesterOf62() {
        val updates = listOf(16, 12, 12, 10, 6, 6).mapIndexed { index, weeks ->
            val rows = (1..weeks).map { week -> room(week, index + 1).copy(localConflict = week == weeks) }
            course(*rows.toTypedArray()).copy(localChanged = true)
        }
        val review = TimetableChangeReview(updates, mutableMapOf())
        val first = review.courses.first()
        assertEquals(62, review.rows.size)
        assertEquals(56, review.ordinary.size)
        assertEquals(listOf(15, 1), first.groups.map { it.size })
        review.choose(first.ordinary, false)
        assertEquals(15, review.selected(false).size)
        assertNull(review.selection(first.rows.last()))
        review.choose(listOf(first.rows.last()), false)
        review.choose(review.rows, true)
        assertEquals(56, review.selected(true).size)
        assertEquals(setOf(first.rows.last().fingerprint), review.selected(false))
        review.keepAll()
        assertEquals(62, review.selected(false).size)
        assertTrue(review.selected(true).isEmpty())
        review.choose(listOf(first.rows.first()), null)
        assertEquals(61, review.selected(false).size)
    }

    @Test fun unmatchedLessonsCannotBeAcceptedEvenByAStaleSingleSelection() {
        val saved = mutableMapOf<Pair<String, Boolean>, Boolean>()
        val row = room(3).copy(localConflict = true)
        val before = TimetableChangeReview(listOf(course(row)), saved)
        before.choose(listOf(row), true)
        assertEquals(setOf("3-1"), before.selected(true))
        val changed = row.copy(unmatchedLocal = true)
        val review = TimetableChangeReview(listOf(course(changed)), saved)
        assertTrue(review.selected(true).isEmpty())
        review.discardStaleChoices()
        review.choose(listOf(changed), true)
        assertTrue(saved.isEmpty())
        review.choose(listOf(changed), false)
        assertEquals(setOf("3-1"), review.selected(false))
    }

    @Test fun oldCourseConflictAndPreviousKeepsStillRequireReview() {
        val kept = room(2).copy(sourceBeforeLesson = room(2).beforeLesson, localConflict = false)
        val legacy = course(room(1), kept, room(3).copy(localConflict = true)).copy(localChanged = true)
        val review = TimetableChangeReview(listOf(legacy), mutableMapOf())
        assertTrue(review.ordinary.isEmpty())
        assertEquals(listOf(1, 1, 1), review.courses.single().groups.map { it.size })
        review.choose(review.rows, true)
        assertTrue(review.selected(true).isEmpty())
        review.keepAll()
        assertEquals(setOf("1-1", "2-1", "3-1"), review.selected(false))
        review.clear()
        assertTrue(review.selected(false).isEmpty())
    }

    @Test fun bulkOperationsRespectPreviousKeepsAndLocalConflictsAcrossRefresh() {
        val saved = mutableMapOf<Pair<String, Boolean>, Boolean>()
        val previous = room(4).copy(sourceAfterLesson = room(4).beforeLesson)
        val regular = course(room(1), room(2), previous)
        val conflict = course(room(5), room(6)).copy(localChanged = true)
        val review = TimetableChangeReview(listOf(regular, conflict), saved)
        assertEquals(2, review.courses.last().groups.size)
        review.choose(listOf(previous), false)
        review.choose(review.ordinary, true)
        assertEquals(setOf("1-1", "2-1"), review.selected(true))
        assertEquals(setOf("4-1"), review.selected(false))
        review.choose(review.ordinary, false)
        assertEquals(setOf("1-1", "2-1", "4-1"), review.selected(false))
        val changed = TimetableChangeReview(listOf(course(room(1)).copy(localChanged = true)), saved)
        assertNull(changed.selection(room(1)))
        assertTrue(changed.selected(false).isEmpty())
    }
}
