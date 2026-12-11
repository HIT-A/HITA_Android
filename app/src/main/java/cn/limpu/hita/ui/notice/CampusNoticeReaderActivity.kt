package cn.limpu.hita.ui.notice

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.widget.TextView
import android.widget.Toast
import androidx.activity.compose.setContent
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.text.HtmlCompat
import cn.limpu.hita.R
import cn.limpu.hita.data.model.notice.CampusNotice
import cn.limpu.hita.data.repository.CampusNoticeArticleResult
import cn.limpu.hita.data.repository.CampusNoticeRepository
import cn.limpu.hita.data.source.web.notice.CampusNoticeArticleParser
import cn.limpu.hita.ui.design.HitaComposeTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class CampusNoticeReaderActivity : AppCompatActivity() {
    @Inject lateinit var repository: CampusNoticeRepository

    private var reload by mutableIntStateOf(0)
    private val login = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) reload++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (!CampusNoticeArticleParser.isCampusArticle(url)) {
            finish()
            return
        }
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        setContent {
            HitaComposeTheme {
                var article by remember { mutableStateOf<CampusNoticeArticleResult?>(null) }
                LaunchedEffect(url, reload) {
                    article = null
                    article = repository.readArticle(url)
                }
                NoticeReader(
                    title = title,
                    article = article,
                    onBack = { finish() },
                    onLogin = { login.launch(Intent(this, InfoPortalLoginActivity::class.java)) },
                    onRetry = { reload++ },
                    onOpenOriginal = {
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                            .onFailure {
                                Toast.makeText(this, R.string.campus_notice_reader_unavailable, Toast.LENGTH_SHORT).show()
                            }
                    },
                )
            }
        }
    }

    companion object {
        private const val EXTRA_URL = "notice_url"
        private const val EXTRA_TITLE = "notice_title"

        fun open(context: Context, notice: CampusNotice) {
            context.startActivity(Intent(context, CampusNoticeReaderActivity::class.java)
                .putExtra(EXTRA_URL, notice.url)
                .putExtra(EXTRA_TITLE, notice.title))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoticeReader(
    title: String,
    article: CampusNoticeArticleResult?,
    onBack: () -> Unit,
    onLogin: () -> Unit,
    onRetry: () -> Unit,
    onOpenOriginal: () -> Unit,
) {
    Scaffold(topBar = {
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
                    val content = remember(article.html) {
                        HtmlCompat.fromHtml(article.html, HtmlCompat.FROM_HTML_MODE_LEGACY)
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
