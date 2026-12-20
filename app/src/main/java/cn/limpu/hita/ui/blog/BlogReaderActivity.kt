package cn.limpu.hita.ui.blog

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import androidx.activity.ComponentActivity
import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.rotate
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.ui.main.MainTab
import cn.limpu.hita.data.model.blog.BlogArticle
import cn.limpu.hita.data.repository.BlogRepository
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaTheme
import androidx.core.view.WindowCompat
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import android.content.Context
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import cn.limpu.hita.data.source.web.notice.CampusNoticeArticleParser
import cn.limpu.hita.ui.main.blog.ArticleSection
import cn.limpu.hita.ui.main.blog.installArticleBack
import cn.limpu.hita.ui.main.blog.openArticleInBrowser
import cn.limpu.hita.ui.main.blog.rememberArticleLauncher
import cn.limpu.hita.ui.main.blog.ArticleWebView
import cn.limpu.hita.ui.main.blog.ArticleWebViewClient
import androidx.compose.ui.platform.ComposeView
import cn.limpu.hita.ui.main.blog.returnFromArticle

@AndroidEntryPoint
class BlogReaderActivity : ComponentActivity() {

    @Inject lateinit var blogRepository: BlogRepository
    @Inject lateinit var easRepository: EASRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installArticleBack(ArticleSection.BLOG)
        if (!MainTab.showsBlog(easRepository.getEasToken())) {
            returnFromArticle(ArticleSection.BLOG)
            return
        }

        val guid = intent.getStringExtra(EXTRA_GUID).orEmpty()
        if (guid.isBlank()) {
            returnFromArticle(ArticleSection.BLOG)
            return
        }

        // 直接挂载到 ComponentActivity，重建时不再依赖 AppCompat 的旧内容容器。
        val reader = ComposeView(this)
        reader.setContent {
            ReaderTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        }
        setContentView(reader)

        blogRepository.loadArticle(guid) { article ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (article != null) blogRepository.markArticleRead(article.guid)
                reader.setContent {
                    ReaderTheme {
                        val launch = rememberArticleLauncher()
                        BlogReaderScreen(
                            article = article,
                            originalUrl = intent.getStringExtra(EXTRA_URL).orEmpty(),
                            onBack = { onBackPressedDispatcher.onBackPressed() },
                            onOpenInternal = { next -> launch(intentFor(this@BlogReaderActivity, next)) },
                            onOpenExternal = { openArticleInBrowser(it) },
                            findInternal = { url -> blogRepository.findByLink(url) },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun ReaderTheme(content: @Composable () -> Unit) {
        HitaComposeTheme {
            val dark = HitaTheme.isDark
            LaunchedEffect(dark) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            // 加载、缺失提示和透明的正文视图都使用应用自己的背景色。
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { content() }
        }
    }

    companion object {
        const val EXTRA_GUID = "guid"
        private const val EXTRA_URL = "blog.original.url"

        internal fun intentFor(context: Context, article: BlogArticle) =
            Intent(context, BlogReaderActivity::class.java)
                .putExtra(EXTRA_GUID, article.guid)
                .putExtra(EXTRA_URL, article.link)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BlogReaderScreen(
    article: BlogArticle?,
    originalUrl: String,
    onBack: () -> Unit,
    onOpenInternal: (BlogArticle) -> Unit,
    onOpenExternal: (String) -> Unit,
    findInternal: (String) -> BlogArticle?,
) {
    val isDark = HitaTheme.isDark
    val background = MaterialTheme.colorScheme.background.toArgb()
    val onBackground = MaterialTheme.colorScheme.onBackground.toArgb()
    val link = MaterialTheme.colorScheme.primary.toArgb()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val codeBackground = MaterialTheme.colorScheme.surfaceVariant.toArgb()
    val tableBorder = MaterialTheme.colorScheme.outline.toArgb()
    val original = article?.link ?: originalUrl
    val html = remember(article, isDark, background, onBackground, link, muted, codeBackground, tableBorder) {
        article?.takeIf { it.htmlContent.isNotBlank() }?.let {
            BlogHtmlRenderer.wrap(it, isDark, background, onBackground, link, muted, codeBackground, tableBorder)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
    ) {
        TopAppBar(
            title = {
                Text(
                    text = article?.title ?: stringResource(R.string.title_blog),
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontFamily = rememberLxgwFontFamily(),
                    maxLines = 1,
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                        contentDescription = stringResource(R.string.campus_notice_reader_back),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.rotate(180f),
                    )
                }
            },
            actions = {
                if (CampusNoticeArticleParser.isWebLink(original)) {
                    TextButton(onClick = { onOpenExternal(original) }) {
                        Text(stringResource(R.string.campus_notice_reader_open_original))
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
        )
        Box(modifier = Modifier.fillMaxSize()) {
            if (html == null) {
                Text(
                    text = stringResource(R.string.blog_article_missing),
                    modifier = Modifier.align(Alignment.Center),
                )
            } else BlogContentWebView(
                html = html,
                findInternal = findInternal,
                onOpenInternal = onOpenInternal,
                onOpenExternal = onOpenExternal,
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun BlogContentWebView(
    html: String,
    findInternal: (String) -> BlogArticle?,
    onOpenInternal: (BlogArticle) -> Unit,
    onOpenExternal: (String) -> Unit,
) {
    ArticleWebView(
        modifier = Modifier.fillMaxSize(),
        factory = { context, onGone ->
            WebView(context).apply {
                setBackgroundColor(AndroidColor.TRANSPARENT)
                settings.apply {
                    javaScriptEnabled = false
                    loadWithOverviewMode = true
                    useWideViewPort = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    allowFileAccess = true
                    allowContentAccess = false
                    @Suppress("DEPRECATION")
                    allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    allowUniversalAccessFromFileURLs = false
                    defaultTextEncodingName = "utf-8"
                }
                webViewClient = object : ArticleWebViewClient(onGone) {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val uri = request?.url ?: return null
                        return if (isAllowedResource(uri)) {
                            null
                        } else {
                            WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                        }
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        if (request?.isForMainFrame != true || !request.hasGesture()) return true
                        return handleUrl(request.url.toString())
                    }

                    @Deprecated("Deprecated in Java")
                    override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                        return handleUrl(url.orEmpty())
                    }

                    private fun handleUrl(url: String): Boolean {
                        if (!url.startsWith("https://") && !url.startsWith("http://")) return true
                        val internal = findInternal(url)
                        if (internal != null) {
                            onOpenInternal(internal)
                            return true
                        }
                        onOpenExternal(url)
                        return true
                    }
                }
                tag = html
                loadDataWithBaseURL(
                    "file:///android_asset/blog/",
                    html,
                    "text/html",
                    "utf-8",
                    null,
                )
            }
        },
        update = { webView ->
            val tagged = webView.tag as? String
            if (tagged != html) {
                webView.tag = html
                webView.loadDataWithBaseURL(
                    "file:///android_asset/blog/",
                    html,
                    "text/html",
                    "utf-8",
                    null,
                )
            }
        },
    )
}

@Composable
private fun rememberLxgwFontFamily(): FontFamily {
    val context = LocalContext.current
    return remember(context) {
        FontFamily(Typeface.createFromAsset(context.assets, "blog/lxgw-wenkai.ttf"))
    }
}

private fun isAllowedResource(uri: Uri): Boolean {
    val scheme = uri.scheme?.lowercase() ?: return false
    if (scheme == "https" || scheme == "http") return true
    return scheme == "file" && uri.path?.startsWith("/android_asset/blog/") == true
}
