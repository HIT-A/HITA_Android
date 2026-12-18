package cn.limpu.hita.ui.main.timetable

import cn.limpu.hita.data.model.timetable.TimetableStyleSheet
import android.content.Context
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.stringResource
import cn.limpu.hita.data.repository.today.TodayReadState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import cn.limpu.hita.ui.main.timetable.compare.*
import cn.limpu.hita.data.repository.ResolvedDisplayScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.times
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.map
import cn.limpu.hita.data.repository.TimetableChangeState
import cn.limpu.hita.data.repository.isOccurrenceChange
import cn.limpu.hita.R
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.repository.TimetableDecisionItem
import cn.limpu.hita.data.repository.TimetableHeldBatch
import cn.limpu.hita.ui.design.HitaTheme
import cn.limpu.hita.ui.design.LocalCourseColorAssignments
import cn.limpu.hita.ui.design.TimetableColorAssigner
import cn.limpu.hita.ui.design.hitaColorToArgb
import cn.limpu.hita.ui.design.hitaCoursePalette
import com.limpu.style.ThemeTools
import cn.limpu.hita.ui.subject.SubjectBatchDeleteDialog
import cn.limpu.hita.ui.subject.SubjectBatchEditDialog

internal sealed interface TimetableTitleState {
    data class Single(val title: String) : TimetableTitleState
    data class Week(val title: String, val name: String) : TimetableTitleState
}

@Composable
internal fun TimetableRoute(
    viewModel: TimetableViewModel,
    onTitleState: (TimetableTitleState) -> Unit,
    onEventClick: (EventItem) -> Unit,
    onEventLongClick: (EventItem, IntOffset) -> Unit,
    onAddClick: (Int, TimePeriodInDay) -> Unit,
    onAdoptCourse: (TimetableDecisionItem) -> Unit,
    onDismissCourse: (TimetableDecisionItem) -> Unit,
    onAdoptBatch: (TimetableHeldBatch) -> Unit,
    onDismissBatch: (TimetableHeldBatch) -> Unit,
    onConfirmPending: (Set<String>, Set<String>) -> Unit,
    onManageTimetables: () -> Unit,
    onCreateBlank: () -> Unit,
    allowChangePrompt: Boolean,
    sourceDialogRequested: Boolean = false,
    onSourceDialogClosed: () -> Unit = {},
) {
    val context = LocalContext.current
    val currentPageStart by viewModel.currentPageStartDate.observeAsState(
        initial = viewModel.currentPageStartDate.value ?: mondayOf(System.currentTimeMillis())
    )
    val today = rememberTimetableDay()
    val thisMonday = mondayOf(today.toInstant().toEpochMilli())
    LaunchedEffect(thisMonday) { viewModel.refreshCurrentWeek(thisMonday) }
    val scopeReadState by viewModel.scopeReadState.observeAsState(TodayReadState.Loading)
    val resolvedScope = (scopeReadState as? TodayReadState.Ready)?.value
    val creatingBlank by viewModel.creatingBlankTimetable.observeAsState(false)
    val calendarPeriods by viewModel.academicCalendarPeriods.observeAsState(emptyList())
    val startTime by viewModel.startTimeLiveData.observeAsState(viewModel.currentStartTime())
    val periodLabel by viewModel.periodLabelLiveData.observeAsState(viewModel.isPeriodLabelEnabled())
    val wallpaperPath by viewModel.wallpaperPathLiveData.observeAsState(viewModel.wallpaperPath())
    val eveningHintEnabled by viewModel.eveningHintLiveData.observeAsState(viewModel.isEveningHintEnabled())
    val zoomCompressed by viewModel.zoomCompressedLiveData.observeAsState(viewModel.isZoomCompressed())
    val dateColorInt by viewModel.wallpaperDateColorLiveData.observeAsState(AndroidColor.WHITE)
    val labelColorInt by viewModel.wallpaperLabelColorLiveData.observeAsState(AndroidColor.WHITE)
    val cacheKey by viewModel.localCacheKey.observeAsState()
    val localRead by viewModel.currentLocalEvents.observeAsState(TodayReadState.Loading)
    val localWeeks = when (val read = localRead) {
        TodayReadState.Loading -> null
        is TodayReadState.Ready -> read.value
        is TodayReadState.Failed -> read.retained
    }?.takeIf { snapshot ->
        resolvedScope != null && snapshot.key == cacheKey && snapshot.key.scope == resolvedScope.scope &&
            snapshot.key.ids == resolvedScope.timetableIds
    }
    LaunchedEffect(localWeeks, currentPageStart, today.zone) {
        localWeeks?.prepareAround(currentPageStart, today.zone)
    }
    val windowStyle by viewModel.timetableStyleLiveData.observeAsState()

    LaunchedEffect(currentPageStart, resolvedScope, calendarPeriods) {
        onTitleState(buildTitleState(context, currentPageStart, resolvedScope, calendarPeriods))
    }
    if (resolvedScope == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (scopeReadState is TodayReadState.Ready) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.timetable_audit_empty))
                    TextButton(onClick = onManageTimetables, enabled = !creatingBlank) {
                        Text(stringResource(R.string.timetable_audit_import))
                    }
                    TextButton(onClick = onCreateBlank, enabled = !creatingBlank) {
                        Text(stringResource(R.string.timetable_add_blank))
                    }
                }
            } else CircularProgressIndicator()
        }
        return
    }

    val style = remember(windowStyle, startTime, periodLabel) {
        (windowStyle ?: TimetableStyleSheet()).copy(
            startTime = startTime,
            usePeriodLabel = periodLabel,
        )
    }

    // 课程色分配：按显示目标全量课程稳定占槽,同屏课程两两不同色;P5/Sumi 的全同色是设计意图,跳过。
    val scopeCourseColors by viewModel.scopeCourseColors.observeAsState(emptyMap())
    // 色板本身按主题记忆;每次重组重建 IntArray 会让下面的 remember 永远失效,
    // 进而把全量配色重算拖进任何一次状态变化。
    val paletteColors = hitaCoursePalette()
    val currentPaletteArgb = remember(paletteColors) {
        IntArray(paletteColors.size) { index -> hitaColorToArgb(paletteColors[index]) }
    }
    val colorAssignerEnabled = HitaTheme.preferenceStyle != ThemeTools.STYLE.P5 &&
        HitaTheme.preferenceStyle != ThemeTools.STYLE.SUMI
    val colorAssignments = rememberTimetableCourseColors(
        localWeeks?.unlinkedCourseColors.orEmpty(), scopeCourseColors, currentPaletteArgb, colorAssignerEnabled,
    )
    val showTodayFab = todayColumn(currentPageStart, today) == null

    val allChangeState by viewModel.changeStateLiveData.observeAsState()
    val sourceOwner by viewModel.timetableOwner.observeAsState()
    val scopeIds = resolvedScope?.timetableIds.orEmpty()
    val changeState = allChangeState?.copy(
        pendingUpdates = allChangeState?.pendingUpdates.orEmpty().filter {
            it.timetableId in scopeIds && it.ownerKey == sourceOwner
        },
        decisions = emptyList(), // Legacy decisions have no account identity; refresh must revalidate them.
        heldBatch = allChangeState?.heldBatch?.takeIf { it.timetableId in scopeIds && it.ownerKey == sourceOwner },
        info = null,
    )
    val batchState by viewModel.batches.state.collectAsState()
    // Capture the rendered form's identity, not the delegated State's value at callback time.
    val batchSession = batchState.session
    // MainTabHost 也会预加载相邻页，只有当前选中的页进入 RESUMED。
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    TimetableScreen(
        allowChangePrompt = allowChangePrompt && lifecycleState == Lifecycle.State.RESUMED && batchSession == null,
        onPromptShown = viewModel::markPromptShown,
        state = TimetableScreenState(showTodayFab, changeState, batchState),
        onReturnToCurrentWeek = { viewModel.navigateToWeek(mondayOf(System.currentTimeMillis())) },
        weekContent = {
            TimetableWeekPager(
                week = currentPageStart,
                onWeek = { previous, next ->
                    (viewModel.currentPageStartDate.value == previous).also { current ->
                        if (current) viewModel.navigateToWeek(next)
                    }
                },
            ) { date, scroll, selected, canInteract ->
                var cachedWeek by remember(localWeeks, date, today.zone) {
                    mutableStateOf(localWeeks?.cachedWeek(date, today.zone))
                }
                LaunchedEffect(localWeeks, date, today.zone) {
                    if (cachedWeek == null) cachedWeek = localWeeks?.week(date, today.zone)
                }
                val events = cachedWeek?.events.orEmpty()
                val schedule = remember(resolvedScope.timetables, date) {
                    TimetableTargetPolicy.scheduleTimetable(resolvedScope.timetables, date)?.scheduleStructure
                        ?: Timetable().scheduleStructure
                }
                val canEdit = remember(date, cacheKey, canInteract, viewModel) {
                    {
                        canInteract() && date == viewModel.currentPageStartDate.value &&
                            cacheKey != null && cacheKey == viewModel.localCacheKey.value
                    }
                }
                Box(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalCourseColorAssignments provides colorAssignments) {
                        TimetableWeekContent(
                            startDate = date,
                            today = today,
                            events = events,
                            cachedWeek = cachedWeek,
                            style = style,
                            scheduleStructure = schedule,
                            dateColor = if (wallpaperPath.isBlank()) MaterialTheme.colorScheme.onSurface else Color(dateColorInt),
                            labelColor = if (wallpaperPath.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else Color(labelColorInt),
                            onEventClick = { if (canEdit()) onEventClick(it) },
                            onEventLongClick = { event, at -> if (canEdit()) onEventLongClick(event, at) },
                            onAddClick = { day, period -> if (canEdit()) onAddClick(day, period) },
                            eveningHintEnabled = eveningHintEnabled,
                            compressed = zoomCompressed,
                            scrollState = scroll,
                            interactionsAllowed = canEdit,
                        )
                    }
                    if (selected && cachedWeek == null) {
                        if (localRead is TodayReadState.Failed) {
                            TextButton(viewModel::retryLocalEvents, Modifier.align(Alignment.Center)) {
                                Text(stringResource(R.string.timetable_share_retry))
                            }
                        } else CircularProgressIndicator(Modifier.align(Alignment.Center))
                    }
                }
            }
        },
        onAdoptCourse = onAdoptCourse,
        onDismissCourse = onDismissCourse,
        onAdoptBatch = onAdoptBatch,
        onDismissBatch = onDismissBatch,
        onConfirmPending = onConfirmPending,
        sourceDialogRequested = sourceDialogRequested,
        onSourceDialogClosed = onSourceDialogClosed,
        onCancelBatch = { viewModel.batches.cancel(batchSession) },
        onApplyBatch = { place, teacher, time, slots -> viewModel.batches.apply(batchSession, place, teacher, time, slots) },
        onDeleteBatch = { viewModel.batches.delete(batchSession) },
    )
}

@Composable
internal fun TimetableChangePrompt(
    state: TimetableChangeState,
    enabled: Boolean,
    requested: Boolean,
    onShown: (Set<String>) -> Unit,
    onClose: () -> Unit,
    onAdoptCourse: (TimetableDecisionItem) -> Unit,
    onDismissCourse: (TimetableDecisionItem) -> Unit,
    onAdoptBatch: (TimetableHeldBatch) -> Unit,
    onDismissBatch: (TimetableHeldBatch) -> Unit,
    onConfirmPending: (Set<String>, Set<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = remember(state.pendingUpdates) { state.pendingUpdates.flatMap { it.rows } }
    // 与 TimetableChangeDialog 的可见分区一致，不标记未展示的旧版决策。
    val keys = remember(state.pendingUpdates, state.heldBatch) {
        state.promptKeys(occurrencesOnly = rows.any { it.isOccurrenceChange() })
    }
    // 在弹窗外保存用户调整，切后台或重取同一批数据时不重置勾选。
    val choices = remember { mutableStateMapOf<Pair<String, Boolean>, Boolean>() }
    var open by remember { mutableStateOf(false) }
    var shownHere by remember(keys) { mutableStateOf(false) }
    val hasNew = !shownHere && keys.any { it !in state.shownPromptKeys }
    if (enabled && (requested || open || hasNew)) {
        LaunchedEffect(keys) {
            open = true
            shownHere = true
            if (hasNew) onShown(keys)
        }
        TimetableChangeDialog(
            state = state,
            onDismiss = {
                open = false
                shownHere = true
                choices.clear()
                onClose()
            },
            onAdoptCourse = onAdoptCourse,
            onDismissCourse = onDismissCourse,
            onAdoptBatch = onAdoptBatch,
            onDismissBatch = onDismissBatch,
            onConfirmPending = onConfirmPending,
            choices = choices,
        )
    }
    if (state.pendingCount > 0) {
        TimetableChangePill(
            pending = true,
            summary = sourceChangeSummary(rows).takeIf { it.isNotBlank() && state.heldBatch == null },
            count = state.pendingCount,
            onClick = { open = true },
            modifier = modifier,
        )
    }
}

private data class TimetableScreenState(
    val showToday: Boolean,
    val changes: TimetableChangeState?,
    val batch: TimetableBatchState,
)

@Composable
private fun TimetableScreen(
    state: TimetableScreenState,
    allowChangePrompt: Boolean,
    onPromptShown: (Set<String>) -> Unit,
    onReturnToCurrentWeek: () -> Unit,
    weekContent: @Composable () -> Unit,
    onAdoptCourse: (TimetableDecisionItem) -> Unit,
    onDismissCourse: (TimetableDecisionItem) -> Unit,
    onAdoptBatch: (TimetableHeldBatch) -> Unit,
    onDismissBatch: (TimetableHeldBatch) -> Unit,
    onConfirmPending: (Set<String>, Set<String>) -> Unit,
    sourceDialogRequested: Boolean = false,
    onSourceDialogClosed: () -> Unit = {},
    onCancelBatch: () -> Unit,
    onApplyBatch: (String?, String?, Triple<Int, Int, Int>?, Map<Triple<Int, Int, Int>, Triple<Int, Int, Int>>) -> Unit,
    onDeleteBatch: () -> Unit,
) {
    val changeState = state.changes
    Box(modifier = Modifier.fillMaxSize()) {
        weekContent()

        if (state.showToday) {
            FloatingActionButton(
                onClick = onReturnToCurrentWeek,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(
                        bottom = dimensionResource(R.dimen.bottom_navigation_height) + HitaTheme.tokens.spacing.lg,
                        start = HitaTheme.tokens.spacing.lg,
                        top = HitaTheme.tokens.spacing.lg,
                        end = HitaTheme.tokens.spacing.lg,
                    )
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_baseline_settings_backup_restore_24),
                    contentDescription = stringResource(R.string.timetable_audit_return_week),
                )
            }
        }

        if (changeState != null && (changeState.pendingCount > 0 || sourceDialogRequested)) {
            TimetableChangePrompt(
                state = changeState,
                enabled = allowChangePrompt,
                requested = sourceDialogRequested,
                onShown = onPromptShown,
                onClose = onSourceDialogClosed,
                onAdoptCourse = onAdoptCourse,
                onDismissCourse = onDismissCourse,
                onAdoptBatch = onAdoptBatch,
                onDismissBatch = onDismissBatch,
                onConfirmPending = onConfirmPending,
                modifier = Modifier.align(Alignment.BottomCenter).padding(
                    bottom = dimensionResource(R.dimen.bottom_navigation_height) + HitaTheme.tokens.spacing.lg + 44.dp,
                    start = HitaTheme.tokens.spacing.lg,
                    end = HitaTheme.tokens.spacing.lg,
                ),
            )
        }
        state.batch.session?.let { session -> key(session) {
            if (session.edit) {
                SubjectBatchEditDialog(
                    scope = session.editScope,
                    events = session.events,
                    timetable = session.timetable,
                    onDismiss = onCancelBatch,
                    onApply = onApplyBatch,
                )
            } else {
                SubjectBatchDeleteDialog(
                    scope = session.deleteScope,
                    count = session.events.size,
                hiding = session.events.all { it.isTeachingCourse() },
                    onDismiss = onCancelBatch,
                    onConfirm = onDeleteBatch,
                )
            }
        } }
    }
}

@Composable
private fun rememberTimetableCourseColors(
    unlinkedCourseColors: Map<String, Int>,
    scopeCourseColors: Map<String, Int>,
    currentPaletteArgb: IntArray,
    colorAssignerEnabled: Boolean,
): Map<String, Int>? {
    return remember(unlinkedCourseColors, scopeCourseColors, currentPaletteArgb, colorAssignerEnabled) {
        if (!colorAssignerEnabled) {
            null
        } else {
            val keys = LinkedHashSet<String>()
            val stored = HashMap<String, Int>()
            scopeCourseColors.forEach { (id, color) -> keys += id; stored[id] = color }
            unlinkedCourseColors.forEach { (name, color) ->
                keys += name
                stored.putIfAbsent(name, color)
            }
            TimetableColorAssigner.assign(keys, stored, currentPaletteArgb)
        }
    }
}

private fun buildTitleState(
    context: Context,
    currentPageStart: Long,
    scope: ResolvedDisplayScope?,
    periods: List<cn.limpu.hita.data.source.web.eas.AcademicCalendarPeriod>,
): TimetableTitleState {
    if (scope == null) {
        return TimetableTitleState.Single(context.getString(R.string.no_timetable))
    }
    val result = cn.limpu.hita.data.repository.TimetableCalendarTitle.resolve(scope.timetables, currentPageStart, periods)
    return TimetableTitleState.Week(
        title = when {
            result.week != null -> context.getString(R.string.week_title, result.week)
            result.vacation -> context.getString(R.string.holiday)
            else -> context.getString(R.string.outside_selected_term)
        },
        name = scope.name,
    )
}
