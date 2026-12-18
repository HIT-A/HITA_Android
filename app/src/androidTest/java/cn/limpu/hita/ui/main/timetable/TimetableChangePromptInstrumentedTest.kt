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

    @Test fun uncheckedLessonSurvivesPauseAndRefreshAndANewBatchRemainsAccessible() {
        val original = change("B202")
        var state by mutableStateOf(TimetableChangeState(pendingUpdates = listOf(original)))
        var active by mutableStateOf(true)
        val shown = AtomicInteger()
        val ignoredRows = AtomicInteger()
        val title = By.text(context.getString(R.string.timetable_change_dialog_title))
        val checked = By.clazz("android.widget.CheckBox").checked(true)
        val unchecked = By.clazz("android.widget.CheckBox").checked(false)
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
            device.wait(Until.findObject(checked), 5_000).click()
            assertTrue(device.wait(Until.hasObject(unchecked), 5_000))
            scenario.onActivity { active = false }
            assertTrue(device.wait(Until.gone(title), 5_000))
            scenario.onActivity {
                state = state.copy(pendingUpdates = listOf(original.copy(
                    incoming = original.incoming.copy(subjectId = "refetched"))))
                active = true
            }
            assertTrue(device.wait(Until.hasObject(unchecked), 5_000))
            device.wait(Until.findObject(By.text(context.getString(R.string.timetable_change_apply_selected))), 5_000).click()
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
