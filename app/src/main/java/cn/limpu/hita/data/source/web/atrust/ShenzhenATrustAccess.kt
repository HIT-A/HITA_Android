package cn.limpu.hita.data.source.web.atrust

import android.content.Context
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * 非 Hilt 注入点（Activity/WebView 回调、Repository 等）获取单例 manager 的入口。
 */
object ShenzhenATrustAccess {

    fun manager(context: Context): ShenzhenATrustTunnelManager =
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            ShenzhenATrustEntryPoint::class.java,
        ).shenzhenATrustTunnelManager()
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ShenzhenATrustEntryPoint {
    fun shenzhenATrustTunnelManager(): ShenzhenATrustTunnelManager
}
