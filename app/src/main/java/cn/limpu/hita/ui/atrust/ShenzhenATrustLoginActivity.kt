package cn.limpu.hita.ui.atrust

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import cn.limpu.hita.BuildConfig
import cn.limpu.hita.R
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustAccess
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustCASPayloadParser
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustPayload
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustTunnelManager
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.utils.LogUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 深圳校区内置 aTrust 通道的交互式登录页。
 *
 * 流程与 iOS `ShenzhenATrustLoginSheet` 对齐：
 * 1. WebView 打开深信服门户，用桌面 UA 换取完整的统一身份认证表单；
 * 2. 认证成功后门户会跳到 `trust.hitsz.edu.cn/portal/shortcut.html`，拦截该主框架导航；
 * 3. 分别读取 trust / ids / hitsz 三个 origin 的 Cookie 头，交给
 *    [ShenzhenATrustCASPayloadParser] 合成 SDK 需要的载荷；
 * 4. 调 [ShenzhenATrustTunnelManager.connect] 完成握手，成功返回 `RESULT_OK`。
 *
 * 认证期间显示遮罩与取消入口；失败时保留页面并给出可读错误，用户可直接刷新重试。
 * 整个页面只为网页能力服务：WebView 禁止本地文件与 `content://` 访问。
 */
class ShenzhenATrustLoginActivity : AppCompatActivity() {

    private val manager by lazy { ShenzhenATrustAccess.manager(this) }

    private var webView: WebView? = null
    private var connectJob: Job? = null

    /** 同一次登录只提交一次载荷；刷新 / 重试后重新放开。 */
    private var payloadSubmitted = false

    private var connecting by mutableStateOf(false)
    private var pageProgress by mutableIntStateOf(0)
    private var errorRes by mutableStateOf<Int?>(null)

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            cancelAndFinish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 没有 SDK 的安装包不提供这个入口；直接结束而不是留一个不可用的空白页。
        if (!BuildConfig.ATRUST_SDK_ENABLED) {
            finish()
            return
        }
        onBackPressedDispatcher.addCallback(this, backCallback)
        setContent {
            HitaComposeTheme {
                ShenzhenATrustLoginScreen(
                    connecting = connecting,
                    progress = pageProgress,
                    errorRes = errorRes,
                    onBack = { cancelAndFinish() },
                    onRetry = { reloadPortal() },
                    onCancelConnect = { cancelConnect() },
                    onWebViewReady = { view -> bindWebView(view) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
    }

    override fun onPause() {
        // 页面可能带着轮询脚本：离开前台就停掉，回到前台由 onResume 恢复。
        webView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        connectJob?.cancel()
        connectJob = null
        val view = webView
        webView = null
        if (view != null) {
            view.stopLoading()
            view.destroy()
        }
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun bindWebView(view: WebView) {
        webView = view
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            // 门户只需要网页能力：禁用本地文件与 content:// 访问，避免把本地数据暴露给页面。
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            // 登录页会输入 CAS 账号口令，不写入 WebView 表单/密码库。
            @Suppress("DEPRECATION")
            saveFormData = false
            @Suppress("DEPRECATION")
            savePassword = false
            // 桌面 UA 才会渲染完整的统一身份认证表单；移动 UA 会引导去下载客户端。
            userAgentString = DESKTOP_USER_AGENT
            loadWithOverviewMode = true
            useWideViewPort = true
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            // 认证链路跨 trust / ids / hitsz 三个域，第三方 Cookie 必须放行。
            setAcceptThirdPartyCookies(view, true)
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(webView: WebView?, newProgress: Int) {
                pageProgress = newProgress
            }
        }
        view.webViewClient = createWebViewClient()
        view.loadUrl(ShenzhenATrustTunnelManager.PORTAL_LOGIN_URL)
    }

    private fun createWebViewClient(): WebViewClient = object : WebViewClient() {

        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest,
        ): Boolean {
            if (!request.isForMainFrame) return false
            return captureShortcut(request.url?.toString().orEmpty())
        }

        @Suppress("DEPRECATION")
        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
            captureShortcut(url)

        override fun onPageFinished(view: WebView, url: String) {
            super.onPageFinished(view, url)
            pageProgress = 100
            // 个别 WebView 对服务端 302 或脚本跳转只回调 onPageFinished，不回调
            // shouldOverrideUrlLoading；页面真正落在 shortcut.html 时补充识别一次。
            captureShortcut(url)
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError,
        ) {
            super.onReceivedError(view, request, error)
            if (!request.isForMainFrame) return
            // 认证中的导航可能被我们主动取消，此时不作为页面错误展示。
            if (connecting) return
            LogUtils.w("Shenzhen aTrust login page load failed: code=${error.errorCode}")
            errorRes = R.string.atrust_login_error_load
        }

        override fun onReceivedSslError(
            view: WebView?,
            handler: SslErrorHandler?,
            error: android.net.http.SslError?,
        ) {
            // 登录表单里可能有账号口令，证书错误一律中止，不提供「继续访问」。
            handler?.cancel()
            LogUtils.e("Shenzhen aTrust login page SSL error canceled")
            errorRes = R.string.atrust_login_error_ssl
        }
    }

    /** @return true 表示已识别为 CAS 回调页并取消了这次导航。 */
    private fun captureShortcut(url: String): Boolean {
        if (!ShenzhenATrustCASPayloadParser.isShortcutUrl(url)) return false
        submitPayload(url)
        return true
    }

    private fun submitPayload(url: String) {
        if (payloadSubmitted || connecting) return
        payloadSubmitted = true
        errorRes = null
        val cookieHeaders = LinkedHashMap<String, String>()
        COOKIE_ORIGINS.forEach { origin ->
            val header = runCatching {
                CookieManager.getInstance().getCookie(origin)
            }.getOrNull()
            if (!header.isNullOrBlank()) cookieHeaders[origin] = header
        }
        if (cookieHeaders.isEmpty()) {
            payloadSubmitted = false
            errorRes = R.string.atrust_login_error_no_cookies
            return
        }
        val payload = ShenzhenATrustCASPayloadParser.parse(url, cookieHeaders)
        if (payload.netscapeCookies.isBlank()) {
            payloadSubmitted = false
            errorRes = R.string.atrust_login_error_no_cookies
            return
        }
        // 日志只记录长度与数量，不打印 cookie / ticket 内容。
        LogUtils.d(
            "Shenzhen aTrust captured CAS payload: origins=${cookieHeaders.size} " +
                "unityDataLength=${payload.unityData.length} " +
                "cookiesLength=${payload.netscapeCookies.length}"
        )
        connect(payload)
    }

    private fun connect(payload: ShenzhenATrustPayload) {
        connecting = true
        connectJob = lifecycleScope.launch {
            val result = try {
                withTimeoutOrNull(WATCHDOG_TIMEOUT_MS) {
                    manager.connect(payload, timeoutMs = AUTH_TIMEOUT_MS)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtils.e("Shenzhen aTrust CAS connect failed", error)
                false
            }
            // 用户可能已经取消（或页面销毁）：取消后不得再覆盖界面状态。
            ensureActive()
            connecting = false
            when (result) {
                true -> {
                    setResult(RESULT_OK)
                    finish()
                }
                null -> {
                    // 管理器自身的 25 秒超时之外仍无回调：兜底撤销 SDK 侧认证。
                    manager.disconnect()
                    payloadSubmitted = false
                    errorRes = R.string.atrust_login_error_timeout
                }
                else -> {
                    payloadSubmitted = false
                    errorRes = R.string.atrust_login_error_failed
                }
            }
        }
    }

    /** 取消进行中的认证，回到浏览状态；页面与已填内容保留。 */
    private fun cancelConnect() {
        if (connectJob?.isActive == true) {
            connectJob?.cancel()
            manager.disconnect()
        }
        connecting = false
        payloadSubmitted = false
        errorRes = null
    }

    private fun reloadPortal() {
        if (connecting) return
        errorRes = null
        payloadSubmitted = false
        pageProgress = 0
        webView?.loadUrl(ShenzhenATrustTunnelManager.PORTAL_LOGIN_URL)
    }

    private fun cancelAndFinish() {
        if (connectJob?.isActive == true) {
            connectJob?.cancel()
            // 撤销 SDK 侧可能已经发起的认证，避免留下悬挂的 CAS 请求。
            manager.disconnect()
        }
        setResult(RESULT_CANCELED)
        finish()
    }

    companion object {
        /** 与 iOS 一致的 CAS 认证超时；对齐 [ShenzhenATrustTunnelManager.connect] 的默认值。 */
        private const val AUTH_TIMEOUT_MS = 25_000L

        /** 兜底看门狗：比管理器超时多留 5 秒，防止认证协程永久挂起。 */
        private const val WATCHDOG_TIMEOUT_MS = 30_000L

        /** 门户的桌面布局才带完整认证表单；这份 UA 只用于本 Activity 的 WebView。 */
        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        /** CAS 链路涉及的三个 origin，按契约分别取 Cookie 头后由解析器合并。 */
        private val COOKIE_ORIGINS = listOf(
            "https://trust.hitsz.edu.cn/",
            "https://ids-hit-edu-cn-s.hitsz.edu.cn/",
            "https://hitsz.edu.cn/",
        )
    }
}
