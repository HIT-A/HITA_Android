package cn.limpu.hita.ui.main.navigation

import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.canImportOpenLab
import cn.limpu.hita.ui.eas.catalog.courseCatalogMode

/** 「教务功能」二级页中的单个入口；纯标识枚举便于对可见性策略做 JVM 单测。 */
enum class AcademicFunctionItem {
    EXAM,
    SCORE,
    SHENZHEN_GRADE_DETAIL,
    EMPTY_CLASSROOM,
    CREDIT_OR_PLAN,
    WEIHAI_OPEN_LAB,
    COURSE_CATALOG,
}

/**
 * More 页各条目的登录与校区可见性规则（纯函数，不含 Compose 依赖）：
 * - 一级「教务功能」未登录整体隐藏；
 * - 教务子项、校园通讯录、实用网址、aTrust 未登录一律隐藏；
 * - 单一校区/培养类型专属接口条目在登录后仍保留原有校区/培养类型条件，避免误进取不到数据的页面。
 */
internal object MoreVisibilityPolicy {

    fun topDirectories(loggedIn: Boolean): List<MoreDirectory> =
        MoreDirectory.entries.filter { it != MoreDirectory.ACADEMIC_FUNCTIONS || loggedIn }

    fun showCampusContacts(loggedIn: Boolean): Boolean = loggedIn

    fun showUsefulLinks(loggedIn: Boolean): Boolean = loggedIn

    fun showATrust(atrackSdkEnabled: Boolean, loggedIn: Boolean, campus: EASToken.Campus): Boolean =
        atrackSdkEnabled && loggedIn && campus == EASToken.Campus.SHENZHEN

    /**
     * 评教为深圳麦可思教学质量管理平台（hitsz.mycospxk.com）专属，仅深圳校区已登录显示，
     * 位于上方校区扩展组与下方「底部功能」组之间。
     */
    fun showTeachingEvaluation(loggedIn: Boolean, campus: EASToken.Campus?): Boolean =
        loggedIn && campus == EASToken.Campus.SHENZHEN

    fun academicFunctions(loggedIn: Boolean, token: EASToken): List<AcademicFunctionItem> {
        if (!loggedIn) return emptyList()
        return buildList {
            add(AcademicFunctionItem.EXAM)
            add(AcademicFunctionItem.SCORE)
            if (token.campus == EASToken.Campus.SHENZHEN) {
                add(AcademicFunctionItem.SHENZHEN_GRADE_DETAIL)
            }
            add(AcademicFunctionItem.EMPTY_CLASSROOM)
            add(AcademicFunctionItem.CREDIT_OR_PLAN)
            if (token.canImportOpenLab()) {
                add(AcademicFunctionItem.WEIHAI_OPEN_LAB)
            }
            if (token.courseCatalogMode() != null) {
                add(AcademicFunctionItem.COURSE_CATALOG)
            }
        }
    }
}
