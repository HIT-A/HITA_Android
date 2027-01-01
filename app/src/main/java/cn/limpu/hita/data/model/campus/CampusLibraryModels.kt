package cn.limpu.hita.data.model.campus

import cn.limpu.hita.data.model.eas.EASToken

/** 本部/威海图书馆开馆时间条目（公开网页解析，无个人数据）。 */
data class CampusLibraryOpeningHour(
    val title: String,
    val detail: String,
    val id: String = "$title|$detail",
)

/** 本部/威海图书馆公告条目。 */
data class CampusLibraryNotice(
    val title: String,
    val date: String,
    val url: String,
) {
    val id: String get() = url
}

data class CampusLibraryServiceLink(
    val id: String,
    val title: String,
    val subtitle: String,
    val url: String,
)

data class CampusLibraryServiceGroup(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val links: List<CampusLibraryServiceLink>,
)

/** 按校区静态配置的图书馆站点与链接；深圳走原有大学城图书馆扩展，不在此配置内。 */
data class CampusLibrarySiteConfig(
    val campus: EASToken.Campus,
    val displayTitle: String,
    val siteUrl: String,
    val hoursUrl: String,
    val noticesUrl: String,
    val noticeArticlePrefix: String,
    val searchPlaceholder: String,
    val serviceGroups: List<CampusLibraryServiceGroup>,
) {
    fun supports(campus: EASToken.Campus): Boolean = this.campus == campus

    /** 构造馆藏 OPAC 检索 URL，查询词按 RFC 3986 严格百分号编码，防止特殊字符注入额外参数。 */
    fun searchUrl(rawQuery: String): String? {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return null
        val encoded = percentEncodeQueryValue(trimmed)
        return when (campus) {
            EASToken.Campus.BENBU ->
                "https://opac.lib.hit.edu.cn/space/searchList?strSearchType=keyword&strText=$encoded"
            EASToken.Campus.WEIHAI ->
                "http://libopac.hitwh.edu.cn:8080/opac/search_adv.php?q0=$encoded&sType0=any&pageSize=50&sort=score&desc=true"
            EASToken.Campus.SHENZHEN -> null
        }
    }

    companion object {
        fun forCampus(campus: EASToken.Campus): CampusLibrarySiteConfig? = when (campus) {
            EASToken.Campus.BENBU -> BENBU
            EASToken.Campus.WEIHAI -> WEIHAI
            EASToken.Campus.SHENZHEN -> null
        }

        internal fun percentEncodeQueryValue(value: String): String {
            val bytes = value.toByteArray(Charsets.UTF_8)
            val sb = StringBuilder(bytes.size * 3)
            for (b in bytes) {
                val c = b.toInt() and 0xFF
                val ch = c.toChar()
                if ((ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') ||
                    ch == '-' || ch == '.' || ch == '_' || ch == '~'
                ) {
                    sb.append(ch)
                } else {
                    sb.append('%')
                    sb.append(HEX[c shr 4])
                    sb.append(HEX[c and 0x0F])
                }
            }
            return sb.toString()
        }

        private val HEX = "0123456789ABCDEF".toCharArray()

        val BENBU = CampusLibrarySiteConfig(
            campus = EASToken.Campus.BENBU,
            displayTitle = "本部图书馆",
            siteUrl = "https://lib.hit.edu.cn/",
            hoursUrl = "https://lib.hit.edu.cn/14763/list.htm",
            noticesUrl = "https://lib.hit.edu.cn/14793/list.htm",
            noticeArticlePrefix = "c14793a",
            searchPlaceholder = "搜索本部馆藏书目、作者或关键词",
            serviceGroups = listOf(
                CampusLibraryServiceGroup(
                    id = "benbu-reader-services",
                    title = "读者服务",
                    subtitle = "馆藏书目、借阅查询与空间预约",
                    links = listOf(
                        CampusLibraryServiceLink("benbu-opac", "馆藏检索", "查询图书馆藏位置与在馆状态", "https://opac.lib.hit.edu.cn/space/searchList"),
                        CampusLibraryServiceLink("benbu-my-library", "我的图书馆", "登录查看借阅记录、续借与预约状态", "https://opac.lib.hit.edu.cn/space/login"),
                        CampusLibraryServiceLink("benbu-seat-reservation", "座位与空间预约", "研修间、研讨室与座位预约（限校内网络）", "http://ic.lib.hit.edu.cn/"),
                    ),
                ),
                CampusLibraryServiceGroup(
                    id = "benbu-guide",
                    title = "入馆指南",
                    links = listOf(
                        CampusLibraryServiceLink("benbu-home", "本部图书馆主页", "哈尔滨工业大学图书馆官方网站", "https://lib.hit.edu.cn/"),
                        CampusLibraryServiceLink("benbu-hours", "服务时间原文", "一校区与二校区各馆区开馆时间表", "https://lib.hit.edu.cn/14763/list.htm"),
                        CampusLibraryServiceLink("benbu-layout", "馆藏布局", "各楼层阅览室与书库分布说明", "https://lib.hit.edu.cn/14765/list.htm"),
                        CampusLibraryServiceLink("benbu-borrowing", "借阅服务", "借书册数、借期与超期规定", "https://lib.hit.edu.cn/14746/list.htm"),
                        CampusLibraryServiceLink("benbu-facilities", "空间设施介绍", "研习空间、打印与自习区域说明", "https://lib.hit.edu.cn/kjssjs/list.htm"),
                        CampusLibraryServiceLink("benbu-databases", "数据库导航", "中英文电子期刊、论文与检索数据库", "https://lib.hit.edu.cn/14782/list.htm"),
                    ),
                ),
            ),
        )

        val WEIHAI = CampusLibrarySiteConfig(
            campus = EASToken.Campus.WEIHAI,
            displayTitle = "威海图书馆",
            siteUrl = "https://lib.hitwh.edu.cn/",
            hoursUrl = "https://lib.hitwh.edu.cn/3378/list.htm",
            noticesUrl = "https://lib.hitwh.edu.cn/tzxx/list.htm",
            noticeArticlePrefix = "c3547a",
            searchPlaceholder = "搜索威海馆藏书目、作者或关键词",
            serviceGroups = listOf(
                CampusLibraryServiceGroup(
                    id = "weihai-campus-services",
                    title = "馆内服务",
                    subtitle = "建议连接威海校园网或校园 WebVPN",
                    links = listOf(
                        CampusLibraryServiceLink("weihai-opac", "馆藏检索", "查询威海校区纸本图书馆藏与索书号", "http://libopac.hitwh.edu.cn:8080/opac/search_adv.php"),
                        CampusLibraryServiceLink("weihai-my-library", "我的图书馆", "登录查看个人借阅、续借与违章记录", "http://libopac.hitwh.edu.cn:8080/reader/login.php"),
                        CampusLibraryServiceLink("weihai-seat", "座位预约", "图书馆阅览座位在线预约与签到", "http://172.26.50.21/login?targetUri=%2F"),
                        CampusLibraryServiceLink("weihai-study-room", "研讨间预约", "小组研讨间与研习空间预约系统", "http://libspace.hitwh.edu.cn/"),
                    ),
                ),
                CampusLibraryServiceGroup(
                    id = "weihai-guide",
                    title = "入馆指南",
                    links = listOf(
                        CampusLibraryServiceLink("weihai-home", "威海校区图书馆主页", "哈尔滨工业大学（威海）图书馆官网", "https://lib.hitwh.edu.cn/"),
                        CampusLibraryServiceLink("weihai-hours", "开馆时间原文", "常规与节假日开馆安排通知", "https://lib.hitwh.edu.cn/3378/list.htm"),
                        CampusLibraryServiceLink("weihai-borrowing-guide", "图书借阅指南", "借阅规则、借期与还书说明", "https://lib.hitwh.edu.cn/tsjy/list.htm"),
                        CampusLibraryServiceLink("weihai-seat-guide", "座位预约指南", "座位预约规则与违约说明", "https://lib.hitwh.edu.cn/zwyy/list.htm"),
                        CampusLibraryServiceLink("weihai-databases", "数据库与电子资源", "中外文电子期刊与数据库导航", "https://lib.hitwh.edu.cn/szzy/list.htm"),
                    ),
                ),
            ),
        )
    }
}

/** 一次开馆时间 + 公告抓取快照；允许部分分区失败而不丢弃另一分区。 */
data class CampusLibrarySnapshot(
    val campus: EASToken.Campus,
    val hours: List<CampusLibraryOpeningHour>,
    val notices: List<CampusLibraryNotice>,
    val hoursFailed: Boolean,
    val noticesFailed: Boolean,
    val fetchedAtMillis: Long,
)
