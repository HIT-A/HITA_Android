package cn.limpu.hita.ui.eas.login

import android.webkit.WebViewClient
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.source.web.eas.BenbuGateway
import java.net.URI

/** Pure URL and cookie rules shared by the WebView login flow and its tests. */
internal object WebLoginSuccessPolicy {

    private val benbuTeachingHosts = setOf(
        "jwts.hit.edu.cn", BenbuGateway.TEACHING_HOST, "jwts-hit-edu-cn.ivpn.hit.edu.cn",
    )
    private val benbuIdentityHosts = setOf(
        "ids.hit.edu.cn", "ids-hit-edu-cn-s.vpn.hit.edu.cn", "ids-hit-edu-cn-s.ivpn.hit.edu.cn",
    )

    fun canRetryShenzhenEntryViaPortal(
        mainFrame: Boolean,
        method: String,
        url: String,
        directEntry: String,
        error: Int?,
    ): Boolean = mainFrame && method == "GET" && url == directEntry && when (error) {
        WebViewClient.ERROR_HOST_LOOKUP, WebViewClient.ERROR_CONNECT, WebViewClient.ERROR_TIMEOUT -> true
        else -> false
    }

    fun isBenbuMfaPage(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.host?.lowercase() in benbuIdentityHosts &&
            uri.path.orEmpty().lowercase().startsWith("/authserver/reauthcheck/")
    }

    /** Never collect a teaching session from an identity/MFA or VPN portal page. */
    fun canCollectBenbuSession(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.scheme?.lowercase() in setOf("http", "https") &&
            uri.userInfo == null && uri.host?.lowercase() in benbuTeachingHosts &&
            !uri.path.orEmpty().contains("authserver", ignoreCase = true)
    }

    fun isBenbuAuthenticatedPage(url: String, cookies: Map<String, String>): Boolean {
        if (!canCollectBenbuSession(url)) return false
        val path = runCatching { URI(url).path }.getOrNull().orEmpty()
        return !path.contains("login", ignoreCase = true) &&
            !cookies["JSESSIONID"].isNullOrBlank() && !cookies["HIT"].isNullOrBlank()
    }

    fun shouldOpenWeihaiTeachingEntry(url: String, teachingBaseUrl: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val teachingBase = runCatching { URI(teachingBaseUrl) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            !uri.host.equals("webvpn.hitwh.edu.cn", ignoreCase = true) ||
            uri.port != -1 || uri.userInfo != null
        ) return false

        val path = uri.path.orEmpty().trim('/').lowercase()
        val teachingPath = teachingBase.path.orEmpty().trim('/').lowercase()
        return path.isEmpty() || path == "m/portal" || path == "portal/home" || path == teachingPath
    }

    /** 大小写不敏感地判断 cookies 中是否存在非空的 JSESSIONID。 */
    fun hasJsessionIdCookie(cookies: Map<String, String>): Boolean =
        cookies.any { (key, value) ->
            key.equals("JSESSIONID", ignoreCase = true) && value.isNotBlank()
        }

    fun shenzhenCookieProbeUrls(proxyBaseUrl: String, directBaseUrl: String): List<String> {
        val paths = listOf("/authentication/main", "/student_index", "/user/me", "/")
        return (listOf(proxyBaseUrl, directBaseUrl).distinctBy { it.trimEnd('/').lowercase() })
            .flatMap { base -> paths.map { path -> base.trimEnd('/') + path } }
    }

    fun shenzhenWebBaseUrl(host: String?, proxyBaseUrl: String, directBaseUrl: String): String {
        return if (host.equals(URI(directBaseUrl).host, ignoreCase = true)) {
            directBaseUrl.trimEnd('/')
        } else {
            proxyBaseUrl.trimEnd('/')
        }
    }

    /**
     * 直连教务把 canonical 外链配置为明文 `http://jw.hitsz.edu.cn`：CAS service 参数是
     * `http://jw.hitsz.edu.cn/casLogin`，票据换完会话后 302 到 `http://jw.hitsz.edu.cn/authentication/main`。
     * 落点判定只认 https；`SESSION` 不带 Secure 属性、http/https 通用，因此把非票据回调的 http 主框架
     * 地址升级到 https（`/casLogin?ticket=` 保持原 URL 完成票据校验，由后续 302 落到 https）。
     */
    fun shenzhenDirectHttpsUpgrade(url: String?): String? {
        val uri = runCatching { URI(url.orEmpty()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("http", ignoreCase = true) ||
            !uri.host.equals("jw.hitsz.edu.cn", ignoreCase = true) ||
            uri.userInfo != null || uri.port !in setOf(-1, 80)
        ) return null
        val path = uri.path.orEmpty()
        if (path.trimEnd('/').equals("/casLogin", ignoreCase = true)) return null
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        val fragment = uri.rawFragment?.let { "#$it" }.orEmpty()
        return "https://jw.hitsz.edu.cn" + (if (path.isEmpty()) "/" else path) + query + fragment
    }

    fun isShenzhenAuthenticatedPage(url: String, cookies: Map<String, String>): Boolean =
        isShenzhenLanding(url) && EASToken.hasShenzhenWebSessionCookies(cookies)

    // 直连和代理可能同时留有上次登录的同名票据。只读实际落点所在域，当前路径优先。
    fun shenzhenLandingProbes(url: String, probes: List<String>): List<String> {
        if (!isShenzhenLanding(url)) return emptyList()
        val current = URI(url)
        return (listOf(url.substringBefore('#')) + probes.filter {
            val probe = URI(it)
            probe.host.equals(current.host, ignoreCase = true) && probe.scheme == "https" &&
                probe.userInfo == null && probe.port in setOf(-1, 443)
        }).distinct()
    }

    fun isShenzhenLanding(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host.orEmpty().lowercase()
        val allowedHosts = setOf("jw.hitsz.edu.cn", "jw-hitsz-edu-cn.hitsz.edu.cn")
        if (host !in allowedHosts || !uri.scheme.equals("https", ignoreCase = true) ||
            uri.userInfo != null || uri.port !in setOf(-1, 443)
        ) return false
        // A SPA can display a challenge on top of the academic landing path.
        if (hasChallengeSegment(uri.path.orEmpty()) || hasChallengeSegment(uri.fragment.orEmpty())) return false

        val path = uri.path.orEmpty().lowercase()
        if (path.contains("login") || path.contains("authserver") ||
            path.contains("authentication/require") || path.contains("session/invalid")
        ) {
            return false
        }
        return path.isBlank() || path == "/" ||
            path.contains("authentication/main") ||
            // aTrust/CAS 验完票后 jw 会把代理地址回跳到 `/cas`，页面内容就是教务首页；
            // 不把它算作已登录，用户会停在一个不会再触发成功判定的页面上。
            path.trimEnd('/') == "/cas" ||
            path.contains("student_index") ||
            path.contains("user/me") ||
            path.contains("xszykb") ||
            path.contains("xsxk")
    }

    /** 深圳 aTrust 信任门户的任意 /portal 页面。 */
    fun isShenzhenTrustPortal(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (uri.scheme?.lowercase() != "https") return false
        if (!uri.host.orEmpty().equals("trust.hitsz.edu.cn", ignoreCase = true)) return false
        val path = uri.path.orEmpty().lowercase()
        return uri.userInfo == null && uri.port in setOf(-1, 443) &&
            (path == "/portal" || path.startsWith("/portal/"))
    }

    /**
     * 门户里的认证/引导页面：`shortcut.html`（会探测本地 aTrust 客户端）、
     * `#/login`（统一身份认证表单）、客户端下载页。
     *
     * 这些页面恰恰说明**还没连上**：教务入口无会话时会被 302 到这里。把这里当成
     * "已连接"再回跳教务入口，就形成 门户→教务→verify→门户 的无限重定向，页面
     * 永远停在 `shortcut.html` 的 Loading。所以它们绝不触发自动续跳。
     */
    fun isShenzhenTrustPortalAuthPage(url: String): Boolean {
        if (!isShenzhenTrustPortal(url)) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val path = uri.path.orEmpty().lowercase()
        if (path.startsWith("/portal/shortcut")) return true
        val route = uri.rawFragment.orEmpty().lowercase().removePrefix("!")
        return route.startsWith("/login") ||
            route.startsWith("/down_client") ||
            route.startsWith("/app_center/auth") ||
            hasChallengeSegment(uri.fragment.orEmpty()) || hasChallengeSegment(path)
    }

    fun isShenzhenChallenge(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return hasChallengeSegment(uri.path.orEmpty(), includeLogin = false) ||
            hasChallengeSegment(uri.fragment.orEmpty(), includeLogin = false)
    }

    private val challengeSegments = setOf(
        "auth", "authenticate", "captcha", "mfa", "reauth", "reauthcheck",
        "secondauth", "sms", "verify", "verification", "otp", "challenge",
        "verify_code", "sms_code", "waiting_for_verification", "two_factor", "second_auth",
    )

    private fun hasChallengeSegment(value: String, includeLogin: Boolean = true): Boolean =
        value.lowercase().substringBefore('?').removePrefix("!").split('/').any {
            (includeLogin && it == "login") || it in challengeSegments
        }

    /** 只有已知的门户首页可作为继续访问教务的信号。 */
    fun isShenzhenTrustPortalConnected(url: String, allowIndex: Boolean = true): Boolean {
        if (!isShenzhenTrustPortal(url) || isShenzhenTrustPortalAuthPage(url)) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val route = uri.rawFragment.orEmpty().substringBefore('?').removePrefix("!").trimEnd('/').lowercase()
        return route in setOf("/service", "/user_info") ||
            (allowIndex && route.isEmpty() && uri.path.orEmpty().trimEnd('/').lowercase() == "/portal/index")
    }

    /**
     * 深圳教务代理的"会话失活"页面：`/session/invalid`、`/authentication/require`。
     * 它们出现在教务 host 上，但不是已登录页，需要转 `/cas` 重新走一次统一身份认证。
     */
    fun isShenzhenReauthenticationPage(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (uri.host.orEmpty().lowercase() !in setOf(
                "jw.hitsz.edu.cn", "jw-hitsz-edu-cn.hitsz.edu.cn"
            )
        ) return false
        val path = uri.path.orEmpty().lowercase()
        return path.contains("/session/invalid") || path.endsWith("/authentication/require")
    }

    /**
     * 深圳教务登录入口：到达这里说明已离开 aTrust。
     *
     * 注意它不是"已登录"：`/session/invalid`、`/authentication/require` 也在这个 host 上，
     * 需要由 `ShenzhenWebAutoLogin.reauthenticationUrl` 转到 `/cas` 再走一次 CAS。
     */
    fun isShenzhenAcademicEntry(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.host.orEmpty().lowercase() in setOf("jw.hitsz.edu.cn", "jw-hitsz-edu-cn.hitsz.edu.cn")
    }
}
