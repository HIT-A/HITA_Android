package cn.limpu.hita.ui.evaluation

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.evaluation.EvaluationAnswerDraft
import cn.limpu.hita.data.model.evaluation.EvaluationCourseBundle
import cn.limpu.hita.data.model.evaluation.EvaluationCourseStatus
import cn.limpu.hita.data.model.evaluation.EvaluationTask
import cn.limpu.hita.data.model.evaluation.EvaluationTaskCourseItem
import cn.limpu.hita.data.model.evaluation.EvaluationTaskCoursesBundle
import cn.limpu.hita.data.model.evaluation.EvaluationTaskStatus
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.repository.TeachingEvaluationSessionManager
import cn.limpu.hita.data.source.web.evaluation.ShenzhenTeachingEvaluationClient
import cn.limpu.hita.data.source.web.evaluation.TeachingEvaluationApiException
import cn.limpu.hita.data.source.web.evaluation.TeachingEvaluationRules
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

data class OpenedEvaluationCourse(
    val task: EvaluationTask,
    val course: EvaluationTaskCourseItem,
    val bundle: EvaluationCourseBundle,
    val openedAtMillis: Long,
    val initiallySubmittedDetailIds: Set<Int>,
)

data class TeachingEvaluationHomeState(
    val loadingTasks: Boolean = false,
    val hasSession: Boolean = false,
    val sessionExpired: Boolean = false,
    val tasks: List<EvaluationTask> = emptyList(),
    val selectedTaskId: Int? = null,
    val taskCourses: Map<Int, EvaluationTaskCoursesBundle> = emptyMap(),
    val loadingCourseTaskIds: Set<Int> = emptySet(),
    val draftsByDetailId: Map<Int, EvaluationAnswerDraft> = emptyMap(),
    val ignoredDetailIds: Set<Int> = emptySet(),
    val openingCourseId: String? = null,
    val openedCourse: OpenedEvaluationCourse? = null,
    val activeDetailId: Int? = null,
    val isSavingDraft: Boolean = false,
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
    val toastMessage: String? = null,
)

@HiltViewModel
class TeachingEvaluationViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val easRepository: EASRepository,
    private val sessionManager: TeachingEvaluationSessionManager,
) : ViewModel() {

    private val _state = MutableLiveData(TeachingEvaluationHomeState())
    val state: LiveData<TeachingEvaluationHomeState> = _state

    /** 本页面打开期间用户实际编辑过的教师 detailId，后台刷新不覆盖未提交编辑。 */
    private val editedDetailIds = HashSet<Int>()
    private var loadTasksJob: Job? = null
    private val courseListJobs = HashMap<Int, Job>()

    fun scopeKey(): String {
        val token = easRepository.getEasToken()
        val id = token.stuId?.trim()?.takeIf { it.isNotEmpty() } ?: token.username?.trim().orEmpty()
        return "SHENZHEN|$id|${token.sessionGeneration}"
    }

    private fun client() = sessionManager.client

    private fun sessionOrNull(): ShenzhenTeachingEvaluationClient.SessionState? {
        val scope = scopeKey()
        return sessionManager.currentSession(scope)
    }

    fun start() {
        val session = sessionOrNull()
        if (session != null) {
            update { it.copy(hasSession = true, sessionExpired = false) }
            reloadAll()
        } else {
            update { it.copy(hasSession = false) }
        }
    }

    fun selectActiveDetail(detailId: Int) {
        update { it.copy(activeDetailId = detailId) }
    }

    fun onSsoTokenCaptured(rawToken: String, onFinished: (Boolean) -> Unit) {
        if (rawToken.isBlank()) {
            onFinished(false)
            return
        }
        update { it.copy(errorMessage = null) }
        viewModelScope.launch {
            try {
                val session = client().exchangeSsoToken(rawToken)
                sessionManager.storeSession(scopeKey(), session)
                update { it.copy(hasSession = true, sessionExpired = false, errorMessage = null) }
                onFinished(true)
                reloadAll()
            } catch (e: Exception) {
                update { it.copy(errorMessage = e.message ?: "评教登录失败，请重试") }
                onFinished(false)
            }
        }
    }

    fun reloadAll() {
        val session = sessionOrNull() ?: run {
            update { it.copy(hasSession = false) }
            return
        }
        if (loadTasksJob?.isActive == true) return
        loadTasksJob = viewModelScope.launch {
            update { it.copy(loadingTasks = true, errorMessage = null, sessionExpired = false, hasSession = true) }
            try {
                val tasks = client().fetchTasks(session)
                val nextSelected = _state.value?.selectedTaskId?.takeIf { sel -> tasks.any { it.id == sel } }
                    ?: tasks.firstOrNull { it.statusNew == 1 && it.answeredCount < it.totalAnswerCount }?.id
                    ?: tasks.firstOrNull()?.id
                update { it.copy(loadingTasks = false, tasks = tasks, selectedTaskId = nextSelected) }
                if (nextSelected != null) loadCoursesForTask(nextSelected, force = true)
            } catch (e: Exception) {
                handleError(e, tasksLoading = true)
            }
        }
    }

    fun selectTask(taskId: Int) {
        update { it.copy(selectedTaskId = taskId) }
        loadCoursesForTask(taskId, force = false)
    }

    fun loadCoursesForTask(taskId: Int, force: Boolean) {
        val current = _state.value ?: return
        if (!force && current.taskCourses.containsKey(taskId)) return
        if (courseListJobs[taskId]?.isActive == true) return
        val session = sessionOrNull() ?: return
        val task = current.tasks.firstOrNull { it.id == taskId } ?: return
        courseListJobs[taskId] = viewModelScope.launch {
            update { it.copy(loadingCourseTaskIds = it.loadingCourseTaskIds + taskId) }
            try {
                val bundle = client().fetchTaskCourses(session, task)
                update {
                    it.copy(
                        loadingCourseTaskIds = it.loadingCourseTaskIds - taskId,
                        taskCourses = it.taskCourses + (taskId to bundle),
                    )
                }
            } catch (e: Exception) {
                update { it.copy(loadingCourseTaskIds = it.loadingCourseTaskIds - taskId) }
                handleError(e, tasksLoading = false)
            }
        }
    }

    fun openCourse(course: EvaluationTaskCourseItem) {
        val state = _state.value ?: return
        val task = state.tasks.firstOrNull { it.id == course.taskId } ?: return
        val session = sessionOrNull() ?: return
        if (state.openingCourseId != null) return
        viewModelScope.launch {
            update { it.copy(openingCourseId = course.id, errorMessage = null) }
            try {
                val bundle = client().fetchCourseBundle(session, task, course)
                val now = System.currentTimeMillis()
                val nextDrafts = _state.value?.draftsByDetailId.orEmpty().toMutableMap()
                for ((detailId, saved) in bundle.draftsByDetailId) {
                    if (detailId !in editedDetailIds) nextDrafts[detailId] = saved
                }
                val initiallySubmitted = bundle.draftsByDetailId
                    .filterValues { it.isSubmitted }.keys
                val opened = OpenedEvaluationCourse(task, course, bundle, now, initiallySubmitted)
                val firstPending = bundle.teachers.firstOrNull { t ->
                    val d = nextDrafts[t.detailId]
                    !(d?.isSubmitted == true)
                }?.detailId ?: bundle.teachers.firstOrNull()?.detailId
                update {
                    it.copy(
                        openingCourseId = null,
                        openedCourse = opened,
                        activeDetailId = firstPending,
                        draftsByDetailId = nextDrafts,
                    )
                }
            } catch (e: Exception) {
                update { it.copy(openingCourseId = null) }
                handleError(e, tasksLoading = false)
            }
        }
    }

    fun closeOpenedCourse(refreshCourses: Boolean = true) {
        val taskId = _state.value?.openedCourse?.task?.id
        update { it.copy(openedCourse = null, activeDetailId = null) }
        if (refreshCourses && taskId != null) loadCoursesForTask(taskId, force = true)
    }

    fun updateDraft(detailId: Int, draft: EvaluationAnswerDraft) {
        editedDetailIds.add(detailId)
        val stamped = draft.copy(updatedAtMillis = System.currentTimeMillis())
        update { it.copy(draftsByDetailId = it.draftsByDetailId + (detailId to stamped)) }
    }

    fun saveCurrentDraft(detailId: Int) {
        val state = _state.value ?: return
        val opened = state.openedCourse ?: return
        val session = sessionOrNull() ?: return
        if (state.isSavingDraft || state.isSubmitting) return
        val draft = state.draftsByDetailId[detailId] ?: EvaluationAnswerDraft()
        val elapsed = ((System.currentTimeMillis() - opened.openedAtMillis) / 1000L).toInt().coerceAtLeast(1)
        val payload = TeachingEvaluationRules.buildSubmissionPayload(
            draft = draft,
            detailId = detailId,
            task = opened.task,
            questionnaire = opened.bundle.questionnaire,
            elapsedSeconds = elapsed,
            isChange = detailId in opened.initiallySubmittedDetailIds || draft.isSubmitted,
        )
        viewModelScope.launch {
            update { it.copy(isSavingDraft = true, errorMessage = null) }
            try {
                client().saveDraft(session, payload)
                updateDraft(detailId, draft.copy(submittedAtMillis = null))
                update { it.copy(isSavingDraft = false, toastMessage = appContext.getString(cn.limpu.hita.R.string.teaching_evaluation_toast_draft_saved)) }
            } catch (e: Exception) {
                update { it.copy(isSavingDraft = false) }
                handleError(e, tasksLoading = false)
            }
        }
    }

    fun submitCurrentDraft(detailId: Int) {
        val state = _state.value ?: return
        val opened = state.openedCourse ?: return
        val session = sessionOrNull() ?: return
        if (state.isSubmitting || state.isSavingDraft) return
        val draft = state.draftsByDetailId[detailId] ?: EvaluationAnswerDraft()
        val elapsed = ((System.currentTimeMillis() - opened.openedAtMillis) / 1000L).toInt().coerceAtLeast(1)
        val payload = TeachingEvaluationRules.buildSubmissionPayload(
            draft = draft,
            detailId = detailId,
            task = opened.task,
            questionnaire = opened.bundle.questionnaire,
            elapsedSeconds = elapsed,
            isChange = detailId in opened.initiallySubmittedDetailIds || draft.isSubmitted,
        )
        viewModelScope.launch {
            update { it.copy(isSubmitting = true, errorMessage = null) }
            try {
                client().submitAnswer(session, payload)
                val updatedDraft = draft.copy(submittedAtMillis = System.currentTimeMillis(), updatedAtMillis = System.currentTimeMillis())
                editedDetailIds.remove(detailId)
                val nextDrafts = _state.value?.draftsByDetailId.orEmpty() + (detailId to updatedDraft)
                val nextIgnored = _state.value?.ignoredDetailIds.orEmpty() - detailId
                update { it.copy(isSubmitting = false, draftsByDetailId = nextDrafts, ignoredDetailIds = nextIgnored) }

                // 若本课程还有其他未评教师，直接切到下一位继续评；全部完成则返回课程列表并刷新进度。
                val nextTeacher = opened.bundle.teachers.firstOrNull { candidate ->
                    candidate.detailId != detailId &&
                        targetStatus(candidate.detailId, nextDrafts, nextIgnored) == EvaluationCourseStatus.PENDING
                }
                if (nextTeacher != null) {
                    update {
                        it.copy(
                            activeDetailId = nextTeacher.detailId,
                            toastMessage = appContext.getString(cn.limpu.hita.R.string.teaching_evaluation_toast_submitted_next),
                        )
                    }
                } else {
                    update { it.copy(toastMessage = appContext.getString(cn.limpu.hita.R.string.teaching_evaluation_toast_submitted)) }
                    closeOpenedCourse(refreshCourses = true)
                }
            } catch (e: Exception) {
                update { it.copy(isSubmitting = false) }
                handleError(e, tasksLoading = false)
            }
        }
    }

    fun ignoreTeacher(detailId: Int) {
        val state = _state.value ?: return
        val opened = state.openedCourse ?: return
        val teacher = opened.bundle.teachers.firstOrNull { it.detailId == detailId } ?: return
        val session = sessionOrNull() ?: return
        if (state.isSubmitting) return
        viewModelScope.launch {
            update { it.copy(isSubmitting = true, errorMessage = null) }
            try {
                client().ignoreTeacher(
                    session, detailId, teacher.questionnaireId, teacher.typeCode,
                    opened.bundle.questionnaire.version, opened.task.semester,
                )
                val nextIgnored = _state.value?.ignoredDetailIds.orEmpty() + detailId
                update {
                    it.copy(
                        isSubmitting = false,
                        ignoredDetailIds = nextIgnored,
                        toastMessage = appContext.getString(cn.limpu.hita.R.string.teaching_evaluation_toast_ignored),
                    )
                }
                closeOpenedCourse(refreshCourses = true)
            } catch (e: Exception) {
                update { it.copy(isSubmitting = false) }
                handleError(e, tasksLoading = false)
            }
        }
    }

    fun clearToast() {
        update { it.copy(toastMessage = null) }
    }

    private fun targetStatus(detailId: Int, drafts: Map<Int, EvaluationAnswerDraft>, ignored: Set<Int>): EvaluationCourseStatus =
        TeachingEvaluationRules.targetStatus(
            detailId = detailId,
            remoteAnswerStatus = 0,
            isExpired = false,
            ignoredDetailIds = ignored,
            draft = drafts[detailId],
        )

    fun taskSummary(task: EvaluationTask): Triple<Int, Int, Int> {
        val current = _state.value ?: return Triple(task.answeredCount, task.totalAnswerCount, 0)
        val courses = current.taskCourses[task.id]?.courses
        if (courses.isNullOrEmpty()) return Triple(task.answeredCount, task.totalAnswerCount, 0)
        var completed = 0
        var drafts = 0
        val isExpired = isTaskExpired(task)
        for (c in courses) {
            val st = courseStatus(c, taskCoursesTeachers(current, task.id, c), current.draftsByDetailId, current.ignoredDetailIds, isExpired)
            when (st) {
                EvaluationCourseStatus.SUBMITTED, EvaluationCourseStatus.IGNORED -> completed++
                EvaluationCourseStatus.DRAFT -> drafts++
                else -> Unit
            }
        }
        return Triple(completed, courses.size, drafts)
    }

    private fun taskCoursesTeachers(
        state: TeachingEvaluationHomeState,
        taskId: Int,
        course: EvaluationTaskCourseItem,
    ): List<Int> {
        // 已加载过完整教师列表则按 detailId 计算；否则用课程级 answerStatus 回退。
        val opened = state.openedCourse
        if (opened != null && opened.course.id == course.id) {
            return opened.bundle.teachers.map { it.detailId }
        }
        return emptyList()
    }

    fun courseStatus(
        course: EvaluationTaskCourseItem,
        detailIds: List<Int> = emptyList(),
        drafts: Map<Int, EvaluationAnswerDraft>,
        ignored: Set<Int>,
        isExpired: Boolean,
    ): EvaluationCourseStatus {
        if (detailIds.isNotEmpty()) {
            val statuses = detailIds.map { id ->
                val draft = drafts[id]
                TeachingEvaluationRules.targetStatus(id, course.answerStatus, isExpired, ignored, draft)
            }
            return TeachingEvaluationRules.aggregateCourseStatus(statuses, course.answerStatus, isExpired)
        }
        if (course.answerStatus == 2) return EvaluationCourseStatus.SUBMITTED
        if (course.answerStatus == 3) return EvaluationCourseStatus.IGNORED
        if (isExpired || course.taskStatus == 3) return EvaluationCourseStatus.EXPIRED
        return if (course.answerStatus == 1) EvaluationCourseStatus.DRAFT else EvaluationCourseStatus.PENDING
    }

    /**
     * 麦可思 TaskStatus：1=进行中（未评完），2=已完成（评价窗口内已评完），3=已结束（过截止期）。
     * 官方实测期末任务 TaskStatus=2 时详情接口 StatusNew 仍须传 1，任务并未过期。
     */
    fun isTaskExpired(task: EvaluationTask): Boolean = task.statusNew == 2 || task.taskStatus == 3

    private fun handleError(e: Exception, tasksLoading: Boolean) {
        if (e is TeachingEvaluationApiException && e.kind == TeachingEvaluationApiException.Kind.SESSION_EXPIRED) {
            sessionManager.clear(scopeKey())
            update {
                it.copy(
                    loadingTasks = false,
                    hasSession = false,
                    sessionExpired = true,
                    openedCourse = null,
                    activeDetailId = null,
                    errorMessage = null,
                )
            }
            return
        }
        val message = e.message ?: "评教数据加载失败，请稍后重试"
        update { it.copy(loadingTasks = if (tasksLoading) false else it.loadingTasks, errorMessage = message) }
    }

    private fun update(transform: (TeachingEvaluationHomeState) -> TeachingEvaluationHomeState) {
        val current = _state.value ?: TeachingEvaluationHomeState()
        _state.value = transform(current)
    }

    companion object {
        fun taskStatusBadge(task: EvaluationTask): String = EvaluationTaskStatus.fromMycosStatus(task.taskStatus).badgeText

        fun campusAllowed(campus: EASToken.Campus, loggedIn: Boolean): Boolean =
            loggedIn && campus == EASToken.Campus.SHENZHEN
    }
}
