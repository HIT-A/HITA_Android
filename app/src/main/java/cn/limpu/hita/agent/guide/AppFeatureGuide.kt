package cn.limpu.hita.agent.guide

import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.ui.main.navigation.AcademicFunctionItem
import cn.limpu.hita.ui.main.navigation.CampusExtension
import cn.limpu.hita.ui.main.navigation.MoreDirectory
import cn.limpu.hita.ui.main.navigation.MoreVisibilityPolicy

/** 与 More 页真实可见性策略绑定的功能标识，避免指南里另抄一份规则后漂移。 */
enum class MoreRuleKey {
    TIMETABLE_MANAGER,
    FUNCTION_EXTENSION,
    ACADEMIC_ROOT,
    MORE_RESOURCES_ROOT,
    SETTINGS_ROOT,
    CAMPUS_CARD,
    SILENT_POD,
    LIBRARY,
    LAB_CENTER,
    BENBU_CAMPUS_CARD,
    BENBU_LIBRARY,
    WEIHAI_CAMPUS_CARD,
    WEIHAI_LIBRARY,
    TEACHING_EVALUATION,
    MORE_FEATURES,
    ACADEMIC_EXAM,
    ACADEMIC_SCORE,
    ACADEMIC_SHENZHEN_GRADE_DETAIL,
    ACADEMIC_EMPTY_CLASSROOM,
    ACADEMIC_CREDIT_OR_PLAN,
    ACADEMIC_WEIHAI_OPEN_LAB,
    ACADEMIC_COURSE_CATALOG,
    QUERY_RESOURCES,
    SUBMIT_RESOURCE_PR,
    USEFUL_LINKS,
    CAMPUS_CONTACTS,
    COURSE_REMINDER,
    LIVE_COURSE,
    USAGE_ANALYTICS,
    ATRUST,
    RESET_SETTINGS,
}

data class AppGuideEntry(
    val id: String,
    val title: String,
    val path: String,
    val summary: String,
    val loginRequired: Boolean,
    val campusNote: String,
    val keywords: List<String>,
    val moreRule: MoreRuleKey? = null,
    val extraAllowedCampuses: Set<EASToken.Campus>? = null,
) {
    /** 当前账号下入口/功能是否对用户可见，直接复用真实 More 策略函数计算。 */
    fun isVisibleNow(
        loggedIn: Boolean,
        campus: EASToken.Campus,
        stutype: EASToken.TYPE = EASToken.TYPE.UNDERGRAD,
    ): Boolean {
        val token = EASToken().apply {
            this.campus = campus
            this.stutype = stutype
            if (loggedIn) accessToken = "guide-scope-check"
            stuId = if (loggedIn) "guide-identity" else null
        }
        val baseVisible: Boolean = when (moreRule) {
            MoreRuleKey.TIMETABLE_MANAGER,
            MoreRuleKey.FUNCTION_EXTENSION,
            MoreRuleKey.MORE_RESOURCES_ROOT,
            MoreRuleKey.SETTINGS_ROOT,
            MoreRuleKey.MORE_FEATURES,
            MoreRuleKey.QUERY_RESOURCES,
            MoreRuleKey.SUBMIT_RESOURCE_PR,
            MoreRuleKey.COURSE_REMINDER,
            MoreRuleKey.LIVE_COURSE,
            MoreRuleKey.USAGE_ANALYTICS,
            MoreRuleKey.RESET_SETTINGS,
            -> true

            MoreRuleKey.ACADEMIC_ROOT -> MoreDirectory.ACADEMIC_FUNCTIONS in MoreVisibilityPolicy.topDirectories(loggedIn)
            MoreRuleKey.CAMPUS_CONTACTS -> MoreVisibilityPolicy.showCampusContacts(loggedIn)
            MoreRuleKey.USEFUL_LINKS -> MoreVisibilityPolicy.showUsefulLinks(loggedIn)
            MoreRuleKey.ATRUST -> MoreVisibilityPolicy.showATrust(true, loggedIn, campus)
            MoreRuleKey.CAMPUS_CARD -> CampusExtension.CAMPUS_CARD in CampusExtension.available(campus, loggedIn)
            MoreRuleKey.SILENT_POD -> CampusExtension.SILENT_POD in CampusExtension.available(campus, loggedIn)
            MoreRuleKey.LIBRARY -> CampusExtension.LIBRARY in CampusExtension.available(campus, loggedIn)
            MoreRuleKey.LAB_CENTER -> CampusExtension.LAB_CENTER in CampusExtension.available(campus, loggedIn)
            MoreRuleKey.BENBU_CAMPUS_CARD -> CampusExtension.BENBU_CAMPUS_CARD in CampusExtension.available(campus, loggedIn)
            MoreRuleKey.BENBU_LIBRARY -> CampusExtension.BENBU_LIBRARY in CampusExtension.available(campus, loggedIn)
            MoreRuleKey.WEIHAI_CAMPUS_CARD -> CampusExtension.WEIHAI_CAMPUS_CARD in CampusExtension.available(campus, loggedIn)
            MoreRuleKey.WEIHAI_LIBRARY -> CampusExtension.WEIHAI_LIBRARY in CampusExtension.available(campus, loggedIn)
            MoreRuleKey.TEACHING_EVALUATION -> MoreVisibilityPolicy.showTeachingEvaluation(loggedIn, campus)
            MoreRuleKey.ACADEMIC_EXAM -> AcademicFunctionItem.EXAM in MoreVisibilityPolicy.academicFunctions(loggedIn, token)
            MoreRuleKey.ACADEMIC_SCORE -> AcademicFunctionItem.SCORE in MoreVisibilityPolicy.academicFunctions(loggedIn, token)
            MoreRuleKey.ACADEMIC_SHENZHEN_GRADE_DETAIL ->
                AcademicFunctionItem.SHENZHEN_GRADE_DETAIL in MoreVisibilityPolicy.academicFunctions(loggedIn, token)
            MoreRuleKey.ACADEMIC_EMPTY_CLASSROOM ->
                AcademicFunctionItem.EMPTY_CLASSROOM in MoreVisibilityPolicy.academicFunctions(loggedIn, token)
            MoreRuleKey.ACADEMIC_CREDIT_OR_PLAN ->
                AcademicFunctionItem.CREDIT_OR_PLAN in MoreVisibilityPolicy.academicFunctions(loggedIn, token)
            MoreRuleKey.ACADEMIC_WEIHAI_OPEN_LAB ->
                AcademicFunctionItem.WEIHAI_OPEN_LAB in MoreVisibilityPolicy.academicFunctions(loggedIn, token)
            MoreRuleKey.ACADEMIC_COURSE_CATALOG ->
                AcademicFunctionItem.COURSE_CATALOG in MoreVisibilityPolicy.academicFunctions(loggedIn, token)
            null -> (!loginRequired || loggedIn) && (extraAllowedCampuses == null || (loggedIn && campus in extraAllowedCampuses))
        }
        val extraOk = extraAllowedCampuses == null || (loggedIn && campus in extraAllowedCampuses)
        return baseVisible && extraOk
    }
}

/**
 * 随应用代码维护的 HITA 安卓端功能与规则知识目录，供 ReAct `query_app_guide` 检索。
 * More 相关条目的当前可见性直接调用 [MoreVisibilityPolicy] 与 [CampusExtension]，与界面同源。
 */
object AppFeatureGuide {

    val entries: List<AppGuideEntry> = listOf(
        AppGuideEntry(
            id = "tab_today", title = "今日页", path = "底部「今日」",
            summary = "展示今日课程、近期安排、待办卡片等概览。今日入口始终显示；待办卡片受待办开关控制。",
            loginRequired = false, campusNote = "三校区通用",
            keywords = listOf("今日", "首页", "概览", "today"),
        ),
        AppGuideEntry(
            id = "tab_timetable", title = "主课表页", path = "底部「时间表」",
            summary = "显示当前 DisplayScope 对应的本地课表（单课表或组合课表整体），未登录也可查看本地已导入课表；顶部可切换显示目标与周次。",
            loginRequired = false, campusNote = "三校区通用",
            keywords = listOf("课表", "时间表", "周课表", "timetable"),
        ),
        AppGuideEntry(
            id = "tab_homework", title = "待办页", path = "底部「待办」（在「更多 → 功能扩展 → 底部功能」开关）",
            summary = "按截止日期分组管理本地待办，默认开启，可关闭隐藏底栏入口但保留任务数据。深圳登录教务后可在对应入口关联 Grader 作业，GeniusTA 单独登录。",
            loginRequired = false, campusNote = "三校区通用（Grader 仅深圳教务登录）",
            keywords = listOf("待办", "作业", "homework", "截止"),
        ),
        AppGuideEntry(
            id = "tab_agent", title = "AI 助手入口", path = "底部「助手」或在「更多 → 功能扩展 → 底部功能」开启",
            summary = "助手 Tab 默认关闭，在底部功能里打开开关后出现在底栏。未登录时也可对话，但只能使用公开搜索/课程资料/App 指南等能力，查不到成绩、个人课表明细、好友课表与校园通讯录。",
            loginRequired = false, campusNote = "三校区通用",
            keywords = listOf("助手", "AI", "agent", "机器人", "智能"),
        ),
        AppGuideEntry(
            id = "tab_info", title = "资讯 Tab", path = "底部「资讯」（教务登录后开启对应底部功能开关）",
            summary = "教务登录后才在底部出现；深圳包含 HOA 博客与校园通知门户，本部与威海为校园通知。未登录即使打开了开关也不显示。",
            loginRequired = true, campusNote = "登录后三校区可用（博客仅深圳）",
            keywords = listOf("资讯", "通知", "博客", "blog", "news"),
        ),
        AppGuideEntry(
            id = "more_timetable_manager", title = "课表管理", path = "「更多」→「课表管理」",
            summary = "本地多课表与组合管理、手动建课表、导入课表、好友课表与分享入口都在这里。课表管理入口未登录可见；从教务系统导入需要登录对应校区教务。",
            loginRequired = false, campusNote = "三校区通用（教务导入需登录）",
            keywords = listOf("课表管理", "导入课表", "新建课表", "课表列表"), moreRule = MoreRuleKey.TIMETABLE_MANAGER,
        ),
        AppGuideEntry(
            id = "more_function_extension", title = "功能扩展目录", path = "「更多」→「功能扩展」",
            summary = "包含按校区隔离的校园扩展（深圳校园卡/静音舱/大学城图书馆/电子实验中心；本部校园卡/图书馆；威海校园卡/图书馆）、评教（仅深圳已登录，位于上方扩展组与底部功能组之间并各留分组间距）以及「底部功能」开关（待办/资讯/助手）。目录本身未登录可见；扩展与评教需对应校区登录。",
            loginRequired = false, campusNote = "三校区通用（扩展与评教按校区与登录态过滤）", keywords = listOf("功能扩展", "扩展"),
            moreRule = MoreRuleKey.FUNCTION_EXTENSION,
        ),
        AppGuideEntry(
            id = "more_academic_root", title = "教务功能目录", path = "「更多」→「教务功能」",
            summary = "教务考试、成绩、空教室、个人培养方案/学分统计等教务查询目录。未登录时整个「教务功能」一级入口隐藏；登录后出现，目录内再按账号校区/培养类型过滤专属接口项。",
            loginRequired = true, campusNote = "登录后三校区可见目录", keywords = listOf("教务功能", "教务"),
            moreRule = MoreRuleKey.ACADEMIC_ROOT,
        ),
        AppGuideEntry(
            id = "more_resources_root", title = "更多资源目录", path = "「更多」→「更多资源」",
            summary = "原「课程资源」改名为「更多资源」。查询资源、提交课程资料 PR、实用网址（登录可见）和校园通讯录（登录可见）在同一分组卡片内紧密相连排列，不再单独隔开。",
            loginRequired = false, campusNote = "三校区通用（部分条目需登录）",
            keywords = listOf("更多资源", "课程资源", "资源目录"), moreRule = MoreRuleKey.MORE_RESOURCES_ROOT,
        ),
        AppGuideEntry(
            id = "more_settings_root", title = "设置目录", path = "「更多」→「设置」",
            summary = "课程提醒、实时课程、使用统计、重置本地设置与（深圳登录时的）aTrust 设置。目录本身未登录可见。",
            loginRequired = false, campusNote = "三校区通用", keywords = listOf("设置", "设置目录"),
            moreRule = MoreRuleKey.SETTINGS_ROOT,
        ),
        AppGuideEntry(
            id = "ext_campus_card", title = "校园卡（深圳）", path = "「更多」→「功能扩展」→「校园卡」",
            summary = "深圳校区一卡通服务，依赖深圳独立门户会话。仅深圳校区且已登录时显示；本部/威海有各自独立的校园卡入口，不混用会话。",
            loginRequired = true, campusNote = "仅深圳校区且已登录", keywords = listOf("校园卡", "一卡通", "饭卡", "深圳校园卡"),
            moreRule = MoreRuleKey.CAMPUS_CARD,
        ),
        AppGuideEntry(
            id = "ext_silent_pod", title = "静音舱", path = "「更多」→「功能扩展」→「静音舱」",
            summary = "深圳校区静音舱/静音室服务。仅深圳校区且已登录时显示。",
            loginRequired = true, campusNote = "仅深圳校区且已登录", keywords = listOf("静音舱", "静音室"),
            moreRule = MoreRuleKey.SILENT_POD,
        ),
        AppGuideEntry(
            id = "ext_library", title = "大学城图书馆（深圳）", path = "「更多」→「功能扩展」→「大学城图书馆」",
            summary = "深圳大学城图书馆在馆人数与空间占用查询服务。仅深圳校区且已登录时显示；本部/威海有各自的图书馆扩展入口。",
            loginRequired = true, campusNote = "仅深圳校区且已登录", keywords = listOf("图书馆", "大学城图书馆"),
            moreRule = MoreRuleKey.LIBRARY,
        ),
        AppGuideEntry(
            id = "ext_lab_center", title = "电子实验中心", path = "「更多」→「功能扩展」→「电子实验中心」",
            summary = "本部/深圳相关实验服务中以深圳实验中心门户会话接入的扩展入口，代码仅允许深圳已登录账号显示。",
            loginRequired = true, campusNote = "仅深圳校区且已登录", keywords = listOf("电子实验", "实验中心"),
            moreRule = MoreRuleKey.LAB_CENTER,
        ),
        AppGuideEntry(
            id = "ext_benbu_campus_card", title = "校园卡（本部）", path = "「更多」→「功能扩展」→「校园卡」",
            summary = "本部一卡通余额与消费流水查询，在本部门户 i.hit.edu.cn 页面会话内读取并校验学号一致。仅本部校区且已登录时显示，与深圳/威海扩展完全隔离。",
            loginRequired = true, campusNote = "仅本部校区且已登录", keywords = listOf("本部校园卡", "校园卡", "一卡通", "余额"),
            moreRule = MoreRuleKey.BENBU_CAMPUS_CARD,
        ),
        AppGuideEntry(
            id = "ext_benbu_library", title = "图书馆（本部）", path = "「更多」→「功能扩展」→「图书馆」",
            summary = "本部图书馆开馆时间、公告、馆藏 OPAC 检索与读者服务入口（公共 HTTPS 数据，无需读者登录）。仅本部校区且教务已登录时在功能扩展显示。",
            loginRequired = true, campusNote = "仅本部校区且已登录", keywords = listOf("本部图书馆", "图书馆", "馆藏", "开馆时间"),
            moreRule = MoreRuleKey.BENBU_LIBRARY,
        ),
        AppGuideEntry(
            id = "ext_weihai_campus_card", title = "校园卡（威海）", path = "「更多」→「功能扩展」→「校园卡」",
            summary = "威海校园卡余额查询，在威海缴费平台页面会话内读取并校验学号一致。仅威海校区且已登录时显示，与深圳/本部扩展完全隔离。",
            loginRequired = true, campusNote = "仅威海校区且已登录", keywords = listOf("威海校园卡", "校园卡", "一卡通", "缴费平台"),
            moreRule = MoreRuleKey.WEIHAI_CAMPUS_CARD,
        ),
        AppGuideEntry(
            id = "ext_weihai_library", title = "图书馆（威海）", path = "「更多」→「功能扩展」→「图书馆」",
            summary = "威海图书馆开馆时间、公告、馆藏 OPAC 检索与馆内服务入口（公共页面数据，馆藏检索建议校园网）。仅威海校区且教务已登录时在功能扩展显示。",
            loginRequired = true, campusNote = "仅威海校区且已登录", keywords = listOf("威海图书馆", "图书馆", "馆藏", "开馆时间"),
            moreRule = MoreRuleKey.WEIHAI_LIBRARY,
        ),
        AppGuideEntry(
            id = "ext_teaching_evaluation", title = "评教", path = "「更多」→「功能扩展」→「评教」",
            summary = "深圳麦可思教学评价（hitsz.mycospxk.com）：查看评教任务与进度、按教师填写问卷、快捷标签、暂存草稿与确认提交。位于功能扩展上方校区扩展组与下方底部功能组之间，上下均保留分组间距。仅深圳校区且已登录显示；进入后需统一身份认证登录评教平台。",
            loginRequired = true, campusNote = "仅深圳校区且已登录", keywords = listOf("评教", "教学评价", "评价问卷", "麦可思"),
            moreRule = MoreRuleKey.TEACHING_EVALUATION,
        ),
        AppGuideEntry(
            id = "ext_more_features", title = "底部功能开关", path = "「更多」→「功能扩展」→「底部功能」",
            summary = "开关底栏的待办、资讯、助手三个模块。待办和助手开关始终可见；资讯开关仅在已登录（MainTab.showsInfo）时显示。",
            loginRequired = false, campusNote = "三校区通用（资讯开关需登录）",
            keywords = listOf("底部功能", "开关助手", "开关资讯", "隐藏待办"), moreRule = MoreRuleKey.MORE_FEATURES,
        ),
        AppGuideEntry(
            id = "jw_exam", title = "考试安排", path = "「更多」→「教务功能」→「考试安排」（教务登录后）",
            summary = "查询教务考试列表与详情，支持导入课表与考试备忘录。教务登录后入口才显示；进入页面支持会话校验与重登。",
            loginRequired = true, campusNote = "登录后三校区可用", keywords = listOf("考试安排", "考试查询", "考场", "考试时间"),
            moreRule = MoreRuleKey.ACADEMIC_EXAM,
        ),
        AppGuideEntry(
            id = "jw_score", title = "成绩查询", path = "「更多」→「教务功能」→「成绩查询」（教务登录后）",
            summary = "查询学期成绩与官方汇总（平均学分绩、GPA、排名、学分等）。登录后才显示入口；未登录不展示个人成绩。",
            loginRequired = true, campusNote = "登录后三校区可用", keywords = listOf("成绩查询", "查成绩", "GPA", "绩点"),
            moreRule = MoreRuleKey.ACADEMIC_SCORE,
        ),
        AppGuideEntry(
            id = "jw_sz_grade_detail", title = "个人成绩明细（深圳）", path = "「更多」→「教务功能」→「个人成绩明细」",
            summary = "深圳 Web 教务个人分项成绩明细与成绩分析。接口为深圳专属：仅深圳账号且已登录时显示；本部/威海账号或未登录不显示。",
            loginRequired = true, campusNote = "仅深圳校区且已登录", keywords = listOf("个人成绩明细", "分项得分", "成绩明细", "权重折算"),
            moreRule = MoreRuleKey.ACADEMIC_SHENZHEN_GRADE_DETAIL,
        ),
        AppGuideEntry(
            id = "jw_empty_classroom", title = "空教室查询", path = "「更多」→「教务功能」→「空教室」（教务登录后）",
            summary = "按学期、教学周、教学楼实时查询教务空闲教室，需要教务会话。登录后才显示入口。",
            loginRequired = true, campusNote = "登录后三校区可用", keywords = listOf("空教室", "自习室", "空闲教室", "哪里自习"),
            moreRule = MoreRuleKey.ACADEMIC_EMPTY_CLASSROOM,
        ),
        AppGuideEntry(
            id = "jw_credit_plan", title = "培养方案（深圳）/ 学分统计（其他校区）", path = "「更多」→「教务功能」→「培养方案」或「学分统计」",
            summary = "深圳账号显示「培养方案」（个人培养方案完成度与课组），其他校区显示「学分统计」。均属于个人教务数据，登录后才显示入口。",
            loginRequired = true, campusNote = "登录后可见（标题按校区不同）", keywords = listOf("培养方案", "学分统计", "学分要求", "毕业学分"),
            moreRule = MoreRuleKey.ACADEMIC_CREDIT_OR_PLAN,
        ),
        AppGuideEntry(
            id = "jw_open_lab", title = "开放实验导入（威海本科）", path = "「更多」→「教务功能」→「开放实验导入」",
            summary = "威海本科开放实验选课导入本地课表。仅威海校区、本科生、已登录且具备教学身份（学号/账号标识）时显示。",
            loginRequired = true, campusNote = "仅威海本科已登录且有教学身份", keywords = listOf("开放实验", "实验导入", "实验室选课"),
            moreRule = MoreRuleKey.ACADEMIC_WEIHAI_OPEN_LAB,
        ),
        AppGuideEntry(
            id = "jw_catalog", title = "课程浏览和选课 / 研究生课程目录", path = "「更多」→「教务功能」→「课程浏览和选课」（深圳）或「研究生课程目录」（威海研究生）",
            summary = "原深圳课程浏览已合并选课并改名为「课程浏览和选课」：教务返回选课开放时可勾选或直接选课并自动核对结果，未开放或教务未确认开放时仅可浏览课程；支持选课记录查询与结果核对。威海研究生仍显示只读「研究生课程目录」。本部及威海本科不显示此入口。",
            loginRequired = true, campusNote = "仅深圳已登录或威海研究生已登录", keywords = listOf("课程浏览和选课", "课程浏览", "深圳课程浏览", "选课", "选课目录", "研究生课程目录", "开课查询"),
            moreRule = MoreRuleKey.ACADEMIC_COURSE_CATALOG,
        ),
        AppGuideEntry(
            id = "res_query", title = "查询资源", path = "「更多」→「更多资源」→「查询资源」",
            summary = "统一搜索三个校区公开课程资料（HOA/HITCS/薪火），无需教务登录即可使用。",
            loginRequired = false, campusNote = "跨校区公开资料，三校区通用", keywords = listOf("查询资源", "搜资料", "课程资源"),
            moreRule = MoreRuleKey.QUERY_RESOURCES,
        ),
        AppGuideEntry(
            id = "res_pr", title = "提交课程资料 PR", path = "「更多」→「更多资源」→「提交课程资料 PR」",
            summary = "选择课程向 HOA/HITCS 等公开课程资料项目提交补充内容（追加型投稿）。未登录也可进入选择课程。",
            loginRequired = false, campusNote = "公开资料贡献", keywords = listOf("提交PR", "投稿", "课程资料PR"),
            moreRule = MoreRuleKey.SUBMIT_RESOURCE_PR,
        ),
        AppGuideEntry(
            id = "res_useful_links", title = "实用网址", path = "「更多」→「更多资源」→「实用网址」",
            summary = "校内常用网站分组（教学/事务/网络/资源），按当前登录校区展示深圳、本部或威海对应网址组。仅登录后可见入口，点按打开、长按复制。",
            loginRequired = true, campusNote = "登录后按校区展示对应网址", keywords = listOf("实用网址", "校内网站", "常用网址", "官网入口"),
            moreRule = MoreRuleKey.USEFUL_LINKS,
        ),
        AppGuideEntry(
            id = "res_campus_contacts", title = "校园通讯录", path = "「更多」→「更多资源」→「校园通讯录」",
            summary = "深圳/哈尔滨校本部/威海三校区的部门、运营商（电信/移动/联通等）、部门科室与具名人员电话速查（内置离线快照）。仅登录后显示入口；登录哪个校区账号就只能查看哪个校区通讯录，不跨校区混查。支持部门分类筛选、拼音/首字母/汉拼混写/称谓/办事场景/电话搜索、常用场景一键查询、一键拨号与联系人名片复制。",
            loginRequired = true, campusNote = "登录后仅当前账号所属校区可见", keywords = listOf("校园通讯录", "电话", "联系方式", "部门电话", "老师电话", "运营商", "电信", "移动", "联通", "热线", "找谁"),
            moreRule = MoreRuleKey.CAMPUS_CONTACTS,
        ),
        AppGuideEntry(
            id = "set_reminder", title = "课程提醒", path = "「更多」→「设置」→「课程提醒」",
            summary = "基于本地课表 EventItem 的上课提醒开关与提前分钟规则设置，本地数据驱动，未登录也可配置。",
            loginRequired = false, campusNote = "三校区通用", keywords = listOf("课程提醒", "课前提醒", "提醒时间"),
            moreRule = MoreRuleKey.COURSE_REMINDER,
        ),
        AppGuideEntry(
            id = "set_live_course", title = "实时课程与强提醒", path = "「更多」→「设置」→「实时课程」",
            summary = "上课前 10 分钟显示课程状态；开启后可展开强提醒模式与系统通知权限入口。读取本地 TimetableRepository 课表数据，未登录也可开关。",
            loginRequired = false, campusNote = "三校区通用", keywords = listOf("实时课程", "强提醒", "前台守护", "灵动岛"),
            moreRule = MoreRuleKey.LIVE_COURSE,
        ),
        AppGuideEntry(
            id = "set_analytics", title = "使用统计开关", path = "「更多」→「设置」→「使用统计」",
            summary = "匿名使用统计的开启与关闭（可关闭）。应用级偏好，与校区无关。",
            loginRequired = false, campusNote = "三校区通用", keywords = listOf("使用统计", "匿名统计", "埋点", "隐私"),
            moreRule = MoreRuleKey.USAGE_ANALYTICS,
        ),
        AppGuideEntry(
            id = "set_atrust", title = "aTrust 设置（深圳）", path = "「更多」→「设置」→「aTrust」（深圳登录且构建包含 aTrust SDK 时）",
            summary = "深圳校园网 aTrust VPN 设置。需构建包含 aTrust SDK（ATRUST_SDK_ENABLED），且账号已登录并属于深圳校区才显示。",
            loginRequired = true, campusNote = "仅深圳校区已登录且构建带 aTrust SDK", keywords = listOf("atrust", "VPN", "深信服", "校园网VPN"),
            moreRule = MoreRuleKey.ATRUST,
        ),
        AppGuideEntry(
            id = "set_reset", title = "重置本地设置", path = "「更多」→「设置」→「重置本地设置」",
            summary = "恢复提醒、显示范围、搜索历史等默认偏好；不会清除课表、课程、账号或退出登录状态。",
            loginRequired = false, campusNote = "三校区通用", keywords = listOf("重置本地设置", "恢复默认", "清空设置"),
            moreRule = MoreRuleKey.RESET_SETTINGS,
        ),
        // ── 课表管理与进阶功能规则 ──
        AppGuideEntry(
            id = "feature_display_scope", title = "课表显示目标 DisplayScope（单课表/组合课表）",
            path = "主课表页顶部下拉切换显示目标（在「课表管理」中新建/管理课表与分组）",
            summary = "主课表显示目标可以是单份课表，也可以是一个组合课表整体；选择持久化保存，并同时驱动主课表网格、今日时间线、小组件、课程提醒以及 Agent 的 get_timetable/search_timetable 默认查询范围。持久化目标失效（课表或组被删/组无成员）会自动回落到默认目标。",
            loginRequired = false, campusNote = "本地功能，三校区通用",
            keywords = listOf("DisplayScope", "显示目标", "组合课表", "课表分组", "同屏显示", "顶栏下拉"),
        ),
        AppGuideEntry(
            id = "feature_share_token", title = "离线课表分享（HITA1 口令 / ICS）",
            path = "课表分享页 / 课表主页「分享与好友」→「生成口令」或导出",
            summary = "HITA1 口令是 Base64URL(GZIP(JSON)) 文本，不加密不签名，只在本机解码不经过后端。FULL 完整模式含课程名与地点；BUSY 仅忙闲模式只含合并后的占用时间段、不含课程名和地点。多口令分享过长会自动改发 .txt 附件。分享的是生成时快照，后续课表修改不会自动同步给好友。",
            loginRequired = false, campusNote = "本地与离线功能",
            keywords = listOf("分享课表", "HITA1", "口令", "ICS", "FULL", "BUSY", "忙闲模式", "导出"),
        ),
        AppGuideEntry(
            id = "feature_friend_import_compare", title = "好友课表导入与课表对比",
            path = "「课表管理」→ 好友课表 / 课表主页「分享与好友」→「课表对比」",
            summary = "粘贴含一个口令的聊天文本可预览并确认导入好友快照（内容变化需确认替换，保留本地备注）。对比在独立页面进行：可选多份我的课表（或组合）与多位好友，判定共同空闲与同节冲突。共同空闲=双方在该节都无课；只比较 CLASS 课程，不含考试活动；作息起止结构必须完全一致才能同组对比，不同结构拒绝并提示。好友数据是已保存快照，不是实时联网同步。",
            loginRequired = false, campusNote = "本地与离线功能",
            keywords = listOf("好友课表", "导入口令", "共同空闲", "课表对比", "冲突", "朋友课表"),
        ),
        AppGuideEntry(
            id = "feature_source_sync", title = "教务课表刷新与调课确认",
            path = "主课表下拉刷新 / 课表详情刷新（需登录教务）",
            summary = "教务课表刷新按 (ownerKey, timetableId) 基线比对差异：新增/变更需确认后按 occurrence 写入；删除有 3 次观察/48 小时移除门，避免一次拉取失败误删；用户手动编辑过的个人课程受保护不被静默覆盖；手动源检查不会直接改课表或考试。课程时间或节次变化提交后会重排课程提醒。",
            loginRequired = true, campusNote = "登录教务后使用",
            keywords = listOf("调课", "刷新课表", "同步课表", "调课确认", "课程被删"),
        ),
        AppGuideEntry(
            id = "feature_periods_schedule", title = "节次作息（本科默认 12 节）",
            path = "课表设置/导入时的作息表（CampusDefaultSchedule 与 TimetablePreferenceSource）",
            summary = "本科默认按当前校区的 12 节作息兜底（深圳、本部、威海各自默认表互不混用）；研究生有独立的 12 节默认表。一旦用户手动编辑过作息（SP 写入 class_num），系统原样保留用户作息不再自动覆盖。周次计算固定按 Asia/Shanghai 周一零点归一。",
            loginRequired = false, campusNote = "按校区区分本科默认表",
            keywords = listOf("12节", "节次时间", "作息表", "第几节几点", "上课时间"),
        ),
        AppGuideEntry(
            id = "rule_score_query", title = "成绩查询通道与异常规则",
            path = "「更多」→「教务功能」→「成绩查询」",
            summary = "深圳成绩优先走本研 API，API 认证过期返回 NOT_LOGGED_IN；HTTP 403 受限且已有网页会话时回退深圳 Web 成绩接口（apiDenied 状态与纯网页会话过期区分展示，纯网页过期才提示重新登录并保留缓存成绩与时间）。只有完整合法成绩响应才写回按 ownerKey 隔离的成绩缓存；GPA 与平均学分绩展示教务返回原值，不用百分制自行换算冒充 GPA。本部与威海分别走各自 EAS 解析器。",
            loginRequired = true, campusNote = "登录教务后可用（深圳 API/网页双通道）",
            keywords = listOf("成绩规则", "403", "成绩缓存", "GPA怎么算", "网页过期", "成绩不更新"),
        ),
        AppGuideEntry(
            id = "rule_campus_account", title = "教务登录态与三校区身份",
            path = "顶栏头像 / 侧边栏账号头部进入教务登录",
            summary = "EASToken 保存所属校区（SHENZHEN/BENBU/WEIHAI）与登录凭据；未登录时 token.campus 虽默认 SHENZHEN 但 isLogin=false，应用按 isLogin 判定登录门禁，不会把未登录用户当成深圳登录用户。切换账号/校区/培养类型会更新 token 并使旧会话请求失效。退出教务后课表/待办/个人日程仍保留在本机。",
            loginRequired = false, campusNote = "三校区账号",
            keywords = listOf("未登录", "校区切换", "退出登录", "切换校区", "默认深圳"),
        ),
    )

    /** 按相关度对功能指南做离线关键词检索；query 为空时返回顶层目录概览。 */
    fun search(query: String?, limit: Int = 8): List<AppGuideEntry> {
        val trimmed = query?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return entries.take(limit.coerceIn(1, entries.size))
        }
        val tokens = trimmed.split(Regex("[\\s，,、/]+")).map { it.lowercase() }.filter { it.isNotEmpty() }
        val scored = entries.map { entry ->
            val title = entry.title.lowercase()
            val path = entry.path.lowercase()
            val summary = entry.summary.lowercase()
            val keywords = entry.keywords.map { it.lowercase() }
            var score = 0
            for (token in tokens) {
                var tokenHit = false
                if (title == token) {
                    score += 120
                    tokenHit = true
                } else if (title.contains(token)) {
                    score += 60
                    tokenHit = true
                }
                if (keywords.any { it == token }) {
                    score += 90
                    tokenHit = true
                } else if (keywords.any { it.contains(token) || (token.length >= 2 && token.contains(it)) }) {
                    score += 50
                    tokenHit = true
                }
                if (path.contains(token)) {
                    score += 35
                    tokenHit = true
                }
                if (summary.contains(token)) {
                    score += 20
                    tokenHit = true
                }
                if (!tokenHit) return@map (entry to 0)
            }
            entry to score
        }
        return scored.filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(limit.coerceIn(1, 30))
            .map { it.first }
    }
}
