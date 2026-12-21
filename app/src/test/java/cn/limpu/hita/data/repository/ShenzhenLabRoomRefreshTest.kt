package cn.limpu.hita.data.repository

import cn.limpu.hita.data.source.web.eas.ShenzhenTimetableWebSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShenzhenLabRoomRefreshTest {
    private val source = ShenzhenTimetableWebSource(
        jwFormPost = { _, _, _, _ -> error("unexpected web request") },
        jsonPost = { _, _, _ -> error("unexpected API request") },
        isJwAuthenticationExpired = { error("unexpected session check") },
    )

    private fun room(lastLine: String, cdmc: String = "") =
        source.weeklyClassroom("【实验】查找\n$lastLine", cdmc)

    @Test fun changedRoomReachesOnePendingRowAndNeedsConfirmation() {
        fun course(location: String): MergeCourse {
            val lesson = MergeLesson("【实验】查找", room("[教师甲][$location]"), "", 1000, 1100, 5, 2, 1)
            return MergeCourse("subject", lesson.name, "CS1001", listOf(lesson))
        }
        val old = course("B101")
        val incoming = course("B202")
        val initial = SourceTimetableState(accepted = listOf(old), observed = listOf(old))
        val result = SourceTimetableDiff.evaluate(initial, listOf(incoming), 1L, "owner", "table", "term")
        val update = result.updates.single()
        val row = update.rows.single()
        assertEquals(PendingChangeKind.LESSON_DETAILS, row.kind)
        assertEquals("B101", result.state.accepted.single().lessons.single().place)
        val applied = CourseChangeConfirm.applyRows(old, update.incoming, setOf(row.fingerprint), listOf(row))
        assertEquals("B202", requireNotNull(applied).lessons.single().place)
    }

    @Test fun structuredRoomWinsAndBothTextFormatsResolveToTheSameRoom() {
        assertEquals("T2210", room("[教师甲][B101]", " T2210 "))
        assertEquals("B101", room("[教师甲][B101]", "  "))
        assertEquals(room("[教师甲]\n[B101]"), room("[教师甲][B101]"))
        assertEquals("T2210", room("[教师甲] [T2210]"))
        assertEquals("B101", room("[B101][教师甲]"))
    }

    @Test fun ambiguousRowsAndOtherCourseTypesKeepTheirPreviousResult() {
        assertEquals("B101", room("[B101][B202]"))
        assertEquals("教师甲", room("[教师甲][CS1001]"))
        assertEquals("教师甲", room("[教师甲][第1组A]"))
        assertEquals("教师甲", room("[教师甲][A101][B102]"))
        assertEquals("教师甲", source.weeklyClassroom("数据结构 [排序]\n[教师甲][B101]", ""))
        assertEquals("主楼报告厅", room("[主楼报告厅]"))
        assertTrue(source.weeklyClassroom("", "").isEmpty())
    }
}
