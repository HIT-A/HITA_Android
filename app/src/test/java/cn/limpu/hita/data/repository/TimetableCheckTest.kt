package cn.limpu.hita.data.repository

import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.source.preference.InMemorySharedPreferences
import cn.limpu.hita.data.source.preference.TeachingOwner
import cn.limpu.hita.data.source.preference.matchesLegacyTeachingKey
import cn.limpu.hita.data.source.preference.teachingKey
import org.junit.Assert.*
import org.junit.Test

class TimetableCheckTest {
    private val request = TimetableCheck(setOf("visible"))
    private val lab = MergeLesson("【实验】查找", "B101", "教师甲", 1000, 1100, 5, 2, 1)
    private fun course(item: MergeLesson) = MergeCourse("subject", item.name, "EXP1", listOf(item))

    @Test fun temporarySourceBelongsToOnlyOneLoginEvenIfTheCookieIsReused() {
        fun session(generation: Long) = EASToken().apply {
            campus = EASToken.Campus.WEIHAI
            cookies["JSESSIONID"] = "mock-session"
            sessionGeneration = generation
        }
        val original = session(1)
        val owner = TeachingOwner(InMemorySharedPreferences(), original)
        val first = owner.current
        owner.update(original, session(1))
        assertEquals(first, owner.current)
        val second = session(2)
        owner.update(original, second)
        val next = owner.current
        assertNotEquals(first, next)
        val known = session(2).apply { stuId = "mock-student" }
        owner.update(second, known)
        assertTrue(owner.canCompleteIdentity(known, next))
        assertFalse(owner.canCompleteIdentity(known, first))
        assertFalse(owner.canCompleteIdentity(known, teachingKey(original)))
        assertTrue(owner.mayConfirmMissingIdentity(known, teachingKey(original)))
        assertFalse(owner.mayConfirmMissingIdentity(known, teachingKey(EASToken())))
        val changed = session(3).apply { stuId = known.stuId; cookies["JSESSIONID"] = "other" }
        owner.update(known, changed)
        assertFalse(owner.canCompleteIdentity(changed, next))
    }

    @Test fun placeholdersAndCookieOnlySessionsCannotClaimAnExistingSource() {
        val token = EASToken().apply { cookies["JSESSIONID"] = "mock"; username = "value"; id = "NULL"; stuId = " " }
        val owner = TeachingOwner(InMemorySharedPreferences(), token)
        assertNotEquals(teachingKey(token), owner.current)
        assertFalse(owner.mayConfirmMissingIdentity(token, teachingKey(EASToken())))
        assertFalse(owner.canCompleteIdentity(token, owner.current))
    }

    @Test fun cancelledOfferCannotBeAutomaticallyBoundEvenAfterRestart() {
        val storage = InMemorySharedPreferences()
        val api = EASToken().apply { username = "A"; stuId = username; accessToken = "test" }
        val web = EASToken().apply { username = "A"; stuId = username; id = "record"; webCookies["SESSION"] = "test" }
        val owner = TeachingOwner(storage, api)
        val old = owner.current
        owner.update(api, web)
        assertTrue(owner.matchesPreviousOwner(old))
        owner.requireConfirmation(old)
        assertFalse(owner.confirmPreviousOwner(old))
        val restored = TeachingOwner(storage, web)
        assertFalse(restored.confirmPreviousOwner(old))
        assertEquals(teachingKey(web), restored.current)
        assertTrue(restored.canRecover(web, old))
    }

    @Test fun confirmedAssociationSurvivesRestartButCannotBeClaimedWithAnotherRecord() {
        val storage = InMemorySharedPreferences()
        val login = EASToken().apply { username = "A"; stuId = username; id = "first"; accessToken = "test" }
        val old = teachingKey(login, null)
        val owner = TeachingOwner(storage, login)
        assertNotEquals(old, owner.current)
        assertTrue(owner.canRecover(login, old))
        owner.recoverConfirmed(login, old)
        assertEquals(old, owner.current)
        assertEquals(old, TeachingOwner(storage, login).current)
        login.id = "second"
        val other = TeachingOwner(storage, login)
        assertFalse(other.canRecover(login, old))
        assertTrue(runCatching { other.recoverConfirmed(login, old) }.isFailure)
        assertEquals(teachingKey(login), other.current)
        login.id = "first"
        assertEquals(old, TeachingOwner(storage, login).current)
    }

    @Test fun onlyAnAuthenticatedShenzhenStudentWithAnExactLegacyKeyCanRecover() {
        fun login() = EASToken().apply {
            username = "student-A"; stuId = username; id = "record-A"; accessToken = "test"
        }
        val token = login()
        val old = teachingKey(token, null)
        val current = teachingKey(token)
        assertTrue(matchesLegacyTeachingKey(token, old, current))
        assertFalse(matchesLegacyTeachingKey(token, teachingKey(token, "other-record"), current))
        assertFalse(matchesLegacyTeachingKey(token, old, "other"))
        listOf(
            login().apply { campus = EASToken.Campus.BENBU },
            login().apply { campus = EASToken.Campus.WEIHAI },
            login().apply { stutype = EASToken.TYPE.GRAD },
            login().apply { accessToken = null },
            login().apply { username = "different" },
            login().apply { username = "value"; stuId = username },
            login().apply { username = ""; stuId = username },
            login().apply { username = "null"; stuId = username },
            login().apply { id = "null" },
            login().apply { id = "value" },
            login().apply { id = null },
        ).forEach { assertFalse(matchesLegacyTeachingKey(it, teachingKey(it, null), teachingKey(it))) }
        val other = login().apply { username = "student-B"; stuId = username }
        assertFalse(matchesLegacyTeachingKey(other, old, teachingKey(other)))
    }

    @Test fun approvalIsBoundToOneTableAndLoginAndCannotOfferAgainOnChange() {
        val proof = TimetableRecovery("visible", "旧课表", "SHENZHEN:term", "term", "old", "new", 3, 4,
            hasWebSession = true, hasBearer = false, baselineDigest = "a")
        assertFalse(request.acceptsRecovery(proof))
        assertSame(proof, request.offer)
        assertEquals(TimetableCheckResult.OWNER_MISMATCH, request.finish(AutoImportResult.FAILED))
        val allowed = TimetableCheck(setOf("visible", "other"), proof)
        assertFalse(allowed.accepts("other", false))
        assertTrue(TimetableCheck(setOf("visible"), proof).acceptsRecovery(proof.copy()))
        listOf(proof.copy(tableId = "other"), proof.copy(code = "new"), proof.copy(termId = "changed"),
            proof.copy(previous = "different"), proof.copy(current = "different"), proof.copy(generation = 4),
            proof.copy(epoch = 5), proof.copy(hasBearer = true), proof.copy(hasWebSession = false),
            proof.copy(baselineDigest = "b")).forEach { changed ->
            val retry = TimetableCheck(setOf("visible"), proof)
            assertFalse(retry.acceptsRecovery(changed))
            assertNull(retry.offer)
            assertEquals(TimetableCheckResult.OWNER_CHANGED, retry.finish(AutoImportResult.FAILED))
        }
    }

    @Test fun unverifiedRecordsKeepTheReasonAndNeverOfferRecovery() {
        listOf(TimetableCheckResult.OWNER_CONFLICT, TimetableCheckResult.OWNER_MISSING,
            TimetableCheckResult.OWNER_MISMATCH).forEach { reason ->
            request.ownerMismatch(reason)
            assertNull(request.offer)
            assertEquals(reason, request.finish(AutoImportResult.FAILED))
        }
    }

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
