package cn.limpu.hita.ui.eas.catalog

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.limpu.component.data.DataState
import com.limpu.style.widgets.PopUpCheckableList
import cn.limpu.hita.R
import cn.limpu.hita.data.model.eas.CourseSelectionCourseResult
import cn.limpu.hita.data.model.eas.CourseSelectionCourseStatus
import cn.limpu.hita.data.model.eas.CourseSelectionMessageSanitizer
import cn.limpu.hita.data.model.eas.CourseSelectionJob
import cn.limpu.hita.data.model.eas.CourseSelectionJobStatus
import cn.limpu.hita.data.model.eas.GraduateFilterOptions
import cn.limpu.hita.data.model.eas.GraduateSelectionCategory
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogItem
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogPage
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogSource
import cn.limpu.hita.data.model.eas.ShenzhenCourseCategoryCatalog
import cn.limpu.hita.data.model.eas.ShenzhenCourseCategoryNode
import cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters
import cn.limpu.hita.data.model.eas.ShenzhenCourseAttachment
import cn.limpu.hita.data.model.eas.ShenzhenCourseAttachmentKind
import cn.limpu.hita.data.model.eas.ShenzhenHistoricalFailureReport
import cn.limpu.hita.data.model.eas.ShenzhenTeacherFailureRate
import cn.limpu.hita.data.model.eas.ShenzhenSelectionPool
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.repository.CourseSelectionDraft
import cn.limpu.hita.data.repository.CourseSelectionJobPolicy
import cn.limpu.hita.data.work.CourseSelectionAlarmScheduler
import cn.limpu.hita.ui.base.ComposeViewBinding
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaTheme
import cn.limpu.hita.ui.design.hitaGlassCardBorder
import cn.limpu.hita.ui.design.hitaGlassCardColors
import cn.limpu.hita.ui.design.hitaGlassCardModifier
import cn.limpu.hita.ui.eas.EASActivity
import cn.limpu.hita.utils.ActivityUtils
import cn.limpu.hita.utils.TermNameFormatter
import cn.limpu.hita.utils.TermUtils
import cn.limpu.hita.ui.widgets.WidgetUtils
import dagger.hilt.android.AndroidEntryPoint
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import cn.limpu.hita.ui.eas.AcademicReloginButton
import cn.limpu.hita.ui.eas.AcademicRefreshFeedback
import cn.limpu.hita.ui.eas.academicRefreshFailure
import cn.limpu.hita.ui.eas.requiresAcademicLogin

@AndroidEntryPoint
class ShenzhenCourseCatalogActivity :
    EASActivity<ShenzhenCourseCatalogViewModel, ComposeViewBinding>() {

    override val viewModel: ShenzhenCourseCatalogViewModel by viewModels()
    @Inject
    lateinit var courseSelectionAlarmScheduler: CourseSelectionAlarmScheduler

    private var attachmentDialog by mutableStateOf<CourseAttachmentDialogState?>(null)
    private var historicalFailureDialog by mutableStateOf<HistoricalFailureDialogState?>(null)
    private var isShowingCoursePlanPreview by mutableStateOf(false)
    private var notificationPermissionReturn by mutableStateOf<Boolean?>(null)
    private var exactAlarmPermissionReturn by mutableStateOf<Boolean?>(null)
    private var pendingDownload: ShenzhenCourseAttachment? = null
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationPermissionReturn = granted
        if (!granted) {
            Toast.makeText(
                this,
                R.string.course_selection_notification_permission_required,
                Toast.LENGTH_LONG
            ).show()
        }
    }
    private val exactAlarmPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // Settings does not report grant via resultCode; read the actual capability.
        exactAlarmPermissionReturn = courseSelectionAlarmScheduler.canScheduleExactAlarms()
    }
    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val attachment = pendingDownload
        pendingDownload = null
        if (granted && attachment != null) {
            enqueueAttachmentDownload(attachment)
        } else if (!granted) {
            Toast.makeText(this, "需要存储权限才能保存到下载目录", Toast.LENGTH_LONG).show()
        }
    }

    override fun initViewBinding(): ComposeViewBinding = ComposeViewBinding(ComposeView(this))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    override fun initViews() {
        super.initViews()
        bindLiveData()
        (binding.root as ComposeView).setContent {
            HitaComposeTheme {
                if (isShowingCoursePlanPreview) {
                    CoursePlanPreviewScreen(
                        viewModel = viewModel,
                        onBack = { isShowingCoursePlanPreview = false },
                        onClearDraft = { viewModel.clearCoursePlan() }
                    )
                } else {
                    val source by viewModel.sourceLiveData.observeAsState(
                        ShenzhenCourseCatalogSource.AVAILABLE
                    )
                    val termDisplay by viewModel.selectedTermDisplay.observeAsState()
                    val term = termDisplay?.toTermItem()
                    val pool by viewModel.selectedPoolLiveData.observeAsState()
                    val studentType by viewModel.studentTypeLiveData.observeAsState("1")
                    val query by viewModel.queryLiveData.observeAsState()
                    val termState by viewModel.termsLiveData.observeAsState()
                    val pageState by viewModel.coursesLiveData.observeAsState()
                    val followedSectionIds by viewModel.followedSectionIdsLiveData.observeAsState(emptySet())
                    val coursePlanDraft by viewModel.courseSelectionDraftLiveData.observeAsState()
                    val selectedCoursesState by viewModel.selectedCoursesLiveData.observeAsState()
                    val selectedForSubmission by viewModel.selectedForSubmissionLiveData.observeAsState(emptySet())
                    val selectedSubmissionCourses by
                        viewModel.selectedSubmissionCoursesLiveData.observeAsState(emptyList())
                    val selectionJobs by viewModel.selectionJobsLiveData.observeAsState(emptyList())
                    val inlineResults by viewModel.inlineSubmissionResultsLiveData.observeAsState(emptyMap())
                    val isDirectSubmitting by viewModel.isDirectSubmittingLiveData.observeAsState(false)
                    val selectionFilters by viewModel.selectionFiltersLiveData.observeAsState(ShenzhenCourseQueryFilters())
                    val graduateCategories by viewModel.graduateCategories.observeAsState(emptyList())
                    val graduateFilters by viewModel.graduateFilters.observeAsState()
                    val graduateMode = viewModel.isGraduateCatalog

                    ShenzhenCourseCatalogScreen(
                        uiState = CatalogUiStateProjection.current(
                            termState, pageState, query != null, !pageState?.data?.items.isNullOrEmpty()
                        ),
                        source = source,
                        term = term,
                        pool = pool,
                        studentType = studentType,
                        query = query,
                        page = pageState?.data,
                        refreshFailure = academicRefreshFailure(
                            pageState, termState, selectedCoursesState?.takeIf { it.requiresAcademicLogin() },
                        )?.takeIf { it.requiresAcademicLogin() || it.refreshFailed },
                        followedSectionIds = followedSectionIds,
                        coursePlanDraft = coursePlanDraft,
                        selectedCourses = selectedCoursesState?.data.orEmpty(),
                        selectedForSubmission = selectedForSubmission,
                        selectedSubmissionCourses = selectedSubmissionCourses,
                        selectionJobs = selectionJobs,
                        inlineResults = inlineResults,
                        isDirectSubmitting = isDirectSubmitting,
                        onQuickSubmitCourse = { course -> viewModel.submitSingleCourseDirect(course) },
                        onReconfirmDirect = { viewModel.reconfirmDirectResults() },
                        selectionFilters = selectionFilters,
                        loginStudentType = viewModel.loginStudentType,
                        onToggleIgnoreConflicting = viewModel::setIgnoreConflicting,
                        onToggleIgnoreZeroCapacity = viewModel::setIgnoreZeroCapacity,
                        onSelectCourseCategory = viewModel::setCourseCategory,
                        graduateMode = graduateMode,
                        graduateCategories = graduateCategories,
                        graduateFilters = graduateFilters,
                        notificationPermissionReturn = notificationPermissionReturn,
                        exactAlarmPermissionReturn = exactAlarmPermissionReturn,
                        onBack = { finish() },
                        onRefresh = { refresh() },
                        onConnectWeb = ::launchCurrentWebLogin,
                        onSelectSource = viewModel::selectSource,
                        onSearch = viewModel::search,
                        onPreviousPage = viewModel::previousPage,
                        onNextPage = viewModel::nextPage,
                        onSelectTerm = { showTermPicker() },
                        onSelectPool = { showPoolPicker() },
                        onSelectStudentType = { showStudentTypePicker() },
                        onSelectGraduateCategory = viewModel::selectGraduateCategory,
                        onSelectGraduateCampus = viewModel::selectGraduateCampus,
                        onSelectGraduateCollege = viewModel::selectGraduateCollege,
                        onLoadGraduateFilters = viewModel::loadGraduateFilters,
                        onRecommend = { openCourseRecommendation() },
                        onShowCoursePlan = { showCoursePlan() },
                        onCoursePlanConflict = viewModel::coursePlanConflict,
                        onToggleFollow = { course ->
                            if (!viewModel.toggleFollow(course)) {
                                Toast.makeText(
                                    this,
                                    R.string.course_selection_planning_data_loading,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onToggleCoursePlan = { course ->
                            if (!viewModel.toggleCoursePlanCourse(course)) {
                                Toast.makeText(
                                    this,
                                    R.string.course_selection_choose_term_first,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onToggleSubmission = { viewModel.toggleCourseForSubmission(it) },
                        onCreateImmediateSelection = { viewModel.submitSelectedDraftDirect() },
                        onCreateScheduledSelection = { viewModel.createScheduledSelectionJob(it) },
                        onCancelSelectionJob = { jobId ->
                            if (viewModel.cancelSelectionJob(jobId)) {
                                Toast.makeText(
                                    this,
                                    R.string.course_selection_job_cancelled,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onConfirmSelectionJob = { jobId ->
                            if (viewModel.confirmSelectionJob(jobId)) {
                                Toast.makeText(
                                    this,
                                    R.string.course_selection_reconfirmation_started,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onRequestNotificationPermission = { requestNotificationPermission() },
                        onNotificationPermissionConsumed = { notificationPermissionReturn = null },
                        hasNotificationPermission = ::hasNotificationPermission,
                        onExactAlarmPermissionConsumed = { exactAlarmPermissionReturn = null },
                        onBeginScheduleConfirmation = viewModel::beginScheduleConfirmation,
                        isScheduleConfirmationCurrent = viewModel::isScheduleConfirmationCurrent,
                        onCancelScheduleConfirmation = viewModel::cancelScheduleConfirmation,
                        canScheduleExactAlarms = courseSelectionAlarmScheduler::canScheduleExactAlarms,
                        onOpenExactAlarmSettings = ::requestExactAlarmPermission,
                        attachmentDialog = attachmentDialog,
                        historicalFailureDialog = historicalFailureDialog,
                        onCourseClick = { showCourseActions(it) },
                        onDismissAttachments = { attachmentDialog = null },
                        onRetryAttachments = { retryCourseAttachments() },
                        onDownloadAttachment = { downloadAttachment(it) },
                        onDismissHistoricalFailure = { historicalFailureDialog = null },
                        onRetryHistoricalFailure = { retryHistoricalFailureRates() }
                    )
                }
            }
        }
    }

    private fun bindLiveData() {
        // Term reconciliation belongs to the ViewModel. Do not let a late term event
        // overwrite the current course failure or a cached page's login requirement.
        viewModel.termsLiveData.observe(this, ::recoverAcademicSession)
        viewModel.coursesLiveData.observe(this, ::recoverAcademicSession)
        viewModel.selectedCoursesLiveData.observe(this, ::recoverAcademicSession)
        viewModel.attachmentsLiveData.observe(this) { state ->
            val dialog = attachmentDialog ?: return@observe
            if (state.requiresAcademicLogin()) {
                attachmentDialog = dialog.copy(loading = false, error = getString(R.string.eas_session_expired), login = true)
                recoverAcademicSession(state)
                return@observe
            }
            when (state.state) {
                DataState.STATE.SUCCESS -> {
                    attachmentDialog = dialog.copy(
                        loading = false,
                        attachments = state.data.orEmpty(),
                        error = null
                    )
                    resetSessionRetryState()
                }
                DataState.STATE.FETCH_FAILED -> {
                    attachmentDialog = dialog.copy(
                        loading = false,
                        error = state.message ?: "课程附件加载失败"
                    )
                }
                DataState.STATE.NOTHING -> Unit
                else -> {
                    attachmentDialog = dialog.copy(
                        loading = false,
                        error = state.message ?: "课程附件暂不可用"
                    )
                }
            }
        }
        viewModel.historicalFailureLiveData.observe(this) { state ->
            val dialog = historicalFailureDialog ?: return@observe
            if (state.requiresAcademicLogin()) {
                historicalFailureDialog = dialog.copy(loading = false, error = getString(R.string.eas_session_expired), login = true)
                recoverAcademicSession(state)
                return@observe
            }
            when (state.state) {
                DataState.STATE.SUCCESS -> {
                    historicalFailureDialog = dialog.copy(
                        loading = false,
                        report = state.data,
                        error = null
                    )
                    resetSessionRetryState()
                }
                DataState.STATE.FETCH_FAILED -> {
                    historicalFailureDialog = dialog.copy(
                        loading = false,
                        error = state.message ?: "历史挂科率查询失败"
                    )
                }
                DataState.STATE.NOTHING -> Unit
                else -> {
                    historicalFailureDialog = dialog.copy(
                        loading = false,
                        error = state.message ?: "历史挂科率暂不可用"
                    )
                }
            }
        }
        viewModel.followActionLiveData.observe(this) { state ->
            when (state.state) {
                DataState.STATE.SUCCESS -> {
                    Toast.makeText(this, "关注课程已同步到时间表", Toast.LENGTH_SHORT).show()
                    WidgetUtils.sendRefreshToAll(this)
                }
                DataState.STATE.FETCH_FAILED -> Toast.makeText(
                    this,
                    state.message ?: "关注课程更新失败",
                    Toast.LENGTH_LONG
                ).show()
                else -> Unit
            }
        }
        viewModel.coursePlanActionLiveData.observe(this) { state ->
            when (state.state) {
                DataState.STATE.SUCCESS -> {
                    Toast.makeText(this, "选课预览已更新", Toast.LENGTH_SHORT).show()
                    WidgetUtils.sendRefreshToAll(this)
                }
                DataState.STATE.FETCH_FAILED -> Toast.makeText(
                    this,
                    state.message ?: "选课预览更新失败",
                    Toast.LENGTH_LONG
                ).show()
                else -> Unit
            }
        }
        viewModel.selectionCommandEventLiveData.observe(this) { result ->
            result ?: return@observe
            val message = when (result) {
                is CourseSelectionCommandResult.Created ->
                    getString(R.string.course_selection_job_created)
                is CourseSelectionCommandResult.Rejected -> when (result.failure) {
                    CourseSelectionCommandFailure.NO_TERM ->
                        getString(R.string.course_selection_choose_term_first)
                    CourseSelectionCommandFailure.NO_POOL ->
                        getString(R.string.course_selection_choose_pool_first)
                    CourseSelectionCommandFailure.NO_COURSES ->
                        getString(R.string.course_selection_choose_courses_first)
                    CourseSelectionCommandFailure.TOO_MANY_COURSES ->
                        getString(
                            R.string.course_selection_too_many_courses,
                            CourseSelectionJobPolicy.MAX_COURSES
                        )
                    CourseSelectionCommandFailure.SCHEDULE_TOO_SOON,
                    CourseSelectionCommandFailure.SCHEDULE_TOO_FAR ->
                        getString(R.string.course_selection_schedule_range_error)
                    CourseSelectionCommandFailure.CREATION_FAILED ->
                        getString(R.string.course_selection_job_creation_failed)
                    CourseSelectionCommandFailure.REMOTE_SELECTION_UNSUPPORTED ->
                        getString(R.string.graduate_catalog_remote_submission_unsupported)
                    CourseSelectionCommandFailure.CANNOT_CANCEL ->
                        getString(R.string.course_selection_job_cannot_cancel)
                    CourseSelectionCommandFailure.CANNOT_CONFIRM ->
                        getString(R.string.course_selection_reconfirmation_failed)
                    CourseSelectionCommandFailure.SELECTION_NOT_OPEN ->
                        getString(R.string.course_selection_not_open_toast)
                }
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            viewModel.consumeSelectionCommandEvent()
        }
    }

    override fun onWebSessionRestored() {
        // A restored identity must never show a previous account's modal or submit its selection.
        attachmentDialog = null
        historicalFailureDialog = null
        refresh()
    }

    override fun refresh() {
        viewModel.startRefresh()
    }

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestNotificationPermission() {
        if (hasNotificationPermission()) {
            notificationPermissionReturn = true
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun requestExactAlarmPermission() {
        try {
            exactAlarmPermissionLauncher.launch(courseSelectionAlarmScheduler.exactAlarmSettingsIntent())
        } catch (_: ActivityNotFoundException) {
            exactAlarmPermissionReturn = false
        } catch (_: SecurityException) {
            exactAlarmPermissionReturn = false
        }
    }

    private fun showTermPicker() {
        val terms = viewModel.termsLiveData.value?.data.orEmpty()
        if (terms.isEmpty()) return
        PopUpCheckableList<TermItem>()
            .setTitle("选择学期")
            .setListData(terms.map(TermNameFormatter::fullTermName), terms)
            .setOnConfirmListener(object : PopUpCheckableList.OnConfirmListener<TermItem> {
                override fun OnConfirm(title: String?, key: TermItem) {
                    viewModel.selectTerm(key)
                }
            })
            .show(supportFragmentManager, "shenzhen_catalog_terms")
    }

    private fun showPoolPicker() {
        val labels = viewModel.pools.map { it.name }.toTypedArray()
        val current = viewModel.selectedPoolLiveData.value
        val checked = viewModel.pools.indexOfFirst { it.code == current?.code }.coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle("选择选课池")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                viewModel.selectPool(viewModel.pools[which])
                dialog.dismiss()
            }
            .show()
    }

    private fun showStudentTypePicker() {
        val labels = arrayOf("本科", "研究生")
        val checked = if (viewModel.studentTypeLiveData.value == "2") 1 else 0
        MaterialAlertDialogBuilder(this)
            .setTitle("培养层次")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                viewModel.selectStudentType(if (which == 1) "2" else "1")
                dialog.dismiss()
            }
            .show()
    }

    private fun openCourseRecommendation() {
        val term = viewModel.selectedTermDisplay.current() ?: return
        startActivity(ShenzhenCourseRecommendationActivity.intent(this, term))
    }

    private fun showCoursePlan() {
        if (viewModel.selectedTermLiveData.value == null) {
            Toast.makeText(this, "请先选择课程所在学期", Toast.LENGTH_SHORT).show()
            return
        }
        isShowingCoursePlanPreview = true
    }

    private fun showCourseAttachments(course: ShenzhenCourseCatalogItem) {
        attachmentDialog = CourseAttachmentDialogState(course = course, loading = true)
        viewModel.loadAttachments(course)
    }

    private fun showCourseActions(course: ShenzhenCourseCatalogItem) {
        if (viewModel.isGraduateCatalog) return
        showCourseAttachments(course)
    }

    private fun showHistoricalFailureRates(course: ShenzhenCourseCatalogItem) {
        historicalFailureDialog = HistoricalFailureDialogState(course = course, loading = true)
        if (!viewModel.loadHistoricalFailureRates(course)) {
            historicalFailureDialog = historicalFailureDialog?.copy(
                loading = false,
                error = "请先选择课程所在学期"
            )
        }
    }

    private fun retryHistoricalFailureRates() {
        historicalFailureDialog = historicalFailureDialog?.copy(loading = true, error = null)
        viewModel.retryHistoricalFailureRates()
    }

    private fun retryCourseAttachments() {
        attachmentDialog = attachmentDialog?.copy(loading = true, error = null)
        viewModel.retryAttachments()
    }

    private fun downloadAttachment(attachment: ShenzhenCourseAttachment) {
        if (
            Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownload = attachment
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        enqueueAttachmentDownload(attachment)
    }

    private fun enqueueAttachmentDownload(attachment: ShenzhenCourseAttachment) {
        runCatching {
            easRepository.downloadShenzhenCourseAttachment(attachment)
        }.onSuccess {
            Toast.makeText(this, "开始下载：${attachment.name}", Toast.LENGTH_SHORT).show()
        }.onFailure { error ->
            Toast.makeText(
                this,
                "下载失败：${error.message ?: "未知错误"}",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}

private data class CourseAttachmentDialogState(
    val course: ShenzhenCourseCatalogItem,
    val login: Boolean = false,
    val loading: Boolean = false,
    val attachments: List<ShenzhenCourseAttachment> = emptyList(),
    val error: String? = null
)

private data class HistoricalFailureDialogState(
    val course: ShenzhenCourseCatalogItem,
    val login: Boolean = false,
    val loading: Boolean = false,
    val report: ShenzhenHistoricalFailureReport? = null,
    val error: String? = null
)

private enum class ScheduleStep { NOTIFICATION, ALARM_GUIDANCE, ALARM, DATE, TIME }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShenzhenCourseCatalogScreen(
    uiState: CatalogUiState,
    source: ShenzhenCourseCatalogSource,
    term: TermItem?,
    pool: ShenzhenSelectionPool?,
    studentType: String,
    query: ShenzhenCourseCatalogQuery?,
    page: ShenzhenCourseCatalogPage?,
    refreshFailure: DataState<*>?,
    followedSectionIds: Set<String>,
    coursePlanDraft: CourseSelectionDraft?,
    selectedCourses: List<ShenzhenCourseCatalogItem>,
    selectedForSubmission: Set<String>,
    selectedSubmissionCourses: List<ShenzhenCourseCatalogItem>,
    selectionJobs: List<CourseSelectionJob>,
    inlineResults: Map<String, CourseSelectionCourseResult> = emptyMap(),
    isDirectSubmitting: Boolean = false,
    onQuickSubmitCourse: (ShenzhenCourseCatalogItem) -> Unit = {},
    onReconfirmDirect: () -> Unit = {},
    selectionFilters: ShenzhenCourseQueryFilters = ShenzhenCourseQueryFilters(),
    loginStudentType: String = "1",
    onToggleIgnoreConflicting: (Boolean) -> Unit = {},
    onToggleIgnoreZeroCapacity: (Boolean) -> Unit = {},
    onSelectCourseCategory: (String) -> Unit = {},
    graduateMode: Boolean = false,
    graduateCategories: List<GraduateSelectionCategory> = emptyList(),
    graduateFilters: GraduateFilterOptions? = null,
    notificationPermissionReturn: Boolean?,
    exactAlarmPermissionReturn: Boolean?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onConnectWeb: () -> Unit,
    onSelectSource: (ShenzhenCourseCatalogSource) -> Unit,
    onSearch: (String) -> Unit,
    onPreviousPage: () -> Unit,
    onNextPage: () -> Unit,
    onSelectTerm: () -> Unit,
    onSelectPool: () -> Unit,
    onSelectStudentType: () -> Unit,
    onSelectGraduateCategory: (String) -> Unit = {},
    onSelectGraduateCampus: (String) -> Unit = {},
    onSelectGraduateCollege: (String) -> Unit = {},
    onLoadGraduateFilters: () -> Unit = {},
    onRecommend: () -> Unit,
    onShowCoursePlan: () -> Unit,
    onCoursePlanConflict: (ShenzhenCourseCatalogItem) -> String?,
    onToggleFollow: (ShenzhenCourseCatalogItem) -> Unit,
    onToggleCoursePlan: (ShenzhenCourseCatalogItem) -> Unit,
    onToggleSubmission: (ShenzhenCourseCatalogItem) -> Unit,
    onCreateImmediateSelection: () -> Unit,
    onCreateScheduledSelection: (Long) -> Unit,
    onCancelSelectionJob: (String) -> Unit,
    onConfirmSelectionJob: (String) -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onNotificationPermissionConsumed: () -> Unit,
    hasNotificationPermission: () -> Boolean,
    onExactAlarmPermissionConsumed: () -> Unit,
    onBeginScheduleConfirmation: () -> Boolean,
    isScheduleConfirmationCurrent: () -> Boolean,
    onCancelScheduleConfirmation: () -> Unit,
    canScheduleExactAlarms: () -> Boolean,
    onOpenExactAlarmSettings: () -> Unit,
    attachmentDialog: CourseAttachmentDialogState?,
    historicalFailureDialog: HistoricalFailureDialogState?,
    onCourseClick: (ShenzhenCourseCatalogItem) -> Unit,
    onDismissAttachments: () -> Unit,
    onRetryAttachments: () -> Unit,
    onDownloadAttachment: (ShenzhenCourseAttachment) -> Unit,
    onDismissHistoricalFailure: () -> Unit,
    onRetryHistoricalFailure: () -> Unit
) {
    val tokens = HitaTheme.tokens
    val selectedCourseIds = selectedCourses.mapTo(hashSetOf()) { it.taskId.ifBlank { it.id } }
    val selectedRequestIds = selectedCourses.mapTo(hashSetOf()) { it.selectionRequestId }
    val openState = ShenzhenCourseSelectionUiPolicy.pageOpenState(page)
    val effectivePreviewCount = (selectedCourses + coursePlanDraft?.courses.orEmpty())
        .distinctBy { it.taskId.ifBlank { it.id } }
        .size
    val activeSelectionJobs = selectionJobs
        .filter { it.status == CourseSelectionJobStatus.WAITING || it.status == CourseSelectionJobStatus.RUNNING }
        .sortedBy { it.scheduledAtMillis }
    val terminalSelectionJobs = selectionJobs
        .filterNot { it.status == CourseSelectionJobStatus.WAITING || it.status == CourseSelectionJobStatus.RUNNING }
        .sortedByDescending { it.createdAtMillis }
    val isLoading = uiState is CatalogUiState.Loading ||
        (uiState is CatalogUiState.Ready && uiState.refreshing)
    val errorMessage = when (uiState) {
        is CatalogUiState.Error -> uiState.message
        is CatalogUiState.Ready -> if (query == null) stringResource(R.string.academic_terms_empty) else uiState.message
        is CatalogUiState.NeedsWebLogin -> null
        CatalogUiState.Loading -> null
    }
    var keyword by remember(query?.keyword) { mutableStateOf(query?.keyword.orEmpty()) }
    var selectedGraduateCategory by remember(graduateCategories) {
        mutableStateOf(graduateCategories.firstOrNull()?.id.orEmpty())
    }
    var showImmediateConfirmation by remember { mutableStateOf(false) }
    var showCategoryPicker by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var scheduleStep by rememberSaveable { mutableStateOf<ScheduleStep?>(null) }
    var scheduledDateMillis by rememberSaveable { mutableStateOf<Long?>(null) }

    fun cancelSchedule() {
        scheduleStep = null
        scheduledDateMillis = null
        onCancelScheduleConfirmation()
    }

    fun validateScheduleTarget(): Boolean {
        if (isScheduleConfirmationCurrent()) return true
        cancelSchedule()
        Toast.makeText(context, R.string.course_selection_schedule_changed, Toast.LENGTH_SHORT).show()
        return false
    }

    fun openScheduleConfirmation() {
        scheduleStep = if (canScheduleExactAlarms()) ScheduleStep.DATE else ScheduleStep.ALARM_GUIDANCE
    }

    // 冲突描述原本在 items{} 里逐卡现算（O(课程 × 会议²)），滚动时每帧重跑。
    // 这里按"当前页 + 已选/草稿"一次性求值，卡片只做 map 查表。
    val conflictMessages = remember(page, selectedCourses, coursePlanDraft, graduateMode) {
        val items = page?.items.orEmpty()
        if (graduateMode) {
            items.associate { conflictKey(it) to onCoursePlanConflict(it) }
        } else {
            items.filter { it.source == ShenzhenCourseCatalogSource.AVAILABLE }
                .associate { conflictKey(it) to onCoursePlanConflict(it) }
        }
    }

    LaunchedEffect(notificationPermissionReturn) {
        val granted = notificationPermissionReturn ?: return@LaunchedEffect
        onNotificationPermissionConsumed()
        if (scheduleStep == ScheduleStep.NOTIFICATION) {
            if (!granted) cancelSchedule()
            else if (validateScheduleTarget()) openScheduleConfirmation()
        }
    }
    LaunchedEffect(exactAlarmPermissionReturn) {
        val granted = exactAlarmPermissionReturn ?: return@LaunchedEffect
        onExactAlarmPermissionConsumed()
        if (scheduleStep == ScheduleStep.ALARM) {
            if (!granted) {
                cancelSchedule()
                Toast.makeText(context, R.string.course_selection_exact_alarm_not_granted, Toast.LENGTH_SHORT).show()
            } else if (validateScheduleTarget()) {
                scheduleStep = ScheduleStep.DATE
            }
        }
    }

    attachmentDialog?.let { state ->
        CourseAttachmentDialog(
            state = state,
            onDismiss = onDismissAttachments,
            onRetry = if (state.login) {
                { onDismissAttachments(); onConnectWeb() }
            } else onRetryAttachments,
            onDownload = onDownloadAttachment
        )
    }
    historicalFailureDialog?.let { state ->
        HistoricalFailureDialog(
            state = state,
            onDismiss = onDismissHistoricalFailure,
            onRetry = if (state.login) {
                { onDismissHistoricalFailure(); onConnectWeb() }
            } else onRetryHistoricalFailure
        )
    }
    if (showCategoryPicker) {
        CourseCategoryPickerDialog(
            selectedCode = selectionFilters.courseCategoryCode,
            studentType = loginStudentType,
            onSelect = { code ->
                showCategoryPicker = false
                onSelectCourseCategory(code)
            },
            onDismiss = { showCategoryPicker = false },
        )
    }
    if (showImmediateConfirmation) {
        ImmediateSelectionConfirmationDialog(
            courses = selectedSubmissionCourses,
            onDismiss = { showImmediateConfirmation = false },
            onConfirm = {
                showImmediateConfirmation = false
                onCreateImmediateSelection()
            }
        )
    }
    if (scheduleStep == ScheduleStep.ALARM_GUIDANCE) {
        ExactAlarmGuidanceDialog(
            onDismiss = ::cancelSchedule,
            onOpenSettings = {
                if (validateScheduleTarget()) {
                    scheduleStep = ScheduleStep.ALARM
                    onOpenExactAlarmSettings()
                }
            },
        )
    }
    if (scheduleStep == ScheduleStep.DATE) {
        SelectionScheduleDateDialog(
            onDismiss = ::cancelSchedule,
            onDateSelected = { dateMillis ->
                if (validateScheduleTarget()) {
                    scheduledDateMillis = dateMillis
                    scheduleStep = ScheduleStep.TIME
                }
            },
        )
    }
    if (scheduleStep == ScheduleStep.TIME) scheduledDateMillis?.let { dateMillis ->
        SelectionScheduleTimeDialog(
            dateMillis = dateMillis,
            courseCount = selectedSubmissionCourses.size,
            onDismiss = ::cancelSchedule,
            onConfirm = { scheduledAtMillis ->
                if (validateScheduleTarget()) {
                    cancelSchedule()
                    onCreateScheduledSelection(scheduledAtMillis)
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
            .semantics { testTagsAsResourceId = true }
    ) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(if (graduateMode) R.string.graduate_catalog_entry_title else R.string.shenzhen_course_catalog_title),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                        contentDescription = "返回",
                        modifier = Modifier.rotate(180f)
                    )
                }
            },
            actions = {
                // 紧凑化后的标准重登按钮保留完整文案契约，标题「课程浏览和选课」可同时完整显示。
                AcademicReloginButton(onConnectWeb)
                IconButton(onClick = onRefresh) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_settings_backup_restore_24),
                            contentDescription = "刷新"
                        )
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background
            )
        )

        if (refreshFailure != null) AcademicRefreshFeedback(refreshFailure, onRefresh, onRelogin = null)
        if (page == null && (uiState is CatalogUiState.NeedsWebLogin || uiState is CatalogUiState.Error)) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(tokens.spacing.lg),
                verticalArrangement = Arrangement.spacedBy(tokens.spacing.sm)
            ) {
                selectionJobItems(
                    activeJobs = if (graduateMode) emptyList() else activeSelectionJobs,
                    terminalJobs = if (graduateMode) emptyList() else terminalSelectionJobs,
                    onCancel = onCancelSelectionJob,
                    onReconfirm = onConfirmSelectionJob
                )
                if (uiState is CatalogUiState.Error) item {
                    CatalogErrorCard(message = uiState.message, onRetry = onRefresh)
                }
            }
            return@Column
        }

        if (!graduateMode && source == ShenzhenCourseCatalogSource.AVAILABLE) {
            // 「教务选课池」一行：左侧来源切换，右侧明确标注「选课池」的池选择框（不与「课程类别」混淆）。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = tokens.spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = true,
                    onClick = { onSelectSource(ShenzhenCourseCatalogSource.AVAILABLE) },
                    label = { Text("教务选课池", fontSize = 12.sp, maxLines = 1) },
                )
                FilterChip(
                    selected = false,
                    onClick = { onSelectSource(ShenzhenCourseCatalogSource.SCHOOL) },
                    label = { Text("全校课表", fontSize = 12.sp, maxLines = 1) },
                )
                Spacer(modifier = Modifier.weight(1f))
                val poolLabel = "选课池：${pool?.name ?: "选择"}"
                Surface(
                    onClick = onSelectPool,
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f),
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .testTag("selection_pool_selector"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(poolLabel, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_arrow_drop_down_24),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = tokens.spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm)
            ) {
                FilterChip(
                    selected = source == ShenzhenCourseCatalogSource.AVAILABLE,
                    onClick = { onSelectSource(ShenzhenCourseCatalogSource.AVAILABLE) },
                    label = {
                        Text(
                            if (graduateMode) stringResource(R.string.graduate_catalog_source_candidates)
                            else "教务选课池",
                            maxLines = 1,
                        )
                    },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = source == ShenzhenCourseCatalogSource.SCHOOL,
                    onClick = { onSelectSource(ShenzhenCourseCatalogSource.SCHOOL) },
                    label = { Text("全校课表", maxLines = 1) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        if (graduateMode) {
            Text(
                text = if (source == ShenzhenCourseCatalogSource.AVAILABLE) {
                    stringResource(R.string.graduate_catalog_candidates_hint)
                } else {
                    stringResource(R.string.graduate_catalog_school_hint)
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = tokens.spacing.lg)
            )
        }

        CatalogFilters(
            termName = term?.let(TermNameFormatter::fullTermName) ?: "选择学期",
            secondaryName = if (graduateMode) {
                if (source == ShenzhenCourseCatalogSource.AVAILABLE) {
                    graduateCategories.firstOrNull { it.id == selectedGraduateCategory }?.name
                        ?: graduateCategories.firstOrNull()?.name
                        ?: stringResource(R.string.graduate_catalog_all_categories)
                } else {
                    "研究生"
                }
            } else if (source == ShenzhenCourseCatalogSource.AVAILABLE) {
                pool?.name ?: "选择课程类型"
            } else if (studentType == "2") {
                "研究生"
            } else {
                "本科"
            },
            keyword = keyword,
            onKeywordChange = { keyword = it },
            onSearch = { onSearch(keyword) },
            onSelectTerm = onSelectTerm,
            onSelectSecondary = when {
                graduateMode && source == ShenzhenCourseCatalogSource.SCHOOL -> onLoadGraduateFilters
                graduateMode -> {
                    val category = graduateCategories.firstOrNull { it.id == selectedGraduateCategory }
                        ?: graduateCategories.firstOrNull()
                    ({
                        if (category != null) onSelectGraduateCategory(category.id)
                    })
                }
                source == ShenzhenCourseCatalogSource.AVAILABLE -> onSelectPool
                else -> onSelectStudentType
            },
            loginStudentType = loginStudentType,
            showCategoryInSecondarySlot = !graduateMode && source == ShenzhenCourseCatalogSource.AVAILABLE,
            showSelectionFilters = !graduateMode && source == ShenzhenCourseCatalogSource.AVAILABLE,
            filters = selectionFilters,
            onToggleIgnoreConflicting = onToggleIgnoreConflicting,
            onToggleIgnoreZeroCapacity = onToggleIgnoreZeroCapacity,
            onOpenCategoryPicker = { showCategoryPicker = true },
            onRecommend = if (!graduateMode) onRecommend else null,
            onShowCoursePlan = onShowCoursePlan,
            previewCount = effectivePreviewCount,
            modifier = Modifier.padding(horizontal = tokens.spacing.lg, vertical = tokens.spacing.xs)
        )

        if (graduateMode) {
            Text(
                text = stringResource(R.string.graduate_catalog_read_only_hint),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = tokens.spacing.lg)
            )
        }

        if (errorMessage != null) {
            Text(
                text = errorMessage,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = tokens.spacing.xl, vertical = tokens.spacing.xs)
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(
                start = tokens.spacing.lg,
                end = tokens.spacing.lg,
                top = tokens.spacing.xs,
                bottom = tokens.spacing.xl
            ),
            verticalArrangement = Arrangement.spacedBy(tokens.spacing.sm)
        ) {
            if (!graduateMode && source == ShenzhenCourseCatalogSource.AVAILABLE && page != null) {
                item(key = "selection-availability-banner") {
                    val isOpen = openState == true
                    val avail = page.selectionAvailability
                    val range = listOfNotNull(avail?.startsAt, avail?.endsAt).joinToString(" – ")
                    val serverNote = avail?.serverExplanation
                        ?.let { CourseSelectionMessageSanitizer.sanitize(it) }
                        ?.takeIf { it.isNotBlank() }
                    Surface(
                        modifier = Modifier.fillMaxWidth().testTag(
                            when (openState) {
                                true -> "course_selection_open_banner"
                                false -> "course_selection_closed_banner"
                                null -> "course_selection_unknown_open_banner"
                            },
                        ),
                        color = if (isOpen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(tokens.radius.sm),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = tokens.spacing.sm, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    stringResource(
                                        if (isOpen) R.string.course_selection_open_banner
                                        else if (openState == false) R.string.course_selection_closed_banner
                                        else R.string.course_selection_unknown_open_banner,
                                    ),
                                    color = if (isOpen) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                                if (range.isNotBlank() || serverNote != null) {
                                    Text(
                                        listOfNotNull(range.takeIf { it.isNotBlank() }, serverNote).joinToString(" · "),
                                        color = if (isOpen) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 1.dp),
                                    )
                                }
                            }
                            TextButton(
                                onClick = onRefresh,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                modifier = Modifier.heightIn(min = 30.dp),
                            ) {
                                Text(stringResource(R.string.course_selection_refresh_availability), fontSize = 11.sp, maxLines = 1)
                            }
                        }
                    }
                }
            }
            if (isDirectSubmitting) {
                item(key = "selection-direct-running") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            stringResource(R.string.course_selection_direct_running_hint),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = tokens.spacing.xs))
                    }
                }
            }
            // 顶部只放正在执行/等待中的任务；已结束的历史任务移到列表底部，不再遮挡课程浏览首屏。
            selectionJobItems(
                activeJobs = if (graduateMode) emptyList() else activeSelectionJobs,
                terminalJobs = emptyList(),
                onCancel = onCancelSelectionJob,
                onReconfirm = onConfirmSelectionJob
            )
            if (page != null) {
                item(key = "catalog-page-summary") {
                    Text(
                        text = "共 ${page.total} 条 · 第 ${page.page} 页",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                }
                items(page.items, key = { "${it.source}-${it.id}" }) { item ->
                    val selectedInEas = item.taskId.ifBlank { item.id } in selectedCourseIds ||
                        (item.selectionRequestId.isNotBlank() && item.selectionRequestId in selectedRequestIds)
                    CourseCatalogCard(
                        item = item,
                        followed = item.taskId.ifBlank { item.id } in followedSectionIds,
                        selectedInEas = selectedInEas,
                        inCoursePlan = item.taskId.ifBlank { item.id } in coursePlanDraft?.courseIds.orEmpty(),
                        conflictMessage = conflictMessages[conflictKey(item)],
                        selectable = !selectedInEas && ShenzhenCourseSelectionUiPolicy.canSubmitForCourse(item, page),
                        selectedForSubmission = item.selectionRequestId.isNotBlank() &&
                            item.selectionRequestId in selectedForSubmission,
                        showSelectionBadge = !graduateMode && selectedInEas,
                        quickSubmitEnabled = !graduateMode && openState == true && !selectedInEas &&
                            item.selectionRequestId.isNotBlank() && !isDirectSubmitting,
                        inlineResult = inlineResults[item.selectionRequestId],
                        onToggleFollow = { onToggleFollow(item) },
                        onToggleCoursePlan = { onToggleCoursePlan(item) },
                        onToggleSubmission = { onToggleSubmission(item) },
                        onQuickSubmit = { onQuickSubmitCourse(item) },
                        onReconfirm = onReconfirmDirect,
                        onClick = { onCourseClick(item) }
                    )
                }
                item {
                    PaginationRow(
                        page = page.page,
                        hasNext = page.hasNextPage,
                        onPrevious = onPreviousPage,
                        onNext = onNextPage
                    )
                }
                if (!graduateMode && terminalSelectionJobs.isNotEmpty()) {
                    selectionJobItems(
                        activeJobs = emptyList(),
                        terminalJobs = terminalSelectionJobs,
                        onCancel = onCancelSelectionJob,
                        onReconfirm = onConfirmSelectionJob,
                    )
                }
            } else if (isLoading) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }
            }
        }
        if (source == ShenzhenCourseCatalogSource.AVAILABLE && !graduateMode && openState == true) {
            SelectionActionBar(
                selectedCount = selectedSubmissionCourses.size,
                isSubmitting = isDirectSubmitting,
                onSubmitNow = { showImmediateConfirmation = true },
                onSchedule = {
                    if (scheduleStep == null) {
                        if (!onBeginScheduleConfirmation()) {
                            Toast.makeText(context, R.string.course_selection_schedule_changed, Toast.LENGTH_SHORT).show()
                        } else if (!hasNotificationPermission()) {
                            scheduleStep = ScheduleStep.NOTIFICATION
                            onRequestNotificationPermission()
                        } else {
                            openScheduleConfirmation()
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun SelectionActionBar(
    selectedCount: Int,
    isSubmitting: Boolean,
    onSubmitNow: () -> Unit,
    onSchedule: () -> Unit
) {
    val tokens = HitaTheme.tokens
    Surface(
        modifier = Modifier.navigationBarsPadding(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = tokens.spacing.md, vertical = tokens.spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.course_selection_selected_count, selectedCount),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 1,
                )
                if (isSubmitting) {
                    Text(
                        text = stringResource(R.string.course_selection_status_running),
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
            }
            OutlinedButton(
                onClick = onSchedule,
                enabled = selectedCount > 0 && !isSubmitting,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.heightIn(min = 38.dp).testTag("course_selection_schedule_submit"),
            ) {
                Text(stringResource(R.string.course_selection_schedule_submit), fontSize = 12.sp, maxLines = 1)
            }
            Button(
                onClick = onSubmitNow,
                enabled = selectedCount > 0 && !isSubmitting,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.heightIn(min = 38.dp).testTag("course_selection_submit_now"),
            ) {
                Text(stringResource(R.string.course_selection_quick_submit), fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ImmediateSelectionConfirmationDialog(
    courses: List<ShenzhenCourseCatalogItem>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.course_selection_immediate_title)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.course_selection_real_side_effect_warning),
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.course_selection_selected_courses_title),
                    modifier = Modifier.padding(top = 12.dp),
                    fontWeight = FontWeight.Medium
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(courses, key = { "confirm-${it.selectionRequestId}" }) { course ->
                        Text(
                            text = stringResource(
                                R.string.course_selection_course_name_item,
                                course.courseName
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = courses.isNotEmpty()) {
                Text(stringResource(R.string.course_selection_confirm_submit))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun ExactAlarmGuidanceDialog(
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.course_selection_exact_alarm_title)) },
        text = {
            Text(stringResource(R.string.course_selection_exact_alarm_permission_explanation))
        },
        confirmButton = {
            TextButton(onClick = onOpenSettings) {
                Text(stringResource(R.string.course_selection_open_exact_alarm_settings))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionScheduleDateDialog(
    onDismiss: () -> Unit,
    onDateSelected: (Long) -> Unit
) {
    val initialSelection = remember { defaultSelectionScheduleMillis() }
    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialSelection)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = { datePickerState.selectedDateMillis?.let(onDateSelected) },
                enabled = datePickerState.selectedDateMillis != null
            ) {
                Text(stringResource(R.string.course_selection_next_to_time))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    ) {
        DatePicker(
            state = datePickerState,
            title = {
                Text(
                    text = stringResource(R.string.course_selection_choose_date),
                    modifier = Modifier.padding(start = 24.dp, top = 16.dp)
                )
            },
            showModeToggle = false
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionScheduleTimeDialog(
    dateMillis: Long,
    courseCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit
) {
    val initialSelection = remember { Calendar.getInstance().apply { add(Calendar.MINUTE, 1) } }
    val timePickerState = rememberTimePickerState(
        initialHour = initialSelection.get(Calendar.HOUR_OF_DAY),
        initialMinute = initialSelection.get(Calendar.MINUTE),
        is24Hour = true
    )
    var secondsInput by remember {
        mutableStateOf(initialSelection.get(Calendar.SECOND).toString().padStart(2, '0'))
    }
    var validationError by remember { mutableStateOf<Int?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.course_selection_choose_time)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(
                        R.string.course_selection_schedule_date,
                        formatSelectionDate(dateMillis)
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                )
                TimePicker(state = timePickerState)
                OutlinedTextField(
                    value = secondsInput,
                    onValueChange = { value ->
                        if (value.length <= 2 && value.all { it.isDigit() }) {
                            secondsInput = value
                            validationError = null
                        }
                    },
                    label = { Text(stringResource(R.string.course_selection_seconds)) },
                    singleLine = true,
                    isError = validationError != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = stringResource(
                        R.string.course_selection_schedule_course_count,
                        courseCount
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                )
                validationError?.let { messageRes ->
                    Text(
                        text = stringResource(messageRes),
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val seconds = secondsInput.toIntOrNull()
                if (seconds == null || seconds !in 0..59) {
                    validationError = R.string.course_selection_invalid_seconds
                } else {
                    val scheduledAtMillis = combineSelectionDateTime(
                        dateMillis = dateMillis,
                        hour = timePickerState.hour,
                        minute = timePickerState.minute,
                        second = seconds
                    )
                    when (ShenzhenCourseSelectionUiPolicy.validateSchedule(
                        now = System.currentTimeMillis(),
                        scheduled = scheduledAtMillis
                    )) {
                        CourseSelectionScheduleValidation.VALID -> onConfirm(scheduledAtMillis)
                        CourseSelectionScheduleValidation.TOO_SOON,
                        CourseSelectionScheduleValidation.TOO_FAR ->
                            validationError = R.string.course_selection_schedule_range_error
                    }
                }
            }) {
                Text(stringResource(R.string.course_selection_create_schedule))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

private fun LazyListScope.selectionJobItems(
    activeJobs: List<CourseSelectionJob>,
    terminalJobs: List<CourseSelectionJob>,
    onCancel: (String) -> Unit,
    onReconfirm: (String) -> Unit
) {
    if (activeJobs.isNotEmpty()) {
        item {
            SelectionJobSectionTitle(R.string.course_selection_active_jobs)
        }
        items(activeJobs, key = { "selection-job-${it.id}" }) { job ->
            SelectionJobCard(
                job = job,
                onCancel = { onCancel(job.id) },
                onReconfirm = { onReconfirm(job.id) }
            )
        }
    }
    if (terminalJobs.isNotEmpty()) {
        item {
            SelectionJobSectionTitle(R.string.course_selection_recent_jobs)
        }
        items(terminalJobs, key = { "selection-job-${it.id}" }) { job ->
            SelectionJobCard(
                job = job,
                onCancel = { onCancel(job.id) },
                onReconfirm = { onReconfirm(job.id) }
            )
        }
    }
}

@Composable
private fun SelectionJobSectionTitle(titleRes: Int) {
    Text(
        text = stringResource(titleRes),
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 8.dp)
    )
}

@Composable
private fun SelectionJobCard(
    job: CourseSelectionJob,
    onCancel: () -> Unit,
    onReconfirm: () -> Unit
) {
    val tokens = HitaTheme.tokens
    val shape = RoundedCornerShape(tokens.radius.lg)
    val canReconfirm = job.status !in setOf(
        CourseSelectionJobStatus.WAITING,
        CourseSelectionJobStatus.RUNNING,
        CourseSelectionJobStatus.CANCELLED
    ) && job.results.any {
        it.status == CourseSelectionCourseStatus.UNCONFIRMED ||
            it.status == CourseSelectionCourseStatus.UNKNOWN
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .hitaGlassCardModifier(shape),
        shape = shape,
        colors = hitaGlassCardColors(),
        border = hitaGlassCardBorder(),
        elevation = CardDefaults.cardElevation(0.dp)
    ) {
        Column(modifier = Modifier.padding(tokens.spacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = selectionJobStatusText(job.status),
                    color = selectionJobStatusColor(job.status),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = stringResource(
                        R.string.course_selection_job_course_count,
                        job.courses.size
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp
                )
            }
            Text(
                text = stringResource(
                    R.string.course_selection_job_schedule,
                    formatSelectionTime(job.scheduledAtMillis)
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
            if (job.message.isNotBlank()) {
                Text(
                    text = job.message,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            HorizontalDivider(
                modifier = Modifier.padding(vertical = tokens.spacing.sm),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
            )
            job.courses.forEach { course ->
                val result = job.results.firstOrNull { it.courseId == course.courseId }
                Text(
                    text = stringResource(
                        R.string.course_selection_job_course_result,
                        course.courseName,
                        selectionCourseResultText(job.status, result?.status)
                    ),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 2.dp)
                )
                if (!result?.message.isNullOrBlank()) {
                    Text(
                        text = result?.message.orEmpty(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(start = 12.dp, top = 2.dp)
                    )
                }
            }
            if (job.status == CourseSelectionJobStatus.WAITING || canReconfirm) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = tokens.spacing.sm),
                    horizontalArrangement = Arrangement.End
                ) {
                    if (job.status == CourseSelectionJobStatus.WAITING) {
                        TextButton(onClick = onCancel) {
                            Text(stringResource(R.string.course_selection_cancel_job))
                        }
                    }
                    if (canReconfirm) {
                        TextButton(onClick = onReconfirm) {
                            Text(stringResource(R.string.course_selection_reconfirm_results))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun selectionJobStatusText(status: CourseSelectionJobStatus): String = stringResource(
    when (status) {
        CourseSelectionJobStatus.WAITING -> R.string.course_selection_status_waiting
        CourseSelectionJobStatus.RUNNING -> R.string.course_selection_status_running
        CourseSelectionJobStatus.COMPLETED -> R.string.course_selection_status_completed
        CourseSelectionJobStatus.PARTIAL -> R.string.course_selection_status_partial
        CourseSelectionJobStatus.FAILED -> R.string.course_selection_status_failed
        CourseSelectionJobStatus.CANCELLED -> R.string.course_selection_status_cancelled
    }
)

@Composable
private fun selectionCourseResultText(
    jobStatus: CourseSelectionJobStatus,
    resultStatus: CourseSelectionCourseStatus?
): String = stringResource(
    when (resultStatus) {
        CourseSelectionCourseStatus.CONFIRMED -> R.string.course_selection_result_confirmed
        CourseSelectionCourseStatus.UNCONFIRMED -> R.string.course_selection_result_unconfirmed
        CourseSelectionCourseStatus.BUSINESS_FAILURE -> R.string.course_selection_result_business_failure
        CourseSelectionCourseStatus.AUTH_REQUIRED -> R.string.course_selection_result_auth_required
        CourseSelectionCourseStatus.UNKNOWN -> R.string.course_selection_result_unknown
        null -> when (jobStatus) {
            CourseSelectionJobStatus.WAITING -> R.string.course_selection_result_waiting
            CourseSelectionJobStatus.RUNNING -> R.string.course_selection_result_running
            else -> R.string.course_selection_result_missing
        }
    }
)

@Composable
private fun selectionJobStatusColor(status: CourseSelectionJobStatus) = when (status) {
    CourseSelectionJobStatus.COMPLETED -> MaterialTheme.colorScheme.primary
    CourseSelectionJobStatus.PARTIAL,
    CourseSelectionJobStatus.FAILED -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun defaultSelectionScheduleMillis(): Long = Calendar.getInstance().apply {
    add(Calendar.MINUTE, 1)
}.timeInMillis

private fun combineSelectionDateTime(
    dateMillis: Long,
    hour: Int,
    minute: Int,
    second: Int
): Long {
    val selectedDate = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        timeInMillis = dateMillis
    }
    return Calendar.getInstance().apply {
        set(Calendar.YEAR, selectedDate.get(Calendar.YEAR))
        set(Calendar.MONTH, selectedDate.get(Calendar.MONTH))
        set(Calendar.DAY_OF_MONTH, selectedDate.get(Calendar.DAY_OF_MONTH))
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, second)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}

private fun formatSelectionDate(timeMillis: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(timeMillis)

private fun formatSelectionTime(timeMillis: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(timeMillis)

@Composable
private fun CatalogErrorCard(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = HitaTheme.tokens
    val shape = RoundedCornerShape(tokens.radius.lg)
    Card(
        modifier = modifier
            .fillMaxWidth()
            .hitaGlassCardModifier(shape),
        shape = shape,
        colors = hitaGlassCardColors(),
        border = hitaGlassCardBorder(),
        elevation = CardDefaults.cardElevation(0.dp)
    ) {
        Column(modifier = Modifier.padding(tokens.spacing.lg)) {
            Text("课程数据暂不可用", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = message,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = tokens.spacing.sm)
            )
            Button(onClick = onRetry, modifier = Modifier.padding(top = tokens.spacing.lg)) {
                Text("重试")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CatalogFilters(
    termName: String,
    secondaryName: String,
    keyword: String,
    onKeywordChange: (String) -> Unit,
    onSearch: () -> Unit,
    onSelectTerm: () -> Unit,
    onSelectSecondary: () -> Unit,
    loginStudentType: String = "1",
    showCategoryInSecondarySlot: Boolean = false,
    showSelectionFilters: Boolean = false,
    filters: ShenzhenCourseQueryFilters = ShenzhenCourseQueryFilters(),
    onToggleIgnoreConflicting: (Boolean) -> Unit = {},
    onToggleIgnoreZeroCapacity: (Boolean) -> Unit = {},
    onOpenCategoryPicker: () -> Unit = {},
    onRecommend: (() -> Unit)? = null,
    onShowCoursePlan: (() -> Unit)? = null,
    previewCount: Int = 0,
    modifier: Modifier = Modifier
) {
    val tokens = HitaTheme.tokens
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            FilterValue(termName, onSelectTerm, Modifier.weight(1f))
            if (showCategoryInSecondarySlot) {
                // 唯一的「课程类别」选择入口放在选学期旁边；下方不再重复出现课程类别选择控件。
                val categoryText = ShenzhenCourseCategoryCatalog.displayNameForStudentType(
                    filters.courseCategoryCode, loginStudentType,
                )
                FilterValue(
                    text = if (filters.courseCategoryCode.isBlank()) "课程类别：全部" else "课程类别：$categoryText",
                    onClick = onOpenCategoryPicker,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("filter_course_category"),
                )
            } else {
                FilterValue(secondaryName, onSelectSecondary, Modifier.weight(1f))
            }
        }
        OutlinedTextField(
            value = keyword,
            onValueChange = onKeywordChange,
            placeholder = { Text("课程名 / 代码 / 教师", fontSize = 13.sp, maxLines = 1) },
            textStyle = TextStyle(fontSize = 14.sp),
            singleLine = true,
            leadingIcon = {
                Icon(
                    painter = painterResource(R.drawable.ic_baseline_search_24),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            trailingIcon = {
                if (keyword.isNotEmpty()) {
                    TextButton(
                        onClick = { onKeywordChange(""); onSearch() },
                        contentPadding = PaddingValues(horizontal = 6.dp),
                    ) {
                        Text("清空", fontSize = 11.sp, maxLines = 1)
                    }
                } else {
                    IconButton(onClick = onSearch, modifier = Modifier.size(38.dp)) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_search_24),
                            contentDescription = "搜索",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            shape = RoundedCornerShape(tokens.radius.md),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = tokens.spacing.xs)
                .testTag("catalog_keyword_input"),
        )

        if (showSelectionFilters) {
            // 同一行、不换行、四等宽统一高度/圆角/字号的按钮组：忽略冲突、忽略零余量、智能推荐、选课预览。
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(top = tokens.spacing.xs),
            ) {
                SelectionControlPill(
                    text = "忽略冲突",
                    selected = filters.ignoreConflicting,
                    isToggle = true,
                    onClick = { onToggleIgnoreConflicting(!filters.ignoreConflicting) },
                    modifier = Modifier.weight(1f).testTag("filter_ignore_conflict"),
                )
                SelectionControlPill(
                    text = "忽略零余量",
                    selected = filters.ignoreZeroCapacity,
                    isToggle = true,
                    onClick = { onToggleIgnoreZeroCapacity(!filters.ignoreZeroCapacity) },
                    modifier = Modifier.weight(1f).testTag("filter_ignore_zero_capacity"),
                )
                if (onRecommend != null) {
                    SelectionControlPill(
                        text = "智能推荐",
                        selected = false,
                        isToggle = false,
                        onClick = onRecommend,
                        modifier = Modifier.weight(1f).testTag("catalog_smart_recommend"),
                    )
                }
                if (onShowCoursePlan != null) {
                    SelectionControlPill(
                        text = "选课预览",
                        selected = false,
                        isToggle = false,
                        onClick = onShowCoursePlan,
                        modifier = Modifier.weight(1f).testTag("catalog_course_plan_preview"),
                    )
                }
            }
        } else if (onShowCoursePlan != null || onRecommend != null) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
                modifier = Modifier.fillMaxWidth().padding(top = tokens.spacing.xs),
            ) {
                if (onRecommend != null) {
                    TextButton(
                        onClick = onRecommend,
                        contentPadding = PaddingValues(horizontal = tokens.spacing.sm),
                        modifier = Modifier.testTag("catalog_smart_recommend"),
                    ) {
                        Text("智能推荐", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                    }
                }
                if (onShowCoursePlan != null) {
                    TextButton(
                        onClick = onShowCoursePlan,
                        contentPadding = PaddingValues(horizontal = tokens.spacing.sm),
                        modifier = Modifier.testTag("catalog_course_plan_preview"),
                    ) {
                        Text("选课预览 $previewCount", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectionControlPill(
    text: String,
    selected: Boolean,
    isToggle: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = when {
        isToggle && selected -> MaterialTheme.colorScheme.primaryContainer
        isToggle -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f)
        else -> MaterialTheme.colorScheme.surface
    }
    val fg = when {
        isToggle && selected -> MaterialTheme.colorScheme.onPrimaryContainer
        isToggle -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.primary
    }
    val border = if (isToggle) null else BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 38.dp),
        shape = RoundedCornerShape(10.dp),
        color = bg,
        contentColor = fg,
        border = border,
    ) {
        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp), contentAlignment = Alignment.Center) {
            Text(
                text,
                fontSize = 12.sp,
                maxLines = 1,
                fontWeight = if (isToggle && selected) FontWeight.SemiBold else FontWeight.Medium,
            )
        }
    }
}

/**
 * 课程类别选择对话框（与学期旁唯一类别框配套）：
 * 本科显示完整 37 项（19 一级 + 文理通识下 10 二级 + 4 个二级下 8 三级，严格按 fdm 层级），默认全部展开可见二三级；
 * 研究生显示官方 52 项一级类别，支持折叠/名称搜索；任意层级点击选中后传该节点 dm 给 p_kclb。
 */
@Composable
private fun CourseCategoryPickerDialog(
    selectedCode: String,
    studentType: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var search by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(ShenzhenCourseCategoryCatalog.defaultExpandedFor(studentType)) }
    val visibleNodes = remember(studentType, expanded, search) {
        ShenzhenCourseCategoryCatalog.visibleNodesForStudentType(
            studentType = studentType,
            expandedCodes = expanded,
            query = search,
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择课程类别", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("搜索类别名称", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("course_category_search_input"),
                )
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp).padding(top = HitaTheme.tokens.spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    item(key = "category-all") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect("") }
                                .padding(vertical = 10.dp, horizontal = 4.dp)
                                .testTag("course_category_item_all"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "不限类别（全部）",
                                fontSize = 14.sp,
                                fontWeight = if (selectedCode.isBlank()) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selectedCode.isBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            if (selectedCode.isBlank()) {
                                Text("✓", color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
                            }
                        }
                    }
                    items(visibleNodes, key = { it.code }) { node ->
                        CategoryNodeRow(
                            node = node,
                            selected = node.code == selectedCode,
                            expanded = node.code in expanded,
                            queryActive = search.isNotBlank() || ShenzhenCourseCategoryCatalog.isGraduateStudentType(studentType),
                            onToggleExpand = {
                                expanded = if (node.code in expanded) expanded - node.code else expanded + node.code
                            },
                            onClick = { onSelect(node.code) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun CategoryNodeRow(
    node: ShenzhenCourseCategoryNode,
    selected: Boolean,
    expanded: Boolean,
    queryActive: Boolean,
    onToggleExpand: () -> Unit,
    onClick: () -> Unit,
) {
    val hasChildren = remember(node.code) { ShenzhenCourseCategoryCatalog.hasChildren(node.code) }
    Surface(
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .testTag("course_category_item_${node.code}")
                .padding(vertical = 8.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasChildren && !queryActive) {
                Box(
                    modifier = Modifier.size(28.dp).clickable(onClick = onToggleExpand),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (expanded) "▾" else "▸", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Spacer(modifier = Modifier.width(28.dp))
            }
            Text(
                text = node.name,
                fontSize = 14.sp,
                fontWeight = if (selected || node.level == 1) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = ((node.level - 1) * 14).dp),
            )
            if (selected) {
                Text("✓", color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun FilterValue(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.heightIn(min = 38.dp).clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
            Icon(
                painter = painterResource(R.drawable.ic_baseline_arrow_drop_down_24),
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun CourseCatalogCard(
    item: ShenzhenCourseCatalogItem,
    followed: Boolean,
    selectedInEas: Boolean,
    inCoursePlan: Boolean,
    conflictMessage: String?,
    selectable: Boolean,
    selectedForSubmission: Boolean,
    showSelectionBadge: Boolean = false,
    quickSubmitEnabled: Boolean = false,
    inlineResult: CourseSelectionCourseResult? = null,
    onToggleFollow: () -> Unit,
    onToggleCoursePlan: () -> Unit,
    onToggleSubmission: () -> Unit,
    onQuickSubmit: () -> Unit = {},
    onReconfirm: () -> Unit = {},
    onClick: () -> Unit
) {
    val tokens = HitaTheme.tokens
    val shape = RoundedCornerShape(tokens.radius.lg)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .hitaGlassCardModifier(shape)
            .clickable(onClick = onClick),
        shape = shape,
        colors = hitaGlassCardColors(),
        border = hitaGlassCardBorder(),
        elevation = CardDefaults.cardElevation(0.dp)
    ) {
        Column(modifier = Modifier.padding(tokens.spacing.md)) {
            // 标题区与右侧学分、「加入预览」统一垂直居中对齐：学分与按钮同一中线，不再因 TextButton 默认内边距上下错位。
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        item.courseName,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.courseCode.isNotBlank()) {
                        Text(
                            item.courseCode,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 1.dp),
                            maxLines = 1,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
                ) {
                    if (item.credits.isNotBlank()) {
                        Text(
                            "${item.credits} 学分",
                            color = MaterialTheme.colorScheme.primary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    if (selectedInEas) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(50),
                        ) {
                            Text(
                                "教务已选",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = onToggleCoursePlan,
                            enabled = true,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier
                                .heightIn(min = 32.dp)
                                .testTag("preview_toggle_${item.selectionRequestId.ifBlank { item.id }}"),
                        ) {
                            Text(
                                if (inCoursePlan) "已加入" else "加入预览",
                                fontSize = 12.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            if (showSelectionBadge) {
                Text(
                    text = stringResource(R.string.course_selection_selected_badge_eas),
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .padding(top = tokens.spacing.sm)
                        .testTag("selected_eas_badge_${item.selectionRequestId}"),
                )
            }
            if (selectable) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clickable(onClick = onToggleSubmission),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = selectedForSubmission,
                            onCheckedChange = null
                        )
                        Text(
                            text = stringResource(
                                if (selectedForSubmission) {
                                    R.string.course_selection_selected_for_submission
                                } else {
                                    R.string.course_selection_select_for_submission
                                }
                            ),
                            color = if (selectedForSubmission) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            fontWeight = FontWeight.Medium,
                            fontSize = 13.sp,
                        )
                    }
                    if (quickSubmitEnabled) {
                        Button(
                            onClick = onQuickSubmit,
                            modifier = Modifier.testTag("quick_submit_${item.selectionRequestId}"),
                        ) {
                            Text(stringResource(R.string.course_selection_row_submit_action), fontSize = 13.sp)
                        }
                    }
                }
            }
            if (inlineResult != null) {
                val resultStatus = inlineResult.status
                val color = when (resultStatus) {
                    CourseSelectionCourseStatus.CONFIRMED -> MaterialTheme.colorScheme.primary
                    CourseSelectionCourseStatus.BUSINESS_FAILURE -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                val statusText = when (resultStatus) {
                    CourseSelectionCourseStatus.CONFIRMED ->
                        stringResource(R.string.course_selection_result_confirmed)
                    CourseSelectionCourseStatus.BUSINESS_FAILURE ->
                        inlineResult.message.ifBlank { stringResource(R.string.course_selection_result_business_failure) }
                    CourseSelectionCourseStatus.AUTH_REQUIRED ->
                        stringResource(R.string.course_selection_result_auth_required)
                    CourseSelectionCourseStatus.UNCONFIRMED ->
                        listOf(stringResource(R.string.course_selection_inline_unconfirmed), inlineResult.message)
                            .filter { it.isNotBlank() }.joinToString("：")
                    CourseSelectionCourseStatus.UNKNOWN ->
                        stringResource(R.string.course_selection_result_unknown) + " · " +
                            stringResource(R.string.course_selection_no_auto_retry_hint)
                }
                Column(modifier = Modifier.fillMaxWidth().padding(top = tokens.spacing.xs).testTag("inline_result_${item.selectionRequestId}")) {
                    Text(statusText, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    if (resultStatus == CourseSelectionCourseStatus.UNKNOWN || resultStatus == CourseSelectionCourseStatus.UNCONFIRMED) {
                        TextButton(onClick = onReconfirm, modifier = Modifier.testTag("reconfirm_${item.selectionRequestId}")) {
                            Text(stringResource(R.string.course_selection_reconfirm_results), fontSize = 12.sp)
                        }
                    }
                }
            }
            val metadata = listOf(
                item.teacher,
                item.offeringCollege,
                item.campus,
                item.courseNature,
                item.courseCategory,
                item.teachingLanguage
            ).filter { it.isNotBlank() }.distinct().joinToString(" · ")
            if (metadata.isNotBlank()) {
                Text(
                    metadata,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            if (item.selectionRequirement.isNotBlank()) {
                Text(
                    text = "适用范围：${item.selectionRequirement}",
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            if (item.schedule.isNotBlank()) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                )
                Text(item.schedule, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (conflictMessage != null) {
                Text(
                    text = conflictMessage,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = tokens.spacing.sm)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (item.source == ShenzhenCourseCatalogSource.SCHOOL) {
                    TextButton(
                        onClick = onToggleFollow,
                        enabled = followed || item.isFollowable,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                        modifier = Modifier.heightIn(min = 30.dp),
                    ) {
                        Text(
                            when {
                                followed -> "已关注"
                                item.isFollowable -> "关注此课程"
                                else -> "时间不完整"
                            },
                            fontSize = 12.sp,
                            maxLines = 1,
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                }
                if (item.selectionPoolName.isNotBlank()) {
                    Text(
                        item.selectionPoolName,
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                } else if (item.trainingLevel.isNotBlank()) {
                    Text(item.trainingLevel, color = MaterialTheme.colorScheme.primary, fontSize = 11.sp, maxLines = 1)
                }
                Spacer(modifier = Modifier.weight(1f))
                val seats = when {
                    item.selectedCount != null && item.capacity != null ->
                        "已选 ${item.selectedCount} / ${item.capacity}"
                    item.capacity != null -> "容量 ${item.capacity}"
                    else -> ""
                }
                if (seats.isNotBlank()) {
                    val full = item.capacity != null && item.selectedCount != null &&
                        item.selectedCount >= item.capacity
                    Text(
                        seats,
                        color = if (full) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun CourseAttachmentDialog(
    state: CourseAttachmentDialogState,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onDownload: (ShenzhenCourseAttachment) -> Unit
) {
    val tokens = HitaTheme.tokens
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("教学附件")
                Text(
                    text = state.course.courseName,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            when {
                state.loading -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(96.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
                state.error != null -> Column {
                    Text(state.error, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(
                        onClick = onRetry,
                        modifier = Modifier.padding(top = tokens.spacing.sm)
                    ) {
                        Text(stringResource(if (state.login) R.string.eas_relogin_entry else R.string.stale_data_retry))
                    }
                }
                state.attachments.isEmpty() -> Text(
                    "该课程暂未发布可下载的课程简介或教学大纲。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                else -> Column(verticalArrangement = Arrangement.spacedBy(tokens.spacing.sm)) {
                    state.attachments.forEach { attachment ->
                        AttachmentRow(attachment = attachment, onClick = { onDownload(attachment) })
                    }
                    Text(
                        text = "点击附件后将保存到系统“下载”目录",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun AttachmentRow(
    attachment: ShenzhenCourseAttachment,
    onClick: () -> Unit
) {
    val label = when (attachment.kind) {
        ShenzhenCourseAttachmentKind.COURSE_DESCRIPTION -> "课程简介"
        ShenzhenCourseAttachmentKind.CHINESE_SYLLABUS -> "中文教学大纲"
        ShenzhenCourseAttachmentKind.ENGLISH_SYLLABUS -> "英文教学大纲"
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.58f)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                text = attachment.name,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            val size = attachment.sizeBytes?.takeIf { it >= 0 }?.let(::formatFileSize)
            Text(
                text = listOfNotNull(label, size).joinToString(" · "),
                color = MaterialTheme.colorScheme.primary,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

@Composable
private fun HistoricalFailureDialog(
    state: HistoricalFailureDialogState,
    onDismiss: () -> Unit,
    onRetry: () -> Unit
) {
    val report = state.report
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("两年前各教师挂科率")
                Text(
                    text = state.course.courseName,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            when {
                state.loading -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
                state.error != null -> Column {
                    Text(state.error, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = onRetry, modifier = Modifier.padding(top = 8.dp)) {
                        Text(stringResource(if (state.login) R.string.eas_relogin_entry else R.string.stale_data_retry))
                    }
                }
                report == null -> Text("尚未生成查询结果")
                report.teacherRates.isEmpty() -> Column {
                    Text(
                        if (report.matchedClassCount == 0) {
                            "${report.targetTerm.name} 没有找到对应的同课程教学班。"
                        } else {
                            "找到 ${report.matchedClassCount} 个教学班，但教务没有返回可分析的分项成绩。"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> Column {
                    Text(
                        text = "${report.targetTerm.name} · ${report.analyzedClassCount} 个教学班",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .padding(top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(report.teacherRates, key = { it.teacher }) { rate ->
                            TeacherFailureRateRow(rate)
                        }
                    }
                    if (report.skippedClassCount > 0) {
                        Text(
                            text = "另有 ${report.skippedClassCount} 个教学班未返回可分析成绩",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                    Text(
                        text = "按教务 seeFx 分项折算；含空白分项的学生按 0 分计入",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun TeacherFailureRateRow(rate: ShenzhenTeacherFailureRate) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.58f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(rate.teacher, fontWeight = FontWeight.Medium)
                Text(
                    text = "${rate.failCount} / ${rate.studentCount} 人未及格 · ${rate.classCount} 个教学班",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Text(
                    text = String.format(
                        Locale.ROOT,
                        "平均 %.2f · 前20%%平均 %.2f",
                        rate.averageScore,
                        rate.top20AverageScore
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 2.dp)
                )
                if (rate.excludedIncompleteStudentCount > 0) {
                    Text(
                        text = "${rate.excludedIncompleteStudentCount} 人含空白分项，按 0 分计入",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
            Text(
                text = String.format(Locale.ROOT, "%.2f%%", rate.failureRate),
                color = MaterialTheme.colorScheme.primary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

private fun conflictKey(course: ShenzhenCourseCatalogItem): String =
    "${course.source}-${course.taskId.ifBlank { course.id }}"

private fun formatFileSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
private fun PaginationRow(
    page: Int,
    hasNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedButton(onClick = onPrevious, enabled = page > 1) { Text("上一页") }
        Spacer(modifier = Modifier.width(16.dp))
        Text("第 $page 页", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.width(16.dp))
        OutlinedButton(onClick = onNext, enabled = hasNext) { Text("下一页") }
    }
}
