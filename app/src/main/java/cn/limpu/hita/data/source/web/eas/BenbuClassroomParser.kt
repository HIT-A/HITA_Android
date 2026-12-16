package cn.limpu.hita.data.source.web.eas

import cn.limpu.hita.data.model.classroom.ClassroomItem
import cn.limpu.hita.data.model.classroom.isClassroomHeading
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI

object BenbuClassroomParser {
    private const val SCHEDULE_CELL_COUNT = 42
    private val pageKeys = setOf("pageNo", "pageNum", "pageIndex", "pageNumber", "currentPage", "page", "page.pageNo")

    fun parseEmptyClassroomHtml(html: String): List<ClassroomItem> = parse(Jsoup.parse(html))

    internal fun parse(doc: Document, checkCancelled: (() -> Unit)? = null): List<ClassroomItem> {
        // The results may continue in another table. Ignore narrow summary tables as before.
        val tables = doc.select("table.dataTable").map { table ->
            table.select("tr").mapNotNull { row ->
                checkCancelled?.invoke()
                if (row.parent()?.normalName() == "thead" || row.closest("table") !== table) return@mapNotNull null
                val cells = row.children().asSequence().filter { it.normalName() == "td" || it.normalName() == "th" }.toList()
                if (cells.isEmpty()) return@mapNotNull null
                val room = cells.first().text().replace("\u00A0", "").trim()
                if (room.isEmpty() || isClassroomHeading(room)) return@mapNotNull null
                val columns = if (cells.any { it.hasAttr("colspan") }) {
                    buildList {
                        for (cell in cells) {
                            val span = cell.attr("colspan").toIntOrNull()?.coerceIn(1, SCHEDULE_CELL_COUNT) ?: 1
                            repeat(span) { add(cell) }
                        }
                    }
                } else cells
                if (columns.size <= SCHEDULE_CELL_COUNT) null else RoomRow(room, columns)
            }
        }
        val width = tables.maxOfOrNull { it.width() } ?: return emptyList()
        return buildList {
            for (table in tables) {
                if (table.width() != width) continue
                for (row in table) {
                    checkCancelled?.invoke()
                    add(row.classroom())
                }
            }
        }
    }

    private fun List<RoomRow>.width() = maxOfOrNull { it.cells.size } ?: 0

    private class RoomRow(val room: String, val cells: List<Element>) {
        fun classroom() = ClassroomItem().apply {
            id = room
            name = room
            specialClassroom = ""
            val fixed = cells.size - SCHEDULE_CELL_COUNT
            capacity = (1 until fixed).firstNotNullOfOrNull { index ->
                cells[index].text().filter(Char::isDigit).toIntOrNull()
            } ?: 0
            for (block in 0 until SCHEDULE_CELL_COUNT) {
                val cell = cells[fixed + block]
                val occupied = cell.getElementsByClass("kjs_icon01").isNotEmpty()
                val firstPeriod = block % 6 * 2 + 1
                for (period in firstPeriod..firstPeriod + 1) {
                    scheduleList.add(JSONObject().put("XQJ", block / 6 + 1).put("XJ", period)
                        .put("PKBJ", if (occupied) "占用" else ""))
                }
            }
        }
    }

    // Only reuse a numeric page field. Never send cookies or follow links to an HTML-supplied URL.
    internal fun nextPage(doc: Document, endpoint: String): Pair<String, Int>? {
        val base = URI(endpoint)
        for (link in doc.select("a[href]")) {
            if (link.hasClass("disabled") || link.parent()?.hasClass("disabled") == true ||
                link.attr("aria-disabled") == "true") continue
            if (link.attr("rel") != "next" && !link.hasClass("next") &&
                link.text().trim() !in listOf("下一页", "下页", "Next")) continue
            val href = link.attr("href").trim()
            val target = runCatching {
                if (href.startsWith("?")) URI(endpoint + href) else base.resolve(href)
            }.getOrNull() ?: continue
            if (target.scheme != base.scheme || target.rawAuthority != base.rawAuthority || target.path != base.path) continue
            for (field in target.rawQuery.orEmpty().split('&')) {
                val key = field.substringBefore('=')
                if (key !in pageKeys) continue
                val number = field.substringAfter('=').toIntOrNull() ?: continue
                return key to number
            }
        }
        return null
    }
}
