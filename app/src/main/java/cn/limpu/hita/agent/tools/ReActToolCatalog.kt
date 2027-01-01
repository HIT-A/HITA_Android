package cn.limpu.hita.agent.tools

/**
 * 单个 ReAct 工具的元数据（唯一事实来源）：
 * 工具目录决定注入系统提示词的清单与参数说明、UI trace 展示名、鉴权门禁、是否写操作以及是否进入回退汇总。
 */
data class ReActToolSpec(
    val name: String,
    val signature: String,
    val displayName: String,
    val description: String,
    val inputExample: String,
    val domain: String,
    val requiresLogin: Boolean,
    val isWrite: Boolean = false,
    val keepInSummary: Boolean = true,
)

object ReActToolCatalog {

    val defaultSpecs: List<ReActToolSpec> = listOf(
        ReActToolSpec(
            name = "get_timetable",
            signature = "get_timetable(date_offset: int, date: string, days: int, timetable_id: string)",
            displayName = "查询课表",
            description = "查询本人指定日期（或连续 days 天）的本地已导入课表安排，默认跟随主课表当前显示目标（单课表或组合课表）。返回课程/考试/活动名称、起止时间、地点、教师与类型。date_offset=0 今天、1 明天、-1 昨天；也可传 date=\"YYYY-MM-DD\"。只读已导入数据，不含未导入的课程。",
            inputExample = "{\"date_offset\":1,\"days\":1}",
            domain = "timetable",
            requiresLogin = true,
        ),
        ReActToolSpec(
            name = "add_activity",
            signature = "add_activity(name: string, day_offset: int, start_time: string, end_time: string, place: string)",
            displayName = "添加活动",
            description = "向本地日历/课表添加一条活动（写操作，必须经用户在确认弹窗中批准后才落盘）。start_time/end_time 必须是 HH:mm 字符串，不要使用毫秒时间戳。缺少名称、日期或起止时间时先问用户。",
            inputExample = "{\"name\":\"组会\",\"day_offset\":1,\"start_time\":\"15:00\",\"end_time\":\"16:00\",\"place\":\"A305\"}",
            domain = "timetable",
            requiresLogin = false,
            isWrite = true,
            keepInSummary = false,
        ),
        ReActToolSpec(
            name = "search_empty_classroom",
            signature = "search_empty_classroom(building: string, week: int, day_of_week: int, period: int)",
            displayName = "查询空教室",
            description = "实时查询教务系统的空闲教室（不是本地缓存，需要教务登录）。day_of_week 1-7 对应周一至周日，period 1-12。可传 building 缩小范围；省略条件时查询范围较大。返回空闲节次、容量与占用说明。",
            inputExample = "{\"building\":\"T\",\"week\":12,\"day_of_week\":3,\"period\":4}",
            domain = "academic",
            requiresLogin = true,
        ),
        ReActToolSpec(
            name = "search_course",
            signature = "search_course(query: string)",
            displayName = "搜索课程信息",
            description = "按课程名、课程代码或别名搜索 HOA 课程索引候选，返回 course_code、课程名、校区与教师。适合先用它定位课程代码；主要覆盖深圳 HOA 课程库，不等于读取课程 README 全文。公开数据，未登录也可用。",
            inputExample = "{\"query\":\"计算机网络\"}",
            domain = "resources",
            requiresLogin = false,
        ),
        ReActToolSpec(
            name = "get_course_detail",
            signature = "get_course_detail(course_code: string, start: int, end: int, query: string)",
            displayName = "读取课程详情",
            description = "按 course_code 读取课程 README、课程评价、章节与教师等详情（HOA 课程库，默认 campus=shenzhen）。长文默认每段最多 4000 字符，用 start/end 继续读取；可传 query 抽取相关片段。公开数据，未登录也可用。",
            inputExample = "{\"course_code\":\"COMP3003\",\"start\":0,\"end\":4000}",
            domain = "resources",
            requiresLogin = false,
        ),
        ReActToolSpec(
            name = "search_external_resource",
            signature = "search_external_resource(query: string)",
            displayName = "搜索课程资料",
            description = "跨 HOA（深圳）、HITCS（本部计算机资料）和薪火笔记社搜索公开课程资料、往年题、笔记与实验资料，返回入口与部分目录预览并生成资料卡片。薪火只给入口，HITCS 部分 Markdown 有预览，HOA 深度详情用 get_course_detail。",
            inputExample = "{\"query\":\"形式语言与自动机\"}",
            domain = "resources",
            requiresLogin = false,
        ),
        ReActToolSpec(
            name = "search_teacher",
            signature = "search_teacher(name: string)",
            displayName = "搜索教师信息",
            description = "按明确教师姓名查询教师主页、简介与研究方向。必须先有具体姓名，不要把课程名或学院名直接传入；不知道姓名时先通过课程详情、rag_search 或 web_search 找到姓名。公开数据。",
            inputExample = "{\"name\":\"秦阳\"}",
            domain = "resources",
            requiresLogin = false,
        ),
        ReActToolSpec(
            name = "web_search",
            signature = "web_search(query: string)",
            displayName = "网页搜索",
            description = "用公开网页搜索（博查）查官网、新闻、公开通知或外部资料摘要。返回摘要不是全文；拿到具体 URL 后如需精读用 crawl_page。query 是必填字符串参数名，不要写成 param。",
            inputExample = "{\"query\":\"哈工大 2026 校历\"}",
            domain = "web",
            requiresLogin = false,
        ),
        ReActToolSpec(
            name = "rag_search",
            signature = "rag_search(query: string)",
            displayName = "知识库查询",
            description = "语义检索校内知识库：规章制度、办事流程、学籍与培养经验、课程经验、校园生活等。召回结果可能宽泛，没召回不等于事实不存在；制度与流程问题可先查它，再用公开网页或官方渠道核实。",
            inputExample = "{\"query\":\"转专业申请条件与流程\"}",
            domain = "web",
            requiresLogin = false,
        ),
        ReActToolSpec(
            name = "search_timetable",
            signature = "search_timetable(keyword: string)",
            displayName = "搜索课表事件",
            description = "在当前显示目标对应的本地已导入课表事件中按课程名、教师、地点或活动名搜索（课程、考试、活动等）。适合问某门课什么时候上、某次考试安排在本地课表哪天。",
            inputExample = "{\"keyword\":\"数据结构\"}",
            domain = "timetable",
            requiresLogin = true,
        ),
        ReActToolSpec(
            name = "crawl_page",
            signature = "crawl_page(url: string, start: int, end: int)",
            displayName = "读取网页内容",
            description = "读取一个具体公开 URL 的正文文本；默认返回前 5000 字符并标注总长度，之后用 start/end 分页读取剩余部分。需要完整页面细节时使用，不要编造未读部分。",
            inputExample = "{\"url\":\"https://www.hitsz.edu.cn/21/list.htm\",\"start\":0,\"end\":5000}",
            domain = "web",
            requiresLogin = false,
        ),
        ReActToolSpec(
            name = "crawl_site",
            signature = "crawl_site(url: string, max_pages: int)",
            displayName = "爬取网站",
            description = "启动公开站点多页爬取任务（异步任务），返回 task_id，不会立刻给全部正文。用 max_pages 先小范围抓取，再用 crawl_status 查进度。",
            inputExample = "{\"url\":\"https://www.hitsz.edu.cn\",\"max_pages\":5}",
            domain = "web",
            requiresLogin = false,
        ),
        ReActToolSpec(
            name = "crawl_status",
            signature = "crawl_status(task_id: string)",
            displayName = "查询爬取状态",
            description = "查询 crawl_site 返回的 task_id 当前爬取状态与进度。只查任务状态，不负责发起新搜索。",
            inputExample = "{\"task_id\":\"xxx\"}",
            domain = "web",
            requiresLogin = false,
            keepInSummary = false,
        ),
        ReActToolSpec(
            name = "submit_review",
            signature = "submit_review(course_code: string, review_type: string, content: string, course_name: string, title: string, author_name: string, lecturer_name: string, teacher_name: string)",
            displayName = "提交课程评价",
            description = "提交课程评价、章节学习笔记或创建补充 PR（写操作，必须经用户确认弹窗批准后才预览与提交）。review_type 支持 lecturer（教师评价，需 lecturer_name，默认）、section（章节笔记，需 title）、course（课程评价，需 course_name）、course_teacher（需 course_name 与 teacher_name）、new_course（新建子课程，需 course_name）。用户说“写PR/写评价/记录课程笔记”用本工具，不是 add_activity。",
            inputExample = "{\"course_code\":\"COMP3003\",\"review_type\":\"lecturer\",\"lecturer_name\":\"李四\",\"content\":\"老师讲课清晰\",\"author_name\":\"张三\"}",
            domain = "resources",
            requiresLogin = false,
            isWrite = true,
            keepInSummary = false,
        ),
        // ── 本次新增的只读能力（7 个） ──
        ReActToolSpec(
            name = "get_app_context",
            signature = "get_app_context()",
            displayName = "读取当前环境与登录上下文",
            description = "读取当前时间与时区、是否登录；登录后还返回账号所属校区（shenzhen/benbu/weihai）与中文名、培养层次、当前教学周、当前主课表显示目标（单表/组合）及本地数据规模。未登录时只返回时间与未登录标记，不返回校区或任何个人数据。不确定“我是谁、现在第几周、在看哪张课表”时先调用。",
            inputExample = "{}",
            domain = "context",
            requiresLogin = false,
        ),
        ReActToolSpec(
            name = "list_timetables_and_groups",
            signature = "list_timetables_and_groups()",
            displayName = "列出课表与组合课表",
            description = "列出本人本地全部课表（id、名称、学期起止日期、所属分组、当前周次）、组合课表（id、名称、成员课表）以及当前生效的 DisplayScope 显示目标。用于回答“我有几张课表/组合里有哪些课表/这张课表第几周”，需要登录。",
            inputExample = "{}",
            domain = "timetable",
            requiresLogin = true,
        ),
        ReActToolSpec(
            name = "query_scores",
            signature = "query_scores(term: string, all_terms: bool, online: bool)",
            displayName = "查询成绩与学业汇总",
            description = "查询本人成绩明细与教务官方汇总（平均学分绩、GPA、排名、已获学分、通过门数——GPA 只返回教务原值，不自行换算）。term 可传学期 ID（如 2025-2026-2）或名称关键词，省略默认当前学期；all_terms=true 返回多个缓存学期；online 默认 true 优先拉最新并在失败时回落本人缓存且标 is_stale=true，online=false 只读本地缓存。只查当前登录账号本人数据，需要登录。",
            inputExample = "{\"term\":\"当前\",\"online\":true}",
            domain = "academic",
            requiresLogin = true,
        ),
        ReActToolSpec(
            name = "query_exams",
            signature = "query_exams(term: string, keyword: string, online: bool, include_local_timetable: bool, limit: int)",
            displayName = "查询考试安排",
            description = "查询考试安排，与人类考试页一致地合并教务远端考试与本地考试备忘录（按日期时间排序，标 origin），并单列当前显示课表中的考试类型事件供交叉核对。online 默认 true 拉最新，失败回落该账号考试快照并标 is_stale 与缓存时间。term 省略取当前学期，keyword 可筛课程/地点，limit 默认 30。需要登录。",
            inputExample = "{\"keyword\":\"英语\",\"online\":true}",
            domain = "academic",
            requiresLogin = true,
        ),
        ReActToolSpec(
            name = "query_friend_timetables",
            signature = "query_friend_timetables(friend: string, mode: string, week_offset: int)",
            displayName = "查询好友课表与共同空闲",
            description = "查询已导入本地的好友课表与共同空闲：friend 传好友备注/昵称关键词（省略返回好友列表）；mode 为 \"list\"（默认，列好友）、\"schedule\"（某周忙碌时间块，FULL 模式附课程名，BUSY 模式只有时间段绝不编造课名）、\"free_time\"（用课表对比引擎算本人当前显示目标与该好友的共同空闲节次，作息不兼容时如实返回错误）。周次按校园时区 Asia/Shanghai 周一午夜对齐，week_offset=0 本周、1 下周。需要登录，好友数据为本地已导入快照。",
            inputExample = "{\"friend\":\"张三\",\"mode\":\"free_time\",\"week_offset\":1}",
            domain = "timetable",
            requiresLogin = true,
        ),
        ReActToolSpec(
            name = "search_campus_contacts",
            signature = "search_campus_contacts(query: string, category: string, limit: int)",
            displayName = "校园通讯录",
            description = "查询当前登录校区的官方部门、运营商与师生联系方式（内置离线快照）。支持中文姓名、姓+称谓（李老师/朱处长）、拼音/首字母/汉拼混写（李zy、lzy）、办事场景（补办学生证、宿舍报修、报销、医保、心理咨询、报警急诊）、部门/学部/学院名、房间号、电话反查；运营商细分线路在校园网热线 options 与网信部门条目中。category 可选 academic/studentAffairs/logisticsSecurity/financeAssets/itLibrary/administration/faculties；limit 为返回部门数上限（1-20，默认 6）。只查当前登录校区，未登录或其他校区均不可用。",
            inputExample = "{\"query\":\"补办学生证\"}",
            domain = "campus",
            requiresLogin = true,
        ),
        ReActToolSpec(
            name = "query_app_guide",
            signature = "query_app_guide(query: string, limit: int)",
            displayName = "查询 App 功能与使用指南",
            description = "查询 HITA 安卓端各功能入口路径、操作方法、登录与校区可见性规则以及数据规则（底栏各 Tab、更多页全部条目、「更多资源」与「校园通讯录」、课表分组与显示目标、课表分享 HITA1/ICS 与 FULL/BUSY 隐私模式、好友导入与对比、调课确认、成绩查询规则、考试备忘录等）。返回当前用户是否可见与原因。用户问“某个功能在哪/怎么用/为什么我看不到这个入口/规则是什么”时先查本工具，不要凭记忆编造菜单名。公开说明，未登录也可用。",
            inputExample = "{\"query\":\"课表分享口令怎么导入\"}",
            domain = "app_guide",
            requiresLogin = false,
        ),
    )

    val byName: Map<String, ReActToolSpec> = defaultSpecs.associateBy { it.name }

    fun specFor(name: String): ReActToolSpec? = byName[ReActToolRegistry.normalizeName(name)]

    fun displayNameFor(name: String): String = specFor(name)?.displayName ?: name

    /** 生成注入系统提示词的编号工具清单，保持「N. 签名 - 说明」行格式供既有校验解析。 */
    fun buildPromptSection(specs: List<ReActToolSpec>): String =
        specs.mapIndexed { index, spec ->
            val loginTag = if (spec.requiresLogin) "【需登录】" else "【免登录可用】"
            val writeTag = if (spec.isWrite) "【写操作·需确认】" else ""
            buildString {
                append("${index + 1}. ${spec.signature} - $loginTag$writeTag${spec.description}")
                append("\n   动作输入示例：").append(spec.inputExample)
            }
        }.joinToString("\n")
}
