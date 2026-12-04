package cn.limpu.hita.ui.main.timetable

import cn.limpu.hita.data.model.timetable.TimetableStyleSheet
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.switchMap
import androidx.lifecycle.map
import androidx.lifecycle.viewModelScope
import com.limpu.component.data.MTransformations
import com.limpu.component.data.Trigger
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.model.timetable.DisplayScope
import cn.limpu.hita.data.repository.DisplayScopeResolver
import cn.limpu.hita.data.repository.DisplayScopeSelector
import cn.limpu.hita.data.repository.ResolvedDisplayScope
import cn.limpu.hita.data.repository.TimetableChangeStore
import cn.limpu.hita.data.repository.TimetableChangeState
import cn.limpu.hita.data.repository.TimetableRepository
import cn.limpu.hita.data.repository.TimetableSourceApplier
import cn.limpu.hita.data.repository.TimetableStyleRepository
import cn.limpu.hita.data.repository.KEY_WALLPAPER_PATH
import cn.limpu.hita.feature.timetable.write.TimetableWriteUseCaseFactory
import cn.limpu.hita.utils.LogUtils
import cn.limpu.hita.data.model.timetable.WEEK_MILLS
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import cn.limpu.hita.data.repository.today.TodayReadState
import java.util.Calendar
import javax.inject.Inject

@HiltViewModel
class TimetableViewModel @Inject constructor(
    private val timetableRepository: TimetableRepository,
    private val timetableStyleRepository: TimetableStyleRepository,
    private val changeStore: TimetableChangeStore,
    private val sourceApplier: TimetableSourceApplier,
    private val scopeResolver: DisplayScopeResolver,
    private val scopeSelector: DisplayScopeSelector,
    private val academicCalendarRepository: cn.limpu.hita.data.repository.AcademicCalendarRepository,
    writeUseCaseFactory: TimetableWriteUseCaseFactory,
) : ViewModel() {
    fun copyTeachingAsPersonal(event: EventItem, completed: (Result<Unit>) -> Unit) = timetableWrites.copyAsPersonal(event, completed)

    private val timetableWrites = writeUseCaseFactory.create(timetableRepository)

    private val timetableController = MutableLiveData<Trigger>()
    val timetableLiveData: LiveData<List<Timetable>> = timetableController.switchMap{
            return@switchMap timetableRepository.getTimetables()
        }
    /** 课表变更状态：刷新摘要、待确认决策、整批挂起。 */
    val changeStateLiveData: LiveData<TimetableChangeState> = changeStore.observeState()
    internal val batches = TimetableBatchCoordinator(
        viewModelScope,
        classes = { id -> withContext(Dispatchers.IO) { timetableRepository.getClassesOfSubjectSync(id) } },
        timetable = { id -> withContext(Dispatchers.IO) { timetableRepository.getTimetableByIdSync(id) } },
        update = { events, completed -> timetableWrites.update(events, completed) },
        delete = { events, completed -> timetableWrites.delete(events, completed) },
    )
    private var viewOwner: Long? = null
    internal fun attachView(): Long = batches.attach().also {
        viewOwner = it
        viewportWeek.value = null
    }
    internal fun detachView(owner: Long) {
        if (viewOwner == owner) viewOwner = null
        batches.detach(owner)
    }
    val startTimeLiveData: LiveData<Int>
        get() = timetableStyleRepository.startTimeLiveData
    val periodLabelLiveData: LiveData<Boolean>
        get() = timetableStyleRepository.periodLabelLiveData
    val eveningHintLiveData: LiveData<Boolean>
        get() = timetableStyleRepository.eveningHintLiveData
    fun isEveningHintEnabled(): Boolean = timetableStyleRepository.isEveningHintEnabled()
    fun currentStartTime(): Int = timetableStyleRepository.currentStartTime()
    fun isPeriodLabelEnabled(): Boolean = timetableStyleRepository.isPeriodLabelEnabled()
    fun isZoomCompressed(): Boolean = timetableStyleRepository.isZoomCompressed()
    fun wallpaperPath(): String = timetableStyleRepository.wallpaperPath()
    val zoomCompressedLiveData: LiveData<Boolean>
        get() = timetableStyleRepository.zoomCompressedLiveData
    val wallpaperPathLiveData: LiveData<String>
        get() = timetableStyleRepository.wallpaperPathLiveData
    val wallpaperDateColorLiveData: LiveData<Int>
        get() = timetableStyleRepository.wallpaperDateColorLiveData
    val wallpaperLabelColorLiveData: LiveData<Int>
        get() = timetableStyleRepository.wallpaperLabelColorLiveData

    private var currentMonday = mondayOf(System.currentTimeMillis())
    private val pageStart = MutableLiveData(currentMonday)
    private val viewportWeek = MutableLiveData<TimetableViewport>()

    internal fun prefetchWeek(selected: Long, visible: Long) {
        if (pageStart.value != selected) return
        val viewport = if (selected == visible) null else TimetableViewport(selected, visible)
        if (viewportWeek.value != viewport) viewportWeek.value = viewport
    }

    internal fun refreshCurrentWeek(monday: Long) {
        val wasOnCurrentWeek = pageStart.value == currentMonday
        currentMonday = monday
        if (wasOnCurrentWeek) navigateToWeek(monday)
    }

    val currentPageStartDate: LiveData<Long> = pageStart
    /**
     * Weeks inside the timetable that owns the current page.
     * Weeks before the term Monday or after the term end are omitted.
     */
    fun weekOptions(): List<WeekOption> {
        val start = pageStart.value ?: return emptyList()
        val table = TimetableTargetPolicy.hitTimetable(currentResolvedScope()?.timetables.orEmpty(), start)
            ?: return emptyList()
        return weekOptions(mondayOf(table.startTime.time), table.endTime.time)
    }

    fun navigateToWeek(mondayMillis: Long) {
        if (pageStart.value == mondayMillis) return
        batches.cancel()
        pageStart.value = mondayMillis
        viewportWeek.value = null
    }

    internal fun currentTimetableAndWeek(): Pair<Timetable?, Int?> {
        val start = pageStart.value ?: return null to null
        val table = TimetableTargetPolicy.hitTimetable(
            currentResolvedScope()?.timetables.orEmpty().filterNot(cn.limpu.hita.data.repository.TimetableVersionStore::isProjection), start)
        return table to table?.getWeekNumber(start)
    }

    private val timetableStyleLiveData: LiveData<TimetableStyleSheet> =
        timetableStyleRepository.getStyleSheetLiveData()

    /** 当前显示目标（独立课表或组合课表）；主课表/标题/添加事件的归属都经它。 */
    val resolvedScope: LiveData<ResolvedDisplayScope?> = scopeResolver.resolved
    val scopeReadState = scopeResolver.readState
    internal fun currentResolvedScope(): ResolvedDisplayScope? =
        (scopeReadState.value as? TodayReadState.Ready)?.value
    private val creatingBlank = MutableLiveData(false)
    val creatingBlankTimetable: LiveData<Boolean> = creatingBlank

    fun createBlankTimetable(completed: (Result<Unit>) -> Unit) {
        if (creatingBlank.value == true) return
        creatingBlank.value = true
        timetableRepository.actionNewTimetable {
            creatingBlank.value = false
            if (it.isSuccess) navigateToWeek(mondayOf(System.currentTimeMillis()))
            completed(it)
        }
    }
    val academicCalendarPeriods = academicCalendarRepository.periods
    val scopeOptions: LiveData<List<DisplayScopeResolver.ScopeOption>> = scopeResolver.options

    /** 显示目标内全部课程的存储色（subjectId → color）；颜色分配器输入,不随周导航变化。 */
    val scopeCourseColors: LiveData<Map<String, Int>> = scopeResolver.resolved.switchMap { scope ->
        if (scope == null || scope.timetableIds.isEmpty()) {
            return@switchMap MutableLiveData(emptyMap())
        }
        MTransformations.map(timetableRepository.getSubjectColorsOfTimetables(scope.timetableIds)) { colors ->
            colors.associate { it.id to it.color }
        }
    }

    fun selectScope(scope: DisplayScope) = scopeSelector.select(scope)

    /** Recenter the Room read after a week leaves the inner part of the buffer. */
    private val windowRequest = MediatorLiveData<TimetableWindowKey?>().apply {
        fun refresh() {
            val selected = activeWindowKey()
            val viewport = viewportWeek.value?.takeIf { it.selected == selected?.start }
            val next = selected?.let { if (viewport == null) it else it.copy(start = viewport.visible) }
            val previous = value
            if (previous != next && (next == null || previous?.covers(next, BUFFER_CENTER_TOLERANCE) != true)) {
                if (previous?.scope != next?.scope || previous?.ids != next?.ids) batches.cancel()
                value = next
            }
        }
        addSource(pageStart) { refresh() }
        addSource(viewportWeek) { refresh() }
        addSource(scopeReadState) { refresh() }
    }
    internal fun activeWindowKey(): TimetableWindowKey? {
        val scope = currentResolvedScope() ?: return null
        return TimetableWindowKey(pageStart.value ?: return null, scope.scope, scope.timetableIds)
    }

    internal val currentWindow: LiveData<EventStylePair> = MTransformations.switchMap(
        windowRequest.switchMap { query ->
            if (query == null) MutableLiveData()
            else timetableRepository.getEventsDuringWithColor(
                query.start - BUFFER_WEEKS * WEEK_MILLS,
                query.start + (BUFFER_WEEKS + 1) * WEEK_MILLS,
                query.ids,
            ).map { query to it }
        },
        timetableStyleLiveData,
    ) { MutableLiveData(EventStylePair(it.first.first, it.first.second, it.second)) }

    fun startRefresh() {
        viewModelScope.launch(Dispatchers.IO) { academicCalendarRepository.refresh() }
        timetableController.value = Trigger.actioning
    }

    /** 用户点开变更详情：信息类摘要查看后清除，待确认项保留。 */
    fun markChangeInfoViewed() {
        changeStore.markInfoViewed()
    }

    fun adoptIncomingCourse(termId: String, courseKey: String) {
        runDecision { sourceApplier.adoptCourse(termId, courseKey) }
    }

    fun dismissIncomingCourse(termId: String, courseKey: String) {
        runDecision { sourceApplier.dismissCourse(termId, courseKey) }
    }

    fun adoptHeldBatch() {
        runDecision { sourceApplier.adoptHeldBatch() }
    }

    fun dismissHeldBatch() {
        runDecision { sourceApplier.dismissHeldBatch() }
    }

    fun confirmPendingChanges(adopted: Set<String>, remember: Collection<String>) {
        runDecision { sourceApplier.applyPendingConfirmations(adopted, remember) }
    }

    private fun runDecision(block: () -> Unit) {
        val owner = viewOwner ?: return
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { block() }
                Result.success(Unit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure<Unit>(error)
            }
            result.exceptionOrNull()?.let { error ->
                LogUtils.e("timetable decision failed", error)
                batches.reportFailure(owner, error)
            }
        }
    }

    fun clearWallpaperPath() {
        timetableStyleRepository.putData(KEY_WALLPAPER_PATH, "")
    }

    fun addStartDate(offset: Long) {
        currentPageStartDate.value?.let {
            navigateToWeek(it + offset)
        }
    }

}

private const val BUFFER_WEEKS = 3
private const val BUFFER_CENTER_TOLERANCE = 1

private data class TimetableViewport(val selected: Long, val visible: Long)

internal data class TimetableWindowKey(val start: Long, val scope: DisplayScope, val ids: List<String>) {
    fun covers(page: TimetableWindowKey, radius: Int): Boolean =
        page.scope == scope && page.ids == ids &&
            page.start in (start - radius * WEEK_MILLS)..(start + radius * WEEK_MILLS)
}

/** Identity is assigned where the Room query starts, not when its events reach Compose. */
internal class EventStylePair(
    val key: TimetableWindowKey,
    val events: List<EventItem>,
    val style: TimetableStyleSheet,
) {
    fun eventsFor(page: TimetableWindowKey): List<EventItem>? {
        if (!key.covers(page, BUFFER_WEEKS)) return null
        return events.filter { it.from.time < page.start + WEEK_MILLS && it.to.time > page.start }
    }
}

internal fun mondayOf(ts: Long): Long = Calendar.getInstance().apply {
    timeInMillis = ts
    firstDayOfWeek = Calendar.MONDAY
    set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis
data class WeekOption(val week: Int, val mondayMillis: Long)

/** Inclusive Mondays from the term Monday through the last Monday that is still inside [endMillis]. */
internal fun weekOptions(termMondayMillis: Long, endMillis: Long): List<WeekOption> {
    if (endMillis < termMondayMillis) return emptyList()
    val count = Math.floorDiv(endMillis - termMondayMillis, WEEK_MILLS).toInt() + 1
    if (count <= 0) return emptyList()
    return List(count) { index ->
        WeekOption(week = index + 1, mondayMillis = termMondayMillis + index * WEEK_MILLS)
    }
}
