package cn.limpu.hita.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.model.eas.EASToken.Campus
import cn.limpu.hita.ui.main.timetable.TimetableChangeReview
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MockJwHarbinLoopbackTest : MockJwLoopbackTest() {
    override val campus = Campus.BENBU
}

@RunWith(AndroidJUnit4::class)
class MockJwWeihaiLoopbackTest : MockJwLoopbackTest() {
    override val campus = Campus.WEIHAI
}

/** Keep the original Shenzhen entry point. Each campus runs the same 14 scenarios. */
@RunWith(AndroidJUnit4::class)
open class MockJwLoopbackTest {
    protected open val campus = Campus.SHENZHEN

    private fun replay(test: suspend (
        TimetableImportFlowHarness, suspend (String) -> TimetableCheckResult, suspend () -> Unit,
    ) -> Unit) = replayUndergraduate(campus) { test(f, this::refresh, replace) }

    @Test fun replayWithRealParserAndIsolatedDatabase() = replay { f, refresh, _ ->
        fun storedCourses() = f.events().associate { event ->
            event.id to listOf(event.from.time, event.to.time, event.place, event.teacher)
        }
        val original = storedCourses()
        assertEquals(7, original.size)
        val denied = if (campus == Campus.SHENZHEN) TimetableCheckResult.DENIED else TimetableCheckResult.NOT_LOGGED_IN
        for ((case, expected) in listOf(
            "terms403" to denied,
            "week403" to denied,
            "broken" to TimetableCheckResult.FAILED,
            "empty" to TimetableCheckResult.FAILED,
            "unavailable" to TimetableCheckResult.FAILED,
        )) {
            assertEquals(case, expected, refresh(case))
            assertEquals(case, original, storedCourses())
            assertEquals(case, 0, f.changes.currentState().pendingCount)
        }
        assertEquals(TimetableCheckResult.PENDING, refresh("changed"))
        val rows = f.changes.currentState().pendingUpdates.flatMap { it.rows }
        assertEquals(1, rows.count { it.kind == PendingChangeKind.LESSON_MOVED })
        assertEquals(5, rows.count { it.kind == PendingChangeKind.LESSON_DETAILS })
        assertEquals(TimetableCheckResult.PENDING, refresh("changed"))
        val repeated = f.changes.currentState().pendingUpdates.flatMap { it.rows }
        assertEquals(6, rows.map { it.fingerprint }.distinct().size)
        assertEquals(rows.sortedBy { it.fingerprint }, repeated.sortedBy { it.fingerprint })
        assertEquals(original, storedCourses())
        TimetableSourceApplier(f.application, f.preferences, f.changes, TimetableMutationLock(), f.database)
            .applyPendingConfirmations(rows.map { it.fingerprint }.toSet(), emptySet())
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("changed"))
        assertEquals(0, f.changes.currentState().pendingCount)
        val events = f.events()
        assertEquals(7, events.size)
        assertEquals(listOf(7, 9), events.filter { it.place == "A212" }.map { it.fromNumber }.sorted())
        assertEquals(2, events.count { it.place == "T2102" })
        assertEquals(2, events.count { it.place == "T2815" })
        assertEquals(1, events.count { it.teacher == "示例教师丁" })
    }

    @Test fun mixedCourseChoicesLeaveOnlyTheDeferredOccurrencePending() = replay { f, refresh, _ ->
        assertEquals(TimetableCheckResult.PENDING, refresh("changed"))
        val updates = f.changes.currentState().pendingUpdates
        val review = TimetableChangeReview(updates, mutableMapOf())
        assertEquals(3, review.courses.size)
        assertEquals(6, review.rows.size)
        val rooms = review.courses.single { it.rows.size == 4 }
        assertEquals(listOf(2, 2), rooms.groups.map { it.size })
        val first = rooms.groups.single { it.first().afterLesson?.place == "T2815" }
        val second = rooms.groups.single { it.first().afterLesson?.place == "T2102" }
        review.choose(first, true)
        review.choose(listOf(second.first()), false)
        val move = review.rows.single { it.kind == PendingChangeKind.LESSON_MOVED }
        review.choose(listOf(move), true)
        review.choose(listOf(review.rows.single { it.afterLesson?.teacher == "示例教师丁" }), false)
        val applier = TimetableSourceApplier(f.application, f.preferences, f.changes, TimetableMutationLock(), f.database)
        applier.applyPendingConfirmations(review.selected(true), review.selected(false))
        assertEquals(1, f.changes.currentState().pendingCount)
        assertEquals(2, f.events().count { it.place == "T2815" })
        assertEquals(2, f.events().count { it.place == "T5605" })
        assertEquals(0, f.events().count { it.teacher == "示例教师丁" })
        assertEquals(listOf(7, 9), f.events().filter { it.place == "A212" }.map { it.fromNumber }.sorted())
        assertEquals(TimetableCheckResult.PENDING, refresh("changed"))
        assertEquals(second.last().fingerprint, f.changes.currentState().pendingUpdates.single().rows.single().fingerprint)
        f.decide(adopt = true)
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("changed"))
        assertEquals(1, f.events().count { it.place == "T5605" })
        assertEquals(1, f.events().count { it.place == "T2102" })
        assertEquals(7, f.events().size)
    }

    @Test fun newCourseCanBeAcceptedInTwoPassesWithoutRefreshing() = replay { f, refresh, replace ->
        fun math() = f.events().filter { it.place == "A212" }.map { it.from.time }.sorted()
        val expected = math()
        assertEquals(2, expected.size)
        val load = f.fetchCourses
        // 首次导入时暂不提供离散数学，再恢复两节课，模拟整门新课。
        f.fetchCourses = { term ->
            load(term).also { data ->
                data.data = requireNotNull(data.data).filterNot { it.classroom == "A212" }
            }
        }
        replace()
        assertTrue(math().isEmpty())
        f.fetchCourses = load
        assertEquals(TimetableCheckResult.PENDING, refresh("before"))
        val update = f.changes.currentState().pendingUpdates.single()
        assertNull(update.local)
        assertEquals(2, update.rows.size)
        val applier = TimetableSourceApplier(f.application, f.preferences, f.changes, TimetableMutationLock(), f.database)
        update.rows.sortedBy { it.afterLesson!!.fromMillis }.forEachIndexed { index, row ->
            applier.applyPendingConfirmations(setOf(row.fingerprint), emptySet())
            assertEquals(expected.take(index + 1), math())
            assertEquals(1 - index, f.changes.currentState().pendingCount)
        }
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("before"))
        assertEquals(expected, math())
    }

    private fun TimetableImportFlowHarness.decide(adopt: Boolean) {
        val ids = changes.currentState().pendingUpdates.flatMap { it.rows }.map { it.fingerprint }.toSet()
        assertTrue(ids.isNotEmpty())
        TimetableSourceApplier(application, preferences, changes, TimetableMutationLock(), database)
            .applyPendingConfirmations(if (adopt) ids else emptySet(), if (adopt) emptySet() else ids)
    }

    @Test fun revertedRoomsDoNotBlockAnUnrelatedMove() = replay { f, refresh, _ ->
        assertEquals(TimetableCheckResult.PENDING, refresh("rooms"))
        assertEquals(4, f.changes.currentState().pendingCount)
        f.decide(adopt = false)
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("rooms"))
        assertEquals(TimetableCheckResult.PENDING, refresh("moved"))
        val move = f.changes.currentState().pendingUpdates.single().rows.single()
        assertEquals(PendingChangeKind.LESSON_MOVED, move.kind)
        f.decide(adopt = true)
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("moved"))
        assertEquals(listOf(7, 9), f.events().filter { it.place == "A212" }.map { it.fromNumber }.sorted())
        assertEquals(2, f.events().count { it.place == "T5605" })
        assertEquals(7, f.events().size)
    }

    @Test fun aKeptMoveCanRevertAndBeProposedAgain() = replay { f, refresh, _ ->
        val original = f.events().map { it.id }.toSet()
        assertEquals(TimetableCheckResult.PENDING, refresh("moved"))
        f.decide(adopt = false)
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("before"))
        assertEquals(original, f.events().map { it.id }.toSet())
        assertEquals(TimetableCheckResult.PENDING, refresh("moved"))
        f.decide(adopt = true)
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("moved"))
    }

    @Test fun canAcceptAnotherRoomAfterKeepingTheFirstChange() = replay { f, refresh, _ ->
        assertEquals(TimetableCheckResult.PENDING, refresh("rooms"))
        f.decide(adopt = false)
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("rooms"))
        // MockJW 每节课只提供两种教室。仅在本次测试对解析出的两个课次追加第三种安排。
        val load = f.fetchCourses
        f.fetchCourses = { term ->
            load(term).also { response ->
                response.data?.filter { it.classroom == "T2815" }?.forEach { it.classroom = "T9999" }
            }
        }
        assertEquals(TimetableCheckResult.PENDING, refresh("rooms"))
        val rows = f.changes.currentState().pendingUpdates.single().rows
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.beforeLesson?.place == "T2102" && it.afterLesson?.place == "T9999" })
        f.decide(adopt = true)
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("rooms"))
        assertEquals(2, f.events().count { it.place == "T9999" })
        assertEquals(2, f.events().count { it.place == "T5605" })
        assertEquals(7, f.events().size)
    }

    @Test fun oldKeepsSurviveHandlingAnotherPendingCourseBeforeFirstRefresh() = replay { f, refresh, _ ->
        assertEquals(TimetableCheckResult.PENDING, refresh("rooms"))
        val rooms = f.changes.currentState().pendingUpdates.flatMap { it.rows }.map { it.fingerprint }
        f.decide(adopt = false)
        assertEquals(TimetableCheckResult.PENDING, refresh("changed"))
        assertEquals(2, f.changes.currentState().pendingCount)

        // 模拟旧安装升级时的存储：教室曾被保留，只留下旧指纹，另一门课的提醒尚未处理。
        val owner = f.preferences.teachingOwner.current
        val table = f.tables().single().id
        val store = SourceTimetableStore(f.database)
        store.save(owner, table, requireNotNull(store.state(owner, table)).copy(retained = null))
        f.changes.rememberIgnored(rooms)
        f.decide(adopt = true)
        assertEquals(4, requireNotNull(store.state(owner, table)).retained.orEmpty().size)
        f.changes.clearIgnoredFingerprints()
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("changed"))
        assertEquals(TimetableCheckResult.PENDING, refresh("moved"))
        assertEquals(1, f.changes.currentState().pendingCount) // 只有教师恢复，四次教室恢复不应提示
        f.decide(adopt = true)
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("moved"))
        assertEquals(7, f.events().size)
    }

    @Test fun movingMondayOntoKeptWednesdayPreservesFriday() = overlap(add = false, adopt = true)
    @Test fun addingKeptWednesdayDoesNotDuplicateIt() = overlap(add = true, adopt = true)
    @Test fun decliningAnOverlapKeepsTheActualLocalLessons() = overlap(add = false, adopt = false)

    private fun overlap(add: Boolean, adopt: Boolean) = replay { f, refresh, _ ->
        fun mathTimes() = f.events().filter { it.place == "A212" }.map { it.from.time }.sorted()
        val original = mathTimes()
        assertEquals(2, original.size)
        assertEquals(TimetableCheckResult.PENDING, refresh("moved"))
        val fridayTime = requireNotNull(f.changes.currentState().pendingUpdates.single().rows.single().afterLesson).fromMillis
        f.decide(adopt = false)

        // 直接重取完整课表，让节次范围和周五课程来自同一份教务响应。
        val next = if (add) "monwedfri" else "wedfri"
        assertEquals(TimetableCheckResult.PENDING, refresh(next))
        val update = f.changes.currentState().pendingUpdates.single()
        assertTrue(update.localChanged)
        assertEquals(fridayTime, update.rows.single().afterLesson?.fromMillis)
        assertEquals(original, mathTimes())
        f.decide(adopt)
        val expected = when {
            !adopt -> original
            add -> original + fridayTime
            else -> listOf(original.last(), fridayTime)
        }
        assertEquals(expected, mathTimes())
        assertEquals(5 + expected.size, f.events().size)
        assertEquals(TimetableCheckResult.NO_PENDING, refresh(next))
        assertEquals(expected, mathTimes())
    }

    @Test fun acceptingAnOldOfferRequiresFreshLocalComparison() = oldOffer(adopt = true)
    @Test fun decliningAnOldOfferRetainsTheActualLesson() = oldOffer(adopt = false)

    private fun oldOffer(adopt: Boolean) = replay { f, refresh, _ ->
        val original = f.events().map { it.id }.toSet()
        assertEquals(TimetableCheckResult.PENDING, refresh("moved"))
        val move = f.changes.currentState().pendingUpdates.single().rows.single()
        f.decide(adopt = false)
        val load = f.fetchCourses
        f.fetchCourses = { term ->
            load(term).also { response ->
                requireNotNull(response.data).single { it.classroom == "A212" && it.begin == 9 }.classroom = "B303"
            }
        }
        assertEquals(TimetableCheckResult.PENDING, refresh("moved"))

        // 旧版已保留周三，但待处理的提醒只有周五 A212 → 周五 B303。
        val owner = f.preferences.teachingOwner.current
        val table = f.tables().single().id
        val termId = f.changes.currentState().pendingUpdates.single().termId
        val store = SourceTimetableStore(f.database)
        val source = requireNotNull(store.state(owner, table)).copy(retained = null)
        val legacy = SourceTimetableDiff.evaluate(source, source.observed, 1L, owner, table, termId)
        store.save(owner, table, legacy.state)
        f.changes.rememberIgnored(listOf(move.fingerprint))
        f.changes.recordPendingUpdates(legacy.updates)
        val old = legacy.updates.single().rows.single()
        assertEquals(move.afterLesson, old.beforeLesson)

        // 无须教务在线。首次处理只重新生成提醒，旧选择不得直接操作当前课程。
        f.fetchCourses = { error("重新比较旧提醒不应访问网络") }
        f.decide(adopt)
        assertEquals(original, f.events().map { it.id }.toSet())
        val fresh = f.changes.currentState().pendingUpdates.single().rows.single()
        assertNotEquals(old.fingerprint, fresh.fingerprint)
        assertEquals(move.beforeLesson, fresh.beforeLesson)
        assertEquals(old.afterLesson, fresh.afterLesson)
        f.decide(adopt)
        if (adopt) assertEquals(1, f.events().count { it.place == "B303" && it.fromNumber == 9 })
        else assertEquals(original, f.events().map { it.id }.toSet())
        assertEquals(0, f.changes.currentState().pendingCount)

        // 后续教务又改回周五 A212，两条路径都应能采纳。
        f.fetchCourses = load
        assertEquals(TimetableCheckResult.PENDING, refresh("moved"))
        f.decide(adopt = true)
        assertEquals(listOf(7, 9), f.events().filter { it.place == "A212" }.map { it.fromNumber }.sorted())
        assertEquals(7, f.events().size)
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("moved"))
    }

    @Test fun replaceSingleOwner() = replaceRooms(mixed = false)
    @Test fun replaceWithConflictingHistory() = replaceRooms(mixed = true)

    private fun replaceRooms(mixed: Boolean) = replay { f, refresh, replace ->
        val table = f.tables().single().id
        val owner = f.preferences.teachingOwner.current
        val source = SourceTimetableStore(f.database)
        val other = "mock-legacy-owner"
        assertEquals(TimetableCheckResult.PENDING, refresh("rooms"))
        val before = f.changes.currentState()
        val ids = before.pendingUpdates.flatMap { it.rows }.map { it.fingerprint }.toSet()
        assertEquals(4, ids.size)
        f.changes.markPromptShown(before.promptKeys())
        val initial = requireNotNull(source.state(owner, table))
        if (mixed) {
            source.save(other, table, initial)
            assertEquals(TimetableCheckResult.OWNER_CONFLICT, refresh("rooms"))
            assertEquals(4, f.changes.currentState().pendingCount)
        }
        replace()
        assertEquals(table, f.tables().single().id)
        assertEquals(7, f.events().size)
        assertEquals(2, f.events().count { it.place == "T2102" })
        assertEquals(2, f.events().count { it.place == "T2815" })
        assertEquals(0, f.events().count { it.place == "T5605" })
        assertEquals(0, f.changes.currentState().pendingCount)
        assertTrue(f.changes.currentState().shownPromptKeys.isEmpty())
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("rooms"))
        assertEquals(TimetableCheckResult.PENDING, refresh("changed"))
        val next = f.changes.currentState().pendingUpdates.flatMap { it.rows }
        assertEquals(2, next.size)
        assertEquals(1, next.count { it.kind == PendingChangeKind.LESSON_MOVED })
        assertEquals(1, next.count { it.kind == PendingChangeKind.LESSON_DETAILS })
        assertTrue(next.none { it.fingerprint in ids })
        val applier = TimetableSourceApplier(f.application, f.preferences, f.changes, TimetableMutationLock(), f.database)
        applier.applyPendingConfirmations(next.map { it.fingerprint }.toSet(), emptySet())
        assertEquals(TimetableCheckResult.NO_PENDING, refresh("changed"))
        assertEquals(listOf(7, 9), f.events().filter { it.place == "A212" }.map { it.fromNumber }.sorted())
        if (mixed) assertEquals(initial, source.state(other, table))
    }
}
