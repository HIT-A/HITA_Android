package cn.limpu.hita.ui.main.timetable

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.*
import cn.limpu.hita.ui.design.HitaComposeTheme
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimetableChangePromptInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context = instrumentation.targetContext

    private fun change(place: String): PendingCourseUpdate {
        val old = MergeLesson("操作系统", "A101", "教师", 1788105600000L, 1788109200000L, 1, 2, 1)
        val next = old.copy(place = place)
        val local = MergeCourse("subject", old.name, "CS", listOf(old))
        val row = PendingChangeRow("place-$place", "CS", old.name, PendingChangeKind.LESSON_DETAILS,
            "slot", 1, 1, 2, old.place, place, old, next)
        return PendingCourseUpdate("term", "table", "CS", "subject", old.name, false, local,
            local.copy(lessons = listOf(next)), listOf(row), "owner")
    }

    private fun repeatedMove(): PendingCourseUpdate {
        fun at(day: Int, hour: Int, minute: Int) = LocalDateTime.of(2026, 12, day, hour, minute)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val old = MergeLesson("离散数学", "A212", "周老师", at(23, 16, 0), at(23, 17, 45), 7, 2, 17)
        val next = old.copy(place = "B303", teacher = "李老师", fromMillis = at(25, 18, 45),
            toMillis = at(25, 20, 30), fromNumber = 9)
        val source = next.copy(place = old.place, teacher = old.teacher)
        val course = MergeCourse("math", old.name, "MA", listOf(source))
        val row = PendingChangeRow("again", "MA", old.name, PendingChangeKind.LESSON_MOVED,
            "0", 0, 9, 2, "", "", old, next, sourceBeforeLesson = source)
        return PendingCourseUpdate("term", "table", "MA", "math", old.name, false, course,
            course.copy(lessons = listOf(next)), listOf(row), "owner")
    }

    private fun find(text: String) = requireNotNull(device.wait(Until.findObject(By.text(text)), 5_000)) {
        "未找到 $text"
    }

    private fun withDialog(
        updates: List<PendingCourseUpdate>, dark: Boolean = false, action: () -> Unit,
    ): Pair<Set<String>, Set<String>>? {
        var result: Pair<Set<String>, Set<String>>? = null
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        HitaComposeTheme(darkTheme = dark) {
                            var open by androidx.compose.runtime.remember { mutableStateOf(true) }
                            if (open) SourceOccurrenceChangesDialog(updates, { open = false },
                                { adopted, ignored -> result = adopted to ignored })
                        }
                    }
                })
            }
            action()
            assertTrue(device.wait(Until.gone(By.text(context.getString(R.string.timetable_change_dialog_title))), 5_000))
        }
        return result
    }

    @Test fun repeatedMoveShowsBothSchedulesAndRequiresAnExplicitDecision() {
        for (dark in listOf(false, true)) {
            val result = withDialog(listOf(repeatedMove()), dark) {
                assertTrue(find("原安排").visibleCenter.x < find("新安排").visibleCenter.x)
                listOf("12 月 23 日", "12 月 25 日", "周三", "周五", "16:00–17:45", "18:45–20:30",
                    "A212", "B303", "周老师", "李老师").forEach { find(it) }
                if (InstrumentationRegistry.getArguments().getString("timetableScreenshot") == "true") {
                    val theme = if (dark) "dark" else "light"
                    device.waitForIdle()
                    assertTrue(device.takeScreenshot(File(context.cacheDir, "occurrence-$theme.png")))
                }
                find(if (dark) "保留原安排" else "接受调课").click()
            }
            if (dark) assertEquals(emptySet<String>() to setOf("again"), result)
            else assertEquals(setOf("again") to emptySet<String>(), result)
        }
    }

    @Test fun untouchedProtectedChangesStayPendingWhenAnotherLessonIsAccepted() {
        val repeated = repeatedMove()
        val clash = change("D404").copy(localChanged = true)
        val result = withDialog(listOf(repeated, clash, change("B202"))) {
            find("请选择要处理的课次")
            find("接受 1 项").click()
            find("确认应用 1 项变更").click()
        }
        assertEquals(setOf("place-B202") to emptySet<String>(), result)
    }

    private fun weeklyRooms(count: Int = 8): PendingCourseUpdate {
        val update = change("B202")
        val original = update.rows.single()
        fun MergeLesson.atWeek(index: Int): MergeLesson {
            val start = LocalDateTime.of(2026, 10, 26, 16, 0).plusWeeks(index.toLong())
            val zone = ZoneId.systemDefault()
            return copy(teacher = "陈老师", fromMillis = start.atZone(zone).toInstant().toEpochMilli(),
                toMillis = start.plusMinutes(105).atZone(zone).toInstant().toEpochMilli(), weekOfTerm = index + 9)
        }
        return update.copy(rows = List(count) { index ->
            original.copy(fingerprint = "room-$index", beforeLesson = original.beforeLesson!!.atWeek(index),
                afterLesson = original.afterLesson!!.atWeek(index))
        })
    }

    private fun semester62(allProtected: Boolean): List<PendingCourseUpdate> =
        listOf(16, 12, 12, 10, 6, 6).mapIndexed { index, count ->
            val update = weeklyRooms(count)
            val key = "course-$index"
            update.copy(name = "课程${index + 1}", courseKey = key, subjectId = key, localChanged = true,
                rows = update.rows.mapIndexed { week, row ->
                    row.copy(fingerprint = "$key-${row.fingerprint}", courseKey = key,
                        localConflict = allProtected || week == count - 1)
                })
        }

    @Test fun protectedSemesterRequiresConfirmationToSelectKeepAndAgainToSubmit() {
        val updates = semester62(allProtected = true)
        val result = withDialog(updates) {
            find("6 门课程 · 62 个课次")
            capture("semester62-protected")
            assertFalse(device.hasObject(By.text("全部接受")))
            find("全部保留").click()
            find("取消").click()
            find("请选择要处理的课次")
            find("全部保留").click()
            find("确认保留").click()
            find("确认应用 62 项变更").click()
        }
        assertEquals(emptySet<String>() to updates.flatMap { it.rows }.map { it.fingerprint }.toSet(), result)
    }

    @Test fun courseActionsAndGlobalActionsExcludeEachHandEditedLesson() {
        val updates = semester62(allProtected = false)
        val result = withDialog(updates) {
            capture("semester62-mixed")
            find("课程1").click()
            find("本课保留 15 项").click()
            find("确认应用 15 项变更")
            find("清空选择").click()
            find("接受 56 项").click()
            find("确认应用 56 项变更").click()
        }
        assertEquals(updates.flatMap { it.rows.dropLast(1) }.map { it.fingerprint }.toSet() to emptySet<String>(), result)
    }

    @Test fun editedLessonShowsSourceMetadataAndCannotBeAdopted() {
        val update = change("A101")
        val row = update.rows.single()
        val changed = row.copy(localConflict = true, unmatchedLocal = true,
            afterLesson = requireNotNull(row.afterLesson).copy(name = "系统原理", weekOfTerm = 2, fromNumber = 9))
        val result = withDialog(listOf(update.copy(rows = listOf(changed)))) {
            listOf("上次教务", "操作系统", "系统原理", "第 1 周", "第 2 周", "第1-2节", "第9-10节").forEach { find(it) }
            find("接受调课").click()
            find("保留本地").click()
        }
        assertEquals(emptySet<String>() to setOf(row.fingerprint), result)
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("timetableScreenshot") == "true") {
            device.waitForIdle()
            assertTrue(device.takeScreenshot(File(context.cacheDir, "occurrence-$name.png")))
        }
    }

    @Test fun multiCourseReviewIsExplicitAndKeepsIndividualDecisions() {
        val lab = change("C405").let { update ->
            update.copy(name = "计算机组成原理", courseKey = "LAB", subjectId = "lab",
                rows = update.rows.map { it.copy(name = "计算机组成原理", courseKey = "LAB") })
        }
        for (dark in listOf(false, true)) {
            val result = withDialog(listOf(repeatedMove(), weeklyRooms(), lab), dark) {
                find("3 门课程 · 10 个课次")
                find("请选择要处理的课次")
                find("保留 9 项").click()
                find("确认应用 9 项变更")
                find("清空选择").click()
                find("请选择要处理的课次")
                find("接受 9 项").click()
                find("确认应用 9 项变更")
                if (!dark) capture("group-overview")
                find("操作系统").click()
                find("第 9–16 周")
                capture(if (dark) "group-dark" else "group-light")
                find("操作系统").click()
                find("离散数学").click()
                find("保留原安排").click()
                find("确认应用 10 项变更")
                find("接受 9 项").click()
                find("确认应用 10 项变更").click()
            }
            assertEquals((0..7).map { "room-$it" }.toSet() + "place-C405" to setOf("again"), result)
        }
    }

    @Test fun groupSelectionCanBeOverriddenOneLessonAtATime() {
        val result = withDialog(listOf(weeklyRooms())) {
            find("第 9–16 周")
            find("接受调课").click()
            find("确认应用 8 项变更")
            find("逐次选择").click()
            find("收起明细")
            // 使用逐周选择的无障碍标识，滚动到最后一周。
            val last = By.desc("操作系统，第 16 周，稍后")
            val height = device.displayHeight
            for (attempt in 1..5) {
                device.waitForIdle()
                if ((device.findObject(last)?.visibleBounds?.height() ?: 0) >= 40) break
                val x = device.displayWidth / 2
                device.swipe(x, height * 7 / 10, x, height / 4, 32)
            }
            device.waitForIdle()
            // 列表滚动后，UiAutomator 可能仍持有上一帧的按钮位置和计数。
            if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
            requireNotNull(device.wait(Until.findObject(last), 5_000)).click()
            instrumentation.waitForIdleSync()
            device.waitForIdle()
            if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
            val submit = find("确认应用 7 项变更")
            capture("group-details")
            submit.click()
        }
        assertEquals((0..6).map { "room-$it" }.toSet() to emptySet<String>(), result)
    }

    @Test fun closeLeavesRepeatedOfferUndecided() {
        assertNull(withDialog(listOf(repeatedMove())) { find("关闭").click() })
    }

    @Test fun uncheckedLessonSurvivesPauseAndRefreshAndANewBatchRemainsAccessible() {
        val original = change("B202")
        val other = repeatedMove()
        var state by mutableStateOf(TimetableChangeState(pendingUpdates = listOf(original, other)))
        var active by mutableStateOf(true)
        val shown = AtomicInteger()
        val ignoredRows = AtomicInteger()
        val title = By.text(context.getString(R.string.timetable_change_dialog_title))
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        HitaComposeTheme {
                            TimetableChangePrompt(state, active, requested = false, onShown = { keys ->
                                shown.incrementAndGet()
                                state = state.copy(shownPromptKeys = state.shownPromptKeys + keys)
                            }, onClose = {}, onAdoptCourse = {}, onDismissCourse = {},
                                onAdoptBatch = {}, onDismissBatch = {}, onConfirmPending = { adopted, ignored ->
                                    if (adopted.isEmpty()) ignoredRows.set(ignored.size)
                                })
                        }
                    }
                })
            }
            find("保留原安排").click()
            device.waitForIdle()
            scenario.onActivity { active = false }
            assertTrue(device.wait(Until.gone(title), 5_000))
            scenario.onActivity {
                state = state.copy(pendingUpdates = listOf(original.copy(
                    incoming = original.incoming.copy(subjectId = "refetched")), other))
                active = true
            }
            find("确认应用 1 项变更").click()
            assertTrue(device.wait(Until.gone(title), 5_000))
            assertEquals(1, shown.get())
            assertEquals(1, ignoredRows.get())

            // 模拟另一张表整批异常。第一张表的已读课次仍未处理。
            scenario.onActivity {
                state = state.copy(heldBatch = TimetableHeldBatch(1L, "term", "other", "第二张课表",
                    "code", 1L, emptyList(), 4, 1, 0, listOf(original.incoming), ownerKey = "owner"))
            }
            assertTrue(device.wait(Until.hasObject(By.text("第二张课表")), 5_000))
            assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.timetable_change_batch_keep))), 5_000))
            assertEquals(2, shown.get())
        }
    }

    @Test fun withdrawnChoiceCannotReturnAfterRefreshWhileTabIsInactive() {
        val both = weeklyRooms(2)
        var state by mutableStateOf(TimetableChangeState(pendingUpdates = listOf(both)))
        var active by mutableStateOf(true)
        var result: Pair<Set<String>, Set<String>>? = null
        val title = By.text(context.getString(R.string.timetable_change_dialog_title))
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        HitaComposeTheme {
                            TimetableChangePrompt(state, active, requested = false, onShown = {}, onClose = {},
                                onAdoptCourse = {}, onDismissCourse = {}, onAdoptBatch = {}, onDismissBatch = {},
                                onConfirmPending = { adopted, kept -> result = adopted to kept })
                        }
                    }
                })
            }
            find("全部接受").click()
            find("确认应用 2 项变更")
            scenario.onActivity { active = false }
            assertTrue(device.wait(Until.gone(title), 5_000))
            // 在其他页面停留时，教务撤回第一周的改动。等待底栏确认已经收到这一轮刷新。
            scenario.onActivity {
                state = state.copy(pendingUpdates = listOf(both.copy(rows = both.rows.drop(1))))
            }
            find(context.getString(R.string.timetable_source_changes,
                context.getString(R.string.timetable_diff_details_count, 1)))
            scenario.onActivity {
                state = state.copy(pendingUpdates = listOf(both))
                active = true
            }
            find("确认应用 1 项变更").click()
            assertTrue(device.wait(Until.gone(title), 5_000))
            assertEquals(setOf("room-1") to emptySet<String>(), result)
        }
    }

    @Test fun detailsAutoOpenOnceOnActiveTabAndRemainManuallyAccessible() {
        val shown = AtomicInteger()
        var active by mutableStateOf(false)
        var state by mutableStateOf(TimetableChangeState(pendingUpdates = listOf(change("B202"))))
        val summary = context.getString(R.string.timetable_diff_details_count, 1)
        val pill = By.text(context.getString(R.string.timetable_source_changes, summary))
        val title = By.text(context.getString(R.string.timetable_change_dialog_title))
        val close = By.text(context.getString(R.string.timetable_history_close))
        fun closeDialog() {
            assertNotNull(device.wait(Until.findObject(title), 5_000))
            device.wait(Until.findObject(close), 5_000).click()
            assertTrue(device.wait(Until.gone(title), 5_000))
            assertNotNull(device.wait(Until.findObject(pill), 5_000))
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            fun render() {
                scenario.onActivity { activity ->
                    activity.setContentView(ComposeView(activity).apply {
                        setContent {
                            HitaComposeTheme {
                                TimetableChangePrompt(state, active, requested = false, onShown = { keys ->
                                    shown.incrementAndGet()
                                    state = state.copy(shownPromptKeys = state.shownPromptKeys + keys)
                                }, onClose = {}, onAdoptCourse = {}, onDismissCourse = {},
                                    onAdoptBatch = {}, onDismissBatch = {}, onConfirmPending = { _, _ -> })
                            }
                        }
                    })
                }
            }
            render()
            assertNotNull(device.wait(Until.findObject(pill), 5_000))
            assertEquals(0, shown.get())
            scenario.onActivity { active = true }
            closeDialog()
            assertEquals(1, shown.get())
            scenario.onActivity { state = state.copy(pendingRevision = 2) }
            render()
            device.wait(Until.findObject(pill), 5_000).click()
            closeDialog()
            assertEquals(1, shown.get())
            scenario.onActivity { state = state.copy(pendingUpdates = listOf(change("C303"))) }
            assertNotNull(device.wait(Until.findObject(By.textContains("C303")), 5_000))
            closeDialog()
            assertEquals(2, shown.get())
        }
    }
}
