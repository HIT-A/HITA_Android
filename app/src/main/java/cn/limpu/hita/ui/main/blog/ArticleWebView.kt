package cn.limpu.hita.ui.main.blog

import android.content.Context
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import cn.limpu.hita.R

internal abstract class ArticleWebViewClient(
    private val releaseFailedView: (WebView) -> Unit,
) : WebViewClient() {
    final override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        releaseFailedView(view)
        return true
    }
}

/** A renderer can be reclaimed while a browser is in front. Keep navigation outside its lifetime. */
@Composable
internal fun ArticleWebView(
    modifier: Modifier,
    factory: (Context, (WebView) -> Unit) -> WebView,
    update: (WebView) -> Unit = {},
) {
    var failed by remember { mutableStateOf(false) }
    if (failed) {
        Box(modifier, contentAlignment = Alignment.Center) {
            TextButton(onClick = { failed = false }) { Text(stringResource(R.string.article_reload)) }
        }
        return
    }

    // Detach synchronously even if Compose is stopped. Never update or reuse a dead WebView.
    AndroidView(
        modifier = modifier,
        factory = { context ->
            FrameLayout(context).apply {
                val reader = factory(context) { lost ->
                    if (lost.parent === this) {
                        removeView(lost)
                        lost.destroy()
                        failed = true
                    }
                }
                addView(reader, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            }
        },
        update = { host -> (host.getChildAt(0) as? WebView)?.let(update) },
        onReset = null,
        onRelease = { host ->
            val view = host.getChildAt(0) as? WebView
            host.removeAllViews()
            view?.destroy()
        },
    )
}
