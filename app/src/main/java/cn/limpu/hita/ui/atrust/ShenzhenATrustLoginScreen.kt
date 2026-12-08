package cn.limpu.hita.ui.atrust

import android.webkit.WebView
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import cn.limpu.hita.R
import cn.limpu.hita.ui.design.HitaTheme

/**
 * 深圳校园网认证登录页的 Compose 外壳：顶部工具栏 + WebView + 认证遮罩 / 错误提示。
 *
 * WebView 由宿主的 [ShenzhenATrustLoginActivity] 配置，这里只负责挂载与状态展示；
 * 页面文案全部来自 `strings.xml`。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShenzhenATrustLoginScreen(
    connecting: Boolean,
    progress: Int,
    @StringRes errorRes: Int?,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onCancelConnect: () -> Unit,
    onWebViewReady: (WebView) -> Unit,
) {
    val tokens = HitaTheme.tokens
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.atrust_login_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_close_24),
                            contentDescription = stringResource(R.string.atrust_login_close),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                },
                actions = {
                    TextButton(onClick = onRetry, enabled = !connecting) {
                        Text(stringResource(R.string.atrust_login_retry))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context -> WebView(context).also(onWebViewReady) },
            )
            if (!connecting && progress in 1..99) {
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter),
                )
            }
            if (!connecting && errorRes != null) {
                LoginErrorBanner(
                    messageRes = errorRes,
                    onRetry = onRetry,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(tokens.spacing.lg),
                )
            }
            if (connecting) {
                LoginConnectingOverlay(onCancel = onCancelConnect)
            }
        }
    }
}

@Composable
private fun LoginErrorBanner(
    @StringRes messageRes: Int,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = HitaTheme.tokens
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(tokens.radius.md),
            )
            .padding(horizontal = tokens.spacing.md, vertical = tokens.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_baseline_error_24),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = stringResource(messageRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier
                .weight(1f)
                .padding(start = tokens.spacing.sm),
        )
        TextButton(onClick = onRetry) {
            Text(stringResource(R.string.atrust_login_error_retry))
        }
    }
}

@Composable
private fun LoginConnectingOverlay(onCancel: () -> Unit) {
    val tokens = HitaTheme.tokens
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.32f)),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            shape = RoundedCornerShape(tokens.radius.lg),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
        ) {
            Column(
                modifier = Modifier.padding(tokens.spacing.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(tokens.spacing.md),
            ) {
                CircularProgressIndicator()
                Text(
                    text = stringResource(R.string.atrust_login_connecting),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                TextButton(onClick = onCancel) {
                    Text(stringResource(R.string.atrust_login_cancel))
                }
            }
        }
    }
}
