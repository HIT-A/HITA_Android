package cn.limpu.hita.data.source.web.atrust

import android.content.Context

/**
 * 内置 aTrust SDK 的最小抽象。
 *
 * 只有 `app/src/atrust` 下的真实实现可以依赖 `com.sangfor.**`；本接口与其余
 * `main` 代码必须保持对 SDK 的零依赖，以便在没有 AAR 的构建里照常编译启动。
 */
interface ShenzhenATrustSdk {

    /** SDK 类是否存在于当前安装包中。 */
    val isAvailable: Boolean

    /** SDK 原生版本号；不可用时返回空串。 */
    val sdkVersion: String

    /** 初始化 SDK；同一进程内重复调用应保持幂等。 */
    fun initialize(context: Context): Boolean

    fun setAuthCallback(callback: AuthCallback)

    fun setLogoutCallback(callback: (code: Int, message: String?) -> Unit)

    /** 尝试用本地票据静默恢复会话。 */
    fun startAutoTicket(): Boolean

    /** 当前是否已完成认证。 */
    fun isAuthOk(): Boolean

    /** 发起 CAS 主认证；结果通过 [AuthCallback] 返回。 */
    fun startCasAuth(serverUrl: String, cookies: String, unityData: String)

    fun cancelAuth()

    fun logout()

    interface AuthCallback {
        fun onSuccess()
        fun onFailure(code: Int, message: String?)
    }
}
