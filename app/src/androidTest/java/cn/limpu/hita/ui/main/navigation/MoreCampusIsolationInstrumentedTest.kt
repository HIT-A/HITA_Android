package cn.limpu.hita.ui.main.navigation

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cn.limpu.hita.R
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.repository.EasRepositoryWiringEntryPoint
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.ui.campus.CampusLibraryActivity
import cn.limpu.hita.ui.campus.CampusPortalCardActivity
import cn.limpu.hita.ui.evaluation.TeachingEvaluationActivity
import dagger.hilt.android.EntryPointAccessors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 功能扩展三校区隔离、评教三段位置与等间距、更多资源「校园通讯录」同组紧邻的设备端测试。
 * 种子 token 使用纯虚构学号与假凭证，测试结束恢复原始偏好。
 */
@RunWith(AndroidJUnit4::class)
class MoreCampusIsolationInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val prefs = EasPreferenceSource(context)
    private val easRepository: EASRepository by lazy {
        EntryPointAccessors.fromApplication(context, EasRepositoryWiringEntryPoint::class.java).easRepository()
    }

    @Test
    fun functionExtensionIsolatesThreeCampusesAndPlacesEvaluationBetweenGroupsWithEqualSpacing() {
        val original = prefs.getEasToken()
        try {
            // 1. 深圳已登录：四项扩展 + 中间评教 + 底部功能，三组间距相等。
            withSeededToken(loggedInToken(EASToken.Campus.SHENZHEN, sessionGen = 801L)) {
                ActivityScenario.launch<FunctionExtensionActivity>(
                    Intent(context, FunctionExtensionActivity::class.java),
                ).use {
                    assertTrue(awaitRes(FunctionExtensionActivity.TAG_CAMPUS_GROUP))
                    assertTrue(awaitRes(FunctionExtensionActivity.TAG_TEACHING_EVAL_GROUP))
                    assertTrue(awaitRes(FunctionExtensionActivity.TAG_BOTTOM_FEATURES_GROUP))

                    val campusCard = requireNotNull(device.findObject(By.res(FunctionExtensionActivity.TAG_CAMPUS_GROUP))).visibleBounds
                    val evalGroup = requireNotNull(device.findObject(By.res(FunctionExtensionActivity.TAG_TEACHING_EVAL_GROUP))).visibleBounds
                    val bottomGroup = requireNotNull(device.findObject(By.res(FunctionExtensionActivity.TAG_BOTTOM_FEATURES_GROUP))).visibleBounds

                    assertTrue("校区组必须在评教上方: $campusCard vs $evalGroup", campusCard.bottom <= evalGroup.top)
                    assertTrue("评教必须在底部功能上方: $evalGroup vs $bottomGroup", evalGroup.bottom <= bottomGroup.top)

                    val gapAbove = (evalGroup.top - campusCard.bottom).toFloat()
                    val gapBelow = (bottomGroup.top - evalGroup.bottom).toFloat()
                    val expectedGapPx = 8f * context.resources.displayMetrics.density
                    assertEquals("上方间距应与原分组间距一致", expectedGapPx, gapAbove, 2.5f)
                    assertEquals("评教与底部功能间距应等于上方间距", gapAbove, gapBelow, 2.5f)

                    assertTrue(device.hasObject(By.text(context.getString(R.string.extension_campus_card_title))))
                    assertTrue(device.hasObject(By.text(context.getString(R.string.extension_silent_pod_title))))
                    assertTrue(device.hasObject(By.text(context.getString(R.string.extension_library_title))))
                    assertTrue(device.hasObject(By.text(context.getString(R.string.extension_lab_center_title))))
                    assertTrue(device.hasObject(By.text(context.getString(R.string.teaching_evaluation_title))))
                    assertFalse("深圳不应出现本部/威海通用图书馆入口", device.hasObject(By.text(context.getString(R.string.extension_generic_library_title))))
                }
            }

            // 2. 本部已登录：上方只有本部校园卡与图书馆，无深圳四项、无评教；点击图书馆进入本部图书馆页。
            withSeededToken(loggedInToken(EASToken.Campus.BENBU, sessionGen = 802L)) {
                ActivityScenario.launch<FunctionExtensionActivity>(
                    Intent(context, FunctionExtensionActivity::class.java),
                ).use { scenario ->
                    assertTrue(awaitRes(FunctionExtensionActivity.TAG_CAMPUS_GROUP))
                    assertMissingText(context.getString(R.string.extension_silent_pod_title))
                    assertMissingText(context.getString(R.string.extension_lab_center_title))
                    assertMissingText(context.getString(R.string.extension_library_title))
                    assertMissingRes(FunctionExtensionActivity.TAG_TEACHING_EVAL_GROUP)
                    assertMissingText(context.getString(R.string.teaching_evaluation_title))

                    assertTrue(device.hasObject(By.text(context.getString(R.string.extension_generic_library_title))))
                    assertTrue(device.hasObject(By.text(context.getString(R.string.extension_campus_card_title))))

                    clickText(context.getString(R.string.extension_generic_library_title))
                    assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.campus_library_title_benbu))), 10_000))
                    assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.campus_library_search_button))), 8_000))
                    assertTrue(device.hasObject(By.text(context.getString(R.string.campus_library_tab_services))))
                    assertTrue(device.hasObject(By.text(context.getString(R.string.campus_library_tab_hours))))
                    device.pressBack()
                    device.waitForIdle()

                    assertTrue(awaitText(context.getString(R.string.extension_generic_library_title)))
                    clickText(context.getString(R.string.extension_campus_card_title))
                    assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.portal_card_title_benbu))), 10_000))
                    assertFalse(device.hasObject(By.text(context.getString(R.string.portal_card_title_weihai))))
                }
            }

            // 3. 威海已登录：上方只有威海校园卡与威海图书馆，点击校园卡进威海校园卡页。
            withSeededToken(loggedInToken(EASToken.Campus.WEIHAI, sessionGen = 803L)) {
                ActivityScenario.launch<FunctionExtensionActivity>(
                    Intent(context, FunctionExtensionActivity::class.java),
                ).use {
                    assertTrue(awaitRes(FunctionExtensionActivity.TAG_CAMPUS_GROUP))
                    assertMissingText(context.getString(R.string.teaching_evaluation_title))
                    assertMissingText(context.getString(R.string.extension_silent_pod_title))

                    clickText(context.getString(R.string.extension_generic_library_title))
                    assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.campus_library_title_weihai))), 10_000))
                    device.pressBack()
                    device.waitForIdle()

                    assertTrue(awaitText(context.getString(R.string.extension_campus_card_title)))
                    clickText(context.getString(R.string.extension_campus_card_title))
                    assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.portal_card_title_weihai))), 10_000))
                    assertFalse(device.hasObject(By.text(context.getString(R.string.portal_card_title_benbu))))
                }
            }

            // 4. 切回深圳，LiveData 更新后校园扩展组恢复四项并出现中间评教组（隔离动态生效）。
            withSeededToken(loggedInToken(EASToken.Campus.SHENZHEN, sessionGen = 804L)) {
                ActivityScenario.launch<FunctionExtensionActivity>(
                    Intent(context, FunctionExtensionActivity::class.java),
                ).use {
                    assertTrue(awaitRes(FunctionExtensionActivity.TAG_TEACHING_EVAL_GROUP))
                    assertTrue(device.hasObject(By.text(context.getString(R.string.extension_silent_pod_title))))
                    assertMissingText(context.getString(R.string.extension_generic_library_title))
                }
            }
        } finally {
            restoreToken(original)
        }
    }

    @Test
    fun campusScopedActivitiesRejectCrossCampusOrLoggedOutDirectLaunchAndEvaluationIsShenzhenOnly() {
        val original = prefs.getEasToken()
        try {
            withSeededToken(loggedInToken(EASToken.Campus.BENBU, sessionGen = 811L)) {
                val i1 = Intent(context, CampusLibraryActivity::class.java)
                    .putExtra(CampusLibraryActivity.EXTRA_CAMPUS, EASToken.Campus.WEIHAI.name)
                ActivityScenario.launch<CampusLibraryActivity>(i1).use { scenario ->
                    assertTrue(awaitDestroyed(scenario))
                }
                val i2 = Intent(context, CampusPortalCardActivity::class.java)
                    .putExtra(CampusPortalCardActivity.EXTRA_CAMPUS, EASToken.Campus.SHENZHEN.name)
                ActivityScenario.launch<CampusPortalCardActivity>(i2).use { scenario ->
                    assertTrue(awaitDestroyed(scenario))
                }
                // 本部登录直接启动深圳评教也必须关闭。
                ActivityScenario.launch<TeachingEvaluationActivity>(
                    Intent(context, TeachingEvaluationActivity::class.java),
                ).use { scenario ->
                    assertTrue(awaitDestroyed(scenario))
                }
            }

            // 深圳已登录进入评教页应保持打开（不替用户输入任何账号，取消登录后仍在引导页）。
            withSeededToken(loggedInToken(EASToken.Campus.SHENZHEN, sessionGen = 812L)) {
                ActivityScenario.launch<TeachingEvaluationActivity>(
                    Intent(context, TeachingEvaluationActivity::class.java),
                ).use { scenario ->
                    assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.teaching_evaluation_title))), 10_000))
                    val cancelLabel = context.getString(R.string.teaching_evaluation_cancel_login)
                    val cancel = device.wait(Until.findObject(By.text(cancelLabel)), 5_000)
                    assertNotNull(cancel)
                    cancel!!.click()
                    assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.teaching_evaluation_login_button))), 8_000))
                    scenario.onActivity { activity -> assertFalse(activity.isFinishing) }
                }
            }
        } finally {
            restoreToken(original)
        }
    }

    @Test
    fun courseResourcesPlacesContactsTightlyInsideSameGroupCardAsThreeAbove() {
        val original = prefs.getEasToken()
        try {
            withSeededToken(loggedInToken(EASToken.Campus.SHENZHEN, sessionGen = 821L)) {
                ActivityScenario.launch<CourseResourcesActivity>(
                    Intent(context, CourseResourcesActivity::class.java),
                ).use {
                    assertTrue(awaitRes(CourseResourcesActivity.TAG_CONTACTS_ROW))
                    val group = requireNotNull(device.findObject(By.res(CourseResourcesActivity.TAG_RESOURCES_GROUP))).visibleBounds
                    val lookup = requireNotNull(device.findObject(By.res(CourseResourcesActivity.TAG_LOOKUP_ROW))).visibleBounds
                    val pr = requireNotNull(device.findObject(By.res(CourseResourcesActivity.TAG_PR_ROW))).visibleBounds
                    val links = requireNotNull(device.findObject(By.res(CourseResourcesActivity.TAG_LINKS_ROW))).visibleBounds
                    val contacts = requireNotNull(device.findObject(By.res(CourseResourcesActivity.TAG_CONTACTS_ROW))).visibleBounds

                    assertTrue(lookup.top < pr.top && pr.top < links.top && links.top < contacts.top)
                    // 行高均为 56dp：相邻行中心距一致即「和上面三项一样紧密相连」。
                    val pitchAbove = (links.centerY() - pr.centerY()).toFloat()
                    val pitchContacts = (contacts.centerY() - links.centerY()).toFloat()
                    assertEquals(pitchAbove, pitchContacts, 2.0f)
                    val expectedPitch = 56f * context.resources.displayMetrics.density
                    assertEquals(expectedPitch, pitchContacts, 2.0f)

                    // 必须在同一分组卡片内部，不能是下方第二张卡片。
                    assertTrue("通讯录行必须在同一分组卡片内: group=$group contacts=$contacts", contacts.bottom <= group.bottom)
                    assertTrue(group.top <= lookup.top)
                    assertEquals("校园通讯录应在页面中恰好出现一次且属于上方卡片行", 1, device.findObjects(By.text("校园通讯录")).size)
                }
            }
        } finally {
            restoreToken(original)
        }
    }

    private fun loggedInToken(campus: EASToken.Campus, sessionGen: Long): EASToken = EASToken().apply {
        this.campus = campus
        stutype = EASToken.TYPE.UNDERGRAD
        stuId = "synthetic-isolation-$sessionGen"
        username = "synthetic-isolation-$sessionGen"
        name = "Isolation Fixture"
        accessToken = "synthetic-isolation-token-$sessionGen"
        sessionGeneration = sessionGen
    }

    private fun seedToken(token: EASToken) {
        instrumentation.runOnMainSync {
            prefs.saveEasToken(token)
            easRepository.saveEasTokenSync(token)
        }
        instrumentation.waitForIdleSync()
    }

    private fun restoreToken(original: EASToken) {
        seedToken(original)
        instrumentation.runOnMainSync {
            device.pressHome()
            device.waitForIdle()
        }
    }

    private fun <T> withSeededToken(token: EASToken, block: () -> T): T {
        seedToken(token)
        return block()
    }

    private fun awaitDestroyed(scenario: ActivityScenario<*>): Boolean {
        device.waitForIdle()
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < 6_000) {
            if (scenario.state == androidx.lifecycle.Lifecycle.State.DESTROYED) return true
            Thread.sleep(100)
        }
        return scenario.state == androidx.lifecycle.Lifecycle.State.DESTROYED
    }

    private fun awaitRes(tag: String): Boolean =
        device.wait(Until.hasObject(By.res(tag)), 10_000) && device.hasObject(By.res(tag))

    private fun assertMissingRes(tag: String) {
        assertFalse("Unexpected resource-id tag $tag", device.hasObject(By.res(tag)))
    }

    private fun awaitText(text: String): Boolean =
        device.wait(Until.hasObject(By.text(text)), 10_000)

    private fun clickText(text: String) {
        val node = requireNotNull(device.wait(Until.findObject(By.text(text)), 8_000)) { "Missing text $text" }
        node.click()
        device.waitForIdle()
    }

    private fun assertMissingText(text: String) {
        assertFalse("Unexpected visible text: $text", device.hasObject(By.text(text)))
    }
}
