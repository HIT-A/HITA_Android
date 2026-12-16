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
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.ui.credit.CreditStatsActivity
import cn.limpu.hita.ui.eas.catalog.ShenzhenCourseCatalogActivity
import cn.limpu.hita.ui.eas.catalog.ShenzhenCourseRecommendationActivity
import cn.limpu.hita.ui.eas.classroom.EmptyClassroomActivity
import cn.limpu.hita.ui.eas.grade.ShenzhenGradeAnalysisActivity
import cn.limpu.hita.ui.eas.login.WebViewLoginActivity
import cn.limpu.hita.ui.eas.score.ScoreInquiryActivity
import cn.limpu.hita.ui.eas.training.ShenzhenTrainingPlanActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    @Test fun classroomsBenbu() = checkEntry(EmptyClassroomActivity::class.java, EASToken.Campus.BENBU)
    @Test fun classroomsWeihai() = checkEntry(EmptyClassroomActivity::class.java, EASToken.Campus.WEIHAI)
    @Test fun scoresBenbu() = checkEntry(ScoreInquiryActivity::class.java, EASToken.Campus.BENBU)
    @Test fun scoresWeihai() = checkEntry(ScoreInquiryActivity::class.java, EASToken.Campus.WEIHAI)
    @Test fun scoresShenzhen() = checkEntry(ScoreInquiryActivity::class.java)

    private fun checkEntry(target: Class<out Activity>, campus: EASToken.Campus = EASToken.Campus.SHENZHEN) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val entry = By.text(app.getString(R.string.eas_relogin_entry))
        val preferences = EasPreferenceSource(app)
        val original = preferences.getEasToken()
        val hasLoginChoice = campus == EASToken.Campus.SHENZHEN &&
            (target == ScoreInquiryActivity::class.java || target == EmptyClassroomActivity::class.java)
        val agreement = app.getSharedPreferences("user_agreement", Application.MODE_PRIVATE)
        val previousChoice = agreement.all["accepted"] as? Boolean
        val api = By.text(app.getString(R.string.eas_login_app_api))
        val web = By.text(app.getString(R.string.eas_login_shenzhen_web))
        val monitor = instrumentation.addMonitor(
            WebViewLoginActivity::class.java.name,
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null),
            true,
        )
        try {
            preferences.saveEasToken(EASToken().apply { this.campus = campus })
            if (hasLoginChoice) agreement.edit().putBoolean("accepted", true).apply()
            ActivityScenario.launch<Activity>(Intent(app, target)).use { scenario ->
                repeat(2) { attempt ->
                    val button = requireNotNull(device.wait(Until.findObject(entry), 8_000)) { target.name }
                    assertEquals(target.name, 1, device.findObjects(entry).size)
                    button.click()
                    if (hasLoginChoice) {
                        // 深圳成绩和空教室先选登录方式，主动选择网页前不能打开 WebView。
                        assertTrue(device.wait(Until.hasObject(api), 8_000))
                        val option = requireNotNull(device.wait(Until.findObject(web), 8_000))
                        assertEquals(attempt, monitor.hits)
                        option.click()
                        assertTrue(device.wait(Until.gone(api), 8_000))
                    }
                    instrumentation.waitForIdleSync()
                    assertEquals(target.name, attempt + 1, monitor.hits)
                    if (attempt == 0) scenario.recreate()
                }
            }
        } finally {
            instrumentation.removeMonitor(monitor)
            preferences.saveEasToken(original)
            if (hasLoginChoice) {
                val editor = agreement.edit()
                if (previousChoice == null) editor.remove("accepted") else editor.putBoolean("accepted", previousChoice)
                editor.apply()
            }
        }
    }
}
