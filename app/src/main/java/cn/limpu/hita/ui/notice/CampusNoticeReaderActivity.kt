package cn.limpu.hita.ui.notice

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.SpannableString
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.view.View
import android.view.ViewConfiguration
import androidx.activity.compose.BackHandler
import android.text.method.LinkMovementMethod
import android.widget.TextView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.text.HtmlCompat
import androidx.core.view.WindowCompat
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.CampusNoticeArticleResult
import cn.limpu.hita.data.source.web.notice.CampusNoticeArticleParser
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay

@AndroidEntryPoint
class CampusNoticeReaderActivity : AppCompatActivity() {
    private val model by viewModels<CampusNoticeReaderViewModel>()
    private val login = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) {
            intent.getStringExtra(EXTRA_URL)?.let { model.load(it, reload = true) }
        }
    }

    private fun external(url: String) {
        if (!CampusNoticeArticleParser.isWebLink(url)) return
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(this, R.string.campus_notice_link_failed, Toast.LENGTH_SHORT).show() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (!CampusNoticeArticleParser.isCampusArticle(url)) {
            finish()
            return
        }
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        enableEdgeToEdge()
        setContent {
            HitaComposeTheme {
                // The user's HITA theme can differ from the device's day/night setting.
                val dark = HitaTheme.isDark
                LaunchedEffect(dark) {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                LaunchedEffect(url) { model.load(url) }
                val openNotice = rememberNoticeOpener()
                var pending by rememberSaveable { mutableStateOf<String?>(null) }
                val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { dest ->
                    val link = pending
                    pending = null
                    if (dest != null && link != null) model.save(url, link, dest)
                }
                val status = model.attachment
                LaunchedEffect(status) {
                    val message = when (status) {
                        AttachmentState.SAVED -> R.string.campus_notice_file_saved
                        AttachmentState.FAILED -> R.string.campus_notice_file_failed
                        else -> return@LaunchedEffect
                    }
                    Toast.makeText(this@CampusNoticeReaderActivity, message, Toast.LENGTH_SHORT).show()
                    model.clearResult()
                }
                NoticeReader(
                    title = title,
                    article = model.article,
                    saving = status == AttachmentState.SAVING,
                    onBack = { finish() },
                    onLogin = { login.launch(Intent(this, InfoPortalLoginActivity::class.java)) },
                    onRetry = { model.load(url, reload = true) },
                    onOpenOriginal = { external(url) },
                    onClickLink = { link, label ->
                        val name = CampusNoticeArticleParser.fileName(link, label)
                        when {
                            CampusNoticeArticleParser.isCampusArticle(link) && link != url ->
                                openNotice(link, label)
                            name != null -> if (pending == null && model.attachment != AttachmentState.SAVING) {
                                pending = link
                                runCatching { create.launch(name) }.onFailure {
                                    pending = null
                                    Toast.makeText(this, R.string.campus_notice_file_failed, Toast.LENGTH_SHORT).show()
                                }
                            }
                            link != url -> external(link)
                        }
                    },
                )
            }
        }
    }

    companion object {
        private const val EXTRA_URL = "notice_url"
        private const val EXTRA_TITLE = "notice_title"

        internal fun intentFor(context: Context, url: String, title: String) =
            Intent(context, CampusNoticeReaderActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title)
    }
}

/** A second back event during the reader transition must not reach the caller's Home action. */
@Composable
internal fun rememberNoticeOpener(): (String, String) -> Unit {
    val context = LocalContext.current
    var opening by remember { mutableStateOf(false) }
    var returning by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        opening = false
        returning = true
    }
    // Scope the short double-tap guard to this particular child, including nested articles.
    BackHandler(enabled = opening || returning) { returning = false }
    LaunchedEffect(returning) {
        if (returning) {
            delay(ViewConfiguration.getDoubleTapTimeout().toLong())
            returning = false
        }
    }
    return { url, title ->
        if (!opening && CampusNoticeArticleParser.isCampusArticle(url)) {
            opening = true
            launcher.launch(CampusNoticeReaderActivity.intentFor(context, url, title))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NoticeReader(
    title: String,
    article: CampusNoticeArticleResult?,
    onBack: () -> Unit,
    onLogin: () -> Unit,
    onRetry: () -> Unit,
    onOpenOriginal: () -> Unit,
    saving: Boolean,
    onClickLink: (String, String) -> Unit,
) {
    Scaffold(bottomBar = {
        if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
    }, topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.campus_notice_reader_title)) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                        contentDescription = stringResource(R.string.campus_notice_reader_back),
                        modifier = Modifier.rotate(180f),
                    )
                }
            },
            actions = {
                TextButton(onClick = onOpenOriginal) { Text(stringResource(R.string.campus_notice_reader_open_original)) }
            },
        )
    }) { insets ->
        // HtmlCompat ignores table structure. Only documents with tables need a layout engine.
        if (article is CampusNoticeArticleResult.Ready && "<table" in article.html) {
            NoticeTableArticle(title, article.html, onClickLink, Modifier.fillMaxSize().padding(insets))
            return@Scaffold
        }
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            when (article) {
                null -> CircularProgressIndicator()
                CampusNoticeArticleResult.LoginRequired -> {
                    Text(stringResource(R.string.campus_notice_need_login))
                    TextButton(onClick = onLogin) { Text(stringResource(R.string.campus_notice_login)) }
                }
                CampusNoticeArticleResult.Unavailable -> {
                    Text(stringResource(R.string.campus_notice_reader_unavailable))
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.blog_retry)) }
                }
                is CampusNoticeArticleResult.Ready -> {
                    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
                    val linkColor = MaterialTheme.colorScheme.primary.toArgb()
                    val click by rememberUpdatedState(onClickLink)
                    val content = remember(article.html) {
                        val text = SpannableString(HtmlCompat.fromHtml(article.html, HtmlCompat.FROM_HTML_MODE_LEGACY))
                        // A default URLSpan always opens the system browser, losing the portal session.
                        for (span in text.getSpans(0, text.length, URLSpan::class.java)) {
                            val start = text.getSpanStart(span)
                            val end = text.getSpanEnd(span)
                            val label = text.subSequence(start, end).toString()
                            text.removeSpan(span)
                            text.setSpan(object : ClickableSpan() {
                                override fun onClick(widget: View) = click(span.url, label)
                            }, start, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        text
                    }
                    AndroidView(
                        modifier = Modifier.fillMaxWidth(),
                        factory = { context ->
                            TextView(context).apply {
                                textSize = 16f
                                movementMethod = LinkMovementMethod.getInstance()
                            }
                        },
                        update = { view ->
                            view.setTextColor(textColor)
                            view.setLinkTextColor(linkColor)
                            view.text = content
                        },
                    )
                }
            }
        }
    }
}
