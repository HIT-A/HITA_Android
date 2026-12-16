package cn.limpu.hita.ui.main.navigation

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.viewModels
import androidx.fragment.app.activityViewModels
import androidx.compose.runtime.collectAsState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import cn.limpu.hita.BuildConfig
import cn.limpu.hita.R
import cn.limpu.hita.data.analytics.UsageAnalyticsClient
import cn.limpu.hita.data.analytics.UsageAnalyticsEvent
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.source.preference.CourseReminderStore
import cn.limpu.hita.data.source.preference.OptionalTabFeatures
import cn.limpu.hita.data.source.preference.OptionalTabStore
import cn.limpu.hita.data.work.ExamReminderScheduler
import cn.limpu.hita.data.work.CourseReminderScheduler
import cn.limpu.hita.feature.livecourse.guard.LiveCourseGuardService
import cn.limpu.hita.feature.livecourse.scheduler.LiveCourseScheduler
import cn.limpu.hita.feature.livecourse.settings.LiveCourseSettings
import cn.limpu.hita.ui.atrust.ShenzhenATrustSettingsActivity
import cn.limpu.hita.ui.credit.CreditStatsActivity
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaTheme
import cn.limpu.hita.ui.design.HitaThemeStyle
import cn.limpu.hita.ui.design.hitaGlassCardBorder
import cn.limpu.hita.ui.design.hitaGlassCardColors
import cn.limpu.hita.ui.design.hitaGlassCardModifier
import cn.limpu.hita.ui.design.hitaUsesMainBackdrop
import cn.limpu.hita.ui.design.hitaIsAppleGlassSurface
import cn.limpu.hita.ui.design.hitaStyleCardShape
import cn.limpu.hita.ui.design.hitaSumiBrushUnderline
import cn.limpu.hita.ui.eas.classroom.EmptyClassroomActivity
import cn.limpu.hita.ui.eas.catalog.ShenzhenCourseCatalogActivity
import cn.limpu.hita.ui.eas.exam.ExamActivity
import cn.limpu.hita.ui.eas.grade.ShenzhenGradeAnalysisActivity
import cn.limpu.hita.ui.main.MainTab
import cn.limpu.hita.ui.main.MainViewModel
import cn.limpu.hita.ui.profile.AccountLogoutDialog
import cn.limpu.hita.ui.profile.AccountLogoutTarget
import cn.limpu.hita.ui.notice.AppNoticesActivity
import cn.limpu.hita.ui.links.UsefulLinksActivity
import cn.limpu.hita.ui.eas.login.PopUpLoginEAS
import cn.limpu.hita.ui.eas.score.ScoreInquiryActivity
import cn.limpu.hita.utils.ActivityUtils
import cn.limpu.hita.utils.ActivityUtils.CourseResourceMode
import com.limpu.hitauser.data.model.UserLocal
import com.limpu.hitauser.data.repository.LocalUserRepository
import com.limpu.hitauser.util.ImageUtils
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import cn.limpu.hita.ui.eas.catalog.CourseCatalogMode
import cn.limpu.hita.ui.eas.catalog.courseCatalogMode

@AndroidEntryPoint
class NavigationFragment : androidx.fragment.app.Fragment() {

    @Inject lateinit var localUserRepository: LocalUserRepository
    @Inject lateinit var easRepository: EASRepository

    private val viewModel: NavigationViewModel by viewModels()
    private val mainViewModel: MainViewModel by activityViewModels()
    private var reminderEnabledState by mutableStateOf(false)
    /** 当前提醒规则的一句话摘要，随设置页返回后刷新。 */
    private var reminderRuleSummaryState by mutableStateOf("")
    private var liveCourseEnabledState by mutableStateOf(false)
    private var liveCourseStrongReminderState by mutableStateOf(false)
    private var usageAnalyticsEnabledState by mutableStateOf(true)
    private var userStateVersion by mutableStateOf(0)
    private var optionalTabFeaturesState by mutableStateOf(OptionalTabFeatures())

    private val pickAvatarLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { saveAvatarLocally(it) }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            enableCourseReminder()
        } else {
            reminderEnabledState = false
            Toast.makeText(requireContext(), "需要通知权限才能发送课程提醒", Toast.LENGTH_LONG).show()
        }
    }

    private val liveCourseNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            enableLiveCourse()
        } else {
            liveCourseEnabledState = false
            Toast.makeText(requireContext(), R.string.live_course_notification_permission_required, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        reminderEnabledState = CourseReminderStore(requireContext()).isEnabled()
        usageAnalyticsEnabledState = UsageAnalyticsClient.isEnabled(requireContext())
        optionalTabFeaturesState = OptionalTabStore(requireContext()).features()
        reminderRuleSummaryState = reminderRuleSummary(requireContext())
        LiveCourseSettings(requireContext()).also { settings ->
            liveCourseEnabledState = settings.isEnabled()
            liveCourseStrongReminderState = settings.isStrongReminderEnabled()
        }
        return ComposeView(requireContext()).apply {
            setContent {
                HitaComposeTheme() {
                    val easToken by easRepository.observeEasToken()
                        .observeAsState(easRepository.getEasToken())
                    val mainState by mainViewModel.state.collectAsState()
                    val unreadNotices = mainState.noticeUnreadCount
                    NavigationScreen(
                        viewModel = viewModel,
                        localUser = remember(userStateVersion) { localUserRepository.getLoggedInUser() },
                        easToken = easToken,
                        optionalTabFeatures = optionalTabFeaturesState,
                        reminderEnabled = reminderEnabledState,
                        onToggleReminder = { toggleCourseReminder(!reminderEnabledState) },
                        reminderRuleSummary = reminderRuleSummaryState,
                        onOpenReminderSettings = {
                            ActivityUtils.startActivity(requireContext(), cn.limpu.hita.ui.settings.CourseReminderSettingsActivity::class.java)
                        },
                        liveCourseEnabled = liveCourseEnabledState,
                        onToggleLiveCourse = { toggleLiveCourse(!liveCourseEnabledState) },
                        onOpenLiveCourseSystemSettings = { openLiveCourseSystemSettings() },
                        liveCourseStrongReminderEnabled = liveCourseStrongReminderState,
                        onToggleLiveCourseStrongReminder = {
                            toggleLiveCourseStrongReminder(!liveCourseStrongReminderState)
                        },
                        usageAnalyticsEnabled = usageAnalyticsEnabledState,
                        onToggleUsageAnalytics = { toggleUsageAnalytics() },
                        onOpenMoreFeatures = {
                            ActivityUtils.startActivity(requireContext(), MoreFeaturesActivity::class.java)
                        },
                        unreadNotices = unreadNotices,
                        onOpenNotices = { openNotices() },
                        onOpenCampusExtension = { extension ->
                            val target = when (extension) {
                                CampusExtension.CAMPUS_CARD ->
                                    cn.limpu.hita.ui.campus.CampusCardActivity::class.java
                                CampusExtension.SILENT_POD ->
                                    cn.limpu.hita.ui.campus.SilentPodActivity::class.java
                                CampusExtension.LIBRARY ->
                                    cn.limpu.hita.ui.campus.UniversityTownLibraryActivity::class.java
                                CampusExtension.LAB_CENTER ->
                                    cn.limpu.hita.ui.campus.LabCenterActivity::class.java
                            }
                            ActivityUtils.startActivity(requireContext(), target)
                        },
                        onAvatarClick = { showAvatarPicker() },
                        onUserClick = { openUserCard() },
                        onTimetableManager = { ActivityUtils.startTimetableManager(requireContext()) },
                        onExam = { openExam() },
                        onScores = { ActivityUtils.startActivity(requireContext(), ScoreInquiryActivity::class.java) },
                        onGradeAnalysis = {
                            ActivityUtils.startActivity(requireContext(), ShenzhenGradeAnalysisActivity::class.java)
                        },
                        onEmptyClassroom = { ActivityUtils.startActivity(requireContext(), EmptyClassroomActivity::class.java) },
                        onCreditStats = { ActivityUtils.startActivity(requireContext(), CreditStatsActivity::class.java) },
                        onCourseCatalog = {
                            ActivityUtils.startActivity(requireContext(), ShenzhenCourseCatalogActivity::class.java)
                        },
                        onCourseLookup = {
                            ActivityUtils.startCourseResourceSearchActivity(requireContext(), mode = CourseResourceMode.VIEW)
                        },
                        onCourseSubmit = {
                            ActivityUtils.startCourseResourceSearchActivity(requireContext(), mode = CourseResourceMode.SUBMIT)
                        },
                        onUsefulLinks = {
                            ActivityUtils.startActivity(requireContext(), UsefulLinksActivity::class.java)
                        },
                    )
                }
            }
        }
    }


    @SuppressLint("SetTextI18n")
    override fun onStart() {
        super.onStart()
        reminderEnabledState = CourseReminderStore(requireContext()).isEnabled()
        // 设置页可能改了规则；回到本页时必须重算摘要，否则界面显示的是旧值。
        reminderRuleSummaryState = reminderRuleSummary(requireContext())
        LiveCourseSettings(requireContext()).also { settings ->
            liveCourseEnabledState = settings.isEnabled()
            liveCourseStrongReminderState = settings.isStrongReminderEnabled()
        }
        // Returning from the Android "alarms and reminders" page can grant exact-alarm
        // access after an inexact fallback alarm was already registered. Reconcile here so
        // the next course transition is immediately replaced with an exact alarm.
        if (liveCourseEnabledState) {
            LiveCourseScheduler.autoSchedule(requireContext())
            startLiveCourseGuardIfEnabled()
        }
        usageAnalyticsEnabledState = UsageAnalyticsClient.isEnabled(requireContext())
        optionalTabFeaturesState = OptionalTabStore(requireContext()).features()
        viewModel.startRefresh()
    }

    override fun onResume() {
        super.onResume()
        userStateVersion++
    }

    private fun showAvatarPicker() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("更换头像")
            .setItems(arrayOf("从相册选择", "取消")) { _, which ->
                if (which == 0) pickAvatarLauncher.launch("image/*")
            }
            .show()
    }

    private fun saveAvatarLocally(uri: Uri) {
        localUserRepository.saveLocalAvatar(uri, requireContext().applicationContext) { success ->
            if (success) {
                userStateVersion++
                Toast.makeText(requireContext(), "头像更换成功", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(requireContext(), "图片处理失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openUserCard() {
        val localUser = localUserRepository.getLoggedInUser()
        val easToken = easRepository.getEasToken()
        if (localUser.isValid() || easToken.isLogin()) {
            val title = if (localUser.isValid()) localUser.nickname.orEmpty()
                else easToken.name ?: easToken.username.orEmpty()
            val targets = listOfNotNull(AccountLogoutTarget.hita(localUser), AccountLogoutTarget.academic(easToken))
            val canOpenProfile = localUser.isValid() && localUser.id != null
            val items = buildList {
                if (canOpenProfile) add(getString(R.string.main_view_profile))
                targets.forEach { add(getString(it.actionLabel)) }
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(title)
                .setItems(items.toTypedArray()) { _, index ->
                    if (canOpenProfile && index == 0) {
                        ActivityUtils.startProfileActivity(requireContext(), localUser.id, null)
                    } else {
                        val target = targets[index - if (canOpenProfile) 1 else 0]
                        // 退出在对话框内一次确认：只结束所选会话，本地数据保留。
                        AccountLogoutDialog.show(requireContext(), target) {
                            target.signOut(requireContext(), localUserRepository, easRepository).also { signedOut ->
                                if (signedOut) {
                                    mainViewModel.accountChanged(easRepository.getEasToken())
                                    userStateVersion++
                                }
                            }
                        }
                    }
                }
                .show()
        } else {
            ActivityUtils.showEasVerifyWindow<Activity>(
                requireActivity(),
                easRepository,
                directTo = null,
                onResponseListener = object : PopUpLoginEAS.OnResponseListener {
                    override fun onSuccess(window: PopUpLoginEAS) {
                        userStateVersion++
                        window.dismiss()
                    }
                    // 登录取消/失败也必须关闭弹窗，否则 BottomSheet 会一直盖在“更多”页面上。
                    override fun onFailed(window: PopUpLoginEAS) {
                        window.dismiss()
                    }
                }
            )
        }
    }

    private fun openExam() {
        ActivityUtils.showEasVerifyWindow(
            requireActivity(),
            easRepository,
            directTo = ExamActivity::class.java,
            onResponseListener = object : PopUpLoginEAS.OnResponseListener {
                override fun onSuccess(window: PopUpLoginEAS) {
                    userStateVersion++
                    ActivityUtils.startActivity(requireActivity(), ExamActivity::class.java)
                    window.dismiss()
                }

                override fun onFailed(window: PopUpLoginEAS) {}
            }
        )
    }

    private fun toggleCourseReminder(enable: Boolean) {
        if (enable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (requireContext().checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    enableCourseReminder()
                } else {
                    notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                }
            } else {
                enableCourseReminder()
            }
        } else {
            reminderEnabledState = false
            CourseReminderStore(requireContext()).setEnabled(false)
            CourseReminderScheduler.autoSchedule(requireContext())
            ExamReminderScheduler.autoSchedule(requireContext())
            Toast.makeText(requireContext(), "课程提醒已关闭", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 把规则翻成一句可读摘要。
     *
     * 只读 `leads.first()`：UI 只允许单档课前提醒，多档会让同一节课连发多条。
     */
    private fun reminderRuleSummary(context: android.content.Context): String {
        val rules = CourseReminderStore(context).rules()
        val start = rules.leads.firstOrNull()
        val end = rules.endLeads.firstOrNull()
        val startText = when {
            start == null -> "课前提醒已关闭"
            start == 0 -> "上课时提醒"
            else -> "课前 ${start} 分钟提醒"
        }
        val endText = when {
            end == null -> null
            end == 0 -> "下课时提醒"
            else -> "下课前 ${end} 分钟提醒"
        }
        return (listOf(startText) + listOfNotNull(endText)).joinToString(" · ")
    }

    private fun enableCourseReminder() {
        reminderEnabledState = true
        val reminderStore = CourseReminderStore(requireContext())
        reminderStore.setEnabled(true)
        CourseReminderScheduler.autoSchedule(requireContext())
        ExamReminderScheduler.autoSchedule(requireContext())
        reminderRuleSummaryState = reminderRuleSummary(requireContext())
        Toast.makeText(requireContext(), "提醒已开启", Toast.LENGTH_SHORT).show()
    }

    private fun toggleLiveCourse(enable: Boolean) {
        if (enable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            requireContext().checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            liveCourseNotificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (enable) {
            enableLiveCourse()
        } else {
            liveCourseEnabledState = false
            LiveCourseSettings(requireContext()).also { settings ->
                settings.setEnabled(false)
                settings.setStrongReminderEnabled(false)
            }
            liveCourseStrongReminderState = false
            LiveCourseGuardService.stop(requireContext())
            LiveCourseScheduler.autoSchedule(requireContext())
            Toast.makeText(requireContext(), R.string.live_course_disabled, Toast.LENGTH_SHORT).show()
        }
    }

    private fun enableLiveCourse() {
        liveCourseEnabledState = true
        val liveCourseSettings = LiveCourseSettings(requireContext())
        liveCourseSettings.setEnabled(true)
        LiveCourseScheduler.autoSchedule(requireContext())
        startLiveCourseGuardIfEnabled()
        Toast.makeText(requireContext(), R.string.live_course_enabled, Toast.LENGTH_SHORT).show()
        if (!liveCourseSettings.canScheduleExactAlarms()) {
            Toast.makeText(
                requireContext(),
                R.string.live_course_exact_alarm_permission_required,
                Toast.LENGTH_LONG,
            ).show()
            startActivity(liveCourseSettings.exactAlarmSettingsIntent())
        }
    }

    private fun openLiveCourseSystemSettings() {
        startActivity(LiveCourseSettings(requireContext()).promotedNotificationSettingsIntent())
    }

    private fun toggleLiveCourseStrongReminder(enable: Boolean) {
        if (!liveCourseEnabledState) return
        liveCourseStrongReminderState = enable
        LiveCourseSettings(requireContext()).setStrongReminderEnabled(enable)
        if (enable) {
            LiveCourseGuardService.start(requireContext())
            Toast.makeText(requireContext(), R.string.live_course_strong_reminder_enabled, Toast.LENGTH_SHORT).show()
        } else {
            LiveCourseGuardService.stop(requireContext())
            Toast.makeText(requireContext(), R.string.live_course_strong_reminder_disabled, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startLiveCourseGuardIfEnabled() {
        if (LiveCourseSettings(requireContext()).isStrongReminderEnabled()) {
            LiveCourseGuardService.start(requireContext())
        }
    }

    private fun toggleUsageAnalytics() {
        val next = !usageAnalyticsEnabledState
        UsageAnalyticsClient.setEnabled(requireContext(), next)
        usageAnalyticsEnabledState = next
        if (next) {
            UsageAnalyticsClient.record(UsageAnalyticsEvent.APP_FOREGROUND)
        }
    }

    private fun openNotices() {
        ActivityUtils.startActivity(requireContext(), AppNoticesActivity::class.java)
    }

}

@Composable
private fun LiveCourseControl(
    enabled: Boolean,
    strongReminderEnabled: Boolean,
    onToggle: () -> Unit,
    onOpenSystemSettings: () -> Unit,
    onToggleStrongReminder: () -> Unit,
) {
    NavigationRow(
        icon = R.drawable.ic_baseline_access_time_24,
        title = stringResource(R.string.live_course_title),
        subtitle = stringResource(
            if (enabled) R.string.live_course_active_badge else R.string.live_course_subtitle,
        ),
        onClick = onToggle,
        trailing = {
            Switch(
                checked = enabled,
                onCheckedChange = { onToggle() },
            )
        },
    )
    if (enabled) {
        NavigationRow(
            icon = R.drawable.ic_baseline_access_alarm_24,
            title = stringResource(R.string.live_course_strong_reminder),
            subtitle = stringResource(
                if (strongReminderEnabled) R.string.live_course_strong_reminder_active
                else R.string.live_course_strong_reminder_subtitle,
            ),
            onClick = onToggleStrongReminder,
            trailing = {
                Switch(
                    checked = strongReminderEnabled,
                    onCheckedChange = { onToggleStrongReminder() },
                )
            },
        )
        NavigationRow(
            icon = R.drawable.ic_menu_settings,
            title = stringResource(R.string.live_course_system_permission),
            subtitle = stringResource(R.string.live_course_system_permission_subtitle),
            onClick = onOpenSystemSettings,
        )
    }
}

@Composable
private fun NavigationScreen(
    viewModel: NavigationViewModel,
    localUser: UserLocal,
    easToken: EASToken,
    optionalTabFeatures: OptionalTabFeatures,
    reminderEnabled: Boolean,
    liveCourseEnabled: Boolean,
    liveCourseStrongReminderEnabled: Boolean,
    usageAnalyticsEnabled: Boolean,
    onAvatarClick: () -> Unit,
    onUserClick: () -> Unit,
    onTimetableManager: () -> Unit,
    onExam: () -> Unit,
    onScores: () -> Unit,
    onGradeAnalysis: () -> Unit,
    onEmptyClassroom: () -> Unit,
    onCreditStats: () -> Unit,
    onCourseCatalog: () -> Unit,
    onCourseLookup: () -> Unit,
    onCourseSubmit: () -> Unit,
    onUsefulLinks: () -> Unit,
    onToggleReminder: () -> Unit,
    reminderRuleSummary: String,
    onOpenReminderSettings: () -> Unit,
    onToggleLiveCourse: () -> Unit,
    onOpenLiveCourseSystemSettings: () -> Unit,
    onToggleLiveCourseStrongReminder: () -> Unit,
    onToggleUsageAnalytics: () -> Unit,
    onOpenMoreFeatures: () -> Unit,
    unreadNotices: Int,
    onOpenNotices: () -> Unit,
    onOpenCampusExtension: (CampusExtension) -> Unit,
) {
    val tokens = HitaTheme.tokens
    // 「底部功能」副标题只列底栏当前真实显示的模块：直接复用 MainTab.visibleFor，
    // 与底栏完全同源、不复制任何判定（资讯在底栏 = 开关开启 && showsInfo 已登录）；
    // 全部关闭时拼接为空串，NavigationWidgets.NavigationRow 的 isNotBlank 会隐藏副标题。
    val visibleTabs = MainTab.visibleFor(easToken, optionalTabFeatures)
    val moreFeaturesSubtitle = listOfNotNull(
        stringResource(R.string.title_homework).takeIf { MainTab.HOMEWORK in visibleTabs },
        stringResource(R.string.title_blog).takeIf { MainTab.BLOG in visibleTabs },
        stringResource(R.string.title_agent).takeIf { MainTab.AGENT in visibleTabs },
    ).joinToString(stringResource(R.string.more_features_subtitle_separator))
    val timetableCount by viewModel.timetableCountLiveData.observeAsState(0)


    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .background(
                if (hitaUsesMainBackdrop()) {
                    Color.Transparent
                } else {
                    MaterialTheme.colorScheme.background
                }
            )
            .padding(bottom = 80.dp),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.sm)
    ) {
        UserCard(
            localUser = localUser,
            easToken = easToken,
            onAvatarClick = onAvatarClick,
            onClick = onUserClick,
        )
        // 课表区域只保留「课表管理」一个入口;导入(教务/ICS/口令)与好友课表都收纳进管理页。
        ShortcutCard(
            title = stringResource(R.string.title_timetable_manager),
            subtitle = if (timetableCount == 0) {
                stringResource(R.string.no_timetable)
            } else {
                stringResource(R.string.timetable_count_format, timetableCount)
            },
            icon = R.drawable.ic_list,
            onClick = onTimetableManager,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = tokens.spacing.lg)
                .height(80.dp)
        )
        // 扩展：深圳校区的已登录账号才有。全部不可用时整栏不渲染，
        // 与「更多」页其它分组保持一致（不留空标题）。
        val campusExtensions = CampusExtension.available(
            campus = easToken.campus,
            loggedIn = easToken.isLogin(),
        )
        if (campusExtensions.isNotEmpty()) {
            NavigationGroup(title = stringResource(R.string.extension_section_title)) {
                campusExtensions.forEach { extension ->
                    NavigationRow(
                        icon = extension.iconRes,
                        title = stringResource(extension.titleRes),
                        subtitle = stringResource(extension.subtitleRes),
                        onClick = { onOpenCampusExtension(extension) },
                    )
                }
            }
        }
        NavigationGroup(title = stringResource(R.string.navi_jw_title)) {
            NavigationRow(icon = R.drawable.ic_baseline_today_24, title = stringResource(R.string.ade_exam), onClick = onExam)
            NavigationRow(icon = R.drawable.ic_baseline_format_list_bulleted_24, title = stringResource(R.string.jw_tabs_cj), onClick = onScores)
            if (easToken.campus == EASToken.Campus.SHENZHEN) {
                NavigationRow(
                    icon = R.drawable.ic_baseline_format_list_bulleted_24,
                    title = "个人成绩明细",
                    subtitle = "成绩状态 · 分项得分 · 权重折算",
                    onClick = onGradeAnalysis
                )
            }
            NavigationRow(icon = R.drawable.ic_baseline_location_city_24, title = stringResource(R.string.shortcut_empty_classroom_short), onClick = onEmptyClassroom)
            NavigationRow(
                icon = R.drawable.ic_baseline_format_list_bulleted_24,
                title = if (easToken.campus == EASToken.Campus.SHENZHEN) {
                    "培养方案"
                } else {
                    stringResource(R.string.navi_credit_stats)
                },
                subtitle = if (easToken.campus == EASToken.Campus.SHENZHEN) {
                    "完成度 · 学分类别 · 培养课组"
                } else "",
                onClick = onCreditStats
            )
            easToken.courseCatalogMode()?.let { mode ->
                val graduate = mode == CourseCatalogMode.WEIHAI_GRADUATE
                NavigationRow(
                    icon = R.drawable.ic_baseline_search_24,
                    title = stringResource(if (graduate) R.string.graduate_catalog_entry_title else R.string.shenzhen_course_catalog_title),
                    subtitle = stringResource(if (graduate) R.string.graduate_catalog_entry_subtitle else R.string.shenzhen_course_catalog_subtitle),
                    onClick = onCourseCatalog
                )
            }
        }
        NavigationGroup(title = stringResource(R.string.navi_course_resource_title)) {
            NavigationRow(icon = R.drawable.ic_baseline_search_24, title = stringResource(R.string.navi_course_lookup), subtitle = stringResource(R.string.navi_course_lookup_sub), onClick = onCourseLookup)
            NavigationRow(icon = R.drawable.ic_baseline_edit_24, title = stringResource(R.string.navi_course_submit_pr), subtitle = stringResource(R.string.navi_course_submit_pr_sub), onClick = onCourseSubmit)
            // 实用网址：三校区登录后可见，列表按当前校区切换
            if (easToken.isLogin()) {
                NavigationRow(icon = R.drawable.ic_baseline_link_24, title = stringResource(R.string.navi_useful_links), subtitle = stringResource(R.string.navi_useful_links_sub), onClick = onUsefulLinks)
            }
        }
        NavigationGroup(title = "设置") {
            NavigationRow(
                icon = R.drawable.ic_baseline_access_alarm_24,
                title = "课程提醒",
                // 文案反映当前实际规则，避免固定写「15 分钟」与实际设置不一致。
                subtitle = reminderRuleSummary,
                onClick = onOpenReminderSettings,
                trailing = {
                    Switch(
                        checked = reminderEnabled,
                        onCheckedChange = { onToggleReminder() }
                    )
                }
            )
            LiveCourseControl(
                enabled = liveCourseEnabled,
                strongReminderEnabled = liveCourseStrongReminderEnabled,
                onToggle = onToggleLiveCourse,
                onOpenSystemSettings = onOpenLiveCourseSystemSettings,
                onToggleStrongReminder = onToggleLiveCourseStrongReminder,
            )
            NavigationRow(
                icon = R.drawable.ic_info,
                title = "使用统计",
                subtitle = "匿名统计功能使用情况，帮助改进应用",
                onClick = onToggleUsageAnalytics,
                trailing = {
                    Switch(
                        checked = usageAnalyticsEnabled,
                        onCheckedChange = { onToggleUsageAnalytics() }
                    )
                }
            )
            // 深圳校区内置 aTrust 通道：只有构建里带了 SDK（ATRUST_SDK_ENABLED）且当前是
            // 深圳账号时才出现；无 AAR 构建里常量是 false，整行直接消失。
            if (BuildConfig.ATRUST_SDK_ENABLED && easToken.campus == EASToken.Campus.SHENZHEN) {
                val atrustContext = LocalContext.current
                NavigationRow(
                    icon = R.drawable.ic_baseline_link_24,
                    title = stringResource(R.string.atrust_entry_title),
                    subtitle = stringResource(R.string.atrust_entry_subtitle),
                    onClick = {
                        atrustContext.startActivity(
                            Intent(atrustContext, ShenzhenATrustSettingsActivity::class.java)
                        )
                    },
                )
            }
            NavigationRow(
                icon = R.drawable.ic_menu_settings,
                title = stringResource(R.string.more_features_title),
                subtitle = moreFeaturesSubtitle,
                onClick = onOpenMoreFeatures,
                trailing = {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            )
            NavigationRow(
                icon = R.drawable.ic_menu_settings,
                title = if (unreadNotices > 0) stringResource(R.string.notice_entry_unread, unreadNotices)
                    else stringResource(R.string.notices_title),
                subtitle = "版本更新 · 服务与故障通知",
                onClick = onOpenNotices,
                trailing = {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            )
            val resetContext = LocalContext.current
            val resetCoordinator = remember { cn.limpu.hita.data.repository.AppResetCoordinator(resetContext) }
            NavigationRow(
                icon = R.drawable.ic_baseline_delete_24,
                title = "重置本地设置",
                subtitle = "恢复提醒、显示范围、搜索历史等默认值",
                danger = true,
                onClick = {
                    MaterialAlertDialogBuilder(resetContext)
                        .setTitle("重置本地设置？")
                        .setMessage(
                            "会清除：" + resetCoordinator.affectedLabels().joinToString("、") +
                                "。\n\n课表、课程、账号与登录状态不受影响，重置后需重新设置。"
                        )
                        .setPositiveButton("重置") { _, _ ->
                            val report = resetCoordinator.reset()
                            val text = if (report.isFullSuccess) {
                                "已重置 ${report.cleared.size} 项设置"
                            } else {
                                "已重置 ${report.cleared.size} 项，未清除：" + report.failed.joinToString("、")
                            }
                            Toast.makeText(resetContext, text, Toast.LENGTH_LONG).show()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                },
            )
        }
        Spacer(modifier = Modifier.height(tokens.spacing.xl))
    }
}

@Composable
private fun UserCard(
    localUser: UserLocal,
    easToken: EASToken,
    onAvatarClick: () -> Unit,
    onClick: () -> Unit,
) {
    val tokens = HitaTheme.tokens
    val context = LocalContext.current
    val localAvatar = localUser.avatar?.takeIf { it.startsWith("local://") }
    val isLocalValid = localUser.isValid()
    val title: String
    val subtitle: String
    val avatarSource: String?
    if (isLocalValid) {
        title = localUser.nickname.orEmpty()
        subtitle = localUser.username.orEmpty()
        avatarSource = localAvatar ?: localUser.avatar
    } else if (easToken.isLogin()) {
        title = easToken.name?.ifBlank { easToken.stuId?.ifBlank { easToken.username } }
            ?: easToken.stuId?.ifBlank { easToken.username }
            ?: easToken.username
            ?: stringResource(R.string.eas_account_not_logged_in_title)
        subtitle = buildString {
            val primary = easToken.stuId?.trim().orEmpty()
            val secondary = listOf(easToken.school, easToken.major, easToken.grade, easToken.className)
                .mapNotNull { info -> info?.trim()?.takeIf(String::isNotBlank) }
                .joinToString(" · ")
            append(primary)
            if (secondary.isNotBlank()) {
                if (isNotEmpty()) append("\n")
                append(secondary)
            }
        }.ifBlank { easToken.username.orEmpty() }
        avatarSource = localAvatar
    } else {
        title = stringResource(R.string.eas_account_not_logged_in_title)
        subtitle = stringResource(R.string.eas_account_not_logged_in_subtitle)
        avatarSource = localAvatar
    }
    val cardShape = hitaStyleCardShape(tokens.radius.lg, 14.dp)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = tokens.spacing.lg, vertical = tokens.spacing.sm)
            .hitaGlassCardModifier(cardShape)
            .clickable(onClick = onClick),
        shape = cardShape,
        colors = hitaGlassCardColors(glassAlpha = 0.48f),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = hitaGlassCardBorder(alpha = 0.30f)
    ) {
        Row(
            modifier = Modifier.padding(tokens.spacing.lg),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AndroidView(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onAvatarClick),
                factory = {
                    ImageView(it).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                },
                update = { imageView ->
                    if (avatarSource.isNullOrBlank()) {
                        imageView.setImageResource(R.drawable.place_holder_avatar)
                    } else {
                        ImageUtils.loadAvatarInto(context, avatarSource, imageView)
                    }
                }
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = tokens.spacing.md)
            ) {
                Text(
                    text = title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = tokens.spacing.xs)
                )
            }
            Icon(
                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ShortcutCard(
    title: String,
    subtitle: String,
    icon: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = HitaTheme.tokens
    val cardShape = hitaStyleCardShape(tokens.radius.lg, 14.dp)
    Card(
        modifier = modifier
            .hitaGlassCardModifier(cardShape, elevation = 10.dp)
            .clickable(onClick = onClick),
        shape = cardShape,
        colors = hitaGlassCardColors(glassAlpha = 0.44f),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = hitaGlassCardBorder(alpha = 0.28f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = tokens.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircleIcon(icon = icon)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = tokens.spacing.md)
            ) {
                Text(
                    text = title,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = tokens.spacing.xs)
                )
            }
        }
    }
}


