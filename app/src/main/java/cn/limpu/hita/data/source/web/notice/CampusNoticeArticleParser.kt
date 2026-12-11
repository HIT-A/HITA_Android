package cn.limpu.hita.data.source.web.notice

import java.net.URI
import org.jsoup.Jsoup
import org.jsoup.safety.Safelist
import org.jsoup.nodes.Element

internal object CampusNoticeArticleParser {
    private val weihaiArticlePath = Regex("""/(?:\d{4}/)?\d{4,}/c\d+a\d+/page\.htm""")

    private val selectors = listOf(
        "#vsb_content", ".v_news_content", ".wp_articlecontent",
        ".field-name-body", ".article_content", ".article-content", ".article-body", "article",
    )
    private val format = Safelist.basic().apply {
        addTags("div", "h1", "h2", "h3", "h4", "u")
        removeProtocols("a", "href", "ftp", "mailto")
    }

    fun isCampusArticle(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.userInfo != null || uri.port != -1) return false
        val path = uri.path.orEmpty()
        return when (uri.host?.lowercase()) {
            "info.hitsz.edu.cn" -> path == "/content.jsp" && CampusNoticeParser.isNoticeUrl(url)
            "today.hit.edu.cn" -> path.startsWith("/article/")
            "today.hitwh.edu.cn" -> weihaiArticlePath.matches(path)
            else -> false
        }
    }

    fun parse(page: String, pageUrl: String): String? {
        val document = Jsoup.parse(page, pageUrl)
        val content = selectors.firstNotNullOfOrNull { selector ->
            document.selectFirst(selector)?.takeIf { it.hasText() || it.selectFirst("img[src]") != null }
        } ?: return null
        content.select("header, footer, nav, form, script, style, iframe, object, embed").remove()
        content.select("img").forEach { image ->
            val url = image.absUrl("src")
            if (url.startsWith("https://") || url.startsWith("http://")) {
                image.replaceWith(Element("a").attr("href", url).text(image.attr("alt").ifBlank { url }))
            } else {
                image.remove()
            }
        }
        return Jsoup.clean(content.html(), pageUrl, format).takeIf { html ->
            Jsoup.parseBodyFragment(html).body().hasText()
        }
    }
}
