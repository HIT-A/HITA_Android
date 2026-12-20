package cn.limpu.hita.ui.main.timetable

import android.app.Application
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.os.Build
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.R
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.timetable.DisplayScope
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.WEEK_MILLS
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.repository.DisplayScopeResolver
import cn.limpu.hita.data.repository.EasSettingsRepository
import cn.limpu.hita.data.repository.today.TodayReadState
import cn.limpu.hita.ui.main.MainActivity
import cn.limpu.hita.ui.main.MainTab
import cn.limpu.hita.ui.main.MainViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.sql.Timestamp

/** Actual Main tab navigation mounts the production Fragment and its Hilt ViewModel. */
@RunWith(AndroidJUnit4::class)
class TimetableHostInstrumentedTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun mainTabDestroyViewClearsBatchAndOldCompositionBeforeViewRecreation() {
        val db = AppDatabase.getDatabase(app)
        val table = Timetable().apply {
            name = "Timetable lifecycle fixture"
            startTime = Timestamp(mondayOf(System.currentTimeMillis()))
            endTime = Timestamp(startTime.time + 7 * 86_400_000L)
        }
        val subject = TermSubject().apply { timetableId = table.id; name = "Lifecycle fixture" }
        val event = EventItem().apply {
            type = EventItem.TYPE.CLASS
            source = EventItem.SOURCE_MANUAL
            timetableId = table.id; subjectId = subject.id; name = subject.name
            from = Timestamp(table.startTime.time + 8 * 3_600_000L); to = Timestamp(from.time + 3_600_000)
        }
        val settings = EasSettingsRepository(app)
        val automaticImport = settings.isAutoReimportEnabled()
        settings.setAutoReimport(false)
        try {
            db.timetableDao().saveTimetableSync(table)
            db.subjectDao().saveSubjectSync(subject)
            db.eventItemDao().insertEventSync(event)
            ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { scenario ->
                isolateStartupPopups(scenario)
                tapTab(app.getString(R.string.title_timetable))
                lateinit var fragment: TimetableFragment
                lateinit var model: TimetableViewModel
                lateinit var oldView: ComposeView
                var owner = 0L
                waitUntil {
                    var mounted = false
                    scenario.onActivity { activity ->
                        val current = activity.supportFragmentManager.findFragmentByTag("main_tab_TIMETABLE") as? TimetableFragment
                        mounted = current?.view?.isAttachedToWindow == true
                    }
                    mounted
                }
                scenario.onActivity { activity ->
                    fragment = activity.supportFragmentManager.findFragmentByTag("main_tab_TIMETABLE") as TimetableFragment
                    model = ViewModelProvider(fragment)[TimetableViewModel::class.java]
                    oldView = fragment.requireView() as ComposeView
                    owner = TimetableFragment::class.java.getDeclaredField("viewOwner").apply { isAccessible = true }.get(fragment) as Long
                    assertTrue(oldView.hasComposition)
                    model.batches.request(owner, event, true, TimetableBatchScope.THIS)
                }
                runBlocking { withTimeout(10_000) { model.batches.state.first { it.session != null } } }
                scenario.onActivity { activity ->
                    val oldLifecycle = fragment.viewLifecycleOwner.lifecycle
                    activity.supportFragmentManager.beginTransaction().detach(fragment).commitNow()
                    assertEquals(Lifecycle.State.DESTROYED, oldLifecycle.currentState)
                    assertFalse(oldView.hasComposition)
                    assertFalse(model.batches.owns(owner))
                    assertNull(model.batches.state.value.session)
                    activity.supportFragmentManager.beginTransaction().attach(fragment).commitNow()
                    assertSame(model, ViewModelProvider(fragment)[TimetableViewModel::class.java])
                    assertNotSame(oldView, fragment.requireView())
                    model.batches.request(owner, event, true, TimetableBatchScope.THIS)
                    assertNull(model.batches.state.value.session)
                }
                // Full Activity reconstruction still resolves the external Main -> timetable entry point.
                scenario.recreate()
                isolateStartupPopups(scenario)
                waitUntil {
                    var mounted = false
                    scenario.onActivity { activity ->
                        mounted = activity.supportFragmentManager.fragments.count { it.tag == "main_tab_TIMETABLE" && it.view?.isAttachedToWindow == true } == 1
                    }
                    mounted
                }
            }
        } finally {
            settings.setAutoReimport(automaticImport)
            db.eventItemDao().deleteEventsInIdsSync(listOf(event.id))
            db.subjectDao().deleteSubjectsInIdsSync(listOf(subject.id))
            db.timetableDao().deleteTimetablesInIdsSync(listOf(table.id))
        }
    }

    @Test fun bottomFeaturesOwnsTheToggleAndTheHomeworkTabHasOneAddMenu() {
        val store = cn.limpu.hita.data.source.preference.OptionalTabStore(app)
        val original = store.features()
        store.setHomework(true)
        val tab = app.getString(R.string.title_homework)
        val actions = app.getString(R.string.homework_actions)
        val settings = cn.limpu.hita.ui.main.navigation.MoreFeaturesActivity::class.java
        fun toggle(scenario: ActivityScenario<MainActivity>) {
            scenario.onActivity { it.startActivity(Intent(it, settings)) }
            waitUntil { visibleBounds(app.getString(R.string.more_features_title)) != null }
            val before = store.features().homework
            tapTab(tab)
            waitUntil { store.features().homework != before }
            assertEquals(original.info, store.features().info)
            assertEquals(original.agent, store.features().agent)
            // 偏好先于设置页动画完成写入。待画面稳定后只点一次，保留真实触摸路径。
            instrumentation.uiAutomation.waitForIdle(200, 3_000)
            tapTab(app.getString(R.string.today_back))
            var stage = "等待主界面恢复"
            waitUntil("待办切换后未回到时间表", detail = { stage }) {
                if (scenario.state != Lifecycle.State.RESUMED) return@waitUntil false
                var focused = false
                var selected: MainTab? = null
                scenario.onActivity { activity ->
                    focused = activity.hasWindowFocus()
                    selected = ViewModelProvider(activity)[MainViewModel::class.java].state.value.navigation.selectedTab
                }
                stage = "焦点=$focused，选中页=$selected，等待分享按钮"
                focused && selected == MainTab.TIMETABLE &&
                    visibleBounds(app.getString(R.string.timetable_social_title)) != null
            }
        }
        try {
            ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { scenario ->
                isolateStartupPopups(scenario)
                tapTab(app.getString(R.string.title_timetable))
                waitUntil { visibleBounds(tab) != null && visibleBounds(app.getString(R.string.timetable_social_title)) != null }
                assertNull(visibleBounds("显示待办"))
                toggle(scenario)
                waitUntil { visibleBounds(tab) == null && visibleBounds(app.getString(R.string.timetable_social_title)) != null }
                toggle(scenario)
                waitUntil { visibleBounds(tab) != null }
                tapTab(tab)
                waitUntil { visibleBounds(actions) != null }
                assertNull(visibleBounds(app.getString(R.string.homework_external_services)))
                tapTab(actions)
                waitUntil { visibleBounds(app.getString(R.string.homework_add)) != null &&
                    visibleBounds(app.getString(R.string.homework_external_services)) != null }
            }
        } finally {
            store.setHomework(original.homework)
        }
    }

    @Test fun mainTimetableShowsBothWeeksDuringDragAndSupportsDateJumps() {
        val db = AppDatabase.getDatabase(app)
        val monday = mondayOf(System.currentTimeMillis())
        val table = Timetable().apply {
            name = "Swipe performance fixture"
            startTime = Timestamp(monday - 2 * WEEK_MILLS)
            endTime = Timestamp(monday + 13 * WEEK_MILLS)
        }
        val cards = ((-2..4).toList() + 12).flatMap { week ->
            (0 until 56).map { index ->
                val start = monday + week * WEEK_MILLS +
                    (index / 8) * 86_400_000L + (8 + index % 8) * 3_600_000L
                EventItem().apply {
                    type = EventItem.TYPE.OTHER
                    source = EventItem.SOURCE_MANUAL
                    timetableId = table.id
                    name = "W$week C$index"
                    from = Timestamp(start)
                    to = Timestamp(start + 45 * 60_000L)
                }
            }
        }
        val settings = EasSettingsRepository(app)
        val automatic = settings.isAutoReimportEnabled()
        settings.setAutoReimport(false)
        val resolver = DisplayScopeResolver(app)
        val preferences = app.getSharedPreferences("timetable_display_scope", Application.MODE_PRIVATE)
        val previousType = preferences.getString("display_scope_type", null)
        val previousId = preferences.getString("display_scope_id", null)
        try {
            db.timetableDao().saveTimetableSync(table)
            db.eventItemDao().saveEvents(cards)
            resolver.persistSelection(DisplayScope.Single(table.id))
            ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { scenario ->
                isolateStartupPopups(scenario)
                tapTab(app.getString(R.string.title_timetable))
                waitUntil { visibleBounds("W0 C32") != null }
                // 这张个人课表没有教务版本入口，仍应能找到手动刷新。
                waitUntil("Refresh hidden on personal timetable") {
                    visibleBounds(app.getString(R.string.timetable_check_action)) != null
                }
                val bounds = Rect()
                lateinit var fragment: TimetableFragment
                lateinit var model: TimetableViewModel
                val tag = "main_tab_TIMETABLE"
                scenario.onActivity { activity ->
                    fragment = activity.supportFragmentManager.findFragmentByTag(tag) as TimetableFragment
                    model = ViewModelProvider(fragment)[TimetableViewModel::class.java]
                    assertTrue(fragment.requireView().getGlobalVisibleRect(bounds))
                }
                fun awaitWeek(offset: Int, label: String) {
                    var current: Long? = null
                    try {
                        waitUntil("The timetable did not settle on week $offset ($label)") {
                            scenario.onActivity { current = model.currentPageStartDate.value }
                            current == monday + offset * WEEK_MILLS && visibleBounds(label) != null
                        }
                    } catch (error: AssertionError) {
                        val actual = current?.let { (it - monday) / WEEK_MILLS }
                        throw AssertionError("${error.message}; final week was $actual", error)
                    }
                }
                swipeWeek(bounds, true)
                awaitWeek(1, "W1 C0")
                swipeWeek(bounds, false)
                awaitWeek(0, "W0 C32")

                val reportFrames = InstrumentationRegistry.getArguments().getString("reportWeekFrames") == "true"
                if (reportFrames) graphicsReport(reset = true)
                repeat(4) {
                    swipeWeek(bounds, true)
                    awaitWeek(1, "W1 C0")
                    swipeWeek(bounds, false)
                    awaitWeek(0, "W0 C32")
                }
                if (reportFrames) {
                    graphicsReport().lineSequence().filter {
                        it.startsWith("Total frames rendered") || it.startsWith("Janky frames:") ||
                            it.startsWith("95th percentile:") || it.startsWith("50th percentile:")
                    }.forEach { println("Main week frames: $it") }
                }

                var showedBoth = false
                swipeWeek(bounds, true) {
                    instrumentation.waitForIdleSync()
                    showedBoth = visibleBounds("W0 C32") != null && visibleBounds("W1 C0") != null
                }
                awaitWeek(1, "W1 C0")
                swipeWeek(bounds, false) {
                    scenario.onActivity { fragment.navigateToWeek(monday + 3 * WEEK_MILLS) }
                    instrumentation.waitForIdleSync()
                }
                awaitWeek(3, "W3 C0")
                swipeWeek(bounds, false)
                awaitWeek(2, "W2 C0")
                assertTrue("The next week's courses should be visible before the finger lifts", showedBoth)

                scenario.onActivity { fragment.navigateToWeek(monday) }
                awaitWeek(0, "W0 C32")
                swipeWeek(bounds, true, rapid = true)
                swipeWeek(bounds, true, rapid = true) {
                    waitUntil("The second incoming week stayed blank during consecutive swipes") { visibleBounds("W2 C0") != null }
                }
                awaitWeek(2, "W2 C0")

                swipeWeek(bounds, false, rapid = true)
                swipeWeek(bounds, false, rapid = true) {
                    waitUntil("The second incoming week stayed blank while swiping back") { visibleBounds("W0 C32") != null }
                }
                awaitWeek(0, "W0 C32")

                swipeWeek(bounds, true, rapid = true)
                swipeWeek(bounds, false, rapid = true)
                awaitWeek(0, "W0 C32")

                lateinit var original: TimetableLocalWeeks
                scenario.onActivity {
                    original = (model.currentLocalEvents.value as TodayReadState.Ready).value
                    fragment.navigateToWeek(monday + 12 * WEEK_MILLS)
                }
                awaitWeek(12, "W12 C0")
                scenario.onActivity {
                    assertSame(original, (model.currentLocalEvents.value as TodayReadState.Ready).value)
                }

                val edited = cards.first { it.name == "W12 C0" }
                edited.name = "Edited locally"
                db.eventItemDao().updateEventSync(edited)
                awaitWeek(12, edited.name)
                scenario.onActivity {
                    assertNotSame(original, (model.currentLocalEvents.value as TodayReadState.Ready).value)
                }
                assertNull(visibleBounds("W12 C0"))
            }
        } finally {
            settings.setAutoReimport(automatic)
            db.eventItemDao().deleteEventsInIdsSync(cards.map { it.id })
            db.timetableDao().deleteTimetablesInIdsSync(listOf(table.id))
            preferences.edit().putString("display_scope_type", previousType)
                .putString("display_scope_id", previousId).apply()
        }
    }

    private fun graphicsReport(reset: Boolean = false): String {
        val command = "dumpsys gfxinfo ${app.packageName}" + if (reset) " reset" else ""
        return ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
    }

    private fun swipeWeek(bounds: Rect, left: Boolean, rapid: Boolean = false, beforeRelease: () -> Unit = {}) {
        val from = bounds.left + bounds.width() * if (left) .87f else .13f
        val distance = bounds.width() * (if (rapid) .74f else .55f) * (if (left) -1 else 1)
        val y = bounds.top + bounds.height() * .45f
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                .apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, !rapid)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, from)
        val steps = if (rapid) 6 else 12
        for (step in 1..steps) {
            SystemClock.sleep(if (rapid) 8L else 16L)
            send(MotionEvent.ACTION_MOVE, from + distance * step / steps)
        }
        beforeRelease()
        send(MotionEvent.ACTION_UP, from + distance)
    }

    private fun isolateStartupPopups(scenario: ActivityScenario<MainActivity>) {
        scenario.onActivity { activity ->
            // This test checks real tab navigation and Fragment lifecycle. Live notices
            // and update responses must not replace its active accessibility window.
            listOf("noticePresenter", "updatePresenter").forEach { name ->
                val field = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
                (field.get(activity) as AutoCloseable).close()
            }
            // close() prevents late responses; also dismiss an already-restored update.
            (activity.supportFragmentManager.findFragmentByTag("update") as? androidx.fragment.app.DialogFragment)
                ?.dismissNow()
        }
    }

    private fun tapTab(text: String) {
        var bounds: Rect? = null
        waitUntil { visibleBounds(text).also { bounds = it } != null }
        val target = requireNotNull(bounds)
        val now = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEachIndexed { index, action ->
            val event = MotionEvent.obtain(now, now + index * 30, action, target.exactCenterX(), target.exactCenterY(), 0)
                .apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
    }

    private fun visibleBounds(label: String): Rect? {
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        fun find(node: AccessibilityNodeInfo?): Rect? {
            if (node == null) return null
            val matches = node.text?.toString() == label || node.contentDescription?.toString() == label
            if (node.isVisibleToUser && matches) {
                val bounds = Rect().also(node::getBoundsInScreen)
                if (bounds.width() > 0) return bounds
            }
            for (index in 0 until node.childCount) find(node.getChild(index))?.let { return it }
            return null
        }
        return find(instrumentation.uiAutomation.rootInActiveWindow)
    }

    private fun waitUntil(
        message: String = "Main did not render its timetable tab",
        detail: (() -> String)? = null,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            if (condition()) return
            SystemClock.sleep(25)
        }
        fail(detail?.let { "$message (${it()})" } ?: message)
    }
}
