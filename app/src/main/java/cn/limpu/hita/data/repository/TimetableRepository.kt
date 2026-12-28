package cn.limpu.hita.data.repository

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.WorkerThread
import javax.inject.Inject
import androidx.core.content.ContextCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.limpu.component.data.DataState
import com.limpu.component.data.MTransformations
import cn.limpu.hita.R
import cn.limpu.hita.utils.LogUtils
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.source.dao.TimetableEventRow
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogItem
import cn.limpu.hita.data.model.timetable.DisplayScope
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.SubjectColor
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.model.timetable.TimetableGroupEntity
import cn.limpu.hita.data.repository.today.TodayReadState
import cn.limpu.hita.data.repository.today.asTodayReadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.CancellationException
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.data.source.preference.isUnverifiedTeachingOwner
import cn.limpu.hita.data.source.preference.TimetablePreferenceSource
import cn.limpu.hita.data.model.timetable.WEEK_MILLS
import cn.limpu.hita.utils.TimeTools
import cn.limpu.hita.utils.ColorTools
import java.lang.NumberFormatException
import java.util.*
import java.util.concurrent.Executors
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

import net.fortuna.ical4j.model.component.VAlarm

import net.fortuna.ical4j.model.component.VEvent

import net.fortuna.ical4j.data.CalendarOutputter

import net.fortuna.ical4j.model.Dur

import net.fortuna.ical4j.util.UidGenerator

import net.fortuna.ical4j.model.DateTime

import net.fortuna.ical4j.model.property.*
import net.fortuna.ical4j.data.CalendarBuilder
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream

/** Compatibility boundary for callers that do not receive repositories from Hilt. */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface DisplayScopeSelectionEntryPoint {
    fun displayScopeSelector(): DisplayScopeSelector
}

internal class ApplicationDisplayScopeSelector(private val application: Application) : DisplayScopeSelector {
    override fun select(scope: DisplayScope) {
        EntryPointAccessors.fromApplication(application, DisplayScopeSelectionEntryPoint::class.java)
            .displayScopeSelector().select(scope)
    }
}

class TimetableRepository @Inject internal constructor(
    val application: Application,
    private val database: AppDatabase,
    private val displayScopeSelector: DisplayScopeSelector,
) : TimetableWriteStore {
    // Legacy callers construct this repository directly. Resolve only when a selection is made,
    // so read-only callers do not initialize the coordinator or its resolver.
    constructor(application: Application) : this(
        application,
        AppDatabase.getDatabase(application),
        ApplicationDisplayScopeSelector(application),
    )

    /** 课表编辑历史：删除写入可恢复记录，恢复时按历史行回放。 */
    private val editHistoryStore = EventEditHistoryStore(
        eventDao = database.eventItemDao(),
        historyDao = database.eventEditHistoryDao(),
    )

    companion object {
        private const val EXAM_REMINDER_DAYS = 30
        /** 新建空表的默认学期长度，与常见 20 周教学周一致。 */
        private const val DEFAULT_TERM_WEEKS = 20
    }

    private val manualEventFallbackColor by lazy {
        ContextCompat.getColor(application, R.color.subject8)
    }
    private val executor = Executors.newSingleThreadExecutor()
    private val timetableMutationLock = TimetableMutationLock()
    private val handler = Handler(Looper.getMainLooper())
    private val eventItemDao = database.eventItemDao()
    private val timetableDao = database.timetableDao()
    private val timetableGroupDao = database.timetableGroupDao()
    private val subjectDao = database.subjectDao()
    private val easPreferenceSource by lazy {
        EasPreferenceSource(application.applicationContext)
    }
    private val timetableChanges by lazy { TimetableChangeStore(application) }
    private val followedTeachingSectionStore by lazy {
        FollowedTeachingSectionStore(application.applicationContext)
    }
    private val courseSelectionDraftStore by lazy {
        CourseSelectionDraftStore(application.applicationContext)
    }

    /**
     * 获取[from,to)内的事件
     */
    fun getEventsDuring(from: Long, to: Long): LiveData<List<EventItem>> {
        return MTransformations.map(eventItemDao.getEventsDuring(from, to), ::dedupeDisplayEvents)
    }

    /** 显示目标过滤版：今日时间线使用。空集合返回空列表。 */
    fun getEventsDuring(from: Long, to: Long, timetableIds: List<String>): LiveData<List<EventItem>> {
        if (timetableIds.isEmpty()) return MutableLiveData(emptyList())
        return MTransformations.map(
            eventItemDao.getEventsDuringForTimetables(from, to, timetableIds), ::dedupeDisplayEvents)
    }

    /** Recollect to retry. A query failure never becomes a successfully read empty list. */
    fun observeTimelineWindow(
        from: Long,
        to: Long,
        timetableIds: List<String>,
        includeAllExams: Boolean = false,
    ): Flow<TodayReadState<List<EventItem>>> = flow {
        require(from < to)
        if (timetableIds.isEmpty()) emit(emptyList())
        else emitAll(if (includeAllExams) eventItemDao.observeAgendaAndExamsForTimetables(from, to, timetableIds)
            else eventItemDao.observeEventsOverlappingForTimetables(from, to, timetableIds))
    }.asTodayReadState().combine(flow { emitAll(easPreferenceSource.querySessionState.changes) }) { state, _ ->
        // Account changes reproject the raw snapshot without another SQL query. Retained data
        // must also be filtered again, so a failed read cannot retain another owner's courses.
        when (state) {
            TodayReadState.Loading -> TodayReadState.Loading
            is TodayReadState.Ready -> TodayReadState.Ready(dedupeDisplayEvents(state.value))
            is TodayReadState.Failed -> TodayReadState.Failed(state.retained?.let(::dedupeDisplayEvents), state.failure)
        }
    }.catch { failure ->
        if (failure is CancellationException) throw failure
        emit(TodayReadState.Failed(null, failure))
    }

    /**
     * 获取[from,...)内的至多limit个事件
     */
    fun getEventsAfter(from: Long,limit:Int): LiveData<List<EventItem>> {
        return MTransformations.map(eventItemDao.getEventsAfter(from, limit * 3)) { events ->
            dedupeDisplayEvents(events).sortedBy { it.from.time }.take(limit)
        }
    }

    /** 显示目标过滤版：时间线「本周后续」使用。 */
    fun getEventsAfter(from: Long, limit: Int, timetableIds: List<String>): LiveData<List<EventItem>> {
        if (timetableIds.isEmpty()) return MutableLiveData(emptyList())
        return MTransformations.map(eventItemDao.getEventsAfterForTimetables(from, limit * 3, timetableIds)) { events ->
            dedupeDisplayEvents(events).sortedBy { it.from.time }.take(limit)
        }
    }

    fun getUpcomingExamsWithinReminderWindow(from: Long): LiveData<List<EventItem>> {
        return eventItemDao.getExamsDuring(from, from + EXAM_REMINDER_DAYS * 24L * 60L * 60L * 1000L)
    }

    fun getUpcomingExamsWithinReminderWindow(from: Long, timetableIds: List<String>): LiveData<List<EventItem>> {
        if (timetableIds.isEmpty()) return MutableLiveData(emptyList())
        return eventItemDao.getExamsDuringForTimetables(
            from, from + EXAM_REMINDER_DAYS * 24L * 60L * 60L * 1000L, timetableIds)
    }

    @WorkerThread
    fun getUpcomingExamsWithinReminderWindowSync(from: Long, timetableIds: List<String>): List<EventItem> {
        if (timetableIds.isEmpty()) return emptyList()
        return eventItemDao.getExamsDuringForTimetablesSync(
            from, from + EXAM_REMINDER_DAYS * 24L * 60L * 60L * 1000L, timetableIds)
    }

    @WorkerThread
    fun getUpcomingExamsWithinReminderWindowSync(from: Long): List<EventItem> {
        return eventItemDao.getExamsDuringSync(
            from,
            from + EXAM_REMINDER_DAYS * 24L * 60L * 60L * 1000L
        )
    }


    /**
     * 获取今日事件
     */
    @WorkerThread
    fun getTodayEventsSync(): List<EventItem> {
        val (from, to) = todayWindow()
        return dedupeDisplayEvents(eventItemDao.getEventsDuringSync(from, to))
            .sortedBy { it.from.time }
    }

    /** 显示目标过滤版今日事件：桌面小组件使用。 */
    @WorkerThread
    fun getTodayEventsSync(timetableIds: List<String>): List<EventItem> {
        if (timetableIds.isEmpty()) return emptyList()
        val (from, to) = todayWindow()
        return dedupeDisplayEvents(eventItemDao.getEventsDuringForTimetablesSync(from, to, timetableIds))
            .sortedBy { it.from.time }
    }

    /**
     * 今天 00:00:00.000 到明天 00:00:00.000（设备本地时区）。
     *
     * 必须清掉秒/毫秒：只归零时分会让区间起点落在 00:00:00.345 之类的时刻，
     * 从而把恰好 00:00 开始的事件（跨天事件、全天事件、手填 0 点）排除在「今天」之外。
     */
    private fun todayWindow(): Pair<Long, Long> {
        val start = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val from = start.timeInMillis
        start.add(Calendar.DATE, 1)
        return from to start.timeInMillis
    }

    @WorkerThread
    fun getUpcomingEventsSync(from: Long, to: Long): List<EventItem> {
        return dedupeDisplayEvents(eventItemDao.getEventsDuringSync(from, to))
            .sortedBy { it.from.time }
    }

    /** 显示目标过滤版：课程提醒 Worker 使用。 */
    @WorkerThread
    fun getUpcomingEventsSync(from: Long, to: Long, timetableIds: List<String>): List<EventItem> {
        if (timetableIds.isEmpty()) return emptyList()
        return dedupeDisplayEvents(eventItemDao.getEventsDuringForTimetablesSync(from, to, timetableIds))
            .sortedBy { it.from.time }
    }

    @WorkerThread
    fun getTodayEventsWithUpcomingExamSync(): List<EventItem> {
        return appendUpcomingExam(getTodayEventsSync(), System.currentTimeMillis())
    }

    fun appendUpcomingExam(todayEvents: List<EventItem>, now: Long): List<EventItem> {
        val exams = getUpcomingExamsWithinReminderWindowSync(now)
        if (exams.isEmpty()) return todayEvents
        val todayEventIds = todayEvents.mapTo(mutableSetOf()) { it.id }
        return (todayEvents + exams.filter { it.id !in todayEventIds }).sortedBy { it.from.time }
    }
    /**
     * 获取[from,to)内的事件，包含颜色
     *
     * 这是主课表显示入口，底层 DAO 会返回所有课表的事件。
     * 为兼容历史版本产生的重复默认课表，这里对完全相同的 EAS 课程做显示层去重；
     * 手动活动、考试、ICS 导入等非 EAS 课程不在这里合并。
     */
    fun getEventsDuringWithColor(from: Long, to: Long): LiveData<List<EventItem>> {
        return MTransformations.map(eventItemDao.getEventsDuring(from, to)) { withSubjectColors(it) }
    }

    /** 显示目标过滤版：只取目标课表集合内与窗口相交的事件，其余逻辑与全量版一致。 */
    fun getEventsDuringWithColor(from: Long, to: Long, timetableIds: List<String>): LiveData<List<EventItem>> {
        if (timetableIds.isEmpty()) return MutableLiveData(emptyList())
        return MTransformations.map(eventItemDao.getEventsDuringForTimetables(from, to, timetableIds)) {
            withSubjectColors(it)
        }
    }

    private fun withSubjectColors(
        rows: List<TimetableEventRow>,
        ownerKey: String = currentTimetableOwner(),
    ): List<EventItem> {
        rows.forEach { row ->
            val event = row.event
            event.color = row.subjectColor ?: if (event.subjectId.isBlank()) manualEventFallbackColor else 0
        }
        return dedupeDisplayEventsForOwner(rows, ownerKey)
    }

    internal fun observeTeachingOwner(): Flow<String> = easPreferenceSource.teachingOwner.changes

    internal fun observeTimetableOwner(): Flow<String> = flow {
        emitAll(easPreferenceSource.querySessionState.changes)
    }.map {
        currentTimetableOwner()
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    internal fun observeLocalTimetableEvents(timetableIds: List<String>, ownerKey: String): Flow<List<EventItem>> {
        if (timetableIds.isEmpty()) return flowOf(emptyList())
        return eventItemDao.observeTimetableEventRows(timetableIds).map { rows ->
            withSubjectColors(rows, ownerKey)
        }.distinctUntilChanged(::sameTimetableRevision).flowOn(Dispatchers.Default)
    }

    fun getClassesOfSubject(subjectId: String): LiveData<List<EventItem>> {

        return eventItemDao.getClassesOfSubject(subjectId)
    }

    /** 显示目标内全部课程的颜色（分配器输入）。 */
    fun getSubjectColorsOfTimetables(timetableIds: List<String>): LiveData<List<SubjectColor>> {
        if (timetableIds.isEmpty()) return MutableLiveData(emptyList())
        return subjectDao.getSubjectColorsOfTimetables(timetableIds)
    }

    @WorkerThread
    fun getClassesOfSubjectSync(subjectId: String): List<EventItem> {
        return eventItemDao.getClassesOfSubjectSync(subjectId)
    }

    fun getEventsOfTimetable(timetableId: String): LiveData<List<EventItem>> {
        return eventItemDao.getEventsOfTimetable(timetableId)
    }

    /**
     * 获取所有课表
     */
    fun getTimetables(): LiveData<List<Timetable>> {
        return timetableDao.getTimetables()
    }

    fun getTimetablesById(id: String): LiveData<Timetable?> {
        return timetableDao.getTimetableById(id)
    }

    @WorkerThread
    fun getRecentTimetableSync(): Timetable? {
        return timetableDao.getTimetableClosestToTimestampSync(System.currentTimeMillis())
    }

    @WorkerThread
    fun getTimetableByIdSync(id: String): Timetable? {
        return timetableDao.getTimetableByIdSync(id)
    }

    @WorkerThread
    fun getEventsOfTimetableSync(
        timetableId: String,
        fromMs: Long? = null,
        toMs: Long? = null
    ): List<EventItem> {
        if (fromMs != null && toMs != null) {
            return eventItemDao.getEventsOfTimetableDuringSync(timetableId, fromMs, toMs)
        }
        return eventItemDao.getEventsOfTimetableSync(timetableId)
    }

    @WorkerThread
    fun getEventsOfAllTimetablesSync(fromMs: Long?, toMs: Long?): List<EventItem> {
        if (fromMs != null && toMs != null) {
            return eventItemDao.getEventsOfAllTimetablesDuringSync(fromMs, toMs)
        }
        return emptyList()
    }

    /** 显示目标过滤版：Agent 课表查询使用。 */
    @WorkerThread
    fun getEventsOfTimetablesSync(timetableIds: List<String>, fromMs: Long?, toMs: Long?): List<EventItem> {
        if (timetableIds.isEmpty()) return emptyList()
        if (fromMs != null && toMs != null) {
            return eventItemDao.getEventsOfTimetablesDuringSync(timetableIds, fromMs, toMs)
        }
        return emptyList()
    }

    /**
     * 获得某学期（本地可能没有）的当前周数
     */
    fun getCurrentWeekOfTimetable(termItem: TermItem?): LiveData<Int> {
        // 没有学期时周数恒为 1，无需再观察一张必然为空的课表。
        if (termItem == null) return MutableLiveData(1)
        val token = easPreferenceSource.getEasToken()
        val preferredCode = EASTimetableCode.of(token.campus, termItem, token.stutype)
        val legacyCode = termItem.getCode()
        return MTransformations.map(
            timetableDao.getTimetableByEASCodeCandidates(
                EASTimetableCode.candidates(termItem, token.campus, token.stutype),
                preferredCode,
                legacyCode
            )
        ) {
            it?.getWeekNumber(System.currentTimeMillis()) ?: 1
        }
    }

    /**
     * One-shot current-week lookup for finite consumers such as ReAct tools.
     * Pages continue using [getCurrentWeekOfTimetable] so their Room
     * observation and refresh behavior stays unchanged.
     */
    @WorkerThread
    fun getCurrentWeekOfTimetableOnce(termItem: TermItem?): Int {
        if (termItem == null) return 1
        val token = easPreferenceSource.getEasToken()
        val preferredCode = EASTimetableCode.of(token.campus, termItem, token.stutype)
        val legacyCode = termItem.getCode()
        return timetableDao.getTimetableByEASCodeCandidatesSync(
            EASTimetableCode.candidates(termItem, token.campus, token.stutype),
            preferredCode,
            legacyCode,
        )?.getWeekNumber(System.currentTimeMillis()) ?: 1
    }

    fun getTimetableCount(): LiveData<Int> {
        return timetableDao.geeTimetableCount()
    }

    fun searchLocation(str: String): LiveData<List<String>> {
        return timetableDao.searchLocation("%$str%")
    }

    @WorkerThread
    fun searchEventsByKeywordSync(keyword: String): List<EventItem> {
        return eventItemDao.searchEventsByNameSync(keyword)
    }

    /** 显示目标过滤版：Agent 课表搜索使用。 */
    @WorkerThread
    fun searchEventsByKeywordSync(keyword: String, timetableIds: List<String>): List<EventItem> {
        if (timetableIds.isEmpty()) return emptyList()
        return eventItemDao.searchEventsByNameInTimetablesSync(keyword, timetableIds)
    }

    internal data class RemovalTarget(val id: String, val name: String?, val code: String?, val createdAt: Long) {
        constructor(table: Timetable) : this(table.id, table.name, table.code, table.createdAt.time)
    }

    // 仅供用户明确清除本机副本。此确认不授权编辑、导入、恢复或读取其他账号的版本。
    internal class ConfirmLocalRemoval(
        private val requester: String,
        private val generation: Long,
        private val owners: Map<RemovalTarget, Set<String>>,
    ) : IllegalStateException() {
        fun matches(account: String, epoch: Long, sources: Map<RemovalTarget, Set<String>>) =
            requester == account && generation == epoch && owners == sources
    }

    internal class RemovalTargetChanged : IllegalStateException()

    fun actionDeleteTimetables(timetables: List<Timetable>, completed: (Result<Unit>) -> Unit = {}) =
        actionDeleteTimetables(timetables, null, completed)

    internal fun actionDeleteTimetables(
        timetables: List<Timetable>,
        confirmation: ConfirmLocalRemoval?,
        completed: (Result<Unit>) -> Unit,
    ) {
        val targets = timetables.map(::RemovalTarget).distinctBy { it.id }
        val ids = targets.map { it.id }
        executor.execute {
            val result = runCatching {
                timetableMutationLock.exclusive {
                    database.runInTransaction {
                        check(ids.isNotEmpty())
                        val current = targets.map { selected ->
                            val table = timetableDao.getTimetableByIdSync(selected.id)
                            if (table == null || TimetableVersionStore.isProjection(table) ||
                                RemovalTarget(table) != selected
                            ) throw RemovalTargetChanged()
                            table
                        }
                        val versions = database.timetableVersionDao()
                        val sources = targets.associateWith { versions.removalOwners(it.id).toSet() }
                        val token = easPreferenceSource.getEasToken()
                        val requester = easPreferenceSource.teachingOwner.current
                        if (confirmation != null) {
                            if (!confirmation.matches(requester, token.sessionGeneration, sources)) {
                                throw RemovalTargetChanged()
                            }
                        } else if (sources.values.any { owners -> owners.any { it != requester } }) {
                            throw ConfirmLocalRemoval(requester, token.sessionGeneration, sources)
                        }
                        eventItemDao.deleteEventsFromTimetablesSync(ids)
                        subjectDao.deleteSubjectsFromTimetablesSync(ids)
                        timetableDao.deleteTimetablesInIdsSync(ids)
                        versions.deleteVersionsForTables(ids)
                        versions.deleteSourcesForTables(ids)
                        database.teachingVisibilityDao().deleteForTables(ids)
                        database.eventEditHistoryDao().deleteForTables(ids)
                        current.mapNotNull { it.groupId }.distinct().forEach(::deleteGroupIfEmptySync)
                    }
                }
            }
            handler.post { completed(result) }
        }
    }

    // ---------- 组合课表 ----------

    private val displayScopeResolver by lazy { DisplayScopeResolver(application, database) }

    /**
     * 教务/登录导入产生新课表后的自动同屏：
     * 当前显示目标是组合 → 直接入组；是独立课表 → 新建组合课表(默认命名)含两者并切过去。
     * 新课表已在组内、或当前无课表、或显示目标就是它自己时不动作。
     */
    @WorkerThread
    fun autoGroupAfterEasImportSync(newTimetableId: String) {
        var selected: DisplayScope? = null
        var groupName: String? = null
        database.runInTransaction {
            val newTimetable = timetableDao.getTimetableByIdSync(newTimetableId) ?: return@runInTransaction
            if (newTimetable.groupId != null) return@runInTransaction
            val scope = displayScopeResolver.currentSync(defaultExcludedId = newTimetableId) ?: return@runInTransaction
            when (val target = scope.scope) {
                is DisplayScope.Group -> {
                    if (newTimetableId in scope.timetableIds) return@runInTransaction
                    timetableGroupDao.setTimetableGroupSync(newTimetableId, target.id)
                    groupName = scope.name
                }
                is DisplayScope.Single -> {
                    if (target.id == newTimetableId) return@runInTransaction
                    val group = TimetableGroupEntity().apply { name = nextDefaultGroupNameSync() }
                    timetableGroupDao.saveGroupSync(group)
                    timetableGroupDao.setTimetableGroupSync(target.id, group.id)
                    timetableGroupDao.setTimetableGroupSync(newTimetableId, group.id)
                    selected = DisplayScope.Group(group.id)
                    groupName = group.name
                }
            }
        }
        selected?.let(displayScopeSelector::select)
        groupName?.let(::notifyGroupedInto)
    }

    private fun notifyGroupedInto(groupName: String) {
        handler.post {
            Toast.makeText(
                application,
                application.getString(R.string.timetable_grouped_into, groupName),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun getGroups() = timetableGroupDao.getGroups()

    @WorkerThread
    fun getGroupsSync(): List<TimetableGroupEntity> = timetableGroupDao.getGroupsSync()

    @WorkerThread
    fun getGroupMembersSync(groupId: String): List<Timetable> = timetableGroupDao.getMembersSync(groupId)

    /** 重命名我的课表（含教务/ICS/口令导入）。返回 null 表示非法名字。 */
    fun actionRenameTimetable(timetableId: String, rawName: String, onResult: ((Boolean) -> Unit)? = null) {
        val name = normalizeDisplayName(rawName)
        if (name == null) {
            handler.post { onResult?.invoke(false) }
            return
        }
        executor.execute {
            val renamed = runCatching { timetableDao.renameTimetableSync(timetableId, name) == 1 }.getOrDefault(false)
            handler.post { onResult?.invoke(renamed) }
        }
    }

    fun actionRenameGroup(groupId: String, rawName: String, onResult: ((Boolean) -> Unit)? = null) {
        val name = normalizeDisplayName(rawName)
        if (name == null) {
            handler.post { onResult?.invoke(false) }
            return
        }
        executor.execute {
            val renamed = runCatching { timetableGroupDao.renameGroupSync(groupId, name) == 1 }.getOrDefault(false)
            handler.post { onResult?.invoke(renamed) }
        }
    }

    /** Returns null if a requested member disappeared or persistence failed. */
    fun actionCreateGroupWithMembers(memberIds: List<String>, onResult: (String?) -> Unit) {
        executor.execute {
            val groupId = runCatching {
                database.runInTransaction(java.util.concurrent.Callable {
                    val ids = memberIds.distinct()
                    if (ids.isEmpty()) return@Callable null
                    val members = timetableDao.getTimetablesInIdsSync(ids)
                    if (members.size != ids.size) return@Callable null
                    val oldGroups = members.mapNotNull { it.groupId }.distinct()
                    val group = TimetableGroupEntity().apply { name = nextDefaultGroupNameSync() }
                    timetableGroupDao.saveGroupSync(group)
                    ids.forEach { timetableGroupDao.setTimetableGroupSync(it, group.id) }
                    oldGroups.forEach(::deleteGroupIfEmptySync)
                    group.id
                })
            }.getOrNull()
            handler.post { onResult(groupId) }
        }
    }

    fun actionAddToGroup(timetableId: String, groupId: String, onResult: ((Boolean) -> Unit)? = null) {
        executor.execute {
            val added = runCatching {
                database.runInTransaction(java.util.concurrent.Callable {
                    val timetable = timetableDao.getTimetableByIdSync(timetableId) ?: return@Callable false
                    if (timetableGroupDao.getGroupByIdSync(groupId) == null) return@Callable false
                    timetableGroupDao.setTimetableGroupSync(timetableId, groupId)
                    timetable.groupId?.takeIf { it != groupId }?.let(::deleteGroupIfEmptySync)
                    true
                })
            }.getOrDefault(false)
            handler.post { onResult?.invoke(added) }
        }
    }

    /** 移出组合；组因此为空时自动删组。 */
    fun actionRemoveFromGroup(timetableId: String) {
        executor.execute {
            database.runInTransaction {
                val groupId = timetableDao.getTimetableByIdSync(timetableId)?.groupId ?: return@runInTransaction
                timetableGroupDao.setTimetableGroupSync(timetableId, null)
                deleteGroupIfEmptySync(groupId)
            }
        }
    }

    /** 解散组合：全部子课表变回独立课表，组删除。 */
    fun actionDissolveGroup(groupId: String) {
        executor.execute {
            database.runInTransaction {
                timetableGroupDao.clearGroupMembersSync(groupId)
                timetableGroupDao.deleteGroupByIdSync(groupId)
            }
        }
    }

    @WorkerThread
    private fun deleteGroupIfEmptySync(groupId: String) {
        if (timetableGroupDao.countMembersSync(groupId) == 0) {
            timetableGroupDao.deleteGroupByIdSync(groupId)
        }
    }

    @WorkerThread
    private fun nextDefaultGroupNameSync(): String {
        val prefix = application.getString(R.string.default_timetable_group_name)
        var max = 0
        for (name in timetableGroupDao.getGroupNamesWithPrefixSync(prefix)) {
            val i = name.removePrefix(prefix).trim().toIntOrNull()
            if (i != null && i > max) max = i
        }
        return "$prefix ${max + 1}"
    }

    private fun normalizeDisplayName(rawName: String): String? {
        val name = rawName.trim()
        if (name.isEmpty() || name.codePointCount(0, name.length) > 40) return null
        return name
    }

    fun actionNewTimetable(completed: (Result<Unit>) -> Unit) {
        executor.execute {
            val result = runCatching {
                timetableMutationLock.exclusive {
                    database.runInTransaction {
                        timetableDao.saveTimetableSync(buildNextDefaultTimetableSync())
                    }
                }
            }
            handler.post { completed(result) }
        }
    }

    fun followedSchoolSectionIds(term: TermItem): Set<String> {
        val ownerKey = FollowedTeachingSectionStore.ownerKey(easPreferenceSource.getEasToken())
        return followedTeachingSectionStore.snapshots(ownerKey, term.id).mapTo(mutableSetOf()) { it.id }
    }

    fun setSchoolSectionFollowed(
        course: ShenzhenCourseCatalogItem,
        term: TermItem,
        termStartMillis: Long,
        schedule: List<TimePeriodInDay>,
        followed: Boolean
    ): LiveData<DataState<Boolean>> {
        val result = MutableLiveData<DataState<Boolean>>(DataState(DataState.STATE.NOTHING))
        executor.execute {
            runCatching {
                val token = easPreferenceSource.getEasToken()
                val graduateCatalogFollow = token.campus == EASToken.Campus.WEIHAI &&
                    token.stutype == EASToken.TYPE.GRAD
                check(token.campus == EASToken.Campus.SHENZHEN || graduateCatalogFollow) {
                    "仅深圳校区或威海研究生支持关注全校教学班"
                }
                val ownerKey = FollowedTeachingSectionStore.ownerKey(token)
                val stableId = course.taskId.ifBlank { course.id }
                if (followed) {
                    check(course.isFollowable) { "该教学班缺少完整周次或节次，暂不能关注" }
                    check(schedule.isNotEmpty()) { "未获取到本学期作息时间" }
                    followedTeachingSectionStore.save(
                        FollowedTeachingSectionSnapshot.create(
                            ownerKey = ownerKey,
                            term = term,
                            course = course,
                            termStartMillis = TimeTools.getMonday(termStartMillis).timeInMillis,
                            schedule = schedule
                        )
                    )
                } else {
                    followedTeachingSectionStore.remove(ownerKey, term.id, stableId)
                }
                syncFollowedProjection(ownerKey, term.id)
                true
            }.onSuccess {
                result.postValue(DataState(it, DataState.STATE.SUCCESS))
            }.onFailure { error ->
                result.postValue(DataState(DataState.STATE.FETCH_FAILED, error.message))
            }
        }
        return result
    }

    fun courseSelectionDraft(term: TermItem): CourseSelectionDraft {
        val ownerKey = FollowedTeachingSectionStore.ownerKey(easPreferenceSource.getEasToken())
        return courseSelectionDraftStore.draft(ownerKey, term.id)
    }

    data class CoursePlanProjectionResult(
        val draft: CourseSelectionDraft,
        val timetableId: String?
    )

    fun setCoursePlanCourse(
        course: ShenzhenCourseCatalogItem,
        term: TermItem,
        termStartMillis: Long?,
        schedule: List<TimePeriodInDay>?,
        selectedCourses: List<ShenzhenCourseCatalogItem>,
        included: Boolean
    ): LiveData<DataState<CourseSelectionDraft>> = updateCourseSelectionDraft(term) { ownerKey ->
        var draft = courseSelectionDraftStore.setCourse(ownerKey, term.id, course, included)
        if (draft.projectionEnabled && termStartMillis != null && !schedule.isNullOrEmpty()) {
            if (
                CoursePlanProjectionPolicy.projectableCourses(
                    selectedCourses + draft.courses,
                    schedule.size
                ).isEmpty()
            ) {
                draft = courseSelectionDraftStore.setProjectionEnabled(ownerKey, term.id, false)
            }
            syncCoursePlanProjection(ownerKey, term, termStartMillis, schedule, selectedCourses, draft)
        }
        draft
    }

    fun setCoursePlanProjectionEnabled(
        term: TermItem,
        termStartMillis: Long?,
        schedule: List<TimePeriodInDay>?,
        selectedCourses: List<ShenzhenCourseCatalogItem>,
        enabled: Boolean
    ): LiveData<DataState<CoursePlanProjectionResult>> {
        val result = MutableLiveData<DataState<CoursePlanProjectionResult>>(
            DataState(DataState.STATE.NOTHING)
        )
        executor.execute {
            runCatching {
                val ownerKey = FollowedTeachingSectionStore.ownerKey(easPreferenceSource.getEasToken())
                val current = courseSelectionDraftStore.draft(ownerKey, term.id)
                if (enabled) {
                    val effectiveCourses = selectedCourses + current.courses
                    val validationError = when {
                        effectiveCourses.isEmpty() -> "本学期没有已选课程，请先加入要预览的课程"
                        termStartMillis == null ->
                            "尚未获取到本学期第一教学周日期，暂时无法生成课表预览"
                        schedule.isNullOrEmpty() ->
                            "尚未获取到本学期作息时间，暂时无法生成课表预览"
                        CoursePlanProjectionPolicy.projectableCourses(
                            effectiveCourses,
                            schedule.size
                        ).isEmpty() ->
                            "已加入课程没有可解析的上课时间，暂时只能查看草稿清单，无法生成课表"
                        else -> null
                    }
                    if (validationError != null) {
                        if (current.projectionEnabled) {
                            val disabled = current.copy(projectionEnabled = false)
                            syncCoursePlanProjection(
                                ownerKey,
                                term,
                                termStartMillis ?: 0L,
                                schedule.orEmpty(),
                                selectedCourses,
                                disabled
                            )
                            courseSelectionDraftStore.setProjectionEnabled(ownerKey, term.id, false)
                        }
                        error(validationError)
                    }
                }

                val proposed = current.copy(projectionEnabled = enabled)
                val timetableId = syncCoursePlanProjection(
                    ownerKey,
                    term,
                    termStartMillis ?: 0L,
                    schedule.orEmpty(),
                    selectedCourses,
                    proposed
                )
                val persisted = runCatching {
                    courseSelectionDraftStore.setProjectionEnabled(ownerKey, term.id, enabled)
                }.getOrElse { error ->
                    runCatching {
                        syncCoursePlanProjection(
                            ownerKey,
                            term,
                            termStartMillis ?: 0L,
                            schedule.orEmpty(),
                            selectedCourses,
                            current
                        )
                    }
                    throw error
                }
                CoursePlanProjectionResult(persisted, timetableId)
            }.onSuccess {
                result.postValue(DataState(it, DataState.STATE.SUCCESS))
            }.onFailure { error ->
                result.postValue(DataState(DataState.STATE.FETCH_FAILED, error.message))
            }
        }
        return result
    }

    fun clearCourseSelectionDraft(
        term: TermItem,
        termStartMillis: Long?,
        schedule: List<TimePeriodInDay>?,
        selectedCourses: List<ShenzhenCourseCatalogItem>
    ): LiveData<DataState<CourseSelectionDraft>> = updateCourseSelectionDraft(term) { ownerKey ->
        var draft = courseSelectionDraftStore.clear(ownerKey, term.id)
        if (
            draft.projectionEnabled &&
            CoursePlanProjectionPolicy.projectableCourses(
                selectedCourses,
                schedule.orEmpty().size
            ).isEmpty()
        ) {
            draft = courseSelectionDraftStore.setProjectionEnabled(ownerKey, term.id, false)
        }
        syncCoursePlanProjection(
            ownerKey,
            term,
            termStartMillis ?: 0L,
            schedule.orEmpty(),
            selectedCourses,
            draft
        )
        draft
    }

    private fun updateCourseSelectionDraft(
        @Suppress("UNUSED_PARAMETER") term: TermItem,
        block: (String) -> CourseSelectionDraft
    ): LiveData<DataState<CourseSelectionDraft>> {
        val result = MutableLiveData<DataState<CourseSelectionDraft>>(DataState(DataState.STATE.NOTHING))
        executor.execute {
            runCatching {
                val ownerKey = FollowedTeachingSectionStore.ownerKey(easPreferenceSource.getEasToken())
                block(ownerKey)
            }.onSuccess {
                result.postValue(DataState(it, DataState.STATE.SUCCESS))
            }.onFailure { error ->
                result.postValue(DataState(DataState.STATE.FETCH_FAILED, error.message))
            }
        }
        return result
    }

    @WorkerThread
    private fun syncCoursePlanProjection(
        ownerKey: String,
        term: TermItem,
        termStartMillis: Long,
        schedule: List<TimePeriodInDay>,
        selectedCourses: List<ShenzhenCourseCatalogItem>,
        draft: CourseSelectionDraft
    ): String? {
        val timetableCode = "COURSE_PLAN:$ownerKey:${term.id}"
        val existing = timetableDao.getTimetableByEASCodeSync(timetableCode)
        val courses = CoursePlanProjectionPolicy.projectableCourses(
            selectedCourses + draft.courses,
            schedule.size
        )
        if (!draft.projectionEnabled || courses.isEmpty()) {
            existing?.let {
                timetableDao.deleteTimetablesSync(listOf(it))
                eventItemDao.deleteEventsFromTimetablesSync(listOf(it.id))
                subjectDao.deleteSubjectsFromTimetablesSync(listOf(it.id))
            }
            return null
        }

        val projection = existing ?: Timetable()
        projection.code = timetableCode
        projection.name = "选课预览 · ${term.yearCode}-${term.termCode}"
        projection.startTime = java.sql.Timestamp(TimeTools.getMonday(termStartMillis).timeInMillis)
        projection.scheduleStructure = schedule
        val subjects = mutableListOf<cn.limpu.hita.data.model.timetable.TermSubject>()
        val events = mutableListOf<EventItem>()
        courses.forEach { course ->
            val courseId = course.taskId.ifBlank { course.id }
            val subjectId = stableUuid("$timetableCode:subject:$courseId")
            subjects += cn.limpu.hita.data.model.timetable.TermSubject().apply {
                id = subjectId
                name = course.courseName
                timetableId = projection.id
                code = course.courseCode.ifBlank { null }
                key = courseId
                credit = course.credits.toFloatOrNull() ?: 0f
                school = course.offeringCollege.ifBlank { null }
                nature = course.courseNature.ifBlank { null }
                selectCategory = course.selectionPoolName.ifBlank { null }
                color = ColorTools.colorForName(course.courseName)
            }
            course.meetings.forEachIndexed { meetingIndex, meeting ->
                if (!meeting.isStructurallyComplete() ||
                    meeting.beginPeriod - 1 !in schedule.indices ||
                    meeting.endPeriod - 1 !in schedule.indices
                ) return@forEachIndexed
                meeting.weeks.forEach { week ->
                    val timestamps = projection.getTimestamps(
                        week,
                        meeting.weekday,
                        meeting.beginPeriod,
                        meeting.endPeriod
                    )
                    events += EventItem().apply {
                        id = stableUuid("$timetableCode:event:$courseId:$meetingIndex:$week")
                        type = EventItem.TYPE.CLASS
                        source = "${EventItem.SOURCE_COURSE_PLAN}:$ownerKey"
                        name = course.courseName
                        place = meeting.location
                        teacher = meeting.teacher.ifBlank { course.teacher }
                        this.subjectId = subjectId
                        timetableId = projection.id
                        from.time = timestamps[0]
                        to.time = timestamps[1]
                        fromNumber = meeting.beginPeriod
                        lastNumber = meeting.endPeriod - meeting.beginPeriod + 1
                    }
                }
            }
        }
        projection.endTime = java.sql.Timestamp(
            events.maxOfOrNull { it.to.time } ?: (projection.startTime.time + 18L * WEEK_MILLS)
        )
        eventItemDao.deleteEventsFromTimetablesSync(listOf(projection.id))
        subjectDao.deleteSubjectsFromTimetablesSync(listOf(projection.id))
        timetableDao.saveTimetableSync(projection)
        subjectDao.saveSubjectsSync(subjects)
        eventItemDao.saveEvents(events)
        return projection.id
    }

    @WorkerThread
    private fun syncFollowedProjection(ownerKey: String, termId: String) {
        val snapshots = followedTeachingSectionStore.snapshots(ownerKey, termId)
        val timetableCode = "FOLLOWED:$ownerKey:$termId"
        var timetable = timetableDao.getTimetableByEASCodeSync(timetableCode)

        if (snapshots.isEmpty()) {
            timetable?.let {
                timetableDao.deleteTimetablesSync(listOf(it))
                eventItemDao.deleteEventsFromTimetablesSync(listOf(it.id))
                subjectDao.deleteSubjectsFromTimetablesSync(listOf(it.id))
            }
            return
        }

        val first = snapshots.first()
        val projection = timetable ?: Timetable()
        projection.code = timetableCode
        projection.name = "关注课程 · ${first.yearCode}-${first.termCode}"
        projection.startTime = java.sql.Timestamp(first.termStartMillis)
        projection.scheduleStructure = first.scheduleStructure()

        val subjects = mutableListOf<cn.limpu.hita.data.model.timetable.TermSubject>()
        val events = mutableListOf<EventItem>()
        snapshots.forEach { snapshot ->
            val subjectId = stableUuid("$timetableCode:subject:${snapshot.id}")
            val subject = cn.limpu.hita.data.model.timetable.TermSubject().apply {
                id = subjectId
                name = snapshot.courseName
                timetableId = projection.id
                code = snapshot.courseCode.ifBlank { null }
                key = snapshot.taskId.ifBlank { snapshot.id }
                credit = snapshot.credits.toFloatOrNull() ?: 0f
                school = snapshot.offeringCollege.ifBlank { null }
                color = ColorTools.colorForName(snapshot.courseName)
            }
            subjects += subject

            snapshot.meetings.forEachIndexed { meetingIndex, meeting ->
                val startIndex = meeting.beginPeriod - 1
                val endIndex = meeting.endPeriod - 1
                if (startIndex !in projection.scheduleStructure.indices ||
                    endIndex !in projection.scheduleStructure.indices
                ) return@forEachIndexed
                meeting.weeks.forEach { week ->
                    val from = projection.getTimestamps(
                        week,
                        meeting.weekday,
                        meeting.beginPeriod,
                        meeting.endPeriod
                    )
                    if (from.size != 2) return@forEach
                    events += EventItem().apply {
                        id = stableUuid("$timetableCode:event:${snapshot.id}:$meetingIndex:$week")
                        type = EventItem.TYPE.CLASS
                        source = "${EventItem.SOURCE_FOLLOWED_SCHOOL}:$ownerKey"
                        name = snapshot.courseName
                        place = meeting.location
                        teacher = meeting.teacher.ifBlank { snapshot.teacher }
                        this.subjectId = subjectId
                        timetableId = projection.id
                        this.from.time = from[0]
                        to.time = from[1]
                        fromNumber = meeting.beginPeriod
                        lastNumber = meeting.endPeriod - meeting.beginPeriod + 1
                    }
                }
            }
        }

        projection.endTime = java.sql.Timestamp(
            events.maxOfOrNull { it.to.time }
                ?: (projection.startTime.time + 18L * WEEK_MILLS)
        )
        eventItemDao.deleteEventsFromTimetablesSync(listOf(projection.id))
        subjectDao.deleteSubjectsFromTimetablesSync(listOf(projection.id))
        timetableDao.saveTimetableSync(projection)
        subjectDao.saveSubjectsSync(subjects)
        eventItemDao.saveEvents(events)
    }

    private fun stableUuid(value: String): String = UUID.nameUUIDFromBytes(
        value.toByteArray(Charsets.UTF_8)
    ).toString()

    /** Agent cancellation is checked after acquiring locks, before default table creation. */
    @WorkerThread
    fun ensureDefaultCustomTimetableSync(beforeWrite: () -> Unit): Timetable =
        timetableMutationLock.exclusive {
            database.runInTransaction<Timetable> {
                beforeWrite()
                ensureDefaultCustomTimetableSync()
            }
        }

    @WorkerThread
    private fun ensureDefaultCustomTimetableSync(): Timetable {
        val existing = timetableDao.getFirstCustomTimetableSync()
        if (existing != null) return existing

        val firstTimetable = timetableDao.getTimetablesSync().firstOrNull()
        if (firstTimetable != null) return firstTimetable

        val newTable = buildNextDefaultTimetableSync()
        timetableDao.saveTimetableSync(newTable)
        return newTable
    }

    @WorkerThread
    fun cleanupDefaultDuplicateTimetablesSync() {
        val defaultPrefix = application.getString(R.string.default_timetable_name)
        val defaults = timetableDao.getDefaultNamedCustomTimetablesSync("$defaultPrefix%")
        if (defaults.isEmpty()) return

        val easTables = timetableDao.getTimetablesSync()
            .filter { !it.code.isNullOrBlank() }
        if (easTables.isEmpty()) return

        val easEventKeys = easTables.associate { timetable ->
            timetable.id to eventItemDao.importedClassRows(timetable.id).mapTo(mutableSetOf()) { it.cleanupKey() }
        }

        val deleteIds = defaults.mapNotNull { timetable ->
            val eventCount = eventItemDao.countEventsOfTimetableSync(timetable.id)
            if (eventCount == 0) {
                return@mapNotNull timetable.id
            }

            val nonImportedClassCount = eventItemDao.countNonImportedClassEventsOfTimetableSync(timetable.id)
            if (nonImportedClassCount > 0) {
                return@mapNotNull null
            }

            val defaultKeys = eventItemDao.importedClassRows(timetable.id).mapTo(mutableSetOf()) { it.cleanupKey() }
            val duplicatedByEas = defaultKeys.isNotEmpty() && easEventKeys.values.any { easKeys ->
                easKeys.isNotEmpty() && easKeys.containsAll(defaultKeys)
            }
            if (duplicatedByEas) timetable.id else null
        }
        if (deleteIds.isEmpty()) return

        LogUtils.d("cleanupDefaultDuplicateTimetables: deleting defaults=$deleteIds")
        database.runInTransaction {
            val groups = timetableDao.getTimetablesInIdsSync(deleteIds).mapNotNull { it.groupId }.distinct()
            eventItemDao.deleteEventsFromTimetablesSync(deleteIds)
            subjectDao.deleteSubjectsFromTimetablesSync(deleteIds)
            timetableDao.deleteTimetablesInIdsSync(deleteIds)
            groups.forEach(::deleteGroupIfEmptySync)
        }
    }

    @WorkerThread
    private fun buildNextDefaultTimetableSync(): Timetable {
        val defaultPrefix = application.getString(R.string.default_timetable_name)
        val defaultTables = timetableDao.getTimetableNamesWithDefaultSync("$defaultPrefix%")
        var max = 0
        for (tt in defaultTables) {
            val i = try {
                tt.replace(defaultPrefix, "").toInt()
            } catch (e: NumberFormatException) {
                null
            }
            if (i != null && i > max) {
                max = i
            }
        }
        val newTable = Timetable()
        val token = easPreferenceSource.getEasToken()
        // 登录本科账号后新建空表也使用本校完整作息，已保存的个人时间优先。
        if (token.isLogin() && token.stutype == EASToken.TYPE.UNDERGRAD) {
            newTable.scheduleStructure = TimetablePreferenceSource(application, easPreferenceSource)
                .getSchedule(isUndergraduate = true)
        }
        val c = TimeTools.getMonday(System.currentTimeMillis())
        newTable.startTime.time = c.timeInMillis
        // 空表代表一个学期，不是一周：只写一周会让今日显示「第1周」而时间表显示
        // 「非所选学期」，同一张表在两个页面对不上。长度与默认周数保持一致。
        newTable.endTime.time = c.timeInMillis + WEEK_MILLS * DEFAULT_TERM_WEEKS
        newTable.name = defaultPrefix + (max + 1).toString()
        return newTable
    }

    fun actionSaveTimetable(timetable: Timetable) {
        executor.execute { saveTimetableSync(timetable) }
    }

    @WorkerThread
    fun saveTimetableSync(timetable: Timetable) {
        database.runInTransaction {
            val current = timetableDao.getTimetableByIdSync(timetable.id)
            val value = if (current != null && !current.code.isNullOrBlank()) current.apply {
                name = timetable.name
                groupId = timetable.groupId
            } else timetable
            timetableDao.saveTimetableSync(value)
        }
    }

    /** 课表起点与课次偏移同事务写入；以库中最新课表为准，不修改调用方对象。 */
    @WorkerThread
    internal fun changeTimetableStartDateSync(timetable: Timetable, startTime: Long): Boolean = timetableMutationLock.exclusive {
        database.runInTransaction<Boolean> {
            val current = timetableDao.getTimetableByIdSync(timetable.id) ?: return@runInTransaction false
            require(current.code.isNullOrBlank() && !eventItemDao.versionClasses(current.id).any { it.isTeachingCourse() }) { "教务课程时间由教务维护" }
            val calendar = TimeTools.getMonday(startTime)
            val offset = calendar.timeInMillis - current.startTime.time
            current.endTime.time = current.endTime.time + offset
            current.startTime.time = calendar.timeInMillis
            timetableDao.saveTimetableSync(current)
            eventItemDao.updateClassesAddOffset(timetableId = current.id, offset)
            true
        }
    }

    /** 作息与受影响课次同事务写入；以库中最新课表为准，不修改调用方对象。 */
    @WorkerThread
    internal fun changeTimetableStructureSync(timetable: Timetable, tp: TimePeriodInDay, position: Int): Boolean = timetableMutationLock.exclusive {
        database.runInTransaction<Boolean> {
            val current = timetableDao.getTimetableByIdSync(timetable.id) ?: return@runInTransaction false
            require(current.code.isNullOrBlank() && !eventItemDao.versionClasses(current.id).any { it.isTeachingCourse() }) { "教务课程时间由教务维护" }
            current.setScheduleStructure(tp, position)
            timetableDao.saveTimetableSync(current)
            val fromToChange = eventItemDao.getClassAtFromNumberSync(current.id, position + 1)
            val tmp = Calendar.getInstance()
            val ids = mutableListOf<String>()
            for (e in fromToChange) {
                ids.add(e.id)
                tmp.timeInMillis = e.from.time
                tmp.set(Calendar.HOUR_OF_DAY, tp.from.hour)
                tmp.set(Calendar.MINUTE, tp.from.minute)
                e.from.time = tmp.timeInMillis
            }
            eventItemDao.saveEvents(fromToChange)
            val endToChange = eventItemDao.getClassAtToNumberSync(current.id, position + 1)
            for (e in endToChange) {
                ids.add(e.id)
                tmp.timeInMillis = e.to.time
                tmp.set(Calendar.HOUR_OF_DAY, tp.to.hour)
                tmp.set(Calendar.MINUTE, tp.to.minute)
                e.to.time = tmp.timeInMillis
            }
            eventItemDao.saveEvents(endToChange)
            true
        }
    }

    override fun enqueueWrite(block: () -> Unit) {
        executor.execute(block)
    }

    /** Read history and current events consistently; callers run this on a worker thread. */
    @WorkerThread
    fun deletedEventHistorySync(timetableId: String): List<DeletedEventHistory> =
        database.runInTransaction(java.util.concurrent.Callable { editHistoryStore.deletedHistory(timetableId) })

    @WorkerThread
    internal fun personalDeletionHistorySync(timetableId: String): List<DeletedEventHistory> =
        database.runInTransaction(java.util.concurrent.Callable {
            requireWritableTable(timetableId)
            editHistoryStore.deletedHistory(timetableId, personalOnly = true)
        })

    @WorkerThread
    internal fun timetableEventAccessSync(event: EventItem): TimetableEventAccess {
        val sourceAccess = TimetableEventAccess.forEvent(event)
        if (sourceAccess == TimetableEventAccess.READ_ONLY) return sourceAccess
        return database.runInTransaction(java.util.concurrent.Callable {
            val current = eventItemDao.getEventsInIdsIncludingHiddenSync(listOf(event.id)).singleOrNull()
            if (current == null || current.hidden != 0 || current.timetableId != event.timetableId) {
                TimetableEventAccess.READ_ONLY
            } else runCatching { requireWritableEvent(current); TimetableEventAccess.forEvent(current) }
                .getOrDefault(TimetableEventAccess.READ_ONLY)
        })
    }

    @WorkerThread
    override fun writeSync(operation: TimetableWriteOperation): Boolean = timetableMutationLock.exclusive {
        TimetableVersionStore.forApplication(application, database).commit("MANUAL") { writeOperationSync(operation) }
    }

    private fun requireWritableTable(id: String): Timetable {
        val table = checkNotNull(timetableDao.getTimetableByIdSync(id)) {
            "The target timetable no longer exists"
        }
        require(!TimetableVersionStore.isProjection(table)) { "投影课表只能在来源页面修改" }
        if (!table.code.isNullOrBlank()) {
            val owner = easPreferenceSource.teachingOwner.current
            require(!owner.isUnverifiedTeachingOwner() && timetableChanges.permitsSource(
                database.timetableVersionDao(), id, owner, allowUnbound = true,
            )) {
                "此教务课表属于其他账号"
            }
        }
        return table
    }

    private fun requireWritableEvent(event: EventItem) {
        require(TimetableEventAccess.forEvent(event) != TimetableEventAccess.READ_ONLY) { "该课时只读" }
        if (event.timetableId.isNotBlank()) requireWritableTable(event.timetableId)
    }

    private fun writeOperationSync(operation: TimetableWriteOperation): Boolean = when (operation) {
        is TimetableWriteOperation.Add -> addScheduleEventsSync(operation.result, operation.subject)
        is TimetableWriteOperation.Update -> {
            if (operation.events.isEmpty()) false else {
                val stored = eventItemDao.getEventsInIdsIncludingHiddenSync(operation.events.map { it.id })
                (stored + operation.events).forEach {
                    requireWritableEvent(it)
                    require(TimetableEventAccess.forEvent(it) == TimetableEventAccess.PERSONAL) {
                        "教务课程只读，请复制为个人日程后修改"
                    }
                }
                val teachingSubjects = operation.events.map { it.timetableId }.distinct().flatMap {
                    eventItemDao.versionClasses(it).filter { row -> row.isTeachingCourse() }.map { row -> row.subjectId }
                }.toSet()
                require(operation.events.none { it.subjectId.isNotBlank() && it.subjectId in teachingSubjects }) { "个人日程须使用独立的课程归属" }
                eventItemDao.updateEventsSync(operation.events)
                stored.isNotEmpty()
            }
        }
        is TimetableWriteOperation.Delete -> {
            if (operation.eventIds.isEmpty()) false else {
                // 隐藏/删除与历史写入必须同进同退：只写一半会让「误删可恢复」这个承诺在部分失败时失效。
                database.runInTransaction(java.util.concurrent.Callable {
                    deletePersonalOrHideTeaching(operation.eventIds, operation.receiptId)
                })
            }
        }
        is TimetableWriteOperation.DeleteSubjects -> {
            if (operation.subjects.isEmpty()) false else {
                // 整门课删除与单条删除走同一套可恢复语义：教务课软隐藏、手动课物理删除，都保留历史行。
                // 科目行本身不删——课次仍需要它来展示名称与教师，真正隐藏的是课次。
                database.runInTransaction(java.util.concurrent.Callable {
                    operation.subjects.forEach { subject ->
                        requireWritableTable(subject.timetableId)
                        val events = eventItemDao.getClassesOfSubjectSync(subject.id)
                        if (events.isNotEmpty()) deletePersonalOrHideTeaching(events.map { it.id })
                        if (events.none { it.isTeachingCourse() }) {
                            subjectDao.deleteUnusedSubjectsInTimetableSync(subject.timetableId, listOf(subject.id))
                        }
                    }
                    true
                })
            }
        }
        is TimetableWriteOperation.SetTeachingVisibility -> {
            val events = eventItemDao.getEventsInIdsIncludingHiddenSync(operation.eventIds)
            events.forEach(::requireWritableEvent)
            require(events.all { it.isTeachingCourse() })
            TeachingVisibilityStore(database).set(events, operation.hidden)
            events.isNotEmpty()
        }
        is TimetableWriteOperation.CopyAsPersonal -> {
            val source = requireNotNull(eventItemDao.getEventsInIdsIncludingHiddenSync(listOf(operation.eventId)).singleOrNull())
            requireWritableEvent(source)
            require(source.isTeachingCourse())
            val copy = EventEditHistoryStore.eventCodec().let { it.fromJson(it.toJson(source), EventItem::class.java) }.apply {
                id = java.util.UUID.randomUUID().toString()
                type = EventItem.TYPE.OTHER
                this.source = EventItem.SOURCE_MANUAL
                subjectId = ""
                hidden = 0
                createdAt = java.sql.Timestamp(System.currentTimeMillis())
            }
            eventItemDao.addEvents(listOf(copy))
            true
        }
        is TimetableWriteOperation.ReplaceTeachingOccurrence -> {
            val (expected, edited) = operation
            require(edited.id == expected.id && edited.timetableId == expected.timetableId)
            val original = eventItemDao.getEventsInIdsIncludingHiddenSync(listOf(expected.id)).singleOrNull()
                ?: throw TeachingOccurrenceChangedException()
            requireWritableEvent(original)
            if (!original.isTeachingCourse() || original.hidden != 0 ||
                original.timetableId != expected.timetableId || original.subjectId != expected.subjectId ||
                original.from != expected.from || original.to != expected.to ||
                original.fromNumber != expected.fromNumber || original.lastNumber != expected.lastNumber ||
                original.name != expected.name || original.place.orEmpty() != expected.place.orEmpty() ||
                original.teacher.orEmpty() != expected.teacher.orEmpty()
            ) throw TeachingOccurrenceChangedException()
            require(edited.name.isNotBlank() && edited.from.before(edited.to))
            val personal = EventEditHistoryStore.eventCodec().let {
                it.fromJson(it.toJson(original), EventItem::class.java)
            }.apply {
                id = java.util.UUID.randomUUID().toString()
                source = EventItem.SOURCE_MANUAL
                type = EventItem.TYPE.OTHER
                subjectId = ""
                name = edited.name
                teacher = edited.teacher
                place = edited.place
                from = edited.from
                to = edited.to
                fromNumber = edited.fromNumber
                lastNumber = edited.lastNumber
                createdAt = java.sql.Timestamp(System.currentTimeMillis())
            }
            eventItemDao.addEvents(listOf(personal))
            TeachingVisibilityStore(database).set(listOf(original), true)
            true
        }
        is TimetableWriteOperation.RestoreVersion -> TimetableVersionStore.forApplication(application, database)
            .restore(operation.timetableId, operation.versionId, operation.expectedRevision)
        is TimetableWriteOperation.RestoreDeleted -> {
            database.runInTransaction(java.util.concurrent.Callable {
                requireWritableTable(operation.timetableId)
                checkNotNull(editHistoryStore.restore(operation.historyId, operation.timetableId)) {
                    "The deletion is no longer safe to restore"
                }
                TeachingVisibilityStore(database).set(eventItemDao.getEventsInIdsIncludingHiddenSync(
                    listOfNotNull(database.eventEditHistoryDao().getByIdSync(operation.historyId)?.eventId)), false)
                true
            })
        }
        is TimetableWriteOperation.ChangeStartDate ->
            changeTimetableStartDateSync(operation.timetable, operation.startTime)
        is TimetableWriteOperation.ChangeStructure ->
            changeTimetableStructureSync(operation.timetable, operation.period, operation.position)
    }

    private fun deletePersonalOrHideTeaching(ids: List<String>, receiptId: String? = null): Boolean {
        val events = eventItemDao.getEventsInIdsIncludingHiddenSync(ids)
        events.forEach(::requireWritableEvent)
        if (receiptId != null) {
            val candidate = events.singleOrNull() ?: return false
            require(TimetableEventAccess.forEvent(candidate) == TimetableEventAccess.PERSONAL && !candidate.hidesInsteadOfDeleting())
        }
        val (teaching, personal) = events.partition { it.isTeachingCourse() }
        if (teaching.isNotEmpty()) TeachingVisibilityStore(database).set(teaching, true)
        return editHistoryStore.delete(personal.map { it.id }, receiptId) || teaching.isNotEmpty()
    }

    fun hiddenTeachingClasses(table: String) = eventItemDao.hiddenTeachingClasses(table)

    @WorkerThread
    override fun writeSync(operation: TimetableWriteOperation, beforeWrite: () -> Unit): Boolean =
        timetableMutationLock.exclusive {
            TimetableVersionStore.forApplication(application, database).commit("MANUAL") {
                beforeWrite()
                writeOperationSync(operation)
            }
        }

    /** The subject, sessions and necessary timetable extension either all commit or all roll back. */
    @WorkerThread
    private fun addScheduleEventsSync(
        result: ScheduleEventCreator.Result, subject: TermSubject?, beforeWrite: () -> Unit = {},
    ): Boolean {
        if (result.events.isEmpty()) return false
        return timetableMutationLock.exclusive {
            database.runInTransaction<Boolean> {
                beforeWrite()
                val current = requireWritableTable(result.timetable.id)
                require(result.events.all {
                    TimetableEventAccess.forEvent(it) == TimetableEventAccess.PERSONAL &&
                        it.timetableId == current.id && it.to.after(it.from)
                }) { "不能保存只读或时间范围无效的课时" }
                val existing = eventItemDao.getEventsInIdsIncludingHiddenSync(result.events.map { it.id })
                require(existing.isEmpty()) { "不能覆盖既有课时" }
                val teachingSubjects = eventItemDao.versionClasses(current.id).filter { it.isTeachingCourse() }.mapTo(hashSetOf()) { it.subjectId }
                require(result.events.none { it.subjectId.isNotBlank() && it.subjectId in teachingSubjects }) { "请创建独立的个人课程" }
                if (subject != null) {
                    require(eventItemDao.getAllEventsOfSubjectSync(subject.id).none { it.isTeachingCourse() }) { "教务课程资料由教务维护" }
                    subjectDao.saveSubjectSync(subject)
                }
                eventItemDao.addEvents(result.events)
                val maxEndTime = result.events.maxOf { it.to.time }
                if (maxEndTime > current.endTime.time) {
                    current.endTime.time = ScheduleEventCreator.expandToWeekEnd(maxEndTime)
                    timetableDao.saveTimetableSync(current)
                }
                true
            }
        }
    }

    fun exportToICS(timetableName: String, timetableId: String): LiveData<DataState<String>> {
        val res = MutableLiveData<DataState<String>>();
        executor.execute {
            val filename = "HITSZ助手：$timetableName.ics"
            try {
                val timetable = timetableDao.getTimetableByIdSync(timetableId)
                val events = eventItemDao.getEventsOfTimetableSync(timetableId).map { ei ->
                    IcsExportEvent(ei.name, ei.from.time, ei.to.time, ei.place, ei.teacher,
                        timetable?.getWeekNumber(ei.from.time) ?: -1, ei.type.name.lowercase())
                }
                val dir = application.getExternalFilesDir("ics") ?: application.filesDir
                val path = TimetableIcsWriter.write(dir, filename, events).absolutePath
                res.postValue(DataState(path))
            } catch (e: Exception) {
                LogUtils.e("Failed to export timetable to ICS", e)
                res.postValue(DataState(DataState.STATE.FETCH_FAILED))
            }
        }
        return res;
    }

    /**
     * 从 ICS 文件导入课表
     * @param inputStream ICS 文件输入流
     * @param timetableId 目标课表 ID
     * @return 导入结果，包含导入的课程数量
     */
    fun importFromICS(inputStream: InputStream, timetableId: String): LiveData<DataState<Int>> {
        val res = MutableLiveData<DataState<Int>>()
        executor.execute {
            try {
                val builder = CalendarBuilder()
                val calendar = builder.build(inputStream)
                val events = calendar.components.filterIsInstance<VEvent>()
                var importedCount = 0
                
                TimetableVersionStore.forApplication(application, database).commit("IMPORT") {
                    for (event in events) {
                        val ei = IcsImportEventMapper.map(event, timetableId) ?: continue
                        eventItemDao.insertEventSync(ei)
                        importedCount++
                    }
                }
                
                res.postValue(DataState(importedCount))
            } catch (e: Exception) {
                LogUtils.e("Failed to import events from ICS", e)
                res.postValue(DataState(DataState.STATE.FETCH_FAILED, e.message))
            }
        }
        return res
    }

    fun importFromICSAsNewTimetable(
        inputStream: InputStream,
        sourceName: String?
    ): LiveData<DataState<IcsImportResult>> {
        val res = MutableLiveData<DataState<IcsImportResult>>()
        executor.execute {
            try {
                val calendar = inputStream.use { CalendarBuilder().build(it) }
                val bundle = IcsImportBundleBuilder.build(
                    events = calendar.components.filterIsInstance<VEvent>(),
                    sourceName = sourceName
                )
                TimetableVersionStore.forApplication(application, database).commit("IMPORT") {
                    timetableDao.saveTimetableSync(bundle.timetable)
                    subjectDao.saveSubjectsSync(bundle.subjects)
                    eventItemDao.saveEvents(bundle.events)
                }

                res.postValue(
                    DataState(
                        IcsImportResult(
                            timetableId = bundle.timetable.id,
                            timetableName = bundle.timetable.name ?: application.getString(R.string.default_timetable_name),
                            importedCount = bundle.events.size
                        )
                    )
                )
            } catch (e: Exception) {
                LogUtils.e("Failed to import ICS as new timetable", e)
                val message = if (e is IllegalArgumentException) e.message else e.message
                res.postValue(DataState(DataState.STATE.FETCH_FAILED, message))
            }
        }
        return res
    }

    /** 课表口令(FULL 快照)导入为我的课表。BUSY 模式由 UI 层拦截,这里防御性报错。 */
    fun importShareSnapshotAsTimetable(snapshot: cn.limpu.hita.feature.timetableshare.protocol.SharedTimetable): LiveData<DataState<IcsImportResult>> {
        val res = MutableLiveData<DataState<IcsImportResult>>()
        executor.execute {
            try {
                val bundle = SharedTimetableImporter.buildBundleFromShare(snapshot)
                TimetableVersionStore.forApplication(application, database).commit("IMPORT") {
                    timetableDao.saveTimetableSync(bundle.timetable)
                    subjectDao.saveSubjectsSync(bundle.subjects)
                    eventItemDao.saveEvents(bundle.events)
                }
                res.postValue(
                    DataState(
                        IcsImportResult(
                            timetableId = bundle.timetable.id,
                            timetableName = bundle.timetable.name ?: application.getString(R.string.default_timetable_name),
                            importedCount = bundle.events.size
                        )
                    )
                )
            } catch (e: Exception) {
                LogUtils.e("Failed to import shared timetable", e)
                res.postValue(DataState(DataState.STATE.FETCH_FAILED, e.message))
            }
        }
        return res
    }

    fun actionClearData() {
        executor.execute {
            database.runInTransaction {
                eventItemDao.clear()
                subjectDao.clear()
                timetableDao.clear()
                timetableGroupDao.getGroupsSync().forEach { timetableGroupDao.deleteGroupByIdSync(it.id) }
                database.timetableVersionDao().clearVersions()
                database.timetableVersionDao().clearSources()
                database.teachingVisibilityDao().clear()
            }
        }
    }

    private fun currentTimetableOwner(): String =
        FollowedTeachingSectionStore.ownerKey(easPreferenceSource.getEasToken())

    private fun dedupeDisplayEvents(rows: List<TimetableEventRow>): List<EventItem> =
        dedupeDisplayEventsForOwner(rows, currentTimetableOwner())

    private fun dedupeDisplayEventsForOwner(rows: List<TimetableEventRow>, currentOwnerKey: String): List<EventItem> {
        val seenImportedClasses = EasImportIdentity.Occurrences()
        return rows.filter { (event) ->
            when {
                event.source.startsWith("${EventItem.SOURCE_FOLLOWED_SCHOOL}:") ||
                    event.source.startsWith("${EventItem.SOURCE_COURSE_PLAN}:") ->
                    event.source.substringAfterLast(':') == currentOwnerKey
                else -> true
            }
        }.sortedBy { (event) ->
            when {
                event.source == EventItem.SOURCE_EAS_IMPORT -> 0
                event.source.startsWith(EventItem.SOURCE_FOLLOWED_SCHOOL) -> 1
                event.source.startsWith(EventItem.SOURCE_COURSE_PLAN) -> 2
                else -> 3
            }
        }.mapNotNull { row ->
            val event = row.event
            val shouldDedupe = event.type == EventItem.TYPE.CLASS && (
                event.source == EventItem.SOURCE_EAS_IMPORT ||
                    event.source.startsWith(EventItem.SOURCE_FOLLOWED_SCHOOL) ||
                    event.source.startsWith(EventItem.SOURCE_COURSE_PLAN)
                )
            event.takeIf { !shouldDedupe || seenImportedClasses.add(EasImportIdentity.occurrenceKey(event), row.subjectCode) }
        }
    }


}

// 清理旧表需要确认课号也一致，避免删除实际不同的课。
internal fun TimetableEventRow.cleanupKey() = EasImportIdentity.occurrenceKey(event) to subjectCode.orEmpty().trim()

// Room invalidates by table, even when another timetable changed. Preserve the prepared
// weeks only when every row is identical. EventItem.equals omits type, hidden and createdAt.
internal fun sameTimetableRevision(previous: List<EventItem>, current: List<EventItem>): Boolean =
    previous.size == current.size && previous.indices.all { index ->
        val old = previous[index]
        val new = current[index]
        old == new && old.type == new.type && old.hidden == new.hidden && old.createdAt == new.createdAt
    }
