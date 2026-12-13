package cn.limpu.hita.ui.notice

import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import cn.limpu.hita.data.source.web.notice.CampusNoticeArticleParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup

internal class NoticeTableDocument private constructor(
    val html: String,
    val links: Map<String, Link>,
) {
    data class Link(val url: String, val label: String)

    companion object {
        /** Input is the sanitized article, never the portal response. Only the table scrolls sideways. */
        fun render(title: String, article: String, background: Int, text: Int, link: Int, border: Int, header: Int): NoticeTableDocument {
            val doc = Jsoup.parseBodyFragment(article)
            doc.outputSettings().prettyPrint(false)
            val body = doc.body()
            body.prependElement("h1").text(title)
            body.select("table").forEach { it.wrap("""<div class="table-wrap"></div>""") }

            // Give each anchor its own local identifier. Even links to the same URL can have
            // different filenames. All clicks go through the same handler as native text spans.
            val links = mutableMapOf<String, Link>()
            body.select("a[href]").forEach { anchor ->
                val url = anchor.attr("href")
                if (CampusNoticeArticleParser.isWebLink(url)) {
                    val id = "https://notice.invalid/link/${links.size}"
                    links[id] = Link(url, anchor.text())
                    anchor.attr("href", id)
                } else {
                    anchor.unwrap()
                }
            }
            val html = """
                <!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
                <style>
                body { margin: 0; padding: 20px; font: 1rem/1.65 sans-serif; overflow-wrap: anywhere;
                       color: ${css(text)}; background: ${css(background)}; }
                h1 { font-size: 1.5rem; line-height: 1.4; margin: 0 0 1em; }
                a { color: ${css(link)}; }
                .table-wrap { overflow-x: auto; margin: 1em 0; }
                table { width: 100%; border-collapse: collapse; font-size: 0.94rem; line-height: 1.5; }
                caption { font-weight: bold; padding-bottom: 0.5em; }
                th, td { border: 1px solid ${css(border)}; padding: 0.5em; min-width: 4em; vertical-align: middle; }
                th, thead td { background: ${css(header)}; font-weight: bold; }
                :is(td, th) > :first-child { margin-top: 0; }
                :is(td, th) > :last-child { margin-bottom: 0; }
                </style></head>${body.outerHtml()}</html>
            """.trimIndent()
            return NoticeTableDocument(html, links)
        }

        private fun css(color: Int) = "#" + (color and 0xffffff).toString(16).padStart(6, '0')
    }
}

@Composable
internal fun NoticeTableArticle(
    title: String,
    article: String,
    onClickLink: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val background = colors.background.toArgb()
    val click by rememberUpdatedState(onClickLink)
    val document by produceState<NoticeTableDocument?>(null, title, article, colors) {
        value = withContext(Dispatchers.Default) {
            NoticeTableDocument.render(title, article, background, colors.onBackground.toArgb(),
                colors.primary.toArgb(), colors.outline.toArgb(), colors.surfaceVariant.toArgb())
        }
    }
    val page = document
    if (page == null) {
        Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    key(page) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                WebView(context).apply {
                    setBackgroundColor(background)
                    settings.apply {
                        javaScriptEnabled = false
                        allowFileAccess = false
                        allowContentAccess = false
                        blockNetworkLoads = true
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (request.isForMainFrame && request.hasGesture()) {
                                page.links[request.url.toString()]?.let { click(it.url, it.label) }
                            }
                            return true
                        }
                    }
                    loadDataWithBaseURL(null, page.html, "text/html", "utf-8", null)
                }
            },
            onReset = null,
            onRelease = { it.destroy() },
        )
    }
}
