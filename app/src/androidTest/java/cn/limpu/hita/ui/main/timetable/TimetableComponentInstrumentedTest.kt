package cn.limpu.hita.ui.main.timetable

import android.app.Application
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.ScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogItem
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogSource
import cn.limpu.hita.data.model.eas.ShenzhenCourseMeeting
import cn.limpu.hita.data.model.timetable.DisplayScope
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.TimetableStyleSheet
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.model.timetable.TimeInDay
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.data.model.timetable.WEEK_MILLS
import cn.limpu.hita.data.model.timetable.share.FriendTimetableEntity
import cn.limpu.hita.feature.timetableshare.protocol.*
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.eas.catalog.CoursePlanPreviewContent
import cn.limpu.hita.ui.event.add.AddEventViewModel
import cn.limpu.hita.ui.event.add.PopupAddEvent
import cn.limpu.hita.ui.main.timetable.panel.FragmentTimetablePanel
import cn.limpu.hita.ui.subject.SubjectActivity
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import cn.limpu.hita.ui.timetable.friend.FriendDetailState
import cn.limpu.hita.ui.timetable.friend.FriendTimetableDetailScreen
import com.limpu.component.data.DataState
import org.junit.Assert.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Calendar
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Uses the real Compose tree and injected touch events, without a parallel test renderer. */
@RunWith(AndroidJUnit4::class)
class TimetableComponentInstrumentedTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val zone = ZoneId.of("Asia/Shanghai")
    private val monday = ZonedDateTime.of(2026, 10, 12, 0, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val schedule = listOf(period(8, 0, 8, 45), period(9, 0, 9, 45), period(10, 0, 10, 45))

    @Test fun outsideTapOnAddEventRespectsUnsavedChangesAndSaving() = host { scenario ->
        fun openEditor(): PopupAddEvent {
            val editor = PopupAddEvent().setInitTimetable(Timetable()).setInitTime(1, 1, schedule.first())
            scenario.onActivity { activity ->
                editor.showNow(activity.supportFragmentManager, "add-event")
                val dialog = editor.requireDialog() as BottomSheetDialog
                dialog.behavior.peekHeight = activity.resources.displayMetrics.heightPixels / 2
                dialog.behavior.state = BottomSheetBehavior.STATE_COLLAPSED
            }
            return editor
        }

        fun tapOutside(editor: PopupAddEvent) {
            val bounds = Rect()
            waitUntil {
                scenario.onActivity {
                    val sheet = editor.requireDialog().findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                    sheet?.getGlobalVisibleRect(bounds)
                }
                bounds.top > 100
            }
            val now = SystemClock.uptimeMillis()
            touch(now, now, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.top * .6f)
            touch(now, now + 30, MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.top * .6f)
            instrumentation.waitForIdleSync()
        }

        val blank = openEditor()
        tapOutside(blank)
        waitUntil({ "Blank editor did not dismiss on an outside tap" }) { !blank.isAdded }

        val edited = openEditor()
        scenario.onActivity {
            ViewModelProvider(edited)[AddEventViewModel::class.java].apply {
                markEdited()
                saveState.value = AddEventViewModel.SaveState.SAVING
            }
        }
        tapOutside(edited)
        val title = app.getString(cn.limpu.hita.R.string.ade_discard_title)
        assertNull(findText(title))
        scenario.onActivity {
            assertTrue(edited.isAdded)
            ViewModelProvider(edited)[AddEventViewModel::class.java].saveState.value = AddEventViewModel.SaveState.EDITING
        }
        tapOutside(edited)
        waitUntil { findText(title) != null }
        tapText(app.getString(cn.limpu.hita.R.string.ade_keep_editing))
        waitUntil { findText(title) == null }
        scenario.onActivity { assertTrue(edited.isAdded) }
    }

    @Test fun settingsSheetScrollsItsContentBeforeCollapsing() = host { scenario ->
        val panel = FragmentTimetablePanel()
        lateinit var sheet: View
        lateinit var behavior: BottomSheetBehavior<*>
        scenario.onActivity { activity ->
            panel.showNow(activity.supportFragmentManager, "display-settings")
            val dialog = panel.requireDialog() as BottomSheetDialog
            sheet = requireNotNull(dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet))
            // Bound the viewport so the settings scroll on tall devices as well.
            sheet.layoutParams = sheet.layoutParams.apply {
                height = (activity.resources.displayMetrics.heightPixels * .68f).toInt()
            }
            behavior = dialog.behavior
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
        val bounds = Rect()
        waitUntil {
            behavior.state == BottomSheetBehavior.STATE_EXPANDED &&
                sheet.getGlobalVisibleRect(bounds) && findText("显示设置") != null
        }
        val top = sheet.top
        val x = bounds.left + bounds.width() * .07f
        val upper = bounds.top + bounds.height() * .26f
        val lower = bounds.top + bounds.height() * .76f
        drag(x, lower, x, upper)
        waitUntil({ "Settings content did not scroll" }) { findText("显示设置") == null }
        // A short downward pull away from the top must scroll the list, not the sheet.
        drag(x, upper, x, upper + bounds.height() * .06f)
        scenario.onActivity {
            assertEquals(BottomSheetBehavior.STATE_EXPANDED, behavior.state)
            assertEquals(top, sheet.top)
        }
        if (findText("显示设置") == null) drag(x, upper, x, lower)
        waitUntil { findText("显示设置") != null }
        drag(x, upper, x, lower)
        waitUntil({ "Sheet did not move down after the list returned to the top" }) {
            !sheet.isAttachedToWindow || sheet.top > top
        }
    }

    @Test fun cachedWeekRendersLateCardsAfterScrolling() = host { scenario ->
        val events = listOf(event("early", "Morning class", 8), event("late", "Late class", 22))
        val cacheKey = TimetableLocalCacheKey(DisplayScope.Single("test"), listOf("test"), "test")
        val cachedWeek = runBlocking { TimetableLocalWeeks(cacheKey, events).week(monday, zone) }
        val scroll = ScrollState(0)
        val atEnd = mutableStateOf(false)
        scenario.onActivity { activity ->
            render(activity) {
                LaunchedEffect(atEnd.value) {
                    scroll.scrollTo(if (atEnd.value) scroll.maxValue else 0)
                }
                TimetableWeekContent(
                    startDate = monday,
                    events = cachedWeek.events,
                    style = TimetableStyleSheet(cardHeight = 300),
                    scheduleStructure = schedule,
                    dateColor = Color.Black,
                    labelColor = Color.Black,
                    onEventClick = {},
                    onEventLongClick = null,
                    onAddClick = null,
                    displayTimeZone = zone,
                    scrollState = scroll,
                    cachedWeek = cachedWeek,
                )
            }
        }
        waitUntil { findText("Morning class") != null }
        assertNull(findText("Late class"))
        scenario.onActivity { atEnd.value = true }
        waitUntil { findText("Late class") != null }
        scenario.onActivity { atEnd.value = false }
        waitUntil { findText("Morning class") != null }
    }

    @Test fun readOnlyWeekHandlesRealCardTapAndSingleSwipeThenClearsOldConflictSheet() = host { scenario ->
        val week = mutableLongStateOf(monday)
        val clicks = AtomicInteger()
        val moves = AtomicInteger()
        val first = event("first", "可读课程", 8)
        val renderedEvent = mutableStateOf(first)
        val clickedName = AtomicReference<String>()
        lateinit var view: ComposeView
        scenario.onActivity { activity ->
            view = render(activity) {
                ReadOnlyTimetableWeek(week.longValue, if (week.longValue == monday) listOf(renderedEvent.value) else emptyList(), schedule,
                    onNextWeek = { moves.incrementAndGet(); week.longValue += 7 * 86_400_000L },
                    onPreviousWeek = { moves.decrementAndGet(); week.longValue -= 7 * 86_400_000L },
                    onEventClick = { clicks.incrementAndGet(); clickedName.set(it.name) }, displayTimeZone = zone)
            }
        }
        tapText("可读课程")
        waitUntil { clicks.get() == 1 }
        scenario.onActivity { renderedEvent.value = event("first", "刷新后课程", 8) }
        tapText("刷新后课程")
        waitUntil { clicks.get() == 2 }
        assertEquals("刷新后课程", clickedName.get())
        val bounds = Rect()
        scenario.onActivity { view.getGlobalVisibleRect(bounds) }
        swipe(bounds, left = true)
        waitUntil { moves.get() == 1 }
        SystemClock.sleep(350)
        assertEquals(1, moves.get())
        assertEquals(2, clicks.get())
        assertNull(findText("刷新后课程"))
        swipe(bounds, left = false)
        waitUntil { moves.get() == 0 && findText("刷新后课程") != null }
        assertEquals(monday, week.longValue)
        swipe(bounds, left = true)
        swipe(bounds, left = false)
        waitUntil { moves.get() == 0 && findText("刷新后课程") != null }
        assertEquals(2, clicks.get())

        // An actual conflict sheet must be invalidated synchronously on a week change.
        scenario.onActivity { activity ->
            week.longValue = monday
            render(activity) {
                ReadOnlyTimetableWeek(week.longValue,
                    if (week.longValue == monday) listOf(first, event("second", "冲突课程", 8)) else emptyList(),
                    schedule, displayTimeZone = zone)
            }
        }
        tapText("课程冲突")
        waitUntil { findText("冲突课程") != null }
        scenario.onActivity { week.longValue += 7 * 86_400_000L }
        waitUntil { findText("冲突课程") == null }
    }

    @Test fun denseWeekKeepsFollowingTheFingerAndCancelKeepsThePage() = host { scenario ->
        val week = mutableLongStateOf(monday)
        val cards = List(112) { index ->
            val day = index / 8
            event("dense-$index", "Course $index", 8 + index % 8).apply {
                from = Timestamp(from.time + day * 86_400_000L)
                to = Timestamp(to.time + day * 86_400_000L)
            }
        }
        val bounds = Rect()
        lateinit var view: ComposeView
        scenario.onActivity { activity ->
            view = render(activity) {
                val start = week.longValue
                val events = cards.filter { it.from.time >= start && it.from.time < start + 7 * 86_400_000L }
                ReadOnlyTimetableWeek(start, events, schedule,
                    onPreviousWeek = { week.longValue -= 7 * 86_400_000L },
                    onNextWeek = { week.longValue += 7 * 86_400_000L },
                    displayTimeZone = zone)
            }
        }
        waitUntil { findText("Course 32") != null }
        scenario.onActivity { assertTrue(view.getGlobalVisibleRect(bounds)) }
        val from = bounds.left + bounds.width() * .85f
        val y = bounds.top + bounds.height() * .4f
        fun cardX(): Float? = findText("Course 32")?.let { node ->
            Rect().also(node::getBoundsInScreen).exactCenterX()
        }
        val originalX = requireNotNull(cardX())
        val down = SystemClock.uptimeMillis()
        touch(down, down, MotionEvent.ACTION_DOWN, from, y)
        var progress = 0f
        fun dragTo(target: Float) {
            val first = progress
            repeat(6) { index ->
                SystemClock.sleep(16)
                progress = first + (target - first) * (index + 1) / 6
                touch(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, from - progress * bounds.width(), y)
            }
        }
        var currentX: Float? = originalX
        try {
            dragTo(.22f)
            waitUntil({ "First drag: card started at $originalX, last x=$currentX" }) {
                currentX = cardX()
                currentX?.let { originalX - it > bounds.width() * .1f } == true
            }
            val early = requireNotNull(currentX)
            dragTo(.42f)
            waitUntil({ "Second drag: card was at $early, last x=$currentX" }) {
                currentX = cardX()
                currentX?.let { early - it > bounds.width() * .12f } == true
            }
        } finally {
            touch(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, from - progress * bounds.width(), y)
        }
        waitUntil({ "After cancel: card started at $originalX, last x=$currentX" }) {
            currentX = cardX()
            currentX?.let { kotlin.math.abs(it - originalX) <= 2f } == true
        }
        assertEquals(monday, week.longValue)

        val reportFrames = InstrumentationRegistry.getArguments().getString("reportWeekFrames") == "true"
        val report = "dumpsys gfxinfo ${app.packageName}"
        if (reportFrames) instrumentation.uiAutomation.executeShellCommand("$report reset").use { }
        repeat(6) {
            swipe(bounds, left = true)
            swipe(bounds, left = false)
        }
        waitUntil { week.longValue == monday && findText("Course 32") != null }
        if (reportFrames) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.uiAutomation.executeShellCommand(report)
            ).bufferedReader().useLines { lines ->
                lines.filter { it.contains("Janky frames") || it.startsWith("Total frames rendered") ||
                    it.contains("percentile") || it.contains("Missed Vsync")
                }.forEach { println("Week frames: $it") }
            }
        }
    }

    @Test fun expandedWeekAcceptsFirstHorizontalSwipeAfterRepeatedVerticalEdgePulls() = host { scenario ->
        val week = mutableLongStateOf(monday)
        val vertical = AtomicReference<ScrollState>()
        val bounds = Rect()
        lateinit var view: ComposeView
        scenario.onActivity { activity ->
            view = render(activity) {
                TimetableWeekPager(
                    week = week.longValue,
                    onWeek = { _, next ->
                        week.longValue = next
                        true
                    },
                ) { date, scroll, _, canInteract ->
                    LaunchedEffect(scroll) { vertical.set(scroll) }
                    TimetableWeekContent(
                        startDate = date,
                        events = emptyList(),
                        style = TimetableStyleSheet(cardHeight = 300),
                        scheduleStructure = schedule,
                        dateColor = Color.Black,
                        labelColor = Color.Black,
                        onEventClick = {},
                        onEventLongClick = null,
                        onAddClick = { _, _ -> },
                        scrollState = scroll,
                        interactionsAllowed = canInteract,
                    )
                }
            }
        }
        waitUntil { (vertical.get()?.maxValue ?: 0) in 1 until Int.MAX_VALUE }
        scenario.onActivity { assertTrue(view.getGlobalVisibleRect(bounds)) }
        val scroll = vertical.get()
        val x = bounds.exactCenterX()
        val upper = bounds.top + bounds.height() * .35f
        val lower = bounds.top + bounds.height() * .75f

        // Do not wait for idle between lifting at an edge and starting the next gesture.
        repeat(3) { drag(x, upper, x, lower) }
        swipe(bounds, left = true)
        waitUntil({ "First left swipe after pulling at the top did not change weeks" }) {
            week.longValue == monday + WEEK_MILLS
        }
        assertEquals(0, scroll.value)

        runBlocking { scroll.scrollTo(scroll.maxValue) }
        repeat(3) { drag(x, lower, x, upper) }
        swipe(bounds, left = false)
        waitUntil({ "First right swipe after pulling at the bottom did not change weeks" }) {
            week.longValue == monday
        }
        assertEquals(scroll.maxValue, scroll.value)
    }

    @Test fun pagerDrawsFurtherWeeksWhileTheSelectionIsStillOnTheFirstWeek() = host { scenario ->
        val weekMillis = 7 * 86_400_000L
        val bounds = Rect()
        lateinit var view: ComposeView
        scenario.onActivity { activity ->
            view = render(activity) {
                TimetableWeekPager(
                    week = monday,
                    // Hold the model at the old selection to reproduce a second drag during settle.
                    onWeek = { _, _ -> false },
                ) { date, _, _, _ ->
                    Text("Pager week ${(date - monday) / weekMillis}")
                }
            }
        }
        waitUntil { findText("Pager week 0") != null }
        scenario.onActivity { assertTrue(view.getGlobalVisibleRect(bounds)) }
        swipe(bounds, left = true)
        waitUntil { findText("Pager week 1") != null }
        swipe(bounds, left = true)
        waitUntil { findText("Pager week 2") != null }
        swipe(bounds, left = false)
        waitUntil { findText("Pager week 1") != null }
    }

    @Test fun resumedWeekReadsNewDateAndManualBrowsingSurvivesRollover() = host { scenario ->
        val instant = AtomicReference(Instant.parse("2026-11-27T04:00:00Z"))
        val clock = object : Clock() {
            override fun getZone() = this@TimetableComponentInstrumentedTest.zone
            override fun withZone(zone: ZoneId): Clock = Clock.fixed(instant.get(), zone)
            override fun instant(): Instant = instant.get()
        }
        scenario.onActivity { activity ->
            val model = ViewModelProvider(activity)[TimetableViewModel::class.java]
            val november = mondayOf(instant.get().toEpochMilli())
            model.refreshCurrentWeek(november)
            assertEquals(november, model.currentPageStartDate.value)
            render(activity) {
                val day = rememberTimetableDay(zone, clock)
                androidx.compose.runtime.LaunchedEffect(day) {
                    model.refreshCurrentWeek(mondayOf(day.toInstant().toEpochMilli()))
                }
                Text(day.toLocalDate().toString())
            }
        }
        waitUntil { findText("2026-11-27") != null }
        scenario.moveToState(Lifecycle.State.CREATED)
        instant.set(Instant.parse("2026-12-04T04:00:00Z"))
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitUntil { findText("2026-12-04") != null }
        scenario.onActivity { activity ->
            val model = ViewModelProvider(activity)[TimetableViewModel::class.java]
            val december = mondayOf(instant.get().toEpochMilli())
            assertEquals(december, model.currentPageStartDate.value)
            val manual = december - 2 * 7 * 86_400_000L
            model.navigateToWeek(manual)
            model.refreshCurrentWeek(december + 7 * 86_400_000L)
            assertEquals(manual, model.currentPageStartDate.value)
        }
    }

    @Test fun friendDetailActuallyUsesSharedWeekAndOpensItsOccurrenceDetails() = host { scenario ->
        val snapshot = SharedTimetable("component-fixture", "朋友 fixture", ShareMode.FULL,
            SharedTerm("测试课表", "测试学期", monday, monday + 7 * 86_400_000L),
            listOf(SharedPeriod(480, 540)), listOf("朋友课程"),
            listOf(SharedOccurrence(monday + 8 * 3_600_000L, monday + 9 * 3_600_000L, 0, "fixture room")))
        val row = FriendTimetableEntity(snapshot.shareId, snapshot.nickname, null, snapshot.term.termName,
            snapshot.term.startMillis, snapshot.term.endMillis, "FULL", "", "", 0, 0)
        scenario.onActivity { activity -> render(activity) { FriendTimetableDetailScreen(FriendDetailState.Ready(row, snapshot)) {} } }
        tapText("朋友课程")
        waitUntil { findText("北京时间") != null }
        assertNotNull(findText("fixture room"))
        assertNotNull(findText("关闭"))
    }

    @Test fun coursePlanningPreviewActuallyUsesSharedWeekAndOpensItsEventDialog() = host { scenario ->
        scenario.onActivity { activity ->
            render(activity) {
                CoursePlanPreviewContent(
                    term = null,
                    selectedState = DataState(
                        listOf(ShenzhenCourseCatalogItem("planning", courseCode = "TEST", courseName = "规划课程",
                            meetings = listOf(ShenzhenCourseMeeting(listOf(1), 1, 1, 1, location = "planning room")),
                            source = ShenzhenCourseCatalogSource.AVAILABLE)),
                        DataState.STATE.SUCCESS
                    ),
                    startDateState = DataState(
                        Calendar.getInstance().apply { timeInMillis = monday },
                        DataState.STATE.SUCCESS
                    ),
                    scheduleState = DataState(schedule.toMutableList(), DataState.STATE.SUCCESS),
                    draft = null,
                    onBack = {},
                    onShowInTimetable = {},
                    onHideFromTimetable = {},
                    onClearDraft = {},
                    onRetryDependencies = {},
                )
            }
        }
        instrumentation.waitForIdleSync()
        tapText("规划课程")
        waitUntil { findText("地点：planning room") != null }
        assertNotNull(findText("完成"))
    }

    private fun host(block: (ActivityScenario<SubjectActivity>) -> Unit) {
        val db = AppDatabase.getDatabase(app)
        val table = Timetable().apply { name = "Timetable component host fixture" }
        // Real subject identity for the Hilt host; blank resource query avoids live HTTP.
        val subject = TermSubject().apply { timetableId = table.id; name = ""; code = null }
        try {
            db.timetableDao().saveTimetableSync(table)
            db.subjectDao().saveSubjectSync(subject)
            ActivityScenario.launch<SubjectActivity>(Intent(app, SubjectActivity::class.java).putExtra("subjectId", subject.id)).use(block)
        } finally {
            db.subjectDao().deleteSubjectsInIdsSync(listOf(subject.id))
            db.timetableDao().deleteTimetablesInIdsSync(listOf(table.id))
        }
    }

    private fun render(activity: SubjectActivity, content: @Composable () -> Unit): ComposeView = ComposeView(activity).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        activity.setContentView(this)
        setContent { HitaComposeTheme { content() } }
    }

    private fun event(id: String, name: String, hour: Int) = EventItem().apply {
        this.id = id; this.name = name; subjectId = id
        from = Timestamp(monday + hour * 3_600_000L); to = Timestamp(from.time + 45 * 60_000)
    }

    private fun period(a: Int, b: Int, c: Int, d: Int) = TimePeriodInDay(TimeInDay(a, b), TimeInDay(c, d))

    private fun findText(text: String): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isVisibleToUser && node.text?.toString()?.contains(text) == true) return node
            for (index in 0 until node.childCount) find(node.getChild(index))?.let { return it }
            return null
        }
        return find(instrumentation.uiAutomation.rootInActiveWindow)
    }

    private fun tapText(text: String) {
        waitUntil { findText(text) != null }
        val bounds = Rect().also { requireNotNull(findText(text)).getBoundsInScreen(it) }
        val now = SystemClock.uptimeMillis()
        touch(now, now, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY())
        touch(now, now + 30, MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.exactCenterY())
    }

    private fun swipe(bounds: Rect, left: Boolean) {
        val from = bounds.left + bounds.width() * if (left) .85f else .15f
        val to = bounds.left + bounds.width() * if (left) .15f else .85f
        val y = bounds.top + bounds.height() * .45f
        drag(from, y, to, y)
    }

    private fun drag(fromX: Float, fromY: Float, toX: Float, toY: Float) {
        val down = SystemClock.uptimeMillis()
        touch(down, down, MotionEvent.ACTION_DOWN, fromX, fromY)
        for (step in 1..12) {
            SystemClock.sleep(16)
            val fraction = step / 12f
            touch(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE,
                fromX + (toX - fromX) * fraction, fromY + (toY - fromY) * fraction)
        }
        touch(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, toX, toY)
    }

    private fun touch(down: Long, now: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, now, action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
    }

    private fun waitUntil(
        failureMessage: () -> String = { "Expected real timetable component state was not rendered" },
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            if (condition()) return
            SystemClock.sleep(25)
        }
        fail(failureMessage())
    }
}
