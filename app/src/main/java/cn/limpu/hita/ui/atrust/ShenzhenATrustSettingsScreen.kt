package cn.limpu.hita.ui.atrust

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.limpu.hita.R
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustState
import cn.limpu.hita.ui.design.HitaTheme
import java.text.DateFormat
import java.util.Date

/**
 * 深圳校园网通道设置页。
 *
 * 展示 SDK 状态机（[ShenzhenATrustState]）、SDK 版本与最近连接时间，
 * 提供连接 / 断开 / 重新认证与「校外使用内置通道」开关；
 * 系统里已有 VPN 或代理时给出冲突提示（只提示，不拦截）。
 *
 * 视觉沿用 HitaComposeTheme / [HitaTheme] 的设计 token 与 MaterialTheme 取色，
 * 不引入新的视觉体系。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShenzhenATrustSettingsScreen(
    state: ShenzhenATrustState,
    sdkVersion: String,
    lastConnectedAt: Long,
    enabled: Boolean,
    conflictDetected: Boolean,
    busy: Boolean,
    onBack: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onReauthenticate: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
) {
    val tokens = HitaTheme.tokens
    val lastConnectedValue = if (lastConnectedAt <= 0L) {
        stringResource(R.string.atrust_last_connected_never)
    } else {
        remember(lastConnectedAt) { formatConnectedAt(lastConnectedAt) }
    }
    val sdkVersionValue = if (sdkVersion.isBlank()) {
        stringResource(R.string.atrust_sdk_version_unknown)
    } else {
        sdkVersion
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.atrust_settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                            contentDescription = stringResource(R.string.atrust_back),
                            tint = MaterialTheme.colorScheme.onSurface,
                            // 复用列表右箭头并旋转成返回箭头，避免为一个图标新增资源。
                            modifier = Modifier.rotate(180f),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = tokens.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(tokens.spacing.md),
        ) {
            StatusCard(
                state = state,
                sdkVersionValue = sdkVersionValue,
                lastConnectedValue = lastConnectedValue,
            )
            if (conflictDetected) {
                ConflictCard()
            }
            ActionButtons(
                state = state,
                busy = busy,
                onConnect = onConnect,
                onDisconnect = onDisconnect,
                onReauthenticate = onReauthenticate,
            )
            Text(
                text = stringResource(R.string.atrust_settings_connect_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            EnabledSwitchCard(
                state = state,
                enabled = enabled,
                busy = busy,
                onToggleEnabled = onToggleEnabled,
            )
            Spacer(modifier = Modifier.height(tokens.spacing.xl))
        }
    }
}

@Composable
private fun StatusCard(
    state: ShenzhenATrustState,
    sdkVersionValue: String,
    lastConnectedValue: String,
) {
    val tokens = HitaTheme.tokens
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = tokens.spacing.md),
        shape = RoundedCornerShape(tokens.radius.lg),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(tokens.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(tokens.spacing.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(statusIndicatorColor(state)),
                )
                Text(
                    text = stringResource(state.labelRes()),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(start = tokens.spacing.sm),
                )
            }
            Text(
                text = stringResource(state.descriptionRes()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            InfoRow(
                label = stringResource(R.string.atrust_sdk_version_label),
                value = sdkVersionValue,
            )
            InfoRow(
                label = stringResource(R.string.atrust_last_connected_label),
                value = lastConnectedValue,
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    val tokens = HitaTheme.tokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = tokens.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ConflictCard() {
    val tokens = HitaTheme.tokens
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(tokens.radius.lg),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(tokens.spacing.md),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_baseline_error_24),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = tokens.spacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.atrust_conflict_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    text = stringResource(R.string.atrust_conflict_message),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(top = tokens.spacing.xs),
                )
            }
        }
    }
}

/**
 * 动作区：未连接时主按钮是「连接」，已连接 / 连接中时换成「断开」。
 * 「重新认证」始终在右侧：它会先断开再重新走一遍统一身份认证。
 */
@Composable
private fun ActionButtons(
    state: ShenzhenATrustState,
    busy: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onReauthenticate: () -> Unit,
) {
    val tokens = HitaTheme.tokens
    val supported = state != ShenzhenATrustState.UNSUPPORTED
    val connected = state == ShenzhenATrustState.CONNECTED ||
        state == ShenzhenATrustState.CONNECTING
    val compactPadding = PaddingValues(horizontal = tokens.spacing.sm, vertical = tokens.spacing.xs)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
    ) {
        if (connected) {
            Button(
                onClick = onDisconnect,
                enabled = !busy,
                contentPadding = compactPadding,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = stringResource(R.string.atrust_action_disconnect),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Button(
                onClick = onConnect,
                enabled = supported && !busy,
                contentPadding = compactPadding,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = stringResource(
                        if (busy) R.string.atrust_action_connecting
                        else R.string.atrust_action_connect,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        OutlinedButton(
            onClick = onReauthenticate,
            enabled = supported && !busy,
            contentPadding = compactPadding,
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = stringResource(R.string.atrust_action_reauth),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun EnabledSwitchCard(
    state: ShenzhenATrustState,
    enabled: Boolean,
    busy: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
) {
    val tokens = HitaTheme.tokens
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(tokens.radius.lg),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(tokens.spacing.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.atrust_switch_title),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.atrust_switch_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = tokens.spacing.xs),
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                // SDK 不可用时开关没有意义；静默票据尝试期间也锁住，避免与进行中的
                // 认证请求互相覆盖状态。
                enabled = state != ShenzhenATrustState.UNSUPPORTED && !busy,
            )
        }
    }
}

/** 状态指示灯：连接成功用主色，连接中用第三色，失败用错误色，其余用描边色。 */
@Composable
private fun statusIndicatorColor(state: ShenzhenATrustState): Color = when (state) {
    ShenzhenATrustState.CONNECTED -> MaterialTheme.colorScheme.primary
    ShenzhenATrustState.CONNECTING -> MaterialTheme.colorScheme.tertiary
    ShenzhenATrustState.FAILED, ShenzhenATrustState.ONLINE_FAILED -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.outline
}

/** 最近连接时间按系统 locale 格式化；时间戳本身来自 manager，不在这里落盘。 */
private fun formatConnectedAt(timestamp: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(timestamp))
