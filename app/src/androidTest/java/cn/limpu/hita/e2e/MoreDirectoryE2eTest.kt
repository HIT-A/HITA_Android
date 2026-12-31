package cn.limpu.hita.e2e

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cn.limpu.hita.R
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.notice.AppNoticeCenter
import cn.limpu.hita.data.repository.EasRepositoryWiringEntryPoint
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.ui.main.MainActivity
import com.limpu.hitauser.data.source.preference.UserPreferenceSource
import dagger.hilt.android.EntryPointAccessors
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** UI navigation against a clean test profile; no remote response is needed. Run offline for cache isolation. */
@RunWith(AndroidJUnit4::class)
class MoreDirectoryE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val noticePrefs = prefs(AppNoticeCenter.PREFS_NAME)

    @Test
    fun moreDirectoryKeepsShortcutAndRoutesToFourSubpages() = withMore(signedIn = true) {
        val roots = listOf(
            R.string.title_timetable_manager,
            R.string.more_dir_function_extension,
            R.string.navi_jw_title,
            R.string.navi_course_resource_title,
            R.string.more_dir_settings,
        )
        val centers = roots.map { row(it).visibleBounds.centerY() }
        assertTrue("More entries must stay in directory order", centers.zipWithNext().all { (a, b) -> a < b })
        listOf(R.string.ade_exam, R.string.navi_course_lookup, R.string.more_features_title, R.string.notices_title)
            .forEach { assertMissing(text(it)) }
        assertMissing(PROFILE_NAME)
        assertMissing(STUDENT_ID)

        openDrawer()
        await(By.textContains(PROFILE_NAME))
        await(By.textContains(STUDENT_ID))
        row(R.string.notices_title)
        device.pressBack()
        await(By.desc(text(R.string.today_account)))

        row(R.string.title_timetable_manager).click()
        row(R.string.friend_timetable_title)
        device.pressBack()

        row(R.string.more_dir_function_extension).click()
        row(R.string.extension_campus_card_title)
        row(R.string.extension_silent_pod_title)
        row(R.string.extension_library_title)
        row(R.string.extension_lab_center_title)
        listOf(
            R.string.extension_campus_card_subtitle,
            R.string.extension_silent_pod_subtitle,
            R.string.extension_library_subtitle,
            R.string.extension_lab_center_subtitle,
        ).forEach { assertMissing(text(it)) }
        awaitSummary(R.string.title_homework, R.string.title_blog, R.string.title_agent)
        row(R.string.more_features_title).click()
        row(R.string.more_features_group_tabs)
        row(R.string.more_features_info_hint)
        backFromDirectory()
        awaitSummary(R.string.title_homework, R.string.title_blog, R.string.title_agent)
        backFromDirectory()

        row(R.string.navi_jw_title).click()
        row(R.string.ade_exam)
        row(R.string.jw_tabs_cj)
        row(R.string.shortcut_empty_classroom_short)
        row(R.string.shenzhen_course_catalog_title)
        assertMissing("成绩状态 · 分项得分 · 权重折算")
        assertMissing("完成度 · 学分类别 · 培养课组")
        assertMissing(text(R.string.shenzhen_course_catalog_subtitle))
        backFromDirectory()

        row(R.string.navi_course_resource_title).click()
        row(R.string.navi_course_lookup_sub)
        row(R.string.navi_course_submit_pr_sub)
        row(R.string.navi_useful_links_sub)
        row(R.string.campus_contacts_title)
        backFromDirectory()

        row(R.string.more_dir_settings).click()
        await(By.textContains("课程提醒"))
        row(R.string.live_course_subtitle)
        assertMissing(text(R.string.more_features_title))
        assertMissing(text(R.string.notices_title))
        backFromDirectory()
        row(R.string.title_timetable_manager)
    }

    @Test
    fun signedOutBottomFeaturesSummaryOmitsInfoEvenWhenAllSwitchesAreOff() = withMore(signedIn = false) {
        row(R.string.more_dir_function_extension).click()
        awaitSummary(R.string.title_homework, R.string.title_agent)
        assertMissing(text(R.string.more_extension_group_title))
        row(R.string.more_features_title).click()
        row(R.string.more_features_homework_hint)
        row(R.string.more_features_agent_hint)
        assertMissing(text(R.string.more_features_info_hint))
    }

    @Test
    @SdkSuppress(minSdkVersion = 30) // AccessibilityNodeInfo.stateDescription
    fun aDrawerNoticeMarksAllThreeIndicatorsReadWithoutRemovingTheEntry() = withMore(signedIn = false) {
        awaitUnread(R.string.title_navigation, false)
        awaitUnread(R.string.today_account, false)
        val localNoticeId = AppNoticeCenter.LOCAL_OPTIONAL_TABS_NOTICE_ID
        val seen = AppNoticeCenter.mergedActiveNotices(context).map { it.id }.toSet() - localNoticeId
        assertTrue(noticePrefs.edit().putStringSet(AppNoticeCenter.SEEN_KEY, seen).commit())

        awaitUnread(R.string.title_navigation, true)
        awaitUnread(R.string.today_account, true)
        assertMissing(text(R.string.notices_title))
        openDrawer()
        awaitUnread(R.string.notices_title, true)
        row(R.string.notices_title).click()
        row(R.string.notice_optional_tabs_title)
        assertTrue(localNoticeId in AppNoticeCenter.seenNoticeIds(context))
        device.pressBack()

        val drawerRow = By.text(text(R.string.notices_title))
        val hamburger = By.desc(text(R.string.today_account))
        waitFor("More or its drawer after the notice list closes") {
            device.hasObject(drawerRow) || device.hasObject(hamburger)
        }
        if (device.hasObject(drawerRow)) device.pressBack()
        awaitUnread(R.string.title_navigation, false)
        awaitUnread(R.string.today_account, false)
        openDrawer()
        awaitUnread(R.string.notices_title, false)
    }

    private fun withMore(signedIn: Boolean, exercise: () -> Unit) {
        val session = EntryPointAccessors.fromApplication(context, EasRepositoryWiringEntryPoint::class.java).easRepository()
        val preferences = EasPreferenceSource(context)
        val original = preferences.getEasToken()
        assertFalse("Run on a test profile without real accounts", original.isLogin() || UserPreferenceSource(context).localUser.isValid())

        fun replaceSession(token: EASToken) = instrumentation.runOnMainSync {
            // The normal repository setter merges refresh credentials; first replace the fixture wholesale.
            preferences.saveEasToken(token)
            session.saveEasTokenSync(token)
        }
        val restore = mutableListOf<() -> Unit>()
        fun seed(prefs: SharedPreferences, vararg overrides: Pair<String, Any?>) {
            val originalValues = prefs.all
            restore += {
                val edit = prefs.edit()
                overrides.forEach { (key, _) -> edit.write(key, originalValues[key]) }
                assertTrue(edit.commit())
            }
            val edit = prefs.edit()
            overrides.forEach { (key, value) -> edit.write(key, value) }
            assertTrue(edit.commit())
        }
        try {
            seed(prefs("eas_settings"), "auto_reimport" to false)
            seed(prefs("optional_tabs"), "homework" to false, "info" to false, "agent" to false, "today_homework" to null)
            seed(prefs("identity_visibility"), "hide_identity" to false)
            seed(prefs("live_course"), "enabled" to false)
            seed(
                noticePrefs,
                AppNoticeCenter.CACHE_KEY to "[]",
                AppNoticeCenter.SEEN_KEY to AppNoticeCenter.localNotices(context).map { it.id }.toSet(),
            )
            val token = EASToken().apply {
                if (signedIn) {
                    name = PROFILE_NAME
                    username = STUDENT_ID
                    stuId = STUDENT_ID
                    accessToken = "synthetic-more-ui-session"
                    sessionGeneration = 701L
                }
            }
            replaceSession(token)
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                scenario.onActivity { activity ->
                    // Match TimetableHostInstrumentedTest: unrelated startup dialogs must not take focus.
                    listOf("noticePresenter", "updatePresenter").forEach { name ->
                        val field = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
                        (field.get(activity) as AutoCloseable).close()
                    }
                    (activity.supportFragmentManager.findFragmentByTag("update") as? DialogFragment)
                        ?.dismissNow()
                }
                val tab = text(R.string.title_navigation)
                waitFor("More tab") {
                    val ack = device.findObject(By.res("android", "button1").text(text(R.string.notice_popup_ack)))
                    ack?.click()
                    val node = device.findObject(By.desc(tab))
                        ?: device.findObjects(By.text(tab)).maxByOrNull { it.visibleBounds.bottom }
                    node?.click()
                    node != null
                }
                row(R.string.title_timetable_manager)
                try {
                    exercise()
                } finally {
                    // A failed assertion can leave a subpage on top of the scenario's host.
                    repeat(4) {
                        if (scenario.state != Lifecycle.State.RESUMED) device.pressBack()
                    }
                }
            }
        } finally {
            replaceSession(original)
            restore.asReversed().forEach { it() }
        }
    }

    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun text(res: Int) = context.getString(res)
    private fun row(res: Int) = await(By.textContains(text(res)))
    private fun openDrawer() = await(By.desc(text(R.string.today_account))).click()
    private fun backFromDirectory() = await(By.desc(text(R.string.today_back))).click()

    private fun awaitSummary(vararg labels: Int) {
        val summary = labels.joinToString(text(R.string.more_features_subtitle_separator), transform = ::text)
        await(By.textContains(summary))
    }

    private fun await(selector: BySelector) = requireNotNull(device.wait(Until.findObject(selector), TIMEOUT_MS)) {
        "No visible UI node for $selector"
    }

    private fun assertMissing(label: String) {
        assertFalse("Unexpected visible label: $label", device.hasObject(By.textContains(label)))
    }

    private fun awaitUnread(res: Int, expected: Boolean) {
        val label = text(res)
        val unread = text(R.string.notice_unread_dot)
        fun matches(node: AccessibilityNodeInfo?): Boolean {
            if (node == null) return false
            if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) {
                val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                if (res != R.string.title_navigation || bounds.top > device.displayHeight / 2) {
                    // Compose may expose the text/description as a child of the control with the state.
                    // Long-lived tabs hit a stale UiAutomation node cache on stateDescription-only updates.
                    val badge = generateSequence(node) { it.parent }.take(3)
                        .onEach { it.refresh() }
                        .any { it.stateDescription?.toString() == unread }
                    if (badge == expected) return true
                }
            }
            return (0 until node.childCount).any { matches(node.getChild(it)) }
        }
        waitFor("$label unread=$expected") { matches(instrumentation.uiAutomation.rootInActiveWindow) }
    }

    private fun waitFor(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100L)
        }
        throw AssertionError("Timed out waiting for $label")
    }

    private fun SharedPreferences.Editor.write(key: String, value: Any?) {
        when (value) {
            null -> remove(key)
            is Boolean -> putBoolean(key, value)
            is String -> putString(key, value)
            is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
            else -> error("Unexpected preference type for $key")
        }
    }

    private companion object {
        const val TIMEOUT_MS = 15_000L
        const val PROFILE_NAME = "More UI Fixture"
        const val STUDENT_ID = "more-ui-student"
    }
}
