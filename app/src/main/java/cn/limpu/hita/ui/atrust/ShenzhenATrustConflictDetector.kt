package cn.limpu.hita.ui.atrust

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * 检测系统层可能与内置通道冲突的 VPN / 代理。
 *
 * 内置 aTrust 走 TCP 应用级代理，不注册系统 VPN；但设备上其他 VPN 应用或全局 HTTP 代理
 * 会改写路由，典型症状是「SDK 认证成功但业务请求仍然失败」。这里只在设置页给出提示，
 * 不拦截连接、不修改任何网络配置。
 *
 * 只读取当前活动的网络状态：`ACCESS_NETWORK_STATE` 是应用已有的普通权限，无需新增。
 */
internal object ShenzhenATrustConflictDetector {

    /**
     * @return true 表示当前活动网络已经挂载 VPN 传输，或配置了 HTTP 代理。
     */
    fun hasConflict(context: Context): Boolean {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return hasJavaProxy()
        val activeNetwork = connectivityManager.activeNetwork ?: return hasJavaProxy()
        val capabilities = runCatching {
            connectivityManager.getNetworkCapabilities(activeNetwork)
        }.getOrNull()
        if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return true
        val linkProperties = runCatching {
            connectivityManager.getLinkProperties(activeNetwork)
        }.getOrNull()
        if (linkProperties?.httpProxy != null) return true
        return hasJavaProxy()
    }

    /**
     * 部分模拟器与老设备把代理写在 Java 系统属性里，不体现在 [android.net.LinkProperties]。
     * 只判断是否存在，不读取具体地址，避免把主机名写进日志。
     */
    private fun hasJavaProxy(): Boolean =
        !System.getProperty("http.proxyHost").isNullOrBlank()
}
