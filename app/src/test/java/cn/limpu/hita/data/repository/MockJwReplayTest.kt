package cn.limpu.hita.data.repository

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

/** Offline snapshot of the standalone MockJW semester. See README_DEV.md. */
class MockJwReplayTest {
    private val data = checkNotNull(javaClass.getResourceAsStream("/mock_jw/term.json")).bufferedReader(Charsets.UTF_8).use {
        Gson().fromJson(it, JsonObject::class.java)
    }

    private fun courses(moved: Boolean = false, details: Boolean = false, missing: Boolean = false): List<MergeCourse> {
        val start = LocalDate.parse(data["monday"].asString)
        val periods = data.getAsJsonArray("periods")
        return data.getAsJsonArray("lessons").map { it.asJsonObject }
            .filterNot { it.has("move") && missing }.groupBy { it["code"].asString }.map { (code, lessons) ->
                val subject = data.getAsJsonObject("courses").getAsJsonObject(code)
                val name = subject["name"].asString
                MergeCourse("mock-$code", name, code, lessons.flatMap { lesson ->
                    val move = lesson.getAsJsonObject("move")?.takeIf { moved }
                    val change = lesson.getAsJsonObject("details")?.takeIf { details }
                    fun number(key: String) = (move?.get(key) ?: lesson[key]).asInt
                    val first = number("begin")
                    val last = number("end")
                    lesson.getAsJsonArray("weeks").map { week ->
                        val date = start.plusWeeks(week.asLong - 1).plusDays(number("day") - 1L)
                        fun at(time: String) = date.atTime(LocalTime.parse(time))
                            .toInstant(ZoneOffset.ofHours(8)).toEpochMilli()
                        MergeLesson(name, (change?.get("room") ?: lesson["room"]).asString,
                            (change?.get("teacher") ?: subject["teacher"]).asString,
                            at(periods[first - 1].asString.substringBefore('-')),
                            at(periods[last - 1].asString.substringAfter('-')), first, last - first + 1, week.asInt)
                    }
                })
            }
    }

    private fun read(state: SourceTimetableState?, incoming: List<MergeCourse>, now: Long = 1) =
        SourceTimetableDiff.evaluate(state, incoming, now, "mock", "table", "term")

    @Test fun moveKeepsMondayAndWaitsForConfirmationBeforeReplacingWednesday() {
        val old = courses()
        val initial = read(null, old).state
        val result = read(initial, courses(moved = true))
        val update = result.updates.single()
        val row = update.rows.single()
        assertEquals(PendingChangeKind.LESSON_MOVED, row.kind)
        assertEquals(17, row.beforeLesson?.weekOfTerm)
        assertEquals(7, row.beforeLesson?.fromNumber)
        assertEquals(9, row.afterLesson?.fromNumber)
        assertEquals(old, result.state.accepted)
        assertEquals(result.updates, read(result.state, courses(moved = true)).updates)
        val adopted = SourceTimetableDiff.resolve(result.state, result.updates, setOf(row.fingerprint))
        assertTrue(read(adopted, courses(moved = true)).updates.isEmpty())
        val expected = courses(moved = true).single { it.code == "CS1001" }
        assertEquals(expected.lessons, adopted.accepted.single { it.code == "CS1001" }.lessons)
    }

    @Test fun fourRoomChangesAndOneTeacherChangeSurvivePartialConfirmationAndRepeat() {
        val updated = courses(details = true)
        val result = read(read(null, courses()).state, updated)
        val rooms = result.updates.single { it.incoming.code == "PH1002" }.rows
        assertEquals(4, rooms.map { it.fingerprint }.distinct().size)
        assertEquals(4, rooms.map { it.beforeLesson?.fromMillis }.distinct().size)
        val teacher = result.updates.single { it.incoming.code == "MA1003" }.rows.single()
        assertNotEquals(teacher.beforeLesson?.teacher, teacher.afterLesson?.teacher)
        val afterRooms = SourceTimetableDiff.resolve(result.state, result.updates, rooms.map { it.fingerprint }.toSet())
        assertEquals(listOf(teacher), read(afterRooms, updated).updates.flatMap { it.rows })
        assertTrue(read(read(null, updated).state, updated).updates.isEmpty())
    }

    @Test fun fourOldProposalsCannotBeAppliedAgainAfterAFullReplacement() {
        val old = courses()
        val replaced = courses(details = true)
        val change = read(read(null, old).state, replaced).updates.single { it.incoming.code == "PH1002" }
        val reminders = TimetableChangeState(pendingUpdates = listOf(change))
        val tableIds = listOf("table")
        assertEquals(4, reminders.forDisplay("mock", tableIds).pendingCount)
        assertEquals(0, reminders.forDisplay("other", tableIds).pendingCount)
        assertEquals(4, reminders.promptKeys().size)
        assertFalse(TimetableCheck(tableIds.toSet()).verifiedOwner(listOf("mock", "legacy"), "mock"))

        // Deliberately replay an obsolete dialog against the new lessons. Never overwrite the new table.
        val adopted = change.rows.map { it.fingerprint }.toSet()
        val current = replaced.single { it.code == "PH1002" }
        assertThrows(IllegalStateException::class.java) {
            CourseChangeConfirm.applyRows(current, change.incoming, adopted, change.rows)
        }
        assertTrue(read(read(null, replaced).state, replaced).updates.isEmpty())
    }

    @Test fun missingWednesdayMustPersistForThreeReadsAcross48Hours() {
        val initial = read(null, courses()).state
        val missing = courses(missing = true)
        val first = read(initial, missing)
        val second = read(first.state, missing, 1000)
        assertTrue(first.updates.isEmpty() && second.updates.isEmpty())
        assertTrue(read(second.state, courses(), 2000).state.missing.isEmpty())
        val window = TimetableRefreshMergePolicy.DECISION_WINDOW_MILLIS
        assertTrue(read(first.state, missing, 1 + window).updates.isEmpty())
        assertTrue(read(second.state, missing, window).updates.isEmpty())
        val due = read(second.state, missing, 1 + window)
        assertEquals(PendingChangeKind.LESSON_REMOVED, due.updates.single().rows.single().kind)
        assertEquals(initial.accepted, due.state.accepted)
    }
}
