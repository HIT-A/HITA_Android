package cn.limpu.hita.ui.widgets.today.tomorrow

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import cn.limpu.hita.ui.widgets.WidgetPrefs
import cn.limpu.hita.ui.widgets.WidgetRefreshScheduler
import cn.limpu.hita.ui.widgets.WidgetUtils
import cn.limpu.hita.ui.widgets.today.TodayUtils.goAsync

/**
 * 4x3 今明日课程小组件入口。
 *
 * 与今日小组件共用显示范围、背景、刷新和主题配置；
 * 左右两列由 [TodayTomorrowUtils] 直接绑定静态 RemoteViews。
 */
class TodayTomorrowWidget : AppWidgetProvider() {

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = WidgetPrefs(context)
        appWidgetIds.forEach(prefs::delete)
        super.onDeleted(context, appWidgetIds)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        goAsync { TodayTomorrowUtils.updateWidgets(context, appWidgetManager, appWidgetIds) }
        super.onUpdate(context, appWidgetManager, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        super.onReceive(context, intent)
        when (intent?.action) {
            Intent.ACTION_CONFIGURATION_CHANGED,
            WidgetUtils.EVENT_REFRESH -> {
                val manager = AppWidgetManager.getInstance(context)
                val allIds = manager.getAppWidgetIds(ComponentName(context, TodayTomorrowWidget::class.java))
                val requested = intent.getIntExtra(
                    AppWidgetManager.EXTRA_APPWIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID,
                )
                val ids = if (requested == AppWidgetManager.INVALID_APPWIDGET_ID) {
                    allIds
                } else {
                    allIds.filter { it == requested }.toIntArray()
                }
                if (ids.isNotEmpty()) {
                    goAsync { TodayTomorrowUtils.updateWidgets(context, manager, ids) }
                }
            }
        }
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetRefreshScheduler.schedule(context)
    }

    override fun onDisabled(context: Context) {
        if (!WidgetUtils.hasAnyWidget(context)) {
            WidgetRefreshScheduler.cancel(context)
        }
        super.onDisabled(context)
    }
}
