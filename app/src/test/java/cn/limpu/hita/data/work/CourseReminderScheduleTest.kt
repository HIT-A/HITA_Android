package cn.limpu.hita.data.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CourseReminderScheduleTest {
    private val now = 1_700_000_000_000L
    // 本类只覆盖课前提醒：显式关闭下课前提醒，避免默认值变化污染断言。
    private val rules = ReminderRuleSet(
        leads = listOf(5, 15),
        periodOverrides = mapOf(3 to 30),
        endLeads = emptyList(),
    )

    @Test
    fun `next trigger is the smallest positive delay among event and lead pairs`() {
        val soon = course("soon", startOffsetMinutes = 20, section = 1)
        val overridden = course("afternoon", startOffsetMinutes = 40, section = 3)

        val next = CourseReminderSchedule.nextDue(
            events = listOf(soon, overridden),
            now = now,
            rules = rules,
            sentKeys = emptySet(),
        )

        assertEquals("soon#start#15#${now + 5L * 60_000L}", next?.key)
        assertEquals(5L * 60_000L, next?.delayMs(now))
    }

    @Test
    fun `sent event and lead pairs are skipped without blocking the next lead`() {
        val event = course("soon", startOffsetMinutes = 20, section = 1)

        val next = CourseReminderSchedule.nextDue(
            events = listOf(event),
            now = now,
            rules = rules,
            sentKeys = setOf("soon#start#15#${now + 5L * 60_000L}"),
        )

        assertEquals("soon#start#5#${now + 15L * 60_000L}", next?.key)
        assertEquals(15L * 60_000L, next?.delayMs(now))
    }

    @Test
    fun `recently due reminders fire immediately and expired reminders are dropped`() {
        val due = course("due", startOffsetMinutes = 14, section = 1)
        val past = course("past", startOffsetMinutes = 12, section = 1)

        val next = CourseReminderSchedule.nextDue(
            events = listOf(due, past),
            now = now,
            rules = rules,
            sentKeys = emptySet(),
        )

        assertEquals("due#start#15#${now - 60_000L}", next?.key)
        assertEquals(0L, next?.delayMs(now))
        assertNull(
            CourseReminderSchedule.nextDue(
                events = listOf(past),
                now = now,
                rules = rules.copy(leads = listOf(15)),
                sentKeys = emptySet(),
            )
        )
    }

    @Test
    fun `end-of-class reminder tolerates at most two minutes of delay and stays deduplicated`() {
        val event = courseWithEnd("lab", startOffsetMinutes = -90, endOffsetMinutes = 0)
        val end = CourseReminderSchedule.candidatesFor(
            event, ReminderRuleSet(leads = emptyList(), endLeads = listOf(0)),
        ).single()
        val duplicated = listOf(end, end)
        assertEquals(listOf(end), CourseReminderSchedule.dueNow(duplicated, now, emptySet()))
        assertEquals(listOf(end), CourseReminderSchedule.dueNow(duplicated, now + 60_000L, emptySet()))
        assertEquals(listOf(end), CourseReminderSchedule.dueNow(duplicated, now + 120_000L, emptySet()))
        assertEquals(emptyList<ReminderDue>(), CourseReminderSchedule.dueNow(duplicated, now + 120_001L, emptySet()))
        assertEquals(emptyList<ReminderDue>(), CourseReminderSchedule.dueNow(duplicated, now + 60_000L, setOf(end.key)))
    }

    @Test
    fun `same day move sends the new lead once and returning to an old time does not replay it`() {
        val schedule = CourseReminderSchedule
        val rule = ReminderRuleSet(leads = listOf(10), endLeads = emptyList())
        val original = course("same", startOffsetMinutes = 10, section = 1)
        val morning = schedule.candidatesFor(original, rule).single()
        val sent = mutableSetOf(morning.key)
        val changedRoom = original.copy(place = "B202")
        assertNull(schedule.nextDue(listOf(changedRoom), now, rule, sent))
        val moved = original.copy(startMillis = original.startMillis + 360L * 60_000L, section = 5)
        val afternoon = schedule.candidatesFor(moved, rule).single()
        assertEquals(afternoon, schedule.nextDue(listOf(moved), now + 5L * 60_000L, rule, sent))
        assertEquals(listOf(afternoon), schedule.dueNow(listOf(afternoon), afternoon.fireAtMillis, sent))
        sent += afternoon.key
        assertNull(schedule.nextDue(listOf(moved), afternoon.fireAtMillis, rule, sent))
        assertEquals(emptyList<ReminderDue>(), schedule.dueNow(listOf(morning), now, sent))
    }

    @Test
    fun `only changing the end time enables a new end reminder`() {
        val rule = ReminderRuleSet(leads = listOf(5), endLeads = listOf(5))
        val original = courseWithEnd("lab", startOffsetMinutes = 5, endOffsetMinutes = 65)
        val sent = CourseReminderSchedule.candidatesFor(original, rule).map { it.key }.toSet()
        val movedEnd = original.copy(endMillis = now + 95L * 60_000L)
        val next = CourseReminderSchedule.nextDue(listOf(movedEnd), now, rule, sent)
        assertEquals(ReminderPhase.END, next?.phase)
        assertEquals(now + 90L * 60_000L, next?.fireAtMillis)
    }

    @Test
    fun `old keys suppress current reminders but cannot consume a later reminder`() {
        val schedule = CourseReminderSchedule
        val rule = ReminderRuleSet(leads = listOf(10), endLeads = listOf(5))
        val event = courseWithEnd("same", startOffsetMinutes = 10, endOffsetMinutes = 60)
        val candidates = schedule.candidatesFor(event, rule)
        val sent = setOf("same#start#10", "same#end#5", "other#start#10#12345")
        val migrated = schedule.migrateSentKeys(candidates, now, sent)
        assertEquals(setOf(candidates.first().key, "other#start#10#12345"), migrated)
        assertEquals(emptyList<ReminderDue>(), schedule.dueNow(candidates, now, migrated))
        val later = candidates.last()
        assertEquals(later, schedule.nextDue(listOf(event), now, rule, migrated))
        assertEquals(listOf(later), schedule.dueNow(candidates, later.fireAtMillis, migrated))
        assertEquals(migrated, schedule.migrateSentKeys(candidates, later.fireAtMillis, migrated))
    }

    private fun course(id: String, startOffsetMinutes: Long, section: Int) = ReminderEvent(
        id = id,
        startMillis = now + startOffsetMinutes * 60_000L,
        section = section,
    )

    private fun courseWithEnd(
        id: String,
        startOffsetMinutes: Long,
        endOffsetMinutes: Long,
        section: Int = 1,
    ) = ReminderEvent(
        id = id,
        startMillis = now + startOffsetMinutes * 60_000L,
        section = section,
        endMillis = now + endOffsetMinutes * 60_000L,
    )

    @Test
    fun `end-of-class reminder fires relative to the end time`() {
        val rules = ReminderRuleSet(leads = emptyList(), endLeads = listOf(5))
        val event = courseWithEnd("lab", startOffsetMinutes = 10, endOffsetMinutes = 100)

        val next = CourseReminderSchedule.nextDue(
            events = listOf(event),
            now = now,
            rules = rules,
            sentKeys = emptySet(),
        )

        assertEquals("lab#end#5#${now + 95L * 60_000L}", next?.key)
        assertEquals(ReminderPhase.END, next?.phase)
        assertEquals(95L * 60_000L, next?.delayMs(now))
    }

    @Test
    fun `start and end reminders for the same lead do not shadow each other`() {
        val rules = ReminderRuleSet(leads = listOf(5), endLeads = listOf(5))
        val event = courseWithEnd("same", startOffsetMinutes = 10, endOffsetMinutes = 40)

        val candidates = CourseReminderSchedule.candidatesFor(event, rules)

        assertEquals(2, candidates.size)
        assertEquals(2, candidates.map { it.key }.distinct().size)
        // 课前 5 分钟先到，因此 nextDue 应选它。
        val next = CourseReminderSchedule.nextDue(listOf(event), now, rules, emptySet())
        assertEquals("same#start#5#${now + 5L * 60_000L}", next?.key)
    }

    @Test
    fun `a course without an end time never produces end reminders`() {
        val rules = ReminderRuleSet(leads = listOf(5), endLeads = listOf(5))
        val event = course("noEnd", startOffsetMinutes = 10, section = 1)

        val candidates = CourseReminderSchedule.candidatesFor(event, rules)

        assertEquals(listOf("noEnd#start#5#${now + 5L * 60_000L}"), candidates.map { it.key })
    }

    @Test
    fun `empty end leads disables the end reminder entirely`() {
        val rules = ReminderRuleSet(leads = listOf(5), endLeads = emptyList())
        val event = courseWithEnd("quiet", startOffsetMinutes = 10, endOffsetMinutes = 40)

        val candidates = CourseReminderSchedule.candidatesFor(event, rules)

        assertEquals(listOf("quiet#start#5#${now + 5L * 60_000L}"), candidates.map { it.key })
    }

    @Test
    fun `legacy rules without endLeads decode to the default end reminder`() {
        // 旧版本写入的快照没有 endLeads 字段。
        val legacy = """{"leads":[15],"periodOverrides":{},"examLeads":[]}"""

        val decoded = ReminderRules.decode(legacy)

        assertEquals(listOf(15), decoded?.leads)
        assertEquals(ReminderRuleSet.DEFAULT_END_LEADS, decoded?.endLeads)
    }

    @Test
    fun `more than three end leads are rejected`() {
        val tooMany = ReminderRuleSet(
            leads = listOf(15),
            endLeads = listOf(5, 10, 15, 20),
        )

        assertNull(ReminderRules.normalize(tooMany))
    }
}
