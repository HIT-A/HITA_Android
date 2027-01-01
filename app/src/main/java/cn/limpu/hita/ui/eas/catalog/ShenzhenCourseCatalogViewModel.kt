package cn.limpu.hita.ui.eas.catalog

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.asLiveData
import androidx.lifecycle.map
import androidx.lifecycle.switchMap
import androidx.lifecycle.viewModelScope
import com.limpu.component.data.DataState
import com.limpu.component.data.Trigger
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.EasQueryScope
import cn.limpu.hita.data.model.eas.EasTermKey
import cn.limpu.hita.data.model.eas.GraduateFilterOptions
import cn.limpu.hita.data.model.eas.GraduateSelectionCategory
import cn.limpu.hita.data.repository.GraduateCourseCatalogRepository
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogPage
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogItem
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogSource
import cn.limpu.hita.data.model.eas.ShenzhenCourseAttachment
import cn.limpu.hita.data.model.eas.ShenzhenHistoricalFailureReport
import cn.limpu.hita.data.model.eas.ShenzhenSelectionPool
import cn.limpu.hita.data.model.eas.ShenzhenSelectionPools
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.model.eas.CourseSelectionCourseResult
import cn.limpu.hita.data.model.eas.CourseSelectionCourseStatus
import cn.limpu.hita.data.model.eas.CourseSelectionJob
import cn.limpu.hita.data.model.eas.CourseSelectionJobStatus
import cn.limpu.hita.data.model.eas.ShenzhenSelectionAvailability
import cn.limpu.hita.data.repository.CourseSelectionJobCoordinator
import cn.limpu.hita.data.repository.CourseSelectionJobPolicy
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.repository.TimetableRepository
import cn.limpu.hita.data.repository.CourseSelectionDraft
import cn.limpu.hita.data.repository.CoursePlanConflictEngine
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.ui.eas.EASViewModel
import cn.limpu.hita.ui.eas.TermQueryLiveData
import cn.limpu.hita.ui.eas.mapTerms
import cn.limpu.hita.ui.eas.sessionBoundData
import cn.limpu.hita.ui.eas.FiniteEasQueryLiveData
import cn.limpu.hita.ui.eas.TermSelectionDisplaySource
import cn.limpu.hita.ui.eas.sameTermKey
import cn.limpu.hita.data.repository.TermQueryKind
import cn.limpu.hita.utils.TermUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import cn.limpu.hita.ui.eas.academicRefreshFailure
import cn.limpu.hita.ui.eas.withAcademicLoading

data class ShenzhenCourseCatalogQuery(
    val source: ShenzhenCourseCatalogSource,
    val term: TermItem,
    val pool: ShenzhenSelectionPool,
    val studentType: String,
    val keyword: String,
    val page: Int,
    val filters: cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters = cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters(),
)

data class ShenzhenHistoricalFailureRequest(
    val course: ShenzhenCourseCatalogItem,
    val term: TermItem,
    val studentType: String
)

enum class CourseSelectionScheduleValidation {
    VALID,
    TOO_SOON,
    TOO_FAR
}

enum class CourseSelectionCommandFailure {
    NO_TERM,
    NO_POOL,
    NO_COURSES,
    TOO_MANY_COURSES,
    SCHEDULE_TOO_SOON,
    SCHEDULE_TOO_FAR,
    CREATION_FAILED,
    CANNOT_CANCEL,
    CANNOT_CONFIRM,
    REMOTE_SELECTION_UNSUPPORTED,
    SELECTION_NOT_OPEN
}

sealed interface CourseSelectionCommandResult {
    data class Created(val jobId: String) : CourseSelectionCommandResult
    data class Rejected(val failure: CourseSelectionCommandFailure) : CourseSelectionCommandResult
}

object ShenzhenCourseSelectionUiPolicy {
    fun canSelect(course: ShenzhenCourseCatalogItem): Boolean =
        course.source == ShenzhenCourseCatalogSource.AVAILABLE

    fun pageOpenState(page: ShenzhenCourseCatalogPage?): Boolean? =
        page?.selectionAvailability?.isOpenForSelection

    /** 课程自身行级 sfkt 优先，缺省回退池/页级状态；只有明确 true 才允许选课提交。 */
    fun isCourseOpenForSelection(course: ShenzhenCourseCatalogItem, page: ShenzhenCourseCatalogPage?): Boolean =
        (course.selectionAvailability?.isOpenForSelection ?: pageOpenState(page)) == true

    fun canSubmitForCourse(course: ShenzhenCourseCatalogItem, page: ShenzhenCourseCatalogPage?): Boolean =
        canSelect(course) &&
            course.selectionRequestId.isNotBlank() &&
            isCourseOpenForSelection(course, page)

    fun validateSchedule(now: Long, scheduled: Long): CourseSelectionScheduleValidation {
        val delay = scheduled - now
        return when {
            delay < CourseSelectionJobPolicy.MIN_SCHEDULE_DELAY_MS ->
                CourseSelectionScheduleValidation.TOO_SOON
            delay > CourseSelectionJobPolicy.MAX_SCHEDULE_AHEAD_MS ->
                CourseSelectionScheduleValidation.TOO_FAR
            else -> CourseSelectionScheduleValidation.VALID
        }
    }
}

/** 一次定时选课确认所绑定的账号会话、学期、课程池和课程集合快照。 */
internal data class CourseSelectionScheduleTarget(
    val scope: EasQueryScope,
    val term: EasTermKey,
    val poolCode: String,
    val requestIds: Set<String>,
)

/**
 * 权限/设置往返后只有在目标完全没变时才继续确认。
 * 会话代次变化意味着期间发生过重新登录或切换账号，即使 ownerKey 相同也要重新开始。
 */
internal object CourseSelectionScheduleContinuity {
    fun isSameTarget(
        snapshot: CourseSelectionScheduleTarget?,
        current: CourseSelectionScheduleTarget?,
    ): Boolean = snapshot != null && snapshot == current
}

internal class ShenzhenCourseSelectionDraftState {
    private val selectedCoursesByRequestId = linkedMapOf<String, ShenzhenCourseCatalogItem>()

    fun toggle(course: ShenzhenCourseCatalogItem): Boolean {
        if (!ShenzhenCourseSelectionUiPolicy.canSelect(course)) return false
        val requestId = course.selectionRequestId
        if (requestId.isBlank()) return false
        if (selectedCoursesByRequestId.containsKey(requestId)) {
            selectedCoursesByRequestId.remove(requestId)
            return true
        }
        if (selectedCoursesByRequestId.size >= CourseSelectionJobPolicy.MAX_COURSES) return false
        selectedCoursesByRequestId[requestId] = course
        return true
    }

    fun clear() {
        selectedCoursesByRequestId.clear()
    }

    fun removeRequestIds(requestIds: Set<String>) {
        for (id in requestIds) selectedCoursesByRequestId.remove(id)
    }

    fun requestIds(): Set<String> = LinkedHashSet(selectedCoursesByRequestId.keys)

    fun selectedCourses(cards: List<ShenzhenCourseCatalogItem>): List<ShenzhenCourseCatalogItem> {
        val cardRequestIds = cards.mapNotNull { course ->
            course.selectionRequestId.takeIf(selectedCoursesByRequestId::containsKey)
        }
        val cardRequestIdSet = cardRequestIds.toSet()
        return (cardRequestIds + selectedCoursesByRequestId.keys.filterNot(cardRequestIdSet::contains))
            .mapNotNull(selectedCoursesByRequestId::get)
    }

    fun <T> create(
        cards: List<ShenzhenCourseCatalogItem>,
        create: (List<ShenzhenCourseCatalogItem>) -> T
    ): Result<T> = runCatching { create(selectedCourses(cards)) }
        .onSuccess { clear() }

    fun routeCancellation(jobId: String, cancel: (String) -> Boolean): Boolean =
        jobId.isNotBlank() && cancel(jobId)

    fun routeReadOnlyConfirmation(
        jobId: String,
        status: CourseSelectionJobStatus,
        confirm: (String) -> Unit
    ): Boolean {
        if (jobId.isBlank() || status in setOf(
                CourseSelectionJobStatus.WAITING,
                CourseSelectionJobStatus.RUNNING,
                CourseSelectionJobStatus.CANCELLED
            )
        ) {
            return false
        }
        confirm(jobId)
        return true
    }
}

@HiltViewModel
class ShenzhenCourseCatalogViewModel @Inject constructor(
    easRepo: EASRepository,
    private val timetableRepository: TimetableRepository,
    private val savedStateHandle: SavedStateHandle,
    private val courseSelectionJobCoordinator: CourseSelectionJobCoordinator
) : EASViewModel(easRepo) {
    companion object {
        private const val STATE_TERM_ID = "shenzhen_catalog_term_id"
        private const val STATE_TERM_YEAR = "shenzhen_catalog_term_year"
        private const val STATE_TERM_CODE = "shenzhen_catalog_term_code"
        private const val STATE_SOURCE = "shenzhen_catalog_source"
        private const val STATE_POOL = "shenzhen_catalog_pool"
        private const val STATE_STUDENT_TYPE = "shenzhen_catalog_student_type"
        private const val SINGLE_SUBMIT_COOLDOWN_MS = 2_000L
    }

    var pools: List<ShenzhenSelectionPool> = ShenzhenSelectionPools.all
        private set

    /** 实际会话是否为威海研究生；所有研究生分流都读取这一处。 */
    private val graduateCatalog = GraduateCourseCatalogRepository { easRepo.captureQuerySession() }
    val isGraduateCatalog: Boolean
        get() = easRepo.getEasToken().courseCatalogMode() == CourseCatalogMode.WEIHAI_GRADUATE

    /** 研究生动态选课类别（`xkgzszList`）；仅研究生模式使用。 */
    val graduateCategories = MutableLiveData<List<GraduateSelectionCategory>>(emptyList())
    val graduateFilters = MutableLiveData<GraduateFilterOptions?>(null)
    private val graduateCategoryId = MutableLiveData<String?>(null)
    private val graduateCampusId = MutableLiveData("")
    private val graduateCollegeId = MutableLiveData("")

    private val termQueries = TermQueryLiveData(viewModelScope, easRepo.querySessions,
        createRequest = {
            easRepo.createTermQueryRequest(
                kind = if (isGraduateCatalog) TermQueryKind.ACADEMIC
                else TermQueryKind.SHENZHEN_SELECTION_WEB
            )
        },
        transform = { session, state -> state.mapTerms {
            if (session.campus == EASToken.Campus.WEIHAI && session.studentType == EASToken.TYPE.GRAD) {
                TermUtils.filterTermsForGraduate(it)
            } else {
                TermUtils.filterTermsForStudent(it, session.grade, session.calendarYear, session.calendarMonth)
            }
        } },
        onSessionChanged = {
            pendingCoursePlanProjection = false
            clearSubmissionDraft()
            savedStateHandle.remove<String>(STATE_TERM_ID)
            savedStateHandle.remove<String>(STATE_TERM_YEAR)
            savedStateHandle.remove<String>(STATE_TERM_CODE)
            // Avoid emitting a duplicate null term. The planning preview can be
            // rendered before the first session update settles, and switchMap
            // would otherwise replace its terminal state with a fresh NOTHING
            // source even though no term was selected in the first place.
            if (selectedTermLiveData.value != null) {
                selectedTermLiveData.value = null
            }
            selectedTermDisplay.updateOptions(emptyList())
            queryLiveData.value = null
            courseSelectionDraftLiveData.value = null
            _inlineSubmissionResultsLiveData.value = emptyMap()
            _activeDirectJobIdLiveData.value = null
            followedSectionIdsLiveData.value = emptySet()
            attachmentCourseLiveData.value = null
            historicalFailureRequestLiveData.value = null
            graduateCategories.value = emptyList()
            graduateFilters.value = null
            graduateCategoryId.value = null
            graduateCampusId.value = ""
            graduateCollegeId.value = ""
        },
        onResult = { _, state -> if (state.state == DataState.STATE.SUCCESS) reconcileTerms(state.data.orEmpty()) },
    )
    val termsLiveData: LiveData<DataState<List<TermItem>>> = termQueries

    val selectedTermLiveData = MutableLiveData<TermItem?>()
    internal val selectedTermDisplay = TermSelectionDisplaySource(selectedTermLiveData)
    val sourceLiveData = MutableLiveData(
        savedStateHandle.get<String>(STATE_SOURCE)
            ?.let { runCatching { ShenzhenCourseCatalogSource.valueOf(it) }.getOrNull() }
            ?: ShenzhenCourseCatalogSource.AVAILABLE
    )
    val selectedPoolLiveData = MutableLiveData(
        pools.firstOrNull { it.code == savedStateHandle.get<String>(STATE_POOL) }
            ?: pools.first { it.code == "xx-b-b" }
    )
    val studentTypeLiveData = MutableLiveData(
        savedStateHandle.get<String>(STATE_STUDENT_TYPE)
            ?: easRepo.getEasToken().getStudentType()
    )
    val queryLiveData = MutableLiveData<ShenzhenCourseCatalogQuery?>()
    val followedSectionIdsLiveData = MutableLiveData<Set<String>>(emptySet())
    val startDateLiveData: LiveData<DataState<java.util.Calendar>> = selectedTermLiveData.switchMap { term ->
        if (term == null) MutableLiveData(DataState(DataState.STATE.NOTHING))
        else if (isGraduateCatalog) {
            val session = easRepo.captureQuerySession()
            FiniteEasQueryLiveData(viewModelScope, session) { easRepo.getStartDateOfTermOnce(session, term) }
        } else {
            val session = easRepo.captureQuerySession()
            FiniteEasQueryLiveData(viewModelScope, session) { easRepo.getShenzhenCoursePlanningStartDateOnce(session, term) }
        }
    }
    val scheduleStructureLiveData: LiveData<DataState<MutableList<TimePeriodInDay>>> = selectedTermLiveData.switchMap { term ->
        if (term == null) MutableLiveData(DataState(DataState.STATE.NOTHING))
        else if (isGraduateCatalog) {
            val session = easRepo.captureQuerySession()
            FiniteEasQueryLiveData(viewModelScope, session) {
                easRepo.getScheduleStructureOnce(session, term, isUndergraduate = false)
            }
        } else {
            val session = easRepo.captureQuerySession()
            FiniteEasQueryLiveData(viewModelScope, session) { easRepo.getShenzhenCoursePlanningScheduleStructureOnce(session, term) }
        }
    }
    val selectedCoursesLiveData: LiveData<DataState<List<ShenzhenCourseCatalogItem>>> = selectedTermLiveData.switchMap { term ->
        if (term == null) MutableLiveData(DataState(DataState.STATE.NOTHING))
        else if (isGraduateCatalog) {
            val session = easRepo.captureQuerySession()
            FiniteEasQueryLiveData(viewModelScope, session) {
                graduateCatalog.selectedCourses(session, term).let { state ->
                    if (state.state != DataState.STATE.SUCCESS) {
                        DataState(state.state, state.message)
                    } else {
                        val selected = state.data
                        if (selected != null) {
                            graduateCategories.postValue(selected.categories)
                            if (graduateCategoryId.value.isNullOrBlank() && selected.categories.isNotEmpty()) {
                                graduateCategoryId.postValue(selected.categories.first().id)
                                submitQuery(page = 1)
                            } else if (graduateCategoryId.value == null && selected.categories.isEmpty()) {
                                // 无动态类别时用空类别查询参数，但仍需发起一次候选查询。
                                graduateCategoryId.postValue("")
                                submitQuery(page = 1)
                            }
                        }
                        DataState(
                            selected?.rows.orEmpty().map { row ->
                                GraduateCourseCatalogRepository.card(row, selected?.categories?.find { it.id == row.selectionMode })
                            },
                            DataState.STATE.SUCCESS,
                        )
                    }
                }
            }
        } else easRepo.sessionBoundData { easRepo.getShenzhenSelectedCourses(term) }
    }
    val courseSelectionDraftLiveData = MutableLiveData<CourseSelectionDraft?>()
    val coursePlanActionLiveData = MediatorLiveData<DataState<CourseSelectionDraft>>()
    private var coursePlanActionSource: LiveData<DataState<CourseSelectionDraft>>? = null
    val coursePlanProjectionActionLiveData =
        MediatorLiveData<DataState<TimetableRepository.CoursePlanProjectionResult>>()
    private var coursePlanProjectionActionSource:
        LiveData<DataState<TimetableRepository.CoursePlanProjectionResult>>? = null
    private var pendingCoursePlanProjection = false
    val followActionLiveData = MediatorLiveData<DataState<Boolean>>()
    private var followActionSource: LiveData<DataState<Boolean>>? = null

    init {
        coursePlanProjectionActionLiveData.addSource(selectedCoursesLiveData) {
            continuePendingCoursePlanProjection()
        }
        coursePlanProjectionActionLiveData.addSource(startDateLiveData) {
            continuePendingCoursePlanProjection()
        }
        coursePlanProjectionActionLiveData.addSource(scheduleStructureLiveData) {
            continuePendingCoursePlanProjection()
        }
    }

    val coursesLiveData: LiveData<DataState<ShenzhenCourseCatalogPage>> = queryLiveData.switchMap { query ->
        if (query == null) return@switchMap MutableLiveData(DataState(DataState.STATE.NOTHING))
        if (isGraduateCatalog) {
            val session = easRepo.captureQuerySession()
            FiniteEasQueryLiveData(viewModelScope, session) {
                val state = when (query.source) {
                    ShenzhenCourseCatalogSource.AVAILABLE -> graduateCatalog.candidates(
                        term = query.term,
                        categoryId = graduateCategoryId.value.orEmpty(),
                        keyword = query.keyword,
                        campusId = graduateCampusId.value.orEmpty(),
                        collegeId = graduateCollegeId.value.orEmpty(),
                        page = query.page,
                        session = session,
                    )
                    ShenzhenCourseCatalogSource.SCHOOL -> graduateCatalog.schoolCourses(
                        term = query.term,
                        keyword = query.keyword,
                        campusId = graduateCampusId.value.orEmpty(),
                        page = query.page,
                        session = session,
                    )
                }
                if (state.state == DataState.STATE.SUCCESS) {
                    DataState(
                        GraduateCourseCatalogRepository.catalogPage(state.data!!, graduateCategories.value.orEmpty()),
                        DataState.STATE.SUCCESS,
                    )
                } else DataState(state.state, state.message)
            }
        } else easRepo.sessionBoundData { when (query.source) {
            ShenzhenCourseCatalogSource.AVAILABLE -> easRepo.queryShenzhenAvailableCourses(
                query.term,
                query.pool,
                query.keyword,
                query.page,
                filters = query.filters,
            )
            ShenzhenCourseCatalogSource.SCHOOL -> easRepo.queryShenzhenSchoolCourses(
                query.term,
                query.studentType,
                query.keyword,
                query.page
            )
        } }.withAcademicLoading().map { state ->
            val dynamicPools = state.data?.availablePools
            if (state.state == DataState.STATE.SUCCESS && !dynamicPools.isNullOrEmpty()) {
                pools = dynamicPools
            }
            state
        }
    }

    private val submissionDraftState = ShenzhenCourseSelectionDraftState()
    private var scheduleTarget: CourseSelectionScheduleTarget? = null

    /** 记下这次确认的完整目标；授权/设置往返后据此判断是否还能沿用同一份选择。 */
    internal fun beginScheduleConfirmation(): Boolean {
        scheduleTarget = currentScheduleTarget()
        return scheduleTarget != null
    }

    internal fun isScheduleConfirmationCurrent(): Boolean =
        CourseSelectionScheduleContinuity.isSameTarget(scheduleTarget, currentScheduleTarget())

    internal fun cancelScheduleConfirmation() {
        scheduleTarget = null
    }

    private fun currentScheduleTarget(): CourseSelectionScheduleTarget? {
        if (isGraduateCatalog || sourceLiveData.value != ShenzhenCourseCatalogSource.AVAILABLE) return null
        val scope = easRepo.captureQuerySession().scope
        if (!scope.loggedIn) return null
        if (scope.ownerKey == null) return null
        val term = selectedTermDisplay.current() ?: return null
        val pool = selectedPoolLiveData.value ?: return null
        val requests = submissionDraftState.requestIds()
        if (requests.isEmpty()) return null
        return CourseSelectionScheduleTarget(
            scope = scope,
            term = EasTermKey.of(term),
            poolCode = pool.code,
            requestIds = requests,
        )
    }
    private val _inlineSubmissionResultsLiveData =
        MutableLiveData<Map<String, CourseSelectionCourseResult>>(emptyMap())
    val inlineSubmissionResultsLiveData: LiveData<Map<String, CourseSelectionCourseResult>> =
        _inlineSubmissionResultsLiveData
    private val _isDirectSubmittingLiveData = MutableLiveData(false)
    val isDirectSubmittingLiveData: LiveData<Boolean> = _isDirectSubmittingLiveData
    private val _activeDirectJobIdLiveData = MutableLiveData<String?>(null)
    val activeDirectJobIdLiveData: LiveData<String?> = _activeDirectJobIdLiveData
    private val singleSubmitCooldowns = HashMap<String, Long>()

    val selectedForSubmissionLiveData = MutableLiveData<Set<String>>(emptySet())
    val selectedSubmissionCoursesLiveData = MediatorLiveData<List<ShenzhenCourseCatalogItem>>().apply {
        addSource(selectedForSubmissionLiveData) { value = selectedSubmissionCoursesInCardOrder() }
        addSource(coursesLiveData) { value = selectedSubmissionCoursesInCardOrder() }
    }
    val selectionJobsLiveData: LiveData<List<CourseSelectionJob>> =
        courseSelectionJobCoordinator.jobs.asLiveData()
    private val _selectionCommandEventLiveData = MutableLiveData<CourseSelectionCommandResult?>()
    val selectionCommandEventLiveData: LiveData<CourseSelectionCommandResult?> =
        _selectionCommandEventLiveData
    private val attachmentCourseLiveData = MutableLiveData<ShenzhenCourseCatalogItem?>()
    val attachmentsLiveData: LiveData<DataState<List<ShenzhenCourseAttachment>>> =
        attachmentCourseLiveData.switchMap { course ->
            if (course == null) MutableLiveData(DataState(DataState.STATE.NOTHING))
            else easRepo.sessionBoundData { easRepo.getShenzhenCourseAttachments(course) }
        }
    private val historicalFailureRequestLiveData =
        MutableLiveData<ShenzhenHistoricalFailureRequest?>()
    val historicalFailureLiveData: LiveData<DataState<ShenzhenHistoricalFailureReport>> =
        historicalFailureRequestLiveData.switchMap { request ->
            if (request == null) return@switchMap MutableLiveData(DataState(DataState.STATE.NOTHING))
            easRepo.sessionBoundData { easRepo.getShenzhenHistoricalTeacherFailureRates(
                request.term,
                request.studentType,
                request.course
            ) }
        }

    fun startRefresh() {
        // Reload the actual query. Re-selecting an unchanged term does not submit it again.
        val needsTerms = academicRefreshFailure(termsLiveData.value) != null
        if (academicRefreshFailure(selectedCoursesLiveData.value) != null) {
            selectedTermDisplay.current()?.let { selectedTermLiveData.value = it }
        }
        if (!retry() || needsTerms) termQueries.refresh()
    }

    fun reconcileTerms(terms: List<TermItem>) {
        selectedTermDisplay.updateOptions(terms)
        if (terms.isEmpty()) {
            selectedTermLiveData.value = null
            queryLiveData.value = null
            clearSubmissionDraft()
            return
        }
        val current = selectedTermLiveData.value
        val year = current?.yearCode ?: savedStateHandle.get<String>(STATE_TERM_YEAR)
        val code = current?.termCode ?: savedStateHandle.get<String>(STATE_TERM_CODE)
        val legacyId = if (year == null || code == null) savedStateHandle.get<String>(STATE_TERM_ID) else null
        val selected = terms.firstOrNull { it.yearCode == year && it.termCode == code }
            ?: terms.firstOrNull { it.id == legacyId }
            ?: terms.firstOrNull { it.isCurrent }
            ?: terms.firstOrNull()
            ?: return
        selectTerm(selected, resetPage = true)
    }

    fun selectTerm(term: TermItem, resetPage: Boolean = true) {
        selectedTermDisplay.updateTerm(term)
        savedStateHandle[STATE_TERM_ID] = term.id
        savedStateHandle[STATE_TERM_YEAR] = term.yearCode
        savedStateHandle[STATE_TERM_CODE] = term.termCode
        if (sameTermKey(selectedTermLiveData.value, term)) return
        clearSubmissionDraft()
        selectedTermLiveData.value = term
        followedSectionIdsLiveData.value = timetableRepository.followedSchoolSectionIds(term)
        courseSelectionDraftLiveData.value = timetableRepository.courseSelectionDraft(term)
        submitQuery(page = if (resetPage) 1 else queryLiveData.value?.page ?: 1)
    }

    fun selectGraduateCategory(categoryId: String) {
        graduateCategoryId.value = categoryId
        submitQuery(page = 1)
    }

    fun selectGraduateCampus(campusId: String) {
        graduateCampusId.value = campusId
        submitQuery(page = 1)
    }

    fun selectGraduateCollege(collegeId: String) {
        graduateCollegeId.value = collegeId
        submitQuery(page = 1)
    }

    fun loadGraduateFilters() {
        val term = selectedTermDisplay.current() ?: return
        val session = easRepo.captureQuerySession()
        viewModelScope.launch {
            val state = graduateCatalog.filters(term, session)
            if (state.state == DataState.STATE.SUCCESS) graduateFilters.value = state.data
        }
    }

    fun selectSource(source: ShenzhenCourseCatalogSource) {
        if (sourceLiveData.value != source) clearSubmissionDraft()
        sourceLiveData.value = source
        savedStateHandle[STATE_SOURCE] = source.name
        submitQuery(page = 1)
    }

    fun selectPool(pool: ShenzhenSelectionPool) {
        if (selectedPoolLiveData.value?.code != pool.code) clearSubmissionDraft()
        selectedPoolLiveData.value = pool
        savedStateHandle[STATE_POOL] = pool.code
        submitQuery(page = 1)
    }

    fun selectStudentType(studentType: String) {
        studentTypeLiveData.value = studentType
        savedStateHandle[STATE_STUDENT_TYPE] = studentType
        submitQuery(page = 1)
    }

    fun search(keyword: String) {
        submitQuery(keyword = keyword.trim(), page = 1)
    }

    val selectionFiltersLiveData = MutableLiveData(cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters())

    fun setIgnoreConflicting(enabled: Boolean) {
        val current = selectionFiltersLiveData.value ?: cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters()
        if (current.ignoreConflicting == enabled) return
        selectionFiltersLiveData.value = current.copy(ignoreConflicting = enabled)
        submitQuery(page = 1)
    }

    fun setIgnoreZeroCapacity(enabled: Boolean) {
        val current = selectionFiltersLiveData.value ?: cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters()
        if (current.ignoreZeroCapacity == enabled) return
        selectionFiltersLiveData.value = current.copy(ignoreZeroCapacity = enabled)
        submitQuery(page = 1)
    }

    fun setCourseCategory(code: String) {
        val current = selectionFiltersLiveData.value ?: cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters()
        val normalized = code.trim()
        if (current.courseCategoryCode == normalized) return
        selectionFiltersLiveData.value = current.copy(courseCategoryCode = normalized)
        submitQuery(page = 1)
    }

    private fun currentSubmissionFilterOverrides(): Map<String, String> =
        (selectionFiltersLiveData.value ?: cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters()).submissionFlagOverrides()

    fun previousPage() {
        val current = queryLiveData.value ?: return
        if (current.page > 1) submitQuery(page = current.page - 1)
    }

    fun nextPage() {
        val current = queryLiveData.value ?: return
        val page = coursesLiveData.value?.data ?: return
        if (page.hasNextPage) submitQuery(page = current.page + 1)
    }

    fun retry(): Boolean {
        val query = queryLiveData.value ?: return false
        val term = selectedTermDisplay.current()?.takeIf { sameTermKey(it, query.term) } ?: return false
        queryLiveData.value = query.copy(term = term, filters = selectionFiltersLiveData.value ?: query.filters)
        return true
    }

    fun toggleCourseForSubmission(course: ShenzhenCourseCatalogItem): Boolean {
        if (!submissionDraftState.toggle(course)) {
            if (
                ShenzhenCourseSelectionUiPolicy.canSelect(course) &&
                course.selectionRequestId.isNotBlank() &&
                course.selectionRequestId !in submissionDraftState.requestIds() &&
                submissionDraftState.requestIds().size >= CourseSelectionJobPolicy.MAX_COURSES
            ) {
                publishSelectionCommand(CourseSelectionCommandResult.Rejected(
                    CourseSelectionCommandFailure.TOO_MANY_COURSES
                ))
            }
            return false
        }
        publishSubmissionSelection()
        return true
    }

    fun clearSubmissionDraft() {
        submissionDraftState.clear()
        singleSubmitCooldowns.clear()
        _inlineSubmissionResultsLiveData.value = emptyMap()
        _activeDirectJobIdLiveData.value = null
        publishSubmissionSelection()
    }

    /** 单课一键直选：开放中才允许，2 秒防连点冷却；已选中的课程不再重复提交。 */
    fun submitSingleCourseDirect(course: ShenzhenCourseCatalogItem) {
        if (isGraduateCatalog || _isDirectSubmittingLiveData.value == true) return
        val page = coursesLiveData.value?.data ?: return
        if (!ShenzhenCourseSelectionUiPolicy.canSubmitForCourse(course, page)) {
            publishSelectionCommand(CourseSelectionCommandResult.Rejected(CourseSelectionCommandFailure.SELECTION_NOT_OPEN))
            return
        }
        if (isCourseSelectedInEas(course)) return
        val now = System.currentTimeMillis()
        val last = singleSubmitCooldowns[course.selectionRequestId] ?: 0L
        if (now - last < SINGLE_SUBMIT_COOLDOWN_MS) return
        singleSubmitCooldowns[course.selectionRequestId] = now
        launchDirectSubmission(listOf(course))
    }

    /** 底部「立即选课」：前台直发草稿勾选课程并自动核对，不走前台服务与通知权限。 */
    fun submitSelectedDraftDirect() {
        if (isGraduateCatalog || _isDirectSubmittingLiveData.value == true) return
        val page = coursesLiveData.value?.data
        if (ShenzhenCourseSelectionUiPolicy.pageOpenState(page) != true) {
            publishSelectionCommand(CourseSelectionCommandResult.Rejected(CourseSelectionCommandFailure.SELECTION_NOT_OPEN))
            return
        }
        if (selectedTermDisplay.current() == null) {
            publishSelectionCommand(CourseSelectionCommandResult.Rejected(CourseSelectionCommandFailure.NO_TERM))
            return
        }
        val cards = page?.items.orEmpty()
        val courses = submissionDraftState.selectedCourses(cards)
            .filter { it.selectionRequestId.isNotBlank() && !isCourseSelectedInEas(it) }
        if (courses.isEmpty()) {
            publishSelectionCommand(CourseSelectionCommandResult.Rejected(CourseSelectionCommandFailure.NO_COURSES))
            return
        }
        launchDirectSubmission(courses)
    }

    private fun isCourseSelectedInEas(course: ShenzhenCourseCatalogItem): Boolean {
        val selected = selectedCoursesLiveData.value?.data.orEmpty()
        return selected.any {
            (course.taskId.isNotBlank() && it.taskId == course.taskId) ||
                (course.selectionRequestId.isNotBlank() && it.selectionRequestId == course.selectionRequestId)
        }
    }

    private fun launchDirectSubmission(courses: List<ShenzhenCourseCatalogItem>) {
        val term = selectedTermDisplay.current() ?: run {
            publishSelectionCommand(CourseSelectionCommandResult.Rejected(CourseSelectionCommandFailure.NO_TERM))
            return
        }
        val pool = selectedPoolLiveData.value ?: run {
            publishSelectionCommand(CourseSelectionCommandResult.Rejected(CourseSelectionCommandFailure.NO_POOL))
            return
        }
        _isDirectSubmittingLiveData.value = true
        viewModelScope.launch {
            try {
                val finalJob = courseSelectionJobCoordinator.submitDirectInForeground(
                    term, pool, courses, filterOverrides = currentSubmissionFilterOverrides(),
                ) { progress ->
                    _activeDirectJobIdLiveData.postValue(progress.id)
                    _inlineSubmissionResultsLiveData.postValue(mapJobResultsByRequestId(progress))
                }
                _activeDirectJobIdLiveData.value = finalJob.id
                _inlineSubmissionResultsLiveData.value = mapJobResultsByRequestId(finalJob)

                val confirmedRequestIds = finalJob.results
                    .filter { it.status == CourseSelectionCourseStatus.CONFIRMED }
                    .mapNotNull { result ->
                        finalJob.courses.firstOrNull { it.courseId == result.courseId }?.requestId
                    }
                    .toSet()
                if (confirmedRequestIds.isNotEmpty()) {
                    submissionDraftState.removeRequestIds(confirmedRequestIds)
                    publishSubmissionSelection()
                }
                // 刷新已选课程与当前页选课人数/标识。
                selectedTermLiveData.value = term
                retry()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                publishSelectionCommand(CourseSelectionCommandResult.Rejected(CourseSelectionCommandFailure.CREATION_FAILED))
            } finally {
                _isDirectSubmittingLiveData.value = false
            }
        }
    }

    /** 只读核对：只重新查询教务已选并更新结果，绝不重发选课请求。 */
    fun reconfirmDirectResults() {
        val jobId = _activeDirectJobIdLiveData.value ?: return
        viewModelScope.launch {
            try {
                courseSelectionJobCoordinator.confirm(jobId)
                val updated = courseSelectionJobCoordinator.jobs.value.firstOrNull { it.id == jobId }
                if (updated != null) {
                    _inlineSubmissionResultsLiveData.value = mapJobResultsByRequestId(updated)
                }
                selectedTermDisplay.current()?.let { selectedTermLiveData.value = it }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                publishSelectionCommand(CourseSelectionCommandResult.Rejected(CourseSelectionCommandFailure.CANNOT_CONFIRM))
            }
        }
    }

    private fun mapJobResultsByRequestId(job: CourseSelectionJob): Map<String, CourseSelectionCourseResult> {
        val byId = job.courses.associateBy { it.courseId }
        val out = LinkedHashMap<String, CourseSelectionCourseResult>()
        for (result in job.results) {
            val reqId = byId[result.courseId]?.requestId ?: continue
            if (reqId.isNotBlank()) out[reqId] = result
        }
        return out
    }

    fun createImmediateSelectionJob(): CourseSelectionCommandResult = createSelectionJob { term, pool, courses ->
        courseSelectionJobCoordinator.createImmediate(term, pool, courses)
    }

    fun createScheduledSelectionJob(scheduledAtMillis: Long): CourseSelectionCommandResult {
        val validation = ShenzhenCourseSelectionUiPolicy.validateSchedule(
            now = System.currentTimeMillis(),
            scheduled = scheduledAtMillis
        )
        if (validation != CourseSelectionScheduleValidation.VALID) {
            return publishSelectionCommand(CourseSelectionCommandResult.Rejected(
                validation.toCommandFailure()
            ))
        }
        return createSelectionJob { term, pool, courses ->
            courseSelectionJobCoordinator.createScheduled(term, pool, courses, scheduledAtMillis)
        }
    }

    fun cancelSelectionJob(jobId: String): Boolean {
        val cancelled = submissionDraftState.routeCancellation(
            jobId,
            courseSelectionJobCoordinator::cancel
        )
        if (!cancelled) {
            publishSelectionCommand(CourseSelectionCommandResult.Rejected(
                CourseSelectionCommandFailure.CANNOT_CANCEL
            ))
        }
        return cancelled
    }

    fun confirmSelectionJob(jobId: String): Boolean {
        val job = courseSelectionJobCoordinator.jobs.value.firstOrNull { it.id == jobId }
            ?: return false
        var confirmationJobId: String? = null
        if (!submissionDraftState.routeReadOnlyConfirmation(jobId, job.status) { confirmationJobId = it }) return false
        viewModelScope.launch {
            try {
                courseSelectionJobCoordinator.confirm(checkNotNull(confirmationJobId))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                publishSelectionCommand(CourseSelectionCommandResult.Rejected(
                    CourseSelectionCommandFailure.CANNOT_CONFIRM
                ))
            }
        }
        return true
    }

    fun consumeSelectionCommandEvent() {
        _selectionCommandEventLiveData.value = null
    }

    fun retryCoursePlanPreviewDependencies(): Boolean {
        val term = selectedTermDisplay.current() ?: return false
        selectedTermLiveData.value = term
        return true
    }

    fun loadAttachments(course: ShenzhenCourseCatalogItem) {
        if (isGraduateCatalog) return
        attachmentCourseLiveData.value = course
    }

    fun retryAttachments(): Boolean {
        val course = attachmentCourseLiveData.value ?: return false
        attachmentCourseLiveData.value = course.copy()
        return true
    }

    fun loadHistoricalFailureRates(course: ShenzhenCourseCatalogItem): Boolean {
        if (isGraduateCatalog) return false
        val term = selectedTermDisplay.current() ?: return false
        historicalFailureRequestLiveData.value = ShenzhenHistoricalFailureRequest(
            course = course,
            term = term,
            studentType = studentTypeLiveData.value ?: "1"
        )
        return true
    }

    fun retryHistoricalFailureRates(): Boolean {
        val request = historicalFailureRequestLiveData.value ?: return false
        val term = selectedTermDisplay.current()?.takeIf { sameTermKey(it, request.term) } ?: return false
        historicalFailureRequestLiveData.value = request.copy(term = term)
        return true
    }

    fun toggleFollow(course: ShenzhenCourseCatalogItem): Boolean {
        val term = selectedTermDisplay.current() ?: return false
        val startDate = startDateLiveData.value?.data ?: return false
        val schedule = scheduleStructureLiveData.value?.data ?: return false
        val id = course.taskId.ifBlank { course.id }
        val followed = id !in followedSectionIdsLiveData.value.orEmpty()
        followActionSource?.let(followActionLiveData::removeSource)
        val source = timetableRepository.setSchoolSectionFollowed(
            course = course,
            term = term,
            termStartMillis = startDate.timeInMillis,
            schedule = schedule,
            followed = followed
        )
        followActionSource = source
        followActionLiveData.addSource(source) { state ->
            followActionLiveData.value = state
            if (state.state == DataState.STATE.SUCCESS) {
                followedSectionIdsLiveData.value = timetableRepository.followedSchoolSectionIds(term)
                followActionLiveData.removeSource(source)
                followActionSource = null
            }
        }
        return true
    }

    fun toggleCoursePlanCourse(course: ShenzhenCourseCatalogItem): Boolean {
        val term = selectedTermDisplay.current() ?: return false
        val selected = selectedCoursesLiveData.value?.data.orEmpty()
        val draft = courseSelectionDraftLiveData.value ?: timetableRepository.courseSelectionDraft(term)
        val id = course.taskId.ifBlank { course.id }
        runCoursePlanAction(
            timetableRepository.setCoursePlanCourse(
                course,
                term,
                startDateLiveData.value?.data?.timeInMillis,
                scheduleStructureLiveData.value?.data,
                selected,
                id !in draft.courseIds
            )
        )
        return true
    }

    fun setCoursePlanProjectionEnabled(enabled: Boolean): Boolean {
        val term = selectedTermDisplay.current() ?: return false
        coursePlanProjectionActionSource?.let(coursePlanProjectionActionLiveData::removeSource)
        coursePlanProjectionActionSource = null
        if (enabled) {
            planningDependencyFailure()?.let { message ->
                pendingCoursePlanProjection = false
                coursePlanProjectionActionLiveData.value = DataState(
                    DataState.STATE.FETCH_FAILED,
                    message
                )
                return true
            }
            if (!planningDependenciesReady()) {
                pendingCoursePlanProjection = true
                coursePlanProjectionActionLiveData.value = DataState(
                    DataState.STATE.LOADING,
                    "正在读取已选课程、第一教学周日期与作息"
                )
                return true
            }
        }
        pendingCoursePlanProjection = false
        startCoursePlanProjectionAction(term, enabled)
        return true
    }

    private fun continuePendingCoursePlanProjection() {
        if (!pendingCoursePlanProjection) return
        planningDependencyFailure()?.let { message ->
            pendingCoursePlanProjection = false
            coursePlanProjectionActionSource = null
            coursePlanProjectionActionLiveData.value = DataState(
                DataState.STATE.FETCH_FAILED,
                message
            )
            return
        }
        if (!planningDependenciesReady()) return
        val term = selectedTermDisplay.current() ?: return
        pendingCoursePlanProjection = false
        startCoursePlanProjectionAction(term, enabled = true)
    }

    private fun planningDependenciesReady(): Boolean =
        selectedCoursesLiveData.value?.state == DataState.STATE.SUCCESS &&
            startDateLiveData.value?.state == DataState.STATE.SUCCESS &&
            scheduleStructureLiveData.value?.state == DataState.STATE.SUCCESS

    private fun planningDependencyFailure(): String? {
        val dependencies = listOf(
            selectedCoursesLiveData.value to "本学期已选课程读取失败",
            startDateLiveData.value to "本学期第一教学周日期读取失败",
            scheduleStructureLiveData.value to "本学期作息读取失败"
        )
        dependencies.forEach { (state, fallback) ->
            if (
                state != null &&
                state.state !in setOf(
                    DataState.STATE.NOTHING,
                    DataState.STATE.LOADING,
                    DataState.STATE.SUCCESS
                )
            ) {
                return state.message ?: fallback
            }
        }
        return null
    }

    private fun startCoursePlanProjectionAction(term: TermItem, enabled: Boolean) {
        val source = timetableRepository.setCoursePlanProjectionEnabled(
            term,
            startDateLiveData.value?.data?.timeInMillis,
            scheduleStructureLiveData.value?.data,
            selectedCoursesLiveData.value?.data.orEmpty(),
            enabled
        )
        coursePlanProjectionActionSource = source
        coursePlanProjectionActionLiveData.addSource(source) { state ->
            coursePlanProjectionActionLiveData.value = state
            if (state.state != DataState.STATE.NOTHING) {
                coursePlanProjectionActionLiveData.removeSource(source)
                coursePlanProjectionActionSource = null
                if (state.state == DataState.STATE.SUCCESS && state.data != null) {
                    courseSelectionDraftLiveData.value = state.data?.draft
                } else if (state.state == DataState.STATE.FETCH_FAILED) {
                    courseSelectionDraftLiveData.value = timetableRepository.courseSelectionDraft(term)
                }
            }
        }
    }

    fun consumeCoursePlanProjectionAction() {
        coursePlanProjectionActionLiveData.value = DataState(DataState.STATE.NOTHING)
    }

    fun clearCoursePlan(): Boolean {
        val term = selectedTermDisplay.current() ?: return false
        runCoursePlanAction(
            timetableRepository.clearCourseSelectionDraft(
                term,
                startDateLiveData.value?.data?.timeInMillis,
                scheduleStructureLiveData.value?.data,
                selectedCoursesLiveData.value?.data.orEmpty()
            )
        )
        return true
    }

    fun coursePlanConflict(course: ShenzhenCourseCatalogItem): String? {
        val effective = selectedCoursesLiveData.value?.data.orEmpty() +
            courseSelectionDraftLiveData.value?.courses.orEmpty()
        return CoursePlanConflictEngine.conflictDescription(course, effective)
    }

    private fun runCoursePlanAction(source: LiveData<DataState<CourseSelectionDraft>>) {
        coursePlanActionSource?.let(coursePlanActionLiveData::removeSource)
        coursePlanActionSource = source
        coursePlanActionLiveData.addSource(source) { state ->
            coursePlanActionLiveData.value = state
            if (state.state != DataState.STATE.NOTHING) {
                coursePlanActionLiveData.removeSource(source)
                coursePlanActionSource = null
                if (state.state == DataState.STATE.SUCCESS && state.data != null) {
                    courseSelectionDraftLiveData.value = state.data
                }
            }
        }
    }

    private fun submitQuery(
        keyword: String = queryLiveData.value?.keyword.orEmpty(),
        page: Int
    ) {
        val term = selectedTermDisplay.current() ?: return
        queryLiveData.value = ShenzhenCourseCatalogQuery(
            source = sourceLiveData.value ?: ShenzhenCourseCatalogSource.AVAILABLE,
            term = term,
            pool = selectedPoolLiveData.value ?: pools.first(),
            studentType = studentTypeLiveData.value ?: "1",
            keyword = keyword,
            page = page,
            filters = selectionFiltersLiveData.value ?: cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters(),
        )
    }

    /** 研究生候选按服务端动态类别选择，不使用深圳静态课程池。 */
    fun graduateSelectionCategories(): List<GraduateSelectionCategory> =
        graduateCategories.value.orEmpty().ifEmpty {
            listOf(GraduateSelectionCategory("", "全部类别"))
        }

    private fun createSelectionJob(
        create: (TermItem, ShenzhenSelectionPool, List<ShenzhenCourseCatalogItem>) -> CourseSelectionJob
    ): CourseSelectionCommandResult {
        if (isGraduateCatalog) {
            return publishSelectionCommand(CourseSelectionCommandResult.Rejected(
                CourseSelectionCommandFailure.REMOTE_SELECTION_UNSUPPORTED
            ))
        }
        val term = selectedTermDisplay.current() ?: return publishSelectionCommand(
            CourseSelectionCommandResult.Rejected(CourseSelectionCommandFailure.NO_TERM)
        )
        val cards = coursesLiveData.value?.data?.items.orEmpty()
        val courses = submissionDraftState.selectedCourses(cards)
        if (courses.isEmpty()) {
            return publishSelectionCommand(CourseSelectionCommandResult.Rejected(
                CourseSelectionCommandFailure.NO_COURSES
            ))
        }
        val pool = selectedPoolLiveData.value ?: return publishSelectionCommand(
            CourseSelectionCommandResult.Rejected(CourseSelectionCommandFailure.NO_POOL)
        )
        return submissionDraftState.create(cards) { create(term, pool, it) }
            .fold(
                onSuccess = { job ->
                    publishSubmissionSelection()
                    publishSelectionCommand(CourseSelectionCommandResult.Created(job.id))
                },
                onFailure = {
                    publishSelectionCommand(CourseSelectionCommandResult.Rejected(
                        CourseSelectionCommandFailure.CREATION_FAILED
                    ))
                }
            )
    }

    private fun publishSubmissionSelection() {
        selectedForSubmissionLiveData.value = submissionDraftState.requestIds()
        selectedSubmissionCoursesLiveData.value = selectedSubmissionCoursesInCardOrder()
    }

    private fun publishSelectionCommand(
        result: CourseSelectionCommandResult
    ): CourseSelectionCommandResult {
        _selectionCommandEventLiveData.value = result
        return result
    }

    private fun selectedSubmissionCoursesInCardOrder(): List<ShenzhenCourseCatalogItem> {
        return submissionDraftState.selectedCourses(coursesLiveData.value?.data?.items.orEmpty())
    }

    private fun CourseSelectionScheduleValidation.toCommandFailure(): CourseSelectionCommandFailure = when (this) {
        CourseSelectionScheduleValidation.TOO_SOON -> CourseSelectionCommandFailure.SCHEDULE_TOO_SOON
        CourseSelectionScheduleValidation.TOO_FAR -> CourseSelectionCommandFailure.SCHEDULE_TOO_FAR
        CourseSelectionScheduleValidation.VALID -> error("A valid schedule has no command failure")
    }
}
