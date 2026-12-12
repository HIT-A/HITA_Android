package cn.limpu.hita.ui.eas

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.endsWithoutData
import cn.limpu.hita.ui.design.HitaStaleBanner
import cn.limpu.hita.ui.design.StaleDataBanner
import cn.limpu.hita.ui.design.formatCachedAt
import com.limpu.component.data.DataState

internal fun academicRefreshFailure(vararg states: DataState<*>?): DataState<*>? {
    val failures = states.filterNotNull()
    return failures.firstOrNull { it.requiresAcademicLogin() }
        ?: failures.firstOrNull {
            it.refreshFailed || it.state.endsWithoutData() || it.stateRetried.endsWithoutData() ||
                it.state == DataState.STATE.NOT_AVAILABLE
        }
}

@Composable
internal fun AcademicRefreshFeedback(
    failure: DataState<*>,
    onRetry: () -> Unit,
    // Pass null when the host displays its own persistent login action.
    onRelogin: (() -> Unit)?,
) {
    if (failure.requiresAcademicLogin()) {
        val cachedAt = failure.cachedAtMillis
        val message = when {
            cachedAt != null -> stringResource(R.string.eas_session_expired_cached, formatCachedAt(cachedAt))
            failure.refreshFailed -> stringResource(R.string.eas_session_expired_cached_no_time)
            else -> stringResource(R.string.eas_session_expired)
        }
        HitaStaleBanner(message, onRelogin, stringResource(R.string.eas_relogin_entry))
    } else if (failure.refreshFailed) {
        StaleDataBanner(failure.cachedAtMillis, onRetry)
    } else {
        HitaStaleBanner(
            failure.message?.takeIf { it.isNotBlank() } ?: stringResource(R.string.eas_refresh_failed),
            onRetry,
            stringResource(R.string.stale_data_retry),
        )
    }
}
