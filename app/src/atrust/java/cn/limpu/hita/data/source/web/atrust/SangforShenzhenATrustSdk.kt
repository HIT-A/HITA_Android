package cn.limpu.hita.data.source.web.atrust

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.Keep
import cn.limpu.hita.utils.LogUtils
import com.sangfor.sdk.SFUemSDK
import com.sangfor.sdk.SFSecuritySDKFactory
import com.sangfor.sdk.base.SFAuthMode
import com.sangfor.sdk.base.SFAuthResultListener
import com.sangfor.sdk.base.SFAuthStatus
import com.sangfor.sdk.base.SFAuthType
import com.sangfor.sdk.base.SFBaseMessage
import com.sangfor.sdk.base.SFLogoutListener
import com.sangfor.sdk.base.SFLogoutType
import com.sangfor.sdk.base.SFSDKFlags
import com.sangfor.sdk.base.SFSDKMode
import com.sangfor.sdk.base.SFSDKOptions
import com.sangfor.sdk.entry.SFAuthEntry

/**
 * 基于 SangforSDK.aar（2.7.10.2）的真实实现，仅存在于 `src/atrust` 源集。
 *
 * 由 [ShenzhenATrustSdkProvider] 反射创建，因此必须保留无参构造函数与类名；
 * `@Keep` 防止 R8 在 release 构建中裁剪或重命名。
 */
@Keep
class SangforShenzhenATrustSdk : ShenzhenATrustSdk {

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    private var authCallback: ShenzhenATrustSdk.AuthCallback? = null
    private var logoutCallback: ((code: Int, message: String?) -> Unit)? = null

    private var authEntry: SFAuthEntry? = null
    private var pendingCookies: String = ""
    private var pendingUnityData: String = ""
    private var secondaryAuthDispatched: Boolean = false

    @Volatile
    private var initialized: Boolean = false

    /** AAR 存在即视为可用；设备/ABI 不支持会在 [initialize] 时返回 false。 */
    override val isAvailable: Boolean = true

    override val sdkVersion: String
        get() = runCatching { SFUemSDK.getInstance().sdkVersion }.getOrDefault("")

    override fun initialize(context: Context): Boolean {
        if (initialized) return true
        return runCatching {
            val sdk = SFUemSDK.getInstance()
            sdk.initSDK(
                context.applicationContext,
                SFSDKMode.MODE_SUPPORT_MUTABLE,
                buildFlags(),
                null,
            )
            sdk.setAuthResultListener(authResultListener)
            sdk.registerLogoutListener(logoutListener)
            sdk.sfConfig.setOptions(SFSDKOptions.OPTIONS_KEY_LOG_REPORT, LOG_REPORT_OPTIONS)
            initialized = true
            true
        }.getOrElse { throwable ->
            LogUtils.e("Sangfor aTrust SDK initialize failed", throwable)
            false
        }
    }

    override fun setAuthCallback(callback: ShenzhenATrustSdk.AuthCallback) {
        authCallback = callback
    }

    override fun setLogoutCallback(callback: (code: Int, message: String?) -> Unit) {
        logoutCallback = callback
    }

    override fun startAutoTicket(): Boolean = runCatching {
        initialized && SFUemSDK.getInstance().startAutoTicket()
    }.getOrDefault(false)

    override fun isAuthOk(): Boolean = runCatching {
        initialized && SFUemSDK.getInstance().authStatus == SFAuthStatus.AuthStatusAuthOk
    }.getOrDefault(false)

    override fun startCasAuth(serverUrl: String, cookies: String, unityData: String) {
        if (!initialized) {
            dispatchAuthFailure(ERROR_SDK_NOT_INITIALIZED, "aTrust SDK is not initialized")
            return
        }
        pendingCookies = cookies
        pendingUnityData = unityData
        secondaryAuthDispatched = false
        runCatching {
            val securitySdk = SFSecuritySDKFactory.getInstance().securitySDK
            if (securitySdk == null) {
                dispatchAuthFailure(
                    ERROR_SECURITY_SDK_UNAVAILABLE,
                    "aTrust security SDK is unavailable",
                )
                return
            }
            val entry = securitySdk.authEntry
            authEntry = entry
            val started = entry.startPrimaryAuth(
                serverUrl,
                SFAuthType.AUTH_TYPE_CAS_PRE,
                HashMap<String, String>(),
                SFAuthMode.CasAuth,
            )
            if (!started) {
                dispatchAuthFailure(
                    ERROR_CAS_START_FAILED,
                    "aTrust CAS primary authentication did not start",
                )
            }
        }.onFailure { throwable ->
            LogUtils.e("Sangfor aTrust CAS primary authentication threw", throwable)
            dispatchAuthFailure(
                ERROR_CAS_START_THREW,
                "aTrust CAS primary authentication failed to start",
            )
        }
    }

    override fun cancelAuth() {
        secondaryAuthDispatched = false
        pendingCookies = ""
        pendingUnityData = ""
        runCatching {
            if (initialized) SFUemSDK.getInstance().cancelAuth()
        }
    }

    override fun logout() {
        secondaryAuthDispatched = false
        pendingCookies = ""
        pendingUnityData = ""
        runCatching {
            if (initialized) SFUemSDK.getInstance().logout()
        }
    }

    private val authResultListener = object : SFAuthResultListener {
        override fun onAuthSuccess(message: SFBaseMessage?) {
            secondaryAuthDispatched = false
            dispatchAuthSuccess()
        }

        override fun onAuthFailed(message: SFBaseMessage?) {
            secondaryAuthDispatched = false
            val code = message?.mErrCode?.toInt() ?: ERROR_UNKNOWN_AUTH_FAILURE
            dispatchAuthFailure(code, message?.mErrStr)
        }

        override fun onAuthProgress(nextAuthType: SFAuthType?, message: SFBaseMessage?) {
            when (nextAuthType) {
                SFAuthType.AUTH_TYPE_CAS -> performSecondaryCasAuth()
                SFAuthType.AUTH_TYPE_PURE_TRUST_DEVICE,
                SFAuthType.AUTH_TYPE_PURE_BIND_AUTH_DEVICE -> performSecondaryDeviceAuth(nextAuthType)
                else -> {
                    val code = message?.mErrCode?.toInt() ?: ERROR_UNSUPPORTED_SECONDARY_AUTH
                    dispatchAuthFailure(
                        code,
                        "Unsupported secondary authentication: " +
                            (nextAuthType?.name ?: "unknown"),
                    )
                    runCatching { SFUemSDK.getInstance().cancelAuth() }
                }
            }
        }
    }

    private val logoutListener = object : SFLogoutListener {
        override fun onLogout(type: SFLogoutType?, message: SFBaseMessage?) {
            dispatchLogout(type?.intValue() ?: ERROR_UNKNOWN_AUTH_FAILURE, message?.mErrStr)
        }
    }

    private fun performSecondaryCasAuth() {
        if (secondaryAuthDispatched) return
        secondaryAuthDispatched = true
        val payload = mapOf(
            "cookies" to pendingCookies,
            "unityData" to pendingUnityData,
        )
        val started = runCatching {
            val entry = authEntry
            if (entry != null) {
                entry.doSecondaryAuth(SFAuthType.AUTH_TYPE_CAS, payload)
            } else {
                // SFUemSDK.doSecondaryAuth 返回 void，只要没抛异常就视为已发起。
                SFUemSDK.getInstance().doSecondaryAuth(SFAuthType.AUTH_TYPE_CAS, payload)
                true
            }
        }.getOrElse { throwable ->
            LogUtils.e("Sangfor aTrust CAS secondary authentication threw", throwable)
            false
        }
        if (!started) {
            dispatchAuthFailure(
                ERROR_CAS_SECONDARY_FAILED,
                "aTrust CAS secondary authentication failed",
            )
        }
    }

    private fun performSecondaryDeviceAuth(authType: SFAuthType) {
        val started = runCatching {
            val entry = authEntry
            if (entry != null) {
                entry.doSecondaryAuth(authType, HashMap())
            } else {
                SFUemSDK.getInstance().doSecondaryAuth(authType, HashMap())
                true
            }
        }.getOrElse { throwable ->
            LogUtils.e("Sangfor aTrust device secondary authentication threw", throwable)
            false
        }
        if (!started) {
            dispatchAuthFailure(
                ERROR_CAS_SECONDARY_FAILED,
                "aTrust device secondary authentication failed",
            )
        }
    }

    private fun dispatchAuthSuccess() {
        mainHandler.post { authCallback?.onSuccess() }
    }

    private fun dispatchAuthFailure(code: Int, message: String?) {
        LogUtils.w(
            "Sangfor aTrust authentication failure: code=$code " +
                "messageLength=${message?.length ?: 0}"
        )
        mainHandler.post { authCallback?.onFailure(code, message) }
    }

    private fun dispatchLogout(code: Int, message: String?) {
        LogUtils.i("Sangfor aTrust logout: code=$code messageLength=${message?.length ?: 0}")
        mainHandler.post { logoutCallback?.invoke(code, message) }
    }

    private fun buildFlags(): Int =
        SFSDKFlags.FLAGS_HOST_APPLICATION or
            SFSDKFlags.FLAGS_VPN_MODE_TCP or
            SFSDKFlags.FLAGS_SDP_SERVER or
            SFSDKFlags.FLAGS_DISABLE_IPV6_RESOLVE

    private companion object {
        const val LOG_REPORT_OPTIONS = """{"crashCollect":false,"crashReport":false}"""

        const val ERROR_UNKNOWN_AUTH_FAILURE = -1
        const val ERROR_SDK_NOT_INITIALIZED = -10
        const val ERROR_SECURITY_SDK_UNAVAILABLE = -11
        const val ERROR_CAS_START_FAILED = -12
        const val ERROR_CAS_START_THREW = -13
        const val ERROR_CAS_SECONDARY_FAILED = -15
        const val ERROR_UNSUPPORTED_SECONDARY_AUTH = -16
    }
}
