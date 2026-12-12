package cn.limpu.hita.ui.main.timetable

import cn.limpu.hita.data.model.timetable.DisplayScope
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.WEEK_MILLS
import cn.limpu.hita.ui.main.timetable.views.TimetableOverlapLayout
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class TimetableLocalCacheKey(val scope: DisplayScope, val ids: List<String>, val owner: String)

internal class TimetableCachedWeek(
    val events: List<EventItem>,
    val cards: List<TimetablePreparedCard>,
    val hasEveningEvents: Boolean,
)

internal data class TimetablePreparedCard(
    val event: EventItem,
    val cluster: List<EventItem>?,
    val key: String,
    val day: Int,
    val startMinute: Int,
    val durationMinutes: Int,
)

internal fun prepareTimetableCards(
    events: List<EventItem>,
    zone: ZoneId?,
): List<TimetablePreparedCard> {
    if (events.isEmpty()) return emptyList()
    val cards = ArrayList<TimetablePreparedCard>(events.size)
    val dayOfWeek: (EventItem) -> Int = { TimetableDisplayTime.dayOfWeek(it.from.time, zone) }
    TimetableOverlapLayout.forEachCluster(events, dayOfWeek) { day, event, cluster, last ->
        val first = event.from.time
        cards += TimetablePreparedCard(
            event = event,
            cluster = cluster,
            key = if (cluster == null) event.id else "conflict_" + cluster.joinToString("_") { it.id },
            day = day,
            startMinute = TimetableDisplayTime.minutes(first, zone),
            durationMinutes = ((last - first) / 60_000L).toInt(),
        )
    }
    return cards
}

/** One Room revision for a selection. Discarding it also discards its derived weeks. */
internal class TimetableLocalWeeks(val key: TimetableLocalCacheKey, events: List<EventItem>) {
    private val ordered = events.sortedBy { it.from.time }
    val unlinkedCourseColors = buildMap<String, Int> {
        ordered.forEach { event ->
            if (event.subjectId.isBlank()) putIfAbsent(event.name, event.color)
        }
    }
    private val latestEnds = LongArray(ordered.size).apply {
        var latest = Long.MIN_VALUE
        ordered.forEachIndexed { index, event ->
            latest = maxOf(latest, event.to.time)
            this[index] = latest
        }
    }
    private val weeks = LinkedHashMap<Pair<Long, ZoneId>, TimetableCachedWeek>(24, 0.75f, true)

    private val preparation = Mutex()

    fun cachedWeek(start: Long, zone: ZoneId): TimetableCachedWeek? =
        synchronized(weeks) { weeks[start to zone] }

    suspend fun week(start: Long, zone: ZoneId): TimetableCachedWeek {
        cachedWeek(start, zone)?.let { return it }
        return withContext(Dispatchers.Default) {
            preparation.withLock {
                cachedWeek(start, zone)?.let { return@withLock it }
                val prepared = prepareWeek(start, zone)
                ensureActive()
                synchronized(weeks) {
                    weeks[start to zone] = prepared
                    if (weeks.size > 24) weeks.remove(weeks.keys.first())
                }
                prepared
            }
        }
    }

    suspend fun prepareAround(start: Long, zone: ZoneId) {
        week(start, zone)
        for (distance in 1L..2L) {
            week(start + distance * WEEK_MILLS, zone)
            week(start - distance * WEEK_MILLS, zone)
        }
    }

    private fun prepareWeek(start: Long, zone: ZoneId): TimetableCachedWeek {
        val end = start + WEEK_MILLS
        val first = firstIndex { latestEnds[it] > start }
        val last = firstIndex { ordered[it].from.time >= end }
        val events = (first until last).mapNotNull { index ->
            ordered[index].takeIf { it.to.time > start }
        }
        val cards = prepareTimetableCards(events, zone)
        val hasEveningEvents = cards.any { card ->
            card.startMinute >= EVENING_HINT_START_MINUTES ||
                card.cluster?.any { TimetableDisplayTime.minutes(it.from.time, zone) >= EVENING_HINT_START_MINUTES } == true
        }
        return TimetableCachedWeek(events, cards, hasEveningEvents)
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
