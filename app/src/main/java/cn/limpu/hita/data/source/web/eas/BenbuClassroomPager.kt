package cn.limpu.hita.data.source.web.eas

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI

/** One pager per query. Only allowlisted numeric pagination fields can be sent back to queryKjs. */
internal class BenbuClassroomPager(endpoint: String) {
    data class Page(val number: Int, val fields: Map<String, String>)

    private val base = URI(endpoint)
    private var pageKey: String? = null
    private var totalRows: Int? = null
    private var totalPages: Int? = null
    private var pageSize: Int? = null
    private var formPageCount: Int? = null

    fun nextPage(doc: Document, current: Int, loaded: Int): Page? {
        val inputs = doc.select("input[name]").filter { !it.hasAttr("disabled") && localForm(it) }
        val hiddenPage = inputs.firstOrNull { it.attr("name") in pageKeys && it.attr("type") == "hidden" }
        val hiddenKey = hiddenPage?.attr("name")
        // queryKjs submits pageNo, pageSize and pageCount together. Later responses can omit the controls.
        if (hiddenPage != null) {
            val form = hiddenPage.closest("form")
            val fields = inputs.filter { it.closest("form") === form }
            fields.number("pageSize")?.takeIf { it in 1..500 }?.let { size ->
                check(pageSize == null || pageSize == size) { INCOMPLETE }
                pageSize = size
            }
            fields.number("pageCount")?.takeIf { it > 0 }?.let { count ->
                check(formPageCount == null || formPageCount == count) { INCOMPLETE }
                formPageCount = count
            }
        }
        val text = doc.body().text()
        val rows = rowCount.find(text)?.groupValues?.get(1)?.toIntOrNull()
            ?: inputs.number("totalCount", "totalRows", "totalRecords")
        val pages = pageCount.find(text)?.groupValues?.get(1)?.toIntOrNull()
            ?: inputs.number("totalPage", "totalPages", "pageCount")
        if (formPageCount != null && pages != null) check(formPageCount == pages) { INCOMPLETE }
        if (rows != null) {
            check(totalRows == null || totalRows == rows) { INCOMPLETE }
            totalRows = rows
        }
        if (pages != null) {
            check(totalPages == null || totalPages == pages) { INCOMPLETE }
            totalPages = pages
        }
        val rowsLeft = totalRows?.let {
            check(loaded <= it) { INCOMPLETE }
            loaded < it
        }
        val pagesLeft = totalPages?.let {
            check(current <= it || it == 0 && loaded == 0 && current == 1) { INCOMPLETE }
            current < it
        }

        // A full page is required before the last one, even when the server omits totalRows.
        pageSize?.let { size ->
            if (pagesLeft == true) check(loaded == current * size) { INCOMPLETE }
            if (pagesLeft == false && current > 1) {
                check(loaded in ((current - 1) * size + 1)..(current * size)) { INCOMPLETE }
            }
        }

        var explicitKey: String? = null
        var hasNext = false
        var unresolved = false
        for (control in doc.select("a[href], a[onclick], button, input[type=submit], input[type=button], [data-page]")) {
            if (control.closest(".disabled, [disabled], [aria-disabled=true]") != null || !localForm(control)) continue
            val label = control.text().ifBlank { control.attr("value") }.trim()
            val next = control.hasClass("next") || control.attr("rel") == "next" ||
                listOf(label, control.attr("title"), control.attr("aria-label")).any { it in nextLabels }
            val href = control.attr("href").trim()
            val script = href.startsWith("javascript:", ignoreCase = true)
            val link = if (!script && href.isNotBlank() && !href.startsWith("#")) localUrl(href) ?: continue else null
            val field = link?.rawQuery.orEmpty().split('&').firstOrNull { it.substringBefore('=') in pageKeys }
            val key = field?.substringBefore('=') ?: control.attr("name").takeIf { it in pageKeys }
            val action = if (script) href.substringAfter(':') else ""
            // Match literal page calls only. Never evaluate JavaScript or forward a form/URL from HTML.
            val number = field?.substringAfter('=')?.toIntOrNull()
                ?: key?.let { control.attr("value").toIntOrNull() }
                ?: control.attr("data-page").toIntOrNull()
                ?: pageCall.matchEntire(control.attr("onclick").trim())?.groupValues?.get(1)?.toIntOrNull()
                ?: pageCall.matchEntire(action.trim())?.groupValues?.get(1)?.toIntOrNull()
            if (number == null) {
                if (next && hiddenKey != null && control.closest("form") != null) {
                    hasNext = true
                } else if (next) {
                    unresolved = true
                }
                continue
            }
            if (next) check(number == current + 1) { INCOMPLETE }
            if (!next && number != label.toIntOrNull()) continue
            if (number == current + 1) {
                hasNext = true
                explicitKey = key ?: explicitKey
            } else if (number > current) {
                unresolved = true
            }
        }

        if (!hasNext && rowsLeft != true && pagesLeft != true) {
            check(!unresolved || rowsLeft == false || pagesLeft == false) { INCOMPLETE }
            return null
        }
        check(rowsLeft != false && pagesLeft != false) { INCOMPLETE }
        val key = explicitKey ?: hiddenKey ?: pageKey ?: "pageNum"
        pageKey = key
        val number = current + 1
        return Page(number, buildMap {
            put(key, number.toString())
            pageSize?.let { put("pageSize", it.toString()) }
            formPageCount?.let { put("pageCount", it.toString()) }
        })
    }

    private fun List<Element>.number(vararg keys: String) =
        firstOrNull { it.attr("name") in keys }?.attr("value")?.trim()?.toIntOrNull()

    private fun localForm(control: Element): Boolean {
        val action = control.attr("formaction").ifBlank { control.closest("form")?.attr("action").orEmpty() }
        return action.isBlank() || localUrl(action) != null
    }

    private fun localUrl(raw: String): URI? = runCatching {
        if (raw.startsWith("?")) URI(base.toString() + raw) else base.resolve(raw)
    }.getOrNull()?.takeIf {
        it.scheme == base.scheme && it.rawAuthority == base.rawAuthority && it.rawPath == base.rawPath
    }

    private companion object {
        const val INCOMPLETE = "教务返回的空教室分页不完整，请重试"
        val pageKeys = setOf("pageNo", "pageNum", "pageIndex", "pageNumber", "currentPage", "page",
            "page.pageNo", "page.pageNum", "page.currentPage", "pageNow", "pageno")
        val nextLabels = setOf("下一页", "下页", "Next", "下一页 >", "下一页›")
        val pageCall = Regex(
            """(?:return\s+)?(?:goToPage|goPage|toPage|jumpPage|turnPage|changePage|loadPage|queryPage|page)\s*\(\s*['"]?(\d{1,5})['"]?\s*\)\s*;?(?:\s*return\s+false;?)?""",
            RegexOption.IGNORE_CASE
        )
        val rowCount = Regex("""共\s*(\d{1,8})\s*(?:条|项|间教室)""")
        val pageCount = Regex("""共\s*(\d{1,6})\s*页""")
    }
}
