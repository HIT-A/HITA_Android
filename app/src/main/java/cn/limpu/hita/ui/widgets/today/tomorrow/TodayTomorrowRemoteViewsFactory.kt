package cn.limpu.hita.ui.widgets.today.tomorrow

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import cn.limpu.hita.R
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.repository.DisplayScopeResolver
import cn.limpu.hita.data.repository.TimetableRepository
import cn.limpu.hita.ui.main.timeline.TodayDateWindow
import cn.limpu.hita.ui.widgets.WidgetDeepLink
import cn.limpu.hita.ui.widgets.WidgetPrefs
import cn.limpu.hita.ui.widgets.WidgetThemeUtils
import cn.limpu.hita.ui.widgets.today.TodayUtils
import cn.limpu.hita.utils.TimeTools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.time.Instant
import java.time.ZoneId

/**
 * 今明日小组件的可滚动数据源。
 *
 * 列表的一行同时承载“今天第 N 节”和“明天第 N 节”，
 * 因此左右两列共用一次垂直滚动，不会出现两个列表不同步的问题。
 */
internal class TodayTomorrowRemoteViewsFactory(
    private val context: Context,
    intent: Intent,
) : RemoteViewsService.RemoteViewsFactory {

    private val appWidgetId = intent.getIntExtra(
        AppWidgetManager.EXTRA_APPWIDGET_ID,
        AppWidgetManager.INVALID_APPWIDGET_ID,
    )

    private var today: List<EventItem> = emptyList()
    private var tomorrow: List<EventItem> = emptyList()
    private var rowCount = 0
    private var highlightIndex = -1

    private val todayIds = SideIds(
        item = R.id.today_item,
        content = R.id.today_content,
        dot = R.id.today_dot,
        name = R.id.today_name,
        clock = R.id.today_clock,
        time = R.id.today_time,
        place = R.id.today_place,
        placeChip = R.id.today_place_chip,
        empty = R.id.today_empty,
    )
    private val tomorrowIds = SideIds(
        item = R.id.tomorrow_item,
        content = R.id.tomorrow_content,
        dot = R.id.tomorrow_dot,
        name = R.id.tomorrow_name,
        clock = R.id.tomorrow_clock,
        time = R.id.tomorrow_time,
        place = R.id.tomorrow_place,
        placeChip = R.id.tomorrow_place_chip,
        empty = R.id.tomorrow_empty,
    )

    override fun onCreate() = Unit

    override fun onDataSetChanged() {
        val app = context.applicationContext as Application
        val repository = TimetableRepository(app)
        val resolver = DisplayScopeResolver(app)
        val day = TodayDateWindow.from(Instant.now(), ZoneId.systemDefault())
        val scopeKey = WidgetPrefs(app).read(appWidgetId).scopeKey
        val timetableIds = TodayUtils.scopeIds(resolver, scopeKey)
        if (timetableIds.isEmpty()) {
            today = emptyList()
            tomorrow = emptyList()
        } else {
            runBlocking(Dispatchers.IO) {
                today = repository.getUpcomingEventsSync(day.start, day.tomorrowStart, timetableIds)
                    .filter { it.from.time in day.start until day.tomorrowStart }
                tomorrow = repository.getUpcomingEventsSync(day.tomorrowStart, day.dayAfterStart, timetableIds)
                    .filter { it.from.time in day.tomorrowStart until day.dayAfterStart }
            }
        }
        rowCount = maxOf(today.size, tomorrow.size)
        val now = System.currentTimeMillis()
        highlightIndex = today.indexOfFirst { now in it.from.time until it.to.time }
    }

    override fun getViewAt(position: Int): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_today_tomorrow_item)
        val palette = WidgetThemeUtils.palette(context)
        bindSide(
            views = views,
            ids = todayIds,
            event = today.getOrNull(position),
            sideIsEmpty = today.isEmpty(),
            position = position,
            highlighted = position == highlightIndex,
            palette = palette,
        )
        bindSide(
            views = views,
            ids = tomorrowIds,
            event = tomorrow.getOrNull(position),
            sideIsEmpty = tomorrow.isEmpty(),
            position = position,
            highlighted = false,
            palette = palette,
        )
        return views
    }

    private fun bindSide(
        views: RemoteViews,
        ids: SideIds,
        event: EventItem?,
        sideIsEmpty: Boolean,
        position: Int,
        highlighted: Boolean,
        palette: WidgetThemeUtils.Palette,
    ) {
        views.setTextColor(ids.empty, palette.secondaryTextColor)
        if (event == null) {
            views.setViewVisibility(ids.content, View.GONE)
            views.setViewVisibility(
                ids.empty,
                if (position == 0 && sideIsEmpty) View.VISIBLE else View.GONE,
            )
            views.setOnClickFillInIntent(ids.item, Intent())
            return
        }

        val place = event.place?.trim().orEmpty()
        views.setViewVisibility(ids.content, View.VISIBLE)
        views.setViewVisibility(ids.empty, View.GONE)
        views.setViewVisibility(ids.placeChip, if (place.isEmpty()) View.GONE else View.VISIBLE)
        views.setInt(ids.placeChip, "setBackgroundResource", palette.locationChipDrawableRes)
        views.setInt(
            ids.dot,
            "setBackgroundResource",
            if (highlighted) R.drawable.element_round_primary else R.drawable.element_round_blue,
        )
        views.setInt(ids.clock, "setBackgroundResource", palette.clockDrawableRes)
        views.setTextViewText(ids.name, event.name)
        views.setTextViewText(ids.time, TimeTools.printTime(event.from.time))
        views.setTextViewText(ids.place, place)
        views.setTextColor(
            ids.name,
            if (highlighted) palette.accentColor else palette.primaryTextColor,
        )
        views.setTextColor(
            ids.time,
            if (highlighted) palette.accentColor else palette.primaryTextColor,
        )
        views.setTextColor(ids.place, palette.accentColor)

        val target = Intent()
        WidgetDeepLink.fillIn(target, event.id, WidgetDeepLink.dateFor(event.from.time))
        views.setOnClickFillInIntent(ids.item, target)
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false

    override fun getCount(): Int = rowCount

    override fun onDestroy() {
        today = emptyList()
        tomorrow = emptyList()
        rowCount = 0
    }

    private data class SideIds(
        val item: Int,
        val content: Int,
        val dot: Int,
        val name: Int,
        val clock: Int,
        val time: Int,
        val place: Int,
        val placeChip: Int,
        val empty: Int,
    )
}
