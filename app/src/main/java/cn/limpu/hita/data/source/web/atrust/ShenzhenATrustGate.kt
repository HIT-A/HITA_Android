package cn.limpu.hita.data.source.web.atrust

import android.content.Context
import cn.limpu.hita.BuildConfig
import cn.limpu.hita.utils.LogUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 深圳校区网络请求前的统一闸门。
 *
 * 任一条件不满足（构建未启用、通道未开启、认证失败、超时）都返回 false，
 * 调用方保持现有 WebView + WebVPN 回退链路，不得抛错或阻塞超过 5 秒。
 */
object ShenzhenATrustGate {

    private const val GATE_TIMEOUT_MS = 5_000L

    suspend fun ensureReady(context: Context): Boolean {
        if (!BuildConfig.ATRUST_SDK_ENABLED) return false
        return try {
            withTimeoutOrNull(GATE_TIMEOUT_MS) {
                ShenzhenATrustAccess.manager(context).ensureConnected()
            } ?: false
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (throwable: Throwable) {
            LogUtils.e("Shenzhen aTrust availability check failed", throwable)
            false
        }
    }
}
