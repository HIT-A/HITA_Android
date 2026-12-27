package cn.limpu.hita.data.repository

import cn.limpu.hita.feature.timetable.version.*
import com.google.gson.Gson

data class MissingSourceLesson(val fingerprint: String, val firstSeen: Long, val lastSeen: Long, val observations: Int)
/** 上一次明确保留的课次。每次只存最新教务安排与仍在使用的本地安排。 */
data class RetainedLesson(val courseKey: String, val source: MergeLesson, val local: MergeLesson)

data class SourceTimetableState(
    val format: Int = 1,
    val accepted: List<MergeCourse>,
    val observed: List<MergeCourse>,
    val missing: List<MissingSourceLesson> = emptyList(),
    val courseKeys: Map<String, String>? = null,
    val retained: List<RetainedLesson>? = emptyList(), // 旧版 JSON 缺少此字段
)
data class SourceTimetableEvaluation(val state: SourceTimetableState, val updates: List<PendingCourseUpdate>)

/** Source-to-source comparison. Local user edits never participate in detection. */
object SourceTimetableDiff {
    private val gson = Gson()
    fun evaluate(
        state: SourceTimetableState?, incoming: List<MergeCourse>, now: Long,
        owner: String, timetableId: String, termId: String,
    ): SourceTimetableEvaluation {
        if (state == null) return SourceTimetableEvaluation(SourceTimetableState(accepted = incoming, observed = incoming,
            courseKeys = incoming.associate { it.subjectId to courseKey(it, incoming) }), emptyList())
        // Retain identity when metadata later supplies a course code. UUIDs rebuilt by a source
        // can still match through a unique code; two distinct teaching units must stay separate.
        val keys = state.courseKeys.orEmpty().toMutableMap()
        state.accepted.forEach { keys.putIfAbsent(it.subjectId, courseKey(it, state.accepted)) }
        incoming.forEach { course -> keys.getOrPut(course.subjectId) {
            val code = course.code?.trim().orEmpty()
            val match = state.accepted.singleOrNull { code.isNotEmpty() && it.code?.trim() == code }
                ?.takeIf { incoming.count { it.code?.trim() == code } == 1 }
            match?.let { keys.getValue(it.subjectId) } ?: courseKey(course, incoming)
        } }
        val before = lessons(state.accepted, keys)
        val after = lessons(incoming, keys)
        val changes = TimetableVersionDiff.compare(before, after).changes
        val oldMissing = state.missing.associateBy { it.fingerprint }
        val missing = mutableListOf<MissingSourceLesson>()
        val updates = mutableListOf<PendingCourseUpdate>()
        val corrections = mutableMapOf<Pair<String, MergeLesson>, MergeLesson>()
        changes.groupBy { checkNotNull(it.before ?: it.after).courseKey }.forEach { (key, group) ->
            val old = state.accepted.firstOrNull { keys[it.subjectId] == key }
            val next = incoming.firstOrNull { keys[it.subjectId] == key } ?: requireNotNull(old).copy(lessons = emptyList())
            val occurrences = mutableMapOf<String, Int>()
            val rows = group.mapNotNull { change ->
                val a = change.before?.toMerge()
                val b = change.after?.toMerge()
                val kind = when (change.kind) {
                    VersionChangeKind.MOVED -> PendingChangeKind.LESSON_MOVED
                    VersionChangeKind.ADDED -> PendingChangeKind.LESSON_ADDED
                    VersionChangeKind.REMOVED -> PendingChangeKind.LESSON_REMOVED
                    VersionChangeKind.DETAILS -> PendingChangeKind.LESSON_DETAILS
                }
                // 仅在教务对比中忽略显示等价的派生数据，历史版本比较仍逐字段核对。
                if (kind == PendingChangeKind.LESSON_DETAILS && a != null && b != null &&
                    a.sameArrangement(b)) {
                    // 修正教务基线（不写本地课表）。否则旧周次为 0 时，下一次同周调课会被拆成增课和缺课。
                    if (old?.lessons?.count { it == a } == 1 && next.lessons.count { it == b } == 1) {
                        corrections[key to a] = b
                    }
                    return@mapNotNull null
                }
                val occurrenceKey = gson.toJson(listOf(kind, a, b))
                val index = occurrences.getOrDefault(occurrenceKey, 0)
                occurrences[occurrenceKey] = index + 1
                val fingerprint = CourseChangeConfirm.fingerprint("$owner|$timetableId|$termId|$key", kind,
                    index.toString(), a?.let(gson::toJson).orEmpty(), b?.let(gson::toJson).orEmpty())
                if (kind == PendingChangeKind.LESSON_REMOVED) {
                    val previous = oldMissing[fingerprint]
                    val record = if (previous == null) MissingSourceLesson(fingerprint, now, now, 1)
                        else previous.copy(lastSeen = now, observations = previous.observations + if (now > previous.lastSeen) 1 else 0)
                    missing += record
                    if (record.observations < TimetableRefreshMergePolicy.DECISION_OBSERVATIONS ||
                        now - record.firstSeen < TimetableRefreshMergePolicy.DECISION_WINDOW_MILLIS) return@mapNotNull null
                }
                PendingChangeRow(fingerprint, key, next.name, kind, index.toString(), 0,
                    b?.fromNumber ?: a?.fromNumber ?: 0, b?.lastNumber ?: a?.lastNumber ?: 0,
                    a?.let(gson::toJson).orEmpty(), b?.let(gson::toJson).orEmpty(), a, b)
            }
            if (rows.isNotEmpty()) updates += PendingCourseUpdate(termId, timetableId, key,
                old?.subjectId ?: next.subjectId, next.name, old == null, old, next, rows, owner)
        }
        val observed = state.copy(observed = incoming, missing = missing, courseKeys = keys)
        if (corrections.isEmpty()) return SourceTimetableEvaluation(observed, updates)
        val corrected = observed.copy(
            accepted = state.accepted.map { course ->
                val key = keys.getValue(course.subjectId)
                course.copy(lessons = course.lessons.map { corrections[key to it] ?: it })
            },
            retained = state.retained?.map { link ->
                corrections[link.courseKey to link.source]?.let { link.copy(source = it) } ?: link
            },
        )
        return SourceTimetableEvaluation(corrected, updates)
    }

    /** 先比较两次教务记录，再为已明确保留的课次生成本地操作。只读检查不写本地课程。 */
    internal fun compareForImport(
        state: SourceTimetableState?, incoming: List<MergeCourse>, now: Long,
        owner: String, table: String, term: String, local: List<MergeCourse>, ignored: Set<String>,
    ): SourceTimetableEvaluation {
        if (state == null) return evaluate(null, incoming, now, owner, table, term)
        val bySubject = local.associate { it.subjectId to it.lessons }
        val retained = restoreRetained(state, owner, table, term, bySubject, ignored)
        val result = evaluate(state.copy(retained = retained), incoming, now, owner, table, term)
        return compareWithLocal(result.state, result.updates, bySubject)
    }

    /** 首次处理旧提醒也走同一套转换；只使用当时已确认的差异，不增加缺课观察次数。 */
    internal fun compareWithLocal(
        state: SourceTimetableState, changes: List<PendingCourseUpdate>,
        bySubject: Map<String, List<MergeLesson>>,
    ): SourceTimetableEvaluation {
        val matches = state.retained.orEmpty().groupBy { it.courseKey }
        val aligned = mutableSetOf<String>()
        val pending = changes.mapNotNull { update ->
            val actual = bySubject[update.subjectId].orEmpty()
            val previous = update.local?.lessons.orEmpty()
            val next = update.incoming.lessons
            // 即使旧版已经清除了忽略记录，整门课的内容和数量都相同就不需要再提醒。
            // 只处理调课和详情，不跳过缺课的观察期，也不推断增删课次。
            if (previous.size == next.size && update.rows.all { it.beforeLesson != null && it.afterLesson != null } &&
                sameLessons(actual, next)) {
                update.rows.mapTo(aligned) { it.fingerprint }
                return@mapNotNull null
            }
            // 不按相近时间猜测。手动编辑、删除、同课重复课次都不能借用另一次保留。
            val links = matches[update.courseKey].orEmpty()
            val verified = links.filter { link ->
                previous.count { it == link.source } == 1 && link.local !in previous &&
                    actual.count { it == link.local } == 1 && link.source !in actual &&
                    links.count { it.local == link.local || it.source == link.source } == 1
            }.associate { it.source to it.local }
            // 原来保留了周三、拒绝周五。若周五仍在且周三重新出现，周三已经有了，
            // 用户实际缺少的是周五。只在来源和本地都能唯一匹配时改写目标。
            val returned = verified.filter { (source, kept) ->
                next.count { it == source } == 1 && next.count { it == kept } == 1
            }.entries.associate { (source, kept) -> kept to source }
            // 同周有多次调课时，教务差异可能把撤回拆为“加回原课”和“缺少新课”。
            // 原课本就在本地。先保留缺课观察期，待删除确认后同时结清两条教务差异。
            val reversions = mutableSetOf<String>()
            val combined = mutableMapOf<String, PendingChangeRow>()
            for ((source, kept) in verified) {
                if (source in next || next.count { it == kept } != 1) continue
                val added = update.rows.singleOrNull { it.beforeLesson == null && it.afterLesson == kept } ?: continue
                val removed = update.rows.singleOrNull { it.beforeLesson == source }
                val changed = removed?.afterLesson
                if (changed != null) {
                    // “周三加回”和“周五换教室”只能一起处理。本地已有周三，实际只需新增换过教室的周五。
                    if (changed !in actual && next.count { it == changed } == 1) {
                        combined[added.fingerprint] = added.copy(
                            afterLesson = changed, after = removed.after, fromNumber = changed.fromNumber,
                            lastNumber = changed.lastNumber, sourceBeforeLesson = source, sourceAfterLesson = kept,
                            fingerprint = added.fingerprint + "\u001f" + removed.fingerprint,
                            sourceFingerprint = added.fingerprint,
                        )
                        reversions += removed.fingerprint
                    }
                    continue
                }
                reversions += added.fingerprint
                if (removed != null) {
                    reversions += removed.fingerprint
                    aligned += added.fingerprint
                    aligned += removed.fingerprint
                }
            }
            val localByContent = actual.groupBy { it.contentKey() }
            val oldCounts = previous.groupingBy { it.contentKey() }.eachCount()
            val nextCounts = next.groupingBy { it.contentKey() }.eachCount()
            val rows = update.rows.mapNotNull row@{ row ->
                if (row.fingerprint in reversions) return@row null
                combined[row.fingerprint]?.let { return@row it }
                val before = row.beforeLesson
                val after = row.afterLesson
                val kept = before?.let(verified::get)
                if (kept != null && after != null && after.sameArrangement(kept) &&
                    nextCounts[kept.contentKey()] == 1 && localByContent[kept.contentKey()]?.size == 1) {
                    aligned += row.fingerprint
                    return@row null
                }
                val restored = after?.let(returned::get)
                if (kept == null && restored == null) {
                    // 一门课中的部分调整已撤回或本地已一致。只结清唯一对应的课次，
                    // 不用一个本地副本去抵消两条变更，也不把新增或缺课当成撤回。
                    if (before != null && after != null && before.contentKey() !in localByContent &&
                        oldCounts[before.contentKey()] == 1 && after.contentKey() !in oldCounts &&
                        nextCounts[after.contentKey()] == 1 &&
                        localByContent[after.contentKey()]?.singleOrNull()?.sameArrangement(after) == true &&
                        links.none { it.source == before || it.local == after }) {
                        aligned += row.fingerprint
                        return@row null
                    }
                    return@row row
                }
                val localBefore = kept ?: before
                val localAfter = restored ?: after
                if ((kept != null && kept in next) ||
                    (localAfter != null && (localAfter in actual || next.count { it == localAfter } != 1))) {
                    return@row row.copy(localConflict = true)
                }
                val kind = when {
                    localBefore == null -> PendingChangeKind.LESSON_ADDED
                    localAfter == null -> PendingChangeKind.LESSON_REMOVED
                    localBefore.fromMillis != localAfter.fromMillis || localBefore.toMillis != localAfter.toMillis ->
                        PendingChangeKind.LESSON_MOVED
                    else -> PendingChangeKind.LESSON_DETAILS
                }
                val from = localBefore?.let(gson::toJson).orEmpty()
                val to = localAfter?.let(gson::toJson).orEmpty()
                val slot = requireNotNull(localAfter ?: localBefore)
                row.copy(beforeLesson = localBefore, before = from, afterLesson = localAfter, after = to, kind = kind,
                    fromNumber = slot.fromNumber, lastNumber = slot.lastNumber,
                    localConflict = restored != null,
                    sourceBeforeLesson = before.takeIf { kept != null },
                    sourceAfterLesson = after.takeIf { restored != null }, sourceFingerprint = row.fingerprint,
                    fingerprint = row.fingerprint + "\u001f" + from + if (restored != null) "\u001f" + to else "")
            }
            val checked = rows.map { row ->
                val before = row.beforeLesson
                val after = row.afterLesson
                val linked = row.sourceBeforeLesson != null || row.sourceAfterLesson != null
                val candidate = before?.let { localByContent[it.contentKey()]?.singleOrNull() }
                // 本地周次由学期起点推导。节次若已手改，不能借“时间相同”替用户改回去。
                val matched = candidate?.takeIf { local ->
                    local == before || !linked && (local.samePeriod(before) ||
                        before.fromNumber == 0 && after != null && local.sameClock(after) && local.samePeriod(after))
                }
                val unmatched = before != null && (matched == null ||
                    !linked && oldCounts[before.contentKey()] != 1)
                // 只看本次操作会写入的时段，不能因同科其他周有手改就禁止整门课批量选择。
                val occupants = if (after == null) emptyList() else actual.filter { it != matched && it.sameClock(after) }
                val blocked = after != null && occupants.isNotEmpty() && matched?.sameClock(after) != true &&
                    occupants.size >= next.count { it.sameClock(after) } &&
                    rows.none { it.beforeLesson != null && it.beforeLesson in occupants && it.afterLesson?.sameClock(after) != true }
                val conflict = row.localConflict == true || row.sourceAfterLesson != null || unmatched ||
                    occupants.isNotEmpty() || after != null && nextCounts[after.contentKey()] != 1
                row.copy(localConflict = conflict, unmatchedLocal = unmatched, blockedTarget = blocked,
                    matchedLocal = matched?.takeUnless { it == before })
            }
            update.copy(rows = checked, localChanged = checked.any { it.localConflict == true })
                .takeIf { checked.isNotEmpty() }
        }
        val advanced = if (aligned.isEmpty()) state else resolve(state, changes, aligned)
        return SourceTimetableEvaluation(advanced, pending)
    }

    private val spacing = Regex("[\\s\\p{Z}]+")
    private fun String.normalized() = trim().replace(spacing, " ")
    private fun MergeLesson.contentKey(includePeriod: Boolean = false) = copy(
        name = name.normalized(), place = place.normalized(), teacher = teacher.normalized(),
        fromNumber = if (includePeriod) fromNumber else 0, lastNumber = if (includePeriod) lastNumber else 0,
        weekOfTerm = 0,
    )
    private fun MergeLesson.sameClock(other: MergeLesson) = fromMillis == other.fromMillis && toMillis == other.toMillis
    private fun MergeLesson.samePeriod(other: MergeLesson) = fromNumber == other.fromNumber && lastNumber == other.lastNumber
    // 周次可从日期推导，节次还用于按节编辑。两边都有明确节次时，真实节次变化仍须展示。
    private fun MergeLesson.sameArrangement(other: MergeLesson) =
        contentKey() == other.contentKey() && (samePeriod(other) || fromNumber <= 0 || other.fromNumber <= 0 ||
            lastNumber <= 0 || other.lastNumber <= 0)

    private fun sameLessons(a: List<MergeLesson>, b: List<MergeLesson>) =
        a.size == b.size && a.groupingBy { it.contentKey(true) }.eachCount() == b.groupingBy { it.contentKey(true) }.eachCount()

    // 旧版可能先处理已有提醒，也可能先刷新。两个入口都只接受账号、课表、学期和课次完全匹配的忽略记录。
    internal fun restoreRetained(
        state: SourceTimetableState, owner: String, table: String, term: String,
        local: Map<String, List<MergeLesson>>, ignored: Set<String>,
    ): List<RetainedLesson> {
        state.retained?.let { return it }
        if (ignored.isEmpty()) return emptyList()
        val courses = state.accepted.map { it.copy(lessons = local[it.subjectId].orEmpty()) }
        val prior = state.copy(accepted = courses, missing = emptyList())
        val previous = evaluate(prior, state.accepted, 0L, owner, table, term)
        return previous.updates.flatMap { update ->
            update.rows.filter { it.fingerprint in ignored }.mapNotNull { it.retention() }
        }
    }

    private fun PendingChangeRow.retention(): RetainedLesson? {
        val local = expectedBefore ?: return null
        val source = afterLesson ?: return null
        return RetainedLesson(courseKey, source, local)
    }

    /** Applying or explicitly ignoring a proposal advances only those source occurrences. */
    fun resolve(
        state: SourceTimetableState, updates: List<PendingCourseUpdate>, handled: Set<String>,
        kept: Set<String> = emptySet(),
    ): SourceTimetableState {
        val accepted = state.accepted.toMutableList()
        val retained = state.retained.orEmpty().toMutableList()
        updates.forEach { update ->
            val rows = update.rows.filter { it.fingerprint in handled && it.isOccurrenceChange() }
            if (rows.isEmpty()) return@forEach
            val index = accepted.indexOfFirst { (state.courseKeys.orEmpty()[it.subjectId] ?: courseKey(it, accepted)) == update.courseKey }
            val current = accepted.getOrNull(index)
            val sourceRows = rows.flatMap { row ->
                val source = row.sourceBeforeLesson ?: row.beforeLesson
                retained.removeAll {
                    it.courseKey == update.courseKey && (it.source == source ||
                        (row.sourceAfterLesson != null && it.local == row.sourceAfterLesson && it.source == row.afterLesson))
                }
                val raw = row.copy(beforeLesson = source, afterLesson = row.sourceAfterLesson ?: row.afterLesson,
                    sourceBeforeLesson = null, sourceAfterLesson = null, localConflict = null,
                    unmatchedLocal = false, blockedTarget = false, matchedLocal = null)
                if (row.beforeLesson == null && source != null && row.sourceAfterLesson != null) {
                    // 本地一条新增对应两条教务变化，必须同时结清，不能只记住其中一条。
                    listOf(raw.copy(beforeLesson = null), raw.copy(afterLesson = row.afterLesson))
                } else listOf(raw)
            }
            val patched = CourseChangeConfirm.applyRows(current, update.incoming, handled, sourceRows)
            rows.filter { it.fingerprint in kept }.mapNotNullTo(retained) { it.retention() }
            if (index >= 0) accepted.removeAt(index)
            if (patched != null && patched.lessons.isNotEmpty()) accepted += patched
        }
        val resolved = updates.flatMap { it.rows }.filter { it.fingerprint in handled }
            .mapTo(hashSetOf()) { it.sourceFingerprint ?: it.fingerprint }
        return state.copy(accepted = accepted, retained = retained, missing = state.missing.filterNot { it.fingerprint in resolved })
    }

    private fun courseKey(course: MergeCourse, courses: List<MergeCourse>): String {
        val code = course.code?.trim().orEmpty()
        return if (code.isNotEmpty() && courses.count { it.code?.trim() == code } == 1) "code:$code"
            else "subject:${course.subjectId}"
    }
    private fun lessons(courses: List<MergeCourse>, keys: Map<String, String>) = courses.flatMap { course ->
        course.lessons.map { lesson -> VersionLesson("", keys.getValue(course.subjectId), lesson.name, "EAS_IMPORT",
            lesson.fromMillis, lesson.toMillis, lesson.place, lesson.teacher, lesson.fromNumber, lesson.lastNumber, lesson.weekOfTerm) }
    }.sortedWith(compareBy({ it.courseKey }, { it.start }, { it.end }, { it.place }, { it.teacher }))
    private fun VersionLesson.toMerge() = MergeLesson(name, place, teacher, start, end, period, length, week)
}

fun PendingChangeRow.isOccurrenceChange() = kind in setOf(PendingChangeKind.LESSON_MOVED,
    PendingChangeKind.LESSON_ADDED, PendingChangeKind.LESSON_REMOVED, PendingChangeKind.LESSON_DETAILS)
