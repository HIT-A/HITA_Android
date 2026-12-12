package cn.limpu.hita.ui.main.homework

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.geniusta.GeniusTaError
import cn.limpu.hita.data.repository.geniusta.GeniusTaState
import cn.limpu.hita.data.repository.geniusta.GeniusTaStep
import cn.limpu.hita.data.repository.grader.GraderError
import cn.limpu.hita.data.repository.grader.GraderState

internal val TodoPlatform.titleRes: Int
    @StringRes get() = when (this) {
        TodoPlatform.GRADER -> R.string.grader_title
        TodoPlatform.GENIUSTA -> R.string.geniusta_title
    }

internal val GraderError.messageRes: Int
    @StringRes get() = when (this) {
        GraderError.AUTHENTICATION -> R.string.grader_authentication_error
        GraderError.NETWORK -> R.string.grader_network_error
        GraderError.STORAGE -> R.string.grader_storage_error
        GraderError.INVALID_RESPONSE -> R.string.grader_response_error
    }

internal val GeniusTaError.messageRes: Int
    @StringRes get() = when (this) {
        GeniusTaError.AUTHENTICATION -> R.string.geniusta_authentication_error
        GeniusTaError.NETWORK -> R.string.geniusta_network_error
        GeniusTaError.STORAGE -> R.string.geniusta_storage_error
        GeniusTaError.INVALID_RESPONSE -> R.string.geniusta_response_error
        GeniusTaError.COURSE_ACCESS -> R.string.geniusta_course_access_error
        GeniusTaError.PARTIAL -> R.string.geniusta_partial_error
    }

internal val GeniusTaState.failureMessageRes: Int?
    @StringRes get() = when (error) {
        GeniusTaError.AUTHENTICATION -> if (failedAt == GeniusTaStep.IDENTITY) R.string.geniusta_identity_error else error.messageRes
        GeniusTaError.NETWORK -> when (failedAt) {
            GeniusTaStep.LOGIN -> R.string.geniusta_network_login
            GeniusTaStep.IDENTITY -> R.string.geniusta_network_identity
            GeniusTaStep.COURSES -> R.string.geniusta_network_courses
            GeniusTaStep.ASSIGNMENTS -> R.string.geniusta_network_assignments
            null -> error.messageRes
        }
        GeniusTaError.INVALID_RESPONSE -> when (failedAt) {
            GeniusTaStep.LOGIN -> R.string.geniusta_invalid_login
            GeniusTaStep.IDENTITY -> R.string.geniusta_invalid_identity
            GeniusTaStep.COURSES -> R.string.geniusta_invalid_courses
            GeniusTaStep.ASSIGNMENTS -> R.string.geniusta_invalid_assignments
            null -> error.messageRes
        }
        else -> error?.messageRes
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TodoPlatformConnections(
    grader: GraderState?,
    geniusTa: GeniusTaState,
    onGraderLogin: () -> Unit,
    onGraderRefresh: () -> Unit,
    onGraderDisconnect: () -> Unit,
    onGeniusTaLogin: () -> Unit,
    onGeniusTaRefresh: () -> Unit,
    onGeniusTaDisconnect: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 8.dp
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val reloginStyle = MaterialTheme.typography.labelLarge
        val geniusRelogin = stringResource(R.string.homework_platform_relogin, stringResource(R.string.geniusta_title))
        val graderRelogin = if (grader != null) {
            stringResource(R.string.homework_platform_relogin, stringResource(R.string.grader_title))
        } else ""
        val reloginWidth = with(density) {
            maxOf(
                measurer.measure(geniusRelogin, style = reloginStyle, maxLines = 1).size.width,
                measurer.measure(graderRelogin, style = reloginStyle, maxLines = 1).size.width,
            ).toDp()
        }
        val minimumCardWidth = maxOf(104.dp + 56.dp * density.fontScale, reloginWidth + 18.dp)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
            maxItemsInEachRow = if (maxWidth >= minimumCardWidth * 2 + gap) 2 else 1,
        ) {
            if (grader != null) {
                TodoConnection(
                    TodoPlatform.GRADER, grader.accountId != null, grader.ready, grader.syncing, grader.needsLogin,
                    grader.error?.messageRes, onGraderLogin, onGraderRefresh, onGraderDisconnect,
                    modifier = Modifier.weight(1f),
                )
            }
            TodoConnection(
                TodoPlatform.GENIUSTA, geniusTa.accountId != null, geniusTa.ready, geniusTa.syncing, geniusTa.needsLogin,
                geniusTa.failureMessageRes, onGeniusTaLogin, onGeniusTaRefresh, onGeniusTaDisconnect,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun TodoConnection(
    platform: TodoPlatform,
    connected: Boolean,
    ready: Boolean,
    syncing: Boolean,
    needsLogin: Boolean,
    @StringRes error: Int?,
    onLogin: () -> Unit,
    onRefresh: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier,
) {
    val title = stringResource(platform.titleRes)
    val showRelogin = needsLogin && (connected || error != null)
    Surface(modifier, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        if (showRelogin || !connected) {
            val label = stringResource(if (showRelogin) R.string.homework_platform_relogin else R.string.homework_platform_login, title)
            TextButton(
                onClick = onLogin,
                enabled = ready && !syncing,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            return@Surface
        }
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    Modifier.weight(1f).padding(start = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                )
                if (syncing) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    }
                } else {
                    IconButton(onClick = onRefresh) {
                        Icon(painterResource(R.drawable.ic_todo_refresh), stringResource(R.string.homework_platform_refresh, title))
                    }
                }
                IconButton(onClick = onDisconnect, enabled = !syncing) {
                    Icon(painterResource(R.drawable.ic_todo_logout), stringResource(R.string.homework_platform_disconnect, title))
                }
            }
            if (error != null && !syncing) {
                Text(
                    text = stringResource(error),
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
