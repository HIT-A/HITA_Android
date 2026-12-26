package cn.limpu.hita.ui.eas.login

import cn.limpu.hita.data.source.web.eas.BenbuGateway
import java.net.URI

/** 校园门户与 aTrust 网关是不同页面。网关的登录壳不能作为认证成功的依据。 */
internal object BenbuLoginNavigation {
    private val legacyPortals = setOf("i-hit-edu-cn.vpn.hit.edu.cn", "i-hit-edu-cn.ivpn.hit.edu.cn")

    fun isPortalHome(url: String): Boolean {
        val uri = parse(url) ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (host == BenbuGateway.PORTAL_HOST) {
            if (!uri.scheme.equals("https", true) || uri.port != 1080) return false
        } else if (host !in legacyPortals || uri.port !in setOf(-1, 1080)) return false
        return uri.path.orEmpty().trimEnd('/') in setOf("/portal/home", "/portal")
    }

    fun isConnectedVpnPage(url: String): Boolean {
        val uri = parse(url) ?: return false
        if (uri.host?.lowercase() !in setOf("ivpn.hit.edu.cn", "vpn.hit.edu.cn") ||
            !uri.scheme.equals("https", true) || uri.port !in setOf(-1, 443)
        ) return false
        val path = uri.path.orEmpty().trimEnd('/').lowercase()
        val route = uri.fragment.orEmpty().substringBefore('?').removePrefix("!").trimEnd('/').lowercase()
        if (path !in setOf("/portal", "/portal/index")) return false
        return route in setOf("/service", "/user_info") || (path == "/portal/index" && route.isEmpty())
    }

    // 同一文档内的 hash 路由可能变化。不同文档的迟到回调不能触发教务跳转或收尾。
    fun isCurrentPage(current: String?, callback: String): Boolean =
        !current.isNullOrBlank() && current.substringBefore('#') == callback.substringBefore('#')

    private fun parse(url: String) = runCatching { URI(url) }.getOrNull()?.takeIf {
        it.userInfo == null && it.scheme?.lowercase() in setOf("https", "http")
    }
}
