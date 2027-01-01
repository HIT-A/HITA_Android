package cn.limpu.hita.ui.eas.login

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebView

/** 深圳教务与 aTrust 的浏览器入口需要桌面标识，CAS 表单需要系统原生手机标识。 */
internal class ShenzhenLoginBrowser(
    private val view: WebView,
    private val desktopAgent: String,
    private val finished: () -> Boolean,
) {
    private val mobileAgent = view.settings.userAgentString
    private val main = Handler(Looper.getMainLooper())
    private var navigation = 0L

    init {
        view.settings.userAgentString = desktopAgent
    }

    fun pageStarted(url: String) {
        navigation++
        WebViewLoginActivity.updateShenzhenRendering(view, url)
    }

    /** 只在主文档 GET 发出前接管需要换标识的入口。子资源、POST 和回跳交给 WebView。 */
    fun shouldOverride(request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) return false
        val current = ++navigation
        if (finished() || request.method != "GET") return false
        val upgraded = WebLoginSuccessPolicy.shenzhenDirectHttpsUpgrade(request.url?.toString())
        val targetUri = if (upgraded != null) Uri.parse(upgraded) else request.url ?: return false
        val agent = agentForEntry(targetUri)
        if (upgraded == null && (agent == null || agent == view.settings.userAgentString)) return false
        val target = targetUri.toString()
        // 退出本次导航回调后再切换，避免加载中修改 UA 导致 WebView 重放请求。
        main.post {
            if (!finished() && navigation == current) loadEntry(target)
        }
        return true
    }

    /** 应用主动打开的入口和弹窗不会经过主窗口的 shouldOverrideUrlLoading。 */
    fun loadEntry(url: String) {
        if (finished()) return
        navigation++
        val agent = agentForEntry(Uri.parse(url))
        if (agent != null && agent != view.settings.userAgentString) {
            view.stopLoading()
            view.settings.userAgentString = agent
        }
        view.loadUrl(url)
    }

    private fun agentForEntry(uri: Uri): String? {
        if (uri.scheme != "https" || uri.userInfo != null || uri.port !in setOf(-1, 443) ||
            !uri.fragment.isNullOrEmpty()
        ) return null
        val path = uri.path.orEmpty().trimEnd('/').lowercase()
        val host = uri.host?.lowercase()
        if (host == "ids.hit.edu.cn" || host == "ids-hit-edu-cn-s.hitsz.edu.cn") {
            if (path != "/authserver/login") return null
            // service 中嵌套的回调地址不是当前请求的票据。只处理普通登录入口。
            if (uri.queryParameterNames.any { it.lowercase() !in loginParameters }) return null
            return mobileAgent
        }
        // 验证中和带票据的请求不重发。仅在回到无参数的常规入口时恢复桌面模式。
        if (uri.query != null) return null
        return when (host) {
            "jw.hitsz.edu.cn", "jw-hitsz-edu-cn.hitsz.edu.cn" ->
                if (path == "" || path == "/authentication/main" || path == "/cas") desktopAgent else null
            "trust.hitsz.edu.cn" -> if (path == "/portal/index") desktopAgent else null
            else -> null
        }
    }

    private companion object {
        val loginParameters = setOf("service", "locale", "renew", "gateway", "type")
    }
}
