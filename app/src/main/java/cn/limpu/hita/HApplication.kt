package cn.limpu.hita

import android.app.Application
import com.google.android.material.color.DynamicColors
import cn.limpu.hita.utils.LogUtils
import dagger.hilt.android.HiltAndroidApp
import cn.limpu.hita.data.AppDatabase
import androidx.room.InvalidationTracker
import javax.inject.Inject
import cn.limpu.hita.data.analytics.UsageAnalyticsClient
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustDebugLog
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustTunnelManager
import cn.limpu.hita.data.work.CourseReminderScheduler
import cn.limpu.hita.data.work.ExamReminderScheduler
import cn.limpu.hita.ui.widgets.WidgetRefreshScheduler
import cn.limpu.hita.feature.livecourse.scheduler.LiveCourseScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class HApplication : Application() {

    @Inject
    lateinit var shenzhenATrustTunnelManager: ShenzhenATrustTunnelManager

    // 应用级别的协程作用域，生命周期与应用一致
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        ShenzhenATrustDebugLog.init(this)
        cn.limpu.hita.ui.campus.CampusCardSyncController.install(this)

        // 启用 Material You 动态配色（Android 12+ 自动跟随系统壁纸颜色）
        DynamicColors.applyToActivitiesIfAvailable(this)

        // PDFBox uses the assets bundled in its AAR; initialize before any parser can run.
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(this)

        try {
            applicationScope.launch(Dispatchers.IO) {
                try {
                    val database = AppDatabase.getDatabase(this@HApplication)
                    database.timetableDao()
                    database.subjectDao()
                    database.eventItemDao()
                    cn.limpu.hita.data.repository.TimetableChangeRecovery(
                        this@HApplication, database
                    ).recover()
                    // 一次性回填已导入课表中作废的作息结构（幂等）。
                    try {
                        cn.limpu.hita.data.repository.TimetableScheduleStructureMigration.run(
                            this@HApplication,
                            database.timetableDao()
                        )
                    } catch (e: Exception) {
                        LogUtils.e("Timetable schedule structure migration failed", e)
                    }
                    database.invalidationTracker.addObserver(object : InvalidationTracker.Observer("events") {
                        override fun onInvalidated(tables: Set<String>) {
                            applicationScope.launch(Dispatchers.IO) {
                                try {
                                    LiveCourseScheduler.autoSchedule(this@HApplication)
                                } catch (e: Exception) {
                                    LogUtils.e("Live Course timetable reschedule failed", e)
                                }
                            }
                        }
                    })
                } catch (e: Exception) {
                    LogUtils.e("Database initialization failed", e)
                }
            }
        } catch (e: Exception) {
            LogUtils.e("Failed to launch database initialization", e)
        }

        // These schedulers inspect preferences, WorkManager and the system widget service.
        // Keep their startup work off the first frame and isolate failures from each other.
        applicationScope.launch(Dispatchers.IO) {
            try {
                CourseReminderScheduler.autoSchedule(this@HApplication)
            } catch (e: Exception) {
                LogUtils.e("CourseReminderScheduler.autoSchedule failed", e)
            }
            try {
                ExamReminderScheduler.autoSchedule(this@HApplication)
            } catch (e: Exception) {
                LogUtils.e("ExamReminderScheduler.autoSchedule failed", e)
            }
            try {
                WidgetRefreshScheduler.scheduleIfInstalled(this@HApplication)
            } catch (e: Exception) {
                LogUtils.e("WidgetRefreshScheduler.schedule failed", e)
            }
        }

        try {
            LiveCourseScheduler.autoSchedule(this)
        } catch (e: Exception) {
            LogUtils.e("LiveCourseScheduler.autoSchedule failed", e)
        }

        try {
            UsageAnalyticsClient.initialize(this)
        } catch (e: Exception) {
            LogUtils.e("UsageAnalytics init failed", e)
        }

        // 深圳校区内置 aTrust 通道：只在用户已开启时初始化并尝试静默票据恢复。
        // 隐私合规：不在 attachBaseContext 中无条件初始化；任何异常都只记录，不影响启动。
        try {
            if (shenzhenATrustTunnelManager.isEnabled) {
                shenzhenATrustTunnelManager.initializeIfNeeded()
                applicationScope.launch {
                    try {
                        shenzhenATrustTunnelManager.ensureConnected()
                    } catch (e: Exception) {
                        LogUtils.e("Shenzhen aTrust auto-ticket restore failed", e)
                    }
                }
            }
        } catch (e: Exception) {
            LogUtils.e("Shenzhen aTrust startup initialization failed", e)
        }
    }
}
