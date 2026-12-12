package cn.limpu.hita.ui.main.timetable.views

import cn.limpu.hita.data.model.timetable.EventItem
import kotlin.math.max

object TimetableOverlapLayout {
    data class PositionedEvent(
        val event: EventItem,
        val columnIndex: Int,
        val overlapCount: Int
    )

    private val eventOrder = compareBy<EventItem>({ it.from.time }, { it.to.time }, { it.id })

    private data class ActiveColumn(
        val columnIndex: Int,
        val endTime: Long
    )

    fun arrange(events: List<EventItem>, dayOfWeek: (EventItem) -> Int = { it.getDow() }): List<PositionedEvent> {
        if (events.isEmpty()) {
            return emptyList()
        }
        val positioned = ArrayList<PositionedEvent>(events.size)
        forEachCluster(events, dayOfWeek) { _, first, cluster, _ ->
            if (cluster == null) positioned.add(PositionedEvent(first, 0, 1))
            else positioned.addAll(positionCluster(cluster))
        }
        return positioned
    }

    /**
     * The week UI needs one card per overlap group, not one column per event. Emit single
     * events without allocating a cluster list. A chain overlaps until its latest end.
     */
    internal fun forEachCluster(
        events: List<EventItem>,
        dayOfWeek: (EventItem) -> Int,
        emit: (day: Int, first: EventItem, cluster: List<EventItem>?, end: Long) -> Unit,
    ) {
        if (events.isEmpty()) return
        val seen = HashSet<String>(events.size)
        val days = sortedMapOf<Int, MutableList<EventItem>>()
        for (event in events) {
            if (seen.add(event.id)) days.getOrPut(dayOfWeek(event)) { ArrayList() }.add(event)
        }
        for ((day, sorted) in days) {
            sorted.sortWith(eventOrder)
            var start = 0
            while (start < sorted.size) {
                val first = sorted[start]
                var end = first.to.time
                var next = start + 1
                while (next < sorted.size && sorted[next].from.time < end) {
                    end = maxOf(end, sorted[next].to.time)
                    next++
                }
                val cluster = if (next == start + 1) null else sorted.subList(start, next).toList()
                emit(day, first, cluster, end)
                start = next
            }
        }
    }

    /**
     * Groups events that are on screen at the same time into one conflict card.
     *
     * 传递合并：凡与簇的并集区间相交的课程都并入同一冲突卡。链式重叠
     * （A叠B、B叠C、A不叠C）也合成一张卡——否则 C 会与冲突卡的并集区间重叠绘制，
     * 两张卡互相压盖。卡内课程点击列表全部可见，不会真正隐藏任何一门。
     */
    fun conflictCards(arranged: List<PositionedEvent>, dayOfWeek: (EventItem) -> Int = { it.getDow() }): List<Pair<PositionedEvent, List<EventItem>?>> {
        val result = mutableListOf<Pair<PositionedEvent, List<EventItem>?>>()
        var index = 0
        while (index < arranged.size) {
            val current = arranged[index]
            if (current.overlapCount <= 1) {
                result += current to null
                index++
                continue
            }
            val cluster = mutableListOf(current)
            val dow = dayOfWeek(current.event)
            var unionEnd = current.event.to.time
            var nextIndex = index + 1
            while (nextIndex < arranged.size) {
                val next = arranged[nextIndex]
                if (dayOfWeek(next.event) != dow || next.event.from.time >= unionEnd) break
                cluster += next
                unionEnd = maxOf(unionEnd, next.event.to.time)
                nextIndex++
            }
            result += if (cluster.size == 1) {
                current to null
            } else {
                current to cluster.map { it.event }
            }
            index = nextIndex
        }
        return result
    }

    private fun positionCluster(events: List<EventItem>): List<PositionedEvent> {
        val positioned = mutableListOf<PositionedEvent>()
        val activeColumns = mutableListOf<ActiveColumn>()
        var maxColumns = 1

        for (event in events) {
            activeColumns.removeAll { it.endTime <= event.from.time }
            val usedColumns = activeColumns.map { it.columnIndex }.toSet()
            var columnIndex = 0
            while (usedColumns.contains(columnIndex)) {
                columnIndex++
            }
            activeColumns.add(ActiveColumn(columnIndex, event.to.time))
            activeColumns.sortBy { it.columnIndex }
            maxColumns = max(maxColumns, activeColumns.size)
            positioned.add(PositionedEvent(event, columnIndex, 1))
        }

        return positioned.map { it.copy(overlapCount = maxColumns) }
    }
}
