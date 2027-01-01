@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package cn.limpu.hita.ui.evaluation

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import cn.limpu.hita.R
import cn.limpu.hita.data.model.evaluation.EvaluationAnswerDraft
import cn.limpu.hita.data.model.evaluation.EvaluationQuestion
import cn.limpu.hita.data.model.evaluation.EvaluationQuestionKind
import cn.limpu.hita.data.model.evaluation.EvaluationTagMode
import cn.limpu.hita.data.model.evaluation.EvaluationTask
import cn.limpu.hita.data.model.evaluation.EvaluationTaskConfig
import cn.limpu.hita.data.model.evaluation.EvaluationCourseStatus
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.source.web.evaluation.ShenzhenTeachingEvaluationClient
import cn.limpu.hita.data.source.web.evaluation.ShenzhenTeachingEvaluationParser
import cn.limpu.hita.data.source.web.evaluation.TeachingEvaluationRules
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaTheme
import cn.limpu.hita.ui.design.hitaGlassCardBorder
import cn.limpu.hita.ui.design.hitaGlassCardColors
import cn.limpu.hita.ui.design.hitaGlassCardModifier
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@AndroidEntryPoint
class TeachingEvaluationActivity : AppCompatActivity() {

    @Inject lateinit var easRepository: EASRepository
    private val viewModel: TeachingEvaluationViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val token = easRepository.getEasToken()
        if (!TeachingEvaluationViewModel.campusAllowed(token.campus, token.isLogin())) {
            Toast.makeText(this, R.string.campus_extension_wrong_campus, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        easRepository.observeEasToken().observe(this) { current ->
            if (isFinishing || current == null) return@observe
            if (!TeachingEvaluationViewModel.campusAllowed(current.campus, current.isLogin())) {
                Toast.makeText(this, R.string.campus_extension_wrong_campus, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
        setContent {
            HitaComposeTheme {
                TeachingEvaluationRoot(viewModel)
            }
        }
    }
}

private sealed interface EvalListRow {
    val key: String

    data class Header(val id: String) : EvalListRow {
        override val key: String get() = "header-$id"
    }

    data class BannerRow(val id: String, val text: String) : EvalListRow {
        override val key: String get() = "banner-$id"
    }

    data class QuestionRow(
        val question: EvaluationQuestion,
        val visibleIndex: Int,
    ) : EvalListRow {
        override val key: String get() = "q-${question.id}"
    }
}

@Composable
private fun TeachingEvaluationRoot(viewModel: TeachingEvaluationViewModel) {
    val context = LocalContext.current
    val state by viewModel.state.observeAsState(TeachingEvaluationHomeState())

    LaunchedEffect(Unit) { viewModel.start() }
    LaunchedEffect(state.toastMessage) {
        val msg = state.toastMessage ?: return@LaunchedEffect
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        viewModel.clearToast()
    }

    val opened = state.openedCourse
    when {
        opened != null -> {
            BackHandler { viewModel.closeOpenedCourse() }
            val taskConfig = state.taskCourses[opened.task.id]?.config ?: EvaluationTaskConfig.DEFAULT
            EvaluationQuestionnaireScreen(
                opened = opened,
                state = state,
                taskConfig = taskConfig,
                onSelectDetail = { viewModel.selectActiveDetail(it) },
                onDraftChange = { detailId, draft -> viewModel.updateDraft(detailId, draft) },
                onSaveDraft = { viewModel.saveCurrentDraft(it) },
                onSubmit = { viewModel.submitCurrentDraft(it) },
                onIgnore = { viewModel.ignoreTeacher(it) },
                onBack = { viewModel.closeOpenedCourse() },
                onRelogin = { /* 会话过期已由根层切到登录页 */ },
            )
        }
        !state.hasSession -> {
            EvaluationLoginScreen(
                sessionExpired = state.sessionExpired,
                externalError = state.errorMessage,
                onTokenCaptured = { token, done -> viewModel.onSsoTokenCaptured(token, done) },
            )
        }
        else -> {
            // 首页不再注册空 BackHandler：此前这里拦截所有系统返回（含侧滑手势与返回键）却不执行任何动作，导致退出失效。
            // 不拦截系统返回，默认交由 Activity.finish() 正常退出。
            EvaluationHomeScreen(
                state = state,
                viewModel = viewModel,
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled", "Deprecated") 
@Composable
private fun EvaluationLoginScreen(
    sessionExpired: Boolean,
    externalError: String?,
    onTokenCaptured: (String, (Boolean) -> Unit) -> Unit,
) {
    val tokens = HitaTheme.tokens
    var webLoginActive by rememberSaveable { mutableStateOf(true) }
    var consuming by remember { mutableStateOf(false) }
    var loginError by remember { mutableStateOf<String?>(externalError) }
    val context = LocalContext.current

    val webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.saveFormData = false
        }
    }

    fun checkUrl(url: String?): Boolean {
        if (url == null || consuming) return false
        val token = ShenzhenTeachingEvaluationParser.extractSSOToken(url)
        if (!token.isNullOrEmpty()) {
            consuming = true
            onTokenCaptured(token) { success ->
                (context as? android.app.Activity)?.runOnUiThread {
                    consuming = false
                    if (success) webLoginActive = false
                }
            }
            return true
        }
        return false
    }

    LaunchedEffect(webLoginActive) {
        if (webLoginActive) {
            loginError = null
            if (webView.url.isNullOrBlank()) webView.loadUrl(ShenzhenTeachingEvaluationClient.CAS_LOGIN_URL)
        }
    }

    DisposableEffect(webView) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, false)
        onDispose {
            webView.stopLoading()
            webView.webChromeClient = null
            webView.webViewClient = WebViewClient()
            (webView.parent as? android.view.ViewGroup)?.removeView(webView)
            webView.destroy()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(R.string.teaching_evaluation_title))
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (webLoginActive) webLoginActive = false else (context as? android.app.Activity)?.finish()
                    }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                            contentDescription = stringResource(R.string.today_back),
                            modifier = Modifier.rotate(180f),
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { openEvaluationWebsiteExternally(context) },
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_link_24),
                            contentDescription = stringResource(R.string.teaching_evaluation_web_version),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (webLoginActive) {
                Text(
                    stringResource(R.string.teaching_evaluation_web_loading_hint),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = tokens.spacing.lg, vertical = tokens.spacing.sm),
                )
                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    AndroidView(
                        factory = { ctx ->
                            webView.webChromeClient = WebChromeClient()
                            webView.webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    val url = request.url?.toString() ?: return true
                                    if (checkUrl(url)) return true
                                    val uri = request.url
                                    val host = uri.host.orEmpty().lowercase()
                                    return !(uri.scheme.equals("https", true) && host in setOf("ids.hit.edu.cn", "hitsz.mycospxk.com"))
                                }

                                @Deprecated("Deprecated in Java")
                                override fun shouldOverrideUrlLoading(view: WebView, url: String?): Boolean {
                                    if (checkUrl(url)) return true
                                    val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return true
                                    val host = uri.host.orEmpty().lowercase()
                                    return !(uri.scheme.equals("https", true) && host in setOf("ids.hit.edu.cn", "hitsz.mycospxk.com"))
                                }

                                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                    checkUrl(url)
                                }

                                override fun onPageFinished(view: WebView, url: String?) {
                                    checkUrl(url)
                                }

                                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                                    checkUrl(url)
                                }

                                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                                    handler?.cancel()
                                }
                            }
                            webView.settings.javaScriptEnabled = true
                            webView.settings.domStorageEnabled = true
                            webView.settings.allowFileAccess = false
                            webView.settings.allowContentAccess = false
                            FrameLayout(ctx).apply { addView(webView, android.view.ViewGroup.LayoutParams(-1, -1)) }
                        },
                        modifier = Modifier.fillMaxSize().testTag("evaluation_sso_webview"),
                    )
                }
                OutlinedButton(
                    onClick = { webLoginActive = false },
                    modifier = Modifier.fillMaxWidth().padding(tokens.spacing.lg),
                ) {
                    Text(stringResource(R.string.teaching_evaluation_cancel_login))
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxSize().padding(tokens.spacing.xl),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        stringResource(R.string.teaching_evaluation_login_required_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (sessionExpired) stringResource(R.string.teaching_evaluation_login_expired_desc) else stringResource(R.string.teaching_evaluation_login_required_desc),
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = tokens.spacing.md),
                    )
                    val err = loginError ?: externalError
                    if (!err.isNullOrBlank()) {
                        Text(err, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(top = tokens.spacing.sm))
                    }
                    Button(
                        onClick = { webLoginActive = true },
                        modifier = Modifier.fillMaxWidth().padding(top = tokens.spacing.xl).testTag("evaluation_login_button"),
                    ) {
                        Text(stringResource(R.string.teaching_evaluation_login_button))
                    }
                }
            }
        }
    }
}

@Composable
private fun EvaluationHomeScreen(
    state: TeachingEvaluationHomeState,
    viewModel: TeachingEvaluationViewModel,
) {
    val tokens = HitaTheme.tokens
    val context = LocalContext.current
    var filterCompleted by rememberSaveable { mutableStateOf(false) }
    var searchText by rememberSaveable { mutableStateOf("") }
    val selectedTaskHeader = state.tasks.firstOrNull { it.id == state.selectedTaskId }
    val selectedTaskCoursesForTab = selectedTaskHeader?.let { state.taskCourses[it.id]?.courses }
    // 课程加载后自动落到有内容的一侧（如期末已全部评完则直接展示已完成课程，避免停在「待评价」误以为课程丢失）；
    // key 不含 filterCompleted，用户手动切换 tab 不会被覆盖。
    LaunchedEffect(selectedTaskHeader?.id, selectedTaskCoursesForTab) {
        val list = selectedTaskCoursesForTab ?: return@LaunchedEffect
        val isExpired = selectedTaskHeader?.let { viewModel.isTaskExpired(it) } ?: false
        val pendingCount = list.count { c ->
            val st = viewModel.courseStatus(c, emptyList(), state.draftsByDetailId, state.ignoredDetailIds, isExpired)
            st == EvaluationCourseStatus.PENDING || st == EvaluationCourseStatus.DRAFT
        }
        filterCompleted = pendingCount == 0 && list.isNotEmpty()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.teaching_evaluation_title)) },
                navigationIcon = {
                    IconButton(onClick = { (context as? android.app.Activity)?.finish() }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                            contentDescription = stringResource(R.string.today_back),
                            modifier = Modifier.rotate(180f),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.reloadAll() }, enabled = !state.loadingTasks) {
                        if (state.loadingTasks) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                painter = painterResource(R.drawable.ic_baseline_settings_backup_restore_24),
                                contentDescription = stringResource(R.string.teaching_evaluation_refresh_tasks),
                            )
                        }
                    }
                    IconButton(
                        onClick = { openEvaluationWebsiteExternally(context) },
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_link_24),
                            contentDescription = stringResource(R.string.teaching_evaluation_web_version),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).testTag("evaluation_home_list"),
            contentPadding = PaddingValues(tokens.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(tokens.spacing.md),
        ) {
            if (state.errorMessage != null) {
                item {
                    EvaluationErrorBanner(state.errorMessage, onRetry = { viewModel.reloadAll() })
                }
            }

            val selectedTask = selectedTaskHeader
            if (state.loadingTasks && state.tasks.isEmpty()) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = tokens.spacing.lg)) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.teaching_evaluation_loading_tasks), modifier = Modifier.padding(start = tokens.spacing.sm), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else if (selectedTask == null) {
                item {
                    EvaluationEmptyCard(
                        title = stringResource(R.string.teaching_evaluation_empty_tasks),
                        desc = stringResource(R.string.teaching_evaluation_empty_tasks_desc),
                    )
                }
            } else {
                if (state.tasks.size > 1) {
                    item {
                        // 不横向滚动：自动换行平铺全部评价类型胶囊，完整显示且避免横向滚动手势劫持系统侧滑返回。
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
                            verticalArrangement = Arrangement.spacedBy(tokens.spacing.xs),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            for (task in state.tasks) {
                                FilterChip(
                                    selected = task.id == selectedTask.id,
                                    onClick = { viewModel.selectTask(task.id) },
                                    label = {
                                        val typeLabel = task.evaTypeName.ifBlank { "评价任务" }
                                        Text("$typeLabel ${task.answeredCount}/${task.totalAnswerCount}", maxLines = 1)
                                    },
                                    modifier = Modifier.testTag("evaluation_task_chip_${task.id}"),
                                )
                            }
                        }
                    }
                }

                item {
                    TaskSummaryCard(task = selectedTask, summary = viewModel.taskSummary(selectedTask))
                }

                item {
                    val isTaskExpiredForCount = viewModel.isTaskExpired(selectedTask)
                    val coursesForCount = state.taskCourses[selectedTask.id]?.courses.orEmpty()
                    val pendingCount = coursesForCount.count { c ->
                        val st = viewModel.courseStatus(c, emptyList(), state.draftsByDetailId, state.ignoredDetailIds, isTaskExpiredForCount)
                        st == EvaluationCourseStatus.PENDING || st == EvaluationCourseStatus.DRAFT
                    }
                    val finishedCount = (coursesForCount.size - pendingCount).coerceAtLeast(0)
                    Column {
                        Row(horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm)) {
                            FilterChip(
                                selected = !filterCompleted,
                                onClick = { filterCompleted = false },
                                label = { Text("${stringResource(R.string.teaching_evaluation_filter_pending)} ($pendingCount)", maxLines = 1) },
                                modifier = Modifier.weight(1f).testTag("evaluation_filter_pending"),
                            )
                            FilterChip(
                                selected = filterCompleted,
                                onClick = { filterCompleted = true },
                                label = { Text("${stringResource(R.string.teaching_evaluation_filter_completed)} ($finishedCount)", maxLines = 1) },
                                modifier = Modifier.weight(1f).testTag("evaluation_filter_completed"),
                            )
                        }
                        OutlinedTextField(
                            value = searchText,
                            onValueChange = { searchText = it },
                            placeholder = { Text(stringResource(R.string.teaching_evaluation_search_hint), fontSize = 13.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().padding(top = tokens.spacing.sm).testTag("evaluation_search_input"),
                        )
                    }
                }

                val coursesBundle = state.taskCourses[selectedTask.id]
                val rawCourses = coursesBundle?.courses
                if (rawCourses == null && selectedTask.id in state.loadingCourseTaskIds) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(tokens.spacing.lg)) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("正在读取课程列表…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = tokens.spacing.sm))
                        }
                    }
                } else {
                    val isTaskExpired = viewModel.isTaskExpired(selectedTask)
                    val drafts = state.draftsByDetailId
                    val ignored = state.ignoredDetailIds
                    val filtered = rawCourses.orEmpty().filter { course ->
                        val st = viewModel.courseStatus(course, emptyList(), drafts, ignored, isTaskExpired)
                        val statusMatch = if (!filterCompleted) {
                            st == EvaluationCourseStatus.PENDING || st == EvaluationCourseStatus.DRAFT
                        } else {
                            st == EvaluationCourseStatus.SUBMITTED || st == EvaluationCourseStatus.IGNORED || st == EvaluationCourseStatus.EXPIRED
                        }
                        if (!statusMatch) return@filter false
                        val q = searchText.trim()
                        if (q.isEmpty()) true else {
                            listOf(course.courseName, course.courseCode, course.teacherNames, course.questionnaireName)
                                .any { it.contains(q, ignoreCase = true) }
                        }
                    }

                    if (filtered.isEmpty()) {
                        item {
                            Text(
                                stringResource(R.string.teaching_evaluation_filter_empty_hint),
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(tokens.spacing.lg),
                            )
                        }
                    } else {
                        items(filtered, key = { it.id }) { course ->
                            val status = viewModel.courseStatus(course, emptyList(), drafts, ignored, isTaskExpired)
                            CourseEvaluationRow(
                                courseName = course.courseName,
                                subtitle = listOf(course.courseCode, course.classNo).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                                teacherText = course.teacherNames.ifBlank { course.questionnaireName },
                                category = TeachingEvaluationRules.categoryLabel(course.questionnaireName),
                                endTime = course.endTime.trim().let { if (it.length == 19 && it[16] == ':') it.take(16) else it },
                                statusText = status.badgeText,
                                isStatusAccent = status == EvaluationCourseStatus.PENDING || status == EvaluationCourseStatus.DRAFT,
                                loading = state.openingCourseId == course.id,
                                onClick = { viewModel.openCourse(course) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskSummaryCard(task: EvaluationTask, summary: Triple<Int, Int, Int>) {
    val tokens = HitaTheme.tokens
    val (completed, total, draftCount) = summary
    // 服务端权威任务进度（如 7/7 个评价项）与课程明细门数（如 6 门课）分开表达，避免互相覆盖出现「7/7 满格却写 0/1」。
    val serverTotal = task.totalAnswerCount.takeIf { it > 0 } ?: total
    val serverDone = task.answeredCount.takeIf { serverTotal > 0 } ?: completed
    val serverProgress = if (serverTotal > 0) serverDone.toFloat() / serverTotal else 0f
    EvaluationCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(task.name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            StatusPill(TeachingEvaluationViewModel.taskStatusBadge(task), active = task.taskStatus in setOf(1, 2) && task.statusNew == 1)
        }
        Text(
            listOf(task.semester, task.evaTypeName, if (task.isAnonymous) stringResource(R.string.teaching_evaluation_anonymous) else "").filter { it.isNotBlank() }.joinToString(" · "),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = tokens.spacing.xs),
        )
        Spacer(modifier = Modifier.height(tokens.spacing.md))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.teaching_evaluation_progress_label, serverDone, serverTotal),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            if (total > 0) {
                Text(" · 共 $total 门课程", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (draftCount > 0) {
                Text(" · 草稿 $draftCount", fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary)
            }
        }
        LinearProgressIndicator(
            progress = { serverProgress.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().padding(top = tokens.spacing.xs).height(6.dp),
        )
        if (task.endTime.isNotBlank()) {
            Text(
                stringResource(R.string.teaching_evaluation_deadline_label, task.endTime.trim().let { if (it.length == 19 && it[16] == ':') it.take(16) else it }),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = tokens.spacing.sm),
            )
        }
    }
}

@Composable
private fun CourseEvaluationRow(
    courseName: String,
    subtitle: String,
    teacherText: String,
    category: String,
    endTime: String,
    statusText: String,
    isStatusAccent: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
) {
    val tokens = HitaTheme.tokens
    EvaluationCard(modifier = Modifier.clickable(onClick = onClick).testTag("evaluation_course_row")) {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Text(courseName, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                if (subtitle.isNotBlank()) {
                    Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                }
                Text("教师：$teacherText", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = tokens.spacing.xs))
            }
            StatusPill(statusText, active = isStatusAccent)
        }
        Row(modifier = Modifier.fillMaxWidth().padding(top = tokens.spacing.sm), verticalAlignment = Alignment.CenterVertically) {
            Text(category, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.weight(1f))
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else if (endTime.isNotBlank()) {
                Text(endTime, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun StatusPill(text: String, active: Boolean) {
    Surface(
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(50),
    ) {
        Text(
            text,
            fontSize = 11.sp,
            color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun EvaluationCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val tokens = HitaTheme.tokens
    val shape = RoundedCornerShape(tokens.radius.lg)
    Card(
        modifier = modifier.fillMaxWidth().hitaGlassCardModifier(shape),
        shape = shape,
        colors = hitaGlassCardColors(),
        border = hitaGlassCardBorder(),
        elevation = CardDefaults.cardElevation(0.dp),
    ) {
        Column(modifier = Modifier.padding(tokens.spacing.lg)) { content() }
    }
}

@Composable
private fun EvaluationErrorBanner(message: String, onRetry: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, color = MaterialTheme.colorScheme.onErrorContainer, fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = onRetry) { Text(stringResource(R.string.homework_retry)) }
        }
    }
}

@Composable
private fun EvaluationEmptyCard(title: String, desc: String) {
    EvaluationCard {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(desc, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun EvaluationQuestionnaireScreen(
    opened: OpenedEvaluationCourse,
    state: TeachingEvaluationHomeState,
    taskConfig: EvaluationTaskConfig,
    onSelectDetail: (Int) -> Unit,
    onDraftChange: (Int, EvaluationAnswerDraft) -> Unit,
    onSaveDraft: (Int) -> Unit,
    onSubmit: (Int) -> Unit,
    onIgnore: (Int) -> Unit,
    onBack: () -> Unit,
    onRelogin: () -> Unit,
) {
    val tokens = HitaTheme.tokens
    val q = opened.bundle.questionnaire
    val detailId = state.activeDetailId
        ?: opened.bundle.teachers.firstOrNull()?.detailId
        ?: opened.course.preloadedDetailId
        ?: 0

    val draft = state.draftsByDetailId[detailId] ?: EvaluationAnswerDraft()
    val isExpired = taskStatusExpired(opened.task.taskStatus)
    var editSubmitted by remember(activeKey(detailId)) { mutableStateOf(false) }
    val isReadOnly = (draft.isSubmitted || isExpired) && !editSubmitted

    var validationMessage by remember(detailId) { mutableStateOf<String?>(null) }
    var highlightQuestionId by remember(detailId) { mutableStateOf<Int?>(null) }
    var pendingReason by remember(detailId) { mutableStateOf<TeachingEvaluationRules.ValidationResult.NeedsReason?>(null) }
    var showConfirm by remember(detailId) { mutableStateOf(false) }
    var showIgnoreConfirm by remember(detailId) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val visible = TeachingEvaluationRules.visibleQuestions(q, draft)
    val progress = TeachingEvaluationRules.requiredProgress(q, draft)
    val score = TeachingEvaluationRules.totalScore(q, draft)

    val rows = ArrayList<EvalListRow>()
    rows.add(EvalListRow.Header("teacher-and-intro"))
    if (validationMessage != null) rows.add(EvalListRow.BannerRow("validation", validationMessage!!))
    visible.forEachIndexed { idx, question -> rows.add(EvalListRow.QuestionRow(question, idx)) }

    LaunchedEffect(highlightQuestionId) {
        val target = highlightQuestionId ?: return@LaunchedEffect
        val idx = rows.indexOfFirst { it is EvalListRow.QuestionRow && it.question.id == target }
        if (idx >= 0) scope.launch { listState.animateScrollToItem(idx) }
    }

    val showsIgnore = (state.taskCourses[opened.task.id]?.showsIgnoreOnFinal ?: true) && !draft.isSubmitted && !isExpired

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(opened.course.courseName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                            contentDescription = stringResource(R.string.today_back),
                            modifier = Modifier.rotate(180f),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = {
            Surface(tonalElevation = 4.dp, color = MaterialTheme.colorScheme.surface) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = tokens.spacing.lg, vertical = tokens.spacing.sm)) {
                    if (state.errorMessage != null) {
                        Text(state.errorMessage, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            if (q.isScore) {
                                Text(
                                    if (draft.isSubmitted && isReadOnly) stringResource(R.string.teaching_evaluation_submitted_score, score)
                                    else stringResource(R.string.teaching_evaluation_total_score, score),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Text(stringResource(R.string.teaching_evaluation_required_progress, progress.first, progress.second), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (isReadOnly) {
                            if (draft.isSubmitted && opened.task.isCanModify && !isExpired) {
                                OutlinedButton(onClick = { editSubmitted = true }, modifier = Modifier.padding(end = tokens.spacing.xs)) {
                                    Text(stringResource(R.string.teaching_evaluation_modify_submitted), fontSize = 12.sp)
                                }
                            }
                            Button(onClick = onBack) { Text(stringResource(R.string.teaching_evaluation_back_to_list)) }
                        } else {
                            OutlinedButton(
                                onClick = { onSaveDraft(detailId) },
                                enabled = !state.isSavingDraft && !state.isSubmitting,
                                modifier = Modifier.padding(end = tokens.spacing.xs).testTag("evaluation_save_draft_button"),
                            ) {
                                Text(if (state.isSavingDraft) stringResource(R.string.teaching_evaluation_saving) else stringResource(R.string.teaching_evaluation_save_draft), fontSize = 13.sp)
                            }
                            Button(
                                onClick = {
                                    when (val result = TeachingEvaluationRules.validateForSubmit(q, draft)) {
                                        is TeachingEvaluationRules.ValidationResult.Invalid -> {
                                            validationMessage = result.message
                                            highlightQuestionId = result.firstQuestionId
                                        }
                                        is TeachingEvaluationRules.ValidationResult.NeedsReason -> {
                                            pendingReason = result
                                        }
                                        is TeachingEvaluationRules.ValidationResult.Ready -> {
                                            validationMessage = null
                                            showConfirm = true
                                        }
                                    }
                                },
                                enabled = !state.isSubmitting && !state.isSavingDraft,
                                modifier = Modifier.testTag("evaluation_submit_button"),
                            ) {
                                Text(if (state.isSubmitting) stringResource(R.string.teaching_evaluation_saving) else stringResource(R.string.teaching_evaluation_submit))
                            }
                        }
                    }
                    if (showsIgnore && !isReadOnly) {
                        TextButton(onClick = { showIgnoreConfirm = true }, modifier = Modifier.align(Alignment.End)) {
                            Text(stringResource(R.string.teaching_evaluation_ignore_teacher), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(padding).testTag("evaluation_questionnaire_list"),
            contentPadding = PaddingValues(tokens.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(tokens.spacing.md),
        ) {
            items(rows, key = { it.key }) { row ->
                when (row) {
                    is EvalListRow.Header -> {
                        Column(verticalArrangement = Arrangement.spacedBy(tokens.spacing.md)) {
                            if (opened.bundle.teachers.size > 1) {
                                Column {
                                    Text(stringResource(R.string.teaching_evaluation_select_teacher), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
                                        modifier = Modifier.padding(top = tokens.spacing.xs),
                                    ) {
                                        for (teacher in opened.bundle.teachers) {
                                            val tDraft = state.draftsByDetailId[teacher.detailId]
                                            val tStatus = if (teacher.answerStatus == 2 || tDraft?.isSubmitted == true) "已评价" else if (tDraft?.hasAnyInput == true) "草稿" else "待评"
                                            FilterChip(
                                                selected = teacher.detailId == detailId,
                                                onClick = { onSelectDetail(teacher.detailId) },
                                                label = { Text("${teacher.teacherName} · $tStatus", fontSize = 12.sp) },
                                            )
                                        }
                                    }
                                }
                            }
                            val teacherNames = opened.bundle.teachers.joinToString("、") { it.teacherName }.ifEmpty { opened.course.teacherNames }
                            if (teacherNames.isNotBlank()) {
                                Text("任课教师：$teacherNames", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (q.topDesc.isNotBlank()) {
                                EvaluationCard { Text(q.topDesc, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    }
                    is EvalListRow.BannerRow -> {
                        Card(
                            modifier = Modifier.fillMaxWidth().testTag("evaluation_validation_banner"),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        ) {
                            Text(row.text, color = MaterialTheme.colorScheme.onErrorContainer, fontSize = 13.sp, modifier = Modifier.padding(tokens.spacing.md))
                        }
                    }
                    is EvalListRow.QuestionRow -> {
                        QuestionCard(
                            question = row.question,
                            indexLabel = row.visibleIndex + 1,
                            draft = draft,
                            detailId = detailId,
                            bundleTags = opened.bundle.tagGroups,
                            isReadOnly = isReadOnly,
                            highlighted = row.question.id == highlightQuestionId,
                            onDraftChange = { newDraft ->
                                if (highlightQuestionId == row.question.id) highlightQuestionId = null
                                validationMessage = null
                                onDraftChange(detailId, newDraft)
                            },
                        )
                    }
                }
            }
        }
    }

    pendingReason?.let { need ->
        var reasonText by remember(need, detailId) { mutableStateOf(draft.lowScoreReason) }
        val minChars = need.minRequiredChars
        AlertDialog(
            onDismissRequest = { pendingReason = null },
            title = { Text(stringResource(R.string.teaching_evaluation_reason_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.teaching_evaluation_reason_hint, need.totalScore, need.thresholdSummary, minChars), fontSize = 13.sp)
                    OutlinedTextField(
                        value = reasonText,
                        onValueChange = { reasonText = it },
                        minLines = 4,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("evaluation_reason_input"),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDraftChange(detailId, draft.copy(lowScoreReason = reasonText.trim()))
                        pendingReason = null
                        showConfirm = true
                    },
                    enabled = reasonText.trim().length >= minChars,
                ) {
                    Text(stringResource(R.string.teaching_evaluation_next_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingReason = null }) { Text(stringResource(R.string.button_cancel)) }
            },
        )
    }

    if (showConfirm) {
        val customCountdown = taskConfig.hasSubmitConfirmText && taskConfig.submitConfirmDuration > 0
        var secondsLeft by remember(showConfirm, detailId) { mutableIntStateOf(if (customCountdown) taskConfig.submitConfirmDuration else 3) }
        LaunchedEffect(showConfirm) {
            while (secondsLeft > 0) {
                delay(1000)
                secondsLeft--
            }
        }
        AlertDialog(
            onDismissRequest = { showConfirm = false },
            title = { Text(stringResource(R.string.teaching_evaluation_confirm_submit_title)) },
            text = { Text(taskConfig.submitConfirmText) },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirm = false
                        onSubmit(detailId)
                    },
                    enabled = secondsLeft <= 0 && !state.isSubmitting,
                    modifier = Modifier.testTag("evaluation_confirm_submit_button"),
                ) {
                    Text(
                        if (secondsLeft > 0) stringResource(R.string.teaching_evaluation_confirm_submit_now, secondsLeft)
                        else stringResource(R.string.teaching_evaluation_confirm_now_button),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirm = false }) { Text(stringResource(R.string.button_cancel)) }
            },
        )
    }

    if (showIgnoreConfirm) {
        AlertDialog(
            onDismissRequest = { showIgnoreConfirm = false },
            title = { Text(stringResource(R.string.teaching_evaluation_ignore_confirm_title)) },
            text = { Text(stringResource(R.string.teaching_evaluation_ignore_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showIgnoreConfirm = false
                    onIgnore(detailId)
                }) { Text(stringResource(R.string.teaching_evaluation_ignore), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showIgnoreConfirm = false }) { Text(stringResource(R.string.button_cancel)) }
            },
        )
    }
}

private fun activeKey(detailId: Int): String = "detail-$detailId"
private fun taskStatusExpired(taskStatus: Int): Boolean = taskStatus !in setOf(0, 1)

@Composable
private fun QuestionCard(
    question: EvaluationQuestion,
    indexLabel: Int,
    draft: EvaluationAnswerDraft,
    detailId: Int,
    bundleTags: List<cn.limpu.hita.data.model.evaluation.EvaluationTagGroup>,
    isReadOnly: Boolean,
    highlighted: Boolean,
    onDraftChange: (EvaluationAnswerDraft) -> Unit,
) {
    val tokens = HitaTheme.tokens
    val shape = RoundedCornerShape(tokens.radius.lg)
    Card(
        modifier = Modifier.fillMaxWidth().testTag("evaluation_question_${question.id}"),
        shape = shape,
        colors = hitaGlassCardColors(),
        border = if (highlighted) BorderStroke(2.dp, MaterialTheme.colorScheme.error) else hitaGlassCardBorder(),
        elevation = CardDefaults.cardElevation(0.dp),
    ) {
        Column(modifier = Modifier.padding(tokens.spacing.lg)) {
            Row(verticalAlignment = Alignment.Top) {
                Text("$indexLabel. ", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(
                    text = question.title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (question.isRequired && !isReadOnly) {
                    Text("*", color = MaterialTheme.colorScheme.error, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
            val tagRow = listOfNotNull(question.pointTypeName?.takeIf { it.isNotBlank() }, if (question.isScored) "计分题" else null)
            if (tagRow.isNotEmpty()) {
                Text(tagRow.joinToString(" · "), fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = tokens.spacing.xs))
            }

            when (val kind = question.kind) {
                is EvaluationQuestionKind.SingleChoice -> {
                    Column(modifier = Modifier.padding(top = tokens.spacing.sm)) {
                        for (opt in kind.options) {
                            val selected = draft.selectedOptions[question.id] == opt.id
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .selectable(selected = selected, enabled = !isReadOnly, onClick = {
                                        onDraftChange(draft.copy(selectedOptions = draft.selectedOptions + (question.id to opt.id)))
                                    }),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = selected, onClick = null, enabled = !isReadOnly)
                                Text(opt.title, fontSize = 14.sp, modifier = Modifier.padding(start = tokens.spacing.xs))
                            }
                        }
                    }
                }
                is EvaluationQuestionKind.MultiChoice -> {
                    if (kind.maxSelections > 0) {
                        Text("最多可选 ${kind.maxSelections} 项", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = tokens.spacing.xs))
                    }
                    val current = draft.multiSelectedOptions[question.id].orEmpty()
                    var localHint by remember(question.id, detailId) { mutableStateOf<String?>(null) }
                    Column(modifier = Modifier.padding(top = tokens.spacing.xs)) {
                        for (opt in kind.options) {
                            val checked = opt.id in current
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable(enabled = !isReadOnly) {
                                        val (next, error) = TeachingEvaluationRules.toggleMultiOption(kind, opt.id, current)
                                        if (error != null) localHint = error else {
                                            localHint = null
                                            onDraftChange(draft.copy(multiSelectedOptions = draft.multiSelectedOptions + (question.id to next)))
                                        }
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null, enabled = !isReadOnly)
                                Text(opt.title, fontSize = 14.sp, modifier = Modifier.padding(start = tokens.spacing.xs))
                            }
                        }
                        localHint?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                    }
                }
                is EvaluationQuestionKind.FillBlank -> {
                    val blanks = draft.fillBlankTexts[question.id].orEmpty()
                    Column(modifier = Modifier.padding(top = tokens.spacing.sm), verticalArrangement = Arrangement.spacedBy(tokens.spacing.sm)) {
                        for (opt in kind.options) {
                            Column {
                                Text(opt.title, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                OutlinedTextField(
                                    value = blanks[opt.id].orEmpty(),
                                    onValueChange = { text ->
                                        val nextForQ = blanks.toMutableMap().apply { put(opt.id, text) }
                                        onDraftChange(draft.copy(fillBlankTexts = draft.fillBlankTexts + (question.id to nextForQ)))
                                    },
                                    enabled = !isReadOnly,
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
                is EvaluationQuestionKind.ScoreInput -> {
                    val selectedScore = draft.scores[question.id]
                    Column(modifier = Modifier.padding(top = tokens.spacing.sm)) {
                        Text(
                            if (selectedScore != null) "$selectedScore 分" else stringResource(R.string.teaching_evaluation_score_unselected, kind.minValue, kind.maxValue),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (selectedScore != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (kind.maxValue - kind.minValue <= 30) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(tokens.spacing.xs),
                                modifier = Modifier.fillMaxWidth().padding(top = tokens.spacing.sm),
                            ) {
                                for (value in kind.minValue..kind.maxValue) {
                                    FilterChip(
                                        selected = selectedScore == value,
                                        onClick = { onDraftChange(draft.copy(scores = draft.scores + (question.id to value))) },
                                        enabled = !isReadOnly,
                                        label = { Text(value.toString(), fontSize = 12.sp) },
                                        modifier = Modifier.testTag("evaluation_score_${question.id}_$value"),
                                    )
                                }
                            }
                        } else {
                            androidx.compose.material3.Slider(
                                value = (selectedScore ?: kind.minValue).toFloat(),
                                onValueChange = { onDraftChange(draft.copy(scores = draft.scores + (question.id to it.toInt()))) },
                                valueRange = kind.minValue.toFloat()..kind.maxValue.toFloat(),
                                enabled = !isReadOnly,
                            )
                        }
                    }
                }
                is EvaluationQuestionKind.TextInput -> {
                    Column(modifier = Modifier.padding(top = tokens.spacing.sm)) {
                        OutlinedTextField(
                            value = draft.texts[question.id].orEmpty(),
                            onValueChange = { onDraftChange(draft.copy(texts = draft.texts + (question.id to it))) },
                            placeholder = { Text(kind.placeholder, fontSize = 13.sp) },
                            minLines = 3,
                            enabled = !isReadOnly,
                            modifier = Modifier.fillMaxWidth().testTag("evaluation_text_input_${question.id}"),
                        )
                        if (kind.minTextLength > 0) {
                            Text(stringResource(R.string.teaching_evaluation_min_text_hint, kind.minTextLength), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                        }
                        if (kind.tagMode != EvaluationTagMode.NONE && bundleTags.isNotEmpty() && !isReadOnly) {
                            TagQuickPicker(question.id, kind.tagMode, draft, bundleTags, onDraftChange)
                        }
                    }
                }
                EvaluationQuestionKind.StaticInfo -> Unit
            }
        }
    }
}

@Composable
private fun TagQuickPicker(
    questionId: Int,
    mode: EvaluationTagMode,
    draft: EvaluationAnswerDraft,
    groups: List<cn.limpu.hita.data.model.evaluation.EvaluationTagGroup>,
    onDraftChange: (EvaluationAnswerDraft) -> Unit,
) {
    var groupIndex by remember(questionId, mode) { mutableIntStateOf(0) }
    var tagError by remember(questionId, mode) { mutableStateOf<String?>(null) }
    val safeIndex = groupIndex.coerceIn(0, (groups.size - 1).coerceAtLeast(0))
    val currentGroup = groups.getOrNull(safeIndex) ?: return
    val tags = if (mode == EvaluationTagMode.POSITIVE) currentGroup.positiveTags else currentGroup.negativeTags

    Column(modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Text(
            if (mode == EvaluationTagMode.POSITIVE) stringResource(R.string.teaching_evaluation_positive_tags) else stringResource(R.string.teaching_evaluation_negative_tags),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        ) {
            groups.forEachIndexed { idx, group ->
                FilterChip(
                    selected = idx == safeIndex,
                    onClick = { groupIndex = idx },
                    label = { Text(group.name, fontSize = 11.sp, maxLines = 1) },
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        ) {
            for (tag in tags) {
                val selected = if (mode == EvaluationTagMode.POSITIVE) tag.name in draft.selectedPositiveTags else tag.name in draft.selectedNegativeTags
                FilterChip(
                    selected = selected,
                    onClick = {
                        val (nextDraft, conflict) = TeachingEvaluationRules.toggleTagInDraft(draft, questionId, tag.name, mode, groups)
                        if (conflict != null) tagError = conflict else {
                            tagError = null
                            onDraftChange(nextDraft)
                        }
                    },
                    label = { Text(tag.name, fontSize = 12.sp) },
                )
            }
        }
        tagError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp)) }
    }
}

/**
 * 网页版交系统外部浏览器通过 CAS SSO 直达地址打开：
 * 内嵌无会话 WebView 直接打开裸 index.html 会停在登录壳且麦可思 SPA 强依赖 localStorage 容易卡死，
 * 外部浏览器具备完整 Cookie/localStorage 且可直接复用 CAS 会话完成网页版登录。
 */
private fun openEvaluationWebsiteExternally(context: android.content.Context) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ShenzhenTeachingEvaluationClient.CAS_LOGIN_URL)))
    }.onFailure {
        Toast.makeText(context, R.string.campus_open_browser_failed, Toast.LENGTH_SHORT).show()
    }
}
