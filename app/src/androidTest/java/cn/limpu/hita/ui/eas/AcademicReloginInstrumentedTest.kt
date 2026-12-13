package cn.limpu.hita.ui.eas

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cn.limpu.hita.R
import cn.limpu.hita.ui.credit.CreditStatsActivity
import cn.limpu.hita.ui.eas.catalog.ShenzhenCourseCatalogActivity
import cn.limpu.hita.ui.eas.catalog.ShenzhenCourseRecommendationActivity
import cn.limpu.hita.ui.eas.classroom.EmptyClassroomActivity
import cn.limpu.hita.ui.eas.grade.ShenzhenGradeAnalysisActivity
import cn.limpu.hita.ui.eas.login.WebViewLoginActivity
import cn.limpu.hita.ui.eas.score.ScoreInquiryActivity
import cn.limpu.hita.ui.eas.training.ShenzhenTrainingPlanActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AcademicReloginInstrumentedTest {

    @Test fun trainingPlan() = checkEntry(ShenzhenTrainingPlanActivity::class.java)
    @Test fun creditProgress() = checkEntry(CreditStatsActivity::class.java)
    @Test fun catalog() = checkEntry(ShenzhenCourseCatalogActivity::class.java)
    @Test fun recommendations() = checkEntry(ShenzhenCourseRecommendationActivity::class.java)
    @Test fun analysis() = checkEntry(ShenzhenGradeAnalysisActivity::class.java)
    @Test fun classrooms() = checkEntry(EmptyClassroomActivity::class.java)
    @Test fun scores() = checkEntry(ScoreInquiryActivity::class.java)

    private fun checkEntry(target: Class<out Activity>) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val entry = By.text(app.getString(R.string.eas_relogin_entry))
        val monitor = instrumentation.addMonitor(
            WebViewLoginActivity::class.java.name,
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null),
            true,
        )
        try {
            ActivityScenario.launch<Activity>(Intent(app, target)).use { scenario ->
                repeat(2) { attempt ->
                    val button = requireNotNull(device.wait(Until.findObject(entry), 8_000)) { target.name }
                    assertEquals(target.name, 1, device.findObjects(entry).size)
                    button.click()
                    instrumentation.waitForIdleSync()
                    assertEquals(target.name, attempt + 1, monitor.hits)
                    if (attempt == 0) scenario.recreate()
                }
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }
}
