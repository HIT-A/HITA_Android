package cn.limpu.hita.data.source.web.atrust

import android.content.Context
import cn.limpu.hita.BuildConfig
import cn.limpu.hita.utils.LogUtils

/**
 * 按构建开关创建 SDK 实现。
 *
 * `BuildConfig.ATRUST_SDK_ENABLED` 由 `app/build.gradle` 根据 AAR 是否存在注入：
 * - false：直接返回 no-op，主源码不需要 AAR；
 * - true：反射实例化 `SangforShenzhenATrustSdk`，失败也退回 no-op 并记录日志。
 */
object ShenzhenATrustSdkProvider {

    private const val SDK_IMPL_CLASS_NAME =
        "cn.limpu.hita.data.source.web.atrust.SangforShenzhenATrustSdk"

    fun create(context: Context): ShenzhenATrustSdk {
        if (!BuildConfig.ATRUST_SDK_ENABLED) {
            return NoopShenzhenATrustSdk()
        }
        return try {
            val implClass = Class.forName(SDK_IMPL_CLASS_NAME, true, context.classLoader)
            val instance = implClass.getDeclaredConstructor().newInstance()
            instance as? ShenzhenATrustSdk
                ?: NoopShenzhenATrustSdk().also {
                    LogUtils.e("Shenzhen aTrust SDK implementation has an unexpected type")
                }
        } catch (throwable: Throwable) {
            // AAR 缺失、ABI 不支持或反射受限时都必须保持可启动。
            LogUtils.e("Shenzhen aTrust SDK is unavailable in this build", throwable)
            NoopShenzhenATrustSdk()
        }
    }
}
