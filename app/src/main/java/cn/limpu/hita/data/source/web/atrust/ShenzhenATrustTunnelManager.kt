package cn.limpu.hita.data.source.web.atrust

import android.content.Context
import cn.limpu.hita.BuildConfig
import cn.limpu.hita.utils.LogUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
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
) {

    // 生产环境由 Hilt 注入 Application；仅 JVM 单测允许为 null（此时不会触碰真实 SDK 初始化）。
    private val applicationContext: Context? = applicationContext?.applicationContext

    private val authCallback = object : ShenzhenATrustSdk.AuthCallback {
        override fun onSuccess() {
            LogUtils.i("Shenzhen aTrust authentication succeeded")
            // 成功即持久化用户意图；connect() 本身可能由"未开启"状态发起。
            markConnected()
            completeAuthAttempt(true)
        }

        override fun onFailure(code: Int, message: String?) {
            LogUtils.w(
                "Shenzhen aTrust authentication failed: code=$code " +
                    "messageLength=${message?.length ?: 0}"
            )
            ShenzhenATrustDebugLog.write(
                "auth failure code=$code messageLength=${message?.length ?: 0}"
            )
            completeAuthAttempt(false)
            updateState(ShenzhenATrustState.FAILED)
        }
    }

    private val logoutCallback: (code: Int, message: String?) -> Unit = { code, message ->
        LogUtils.w(
            "Shenzhen aTrust session logged out: code=$code " +
                "messageLength=${message?.length ?: 0}"
        )
        completeAuthAttempt(false)
        if (preferences.enabled) {
            updateState(
                if (code == LOGOUT_CODE_USER_ACTIVE) {
                    ShenzhenATrustState.DISCONNECTED
                } else {
                    ShenzhenATrustState.FAILED
                }
            )
        }
    }

    private val pendingAuth = AtomicReference<CompletableDeferred<Boolean>?>(null)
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
        get() = _state.value == ShenzhenATrustState.CONNECTED

    val isEnabled: Boolean
        get() = BuildConfig.ATRUST_SDK_ENABLED && sdk.isAvailable && preferences.enabled

    /** 最近一次认证成功时间（毫秒）；0 表示从未成功。 */
    val lastConnectedAt: Long
        get() = preferences.lastConnectedAt

    /**
     * 幂等初始化。仅当构建启用、SDK 可用且用户已开启通道时执行；失败置为
     * [ShenzhenATrustState.UNSUPPORTED]，不抛异常。
     */
    fun initializeIfNeeded() {
        if (!BuildConfig.ATRUST_SDK_ENABLED) {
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
    fun setEnabled(enabled: Boolean) {
        preferences.enabled = enabled
        if (!enabled) {
            completeAuthAttempt(false)
            runCatching { sdk.cancelAuth() }
            runCatching { sdk.logout() }
            updateState(
                when {
                    !BuildConfig.ATRUST_SDK_ENABLED -> ShenzhenATrustState.DISABLED
                    !sdk.isAvailable -> ShenzhenATrustState.UNSUPPORTED
                    else -> ShenzhenATrustState.DISABLED
                }
            )
            return
        }
        when {
            !BuildConfig.ATRUST_SDK_ENABLED -> updateState(ShenzhenATrustState.DISABLED)
            !sdk.isAvailable -> updateState(ShenzhenATrustState.UNSUPPORTED)
            else -> {
                ensureInitialized()
                when {
                    initializationFailed -> updateState(ShenzhenATrustState.UNSUPPORTED)
                    sdk.isAuthOk() -> markConnected()
                    else -> updateState(ShenzhenATrustState.DISCONNECTED)
                }
            }
        }
    }

    /**
     * 请求前确认通道可用：未启用或 SDK 不可用返回 false；已认证返回 true；否则只尝试
     * 一次 [ShenzhenATrustSdk.startAutoTicket]，失败即返回 false，绝不弹窗或抛异常。
     */
    suspend fun ensureConnected(timeoutMs: Long = DEFAULT_ENSURE_TIMEOUT_MS): Boolean {
        if (!isEnabled) return false
        ensureInitialized()
        if (initializationFailed) return false
        if (_state.value == ShenzhenATrustState.CONNECTED) return true
        if (sdk.isAuthOk()) {
            markConnected()
            return true
        }
        val started = withTimeoutOrNull(timeoutMs) {
            runCatching { sdk.startAutoTicket() }.getOrDefault(false)
        } ?: false
        if (!started) {
            updateState(ShenzhenATrustState.DISCONNECTED)
            return false
        }
        markConnected()
        return true
    }

    /**
     * 用 WebView 捕获的 CAS 载荷发起认证，等待回调或超时。
     *
     * @return true 表示认证成功；false 表示失败、超时或通道未启用。
     */
    suspend fun connect(
        payload: ShenzhenATrustPayload,
        timeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    ): Boolean {
        if (!BuildConfig.ATRUST_SDK_ENABLED || !sdk.isAvailable) return false
        ensureInitialized()
        if (initializationFailed) return false
        if (sdk.isAuthOk()) {
            markConnected()
            return true
        }

        val attempt = beginAuthAttempt()
        updateState(ShenzhenATrustState.CONNECTING)
        ShenzhenATrustDebugLog.write(
            "connect start unityDataLength=${payload.unityData.length} " +
                "cookieLength=${payload.netscapeCookies.length}"
        )
        LogUtils.d(
            "Shenzhen aTrust CAS authentication started: " +
                "unityDataLength=${payload.unityData.length} " +
                "cookieLength=${payload.netscapeCookies.length}"
        )
        val started = runCatching {
            sdk.startCasAuth(CAS_SERVER_URL, payload.netscapeCookies, payload.unityData)
            true
        }.getOrElse { throwable ->
            LogUtils.e("Shenzhen aTrust CAS authentication could not start", throwable)
            false
        }
        if (!started) {
            completeAuthAttempt(false)
            updateState(ShenzhenATrustState.FAILED)
            return false
        }

        val authenticated = try {
            withTimeoutOrNull(timeoutMs) { attempt.await() } ?: false
        } catch (cancellation: CancellationException) {
            completeAuthAttempt(false)
            throw cancellation
        }
        if (!authenticated) {
            runCatching { sdk.cancelAuth() }
            completeAuthAttempt(false)
            updateState(ShenzhenATrustState.FAILED)
            ShenzhenATrustDebugLog.write("connect timeout or rejected")
            LogUtils.w("Shenzhen aTrust CAS authentication did not complete in time")
        } else {
            ShenzhenATrustDebugLog.write("connect success")
        }
        return authenticated
    }

    /** 主动断开并注销 SDK 会话；同时清掉用户开关，避免下一次请求又静默重连。 */
    fun disconnect() {
        preferences.enabled = false
        completeAuthAttempt(false)
        runCatching { sdk.cancelAuth() }
        runCatching { sdk.logout() }
        updateState(
            when {
                !BuildConfig.ATRUST_SDK_ENABLED -> ShenzhenATrustState.DISABLED
                !sdk.isAvailable -> ShenzhenATrustState.UNSUPPORTED
                initializationFailed -> ShenzhenATrustState.UNSUPPORTED
                else -> ShenzhenATrustState.DISABLED
            }
        )
    }

    /** 应用回到前台时校正状态；已开启时会尝试重新挂载本地票据。 */
    fun onForeground() {
        if (!BuildConfig.ATRUST_SDK_ENABLED) {
            updateState(ShenzhenATrustState.DISABLED)
            return
        }
        if (!sdk.isAvailable) {
            updateState(ShenzhenATrustState.UNSUPPORTED)
            return
        }
        if (!preferences.enabled) return
        ensureInitialized()
        if (initializationFailed) {
            updateState(ShenzhenATrustState.UNSUPPORTED)
            return
        }
        if (sdk.isAuthOk()) {
            markConnected()
            return
        }
        if (_state.value == ShenzhenATrustState.CONNECTING) return
        val rearmed = runCatching { sdk.startAutoTicket() }.getOrDefault(false)
        if (rearmed) {
            markConnected()
        } else if (_state.value == ShenzhenATrustState.CONNECTED) {
            updateState(ShenzhenATrustState.DISCONNECTED)
        }
    }

    fun currentSdkVersion(): String =
        if (sdk.isAvailable) runCatching { sdk.sdkVersion }.getOrDefault("") else ""

    fun currentState(): ShenzhenATrustState = _state.value

    private fun ensureInitialized() {
        if (!BuildConfig.ATRUST_SDK_ENABLED || !sdk.isAvailable) return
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
        preferences.enabled = true
        preferences.lastConnectedAt = System.currentTimeMillis()
        updateState(ShenzhenATrustState.CONNECTED)
    }

    private fun beginAuthAttempt(): CompletableDeferred<Boolean> {
        val attempt = CompletableDeferred<Boolean>()
        pendingAuth.getAndSet(attempt)?.complete(false)
        return attempt
    }

    private fun completeAuthAttempt(success: Boolean) {
        pendingAuth.getAndSet(null)?.complete(success)
    }

    private fun initialState(): ShenzhenATrustState = when {
        !BuildConfig.ATRUST_SDK_ENABLED -> ShenzhenATrustState.DISABLED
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

        private const val DEFAULT_ENSURE_TIMEOUT_MS = 4_000L
        private const val DEFAULT_CONNECT_TIMEOUT_MS = 25_000L
        private const val LOGOUT_CODE_USER_ACTIVE = 0
    }
}
