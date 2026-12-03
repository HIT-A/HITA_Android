package cn.limpu.hita.data.source.web.atrust

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.Keep
import cn.limpu.hita.utils.LogUtils
import com.sangfor.sdk.SFUemSDK
import com.sangfor.sdk.SFSecuritySDK
import com.sangfor.sdk.SFSecuritySDKFactory
import com.sangfor.sdk.base.SFAuthMode
import com.sangfor.sdk.base.SFAuthResultListener
import com.sangfor.sdk.base.SFAuthStatus
import com.sangfor.sdk.base.SFAuthType
import com.sangfor.sdk.base.SFBaseMessage
import com.sangfor.sdk.base.SFLineResultListener
import com.sangfor.sdk.base.SFLogoutListener
import com.sangfor.sdk.base.SFLogoutType
import com.sangfor.sdk.base.SFSDKFlags
import com.sangfor.sdk.base.SFSDKMode
import com.sangfor.sdk.base.SFSDKOptions
import com.sangfor.sdk.entry.SFAuthEntry
import com.sangfor.sdk.utils.SFLogN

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
    private var pendingServerUrl: String = ""
    private var secondaryAuthDispatched: Boolean = false
    private var securitySdk: SFSecuritySDK? = null
    private var lineListenerRegistered: Boolean = false
    @Volatile private var currentCasAttempt: Any? = null
    private var primaryAuthStarted: Boolean = false
    @Volatile private var waitingForCasPrimary: Boolean = false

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
            runCatching {
                sdk.sfLog.setLogLevel(SFLogN.DEBUG)
                SFLogN.setLogModeNative(SFLogN.MODE_ALL)
            }
            initialized = true
            ShenzhenATrustDebugLog.write("sdk initialize success version=${sdk.sdkVersion}")
            true
        }.getOrElse { throwable ->
            LogUtils.e("Sangfor aTrust SDK initialize failed", throwable)
            ShenzhenATrustDebugLog.write(
                "sdk initialize failed ${throwable.javaClass.simpleName}:${throwable.message}"
            )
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
        currentCasAttempt = Any()
        pendingServerUrl = serverUrl
        pendingCookies = cookies
        pendingUnityData = unityData
        secondaryAuthDispatched = false
        primaryAuthStarted = false
        waitingForCasPrimary = true
        runCatching {
            // 对齐 iOS：选路前先清掉上一次/自动发起的认证状态，防止 onSelectLineSuccess
            // 自动拉起一个多余的证书主认证，和后面的 CAS 主认证互相打架。
            SFUemSDK.getInstance().setAuthResultListener(authResultListener)
            SFUemSDK.getInstance().cancelAuth()
            val sdk = SFSecuritySDKFactory.getInstance().securitySDK
            if (sdk == null) {
                ShenzhenATrustDebugLog.write("sdk security SDK unavailable")
                dispatchAuthFailure(
                    ERROR_SECURITY_SDK_UNAVAILABLE,
                    "aTrust security SDK is unavailable",
                )
                return
            }
            securitySdk = sdk
            if (!lineListenerRegistered) {
                sdk.registerLineResultListener(lineResultListener)
                lineListenerRegistered = true
            }
            ShenzhenATrustDebugLog.write(
                "sdk line select start cookiesLength=${cookies.length} " +
                    "unityDataLength=${unityData.length}"
            )
            // 与 iOS bridge 一致：CAS 之前必须先选路，选路成功后再发起 CAS 主认证。
            // 少了这一步，native 的 AuthRuntime 没有当前线路上下文，会在写 sid 时失败。
            sdk.lineEntry.startSelectLine(serverUrl)
        }.onFailure { throwable ->
            LogUtils.e("Sangfor aTrust line selection threw", throwable)
            dispatchAuthFailure(
                ERROR_CAS_START_THREW,
                "aTrust line selection failed to start",
            )
        }
    }

    private val lineResultListener = object : SFLineResultListener {
        override fun onSelectLineSuccess(line: String?) {
            ShenzhenATrustDebugLog.write("sdk line select success line=${line.orEmpty()}")
            // 给选路内部可能自动发起的认证留出收敛时间，再发起 CAS 主认证。
            val attempt = currentCasAttempt ?: return
            mainHandler.postDelayed({
                if (currentCasAttempt === attempt) startCasPrimaryAuth()
            }, 500L)
        }

        override fun onSelectLineFailed(message: SFBaseMessage?) {
            if (!waitingForCasPrimary) return
            currentCasAttempt = null
            waitingForCasPrimary = false
            val code = message?.mErrCode?.toInt() ?: ERROR_CAS_START_FAILED
            ShenzhenATrustDebugLog.write(
                "sdk line select failed code=$code message=${message?.mErrStr.orEmpty()}"
            )
            mainHandler.post { dispatchAuthFailure(code, message?.mErrStr) }
        }
    }

    private fun startCasPrimaryAuth() {
        if (primaryAuthStarted) return
        primaryAuthStarted = true
        waitingForCasPrimary = false
        val sdk = securitySdk
        val entry = sdk?.authEntry
        if (sdk == null || entry == null) {
            ShenzhenATrustDebugLog.write("sdk cas start entryAvailable=false")
            dispatchAuthFailure(
                ERROR_SECURITY_SDK_UNAVAILABLE,
                "aTrust security SDK is unavailable",
            )
            return
        }
        authEntry = entry
        ShenzhenATrustDebugLog.write(
            "sdk cas start entryAvailable=true cookiesLength=${pendingCookies.length} " +
                "unityDataLength=${pendingUnityData.length}"
        )
        // 注意：Android 枚举的数值与 iOS 头文件相反——AUTH_TYPE_CAS=39 对应 iOS 的
        // SFAuthTypeCASPre，AUTH_TYPE_CAS_PRE=40 才是 CAS 二次认证。主认证必须用 39。
        val started = entry.startPrimaryAuth(
            pendingServerUrl,
            SFAuthType.AUTH_TYPE_CAS,
            HashMap<String, String>(),
            SFAuthMode.CasAuth,
        )
        ShenzhenATrustDebugLog.write("sdk cas start returned=$started")
        if (!started) {
            dispatchAuthFailure(
                ERROR_CAS_START_FAILED,
                "aTrust CAS primary authentication did not start",
            )
        }
    }

    override fun cancelAuth() {
        currentCasAttempt = null
        waitingForCasPrimary = false
        secondaryAuthDispatched = false
        pendingCookies = ""
        pendingUnityData = ""
        runCatching {
            if (initialized) SFUemSDK.getInstance().cancelAuth()
        }
    }

    override fun logout() {
        currentCasAttempt = null
        waitingForCasPrimary = false
        secondaryAuthDispatched = false
        pendingCookies = ""
        pendingUnityData = ""
        runCatching {
            if (initialized) SFUemSDK.getInstance().logout()
        }
    }

    private val authResultListener = object : SFAuthResultListener {
        override fun onAuthSuccess(message: SFBaseMessage?) {
            // 选路可触发另一条认证回调，当前 CAS 尚未开始时不能用它确认上线。
            if (waitingForCasPrimary) return
            secondaryAuthDispatched = false
            ShenzhenATrustDebugLog.write("sdk auth success sdkError=${message?.mErrCode}")
            dispatchAuthSuccess()
        }

        override fun onAuthFailed(message: SFBaseMessage?) {
            secondaryAuthDispatched = false
            val code = message?.mErrCode?.toInt() ?: ERROR_UNKNOWN_AUTH_FAILURE
            if (waitingForCasPrimary) {
                ShenzhenATrustDebugLog.write("sdk ignore pre-CAS auth failure sdkError=$code")
                return
            }
            ShenzhenATrustDebugLog.write(
                "sdk auth failed sdkError=$code"
            )
            dispatchAuthFailure(code, message?.mErrStr)
        }

        override fun onAuthProgress(nextAuthType: SFAuthType?, message: SFBaseMessage?) {
            if (waitingForCasPrimary) return
            ShenzhenATrustDebugLog.write(
                "sdk auth progress type=${nextAuthType?.name} " +
                    "value=${nextAuthType?.intValue()} code=${message?.mErrCode}"
            )
            val type = nextAuthType ?: run {
                dispatchAuthFailure(
                    message?.mErrCode?.toInt() ?: ERROR_UNSUPPORTED_SECONDARY_AUTH,
                    "Missing secondary authentication type",
                )
                return
            }
            when (type) {
                // 兼容两端命名差异：39/40 都可能是 CAS 二次认证。
                SFAuthType.AUTH_TYPE_CAS,
                SFAuthType.AUTH_TYPE_CAS_PRE -> performSecondaryCasAuth(type)
                SFAuthType.AUTH_TYPE_PURE_TRUST_DEVICE,
                SFAuthType.AUTH_TYPE_PURE_BIND_AUTH_DEVICE -> performSecondaryDeviceAuth(type)
                else -> {
                    val code = message?.mErrCode?.toInt() ?: ERROR_UNSUPPORTED_SECONDARY_AUTH
                    dispatchAuthFailure(
                        code,
                        "Unsupported secondary authentication: " + type.name,
                    )
                    runCatching { SFUemSDK.getInstance().cancelAuth() }
                }
            }
        }
    }

    private val logoutListener = object : SFLogoutListener {
        override fun onLogout(type: SFLogoutType?, message: SFBaseMessage?) {
            ShenzhenATrustDebugLog.write("sdk logout type=${type?.intValue()} sdkError=${message?.mErrCode}")
            dispatchLogout(type?.intValue() ?: ERROR_UNKNOWN_AUTH_FAILURE, message?.mErrStr)
        }
    }

    private fun performSecondaryCasAuth(authType: SFAuthType) {
        if (secondaryAuthDispatched) return
        secondaryAuthDispatched = true
        val payload = mapOf(
            "cookies" to pendingCookies,
            "unityData" to pendingUnityData,
        )
        ShenzhenATrustDebugLog.write(
            "sdk cas secondary type=${authType.name} value=${authType.intValue()} " +
                "cookiesLength=${pendingCookies.length} unityDataLength=${pendingUnityData.length}"
        )
        val started = runCatching {
            // 用文档化的全局入口发起二次认证；SFAuthEntry 的实例入口在真机上
            // 会在 save auth runtime(sid) 这一步失败，疑似走了另一套会话存储。
            SFUemSDK.getInstance().doSecondaryAuth(authType, payload)
            true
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
        ShenzhenATrustDebugLog.write(
            "sdk auth failure sdkError=$code"
        )
        LogUtils.w(
            "Sangfor aTrust authentication failure: code=$code " +
                "messageLength=${message?.length ?: 0}"
        )
        mainHandler.post { authCallback?.onFailure(code, message) }
    }

    private fun dispatchLogout(code: Int, message: String?) {
        LogUtils.i("Sangfor aTrust logout: type=$code messageLength=${message?.length ?: 0}")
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
