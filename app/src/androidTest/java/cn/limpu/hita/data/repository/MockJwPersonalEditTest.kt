package cn.limpu.hita.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.model.eas.EASToken.Campus
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.ui.main.timetable.TimetableChangeReview
import java.sql.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 使用客户端实际的编辑和删除入口。教务原课只隐藏，手改结果另存为个人日程。 */
@RunWith(AndroidJUnit4::class)
class MockJwPersonalEditTest {
    @Test fun harbinPersonalEdits() = personalEdits(Campus.BENBU)
    @Test fun weihaiPersonalEdits() = personalEdits(Campus.WEIHAI)
    @Test fun shenzhenPersonalEdits() = personalEdits(Campus.SHENZHEN)
    @Test fun harbinHideAfterSelection() = hideAfterSelection(Campus.BENBU)
    @Test fun weihaiHideAfterSelection() = hideAfterSelection(Campus.WEIHAI)
    @Test fun shenzhenHideAfterSelection() = hideAfterSelection(Campus.SHENZHEN)

    private fun MockJwReplay.repository() =
        TimetableRepository(f.application, f.database, DisplayScopeSelector { error("不应切换课表") })

    private fun MockJwReplay.review() = TimetableChangeReview(f.changes.currentState().pendingUpdates, mutableMapOf())

    private fun MockJwReplay.confirm(review: TimetableChangeReview) {
        TimetableSourceApplier(f.application, f.preferences, f.changes, TimetableMutationLock(), f.database)
            .applyPendingConfirmations(review.selected(true), review.selected(false))
    }

    private fun MockJwReplay.allEvents() =
        f.database.eventItemDao().allEventsIncludingHidden(f.tables().single().id)

    // 比较从 Room 读回的完整行，包括创建时间、隐藏标记、来源、科目、教师、地点与时段。
    private fun snapshot(events: List<EventItem>): Map<String, String> {
        val codec = EventEditHistoryStore.eventCodec()
        return events.associate { it.id to codec.toJson(it) }
    }

    private fun MockJwReplay.assertBlockedAndKeep(hidden: List<EventItem>) {
        val pending = review()
        assertEquals(hidden.size, pending.rows.size)
        assertTrue(pending.ordinary.isEmpty())
        assertEquals(hidden.map { it.from.time }.toSet(), pending.rows.map { requireNotNull(it.beforeLesson).fromMillis }.toSet())
        pending.rows.forEach {
            assertTrue(!it.canAdopt)
            pending.choose(listOf(it), true)
        }
        assertTrue(pending.selected(true).isEmpty())
        pending.keepAll()
        assertEquals(hidden.size, pending.selected(false).size)
        confirm(pending)
        assertEquals(0, f.changes.currentState().pendingCount)
    }

    private fun personalEdits(campus: Campus) = replayUndergraduate(campus, "semester62") {
        val repo = repository()
        val expected = f.events().groupBy { it.subjectId }.values.map { group -> group.minBy { it.from.time } }
        assertEquals(6, expected.size)
        for (original in expected) {
            val edited = f.database.eventItemDao().getEventsInIdsIncludingHiddenSync(listOf(original.id)).single().apply {
                place = "我的教室-$place"
                from = Timestamp(from.time + 30 * 60_000L)
                to = Timestamp(to.time + 30 * 60_000L)
                fromNumber = 0
                lastNumber = 0
            }
            assertTrue(repo.writeSync(TimetableWriteOperation.ReplaceTeachingOccurrence(original, edited)))
        }
        val originalRows = allEvents()
        val hidden = originalRows.filter { it.isTeachingCourse() && it.hidden != 0 }
        val personal = originalRows.filter { it.source == EventItem.SOURCE_MANUAL }
        assertEquals(expected.map { it.id }.toSet(), hidden.map { it.id }.toSet())
        assertEquals(6, personal.size)
        assertTrue(personal.all { it.type == EventItem.TYPE.OTHER && it.hidden == 0 && it.place.orEmpty().startsWith("我的教室-") })
        val preserved = snapshot(hidden + personal)
        val versions = TimetableVersionStore.forApplication(f.application, f.database)
        val table = f.tables().single().id
        val prior = versions.list(table).first()
        checkSync("semester62", TimetableCheckResult.NO_PENDING)
        checkSync("rooms62", TimetableCheckResult.PENDING)
        val pending = review()
        assertEquals(62, pending.rows.size)
        assertEquals(56, pending.ordinary.size)
        pending.choose(pending.rows, true)
        assertEquals(56, pending.selected(true).size)
        confirm(pending)
        checkSync("rooms62", TimetableCheckResult.PENDING)
        assertBlockedAndKeep(hidden)
        repeat(2) {
            checkSync("rooms62", TimetableCheckResult.NO_PENDING)
            assertEquals(62, f.events().size)
            assertEquals(56, f.events().count { it.isTeachingCourse() && it.place.orEmpty().startsWith("T3") })
            assertEquals(preserved, snapshot(allEvents().filter { it.hidden != 0 || !it.isTeachingCourse() }))
        }
        // 恢复教务版本也不能恢复已隐藏的课次，或删除、重建个人副本。
        val latest = versions.list(table).first()
        assertTrue(latest.revision > prior.revision)
        assertTrue(repo.writeSync(TimetableWriteOperation.RestoreVersion(table, prior.id, latest.revision)))
        assertEquals(56, f.events().count { it.isTeachingCourse() && it.place.orEmpty().startsWith("T2") })
        assertEquals(preserved, snapshot(allEvents().filter { it.hidden != 0 || !it.isTeachingCourse() }))
    }

    private fun hideAfterSelection(campus: Campus) = replayUndergraduate(campus, "semester62") {
        checkSync("rooms62", TimetableCheckResult.PENDING)
        val stale = review()
        stale.choose(stale.ordinary, true)
        assertEquals(62, stale.selected(true).size)
        val last = f.events().maxBy { it.from.time }
        assertTrue(repository().writeSync(TimetableWriteOperation.Delete(listOf(last.id))))
        val hidden = allEvents().single { it.hidden != 0 }
        assertEquals(last.id, hidden.id)
        val before = snapshot(allEvents())
        assertThrows(IllegalStateException::class.java) { confirm(stale) }
        assertEquals(before, snapshot(allEvents()))
        assertEquals(62, f.changes.currentState().pendingCount)
        checkSync("rooms62", TimetableCheckResult.PENDING)
        val fresh = review()
        assertEquals(61, fresh.ordinary.size)
        fresh.choose(fresh.ordinary, true)
        confirm(fresh)
        assertBlockedAndKeep(listOf(hidden))
        repeat(2) {
            checkSync("rooms62", TimetableCheckResult.NO_PENDING)
            assertEquals(61, f.events().size)
            assertEquals(61, f.events().count { it.place.orEmpty().startsWith("T3") })
            assertEquals(62, allEvents().size)
            assertEquals(snapshot(listOf(hidden)), snapshot(allEvents().filter { it.hidden != 0 }))
        }
    }
}
