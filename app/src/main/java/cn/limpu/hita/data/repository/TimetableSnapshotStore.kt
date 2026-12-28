package cn.limpu.hita.data.repository

import android.app.Application
import android.content.Context
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.TimeInDay
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.data.source.preference.isUnverifiedTeachingOwner
import com.google.gson.Gson
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.sql.Timestamp
import java.util.UUID

enum class TimetableSnapshotKind {
    BEFORE_REFRESH,
    IMPORTED,
    BEFORE_RESTORE,
    BEFORE_USER_ADOPT
}

data class TimetableVersionSnapshot(
    val id: String,
    val ownerKey: String,
    val termId: String,
    val createdAtMillis: Long,
    val kind: TimetableSnapshotKind,
    val timetable: SnapshotTimetable,
    val subjects: List<SnapshotSubject>,
    val events: List<SnapshotEvent>,
    val fingerprint: String,
    /** 用户给这一版课表起的备注；旧快照文件没有该字段，Gson 反序列化后为默认空串。 */
    val note: String = "",
) {
    val courseCount: Int
        get() = subjects.size

    val lessonCount: Int
        get() = events.size
}

data class SnapshotTimetable(
    val id: String,
    val name: String,
    val code: String,
    val startMillis: Long,
    val endMillis: Long,
    val createdAtMillis: Long,
    val schedule: List<FollowedTimePeriod>
)

data class SnapshotSubject(
    val id: String,
    val name: String,
    val timetableId: String,
    val type: String,
    val field: String?,
    val selectCategory: String?,
    val nature: String?,
    val credit: Float,
    val school: String?,
    val countInSpa: Boolean,
    val code: String?,
    val key: String?,
    val createdAtMillis: Long,
    val color: Int
)

data class SnapshotEvent(
    val id: String,
    val type: String,
    val source: String,
    val name: String,
    val place: String?,
    val teacher: String?,
    val subjectId: String,
    val timetableId: String,
    val fromMillis: Long,
    val toMillis: Long,
    val fromNumber: Int,
    val lastNumber: Int,
    val createdAtMillis: Long
)

internal class TimetableSnapshotStore(
    context: Context,
    private val database: AppDatabase,
) {
    private data class Payload(
        val version: Int = 1,
        val snapshots: List<TimetableVersionSnapshot>? = null
    )

    private val appContext = context.applicationContext
    private val timetableDao = database.timetableDao()
    private val eventDao = database.eventItemDao()
    private val subjectDao = database.subjectDao()
    private val gson = Gson()
    /**
     * 用户选择的每学期保留条数；与 iOS 的可配置保留策略对齐。未设置时用默认值。
     */
    private val preferences = appContext.getSharedPreferences(SNAPSHOT_PREFS, Context.MODE_PRIVATE)
    private fun retentionLimit(): Int =
        preferences.getInt(KEY_RETENTION, SnapshotRetention.DEFAULT_LIMIT)
            .coerceIn(1, SnapshotRetention.MAX_LIMIT)
    private val directory = File(appContext.filesDir, "timetable_snapshots")
    private val payloadFile = File(directory, "v1.json")
    private val atomicFile = TimetableAtomicFile(payloadFile)
    // Facades constructed by import, recovery and user adoption share the same file lock.
    private val lock get() = TimetableMutationLock.lock

    private class SnapshotDraft(val path: String, val snapshots: MutableList<TimetableVersionSnapshot>)

    internal fun <T> stage(block: () -> T): T = synchronized(lock) {
        check(draft.get() == null) { "Nested timetable snapshot staging" }
        draft.set(SnapshotDraft(payloadFile.canonicalPath, mutableListOf()))
        try {
            block()
        } finally {
            draft.remove()
        }
    }

    internal fun stagedSnapshots(): List<TimetableVersionSnapshot> =
        checkNotNull(draft.get()).also { check(it.path == payloadFile.canonicalPath) }.snapshots.toList()

    internal fun publishCommitted(snapshots: List<TimetableVersionSnapshot>) = synchronized(lock) {
        if (snapshots.isEmpty()) return@synchronized
        val current = payload().snapshots.orEmpty().toMutableList()
        var changed = false
        snapshots.forEach { snapshot ->
            val latest = current.filter { it.ownerKey == snapshot.ownerKey && it.termId == snapshot.termId }
                .maxByOrNull { it.createdAtMillis }
            if (current.none { it.id == snapshot.id } && latest?.fingerprint != snapshot.fingerprint) {
                current += snapshot
                changed = true
            }
        }
        if (changed) {
            val retained = current.groupBy { it.ownerKey to it.termId }.values.flatMap { group ->
                group.sortedByDescending { it.createdAtMillis }.take(retentionLimit())
            }
            persist(Payload(snapshots = retained))
        }
    }

    fun capture(
        ownerKey: String,
        term: TermItem,
        timetable: Timetable,
        kind: TimetableSnapshotKind
    ): TimetableVersionSnapshot? = synchronized(lock) {
        val events = eventDao.getImportedClassEventsOfTimetableSync(timetable.id)
        if (events.isEmpty()) return@synchronized null
        val subjectIds = events.mapTo(hashSetOf()) { it.subjectId }
        val subjects = subjectDao.getSubjectsSync(timetable.id).filter { it.id in subjectIds }
        val snapshotTimetable = timetable.toSnapshot()
        val snapshotSubjects = subjects.map { it.toSnapshot() }
        val snapshotEvents = events.map { it.toSnapshot() }
        val fingerprint = fingerprint(snapshotTimetable, snapshotSubjects, snapshotEvents)
        val activeDraft = draft.get()?.also { check(it.path == payloadFile.canonicalPath) }
        // A before-image is captured from Room even when the snapshot file cannot currently be written.
        val current = activeDraft?.snapshots ?: payload().snapshots.orEmpty()
        val latest = current.filter { it.ownerKey == ownerKey && it.termId == term.id }
            .maxByOrNull { it.createdAtMillis }
        if (latest?.fingerprint == fingerprint) return@synchronized latest

        val snapshot = TimetableVersionSnapshot(
            id = UUID.randomUUID().toString(),
            ownerKey = ownerKey,
            termId = term.id,
            createdAtMillis = System.currentTimeMillis(),
            kind = kind,
            timetable = snapshotTimetable,
            subjects = snapshotSubjects,
            events = snapshotEvents,
            fingerprint = fingerprint
        )
        if (activeDraft != null) activeDraft.snapshots += snapshot else publishCommitted(listOf(snapshot))
        snapshot
    }

    fun hasSnapshots(ownerKey: String, timetableId: String): Boolean = synchronized(lock) {
        payload().snapshots.orEmpty().any { it.ownerKey == ownerKey && it.timetable.id == timetableId }
    }

    fun snapshots(ownerKey: String, termId: String): List<TimetableVersionSnapshot> = synchronized(lock) {
        payload().snapshots.orEmpty().filter { it.ownerKey == ownerKey && it.termId == termId }
            .sortedByDescending { it.createdAtMillis }
    }

    /**
     * 给一条快照写备注。空字符串等价于清除备注。
     *
     * @return 是否命中该账号下属于 [termId] 的快照
     */
    fun setNote(ownerKey: String, termId: String, snapshotId: String, note: String): Boolean = synchronized(lock) {
        mutateSnapshot(ownerKey, termId, snapshotId) { it.copy(note = SnapshotRetention.normalizedNote(note)) }
    }

    /** 删除单条快照；其余快照与其它学期不受影响。 */
    fun delete(ownerKey: String, termId: String, snapshotId: String): Boolean = synchronized(lock) {
        val current = payload()
        val kept = current.snapshots.orEmpty().filterNot {
            it.ownerKey == ownerKey && it.termId == termId && it.id == snapshotId
        }
        if (kept.size == current.snapshots?.size) return@synchronized false
        persist(current.copy(snapshots = kept))
        true
    }

    /**
     * 按保留上限裁剪：超出 [limit] 时只保留该学期最新的若干条。
     *
     * 与 [publishCommitted] 使用同一排序口径（`createdAtMillis` 倒序），避免两处规则漂移。
     */
    /** 保存保留上限；之后裁剪立即按新值执行。 */
    fun setRetentionLimit(limit: Int): Boolean {
        val clamped = limit.coerceIn(1, SnapshotRetention.MAX_LIMIT)
        return preferences.edit().putInt(KEY_RETENTION, clamped).commit()
    }

    fun retentionLimitValue(): Int = retentionLimit()

    fun trim(ownerKey: String, termId: String, limit: Int = retentionLimit()): Int = synchronized(lock) {
        val current = payload()
        val all = current.snapshots.orEmpty()
        val removed = SnapshotRetention.removedCount(all, ownerKey, termId, limit)
        if (removed == 0) return@synchronized 0
        persist(current.copy(snapshots = SnapshotRetention.apply(all, ownerKey, termId, limit)))
        removed
    }

    private fun mutateSnapshot(
        ownerKey: String,
        termId: String,
        snapshotId: String,
        transform: (TimetableVersionSnapshot) -> TimetableVersionSnapshot,
    ): Boolean {
        val current = payload()
        val all = current.snapshots.orEmpty()
        val index = all.indexOfFirst {
            it.ownerKey == ownerKey && it.termId == termId && it.id == snapshotId
        }
        if (index < 0) return false
        val updated = all.toMutableList().also { it[index] = transform(it[index]) }
        persist(current.copy(snapshots = updated))
        return true
    }

    fun restore(
        ownerKey: String,
        snapshotId: String,
        beforeCommit: () -> Unit = {},
    ): TimetableVersionSnapshot = synchronized(lock) {
        val snapshot = payload().snapshots.orEmpty().firstOrNull {
            it.ownerKey == ownerKey && it.id == snapshotId
        } ?: error("课表版本不存在或不属于当前账号")
        TimetableChangeRecovery(
            appContext as Application, database, snapshotStore = this
        ).commit {
            beforeCommit()
            val current = timetableDao.getTimetableByIdSync(snapshot.timetable.id)
            // 快照属于请求人，也不能覆盖后来已确认属于另一账号的目标表。
            val owner = EasPreferenceSource(appContext).teachingOwner.current
            check(!owner.isUnverifiedTeachingOwner() && TimetableChangeStore(appContext as Application).permitsSource(
                database.timetableVersionDao(), snapshot.timetable.id, owner, allowUnbound = true,
            )) { "课表来源已变化，请重新检查" }
            TimetableVersionStore.forApplication(appContext, database).protectPersonalSubjects(
                snapshot.timetable.id, snapshot.subjects.mapTo(hashSetOf()) { it.id })
            val before = eventDao.versionClasses(snapshot.timetable.id).filter { it.isTeachingCourse() }
            val visibility = TeachingVisibilityStore(database)
            visibility.rememberExisting(before)
            val colors = subjectDao.getSubjectsSync(snapshot.timetable.id).associate { it.id to it.color }
            // Retain source profiles: later version restoration must still find personal colors.
            eventDao.deleteCourseFromTimetable(snapshot.timetable.id)
            val restored = snapshot.timetable.toEntity().apply {
                // Source snapshots restore courses, not current local display management.
                if (current != null) {
                    name = current.name
                    groupId = current.groupId
                }
            }
            timetableDao.saveTimetableSync(restored)
            subjectDao.saveSubjectsSync(snapshot.subjects.map { it.toEntity().apply { color = colors[id] ?: color } })
            eventDao.saveEvents(visibility.apply(before, snapshot.events.map { it.toEntity() }, snapshot.timetable.startMillis))
        }
        snapshot
    }

    private fun payload(): Payload {
        val json = atomicFile.readOrNull() ?: return Payload()
        val parsed = gson.fromJson(json, Payload::class.java)
            ?: throw IOException("Invalid timetable snapshot state")
        if (parsed.version != 1 || parsed.snapshots == null) {
            throw IOException("Unsupported timetable snapshot state")
        }
        return parsed.copy(snapshots = requireNotNull(parsed.snapshots))
    }

    private fun persist(payload: Payload) = atomicFile.write(gson.toJson(payload))

    private fun fingerprint(
        timetable: SnapshotTimetable,
        subjects: List<SnapshotSubject>,
        events: List<SnapshotEvent>
    ): String {
        val canonical = buildString {
            append(timetable.startMillis).append('|').append(timetable.endMillis).append('|')
            subjects.sortedBy { it.id }.forEach {
                append(it.id).append('|').append(it.name).append('|').append(it.code).append('|')
            }
            events.sortedWith(compareBy<SnapshotEvent> { it.fromMillis }.thenBy { it.id }).forEach {
                append(it.subjectId).append('|').append(it.fromMillis).append('|').append(it.toMillis)
                    .append('|').append(it.place).append('|').append(it.teacher).append('|')
            }
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun Timetable.toSnapshot() = SnapshotTimetable(
        id = id,
        name = name.orEmpty(),
        code = code.orEmpty(),
        startMillis = startTime.time,
        endMillis = endTime.time,
        createdAtMillis = createdAt.time,
        schedule = scheduleStructure.map {
            FollowedTimePeriod(it.from.hour, it.from.minute, it.to.hour, it.to.minute)
        }
    )

    private fun TermSubject.toSnapshot() = SnapshotSubject(
        id, name, timetableId, type.name, field, selectCategory, nature, credit, school,
        countInSPA, code, key, createdAt.time, color
    )

    private fun EventItem.toSnapshot() = SnapshotEvent(
        id, type.name, source, name, place, teacher, subjectId, timetableId,
        from.time, to.time, fromNumber, lastNumber, createdAt.time
    )

    private fun SnapshotTimetable.toEntity() = Timetable().also {
        it.id = id
        it.name = name
        it.code = code
        it.startTime = Timestamp(startMillis)
        it.endTime = Timestamp(endMillis)
        it.createdAt = Timestamp(createdAtMillis)
        it.scheduleStructure = schedule.map { period ->
            TimePeriodInDay(
                TimeInDay(period.fromHour, period.fromMinute),
                TimeInDay(period.toHour, period.toMinute)
            )
        }
    }

    private fun SnapshotSubject.toEntity() = TermSubject().also {
        it.id = id
        it.name = name
        it.timetableId = timetableId
        it.type = runCatching { TermSubject.TYPE.valueOf(type) }.getOrDefault(TermSubject.TYPE.COM_A)
        it.field = field
        it.selectCategory = selectCategory
        it.nature = nature
        it.credit = credit
        it.school = school
        it.countInSPA = countInSpa
        it.code = code
        it.key = key
        it.createdAt = Timestamp(createdAtMillis)
        it.color = color
    }

    private fun SnapshotEvent.toEntity() = EventItem().also {
        it.id = id
        it.type = runCatching { EventItem.TYPE.valueOf(type) }.getOrDefault(EventItem.TYPE.CLASS)
        it.source = source
        it.name = name
        it.place = place
        it.teacher = teacher
        it.subjectId = subjectId
        it.timetableId = timetableId
        it.from = Timestamp(fromMillis)
        it.to = Timestamp(toMillis)
        it.fromNumber = fromNumber
        it.lastNumber = lastNumber
        it.createdAt = Timestamp(createdAtMillis)
    }

    companion object {
        private val draft = ThreadLocal<SnapshotDraft>()
        private const val SNAPSHOT_PREFS = "timetable_snapshot_prefs"
        private const val KEY_RETENTION = "retention_limit"
    }
}
