package cn.limpu.hita.ui.main.navigation

import cn.limpu.hita.R
import cn.limpu.hita.ui.main.MainTab

/** 「更多」页一级二级目录入口；顺序即页面展示顺序。 */
internal enum class MoreDirectory(
    val titleRes: Int,
    val iconRes: Int,
) {
    FUNCTION_EXTENSION(R.string.more_dir_function_extension, R.drawable.ic_baseline_toys_24),
    ACADEMIC_FUNCTIONS(R.string.navi_jw_title, R.drawable.ic_baseline_today_24),
    COURSE_RESOURCES(R.string.navi_course_resource_title, R.drawable.ic_baseline_search_24),
    SETTINGS(R.string.more_dir_settings, R.drawable.ic_menu_settings),
}

internal object MoreNavigationModel {

    /**
     * 「底部功能」小字说明列出它管理的模块（待办、资讯、助手），而不是只列当前已开启的底栏项：
     * 旧写法在默认只开待办时只显示「待办」，漏掉了「助手」（以及已登录时的「资讯」）。
     */
    fun bottomFeaturesSummary(
        homeworkLabel: String,
        infoLabel: String,
        agentLabel: String,
        infoVisible: Boolean,
        separator: String,
    ): String = listOfNotNull(
        homeworkLabel,
        infoLabel.takeIf { infoVisible },
        agentLabel,
    ).joinToString(separator)

    /** 新公告未读时驱动汉堡按钮、更多 Tab 与抽屉公告行的红点。 */
    fun noticeDotVisible(unreadCount: Int): Boolean = unreadCount > 0

    fun tabDotLabelRes(tab: MainTab): Int = when (tab) {
        MainTab.TIMETABLE -> R.string.timetable_check_pending
        MainTab.NAVIGATION -> R.string.notice_unread_dot
        else -> R.string.main_info_unread
    }
}
