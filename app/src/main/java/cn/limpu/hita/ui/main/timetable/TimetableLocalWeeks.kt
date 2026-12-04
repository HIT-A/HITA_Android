package cn.limpu.hita.ui.main.timetable

import cn.limpu.hita.data.model.timetable.DisplayScope
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.WEEK_MILLS
import cn.limpu.hita.ui.main.timetable.views.TimetableOverlapLayout
import cn.limpu.hita.ui.main.timetable.views.TimetableOverlapLayout.PositionedEvent
import java.time.ZoneId

internal data class TimetableLocalCacheKey(val scope: DisplayScope, val ids: List<String>, val owner: String)

internal class TimetableCachedWeek(
    val events: List<EventItem>,
    val cardGroups: List<Pair<PositionedEvent, List<EventItem>?>>,
)

/** One Room revision for a selection. Discarding it also discards its derived weeks. */
internal class TimetableLocalWeeks(val key: TimetableLocalCacheKey, events: List<EventItem>) {
    private val ordered = events.sortedBy { it.from.time }
    private val latestEnds = LongArray(ordered.size).apply {
        var latest = Long.MIN_VALUE
        ordered.forEachIndexed { index, event ->
            latest = maxOf(latest, event.to.time)
            this[index] = latest
        }
    }
    private val weeks = LinkedHashMap<Pair<Long, ZoneId>, TimetableCachedWeek>(24, 0.75f, true)

    // Called by the Compose timetable after the snapshot and time index are built off the UI thread.
    fun week(start: Long, zone: ZoneId): TimetableCachedWeek {
        val weekKey = start to zone
        weeks[weekKey]?.let { return it }
        val end = start + WEEK_MILLS
        val first = firstIndex { latestEnds[it] > start }
        val last = firstIndex { ordered[it].from.time >= end }
        val events = (first until last).mapNotNull { index ->
            ordered[index].takeIf { it.to.time > start }
        }
        val dayOfWeek: (EventItem) -> Int = { TimetableDisplayTime.dayOfWeek(it.from.time, zone) }
        val cards = TimetableOverlapLayout.conflictCards(TimetableOverlapLayout.arrange(events, dayOfWeek), dayOfWeek)
        return TimetableCachedWeek(events, cards).also {
            weeks[weekKey] = it
            if (weeks.size > 24) weeks.remove(weeks.keys.first())
        }
    }

    private inline fun firstIndex(matches: (Int) -> Boolean): Int {
        var low = 0
        var high = ordered.size
        while (low < high) {
            val middle = low + (high - low) / 2
            if (matches(middle)) high = middle else low = middle + 1
        }
        return low
    }
}
