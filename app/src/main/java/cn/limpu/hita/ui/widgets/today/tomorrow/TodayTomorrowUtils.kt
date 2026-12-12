package cn.limpu.hita.ui.widgets.today.tomorrow

import android.app.Application
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import cn.limpu.hita.R
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.repository.DisplayScopeResolver
import cn.limpu.hita.data.repository.TimetableRepository
import cn.limpu.hita.feature.timetable.TimetableEventTarget
import cn.limpu.hita.ui.main.MainActivity
import cn.limpu.hita.ui.main.timeline.TodayDateWindow
import cn.limpu.hita.ui.widgets.WidgetConfigCodec
import cn.limpu.hita.ui.widgets.WidgetPrefs
import cn.limpu.hita.ui.widgets.WidgetThemeUtils
import cn.limpu.hita.ui.widgets.WidgetUtils
import cn.limpu.hita.ui.widgets.today.TodayUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 4 格宽的今明日课程小组件。
 *
 * 头部固定显示今天/明天，课程交给 [TodayTomorrowWidgetService] 的列表渲染；
 * 每一行同时放今天第 N 节和明天第 N 节，所以上下滑动时左右两列同步滚动。
 */
object TodayTomorrowUtils {

    private val refreshMutex = Mutex()
    private val headerDateFormatter = DateTimeFormatter.ofPattern("M月d日 EEE", Locale.CHINA)

    internal suspend fun updateWidgets(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        if (appWidgetIds.isEmpty()) return
        withContext(Dispatchers.IO) {
            refreshMutex.withLock {
                val app = context.applicationContext as Application
                val prefs = WidgetPrefs(app)
                val resolver = DisplayScopeResolver(app)
                val repository = TimetableRepository(app)
                val day = TodayDateWindow.from(Instant.now(), ZoneId.systemDefault())
                val byScope = HashMap<String?, Pair<List<EventItem>, List<EventItem>>>()

                for (appWidgetId in appWidgetIds) {
                    val config = prefs.read(appWidgetId)
                    val (today, tomorrow) = byScope.getOrPut(config.scopeKey) {
                        loadEvents(repository, resolver, config.scopeKey, day)
                    }
                    bindWidget(
                        context = app,
                        appWidgetManager = appWidgetManager,
                        appWidgetId = appWidgetId,
                        hasEvents = today.isNotEmpty() || tomorrow.isNotEmpty(),
                        day = day,
                        background = config.background,
                    )
                }
            }
        }
    }

    private fun loadEvents(
        repository: TimetableRepository,
        resolver: DisplayScopeResolver,
        scopeKey: String?,
        day: TodayDateWindow,
    ): Pair<List<EventItem>, List<EventItem>> {
        val timetableIds = TodayUtils.scopeIds(resolver, scopeKey)
        if (timetableIds.isEmpty()) return emptyList<EventItem>() to emptyList()
        val today = repository.getUpcomingEventsSync(day.start, day.tomorrowStart, timetableIds)
            .filter { it.from.time in day.start until day.tomorrowStart }
        val tomorrow = repository.getUpcomingEventsSync(day.tomorrowStart, day.dayAfterStart, timetableIds)
            .filter { it.from.time in day.tomorrowStart until day.dayAfterStart }
        return today to tomorrow
    }

    private fun bindWidget(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        hasEvents: Boolean,
        day: TodayDateWindow,
        background: WidgetConfigCodec.Background,
    ) {
        val palette = WidgetThemeUtils.palette(context)
        val views = RemoteViews(context.packageName, R.layout.widget_today_tomorrow)
        views.setInt(
            R.id.widget_root,
            "setBackgroundResource",
            when (background) {
                WidgetConfigCodec.Background.PLAIN -> palette.backgroundDrawableRes
                WidgetConfigCodec.Background.CARD -> if (WidgetThemeUtils.useDarkPalette(context)) {
                    R.drawable.widget_today_card_dark
                } else {
                    R.drawable.widget_today_card_light
                }
            },
        )
        views.setInt(R.id.column_divider_header, "setBackgroundResource", palette.dividerDrawableRes)
        views.setInt(R.id.column_divider_body, "setBackgroundResource", palette.dividerDrawableRes)
        views.setInt(R.id.loading_icon, "setBackgroundResource", palette.placeholderDrawableRes)
        views.setTextColor(R.id.today_title, palette.primaryTextColor)
        views.setTextColor(R.id.tomorrow_title, palette.primaryTextColor)
        views.setTextColor(R.id.today_date, palette.secondaryTextColor)
        views.setTextColor(R.id.tomorrow_date, palette.secondaryTextColor)
        views.setTextColor(R.id.loading, palette.secondaryTextColor)

        views.setTextViewText(R.id.today_date, headerDateFormatter.format(day.date))
        views.setTextViewText(R.id.tomorrow_date, headerDateFormatter.format(day.date.plusDays(1)))

        val serviceIntent = Intent(context, TodayTomorrowWidgetService::class.java).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            data = Uri.parse("hita-widget://today-tomorrow/$appWidgetId/list")
        }
        views.setRemoteAdapter(R.id.list, serviceIntent)
        views.setPendingIntentTemplate(
            R.id.list,
            PendingIntent.getActivity(
                context,
                appWidgetId * 100 + 97,
                Intent(context, MainActivity::class.java).apply {
                    action = TimetableEventTarget.ACTION_WIDGET_ROW
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    data = Uri.parse("hita-widget://today-tomorrow/$appWidgetId/template")
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            ),
        )
        views.setViewVisibility(R.id.list_container, if (hasEvents) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.place_holder, if (hasEvents) View.GONE else View.VISIBLE)

        views.setOnClickPendingIntent(
            R.id.today_header,
            openAppPendingIntent(context, appWidgetId, 90),
        )
        views.setOnClickPendingIntent(
            R.id.tomorrow_header,
            openAppPendingIntent(context, appWidgetId, 91),
        )
        views.setOnClickPendingIntent(
            R.id.refresh,
            PendingIntent.getBroadcast(
                context,
                appWidgetId * 100 + 98,
                Intent(context, TodayTomorrowWidget::class.java).apply {
                    action = WidgetUtils.EVENT_REFRESH
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        appWidgetManager.updateAppWidget(appWidgetId, views)
        appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.list)
    }

    private fun openAppPendingIntent(
        context: Context,
        appWidgetId: Int,
        slot: Int,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            data = Uri.parse("hita-widget://today-tomorrow/$appWidgetId/$slot")
        }
        return PendingIntent.getActivity(
            context,
            appWidgetId * 100 + slot,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
