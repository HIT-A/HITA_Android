package cn.limpu.hita.ui.main.blog

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.ViewConfiguration
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import cn.limpu.hita.R
import cn.limpu.hita.data.source.web.notice.CampusNoticeArticleParser
import cn.limpu.hita.ui.main.MainActivity
import kotlinx.coroutines.delay

internal enum class ArticleSection { BLOG, NOTICES }

private const val SECTION = "cn.limpu.hita.article.section"

internal fun Intent.articleSection(): ArticleSection? {
    val value = getStringExtra(SECTION) ?: return null
    return ArticleSection.entries.firstOrNull { it.name == value }
}

/** A normal Back preserves the parent, including nested articles, filters and scroll position. */
internal fun ComponentActivity.returnFromArticle(section: ArticleSection) {
    if (isFinishing || isDestroyed) return
    if (isTaskRoot) {
        // A restored reader may be the only activity left. Rebuild only the missing parent.
        startActivity(Intent(this, MainActivity::class.java).putExtra(SECTION, section.name))
    }
    finish()
}

internal fun ComponentActivity.installArticleBack(section: ArticleSection) {
    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = returnFromArticle(section)
    })
}

internal fun Context.openArticleInBrowser(url: String) {
    if (CampusNoticeArticleParser.isWebLink(url)) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        if (runCatching { startActivity(intent) }.isSuccess) return
    }
    Toast.makeText(this, R.string.campus_notice_link_failed, Toast.LENGTH_SHORT).show()
}

/** Scope double-back protection to this internal navigation, never to a browser or login result. */
@Composable
internal fun rememberArticleLauncher(): (Intent) -> Unit {
    var opening by remember { mutableStateOf(false) }
    var returning by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        opening = false
        returning = true
    }
    BackHandler(enabled = opening || returning) { returning = false }
    LaunchedEffect(returning) {
        if (returning) {
            delay(ViewConfiguration.getDoubleTapTimeout().toLong())
            returning = false
        }
    }
    return { intent ->
        if (!opening) {
            opening = true
            launcher.launch(intent)
        }
    }
}
