package cn.limpu.hita.ui.event

import android.content.Context
import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.ui.main.MainActivity
import cn.limpu.hita.utils.TimeTools
import com.limpu.style.ThemeTools
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.sql.Timestamp
import java.util.Calendar

@RunWith(AndroidJUnit4::class)
class CourseDetailPresentationInstrumentedTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun nativeSheetUsesHitaSurfaceForBothDeepSpaceModes() {
        val savedStyle = ThemeTools.getThemeStyle(app)
        val savedMode = ThemeTools.getThemeMode(app)
        try {
            ThemeTools.setThemeStyle(app, ThemeTools.STYLE.DEEP_SPACE)
            assertSheetBackground(ThemeTools.MODE.LIGHT, 0xFFFDFBF4.toInt())
            assertSheetBackground(ThemeTools.MODE.DARK, 0xFF0B1020.toInt())
        } finally {
            ThemeTools.setThemeStyle(app, savedStyle)
            ThemeTools.setThemeMode(app, savedMode)
        }
    }

    @Test
    fun fullDateKeepsTheAfternoonHour() {
        val date = Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.DECEMBER, 10, 14, 0, 0)
        }
        assertEquals(
            "2026年12月10日 14时00分",
            TimeTools.getDateString(app, date, simplified = false, TTYMode = TimeTools.TTY_NONE),
        )
    }

    private fun assertSheetBackground(mode: ThemeTools.MODE, expected: Int) {
        ThemeTools.setThemeMode(app, mode)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val event = EventItem().apply {
                name = "Course detail fixture"
                type = EventItem.TYPE.OTHER
                from = Timestamp(1_800_000_000_000L)
                to = Timestamp(1_800_003_600_000L)
            }
            val dialog = FragmentTimeInfoSheet.newInstance(arrayListOf(event))
            scenario.onActivity { dialog.showNow(it.supportFragmentManager, "detail-test") }
            val limit = SystemClock.uptimeMillis() + 8_000L
            var actual: Int? = null
            while (SystemClock.uptimeMillis() < limit) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    actual = dialog.dialog?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                        ?.backgroundTintList?.defaultColor
                }
                if (actual == expected) return
                SystemClock.sleep(50)
            }
            fail("Expected matching surface for $mode, color was $actual")
        }
    }
}
