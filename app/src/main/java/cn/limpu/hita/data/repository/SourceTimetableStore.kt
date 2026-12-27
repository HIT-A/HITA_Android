package cn.limpu.hita.data.repository

import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.timetable.TimetableSourceBaselineEntity
import com.google.gson.Gson

/** Called inside the same transaction as import/adoption. Baselines are independent of version retention. */
internal class SourceTimetableStore(private val db: AppDatabase, private val gson: Gson = Gson()) {
    fun state(owner: String, table: String): SourceTimetableState? = db.timetableVersionDao().source(owner, table)?.let(::decode)
    fun decode(source: TimetableSourceBaselineEntity): SourceTimetableState {
        require(source.payload.toByteArray().size <= TimetableVersionStore.MAX_BYTES)
        return requireNotNull(gson.fromJson(source.payload, SourceTimetableState::class.java)).also { state -> require(state.format == 1) }
    }
    fun save(owner: String, table: String, state: SourceTimetableState) {
        val json = gson.toJson(state)
        require(json.toByteArray().size <= TimetableVersionStore.MAX_BYTES) { "课表源数据超过存储容量" }
        db.timetableVersionDao().saveSource(TimetableSourceBaselineEntity(owner, table, json))
    }
    private fun localLessons(table: String, hidden: Boolean = false): Map<String, List<MergeLesson>> {
        val start = requireNotNull(db.timetableDao().getTimetableByIdSync(table)).startTime.time
        return db.eventItemDao().versionClasses(table).filter { it.isTeachingCourse() && (it.hidden != 0) == hidden }
            .groupBy({ it.subjectId }, { it.toMergeLesson(start) })
    }

    /** 升级后可能先打开旧弹窗。只重算涉及已保留课次的旧行，不请求教务或重放已处理的行。 */
    fun recheckPending(
        updates: List<PendingCourseUpdate>, currentOwner: String, ignored: Set<String>,
    ): Map<PendingCourseUpdate, PendingCourseUpdate?> {
        val replacements = mutableMapOf<PendingCourseUpdate, PendingCourseUpdate?>()
        val raw = updates.filter { !it.ownerKey.isNullOrBlank() && it.rows.all { row -> row.sourceFingerprint == null } }
        for ((table, group) in raw.groupBy { it.timetableId }) {
            check(group.all { it.ownerKey == currentOwner }) { "账号已改变，请重新刷新课表" }
            val state = requireNotNull(state(currentOwner, table))
            if (state.retained.isNullOrEmpty() && (state.retained != null || ignored.isEmpty())) continue
            val local by lazy { localLessons(table) }
            val links = state.retained ?: SourceTimetableDiff.restoreRetained(
                state, currentOwner, table, group.first().termId, local, ignored)
            val affected = group.filter { update ->
                links.any { link -> link.courseKey == update.courseKey && update.rows.any {
                    it.beforeLesson == link.source || it.afterLesson == link.local
                } }
            }
            if (affected.isEmpty()) continue
            val hidden = localLessons(table, hidden = true)
            val all = (local.keys + hidden.keys).associateWith { local[it].orEmpty() + hidden[it].orEmpty() }
            val result = SourceTimetableDiff.compareWithLocal(state.copy(retained = links), affected, all, hidden)
            save(currentOwner, table, result.state)
            val fresh = result.updates.associateBy { it.courseKey }
            for (old in affected) {
                val new = fresh[old.courseKey]
                if (new?.rows != old.rows) replacements[old] = new
            }
        }
        return replacements
    }

    fun resolve(
        updates: List<PendingCourseUpdate>, handled: Set<String>, kept: Set<String>, currentOwner: String,
        ignored: Set<String>,
    ) {
        val scoped = updates.filter { !it.ownerKey.isNullOrBlank() && it.rows.any { row -> row.fingerprint in handled } }
        scoped.groupBy { it.ownerKey to it.timetableId }.forEach { (key, group) ->
            val (owner, table) = key
            check(owner == currentOwner) { "账号已改变，请重新刷新课表" }
            val state = requireNotNull(state(owner, table))
            val local = if (kept.isNotEmpty() || state.retained == null && ignored.isNotEmpty()) {
                localLessons(table)
            } else emptyMap()
            val retained = SourceTimetableDiff.restoreRetained(state, owner, table, group.first().termId, local, ignored)
            // 确认时再读一次实际课次。已经编辑或删除的本地课不能记成之前的教务原值。
            val matched = group.flatMap { update ->
                val lessons = local[update.subjectId].orEmpty()
                update.rows.filter { row ->
                    row.fingerprint in kept && !row.unmatchedLocal && row.expectedBefore != null && row.afterLesson != null &&
                        lessons.count { it == row.expectedBefore } == 1 && row.afterLesson !in lessons
                }.map { it.fingerprint }
            }.toSet()
            save(owner, table, SourceTimetableDiff.resolve(state.copy(retained = retained), group, handled, matched))
        }
    }
}
