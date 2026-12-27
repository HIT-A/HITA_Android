package cn.limpu.hita.data.repository

import org.junit.Assert.*
import org.junit.Test

class SourceTimetableDiffTest {
    private val day = 86400000L
    private fun lesson(start: Long = 1000) = MergeLesson("数学", "A101", "教师", start, start + 100, 1, 2, 3)
    private fun course(vararg lessons: MergeLesson) = MergeCourse("subject", "数学", "MATH", lessons.toList())
    private fun evaluate(state: SourceTimetableState?, incoming: List<MergeCourse>, time: Long = 1) =
        SourceTimetableDiff.evaluate(state, incoming, time, "owner", "table", "term")

    @Test fun initialSourceEstablishesBaselineWithoutInventingChanges() {
        assertTrue(evaluate(null, listOf(course(lesson()))).updates.isEmpty())
    }
    @Test fun moveIsOneAtomicProposal() {
        val old = listOf(course(lesson()))
        val result = evaluate(SourceTimetableState(accepted = old, observed = old), listOf(course(lesson(3000))))
        val row = result.updates.single().rows.single()
        assertEquals(PendingChangeKind.LESSON_MOVED, row.kind)
        val applied = CourseChangeConfirm.applyRows(old.single(), result.updates.single().incoming,
            setOf(row.fingerprint), listOf(row))
        assertEquals(listOf(lesson(3000)), applied?.lessons)
    }
    @Test fun missingLessonNeedsThreeObservationsAndFortyEightHours() {
        val old = listOf(course(lesson()))
        var state = SourceTimetableState(accepted = old, observed = old)
        val first = evaluate(state, emptyList(), 1)
        assertTrue(first.updates.isEmpty())
        state = evaluate(first.state, emptyList(), day).state
        assertTrue(evaluate(state, emptyList(), day + 1).updates.isEmpty())
        val due = evaluate(state, emptyList(), 2 * day + 1)
        assertEquals(PendingChangeKind.LESSON_REMOVED, due.updates.single().rows.single().kind)
    }
    @Test fun repeatedSameObservationTimestampDoesNotIncreaseMissingCount() {
        val old = listOf(course(lesson()))
        val first = evaluate(SourceTimetableState(accepted = old, observed = old), emptyList())
        assertEquals(1, evaluate(first.state, emptyList()).state.missing.single().observations)
    }
    @Test fun returnedLessonCancelsMissingCandidate() {
        val old = listOf(course(lesson()))
        val first = evaluate(SourceTimetableState(accepted = old, observed = old), emptyList())
        val returned = evaluate(first.state, old, 3 * day)
        assertTrue(returned.state.missing.isEmpty())
        assertTrue(returned.updates.isEmpty())
    }
    @Test fun ignoringAChangeAdvancesSourceWithoutChangingLocalCourse() {
        val original = course(lesson())
        val result = evaluate(SourceTimetableState(accepted = listOf(original), observed = listOf(original)), listOf(course(lesson(3000))))
        val handled = result.updates.flatMap { it.rows }.map { it.fingerprint }.toSet()
        val state = SourceTimetableDiff.resolve(result.state, result.updates, handled)
        assertTrue(evaluate(state, state.observed, 5000).updates.isEmpty())
        assertEquals(listOf(lesson()), original.lessons)
    }
    private fun checkLocal(
        state: SourceTimetableState, local: MergeCourse, incoming: MergeCourse, ignored: Set<String> = emptySet(),
    ) = SourceTimetableDiff.compareForImport(state, listOf(incoming), 3, "owner", "table", "term", listOf(local), ignored)

    private fun SourceTimetableEvaluation.decide(keep: Boolean): SourceTimetableState {
        val ids = updates.flatMap { it.rows }.map { it.fingerprint }.toSet()
        assertTrue(ids.isNotEmpty())
        return SourceTimetableDiff.resolve(state, updates, ids, if (keep) ids else emptySet())
    }

    @Test fun identicalClockAndTextIgnoreDerivedFieldsButRealChangesStayActionable() {
        val current = lesson().copy(teacher = "张 三")
        val old = current.copy(weekOfTerm = 0, fromNumber = 0, lastNumber = 0, teacher = " 张　 三 ")
        val state = evaluate(null, listOf(course(old))).state
        val silent = checkLocal(state, course(current), course(current))
        assertTrue(silent.updates.isEmpty())
        val moved = current.copy(fromMillis = 3000, toMillis = 3100)
        val move = checkLocal(silent.state, course(current), course(moved))
        assertEquals(PendingChangeKind.LESSON_MOVED, move.updates.single().rows.single().kind)
        assertTrue(move.state.missing.isEmpty())
        for (changed in listOf(current.copy(place = "B202"), current.copy(name = "数学 II"),
            current.copy(teacher = "张三"))) {
            val change = checkLocal(silent.state, course(current), course(changed))
            val update = change.updates.single()
            val row = update.rows.single()
            assertEquals(false, row.localConflict)
            assertEquals(course(changed), CourseChangeConfirm.applyRows(course(current), update.incoming,
                setOf(row.fingerprint), update.rows))
            assertEquals(course(changed), change.decide(keep = false).accepted.single())
        }
    }

    @Test fun onlyEditedOrDeletedOccurrencesAreProtectedAndReversionsSettleIndividually() {
        val a = lesson()
        val b = lesson(3000)
        val c = lesson(5000)
        val d = lesson(7000)
        val target = course(*listOf(a, b, c, d).map { it.copy(place = "新") }.toTypedArray())
        val local = course(a.copy(place = "自定义"), c, d.copy(place = "新"))
        val state = evaluate(null, listOf(course(a, b, c, d))).state
        val compared = checkLocal(state, local, target)
        val update = compared.updates.single()
        assertTrue(update.localChanged)
        assertEquals(listOf(a, b, c), update.rows.map { it.beforeLesson })
        assertEquals(listOf(true, true, false), update.rows.map { it.localConflict })
        assertEquals(listOf(false, false, true), update.rows.map { it.canAdopt })
        val selected = setOf(update.rows.last().fingerprint)
        val patched = CourseChangeConfirm.applyRows(local, target, selected, update.rows)!!
        assertEquals(local.lessons.first(), patched.lessons.first())
        assertEquals(3, patched.lessons.size)
        assertEquals("新", patched.lessons[1].place)
        val partial = SourceTimetableDiff.resolve(compared.state, compared.updates, selected)
        assertEquals(2, checkLocal(partial, patched, target).updates.single().rows.size)
        assertThrows(IllegalStateException::class.java) {
            CourseChangeConfirm.applyRows(course(c, c), target, selected, update.rows)
        }
    }

    @Test fun legacyLocalWithNoPeriodsCanStillReceiveALaterRealChange() {
        val old = lesson().copy(fromNumber = 0, lastNumber = 0)
        val local = course(old)
        val first = checkLocal(evaluate(null, listOf(local)).state, local, course(lesson()))
        assertTrue(first.updates.isEmpty())
        val target = course(lesson().copy(place = "B202"))
        val offer = checkLocal(first.state, local, target)
        val row = offer.updates.single().rows.single()
        assertEquals(false, row.localConflict)
        assertEquals(target, CourseChangeConfirm.applyRows(local, target, setOf(row.fingerprint), listOf(row)))
        assertTrue(offer.decide(false).retained.orEmpty().isEmpty())
        val actual = course(old.copy(place = "我的教室"))
        assertFalse(checkLocal(first.state, actual, target).updates.single().rows.single().canAdopt)
    }

    @Test fun retainedSlotReturnsDespiteDifferentWeekMetadata() {
        val a = lesson()
        val b = lesson(3000)
        val local = course(a)
        val held = checkLocal(evaluate(null, listOf(local)).state, local, course(b)).decide(true)
        for (target in listOf(course(a.copy(weekOfTerm = 4), b), course(a, b.copy(weekOfTerm = 4)))) {
            val result = checkLocal(held, local, target)
            val row = result.updates.single().rows.single()
            assertEquals(target.lessons.last(), row.afterLesson)
            assertTrue(row.canAdopt)
            val adopted = CourseChangeConfirm.applyRows(local, target, setOf(row.fingerprint), listOf(row))!!
            assertEquals(listOf(a, target.lessons.last()), adopted.lessons)
            assertTrue(checkLocal(result.decide(false), adopted, target).updates.isEmpty())
        }
    }

    @Test fun simultaneousRoomsDoNotCreatePhantomAdditionsOrBreakKeepAll() {
        val a = lesson()
        val b = a.copy(place = "B")
        val duplicate = course(a, a)
        val old = evaluate(null, listOf(duplicate)).state
        val newer = a.copy(weekOfTerm = 5)
        assertTrue(checkLocal(old, duplicate, course(newer, newer)).updates.isEmpty())
        val local = course(a, b)
        val target = course(a.copy(place = "C"), a.copy(place = "D"))
        var state = evaluate(null, listOf(local)).state
        fun compare(time: Long) = SourceTimetableDiff.compareForImport(
            state, listOf(target), time, "owner", "table", "term", listOf(local), emptySet())
        for (time in listOf(1L, day)) {
            val observing = compare(time)
            assertTrue(observing.updates.isEmpty())
            assertEquals(2, observing.state.missing.size)
            state = observing.state
        }
        val due = compare(3 * day)
        val rows = due.updates.single().rows
        assertEquals(4, rows.size)
        assertTrue(rows.all { it.localConflict == true })
        assertTrue(checkLocal(due.decide(true), local, target).updates.isEmpty())
        val one = setOf(rows.first { it.beforeLesson == null }.fingerprint)
        state = SourceTimetableDiff.resolve(due.state, due.updates, one, one)
        val rest = compare(4 * day)
        assertEquals(3, rest.updates.single().rows.size)
        assertTrue(checkLocal(rest.decide(true), local, target).updates.isEmpty())
    }

    @Test fun knownPeriodChangesAreVisibleButUserAdjustedPeriodsAreNotReplaced() {
        val a = lesson()
        val state = evaluate(null, listOf(course(a))).state
        for (other in listOf(a.copy(fromNumber = 3), a.copy(lastNumber = 1))) {
            val pending = checkLocal(state, course(a), course(other)).updates.single()
            assertEquals(other, pending.rows.single().afterLesson)
            val edited = checkLocal(state, course(other), course(a.copy(place = "B303"))).updates.single()
            assertFalse(edited.rows.single().canAdopt)
        }
    }

    @Test fun occupiedTargetAndDuplicateOriginalAreNeverBatchEligible() {
        val a = lesson()
        val b = lesson(3000).copy(weekOfTerm = 4)
        val moved = lesson(5000)
        val state = evaluate(null, listOf(course(a, b))).state
        for (local in listOf(course(a, b, moved.copy(place = "我的课")), course(a, a, b))) {
            val update = checkLocal(state, local, course(moved, b.copy(place = "B202"))).updates.single()
            val protected = update.rows.single { it.beforeLesson == a }
            assertEquals(true, protected.localConflict)
            assertFalse(protected.canAdopt)
            assertFalse(update.rows.single { it.beforeLesson == b }.localConflict == true)
        }
    }

    @Test fun repeatedKeepsRetainTheActualLessonAcrossSourceAndTimeChanges() {
        val local = course(lesson())
        val first = course(lesson(3000))
        val original = evaluate(null, listOf(local)).state
        val kept = checkLocal(original, local, first).decide(keep = true)
        assertEquals(first, kept.accepted.single())
        assertTrue(checkLocal(kept, local, first).updates.isEmpty())
        val second = course(lesson(3000).copy(place = "B202"))
        val next = checkLocal(kept, local, second)
        val row = next.updates.single().rows.single()
        assertEquals(PendingChangeKind.LESSON_MOVED, row.kind)
        assertEquals(lesson(), row.beforeLesson)
        val again = next.decide(keep = true)
        assertEquals(second, again.accepted.single())
        val last = course(lesson().copy(place = "B303"))
        val offered = checkLocal(again, local, last)
        val change = offered.updates.single().rows.single()
        assertEquals(PendingChangeKind.LESSON_DETAILS, change.kind)
        assertEquals(lesson(), change.beforeLesson)
        assertEquals(last, CourseChangeConfirm.applyRows(local, last, setOf(change.fingerprint), listOf(change)))
        val accepted = offered.decide(keep = false)
        assertTrue(accepted.retained.orEmpty().isEmpty())
        assertTrue(checkLocal(accepted, last, last).updates.isEmpty())
    }

    @Test fun oldBaselineRequiresAnExactScopedIgnoreRecordBeforeUsingLocalLesson() {
        val a = course(lesson())
        val b = course(lesson(3000))
        val c = course(lesson(5000))
        val first = evaluate(evaluate(null, listOf(a)).state, listOf(b))
        val ignored = first.updates.single().rows.single().fingerprint
        val old = first.decide(keep = false).copy(retained = null)
        val recovered = checkLocal(old, a, c, setOf(ignored))
        assertEquals(lesson(), recovered.updates.single().rows.single().beforeLesson)
        assertEquals(c, recovered.decide(keep = false).accepted.single())
        for (missing in listOf(emptySet(), setOf(ignored.replace("owner|", "foreign|")))) {
            val conflict = checkLocal(old, a, c, missing).updates.single()
            assertTrue(conflict.localChanged)
            assertEquals(lesson(3000), conflict.rows.single().beforeLesson)
        }
    }

    @Test fun exactReversionNeedsNoActionEvenAfterLegacyIgnoreRecordsWereCleared() {
        val a = course(lesson(), lesson(3000))
        val b = course(lesson().copy(place = "B202"), lesson(3000))
        val old = evaluate(null, listOf(b)).state.copy(retained = null)
        val aligned = checkLocal(old, a.copy(lessons = a.lessons.reversed()), a)
        assertTrue(aligned.updates.isEmpty())
        assertEquals(a, aligned.state.accepted.single())
        assertEquals(1, checkLocal(aligned.state, a, b).updates.single().rows.size)
    }

    @Test fun partialReversionDoesNotAcknowledgeAnotherChangeInTheSameCourse() {
        val a = course(lesson(), lesson(3000))
        val b = course(lesson().copy(place = "B202"), lesson(3000).copy(place = "B202"))
        val c = course(lesson(), lesson(3000).copy(place = "B303"))
        val kept = checkLocal(evaluate(null, listOf(a)).state, a, b).decide(keep = true)
        val result = checkLocal(kept, a, c)
        val row = result.updates.single().rows.single()
        assertEquals(lesson(3000), row.beforeLesson)
        assertEquals("B303", row.afterLesson?.place)
        assertEquals(1, result.state.retained.orEmpty().size)
        assertEquals(c, result.decide(keep = false).accepted.single())
    }

    @Test fun partialReversionWithNewFormattingDoesNotReopenAKeptLesson() {
        val local = course(lesson(), lesson(3000))
        val first = course(lesson().copy(place = "B202"), lesson(3000))
        val kept = checkLocal(evaluate(null, listOf(local)).state, local, first).decide(keep = true)
        val restored = course(lesson().copy(place = " A101 "), lesson(3000).copy(teacher = "新教师"))
        val result = checkLocal(kept, local, restored)
        assertEquals(lesson(3000), result.updates.single().rows.single().beforeLesson)
        assertTrue(result.state.retained.orEmpty().isEmpty())
    }

    @Test fun ambiguousDeletedOrEditedLocalLessonsAreNeverRebound() {
        val original = course(lesson())
        val b = course(lesson(3000))
        val unchanged = evaluate(null, listOf(original)).state
        val kept = checkLocal(unchanged, original, b).decide(keep = true)
        for (local in listOf(course(), course(lesson(2500)), course(lesson(), lesson()))) {
            val next = checkLocal(kept, local, course(lesson(5000))).updates.single()
            assertTrue(next.localChanged)
            val row = next.rows.single()
            assertNull(row.sourceBeforeLesson)
            assertThrows(IllegalStateException::class.java) {
                CourseChangeConfirm.applyRows(local, next.incoming, setOf(row.fingerprint), next.rows)
            }
        }
    }

    @Test fun aMoveOrAdditionOntoAKeptSlotDoesNotDuplicateIt() {
        val mon = lesson()
        val wed = lesson(3000)
        val fri = lesson(5000)
        val local = course(mon, wed)
        val held = checkLocal(evaluate(null, listOf(local)).state, local, course(mon, fri)).decide(keep = true)
        for (target in listOf(course(wed, fri), course(mon, wed, fri))) {
            val result = checkLocal(held, local, target)
            val change = result.updates.single()
            val row = change.rows.single()
            assertTrue(change.localChanged)
            assertEquals(fri, row.afterLesson)
            val id = setOf(row.fingerprint)
            assertEquals(target, CourseChangeConfirm.applyRows(local, target, id, change.rows))
            val accepted = result.decide(keep = false)
            assertTrue(accepted.retained.orEmpty().isEmpty())
            assertTrue(checkLocal(accepted, target, target).updates.isEmpty())
            val declined = result.decide(keep = true)
            assertTrue(checkLocal(declined, local, target).updates.isEmpty())
            assertFalse(declined.retained.orEmpty().any { it.local == wed })
            // 提示之后保留的那一节若已被删除，不能仍按原方案处理。
            assertThrows(IllegalStateException::class.java) {
                CourseChangeConfirm.applyRows(course(mon), target, id, change.rows)
            }
        }
    }

    @Test fun keepingTheReassignedMovePreservesTheRightPairForTheNextEdit() {
        val local = course(lesson(), lesson(3000))
        val held = checkLocal(evaluate(null, listOf(local)).state, local, course(lesson(), lesson(5000))).decide(true)
        val refused = checkLocal(held, local, course(lesson(3000), lesson(5000))).decide(true)
        val next = checkLocal(refused, local, course(lesson(3000), lesson(7000)))
        val row = next.updates.single().rows.single()
        assertEquals(lesson(), row.beforeLesson)
        assertEquals(lesson(7000), row.afterLesson)
    }

    @Test fun aKeptSlotReturningAlongsideARoomChangeOffersOnlyTheMissingLesson() {
        val wed = lesson()
        val fri = lesson(3000)
        val room = fri.copy(place = "B303")
        val local = course(wed)
        val held = checkLocal(evaluate(null, listOf(local)).state, local, course(fri)).decide(true)
        val target = course(wed, room)
        val result = checkLocal(held, local, target)
        val change = result.updates.single()
        val row = change.rows.single()
        assertTrue(change.localChanged)
        assertEquals(PendingChangeKind.LESSON_ADDED, row.kind)
        assertNull(row.beforeLesson)
        assertEquals(room, row.afterLesson)
        assertEquals(target, CourseChangeConfirm.applyRows(local, target, setOf(row.fingerprint), change.rows))
        for (keep in listOf(true, false)) {
            val state = result.decide(keep)
            assertEquals(target, state.accepted.single())
            assertTrue(state.retained.orEmpty().isEmpty())
            assertTrue(checkLocal(state, if (keep) local else target, target).updates.isEmpty())
        }
    }

    @Test fun unpairedReturnWaitsForTheMissingSourceWithoutReaddingAnExistingLesson() {
        val original = course(lesson(), lesson(3000))
        val held = checkLocal(evaluate(null, listOf(original)).state, original, course(lesson(), lesson(5000))).decide(true)
        // 同周多处变化不能猜测配对：教务恢复了已保留的周三，同时新增周六。
        val target = course(lesson(), lesson(3000), lesson(7000))
        fun compare(state: SourceTimetableState, time: Long) = SourceTimetableDiff.compareForImport(
            state, listOf(target), time, "owner", "table", "term", listOf(original), emptySet())
        val first = compare(held, 1)
        assertEquals(lesson(7000), first.updates.single().rows.single().afterLesson)
        assertEquals(1, first.state.missing.single().observations)
        val second = compare(first.state, day)
        val due = compare(second.state, 2 * day + 1)
        assertTrue(due.state.missing.isEmpty())
        assertTrue(due.state.retained.orEmpty().isEmpty())
        assertEquals(lesson(7000), due.updates.single().rows.single().afterLesson)
        assertTrue(checkLocal(due.decide(false), target, target).updates.isEmpty())
    }

    @Test fun finalSelectionCannotIntroduceAnExtraOccurrenceEvenFromAStaleOffer() {
        val initial = course(lesson())
        for (added in listOf(lesson(3000), lesson(3000).copy(place = "B102"))) {
            val local = course(lesson(), added)
            for (target in listOf(course(lesson(3000)), course(lesson(), lesson(3000)))) {
                val update = evaluate(evaluate(null, listOf(initial)).state, listOf(target)).updates.single()
                assertThrows(IllegalStateException::class.java) {
                    CourseChangeConfirm.applyRows(local, target, setOf(update.rows.single().fingerprint), update.rows)
                }
            }
        }
        // 教务本来就有两条且仅缺一条时，正常新增仍可采纳。
        val twice = course(lesson(), lesson())
        val row = evaluate(evaluate(null, listOf(initial)).state, listOf(twice)).updates.single().rows.single()
        assertEquals(twice, CourseChangeConfirm.applyRows(initial, twice, setOf(row.fingerprint), listOf(row)))
    }

    @Test fun changedLocalOccurrenceRejectsStaleMoveRatherThanOverwriting() {
        val old = listOf(course(lesson()))
        val result = evaluate(SourceTimetableState(accepted = old, observed = old), listOf(course(lesson(3000))))
        val update = result.updates.single()
        assertThrows(IllegalStateException::class.java) {
            CourseChangeConfirm.applyRows(course(lesson(2000)), update.incoming,
                update.rows.map { it.fingerprint }.toSet(), update.rows)
        }
    }
    @Test fun resolvingAnAdditionDoesNotLoseUnconfirmedMissingCandidate() {
        val old = listOf(course(lesson()))
        val added = MergeCourse("physics", "物理", "PHYSICS", listOf(lesson(3000).copy(name = "物理")))
        val result = evaluate(SourceTimetableState(accepted = old, observed = old), listOf(added))
        val handled = result.updates.flatMap { it.rows }.map { it.fingerprint }.toSet()
        val state = SourceTimetableDiff.resolve(result.state, result.updates, handled)
        assertEquals(1, state.missing.size)
        assertTrue(state.accepted.any { it.code == "MATH" })
    }
    @Test fun resolvingAnotherProposalKeepsPendingFingerprintStable() {
        val old = listOf(course(lesson()))
        val physics = MergeCourse("physics", "物理", "PHYSICS", listOf(lesson(6000).copy(name = "物理")))
        val incoming = listOf(course(lesson(3000)), physics)
        val result = evaluate(SourceTimetableState(accepted = old, observed = old), incoming)
        val move = result.updates.first { it.subjectId == "subject" }.rows.single().fingerprint
        val added = result.updates.first { it.subjectId == "physics" }.rows.single().fingerprint
        val state = SourceTimetableDiff.resolve(result.state, result.updates, setOf(added))
        assertEquals(move, evaluate(state, incoming, 100).updates.single().rows.single().fingerprint)
    }
    @Test fun codeEnrichmentKeepsSourceIdentityAndDoesNotInventAdditions() {
        val original = course(lesson()).copy(code = null)
        val state = evaluate(null, listOf(original)).state
        val enriched = original.copy(code = "MATH")
        val evaluation = evaluate(state, listOf(enriched))
        assertTrue(evaluation.updates.isEmpty())
        val moved = evaluate(evaluation.state, listOf(enriched.copy(lessons = listOf(lesson(3000)))))
        assertEquals(PendingChangeKind.LESSON_MOVED, moved.updates.single().rows.single().kind)
        val handled = moved.updates.single().rows.map { it.fingerprint }.toSet()
        val accepted = SourceTimetableDiff.resolve(moved.state, moved.updates, handled)
        assertTrue(evaluate(accepted, moved.state.observed).updates.isEmpty())
    }
    @Test fun regeneratedSourceSubjectIdStillMatchesUniqueCourseCode() {
        val original = course(lesson())
        val state = evaluate(null, listOf(original)).state
        assertTrue(evaluate(state, listOf(original.copy(subjectId = "regenerated"))).updates.isEmpty())
    }
    @Test fun olderBaselineWithoutIdentityBindingsCanResolveAnExistingProposal() {
        val original = course(lesson())
        val state = SourceTimetableState(accepted = listOf(original), observed = listOf(original), courseKeys = null)
        val move = evaluate(state, listOf(course(lesson(3000))))
        val handled = move.updates.single().rows.map { it.fingerprint }.toSet()
        val accepted = SourceTimetableDiff.resolve(state, move.updates, handled)
        assertEquals(listOf(lesson(3000)), accepted.accepted.single().lessons)
    }
    @Test fun sourceComparisonDoesNotDependOnLocalDeletionOrRestore() {
        val old = listOf(course(lesson()))
        val state = SourceTimetableState(accepted = old, observed = old)
        // Local courses deliberately are not an argument to the source comparison.
        assertTrue(evaluate(state, old, 5 * day).updates.isEmpty())
    }
}
