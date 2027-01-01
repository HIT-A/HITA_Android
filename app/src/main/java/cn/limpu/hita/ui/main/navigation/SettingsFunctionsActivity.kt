package cn.limpu.hita.ui.main.navigation

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import cn.limpu.hita.BuildConfig
import cn.limpu.hita.R
import cn.limpu.hita.data.analytics.UsageAnalyticsClient
import cn.limpu.hita.data.analytics.UsageAnalyticsEvent
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.AppResetCoordinator
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.source.preference.CourseReminderStore
import cn.limpu.hita.data.work.CourseReminderScheduler
import cn.limpu.hita.data.work.ExamReminderScheduler
import cn.limpu.hita.feature.livecourse.guard.LiveCourseGuardService
import cn.limpu.hita.feature.livecourse.scheduler.LiveCourseScheduler
import cn.limpu.hita.feature.livecourse.settings.LiveCourseSettings
import cn.limpu.hita.ui.atrust.ShenzhenATrustSettingsActivity
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.settings.CourseReminderSettingsActivity
import cn.limpu.hita.utils.ActivityUtils
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** 「设置」二级目录：原设置项去掉已移出的「底部功能」与迁回侧边栏的「公告」。 */
@AndroidEntryPoint
class SettingsFunctionsActivity : AppCompatActivity() {

    @Inject lateinit var easRepository: EASRepository

    private var reminderEnabledState by mutableStateOf(false)
    private var reminderRuleSummaryState by mutableStateOf("")
    private var liveCourseEnabledState by mutableStateOf(false)
    private var liveCourseStrongReminderState by mutableStateOf(false)
    private var usageAnalyticsEnabledState by mutableStateOf(true)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { isGranted ->
        if (isGranted) {
            enableCourseReminder()
        } else {
            reminderEnabledState = false
            Toast.makeText(this, "需要通知权限才能发送课程提醒", Toast.LENGTH_LONG).show()
        }
    }

    private val liveCourseNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { isGranted ->
        if (isGranted) {
            enableLiveCourse()
        } else {
            liveCourseEnabledState = false
            Toast.makeText(this, R.string.live_course_notification_permission_required, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshSettingStates()
        setContentView(ComposeView(this).apply {
            setContent {
                HitaComposeTheme {
                    val easToken by easRepository.observeEasToken()
                        .observeAsState(easRepository.getEasToken())
                    MoreDirectoryScaffold(
                        title = stringResource(R.string.more_dir_settings),
                        onBack = { finish() },
                    ) {
                        SettingsRows(
                            easToken = easToken,
                            reminderEnabled = reminderEnabledState,
                            reminderRuleSummary = reminderRuleSummaryState,
                            onToggleReminder = { toggleCourseReminder(!reminderEnabledState) },
                            onOpenReminderSettings = {
                                ActivityUtils.startActivity(this@SettingsFunctionsActivity, CourseReminderSettingsActivity::class.java)
                            },
                            liveCourseEnabled = liveCourseEnabledState,
                            liveCourseStrongReminderEnabled = liveCourseStrongReminderState,
                            onToggleLiveCourse = { toggleLiveCourse(!liveCourseEnabledState) },
                            onOpenLiveCourseSystemSettings = { openLiveCourseSystemSettings() },
                            onToggleLiveCourseStrongReminder = {
                                toggleLiveCourseStrongReminder(!liveCourseStrongReminderState)
                            },
                            usageAnalyticsEnabled = usageAnalyticsEnabledState,
                            onToggleUsageAnalytics = { toggleUsageAnalytics() },
                        )
                    }
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        refreshSettingStates()
        if (liveCourseEnabledState) {
            LiveCourseScheduler.autoSchedule(this)
            startLiveCourseGuardIfEnabled()
        }
    }

    private fun refreshSettingStates() {
        reminderEnabledState = CourseReminderStore(this).isEnabled()
        reminderRuleSummaryState = reminderRuleSummary(this)
        LiveCourseSettings(this).also { settings ->
            liveCourseEnabledState = settings.isEnabled()
            liveCourseStrongReminderState = settings.isStrongReminderEnabled()
        }
        usageAnalyticsEnabledState = UsageAnalyticsClient.isEnabled(this)
    }

    private fun toggleCourseReminder(enable: Boolean) {
        if (enable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            } else {
                enableCourseReminder()
            }
        } else {
            reminderEnabledState = false
            CourseReminderStore(this).setEnabled(false)
            CourseReminderScheduler.autoSchedule(this)
            ExamReminderScheduler.autoSchedule(this)
            Toast.makeText(this, "课程提醒已关闭", Toast.LENGTH_SHORT).show()
        }
    }

    private fun reminderRuleSummary(context: Context): String {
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
        CourseReminderStore(this).setEnabled(true)
        CourseReminderScheduler.autoSchedule(this)
        ExamReminderScheduler.autoSchedule(this)
        reminderRuleSummaryState = reminderRuleSummary(this)
        Toast.makeText(this, "提醒已开启", Toast.LENGTH_SHORT).show()
    }

    private fun toggleLiveCourse(enable: Boolean) {
        if (enable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            liveCourseNotificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (enable) {
            enableLiveCourse()
        } else {
            liveCourseEnabledState = false
            LiveCourseSettings(this).also { settings ->
                settings.setEnabled(false)
                settings.setStrongReminderEnabled(false)
            }
            liveCourseStrongReminderState = false
            LiveCourseGuardService.stop(this)
            LiveCourseScheduler.autoSchedule(this)
            Toast.makeText(this, R.string.live_course_disabled, Toast.LENGTH_SHORT).show()
        }
    }

    private fun enableLiveCourse() {
        liveCourseEnabledState = true
        val liveCourseSettings = LiveCourseSettings(this)
        liveCourseSettings.setEnabled(true)
        LiveCourseScheduler.autoSchedule(this)
        startLiveCourseGuardIfEnabled()
        Toast.makeText(this, R.string.live_course_enabled, Toast.LENGTH_SHORT).show()
        if (!liveCourseSettings.canScheduleExactAlarms()) {
            Toast.makeText(this, R.string.live_course_exact_alarm_permission_required, Toast.LENGTH_LONG).show()
            startActivity(liveCourseSettings.exactAlarmSettingsIntent())
        }
    }

    private fun openLiveCourseSystemSettings() {
        startActivity(LiveCourseSettings(this).promotedNotificationSettingsIntent())
    }

    private fun toggleLiveCourseStrongReminder(enable: Boolean) {
        if (!liveCourseEnabledState) return
        liveCourseStrongReminderState = enable
        LiveCourseSettings(this).setStrongReminderEnabled(enable)
        if (enable) {
            LiveCourseGuardService.start(this)
            Toast.makeText(this, R.string.live_course_strong_reminder_enabled, Toast.LENGTH_SHORT).show()
        } else {
            LiveCourseGuardService.stop(this)
            Toast.makeText(this, R.string.live_course_strong_reminder_disabled, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startLiveCourseGuardIfEnabled() {
        if (LiveCourseSettings(this).isStrongReminderEnabled()) {
            LiveCourseGuardService.start(this)
        }
    }

    private fun toggleUsageAnalytics() {
        val next = !usageAnalyticsEnabledState
        UsageAnalyticsClient.setEnabled(this, next)
        usageAnalyticsEnabledState = next
        if (next) {
            UsageAnalyticsClient.record(UsageAnalyticsEvent.APP_FOREGROUND)
        }
    }
}

@Composable
private fun SettingsRows(
    easToken: EASToken,
    reminderEnabled: Boolean,
    reminderRuleSummary: String,
    onToggleReminder: () -> Unit,
    onOpenReminderSettings: () -> Unit,
    liveCourseEnabled: Boolean,
    liveCourseStrongReminderEnabled: Boolean,
    onToggleLiveCourse: () -> Unit,
    onOpenLiveCourseSystemSettings: () -> Unit,
    onToggleLiveCourseStrongReminder: () -> Unit,
    usageAnalyticsEnabled: Boolean,
    onToggleUsageAnalytics: () -> Unit,
) {
    val context = LocalContext.current
    NavigationGroup {
        NavigationRow(
            icon = R.drawable.ic_baseline_access_alarm_24,
            title = "课程提醒",
            subtitle = reminderRuleSummary,
            onClick = onOpenReminderSettings,
            trailing = {
                Switch(checked = reminderEnabled, onCheckedChange = { onToggleReminder() })
            },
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
                Switch(checked = usageAnalyticsEnabled, onCheckedChange = { onToggleUsageAnalytics() })
            },
        )
        if (MoreVisibilityPolicy.showATrust(BuildConfig.ATRUST_SDK_ENABLED, easToken.isLogin(), easToken.campus)) {
            NavigationRow(
                icon = R.drawable.ic_baseline_link_24,
                title = stringResource(R.string.atrust_entry_title),
                subtitle = stringResource(R.string.atrust_entry_subtitle),
                onClick = {
                    context.startActivity(android.content.Intent(context, ShenzhenATrustSettingsActivity::class.java))
                },
            )
        }
        val resetCoordinator = remember { AppResetCoordinator(context) }
        NavigationRow(
            icon = R.drawable.ic_baseline_delete_24,
            title = "重置本地设置",
            subtitle = "恢复提醒、显示范围、搜索历史等默认值",
            danger = true,
            onClick = {
                MaterialAlertDialogBuilder(context)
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
                        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            },
        )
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
            Switch(checked = enabled, onCheckedChange = { onToggle() })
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
                Switch(checked = strongReminderEnabled, onCheckedChange = { onToggleStrongReminder() })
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
