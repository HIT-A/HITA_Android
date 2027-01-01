package cn.limpu.hita.e2e

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import cn.limpu.hita.R
import cn.limpu.hita.data.contacts.ContactsCampus
import cn.limpu.hita.data.contacts.CampusContactsRepository
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.notice.AppNoticeCenter
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.repository.EasRepositoryWiringEntryPoint
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.ui.campus.contacts.CampusContactsActivity
import cn.limpu.hita.ui.main.MainActivity
import cn.limpu.hita.ui.main.navigation.AcademicFunctionsActivity
import cn.limpu.hita.ui.main.navigation.CourseResourcesActivity
import com.limpu.hitauser.data.source.preference.UserPreferenceSource
import dagger.hilt.android.EntryPointAccessors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** More 页登录/校区门禁与校园通讯录 UI、运营商展开、人员名片与三校区隔离的设备端测试。 */
@RunWith(AndroidJUnit4::class)
class CampusContactsAndMoreGateE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val prefs = EasPreferenceSource(context)

    private val easRepository: EASRepository by lazy {
        EntryPointAccessors.fromApplication(context, EasRepositoryWiringEntryPoint::class.java).easRepository()
    }

    @Test
    fun moreRootAcademicEntryAndContactsEntryFollowLoginGate() {
        withToken(loggedOutToken()) {
            ActivityScenario.launch<MainActivity>(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ).use { scenario ->
                prepareMainActivity(scenario)
                rowVisible(R.string.title_navigation, click = true)
                textPresent(R.string.title_timetable_manager)
                textPresent(R.string.more_dir_function_extension)
                textPresent(R.string.navi_course_resource_title)
                textPresent(R.string.more_dir_settings)
                assertMissingRes(R.string.navi_jw_title)
                assertMissingRes(R.string.campus_contacts_title)

                textPresent(R.string.navi_course_resource_title, click = true)
                textPresent(R.string.navi_course_lookup_sub)
                assertMissingRes(R.string.campus_contacts_title)
                assertMissingRes(R.string.navi_useful_links)
                device.pressBack()
                device.waitForIdle()
            }
        }

        withToken(loggedInToken(EASToken.Campus.SHENZHEN)) {
            ActivityScenario.launch<MainActivity>(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ).use { scenario ->
                prepareMainActivity(scenario)
                rowVisible(R.string.title_navigation, click = true)
                textPresent(R.string.navi_jw_title)
                textPresent(R.string.navi_course_resource_title, click = true)
                textPresent(R.string.campus_contacts_title)
                textPresent(R.string.navi_useful_links_sub)
                textPresent(R.string.campus_contacts_title, click = true)
                // 进入校园通讯录速查页：校区徽标已按要求删除，搜索框与深圳独有部门数据出现
                assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.campus_contacts_search_hint))), 10_000))
                assertFalse("顶部校区框应已删除，不再显示校区名徽标", device.hasObject(By.text("哈尔滨工业大学（深圳）")))
            }
        }
    }

    @Test
    fun academicSubpageItemsFollowLoginAndCampusConditionsEvenOnDirectLaunch() {
        withToken(loggedOutToken()) {
            ActivityScenario.launch<AcademicFunctionsActivity>(
                Intent(context, AcademicFunctionsActivity::class.java),
            ).use {
                assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.navi_jw_title))), 10_000))
                assertMissingRes(R.string.ade_exam)
                assertMissingRes(R.string.jw_tabs_cj)
                assertMissingRes(R.string.shortcut_empty_classroom_short)
                assertMissingRes(R.string.academic_grade_detail_title)
            }

            ActivityScenario.launch<CourseResourcesActivity>(
                Intent(context, CourseResourcesActivity::class.java),
            ).use {
                textPresent(R.string.navi_course_lookup)
                assertMissingRes(R.string.campus_contacts_title)
                assertMissingRes(R.string.navi_useful_links)
            }
        }

        // 深圳登录：个人成绩明细、培养方案、深圳课程目录可见
        withToken(loggedInToken(EASToken.Campus.SHENZHEN)) {
            ActivityScenario.launch<AcademicFunctionsActivity>(
                Intent(context, AcademicFunctionsActivity::class.java),
            ).use {
                assertResEventually(R.string.ade_exam)
                assertResEventually(R.string.jw_tabs_cj)
                assertResEventually(R.string.academic_grade_detail_title)
                assertResEventually(R.string.academic_plan_title)
                assertResEventually(R.string.shenzhen_course_catalog_title)
            }
        }

        // 本部登录：保留单校区接口过滤，不出现深圳「个人成绩明细」「培养方案」「深圳课程目录」
        withToken(loggedInToken(EASToken.Campus.BENBU)) {
            ActivityScenario.launch<AcademicFunctionsActivity>(
                Intent(context, AcademicFunctionsActivity::class.java),
            ).use {
                assertResEventually(R.string.ade_exam)
                assertResEventually(R.string.jw_tabs_cj)
                assertResEventually(R.string.navi_credit_stats)
                assertMissingRes(R.string.academic_grade_detail_title)
                assertMissingRes(R.string.academic_plan_title)
                assertMissingRes(R.string.shenzhen_course_catalog_title)
            }
        }

        // 威海本科已登录有身份：开放实验导入可见；威海研究生：研究生课程目录可见且无开放实验导入
        withToken(loggedInToken(EASToken.Campus.WEIHAI, type = EASToken.TYPE.UNDERGRAD)) {
            ActivityScenario.launch<AcademicFunctionsActivity>(
                Intent(context, AcademicFunctionsActivity::class.java),
            ).use {
                assertResEventually(R.string.weihai_lab_import_entry)
                assertResEventually(R.string.navi_credit_stats)
            }
        }
        withToken(loggedInToken(EASToken.Campus.WEIHAI, type = EASToken.TYPE.GRAD)) {
            ActivityScenario.launch<AcademicFunctionsActivity>(
                Intent(context, AcademicFunctionsActivity::class.java),
            ).use {
                assertResEventually(R.string.graduate_catalog_entry_title)
                assertMissingRes(R.string.weihai_lab_import_entry)
            }
        }
    }

    @Test
    fun contactsActivityRejectsLoggedOutDirectLaunchAndSwitchesCampusCleanly() {
        withToken(loggedOutToken()) {
            ActivityScenario.launch<CampusContactsActivity>(
                Intent(context, CampusContactsActivity::class.java),
            ).use { scenario ->
                val deadline = SystemClock.uptimeMillis() + 6_000L
                while (SystemClock.uptimeMillis() < deadline && scenario.state != Lifecycle.State.DESTROYED) {
                    SystemClock.sleep(100)
                }
                assertEquals("Logged-out launch of CampusContactsActivity must finish immediately", Lifecycle.State.DESTROYED, scenario.state)
                assertFalse(device.hasObject(By.text("哈尔滨工业大学（深圳）")))
            }
        }

        withToken(loggedInToken(EASToken.Campus.SHENZHEN)) {
            ActivityScenario.launch<CampusContactsActivity>(
                Intent(context, CampusContactsActivity::class.java),
            ).use { scenario ->
                assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.campus_contacts_search_hint))), 10_000))
                assertFalse("校区徽标框已删除，不再显示校区名徽标", device.hasObject(By.text("哈尔滨工业大学（深圳）")))

                // 先在深圳搜深圳专属人李钊颖可查到（正向证明搜索通道与当前深圳目录生效）
                val editSz = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 10_000)
                assertNotNull(editSz)
                editSz!!.text = "李钊颖"
                assertTrue(device.wait(Until.hasObject(By.text("李钊颖")), 8_000))
                assertTrue(device.findObjects(By.text("李钊颖")).any { it.className != "android.widget.EditText" })
                editSz.text = ""
                device.waitForIdle()

                // 切到本部账号：无深圳徽标（徽标已删），且深圳专属人李钊颖在本部搜不到
                seedToken(loggedInToken(EASToken.Campus.BENBU, sessionGen = 902L))
                assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.campus_contacts_search_hint))), 8_000))
                assertFalse(device.hasObject(By.text("哈尔滨工业大学（校本部）")))

                val edit = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 10_000)
                assertNotNull(edit)
                edit!!.text = "李钊颖"
                device.waitForIdle()
                assertFalse(
                    device.findObjects(By.text("李钊颖")).any { it.className != "android.widget.EditText" },
                )
                edit.text = ""
                device.waitForIdle()

                // 再切到威海账号 → 威海水电暖报修可查且本部搜索不残留
                seedToken(loggedInToken(EASToken.Campus.WEIHAI, sessionGen = 903L))
                assertFalse(device.hasObject(By.text("哈尔滨工业大学（威海）")))
                assertFalse(device.hasObject(By.text("李钊颖")))

                val editWh = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 10_000)
                editWh!!.text = "水电暖"
                val repairName = CampusContactsRepository(context)
                    .search(ContactsCampus.WEIHAI, "水电暖").matches.first().department.name
                assertTrue(device.wait(Until.hasObject(By.text(repairName)), 10_000))
            }
        }
    }

    @Test
    fun contactsHotlineCarrierOptionsDialCallbackSearchAndDepartmentDetailWork() {
        withToken(loggedInToken(EASToken.Campus.SHENZHEN)) {
            ActivityScenario.launch<CampusContactsActivity>(
                Intent(context, CampusContactsActivity::class.java),
            ).use { scenario ->
                assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.campus_contacts_search_hint))), 10_000))
                assertFalse(device.hasObject(By.text("哈尔滨工业大学（深圳）")))

                val dialed = mutableListOf<String>()
                scenario.onActivity { activity ->
                    activity.dialAction = { phone -> dialed.add(phone) }
                }

                // 先测主列表热线卡右侧一键拨打按钮（此时无 BottomSheet 遮挡，主 Activity 在活动窗口中）：
                // contentDescription 与 CampusContactsWidgets 一致使用 hotline.title，直接走 ACTION_DIAL 回调。
                val repo = CampusContactsRepository(context)
                val nicHotline = repo.directory(ContactsCampus.SHENZHEN)
                    .emergencyHotlines.first { it.id == "sz-hotline-nic" }
                val callDesc = context.getString(R.string.campus_contacts_call_named, nicHotline.title)
                var callBtn = device.wait(Until.findObject(By.desc(callDesc)), 6_000)
                if (callBtn == null || callBtn.visibleBounds.bottom > device.displayHeight) {
                    // 慢速小步下滑把热线卡滚入主列表可视区
                    val w = context.resources.displayMetrics.widthPixels / 2
                    val h = context.resources.displayMetrics.heightPixels
                    repeat(4) {
                        if (device.hasObject(By.desc(callDesc))) return@repeat
                        device.swipe(w, (h * 0.72).toInt(), w, (h * 0.56).toInt(), 16)
                        Thread.sleep(200)
                    }
                    callBtn = device.wait(Until.findObject(By.desc(callDesc)), 5_000)
                }
                assertNotNull("主热线卡一键拨打按钮应可见 desc=$callDesc", callBtn)
                callBtn!!.click()
                device.waitForIdle()
                assertTrue("Expected main hotline number in dial callback: $dialed", dialed.contains(nicHotline.phone))

                // 再打开校园网热线 BottomSheet 验证运营商细分选项（放最后测，测完直接结束由 ActivityScenario 销毁关闭，
                // 避免对全屏 BottomSheet 连按 Back 误关底层 CampusContactsActivity）。
                val hotlinePhoneText = device.wait(Until.findObject(By.text(nicHotline.phone)), 10_000)
                assertNotNull(hotlinePhoneText)
                hotlinePhoneText!!.click()
                val sheetCallLabel = context.getString(R.string.campus_contacts_call_named, nicHotline.phone)
                assertTrue("Hotline BottomSheet did not open", device.wait(Until.hasObject(By.text(sheetCallLabel)), 8_000))
                val optionTitles = nicHotline.options.orEmpty().filter { opt ->
                    val t = opt.title + opt.subtitle.orEmpty()
                    "电信" in t || "移动" in t || "联通" in t
                }.map { it.title }.distinct()
                assertTrue("Expected carrier options in fixture", optionTitles.size >= 3)
                for (title in optionTitles) {
                    assertNotNull("Missing option row in hotline sheet: $title", bringTextIntoView(title))
                }
            }
        }
    }

    @Test
    fun contactsPersonSearchSheetAndAcademicDepartmentNavigationWork() {
        withToken(loggedInToken(EASToken.Campus.SHENZHEN)) {
            ActivityScenario.launch<CampusContactsActivity>(
                Intent(context, CampusContactsActivity::class.java),
            ).use {
                assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.campus_contacts_search_hint))), 10_000))
                val repo = CampusContactsRepository(context)
                // 拼音首字母 lzy 搜人并查看首位匹配人员的名片手机号
                val edit = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 10_000)
                edit!!.text = "lzy"
                val topPerson = repo.search(ContactsCampus.SHENZHEN, "lzy").people.first()
                val personRow = bringTextIntoView(topPerson.displayName)
                assertNotNull("Person row ${topPerson.displayName} should be visible", personRow)
                personRow!!.click()
                val expectedPhone = topPerson.entry.primaryPhone!!
                assertNotNull("Phone $expectedPhone should be visible in person sheet", bringTextIntoView(expectedPhone))
                val sheetDeptBtn = context.getString(R.string.campus_contacts_view_department, topPerson.department.shortName)
                assertNotNull("Person sheet bottom button should be visible", bringTextIntoView(sheetDeptBtn))
                dismissBottomSheet(sheetDeptBtn)
                device.waitForIdle()

                // 清空搜索 → 点分类 chip「教务」→ 进入教务部门详情 → 返回列表
                val clearBtn = device.wait(Until.findObject(By.desc(context.getString(R.string.campus_contacts_clear_search))), 5_000)
                assertNotNull(clearBtn)
                clearBtn!!.click()
                device.waitForIdle()
                val chipLabel = context.getString(R.string.contact_cat_academic_short)
                val academicChip = device.findObjects(By.text(chipLabel)).firstOrNull { n ->
                    runCatching { n.visibleBounds.top < device.displayHeight * 0.30 }.getOrDefault(false)
                } ?: bringTextIntoView(chipLabel)
                assertNotNull("Missing category chip $chipLabel in header", academicChip)
                academicChip!!.click()
                val categoryHeader = context.getString(R.string.contact_cat_academic)
                assertTrue(device.wait(Until.hasObject(By.text(categoryHeader)), 8_000))

                val firstAcademicDept = repo.directory(ContactsCampus.SHENZHEN)
                    .let { dir -> dir.departments.first { it.category == cn.limpu.hita.data.contacts.ContactCategory.ACADEMIC } }
                val deptRow = bringTextIntoView(firstAcademicDept.name)
                assertNotNull("Missing department row ${firstAcademicDept.name}", deptRow)
                deptRow!!.click()
                // 详情正文顶部卡片有独立 Text「官网原页」按钮（sourceURL 非空），浏览页无此 Text 节点
                val officialLabel = context.getString(R.string.campus_contacts_official_source)
                val openedDetail = device.wait(Until.hasObject(By.text(officialLabel)), 8_000)
                assertTrue(
                    "Department detail did not open after clicking ${firstAcademicDept.name}; visible=${visibleTextsSnapshot()}",
                    openedDetail,
                )
                assertTrue(device.wait(Until.hasObject(By.text(firstAcademicDept.name)), 8_000))
                val backBtn = device.wait(Until.findObject(By.desc(context.getString(R.string.today_back))), 8_000)
                assertNotNull(backBtn)
                backBtn!!.click()
                assertTrue(device.wait(Until.gone(By.text(officialLabel)), 8_000))
                assertTrue(device.wait(Until.hasObject(By.text(categoryHeader)), 8_000))
                scrollListToTop()
                assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.campus_contacts_search_hint))), 8_000))
            }
        }
    }

    private fun loggedOutToken(): EASToken = EASToken().apply {
        campus = EASToken.Campus.SHENZHEN
        sessionGeneration = 901L
    }

    private fun loggedInToken(
        campus: EASToken.Campus,
        type: EASToken.TYPE = EASToken.TYPE.UNDERGRAD,
        sessionGen: Long = 905L,
    ): EASToken = EASToken().apply {
        this.campus = campus
        this.stutype = type
        this.stuId = "synthetic-campus-gate-01"
        this.username = "synthetic-campus-gate-01"
        this.name = "Gate Fixture"
        this.accessToken = "synthetic-token-${campus.name}-$sessionGen"
        this.sessionGeneration = sessionGen
    }

    private fun seedToken(token: EASToken) {
        instrumentation.runOnMainSync {
            prefs.saveEasToken(token)
            easRepository.saveEasTokenSync(token)
        }
    }

    private fun <T> withToken(token: EASToken, block: () -> T): T {
        val original = prefs.getEasToken()
        try {
            seedToken(token)
            return block()
        } finally {
            seedToken(original)
            instrumentation.runOnMainSync {
                device.pressHome()
                device.waitForIdle()
            }
        }
    }

    private fun prepareMainActivity(scenario: ActivityScenario<MainActivity>) {
        seedNoticeCache()
        scenario.onActivity { activity ->
            listOf("noticePresenter", "updatePresenter").forEach { name ->
                runCatching {
                    val field = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
                    (field.get(activity) as AutoCloseable).close()
                }
            }
            (activity.supportFragmentManager.findFragmentByTag("update") as? DialogFragment)?.dismissNow()
        }
        device.waitForIdle()
    }

    private fun seedNoticeCache() {
        val prefsNotice = context.getSharedPreferences(AppNoticeCenter.PREFS_NAME, Context.MODE_PRIVATE)
        prefsNotice.edit()
            .putString(AppNoticeCenter.CACHE_KEY, "[]")
            .putStringSet(AppNoticeCenter.SEEN_KEY, AppNoticeCenter.localNotices(context).map { it.id }.toSet())
            .commit()
    }

    private fun rowVisible(resId: Int, click: Boolean = false) {
        val node = scrollToRes(resId)
        assertNotNull("Missing More row ${context.getString(resId)}", node)
        if (click) node!!.click()
        device.waitForIdle()
    }

    private fun textPresent(resId: Int, click: Boolean = false) {
        val node = scrollToRes(resId)
        assertNotNull("Expected visible text ${context.getString(resId)}", node)
        if (click) node!!.click()
        device.waitForIdle()
    }

    private fun assertResEventually(resId: Int) {
        val node = scrollToRes(resId)
        assertNotNull("Expected item ${context.getString(resId)} to be present", node)
    }

    private fun assertMissingRes(resId: Int) {
        assertFalse(
            "Unexpected visible label: ${context.getString(resId)}",
            device.hasObject(By.text(context.getString(resId))),
        )
    }

    private fun visibleTextsSnapshot(): String {
        val xml = runCatching {
            device.executeShellCommand("uiautomator dump /sdcard/hita_e2e.xml >/dev/null 2>&1; cat /sdcard/hita_e2e.xml")
        }.getOrDefault("")
        return Regex("""text="([^"]{1,50})"""").findAll(xml)
            .map { it.groupValues[1] }
            .filter { it.isNotBlank() }
            .take(40)
            .toList()
            .joinToString(" | ")
    }

    /** 关闭 ModalBottomSheet：单次发送系统输入管线返回键并等隐藏完成，最多一次下拉手势兜底，绝不连发返回键误伤 Activity。 */
    private fun dismissBottomSheet(markerText: String) {
        device.waitForIdle()
        Thread.sleep(500)
        if (!device.hasObject(By.text(markerText))) return
        device.executeShellCommand("input keyevent 4")
        var closed = device.wait(Until.gone(By.text(markerText)), 10_000)
        if (!closed) {
            val w = device.displayWidth
            val h = device.displayHeight
            device.swipe(w / 2, (h * 0.25).toInt(), w / 2, (h * 0.96).toInt(), 40)
            closed = device.wait(Until.gone(By.text(markerText)), 10_000)
        }
        assertTrue("BottomSheet marker still present after close: $markerText", closed && !device.hasObject(By.text(markerText)))
        assertTrue(
            "CampusContactsActivity must stay open after closing sheet",
            device.wait(Until.hasObject(By.desc(context.getString(R.string.today_back))), 5_000),
        )
        device.waitForIdle()
    }

    private fun scrollListToTop() {
        val w = context.resources.displayMetrics.widthPixels / 2
        val h = context.resources.displayMetrics.heightPixels
        repeat(4) {
            device.swipe(w, (h * 0.32).toInt(), w, (h * 0.82).toInt(), 12)
            device.waitForIdle()
        }
    }

    /** 在屏幕中部安全区纵向滑动，直到目标文本节点可见且未超出屏幕裁剪区域。 */
    private fun bringTextIntoView(text: String, maxSwipes: Int = 12): androidx.test.uiautomator.UiObject2? {
        fun visible(): androidx.test.uiautomator.UiObject2? {
            val nodes = device.findObjects(By.text(text))
            return nodes.firstOrNull { node ->
                runCatching {
                    val b = node.visibleBounds
                    b.width() > 0 && b.height() > 0 && b.top >= 0 && b.bottom <= device.displayHeight
                }.getOrDefault(false)
            }
        }
        visible()?.let { return it }
        repeat(maxSwipes) {
            device.swipe(
                (device.displayWidth * 0.5).toInt(),
                (device.displayHeight * 0.78).toInt(),
                (device.displayWidth * 0.5).toInt(),
                (device.displayHeight * 0.48).toInt(),
                24,
            )
            device.waitForIdle()
            visible()?.let { return it }
        }
        return null
    }

    private fun scrollToRes(resId: Int): androidx.test.uiautomator.UiObject2? {
        val label = context.getString(resId)
        device.wait(Until.findObject(By.text(label)), 8_000)?.let { return it }
        runCatching {
            val scrollable = UiScrollable(UiSelector().scrollable(true))
            scrollable.scrollIntoView(UiSelector().text(label))
        }
        return device.wait(Until.findObject(By.text(label)), 5_000)
    }
}
