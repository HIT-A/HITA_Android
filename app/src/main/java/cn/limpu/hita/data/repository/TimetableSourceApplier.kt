package cn.limpu.hita.data.repository

import android.app.Application
import androidx.annotation.WorkerThread
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.data.source.preference.isUnverifiedTeachingOwner
import cn.limpu.hita.data.work.CourseReminderScheduler
import cn.limpu.hita.utils.ColorTools
import cn.limpu.hita.utils.CourseNameUtils
import java.sql.Timestamp
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 课表源数据的用户决策应用层。
 *
 * 职责边界：
 * - [EASRepository] 负责"拉取 → 生成 → 按 [TimetableRefreshMergePolicy] 合并"的自动刷新链路；
 * - 本类负责"用户对挂起数据做出决策后的落库"：采用某门课的源端版本、删除某门课、
 *   或整批采用挂起的源端数据。课程与教务版本在同一个 Room 事务中提交。
 *
 * 与自动刷新解耦：这里只处理用户在课表变更详情里显式确认过的数据。
 */
@Singleton
class TimetableSourceApplier internal constructor(
    application: Application,
    private val easPreferenceSource: EasPreferenceSource,
    private val changeStore: TimetableChangeStore,
    private val timetableMutationLock: TimetableMutationLock,
    private val database: AppDatabase,
    private val onScheduleChanged: (() -> Unit)? = null,
) {
    @Inject constructor(
        application: Application,
        easPreferenceSource: EasPreferenceSource,
        changeStore: TimetableChangeStore,
        timetableMutationLock: TimetableMutationLock,
    ) : this(application, easPreferenceSource, changeStore, timetableMutationLock,
        AppDatabase.getDatabase(application), { CourseReminderScheduler.onTimetableChanged(application) })

    private val appContext = application.applicationContext
    private val eventItemDao = database.eventItemDao()
    private val timetableDao = database.timetableDao()
    private val subjectDao = database.subjectDao()
    private val snapshotStore = TimetableSnapshotStore(appContext, database)
    private val recovery = TimetableChangeRecovery(
        application, database, changeStore, snapshotStore, timetableMutationLock
    )

    /** 采用某门待确认课程的源端版本（源端整门缺失时即删除本地该课）。 */
    fun adoptCourse(termId: String, courseKey: String) {
        commitAndReschedule {
            // 在锁内重读。刷新若已确认该课回归并清掉决策，这里必须放弃删除。
            val item = changeStore.currentState().decisions.firstOrNull {
                it.termId == termId && it.courseKey == courseKey
            } ?: error("待确认项不存在或已处理")
            verifySelectedSource(item.timetableId, null)
            val before = reminderSlots(item.timetableId)
            applyCourseDecision(item)
            changeStore.consumeDecision(termId, courseKey)
            before != reminderSlots(item.timetableId)
        }
    }

    /** 继续保留某门待确认课程：保留本地，并重置观察窗口。 */
    fun dismissCourse(termId: String, courseKey: String) {
        timetableMutationLock.exclusive {
            changeStore.edit {
                changeStore.consumeDecision(termId, courseKey)
                changeStore.resetVeto(termId, courseKey)
            }
        }
    }

    /** 采用整批挂起的源端数据：全量替换当前课表。 */
    fun adoptHeldBatch(expected: TimetableHeldBatch? = null) {
        commitAndReschedule {
            val batch = checkedBatch(expected)
            val before = reminderSlots(batch.timetableId)
            applyHeldBatch(batch)
            if (!batch.ownerKey.isNullOrBlank()) SourceTimetableStore(database).save(batch.ownerKey, batch.timetableId,
                SourceTimetableState(accepted = batch.courses, observed = batch.courses))
            changeStore.consumeHeldBatch()
            before != reminderSlots(batch.timetableId)
        }
    }

    // 整批或整门课写入会重建事件 ID。按课程、时段、节次和数量比较，换教室不必重排。
    private data class ReminderSlot(
        val subjectId: String, val start: Long, val end: Long, val period: Int, val length: Int,
    )

    private fun reminderSlots(table: String) = eventItemDao.versionClasses(table).asSequence()
        .filter { it.isTeachingCourse() }
        .groupingBy { ReminderSlot(it.subjectId, it.from.time, it.to.time, it.fromNumber, it.lastNumber) }
        .eachCount()

    /** 持锁后重新核对，旧弹窗不能采纳或丢弃其他课表、新批次或新账号的数据。 */
    private fun checkedBatch(expected: TimetableHeldBatch?): TimetableHeldBatch {
        val batch = changeStore.currentState().heldBatch ?: error("没有待处理的课表源数据")
        verifySelectedSource(batch.timetableId, batch.ownerKey)
        if (!batch.ownerKey.isNullOrBlank()) {
            check(batch.ownerKey == easPreferenceSource.teachingOwner.current)
        }
        if (expected != null) {
            check(batch.ownerKey == expected.ownerKey && batch.timetableId == expected.timetableId &&
                batch.termId == expected.termId && batch.promptKey() == expected.promptKey())
        }
        return batch
    }

    // 已打开的旧弹窗也必须服从后续手动导入所确认的来源。
    private fun verifySelectedSource(table: String, owner: String?) {
        val current = easPreferenceSource.teachingOwner.current
        check(!current.isUnverifiedTeachingOwner() && (owner.isNullOrBlank() || owner == current) && changeStore.permitsSource(
            database.timetableVersionDao(), table, current, allowUnbound = true,
        )) { "课表来源已变化，请重新检查" }
    }

    /** 保留当前课表：丢弃整批挂起的源端数据，并为缺失课建立 veto 追踪避免反复询问。 */
    fun dismissHeldBatch(expected: TimetableHeldBatch) {
        timetableMutationLock.exclusive {
            changeStore.edit {
                val batch = checkedBatch(expected)
                changeStore.consumeHeldBatch()
                changeStore.trackHeldBatchMissing(
                    batch.termId,
                    batch.unmatchedLocal,
                    System.currentTimeMillis()
                )
            }
        }
    }

    /**
     * 用户对时间/地点/教师/新增课的多选确认。
     * [adopted] 为勾选采纳的指纹；[remember] 为忽略且要求记住的指纹。
     * 所有课表同一事务落库，提交成功后才清除待确认项、记住忽略；失败时两者原样保留可重试。
     */
    fun applyPendingConfirmations(adopted: Set<String>, remember: Collection<String>) {
        commitAndReschedule {
            val state = changeStore.currentState()
            val handled = adopted + remember
            val updates = state.pendingUpdates.filter { update -> update.rows.any { it.fingerprint in handled } }
            if (updates.isNotEmpty()) {
                updates.forEach { verifySelectedSource(it.timetableId, it.ownerKey) }
                val sources = SourceTimetableStore(database)
                val owner = easPreferenceSource.teachingOwner.current
                val ignored = changeStore.ignoredFingerprints()
                val revised = sources.recheckPending(updates, owner, ignored)
                if (revised.isNotEmpty()) {
                    // 旧弹窗的选择不能授权另一组调整。整批留待用户核对，已撤回的变更直接消除。
                    changeStore.recordPendingUpdates(state.pendingUpdates.mapNotNull { revised.getOrDefault(it, it) })
                    return@commitAndReschedule false
                }
                for ((timetableId, group) in updates.groupBy { it.timetableId }) {
                    val selected = group.filter { update -> update.rows.any { it.fingerprint in adopted } }
                    if (selected.isNotEmpty()) applyPendingGroup(timetableId, selected, adopted)
                }
                sources.resolve(updates, handled, remember.toSet() - adopted, owner, ignored)
                changeStore.consumePendingRows(state.pendingRevision, handled)
            }
            val occurrences = updates.filter { !it.ownerKey.isNullOrBlank() }.flatMap { it.rows }
                .filter { it.isOccurrenceChange() }.mapTo(hashSetOf()) { it.fingerprint }
            changeStore.rememberIgnored(remember.filterNot { it in occurrences })
            updates.any { update ->
                update.rows.any { row ->
                    val before = row.expectedBefore
                    val after = row.afterLesson
                    row.fingerprint in adopted && (before?.fromMillis != after?.fromMillis ||
                        before?.toMillis != after?.toMillis || before?.fromNumber != after?.fromNumber ||
                        before?.lastNumber != after?.lastNumber)
                }
            }
        }
    }

    // 只在课表事务成功后唤醒一次提醒链。调度失败不应将已提交的课表更改报告为失败。
    private fun commitAndReschedule(change: () -> Boolean) {
        if (!recovery.commit(change)) return
        try {
            onScheduleChanged?.invoke()
        } catch (error: Exception) {
            cn.limpu.hita.utils.LogUtils.e("Course reminder reschedule failed", error)
        }
    }

    @WorkerThread
    private fun applyPendingGroup(
        timetableId: String,
        updates: List<PendingCourseUpdate>,
        adopted: Set<String>,
    ) {
        val timetable = timetableDao.getTimetableByIdSync(timetableId) ?: return
        TimetableVersionStore.forApplication(appContext as Application, database).protectPersonalSubjects(
            timetable.id, updates.mapTo(hashSetOf()) { it.subjectId })
        val localSubjects = subjectDao.getSubjectsSync(timetable.id).associateBy { it.id }
        var maxTo = timetable.endTime.time
        for (update in updates) {
            if (update.rows.none { it.fingerprint in adopted }) continue
            if (!update.ownerKey.isNullOrBlank()) check(update.ownerKey == easPreferenceSource.teachingOwner.current)
            val currentEvents = eventItemDao.versionClasses(timetable.id)
                .filter { it.isTeachingCourse() && it.subjectId == update.subjectId }
            val currentLessons = currentEvents.map { it.toMergeLesson(timetable.startTime.time) }
            val occurrences = update.rows.any { it.isOccurrenceChange() }
            // 新课分次确认时，提醒里的 local 仍为空，前一次已采纳的课次却已经落库。
            val actual = (update.local ?: update.incoming).copy(subjectId = update.subjectId, lessons = currentLessons)
            val patched = CourseChangeConfirm.applyRows(
                local = if (occurrences) actual else update.local,
                incoming = update.incoming,
                adopted = adopted,
                rows = update.rows,
            ) ?: continue
            val existing = localSubjects[patched.subjectId]
            val subject = existing ?: TermSubject().apply {
                this.id = patched.subjectId
                this.timetableId = timetable.id
                color = ColorTools.colorForName(CourseNameUtils.normalize(patched.name) ?: patched.name)
            }
            if (!occurrences || existing == null) {
                subject.name = patched.name
                subject.timetableId = timetable.id
                if (!patched.code.isNullOrBlank()) subject.code = patched.code
                subjectDao.saveSubjectsSync(listOf(subject))
            }
            val events = if (occurrences) {
                // applyRows 已对事务里的当前快照核对原值和目标重叠。只写入勾选项，
                // 保留同科其他课次的主键、隐藏状态、创建时间和用户自己的课程资料。
                // 旧版提醒也要在写入时核对原课唯一且仍可见。手改会隐藏原课并生成个人副本。
                val originals = currentLessons.indices.groupBy { currentLessons[it] }
                val removed = mutableListOf<String>()
                val changed = update.rows.filter { it.fingerprint in adopted }.mapNotNull { row ->
                    val original = row.expectedBefore?.let { before ->
                        val index = originals[before]?.singleOrNull()
                        check(index != null && currentEvents[index].hidden == 0) {
                            "本地课程已修改，请重新比较后决定"
                        }
                        currentEvents[index]
                    }
                    val replacement = row.afterLesson?.toEventItem(subject.id, timetable.id)
                    if (original != null) {
                        if (replacement == null) removed += original.id else {
                            replacement.id = original.id
                            replacement.createdAt = original.createdAt
                            replacement.hidden = original.hidden
                        }
                    }
                    replacement
                }
                removed.chunked(900).forEach(eventItemDao::deleteEventsInIdsSync)
                changed
            } else {
                eventItemDao.deleteImportedClassesFromSubjectsSync(timetable.id, listOf(subject.id))
                patched.lessons.map { it.toEventItem(subject.id, timetable.id) }
            }
            eventItemDao.saveEvents(events)
            maxTo = maxOf(maxTo, events.maxOfOrNull { it.to.time } ?: 0L)
        }
        timetable.endTime = Timestamp(maxTo)
        timetableDao.saveTimetableSync(timetable)
    }

    @WorkerThread
    private fun applyCourseDecision(item: TimetableDecisionItem) {
        val timetable = timetableDao.getTimetableByIdSync(item.timetableId)
            ?: error("课表不存在")

        TimetableVersionStore.forApplication(appContext as Application, database).protectPersonalSubjects(
            timetable.id, setOf(item.subjectId))
        val incoming = item.incoming
        if (incoming == null) {
            // 用户确认该课真实取消：仅删除教务导入课次，资料保留个人配色
            eventItemDao.deleteImportedClassesFromSubjectsSync(timetable.id, listOf(item.subjectId))
            // Keep the source profile so personal colors survive disappearance and restoration.
            return
        }
        val localSubject = subjectDao.getSubjectsSync(timetable.id)
            .firstOrNull { it.id == item.subjectId }
        val subject = localSubject ?: TermSubject().apply {
            id = incoming.subjectId
            timetableId = timetable.id
            color = ColorTools.colorForName(CourseNameUtils.normalize(incoming.name) ?: incoming.name)
        }
        subject.name = incoming.name
        subject.timetableId = timetable.id
        if (!incoming.code.isNullOrBlank()) subject.code = incoming.code
        eventItemDao.deleteImportedClassesFromSubjectsSync(timetable.id, listOf(subject.id))
        subjectDao.saveSubjectsSync(listOf(subject))
        eventItemDao.saveEvents(
            incoming.lessons.map { it.toEventItem(subject.id, timetable.id) }
        )
        timetable.endTime = Timestamp(
            maxOf(timetable.endTime.time, incoming.lessons.maxOfOrNull { it.toMillis } ?: 0L)
        )
        timetableDao.saveTimetableSync(timetable)
    }

    @WorkerThread
    private fun applyHeldBatch(batch: TimetableHeldBatch) {
        val timetable = timetableDao.getTimetableByIdSync(batch.timetableId)
            ?: error("课表不存在")

        TimetableVersionStore.forApplication(appContext as Application, database).protectPersonalSubjects(
            timetable.id, batch.courses.mapTo(hashSetOf()) { it.subjectId })
        val localSubjects = subjectDao.getSubjectsSync(timetable.id).associateBy { it.id }
        val subjects = batch.courses.map { course ->
            val existing = localSubjects[course.subjectId]
            if (existing != null) {
                existing.name = course.name
                if (!course.code.isNullOrBlank()) existing.code = course.code
                existing
            } else {
                TermSubject().apply {
                    id = course.subjectId
                    name = course.name
                    timetableId = timetable.id
                    code = course.code
                    color = ColorTools.colorForName(
                        CourseNameUtils.normalize(course.name) ?: course.name
                    )
                }
            }
        }
        val events = batch.courses.flatMap { course ->
            course.lessons.map { it.toEventItem(course.subjectId, timetable.id) }
        }
        eventItemDao.deleteCourseFromTimetable(timetable.id)
        subjectDao.saveSubjectsSync(subjects)
        eventItemDao.saveEvents(events)
        timetable.code = batch.timetableCode
        timetable.startTime = Timestamp(batch.startMillis)
        timetable.scheduleStructure = batch.schedule
        timetable.endTime = Timestamp(events.maxOfOrNull { it.to.time } ?: batch.startMillis)
        timetableDao.saveTimetableSync(timetable)
        // 只结清本次整批替换对应的课表，保留同学期其他表的待确认项。
        changeStore.clearReplacedTable(batch)
    }

    private fun MergeLesson.toEventItem(subjectId: String, timetableId: String): EventItem {
        return EventItem().apply {
            type = EventItem.TYPE.CLASS
            source = EventItem.SOURCE_EAS_IMPORT
            name = this@toEventItem.name
            place = this@toEventItem.place
            teacher = this@toEventItem.teacher
            this.subjectId = subjectId
            this.timetableId = timetableId
            from = Timestamp(this@toEventItem.fromMillis)
            to = Timestamp(this@toEventItem.toMillis)
            fromNumber = this@toEventItem.fromNumber
            lastNumber = this@toEventItem.lastNumber
        }
    }
}
