package cn.limpu.hita.ui.widgets.today.tomorrow

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.R
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.timetable.DisplayScope
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.ui.main.timeline.TodayDateWindow
import cn.limpu.hita.ui.widgets.WidgetConfigCodec
import cn.limpu.hita.ui.widgets.WidgetPrefs
import cn.limpu.hita.ui.widgets.WidgetUtils
import java.sql.Timestamp
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TodayTomorrowWidgetInstrumentedTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test fun providerIsDiscoverableAndIncludedInRefreshes() {
        val component = ComponentName(app, TodayTomorrowWidget::class.java)
        val provider = AppWidgetManager.getInstance(app).installedProviders.single { it.provider == component }
        assertEquals(R.layout.widget_today_tomorrow, provider.initialLayout)
        assertTrue(WidgetUtils.widgets.contains(TodayTomorrowWidget::class.java))
    }

    @Test fun pinnedTableSplitsAtMidnightAndRefreshesEmptyColumns() {
        val db = AppDatabase.getDatabase(app)
        val table = Timetable().apply { name = "Widget fixture" }
        val day = TodayDateWindow.from(Instant.now(), ZoneId.systemDefault())
        fun event(title: String, start: Long) = EventItem().apply {
            timetableId = table.id
            source = EventItem.SOURCE_MANUAL
            name = title
            from = Timestamp(start)
            to = Timestamp(start + 3_600_000L)
        }
        val late = event("Late class", day.tomorrowStart - 900_000L)
        val midnight = event("Midnight class", day.tomorrowStart)
        val after = event("Outside window", day.dayAfterStart)
        val events = listOf(late, midnight, after)
        // Never change the user's current timetable or a launcher-assigned widget ID.
        val id = -334
        val prefs = WidgetPrefs(app)
        val intent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        val factory = TodayTomorrowRemoteViewsFactory(app, intent)
        fun checkRow(block: (View) -> Unit) {
            factory.onDataSetChanged()
            assertEquals(1, factory.getCount())
            val row = factory.getViewAt(0)
            var result: Result<Unit>? = null
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                result = runCatching { block(row.apply(app, FrameLayout(app))) }
            }
            requireNotNull(result).getOrThrow()
        }
        try {
            db.timetableDao().saveTimetableSync(table)
            prefs.write(id, WidgetConfigCodec.Config(
                WidgetConfigCodec.encodeScope(DisplayScope.Single(table.id)),
                WidgetConfigCodec.Background.CARD,
            ))
            events.forEach { db.eventItemDao().insertEventSync(it) }
            checkRow { row ->
                assertEquals(late.name, requireNotNull(row.findViewById<TextView>(R.id.today_name)).text.toString())
                assertEquals(midnight.name, requireNotNull(row.findViewById<TextView>(R.id.tomorrow_name)).text.toString())
            }
            db.eventItemDao().deleteEventsInIdsSync(listOf(late.id))
            checkRow { row ->
                assertEquals(View.VISIBLE, requireNotNull(row.findViewById<View>(R.id.today_empty)).visibility)
                assertEquals(View.GONE, requireNotNull(row.findViewById<View>(R.id.today_content)).visibility)
                assertEquals(midnight.name, requireNotNull(row.findViewById<TextView>(R.id.tomorrow_name)).text.toString())
            }
            db.eventItemDao().deleteEventsInIdsSync(listOf(midnight.id))
            factory.onDataSetChanged()
            assertEquals(0, factory.getCount())
        } finally {
            factory.onDestroy()
            prefs.delete(id)
            db.eventItemDao().deleteEventsInIdsSync(events.map { it.id })
            db.timetableDao().deleteTimetablesInIdsSync(listOf(table.id))
        }
    }
}
