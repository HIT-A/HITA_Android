package cn.limpu.hita.data.repository

import android.app.Application
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.eas.EasQueryScope
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.data.source.preference.hasTeachingIdentity
import cn.limpu.hita.data.source.preference.isUnverifiedTeachingOwner
import cn.limpu.hita.data.source.web.eas.OpenLabLesson
import java.sql.Timestamp
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.Callable
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray

internal fun EASToken.canImportOpenLab(): Boolean =
    campus == EASToken.Campus.WEIHAI && stutype == EASToken.TYPE.UNDERGRAD && isLogin() && hasTeachingIdentity()

internal class OpenLabImportRepository @Inject constructor(
    application: Application,
    private val db: AppDatabase,
    private val mutationLock: TimetableMutationLock,
) {
    private val prefs = EasPreferenceSource(application)
    private val changes by lazy { TimetableChangeStore(application) }
    private val tables = db.timetableDao()
    private val events = db.eventItemDao()
    private val subjects = db.subjectDao()

    data class Account internal constructor(internal val scope: EasQueryScope, internal val owner: String)
    data class Target(val id: String, val name: String, val start: Long, val end: Long)
    data class Platform(val code: String, val title: String)
    enum class Action { ADD, UPDATE, PRESENT, LOCAL_EDIT }
    data class Row(val lesson: OpenLabLesson, val action: Action, val conflict: String?)
    data class Plan internal constructor(
        val target: Target,
        val platform: Platform,
        internal val lessons: List<OpenLabLesson>,
        val rows: List<Row>,
        val skipped: Int,
        internal val writes: List<Write>,
    ) {
        val changed: Int get() = writes.size
    }
    internal data class Write(val oldId: String?, val oldKey: String?, val next: Baseline)
    internal data class Baseline(
        val platform: String, val id: String, val name: String, val place: String,
        val start: Long, val end: Long, val first: Int, val count: Int,
    ) {
        fun matches(event: EventItem): Boolean = event.type == EventItem.TYPE.CLASS && event.hidden == 0 &&
            name == event.name && place == event.place && event.teacher.isNullOrEmpty() &&
            start == event.from.time && end == event.to.time && first == event.fromNumber && count == event.lastNumber

        fun encode(): String = JSONArray(listOf(platform, id, name, place, start, end, first, count)).toString()

        companion object {
            fun decode(key: String?): Baseline {
                val values = JSONArray(requireNotNull(key))
                return Baseline(values.getString(0), values.getString(1), values.getString(2), values.getString(3),
                    values.getLong(4), values.getLong(5), values.getInt(6), values.getInt(7))
            }
        }
    }

    fun account(): Account? = synchronized(prefs.querySessionState.lock) {
        val owner = prefs.teachingOwner.current
        if (!prefs.getEasToken().canImportOpenLab() || owner.isUnverifiedTeachingOwner()) return@synchronized null
        Account(prefs.querySessionState.current(), owner)
    }

    suspend fun targets(account: Account, lessons: List<OpenLabLesson>? = null): List<Target> = transaction(account) {
        val eligible = eligibleTables(account)
        eligible.mapNotNull { table ->
            val target = table.asTarget()
            target.takeIf { lessons == null || lessons.any { within(it, target, eligible) } }
        }
    }

    suspend fun preview(account: Account, target: String, platform: Platform, lessons: List<OpenLabLesson>): Plan =
        transaction(account) { prepare(account, target, platform, lessons) }

    suspend fun apply(account: Account, plan: Plan): Int = transaction(account) {
        val fresh = prepare(account, plan.target.id, plan.platform, plan.lessons)
        check(fresh == plan) { "Experiment preview is stale" }
        if (fresh.writes.isEmpty()) return@transaction 0
        val table = checkNotNull(tables.getTimetableByIdSync(plan.target.id))
        val existing = events.allEventsIncludingHidden(table.id).associateBy { it.id }
        val metadata = subjects.getSubjectsSync(table.id).associateBy { it.id }
        val inserts = ArrayList<EventItem>()
        val updates = ArrayList<EventItem>()
        val subjectWrites = ArrayList<TermSubject>()
        var end = table.endTime.time
        fresh.writes.forEach { write ->
            val old = write.oldId?.let(existing::getValue)
            val subject = if (old == null) TermSubject().apply {
                timetableId = table.id
                field = FIELD
                type = TermSubject.TYPE.TAG
            } else metadata.getValue(old.subjectId)
            subject.name = write.next.name
            subject.key = write.next.encode()
            subjectWrites += subject
            val event = (old ?: EventItem().apply {
                timetableId = table.id
                subjectId = subject.id
                source = SOURCE
            }).apply {
                name = write.next.name
                place = write.next.place
                from = Timestamp(write.next.start)
                to = Timestamp(write.next.end)
                fromNumber = write.next.first
                lastNumber = write.next.count
            }
            if (old == null) inserts += event else updates += event
            end = maxOf(end, write.next.end)
        }
        subjects.saveSubjectsSync(subjectWrites)
        events.addEvents(inserts)
        events.updateEventsSync(updates)
        if (end > table.endTime.time) tables.saveTimetableSync(table.apply { endTime = Timestamp(end) })
        fresh.changed
    }

    private suspend fun <T> transaction(account: Account, action: () -> T): T = withContext(Dispatchers.IO) {
        val operation = currentCoroutineContext()
        synchronized(prefs.querySessionState.lock) {
            mutationLock.exclusive {
                db.runInTransaction(Callable {
                    operation.ensureActive()
                    check(account == this@OpenLabImportRepository.account()) { "Academic account changed" }
                    action()
                })
            }
        }
    }

    private fun eligibleTables(account: Account): List<Timetable> = tables.getTimetablesSync()
        .filter { it.code.orEmpty().matches(TABLE_CODE) && it.startTime.time > 0 && it.endTime.after(it.startTime) }
        .filter { table -> changes.permitsSource(db.timetableVersionDao(), table.id, account.owner, allowUnbound = true) }
        .sortedWith(compareByDescending<Timetable> { it.startTime }.thenByDescending { it.createdAt }.thenBy { it.id })

    private fun prepare(account: Account, id: String, platform: Platform, lessons: List<OpenLabLesson>): Plan {
        require(lessons.size in 1..300)
        val eligible = eligibleTables(account)
        val target = checkNotNull(eligible.firstOrNull { it.id == id }).asTarget()
        val existing = events.allEventsIncludingHidden(id)
        val bySubject = existing.filter { it.type == EventItem.TYPE.CLASS }.groupBy { it.subjectId }
        val tracked = subjects.getSubjectsSync(id).filter { it.field == FIELD }.associateWith { Baseline.decode(it.key) }
        val samePlatform = tracked.filterValues { it.platform == platform.code }
        val otherSubjects = tracked.keys.minus(samePlatform.keys).mapTo(hashSetOf()) { it.id }
        val occupied = existing.filter { it.hidden == 0 && it.type != EventItem.TYPE.TAG }
        val writes = ArrayList<Write>()
        val used = HashSet<String>()
        var skipped = 0
        val pending = ArrayList<Pair<Row, Write?>>()
        lessons.forEach { lesson ->
            if (!within(lesson, target, eligible)) {
                skipped++
                return@forEach
            }
            val title = platform.title
            val name = if (lesson.name.startsWith(title)) lesson.name else "$title · ${lesson.name}"
            val topic = topic(name, title)
            val track = samePlatform.entries.firstOrNull { lesson.id.isNotEmpty() && it.value.id == lesson.id }
                ?: samePlatform.entries.firstOrNull { it.value.start == lesson.start && topic(it.value.name, title) == topic }
            val original = track?.key?.let { bySubject[it.id]?.singleOrNull() }
            if (track != null && (original == null || original.source != SOURCE || !track.value.matches(original) ||
                    !used.add(track.key.id))) {
                pending += Row(lesson, Action.LOCAL_EDIT, null) to null
                return@forEach
            }
            val duplicate = occupied.any { row ->
                row.type == EventItem.TYPE.CLASS && row.id != original?.id && row.subjectId !in otherSubjects &&
                    topic(row.name, title) == topic && (row.from.time == lesson.start ||
                    lesson.first > 0 && row.fromNumber == lesson.first && date(row.from.time) == date(lesson.start))
            } || writes.any { topic(it.next.name, title) == topic && it.next.start == lesson.start }
            val place = buildString {
                append(lesson.lab.ifBlank { lesson.address })
                if (lesson.address.isNotBlank() && lesson.lab.isNotBlank() && lesson.lab != lesson.address) append(" · ${lesson.address}")
                if (lesson.seat.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append("座位 ${lesson.seat}")
                }
            }
            val next = Baseline(platform.code, lesson.id.ifBlank { track?.value?.id.orEmpty() }, name, place,
                lesson.start, lesson.end, lesson.first, lesson.count)
            if (duplicate || track?.value == next) {
                pending += Row(lesson, Action.PRESENT, null) to null
            } else {
                val write = Write(original?.id, track?.key?.key, next)
                writes += write
                pending += Row(lesson, if (original == null) Action.ADD else Action.UPDATE, null) to write
            }
        }
        val replaced = writes.mapNotNullTo(hashSetOf()) { it.oldId }
        val rows = pending.map { (row, write) ->
            if (write == null) row else row.copy(conflict = occupied.firstOrNull {
                it.id !in replaced && it.from.time < write.next.end && it.to.time > write.next.start
            }?.name ?: writes.firstOrNull {
                it !== write && it.next.start < write.next.end && it.next.end > write.next.start
            }?.next?.name)
        }
        return Plan(target, platform, lessons, rows, skipped, writes)
    }

    private fun within(lesson: OpenLabLesson, target: Target, eligible: List<Timetable>): Boolean {
        if (lesson.start < target.start || eligible.any { it.startTime.time in (target.start + 1)..lesson.start }) return false
        if (lesson.end <= target.end) return true
        val week = ChronoUnit.WEEKS.between(date(target.start).with(MONDAY), date(lesson.start).with(MONDAY)) + 1
        return week in 1L..25L && week.toInt() == lesson.week
    }

    private fun Timetable.asTarget() = Target(id, name.orEmpty().ifBlank { code.orEmpty() }, startTime.time, endTime.time)

    private companion object {
        const val FIELD = "OPENLAB_IMPORT_V1"
        const val SOURCE = "OPENLAB_IMPORT"
        val TABLE_CODE = Regex("WEIHAI:[^:]+")
        val MONDAY = TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)
        fun date(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
        fun topic(name: String, title: String) = name.removePrefix(title).trimStart(' ', '·', ':', '：', '-').filterNot(Char::isWhitespace)
    }
}
