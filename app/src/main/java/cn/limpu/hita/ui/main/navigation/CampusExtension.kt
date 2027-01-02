package cn.limpu.hita.ui.main.navigation

import cn.limpu.hita.R
import cn.limpu.hita.data.model.eas.EASToken

/**
 * 「功能扩展」上方分组的校园服务入口。
 *
 * 各校区拥有独立扩展项，互不混用：
 * - 深圳：校园卡、静音舱、大学城图书馆、电子实验中心（深圳独立门户会话）；
 * - 本部：本部校园卡、本部图书馆（i.hit.edu.cn 与 lib.hit.edu.cn）；
 * - 威海：威海校园卡、威海图书馆（sinojy 缴费平台与 lib.hitwh.edu.cn）。
 */
enum class CampusExtension(
    val titleRes: Int,
    val subtitleRes: Int,
    val iconRes: Int,
) {
    CAMPUS_CARD(
        titleRes = R.string.extension_campus_card_title,
        subtitleRes = R.string.extension_campus_card_subtitle,
        iconRes = R.drawable.ic_bx_credit,
    ),
    SILENT_POD(
        titleRes = R.string.extension_silent_pod_title,
        subtitleRes = R.string.extension_silent_pod_subtitle,
        iconRes = R.drawable.ic_baseline_access_time_24,
    ),
    LIBRARY(
        titleRes = R.string.extension_library_title,
        subtitleRes = R.string.extension_library_subtitle,
        iconRes = R.drawable.ic_baseline_search_24,
    ),
    LAB_CENTER(
        titleRes = R.string.extension_lab_center_title,
        subtitleRes = R.string.extension_lab_center_subtitle,
        iconRes = R.drawable.ic_baseline_done_24,
    ),
    BENBU_CAMPUS_CARD(
        titleRes = R.string.extension_campus_card_title,
        subtitleRes = R.string.extension_campus_card_subtitle,
        iconRes = R.drawable.ic_bx_credit,
    ),
    BENBU_LIBRARY(
        titleRes = R.string.extension_generic_library_title,
        subtitleRes = R.string.extension_library_subtitle,
        iconRes = R.drawable.ic_baseline_search_24,
    ),
    WEIHAI_CAMPUS_CARD(
        titleRes = R.string.extension_campus_card_title,
        subtitleRes = R.string.extension_campus_card_subtitle,
        iconRes = R.drawable.ic_bx_credit,
    ),
    WEIHAI_LIBRARY(
        titleRes = R.string.extension_generic_library_title,
        subtitleRes = R.string.extension_library_subtitle,
        iconRes = R.drawable.ic_baseline_search_24,
    ),
    ;

    companion object {
        private val SHENZHEN_EXTENSIONS = listOf(CAMPUS_CARD, SILENT_POD, LIBRARY, LAB_CENTER)
        private val BENBU_EXTENSIONS = listOf(BENBU_CAMPUS_CARD, BENBU_LIBRARY)
        private val WEIHAI_EXTENSIONS = listOf(WEIHAI_CAMPUS_CARD, WEIHAI_LIBRARY)

        /**
         * 按校区返回各自专属扩展列表；未登录（包括默认 campus 为深圳的未登录 token）返回空列表。
         * 三个校区列表两两不相交，防止跨校区入口或会话串用。
         */
        fun available(campus: EASToken.Campus?, loggedIn: Boolean): List<CampusExtension> {
            if (!loggedIn || campus == null) return emptyList()
            return when (campus) {
                EASToken.Campus.SHENZHEN -> SHENZHEN_EXTENSIONS
                EASToken.Campus.BENBU -> BENBU_EXTENSIONS
                EASToken.Campus.WEIHAI -> WEIHAI_EXTENSIONS
            }
        }
    }
}
