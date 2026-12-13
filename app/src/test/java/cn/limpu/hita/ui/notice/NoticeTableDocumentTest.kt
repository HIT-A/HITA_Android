package cn.limpu.hita.ui.notice

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NoticeTableDocumentTest {
    @Test fun isolatesTableScrollingAndKeepsLinkLabelsWithoutEmbeddingRemoteDestinations() {
        val url = "https://today.hit.edu.cn/files/download?a=1&b=2"
        val title = "<b>通知</b>"
        val article = """<p>正文</p><table><tr><td><a href="$url">附件一.pdf</a></td></tr></table>
            <a href="$url">附件二.pdf</a><a href="intent://open/">不安全的链接</a>
            <table><tr><td>备注</td></tr></table>"""
        val result = NoticeTableDocument.render(title, article, 0, 1, 2, 3, 4)
        val doc = Jsoup.parse(result.html)
        assertEquals(title, doc.select("h1").text())
        assertEquals(2, doc.select("div.table-wrap > table").size)
        assertEquals(listOf("h1", "p", "div", "a", "div"), doc.body().children().map { it.tagName() })
        assertEquals(listOf(
            NoticeTableDocument.Link(url, "附件一.pdf"),
            NoticeTableDocument.Link(url, "附件二.pdf"),
        ), doc.select("a").map { result.links[it.attr("href")] })
        assertFalse("today.hit.edu.cn" in result.html || "intent://" in result.html)
    }
}
