package cn.limpu.hita.data.source.web.notice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CampusNoticeArticleParserTest {
    @Test fun acceptsArticleURLsProducedByAllThreeListParsers() {
        assertTrue(CampusNoticeArticleParser.isCampusArticle("http://info.hitsz.edu.cn/content.jsp?urltype=news.NewsContentUrl&wbtreeid=1053&wbnewsid=12"))
        assertTrue(CampusNoticeArticleParser.isCampusArticle("https://today.hit.edu.cn/article/2026/12/10/123"))
        assertTrue(CampusNoticeArticleParser.isCampusArticle("https://today.hitwh.edu.cn/2026/1208/c1024a223737/page.htm"))
        assertFalse(CampusNoticeArticleParser.isCampusArticle("https://today.hitwh.edu.cn/1024/list.htm"))
        assertFalse(CampusNoticeArticleParser.isCampusArticle("https://today.hit.edu.cn.example.com/article/2026/12/10/123"))
        assertFalse(CampusNoticeArticleParser.isCampusArticle("https://anyone@today.hit.edu.cn/article/2026/12/10/123"))
    }

    @Test fun readsArticleBodyAndLeavesOnlyWebLinks() {
        val page = """
            <nav>首页</nav><div class="article_content">
              <p onclick="bad()">考试安排</p>
              <a href="/files/exam.pdf">附件</a>
              <a href="javascript:bad()">非法链接</a>
              <script>bad()</script>
            </div>
        """.trimIndent()
        val article = CampusNoticeArticleParser.parse(page, "https://today.hitwh.edu.cn/2026/1208/c1024a223737/page.htm")
        assertNotNull(article)
        checkNotNull(article)
        assertTrue("考试安排" in article)
        assertTrue("https://today.hitwh.edu.cn/files/exam.pdf" in article)
        assertFalse("javascript:" in article || "onclick" in article || "bad()" in article || "首页" in article)
    }

    @Test fun shenzhenAttachmentsBesideBodyAndDuplicateDownloadAreHandled() {
        val article = "http://info.hitsz.edu.cn/content.jsp?wbtreeid=1053&wbnewsid=42"
        val path = "/system/_content/download.jsp?urltype=news.DownloadAttachUrl&wbfileid=312"
        val page = """
            <base href="https://others.example/">
            <div id="vsb_content"><p>正文</p><a href="/content.jsp?wbnewsid=88">相关通知</a></div>
            <ul class="attach"><li><a href="$path">日程.xlsx</a><a href="$path">另一个链接</a></li></ul>
            <footer><a href="/other.pdf">站点帮助</a></footer>
        """.trimIndent()
        val html = checkNotNull(CampusNoticeArticleParser.parse(page, article))
        assertTrue("正文" in html && "日程.xlsx" in html && "http://info.hitsz.edu.cn/system/" in html)
        assertFalse("另一个链接" in html || "站点帮助" in html || "others.example" in html)
    }

    @Test fun portalFormKeepsItsStaticBodyButNotTheFormControls() {
        val page = """
            <form name="_newscontent_fromname" method="post">
                <div id="vsb_content_2"><p>通知正文</p><input type="hidden" value="old" />
                    <button>提交</button><textarea>草稿</textarea></div>
                <ul class="attach"><li><a href="system/_content/download.jsp?wbfileid=7">材料.docx</a></li></ul>
            </form>
        """.trimIndent()
        val article = "http://info.hitsz.edu.cn/content.jsp?wbtreeid=1053&wbnewsid=42"
        val html = checkNotNull(CampusNoticeArticleParser.parse(page, article))
        assertTrue("通知正文" in html && "材料.docx" in html && "wbfileid=7" in html)
        assertFalse("form" in html || "old" in html || "提交" in html || "草稿" in html)
    }

    @Test fun attachmentOnlyNoticeStillHasAWorkingLink() {
        val page = """
            <div id="vsb_content"><br></div>
            <ul class="attach"><li><a href="/system/_content/download.jsp?wbfileid=9">名单.xls</a></li></ul>
        """.trimIndent()
        val html = checkNotNull(CampusNoticeArticleParser.parse(page, "http://info.hitsz.edu.cn/content.jsp?wbnewsid=1"))
        assertTrue("http://info.hitsz.edu.cn/system/_content/download.jsp?wbfileid=9" in html && "名单.xls" in html)
    }

    @Test fun weihaiPdfUsesTheReadableTitleAndSkipsTheFileTypeIcon() {
        val page = """<div class="wp_articlecontent"><p>附件：
            <img src="/_images/icon_pdf.gif"/><a href="/_upload/article/files/abc.pdf">附件名单.pdf</a>
            </p></div>"""
        val html = checkNotNull(CampusNoticeArticleParser.parse(page, "https://today.hitwh.edu.cn/2026/1211/c1024a223987/page.htm"))
        val file = "https://today.hitwh.edu.cn/_upload/article/files/abc.pdf"
        assertTrue(file in html && "附件名单.pdf" in html)
        assertFalse("icon_pdf" in html)
        org.junit.Assert.assertEquals("附件名单.pdf", CampusNoticeArticleParser.fileName(file, "附件名单.pdf"))
    }

    @Test fun unsafeOrUnrelatedLinksCannotReceiveSchoolFileRequests() {
        val school = "https://today.hit.edu.cn"
        assertFalse(CampusNoticeArticleParser.isWebLink("file:///data/user/0/file"))
        assertFalse(CampusNoticeArticleParser.isWebLink("intent://open/"))
        assertNull(CampusNoticeArticleParser.fileName("https://hit.edu.cn.fake.test/list.pdf", "文件"))
        assertNull(CampusNoticeArticleParser.fileName("https://abc@today.hit.edu.cn/name.pdf", "文件"))
        assertNull(CampusNoticeArticleParser.fileName("$school/article/2026/12/10/12", "又一份通知.pdf"))
        assertNull(CampusNoticeArticleParser.fileName("$school/help", "首页"))
        val name = checkNotNull(CampusNoticeArticleParser.fileName("$school/name.pdf", "../路径/简章.pdf"))
        assertFalse(name.contains('/') || name.startsWith('.'))
        org.junit.Assert.assertEquals("说明.docx", CampusNoticeArticleParser.fileName("$school/说明.docx?t=1", "点击下载"))
    }

    @Test fun refusesLoginAndSiteShellPagesWithoutArticleBody() {
        assertNull(CampusNoticeArticleParser.parse("<nav>首页</nav><form>登录</form>", "https://today.hit.edu.cn/"))
    }
}
