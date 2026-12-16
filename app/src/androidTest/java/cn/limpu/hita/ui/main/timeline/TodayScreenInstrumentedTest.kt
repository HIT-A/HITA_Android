package cn.limpu.hita.ui.main.timeline

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.R
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.source.preference.TodaySummaryStore
import cn.limpu.hita.data.source.preference.TodaySummaryStore.Card
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.main.homework.HomeworkActivity
import cn.limpu.hita.ui.main.homework.HomeworkViewModel
import java.sql.Timestamp
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class TodayScreenInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation
    private val base get() = instrumentation.targetContext
    private val window = TodayDateWindow.from(Instant.parse("2026-11-17T04:00:00Z"), ZoneId.of("Asia/Shanghai"))
    private val now = window.start + 12 * 3_600_000L
    private fun event(id: String, start: Long, end: Long) = EventItem().apply {
        this.id = id; name = id; place = "Fixture location"; from = Timestamp(start); to = Timestamp(end)
    }
    private fun state(events: List<EventItem>, at: Long = now): TodayUiState {
        val agenda = TodayProjection.project(window, events, at)
        return TodayUiState(at, window, scopeKey = "fixture", scopeName = "Fixture timetable",
            status = TodayPageStatus.READY, agenda = agenda)
    }
    @Test fun defaultGroupExpansionKeepsEndedTimesAndExactEventActionAcrossRecreation() {
        val events = listOf(event("Fixture ended", now - 120_000, now - 60_000),
            event("Fixture next A", now + 60_000, now + 120_000),
            event("Fixture next B", now + 60_000, now + 120_000))
        val rendered = mutableStateOf(state(events))
        var action: TodayAction? = null
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            fun show() { scenario.onActivity { activity -> activity.setContentView(ComposeView(activity).apply {
                id = android.R.id.content
                setContent { HitaComposeTheme { TodayScreen(rendered.value, { action = it }) } }
            }) } }
            show()
            awaitText("Fixture next A"); awaitText("Fixture next B")
            assertFalse(hasText("Fixture ended"))
            clickText(base.getString(R.string.today_ended_count, 1))
            awaitText("Fixture ended")
            awaitText("11:58–11:59")
            clickText("Fixture ended")
            assertEquals(TodayAction.OpenEvent(events.first().id), action)
            scenario.onActivity { rendered.value = rendered.value.copy(now = now + 1000) }
            awaitText(base.getString(R.string.today_collapse))
            scenario.recreate(); show()
            awaitText(base.getString(R.string.today_collapse))
        }
    }
    @Test fun noTargetAndFailedReadExposeTheirOwnActions() {
        val rendered = mutableStateOf(TodayUiState(now, window, status = TodayPageStatus.NO_TARGET))
        var action: TodayAction? = null
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContentView(ComposeView(activity).apply {
                setContent { HitaComposeTheme { TodayScreen(rendered.value, { action = it }) } }
            }) }
            clickText(base.getString(R.string.today_choose)); assertEquals(TodayAction.SelectTimetable, action)
            clickText(base.getString(R.string.today_import)); assertEquals(TodayAction.ImportTimetable, action)
            scenario.onActivity { rendered.value = rendered.value.copy(status = TodayPageStatus.FAILED) }
            clickText(base.getString(R.string.today_retry)); assertEquals(TodayAction.Retry(TodayRetrySource.AGENDA), action)
            assertFalse(hasText(base.getString(R.string.today_empty)))
        }
    }
    @Test fun longTitlesWrapAtLargeFontAndNarrowWidth() {
        val title = "Fixture long title " + "课程名称需要完整换行".repeat(8)
        val rendered = state(listOf(event(title, now + 1000, now + 60000)))
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContentView(ComposeView(activity).apply {
                setContent { HitaComposeTheme {
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, 1.6f)) {
                        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(320.dp)) {
                            TodayScreen(rendered, {})
                        }
                    }
                } }
            }) }
            awaitText(title)
            awaitText("12:00–12:01")
            awaitText("Fixture location")
        }
    }

    @Test fun standaloneHomeworkHostReusesFragmentAndIsInternal() {
        val component = android.content.ComponentName(base, HomeworkActivity::class.java)
        @Suppress("DEPRECATION")
        assertFalse(base.packageManager.getActivityInfo(component, 0).exported)
        ActivityScenario.launch(HomeworkActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.supportFragmentManager.executePendingTransactions()
                assertTrue(activity.supportFragmentManager.findFragmentById(R.id.today_homework_container)
                    is cn.limpu.hita.ui.main.homework.HomeworkFragment)
            }
            awaitText(base.getString(R.string.title_homework))
        }
    }

    @Test fun standaloneHomeworkShowsFutureTasksAndKeepsEditorAcrossRecreation() {
        val title = "future-" + java.util.UUID.randomUUID()
        val tomorrow = java.time.LocalDate.now().plusDays(1).toString()
        val deadline = base.getString(R.string.homework_planned_date, tomorrow)
        val noDeadline = base.getString(R.string.homework_no_deadline)
        ActivityScenario.launch(HomeworkActivity::class.java).use { scenario ->
            val ready = CountDownLatch(1)
            lateinit var model: HomeworkViewModel
            scenario.onActivity { activity ->
                activity.supportFragmentManager.executePendingTransactions()
                val fragment = checkNotNull(activity.supportFragmentManager.findFragmentById(R.id.today_homework_container))
                model = ViewModelProvider(fragment)[HomeworkViewModel::class.java]
                // Wait for the initial disk read before sending the first edit.
                model.busy.observe(activity) { if (!it) ready.countDown() }
            }
            assertTrue("Homework model is ready", ready.await(10, TimeUnit.SECONDS))
            val saved = CountDownLatch(1)
            scenario.onActivity { model.save(null, title, tomorrow, onSaved = saved::countDown) }
            try {
                assertTrue("Tomorrow's task was saved", saved.await(10, TimeUnit.SECONDS))
                awaitText(title)
                clickText(title, matchDescription = false)
                awaitText(deadline)
                clickText(base.getString(R.string.homework_no_due_date))
                awaitText(noDeadline)
                scenario.recreate()
                awaitText(noDeadline)
                clickText(base.getString(R.string.homework_cancel))
                clickText(base.getString(R.string.homework_discard))
                clickText(title, matchDescription = false)
                awaitText(deadline)
            } finally {
                val deleted = CountDownLatch(1)
                scenario.onActivity {
                    val task = model.state.value?.items?.singleOrNull { it.title == title }
                    if (task != null) model.delete(task.id, onDeleted = deleted::countDown) else deleted.countDown()
                }
                assertTrue("Future homework fixture was cleaned up", deleted.await(10, TimeUnit.SECONDS))
            }
        }
    }

    @Test fun summaryArrowsCollapseIndependentlyAndSurviveRecreationWithoutOpeningDetails() {
        val store = TodaySummaryStore(base)
        val previous = Card.entries.associateWith(store::collapsed)
        val rendered = state(emptyList()).copy(
            exams = TodayExamSummary(emptyList(), emptyList(), emptyList(), emptyList(), 0),
            homework = TodayHomeworkSummary(
                TodayHomeworkSourceSummary(TodayHomeworkSource.LOCAL, TodaySourceStatus.READY, dueToday = 0, overdue = 0),
                TodayHomeworkSourceSummary(TodayHomeworkSource.GRADER, TodaySourceStatus.DISCONNECTED),
            ),
        )
        val exams = base.getString(R.string.today_exam_card)
        val homework = base.getString(R.string.today_homework_card)
        val examBody = base.getString(R.string.today_exam_none)
        val homeworkBody = base.getString(R.string.today_homework_none)
        fun collapse(label: String) = base.getString(R.string.today_summary_collapse, label)
        fun expand(label: String) = base.getString(R.string.today_summary_expand, label)
        var action: TodayAction? = null
        try {
            Card.entries.forEach { store.setCollapsed(it, false) }
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                fun show() = scenario.onActivity { activity ->
                    activity.setContentView(ComposeView(activity).apply {
                        setContent { HitaComposeTheme { TodayScreen(rendered, { action = it }) } }
                    })
                }
                show()
                awaitText(examBody)
                awaitText(homeworkBody)
                clickText(collapse(exams))
                awaitText(expand(exams))
                assertFalse(hasText(examBody))
                awaitText(homeworkBody)
                assertTrue(store.collapsed(Card.EXAMS))
                assertFalse(store.collapsed(Card.HOMEWORK))
                clickText(collapse(homework))
                awaitText(expand(homework))
                assertFalse(hasText(homeworkBody))
                assertNull(action)
                scenario.recreate()
                show()
                awaitText(expand(exams))
                awaitText(expand(homework))
                clickText(expand(exams))
                awaitText(examBody)
                assertFalse(hasText(homeworkBody))
                clickText(homework)
                assertEquals(TodayAction.OpenHomework(TodayHomeworkSource.LOCAL), action)
                clickText(expand(homework))
                awaitText(homeworkBody)
                assertFalse(store.collapsed(Card.HOMEWORK))
            }
        } finally {
            previous.forEach { (card, old) -> store.setCollapsed(card, old) }
        }
    }

    @Test fun summariesUseTheExistingHomeworkRouteAndShowPendingItems() {
        val local = TodayHomeworkSourceSummary(TodayHomeworkSource.LOCAL, TodaySourceStatus.READY, dueToday = 1, overdue = 0,
            pending = listOf(TodayHomeworkDeadline(TodayHomeworkSource.LOCAL, null, "fixture-home", "实验报告", "计算机", now + 3_600_000)))
        val grader = TodayHomeworkSourceSummary(TodayHomeworkSource.GRADER, TodaySourceStatus.DISCONNECTED)
        val rendered = mutableStateOf(state(emptyList()).copy(homework = TodayHomeworkSummary(local, grader)))
        var action: TodayAction? = null
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContentView(ComposeView(activity).apply {
                setContent { HitaComposeTheme { TodayScreen(rendered.value, { action = it }) } }
            }) }
            clickText(base.getString(R.string.today_homework_local_short))
            assertEquals(TodayAction.OpenHomework(TodayHomeworkSource.LOCAL), action)
            scenario.onActivity { rendered.value = rendered.value.copy(homework = TodayHomeworkSummary(local,
                grader.copy(status = TodaySourceStatus.READY, dueToday = 1, overdue = 0))) }
            awaitText("13:00 实验报告")
            assertFalse(hasText(base.getString(R.string.today_source_status, "Grader", base.getString(R.string.today_disconnected))))
        }
    }

    @Test fun examCardListsUpcomingExamsWithoutCountsOrPlace() {
        fun exam(id: String, start: String, end: String) = event(id,
            Instant.parse(start).toEpochMilli(), Instant.parse(end).toEpochMilli()).apply {
            type = EventItem.TYPE.EXAM; timetableId = "fixture"; place = "A101"
        }
        val records = listOf(exam("Finished exam", "2026-10-31T06:00:00Z", "2026-10-31T07:00:00Z"),
            exam("Future exam", "2026-12-06T11:00:00Z", "2026-12-06T13:00:00Z"))
        val rendered = state(records).copy(memberIds = listOf("fixture"),
            exams = TodayExamProjection.project(window, now, records, setOf("fixture"),
                cn.limpu.hita.data.repository.ExamReadSnapshot(), null, 0),
            homework = TodayHomeworkSummary(
                TodayHomeworkSourceSummary(TodayHomeworkSource.LOCAL, TodaySourceStatus.READY, dueToday = 0, overdue = 0),
                TodayHomeworkSourceSummary(TodayHomeworkSource.GRADER, TodaySourceStatus.DISCONNECTED)))
        var action: TodayAction? = null
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContentView(ComposeView(activity).apply {
                setContent { HitaComposeTheme { TodayScreen(rendered, { action = it }) } }
            }) }
            awaitText(base.getString(R.string.today_exam_card))
            awaitText("12-06 19:00 Future exam A101")
            assertFalse(hasText(base.getString(R.string.today_exam_none)))
            awaitText(base.getString(R.string.today_exam_card))
            clickText(base.getString(R.string.today_exam_card))
            assertEquals(TodayAction.OpenExams, action)
        }
    }

    @Test fun approvedDesignDayAndEveningRenderWithSourceSummaries() {
        val course = event("概率论与数理统计", now + 12 * 60_000, now + 107 * 60_000).apply {
            fromNumber = 3; lastNumber = 4; place = "T3201"; teacher = "张老师"
        }
        val exam = event("高等数学", now + 2 * 3_600_000, now + 4 * 3_600_000).apply {
            type = EventItem.TYPE.EXAM; place = "正心201"
        }
        val events = listOf(course, exam)
        val homework = TodayHomeworkSummary(
            TodayHomeworkSourceSummary(TodayHomeworkSource.LOCAL, TodaySourceStatus.READY, dueToday = 1, overdue = 0),
            TodayHomeworkSourceSummary(TodayHomeworkSource.GRADER, TodaySourceStatus.READY, accountId = "fixture", dueToday = 1, overdue = 1))
        val exams = TodayExamSummary(listOf(TodayExamEntry(exam.id, TodayExamSource.IMPORTED, exam.name, exam.place,
            exam.from.time, exam.to.time, "fixture")), emptyList(), emptyList(), emptyList(), 1)
        val rendered = mutableStateOf(state(events).copy(homework = homework, exams = exams))
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContentView(ComposeView(activity).apply {
                setContent { HitaComposeTheme {
                    androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background.copy(alpha = 1f)) {
                        TodayScreen(rendered.value, {})
                    }
                } }
            }) }
            awaitText("概率论与数理统计")
            awaitText(base.getString(R.string.today_homework_card))
            fun capture(name: String) {
                instrumentation.waitForIdleSync()
                val bitmap = requireNotNull(automation.takeScreenshot())
                base.cacheDir.resolve(name).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            capture("today-visual-day.png")
            scenario.onActivity { rendered.value = state(events, window.preparationStart).copy(homework = homework,
                exams = exams.copy(remaining = emptyList(), ended = exams.remaining)) }
            awaitText(base.getString(R.string.today_finished_count, 2))
            capture("today-visual-evening.png")
        }
    }

    @Test fun todayHomeworkVisibilityKeepsExamsAndCourseDetails() {
        val course = event("Course with time only", now + 60_000, now + 120_000).apply { type = EventItem.TYPE.CLASS }
        val rendered = state(listOf(course))
        val showHomework = mutableStateOf(true)
        val homeworkLabel = base.getString(R.string.today_homework_card)
        val examLabel = base.getString(R.string.today_exam_card)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContentView(ComposeView(activity).apply {
                setContent { HitaComposeTheme { TodayScreen(rendered, {}, showHomework = showHomework.value) } }
            }) }
            awaitText(homeworkLabel)
            scenario.onActivity { showHomework.value = false }
            awaitText(examLabel)
            assertFalse(hasText(homeworkLabel))
            awaitText("12:01–12:02")
            awaitText(base.getString(R.string.today_periods_unknown))
            scenario.onActivity { showHomework.value = true }
            awaitText(homeworkLabel)
        }
    }

    private fun freshRoot(): AccessibilityNodeInfo? {
        instrumentation.waitForIdleSync()
        // Compose updates virtual nodes asynchronously; cached enabled/text values can
        // still describe the empty input after ACTION_SET_TEXT has already succeeded.
        if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
        return automation.rootInActiveWindow
    }

    private fun hasText(text: String): Boolean =
        freshRoot()?.findAccessibilityNodeInfosByText(text)?.any {
            it.isVisibleToUser && it.text?.toString() == text
        } == true

    private fun awaitText(text: String) = awaitNode("text: $text", scroll = true) {
        it.isVisibleToUser && (it.text?.toString() == text || it.contentDescription?.toString() == text)
    }

    private fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        return target?.takeIf { it.isEnabled }
    }

    private fun clickText(text: String, matchDescription: Boolean = true) {
        val node = awaitNode("enabled click target: $text", scroll = true) { candidate ->
            candidate.isVisibleToUser &&
                (candidate.text?.toString() == text ||
                    (matchDescription && candidate.contentDescription?.toString() == text)) &&
                clickableAncestor(candidate) != null
        }
        // Finding a node must not click it: polling used to conflate missing, disabled
        // and rejected actions, and could retry an action without reporting which failed.
        val target = requireNotNull(clickableAncestor(node))
        assertTrue("Accessibility click was rejected: $text", target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }

    private fun describeTree(node: AccessibilityNodeInfo?, depth: Int = 0): String {
        if (node == null) return "<no active window>"
        return buildString {
            append("  ".repeat(depth))
            append("${node.className} text=${node.text} description=${node.contentDescription}")
            append(" visible=${node.isVisibleToUser} enabled=${node.isEnabled} clickable=${node.isClickable}\n")
            for (index in 0 until node.childCount) append(describeTree(node.getChild(index), depth + 1))
        }
    }

    private fun awaitNode(
        description: String = "homework control",
        scroll: Boolean = false,
        matches: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo {
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (matches(node)) return node
            for (index in 0 until node.childCount) find(node.getChild(index))?.let { return it }
            return null
        }
        fun verticalList(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isScrollable && node.actionList.any {
                it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id ||
                    it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
            }) return node
            for (index in 0 until node.childCount) verticalList(node.getChild(index))?.let { return it }
            return null
        }
        val deadline = System.nanoTime() + 10_000_000_000L
        var nextScroll = System.nanoTime() + 350_000_000L
        var forward = true
        while (System.nanoTime() < deadline) {
            val root = freshRoot()
            find(root)?.let { return it }
            if (scroll && System.nanoTime() >= nextScroll) {
                // LazyColumn items can be outside the viewport on CI's 320 x 640 emulator.
                // Scroll only vertically so looking for an item cannot change the selected day.
                verticalList(root)?.let { list ->
                    val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    if (!list.performAction(action)) forward = !forward
                }
                nextScroll = System.nanoTime() + 350_000_000L
            }
            Thread.sleep(50)
        }
        throw AssertionError("Timed out waiting for $description\n${describeTree(freshRoot())}")
    }
}
