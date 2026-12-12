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

    @Test fun refusesLoginAndSiteShellPagesWithoutArticleBody() {
        assertNull(CampusNoticeArticleParser.parse("<nav>首页</nav><form>登录</form>", "https://today.hit.edu.cn/"))
    }
}
