package cn.limpu.hita.data.source.web.atrust

import android.content.Context

/**
 * 没有 AAR、反射失败或构建未启用时的占位实现。
 *
 * 所有能力都返回"不可用/失败"，绝不抛出异常，调用方据此回退到现有 WebVPN 链路。
 */
internal class NoopShenzhenATrustSdk : ShenzhenATrustSdk {

    override val isAvailable: Boolean = false

    override val sdkVersion: String = ""

    override fun initialize(context: Context): Boolean = false

    override fun setAuthCallback(callback: ShenzhenATrustSdk.AuthCallback) = Unit

    override fun setLogoutCallback(callback: (code: Int, message: String?) -> Unit) = Unit

    override fun startAutoTicket(): Boolean = false

    override fun isAuthOk(): Boolean = false

    override fun startCasAuth(serverUrl: String, cookies: String, unityData: String) = Unit

    override fun cancelAuth() = Unit

    override fun logout() = Unit
}
