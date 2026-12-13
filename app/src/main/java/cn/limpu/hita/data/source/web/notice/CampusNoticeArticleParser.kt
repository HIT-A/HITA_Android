package cn.limpu.hita.data.source.web.notice

import java.net.URI
import org.jsoup.Jsoup
import org.jsoup.safety.Safelist
import org.jsoup.nodes.Element

internal object CampusNoticeArticleParser {
    private val weihaiArticlePath = Regex("""/(?:\d{4}/)?\d{4,}/c\d+a\d+/page\.htm""")

    private val benbuArticlePath = Regex("""/article/20\d{2}/\d{2}/\d{2}/\d+/?""")
    private val extension = Regex(
        """\.(?:pdf|docx?|xlsx?|pptx?|wps|et|rtf|csv|txt|od[tsp]|zip|rar|7z|tar(?:\.gz)?|jpe?g|png|webp|gif)$""",
        RegexOption.IGNORE_CASE,
    )
    private val invalidName = Regex("""[\\/:*?"<>|\p{Cntrl}\p{Cf}]""")
    private val selectors = listOf(
        "#vsb_content", "[id^=vsb_content_]", ".v_news_content", ".wp_articlecontent", ".field--name-body",
        ".field-name-body", ".article_content", ".article-content", ".article-body", "article",
    )
    private val format = Safelist.basic().apply {
        addTags("div", "h1", "h2", "h3", "h4", "u")
        addTags("table", "caption", "thead", "tbody", "tfoot", "tr", "th", "td")
        addAttributes("th", "rowspan", "colspan", "scope")
        addAttributes("td", "rowspan", "colspan")
        removeProtocols("a", "href", "ftp", "mailto")
    }

    private fun webUri(url: String): URI? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null) return null
        return uri.takeIf { it.scheme.equals("https", true) || it.scheme.equals("http", true) }
    }

    fun isWebLink(url: String): Boolean = webUri(url) != null

    fun isCampusArticle(url: String): Boolean {
        val uri = webUri(url)?.takeIf { it.port == -1 } ?: return false
        val path = uri.path.orEmpty()
        return when (uri.host?.lowercase()) {
            "info.hitsz.edu.cn" -> path == "/content.jsp" && CampusNoticeParser.isNoticeUrl(url)
            "today.hit.edu.cn" -> benbuArticlePath.matches(path)
            "today.hitwh.edu.cn" -> weihaiArticlePath.matches(path)
            else -> false
        }
    }

    /** Only school hosts receive in-app file requests. Ordinary external links remain user-initiated. */
    fun isSchoolFileHost(url: String): Boolean {
        val uri = webUri(url)?.takeIf { it.port == -1 } ?: return false
        val host = uri.host.lowercase()
        if (uri.scheme.equals("http", true)) return host == "info.hitsz.edu.cn" || host == "today.hitwh.edu.cn"
        return host == "hit.edu.cn" || host.endsWith(".hit.edu.cn") ||
            host == "hitsz.edu.cn" || host.endsWith(".hitsz.edu.cn") ||
            host == "hitwh.edu.cn" || host.endsWith(".hitwh.edu.cn")
    }

    fun fileName(url: String, label: String): String? {
        if (!isSchoolFileHost(url) || isCampusArticle(url)) return null
        val uri = webUri(url) ?: return null
        val path = uri.path.orEmpty()
        val leaf = path.substringAfterLast('/')
        val text = label.trim()
        val name = when {
            extension.containsMatchIn(text) -> text
            extension.containsMatchIn(leaf) -> leaf
            path.contains("download", true) || path.contains("/attachment/", true) ||
                uri.query.orEmpty().contains("wbfileid=", true) -> text.ifBlank { "附件" }
            else -> return null
        }
        val clean = name.replace(invalidName, "_").trim(' ', '.').ifBlank { "附件" }
        return if (clean.length <= 72) clean else clean.take(56) + clean.takeLast(16)
    }

    private fun normalize(url: String): String {
        val fixed = url.trim().replace(" ", "%20")
        // The main-campus CMS also emits absolute HTTP links. Use its HTTPS site like the list.
        return if (fixed.startsWith("http://today.hit.edu.cn/", ignoreCase = true)) {
            "https://" + fixed.substringAfter("://")
        } else fixed
    }

    fun parse(page: String, pageUrl: String): String? {
        val document = Jsoup.parse(page, pageUrl)
        // Do not let a page-supplied <base> change the destination of a relative attachment.
        document.setBaseUri(pageUrl)
        // VSB can wrap the entire article and its attachment list in _newscontent_fromname.
        // Remove form controls, keeping the static content. The reader never submits a form.
        document.select("header, footer, nav, script, style, iframe, object, embed, input, button, select, textarea").remove()
        document.select("form").forEach { it.unwrap() }
        val content = selectors.firstNotNullOfOrNull { selector ->
            document.selectFirst(selector)?.takeIf { it.hasText() || it.selectFirst("img[src],a[href]") != null }
        } ?: document.selectFirst(
            ".attach, .attachments, .attachment, .field-name-field-file, .field--name-field-file, .file-attachments"
        )?.takeIf { it.selectFirst("a[href]") != null } ?: return null
        // VSB and Drupal often place the attachment list beside the body, not inside it.
        val seen = content.select("a[href]").mapTo(mutableSetOf()) { normalize(it.absUrl("href")) }
        document.select("a[href]").forEach { link ->
            val href = normalize(link.absUrl("href"))
            if (href in seen || link.closest("aside, .sidebar, .related") != null) return@forEach
            val label = link.text().ifBlank { link.attr("title") }
            val name = fileName(href, label) ?: return@forEach
            seen.add(href)
            content.appendElement("p").appendElement("a").attr("href", href).text(label.ifBlank { name })
        }
        content.select("img").forEach { image ->
            val url = image.absUrl("src")
            if (image.closest("a") != null || url.contains("/icon_", true) || url.contains("/_images/icon", true)) {
                image.remove()
            } else if (isWebLink(url)) {
                image.replaceWith(Element("a").attr("href", url).text(image.attr("alt").ifBlank { url }))
            } else {
                image.remove()
            }
        }
        content.select("a[href]").forEach { link ->
            val url = normalize(link.absUrl("href"))
            if (!isWebLink(url)) {
                link.unwrap()
            } else {
                link.attr("href", url)
                if (!link.hasText()) link.text(link.attr("title").ifBlank { fileName(url, "") ?: url })
            }
        }
        val body = if (content.normalName() == "table") content.outerHtml() else content.html()
        return Jsoup.clean(body, pageUrl, format).takeIf { html ->
            Jsoup.parseBodyFragment(html).body().hasText()
        }
    }
}
