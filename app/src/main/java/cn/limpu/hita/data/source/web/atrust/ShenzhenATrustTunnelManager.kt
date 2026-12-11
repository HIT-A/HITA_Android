package cn.limpu.hita.data.source.web.atrust

import android.content.Context
import cn.limpu.hita.BuildConfig
import cn.limpu.hita.utils.LogUtils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Singleton

/**
 * 深圳校区内置 aTrust 通道的唯一状态机。
 *
 * 设计约束：
 * - 所有 SDK 调用都经过 [ShenzhenATrustSdk] 抽象，缺 AAR 时由 no-op 实现兜底；
 * - 初始化是幂等的，且只会在构建启用、用户开启通道或主动连接（[connect]）时发生；
 * - [ensureConnected] 永不弹窗、不抛异常，失败时调用方直接回退现有 WebVPN 链路；
 * - 日志只记录状态码与载荷长度，不打印 cookie、ticket 内容。
 *
 * 生产环境由 `ShenzhenATrustModule` 注入 Application Context；内部构造器允许 JVM 单测
 * 传入 null（单测不会触达真实 SDK 初始化）以验证状态机。
 */
@Singleton
class ShenzhenATrustTunnelManager internal constructor(
    applicationContext: Context?,
    private val sdk: ShenzhenATrustSdk,
    private val preferences: ShenzhenATrustPreferences,
    private val sdkEnabled: Boolean = BuildConfig.ATRUST_SDK_ENABLED,
) {

    // 生产环境由 Hilt 注入 Application；仅 JVM 单测允许为 null（此时不会触碰真实 SDK 初始化）。
    private val applicationContext: Context? = applicationContext?.applicationContext

    private class Attempt(val interactive: Boolean) {
        // CAS 回调与 SDK 上线可能在不同时间发生；业务调用只等待最终结果。
        val authenticated = CompletableDeferred<Boolean>()
        val result = CompletableDeferred<Boolean>()
    }

    private var pending: Attempt? = null
    private var restoreAttempted = false

    private val authCallback = object : ShenzhenATrustSdk.AuthCallback {
        override fun onSuccess() {
            synchronized(this@ShenzhenATrustTunnelManager) {
                pending?.authenticated?.complete(true)
            }
        }

        override fun onFailure(code: Int, message: String?) {
            ShenzhenATrustDebugLog.write("auth failure sdkError=$code")
            synchronized(this@ShenzhenATrustTunnelManager) {
                val attempt = pending
                if (attempt != null) failAttempt(attempt)
                else if (isEnabled && _state.value == ShenzhenATrustState.CONNECTED) {
                    updateState(ShenzhenATrustState.ONLINE_FAILED)
                }
            }
        }
    }

    private val logoutCallback: (Int, String?) -> Unit = { type, _ ->
        synchronized(this) {
            val attempt = pending
            if (attempt != null) {
                failAttempt(attempt)
            } else if (isEnabled && _state.value != ShenzhenATrustState.ONLINE_FAILED) {
                updateState(
                    if (type == LOGOUT_CODE_USER_ACTIVE) ShenzhenATrustState.DISCONNECTED
                    else ShenzhenATrustState.FAILED
                )
            }
        }
    }

    private val initializationLock = Any()

    @Volatile
    private var initialized = false

    @Volatile
    private var initializationFailed = false

    private val _state = MutableStateFlow(initialState())

    /** 当前通道状态，供 UI 与调用方订阅。 */
    val state: StateFlow<ShenzhenATrustState> = _state.asStateFlow()

    init {
        // 只登记回调持有者，不触发任何 SDK 初始化或网络请求。
        sdk.setAuthCallback(authCallback)
        sdk.setLogoutCallback(logoutCallback)
    }

    val isConnected: Boolean
        get() = _state.value == ShenzhenATrustState.CONNECTED && sdk.isAuthOk()

    val isEnabled: Boolean
        get() = sdkEnabled && sdk.isAvailable && preferences.enabled

    /** 最近一次认证成功时间（毫秒）；0 表示从未成功。 */
    val lastConnectedAt: Long
        get() = preferences.lastConnectedAt

    /**
     * 幂等初始化。仅当构建启用、SDK 可用且用户已开启通道时执行；失败置为
     * [ShenzhenATrustState.UNSUPPORTED]，不抛异常。
     */
    fun initializeIfNeeded() {
        if (!sdkEnabled) {
            updateState(ShenzhenATrustState.DISABLED)
            return
        }
        if (!sdk.isAvailable) {
            updateState(ShenzhenATrustState.UNSUPPORTED)
            return
        }
        if (!preferences.enabled) return
        ensureInitialized()
    }

    /** 用户切换内置通道开关。关闭会注销 SDK 会话，但保留最近连接时间。 */
    @Synchronized
    fun setEnabled(enabled: Boolean) {
        if (!enabled) {
            disconnect()
            return
        }
        preferences.enabled = true
        if (pending != null) return
        initializeIfNeeded()
        if (sdkEnabled && sdk.isAvailable && !initializationFailed) {
            if (sdk.isAuthOk()) markConnected() else updateState(ShenzhenATrustState.DISCONNECTED)
        }
    }

    suspend fun ensureConnected(timeoutMs: Long = DEFAULT_ENSURE_TIMEOUT_MS): Boolean =
        connectOrRestore(null, timeoutMs)

    suspend fun connect(
        payload: ShenzhenATrustPayload,
        timeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    ): Boolean = connectOrRestore(payload, timeoutMs)

    private suspend fun connectOrRestore(payload: ShenzhenATrustPayload?, timeoutMs: Long): Boolean {
        if (!sdkEnabled || !sdk.isAvailable || (payload == null && !preferences.enabled)) return false
        ensureInitialized()
        if (initializationFailed) return false

        val attempt = Attempt(interactive = payload != null)
        val existing = synchronized(this) {
            if (payload == null && !preferences.enabled) return false
            val active = pending
            if (active == null) {
                val previous = _state.value
                val rejected = previous == ShenzhenATrustState.FAILED ||
                    previous == ShenzhenATrustState.ONLINE_FAILED
                if (!rejected && sdk.isAuthOk()) {
                    markConnected()
                    return true
                }
                if (payload == null && (rejected || restoreAttempted)) {
                    if (previous == ShenzhenATrustState.CONNECTED) {
                        updateState(ShenzhenATrustState.DISCONNECTED)
                    }
                    return false
                }
                pending = attempt
                if (payload == null) restoreAttempted = true
                updateState(ShenzhenATrustState.CONNECTING)
                try {
                    if (payload != null) {
                        sdk.startCasAuth(CAS_SERVER_URL, payload.netscapeCookies, payload.unityData)
                    } else if (sdk.startAutoTicket()) {
                        attempt.authenticated.complete(true)
                    } else {
                        failAttempt(attempt)
                    }
                } catch (e: Exception) {
                    LogUtils.e("Shenzhen aTrust connection could not start", e)
                    failAttempt(attempt)
                }
            }
            active
        }
        if (existing != null) {
            val ready = withTimeoutOrNull(timeoutMs) { existing.result.await() } ?: return false
            if (!ready && payload != null && !existing.interactive &&
                _state.value == ShenzhenATrustState.DISCONNECTED) {
                return connect(payload, timeoutMs)
            }
            return ready && isConnected
        }

        try {
            return withTimeoutOrNull(timeoutMs) {
                if (attempt.authenticated.await()) {
                    while (!attempt.result.isCompleted) {
                        synchronized(this@ShenzhenATrustTunnelManager) {
                            if (pending === attempt && sdk.isAuthOk()) {
                                finishAttempt(attempt, ShenzhenATrustState.CONNECTED)
                            }
                        }
                        if (!attempt.result.isCompleted) delay(ONLINE_POLL_MS)
                    }
                }
                attempt.result.await() && isConnected
            } ?: false
        } finally {
            synchronized(this) {
                if (pending === attempt) {
                    failAttempt(attempt)
                    runCatching { sdk.cancelAuth() }
                }
            }
        }
    }

    @Synchronized
    fun disconnect() {
        preferences.enabled = false
        val attempt = pending
        val state = if (sdkEnabled && (!sdk.isAvailable || initializationFailed)) {
            ShenzhenATrustState.UNSUPPORTED
        } else ShenzhenATrustState.DISABLED
        if (attempt != null) finishAttempt(attempt, state) else updateState(state)
        restoreAttempted = false
        runCatching { sdk.cancelAuth() }
        runCatching { sdk.logout() }
    }

    suspend fun onForeground() {
        if (!isEnabled) return
        synchronized(this) {
            // 曾经在线但 SDK 已丢失连接时，允许为这一次掉线重新尝试票据。
            if (pending == null && _state.value == ShenzhenATrustState.CONNECTED && !sdk.isAuthOk()) {
                restoreAttempted = false
                updateState(ShenzhenATrustState.DISCONNECTED)
            }
        }
        ensureConnected()
    }

    fun currentSdkVersion(): String =
        if (sdk.isAvailable) runCatching { sdk.sdkVersion }.getOrDefault("") else ""

    fun currentState(): ShenzhenATrustState = _state.value

    private fun ensureInitialized() {
        if (!sdkEnabled || !sdk.isAvailable) return
        if (initialized || initializationFailed) return
        synchronized(initializationLock) {
            if (initialized || initializationFailed) return
            val context = applicationContext ?: return
            val success = runCatching { sdk.initialize(context) }.getOrElse { throwable ->
                LogUtils.e("Shenzhen aTrust SDK initialization threw", throwable)
                false
            }
            if (!success) {
                initializationFailed = true
                LogUtils.w("Shenzhen aTrust SDK is not usable on this device")
                updateState(ShenzhenATrustState.UNSUPPORTED)
                return
            }
            initialized = true
            if (_state.value == ShenzhenATrustState.DISABLED ||
                _state.value == ShenzhenATrustState.UNSUPPORTED
            ) {
                updateState(ShenzhenATrustState.DISCONNECTED)
            }
        }
    }

    private fun markConnected() {
        if (_state.value == ShenzhenATrustState.CONNECTED) return
        preferences.enabled = true
        preferences.lastConnectedAt = System.currentTimeMillis()
        updateState(ShenzhenATrustState.CONNECTED)
    }

    // 均在持有 manager 锁时调用。先更新状态，再唤醒等待同一次连接的调用方。
    private fun failAttempt(attempt: Attempt) {
        val state = when {
            attempt.authenticated.isCompleted -> ShenzhenATrustState.ONLINE_FAILED
            attempt.interactive -> ShenzhenATrustState.FAILED
            else -> ShenzhenATrustState.DISCONNECTED
        }
        finishAttempt(attempt, state)
    }

    private fun finishAttempt(attempt: Attempt, state: ShenzhenATrustState) {
        if (pending !== attempt) return
        pending = null
        if (state == ShenzhenATrustState.CONNECTED) markConnected() else updateState(state)
        attempt.authenticated.complete(false)
        attempt.result.complete(state == ShenzhenATrustState.CONNECTED)
    }

    private fun initialState(): ShenzhenATrustState = when {
        !sdkEnabled -> ShenzhenATrustState.DISABLED
        !sdk.isAvailable -> ShenzhenATrustState.UNSUPPORTED
        !preferences.enabled -> ShenzhenATrustState.DISABLED
        sdk.isAuthOk() -> ShenzhenATrustState.CONNECTED
        else -> ShenzhenATrustState.DISCONNECTED
    }

    private fun updateState(newState: ShenzhenATrustState) {
        val previousState = _state.value
        if (previousState == newState) return
        _state.value = newState
        LogUtils.i("Shenzhen aTrust state changed: $previousState -> $newState")
        ShenzhenATrustDebugLog.write("state $previousState -> $newState")
    }

    companion object {
        /** 深信服统一认证入口。 */
        const val CAS_SERVER_URL = "https://trust.hitsz.edu.cn"

        /** WebView 门户登录页。 */
        const val PORTAL_LOGIN_URL = "https://trust.hitsz.edu.cn/portal/#!/login"

        /** 直接跳转 CAS 的门户地址（跳过门户首页）。 */
        const val DIRECT_CAS_LOGIN_URL =
            "https://trust.hitsz.edu.cn/passport/v1/public/casLogin?sfDomain=hitcas"

        private const val ONLINE_POLL_MS = 100L
        private const val DEFAULT_ENSURE_TIMEOUT_MS = 4_000L
        private const val DEFAULT_CONNECT_TIMEOUT_MS = 25_000L
        private const val LOGOUT_CODE_USER_ACTIVE = 0
    }
}
