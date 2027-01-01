package cn.limpu.hita.data.source.web.eas

import cn.limpu.hita.BuildConfig
import java.net.URI

/**
 * 仅 debug 构建可用的本地联调 Web 教务地址覆盖钩子。
 *
 * 只接受 `http://127.0.0.1` 或 `http://localhost` 的回环地址（用于 MockJW + adb reverse），
 * release 构建中 [BuildConfig.DEBUG] 为 false，永远忽略覆盖值；不得指向任何公网地址。
 */
internal object ShenzhenDebugWebHostOverride {
    @Volatile
    private var overrideBaseUrl: String? = null

    fun setForDebugTesting(baseUrl: String?) {
        if (!BuildConfig.DEBUG) return
        overrideBaseUrl = sanitizeLoopback(baseUrl)
    }

    fun current(): String? {
        if (!BuildConfig.DEBUG) return null
        return overrideBaseUrl
    }

    internal fun sanitizeLoopback(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("http", ignoreCase = true)) return null
        val host = uri.host?.lowercase() ?: return null
        if (host != "127.0.0.1" && host != "localhost") return null
        if (uri.userInfo != null) return null
        return raw.trim().trimEnd('/')
    }
}
