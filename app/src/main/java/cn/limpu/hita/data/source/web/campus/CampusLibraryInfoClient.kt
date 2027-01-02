package cn.limpu.hita.data.source.web.campus

import cn.limpu.hita.data.model.campus.CampusLibraryNotice
import cn.limpu.hita.data.model.campus.CampusLibraryOpeningHour
import cn.limpu.hita.data.model.campus.CampusLibrarySiteConfig
import cn.limpu.hita.data.model.campus.CampusLibrarySnapshot
import cn.limpu.hita.data.model.eas.EASToken
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.jsoup.Jsoup
import org.jsoup.Connection
import org.jsoup.nodes.Element

internal class CampusLibraryInfoException(message: String) : Exception(message)

/** 本部与威海图书馆公共 HTTPS 页面抓取与解析：开馆时间、公告。不使用登录 Cookie，不做 Mock。 */
internal class CampusLibraryInfoClient(
    private val fetchHtml: suspend (url: String, referer: String) -> String = ::defaultFetchHtml,
) {
    suspend fun fetchSnapshot(
        campus: EASToken.Campus,
        nowMillis: Long = System.currentTimeMillis(),
    ): CampusLibrarySnapshot = coroutineScope {
        val config = CampusLibrarySiteConfig.forCampus(campus)
            ?: throw CampusLibraryInfoException("当前校区暂不支持该图书馆服务页")

        val hoursDeferred = async(Dispatchers.IO) {
            runCatching {
                val parsed = parseHours(fetchHtml(config.hoursUrl, config.siteUrl), campus)
                if (parsed.isEmpty()) throw CampusLibraryInfoException("开馆时间页面为空") else parsed
            }
        }
        val noticesDeferred = async(Dispatchers.IO) {
            runCatching {
                parseNotices(fetchHtml(config.noticesUrl, config.siteUrl), campus)
            }
        }
        val hoursResult = hoursDeferred.await()
        val noticesResult = noticesDeferred.await()
        if (hoursResult.isFailure && noticesResult.isFailure) {
            throw CampusLibraryInfoException("暂时无法获取图书馆开放时间与公告，请检查网络后重试")
        }
        CampusLibrarySnapshot(
            campus = campus,
            hours = hoursResult.getOrDefault(emptyList()),
            notices = noticesResult.getOrDefault(emptyList()),
            hoursFailed = hoursResult.isFailure,
            noticesFailed = noticesResult.isFailure,
            fetchedAtMillis = nowMillis,
        )
    }

    companion object {
        private const val BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        private val BENBU_TIME_REGEX = Regex("""\d+[:：]\d+""")
        private val WEIHAI_HEADING_REGEX = Regex("""^[１-９1-9][.．]""")
        private val NOTICE_PATH_REGEX = Regex("""^/(\d{4})/(\d{4})/(c\d+a\d+)/page\.htm$""")

        private suspend fun defaultFetchHtml(url: String, referer: String): String =
            withContext(Dispatchers.IO) {
                val response = Jsoup.connect(url)
                    .method(Connection.Method.GET)
                    .followRedirects(false)
                    .ignoreContentType(true)
                    .ignoreHttpErrors(true)
                    .timeout(8000)
                    .maxBodySize(2 * 1024 * 1024)
                    .userAgent(BROWSER_UA)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .header("Referer", referer)
                    .execute()
                if (response.statusCode() !in 200..299) {
                    throw CampusLibraryInfoException("HTTP ${response.statusCode()}")
                }
                response.body()
            }

        fun parseHours(html: String, campus: EASToken.Campus): List<CampusLibraryOpeningHour> {
            val articleBody = Jsoup.parse(html).select(".wp_articlecontent").first() ?: return emptyList()
            return when (campus) {
                EASToken.Campus.BENBU -> parseBenbuHours(articleBody)
                EASToken.Campus.WEIHAI -> parseWeihaiHours(articleBody)
                EASToken.Campus.SHENZHEN -> emptyList()
            }
        }

        private fun parseBenbuHours(articleBody: Element): List<CampusLibraryOpeningHour> {
            val items = ArrayList<CampusLibraryOpeningHour>()
            for (row in articleBody.select("tr")) {
                val texts = row.select("td").map { cleanInlineText(it.text()) }
                if (texts.size < 3) continue
                val detail = texts[2]
                if (!BENBU_TIME_REGEX.containsMatchIn(detail)) continue
                val titleParts = listOf(texts[0], texts[1]).filter { it.isNotEmpty() }
                if (titleParts.isEmpty()) continue
                items.add(CampusLibraryOpeningHour(title = titleParts.joinToString(" · "), detail = detail))
            }
            return items
        }

        private fun parseWeihaiHours(articleBody: Element): List<CampusLibraryOpeningHour> {
            val items = ArrayList<CampusLibraryOpeningHour>()
            var currentTitle: String? = null
            var currentLines = mutableListOf<String>()

            fun flush() {
                val title = currentTitle
                if (!title.isNullOrEmpty() && currentLines.isNotEmpty()) {
                    items.add(CampusLibraryOpeningHour(title = title, detail = currentLines.joinToString("\n")))
                }
                currentTitle = null
                currentLines = mutableListOf()
            }

            for (p in articleBody.select("p")) {
                val line = cleanInlineText(p.text())
                if (line.isEmpty()) continue
                if (WEIHAI_HEADING_REGEX.containsMatchIn(line)) {
                    flush()
                    var stripped = line.drop(2).trim()
                    while (stripped.endsWith("：") || stripped.endsWith(":")) {
                        stripped = stripped.dropLast(1).trim()
                    }
                    currentTitle = stripped
                } else if (currentTitle != null) {
                    currentLines.add(line)
                }
            }
            flush()
            return items
        }

        fun parseNotices(html: String, campus: EASToken.Campus): List<CampusLibraryNotice> {
            val config = CampusLibrarySiteConfig.forCampus(campus) ?: return emptyList()
            val anchors = Jsoup.parse(html).select("a[href]")
            val siteOrigin = config.siteUrl.trimEnd('/')
            val seen = HashSet<String>()
            val items = ArrayList<CampusLibraryNotice>()

            for (anchor in anchors) {
                val href = anchor.attr("href").trim()
                val match = NOTICE_PATH_REGEX.find(href) ?: continue
                val (year, mmdd, articleCode) = match.destructured
                if (!articleCode.startsWith(config.noticeArticlePrefix)) continue

                val visibleText = cleanInlineText(anchor.text())
                val attrTitle = cleanInlineText(anchor.attr("title"))
                val title = when {
                    attrTitle.isNotEmpty() &&
                        (visibleText.isEmpty() || visibleText.endsWith("...") || visibleText.endsWith("…")) &&
                        attrTitle.length > visibleText.length -> attrTitle
                    visibleText.isEmpty() -> attrTitle
                    else -> visibleText
                }
                if (title.isEmpty()) continue

                val fullUrl = siteOrigin + href
                if (!seen.add(fullUrl)) continue
                val dateString = "$year-${mmdd.take(2)}-${mmdd.takeLast(2)}"
                items.add(CampusLibraryNotice(title = title, date = dateString, url = fullUrl))
                if (items.size >= 20) break
            }
            return items
        }

        private fun cleanInlineText(raw: String): String =
            raw.replace('\u00A0', ' ')
                .replace('\u3000', ' ')
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .trim()
    }
}
