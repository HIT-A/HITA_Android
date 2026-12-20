package cn.limpu.hita.data.repository

import org.junit.Assert.*
import org.junit.Test

class TimetableCheckTest {
    private val request = TimetableCheck(setOf("visible"))
    private val lab = MergeLesson("【实验】查找", "B101", "教师甲", 1000, 1100, 5, 2, 1)
    private fun course(item: MergeLesson) = MergeCourse("subject", item.name, "EXP1", listOf(item))

    @Test fun wrongTermOrNewTableCannotReportSuccess() {
        assertTrue(request.accepts("visible", false))
        assertFalse(request.accepts("other", false))
        assertFalse(request.accepts("visible", true))
        assertEquals(TimetableCheckResult.NOT_DISPLAYED, request.finish(AutoImportResult.FAILED))
    }

    @Test fun failureAfterComparisonCannotReportSuccessfulRefresh() {
        request.compared(true, true, false)
        assertEquals(TimetableCheckResult.FAILED, request.finish(AutoImportResult.FAILED))
        assertEquals(TimetableCheckResult.BUSY, request.finish(AutoImportResult.SKIPPED_IN_PROGRESS))
        assertEquals(TimetableCheckResult.NOT_LOGGED_IN, request.finish(AutoImportResult.NOT_LOGGED_IN))
    }

    @Test fun refusalAndAccountMismatchStaySeparateFromAuthFailure() {
        request.failed("第403行节次不完整")
        assertEquals(TimetableCheckResult.FAILED, request.finish(AutoImportResult.FAILED))
        request.failed("学期列表受限（403）")
        assertEquals(TimetableCheckResult.DENIED, request.finish(AutoImportResult.FAILED))
        request.ownerMismatch()
        assertEquals(TimetableCheckResult.OWNER_MISMATCH, request.finish(AutoImportResult.FAILED))
    }

    @Test fun existingTableNeedsExactlyOneMatchingOwnerAndCannotReplaceAnUnrelatedBatch() {
        assertTrue(request.verifiedOwner(listOf("owner"), "owner"))
        assertFalse(request.verifiedOwner(emptyList(), "owner"))
        assertFalse(request.verifiedOwner(listOf("other"), "owner"))
        assertFalse(request.verifiedOwner(listOf("owner", "other"), "owner"))
        val held = TimetableHeldBatch(1L, "term", "visible", "test", "code", 1L, emptyList(), 1, 1, 0,
            listOf(course(lab)), ownerKey = "owner")
        assertTrue(request.canHoldBatch(held, "owner", "visible"))
        assertFalse(request.canHoldBatch(held, "other", "visible"))
        assertFalse(request.canHoldBatch(held, "owner", "other"))
        assertEquals(TimetableCheckResult.OTHER_BATCH, request.finish(AutoImportResult.SUCCESS))
    }

    @Test fun distinguishBaselineMissingLessonsAndNoVisibleChange() {
        fun outcome(baseline: Boolean, pending: Boolean, missing: Boolean): TimetableCheckResult {
            request.compared(baseline, pending, missing)
            return request.finish(AutoImportResult.SUCCESS)
        }
        assertEquals(TimetableCheckResult.BASELINE_CREATED, outcome(false, false, false))
        assertEquals(TimetableCheckResult.OBSERVING, outcome(true, false, true))
        assertEquals(TimetableCheckResult.PENDING, outcome(true, true, true))
        assertEquals(TimetableCheckResult.NO_PENDING, outcome(true, false, false))
    }

    @Test fun movedLabAfterLoginNotifiesOnlyTheOwnerAndVisibleTableUntilConfirmation() {
        val old = listOf(course(lab))
        val incoming = listOf(course(lab.copy(fromMillis = 3000, toMillis = 3100, fromNumber = 3)))
        val base = SourceTimetableState(accepted = old, observed = old)
        fun check(state: SourceTimetableState) =
            SourceTimetableDiff.evaluate(state, incoming, 10L, "owner", "visible", "term")
        val result = check(base)
        val row = result.updates.single().rows.single()
        assertEquals(PendingChangeKind.LESSON_MOVED, row.kind)
        assertEquals(old, result.state.accepted)
        val initial = TimetableChangeState(pendingUpdates = result.updates)
        assertEquals(0, initial.forDisplay("other", listOf("visible")).pendingCount)
        assertEquals(0, initial.forDisplay("owner", listOf("not-visible")).pendingCount)
        assertEquals(0, initial.forDisplay(null, listOf("visible")).pendingCount)
        val visible = initial.forDisplay("owner", listOf("visible"))
        assertEquals(1, visible.pendingCount)
        val shown = initial.copy(shownPromptKeys = visible.promptKeys(), pendingUpdates = check(result.state).updates)
            .forDisplay("owner", listOf("visible"))
        assertEquals(1, shown.pendingCount)
        assertEquals(shown.shownPromptKeys, shown.promptKeys())
        val applied = SourceTimetableDiff.resolve(result.state, result.updates, setOf(row.fingerprint))
        assertTrue(check(applied).updates.isEmpty())
    }
}
