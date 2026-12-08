package cn.limpu.hita.ui.atrust

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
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
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustDebugLog
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustPayload
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustTunnelManager
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.utils.LogUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 深圳校区内置 aTrust 通道的交互式登录页。
 *
 * 流程与 iOS `ShenzhenATrustLoginSheet` 对齐：
 * 1. WebView 直达统一身份认证（跳过 aTrust 门户 SPA 的本地客户端探测）；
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

    /** 每轮登录只清一次网关会话，随后用新的 CAS 票据认证。 */
    private var gatewayCookiesCleared = false

    /** authConfig 只消费一次，随后进入统一身份认证。 */
    private var authConfigHandled = false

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
                    onRetry = ::reloadPortal,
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
            // 多因子认证页可能用新窗口承载 APP 验证码，允许脚本开窗并留在同一个 WebView。
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            // 直达的是统一身份认证移动表单，用移动 UA 才能拿到手机端适配的页面。
            userAgentString = MOBILE_USER_AGENT
            // aTrust 门户/统一认证链路会夹带 http 子资源，NEVER_ALLOW 会把页面打成白屏。
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            loadWithOverviewMode = true
            useWideViewPort = true
        }
        // 深信服 / 统一认证的部分页面在硬件层下会白屏，沿用现有教务登录链路的做法。
        view.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            // 认证链路跨 trust / ids / hitsz 三个域，第三方 Cookie 必须放行。
            setAcceptThirdPartyCookies(view, true)
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(webView: WebView?, newProgress: Int) {
                pageProgress = newProgress
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?,
            ): Boolean {
                // 认证链路里的新窗口（如 APP 验证码）没有独立宿主，直接回到当前 WebView。
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                transport.webView = view
                resultMsg.sendToTarget()
                return true
            }
        }
        view.webViewClient = createWebViewClient()
        // 复用旧网关会话时门户会直接 normalLogin，拿不到新的一次性 CAS ticket；
        // 每次显式连接先清掉 aTrust 网关域的会话，保留 ids 的 CASTGC 以便免密换票。
        clearGatewayCookiesIfNeeded()
        // 先取 authConfig：服务端会下发 aTrust 会话 Cookie / CSRF，少了这一步后面的
        // /passport/v1/auth/cas 会直接 400。拿到配置后再跳统一认证。
        view.loadUrl(AUTH_CONFIG_URL)
    }

    /** 只清理 aTrust 网关自身的会话 Cookie，不碰统一身份认证的 CASTGC。 */
    private fun clearGatewayCookiesIfNeeded() {
        if (gatewayCookiesCleared) return
        gatewayCookiesCleared = true
        val manager = CookieManager.getInstance()
        GATEWAY_COOKIE_ORIGINS.forEach { origin ->
            val header = runCatching { manager.getCookie(origin) }.getOrNull().orEmpty()
            header.split(';').forEach { pair ->
                val name = pair.substringBefore('=').trim()
                if (name.isEmpty()) return@forEach
                manager.setCookie(origin, "$name=; Max-Age=0; Path=/; Secure")
                manager.setCookie(
                    origin,
                    "$name=; Max-Age=0; Path=/; Secure; Domain=.hitsz.edu.cn",
                )
            }
        }
        manager.flush()
    }

    private fun createWebViewClient(): WebViewClient = object : WebViewClient() {

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            super.onPageStarted(view, url, favicon)
            LogUtils.d("Shenzhen aTrust login page start: ${safeUrlForLog(url)}")
            ShenzhenATrustDebugLog.write("page start ${safeUrlForLog(url)}")
        }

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
            LogUtils.d(
                "Shenzhen aTrust login page finished: ${safeUrlForLog(url)} " +
                    "titleLength=${view.title?.length ?: 0}"
            )
            ShenzhenATrustDebugLog.write(
                "page finish ${safeUrlForLog(url)} titleLength=${view.title?.length ?: 0}"
            )
            if (!authConfigHandled && url.contains("/passport/v1/public/authConfig")) {
                authConfigHandled = true
                ShenzhenATrustDebugLog.write("authConfig loaded, opening direct CAS")
                view.loadUrl(ShenzhenATrustTunnelManager.DIRECT_CAS_LOGIN_URL)
                return
            }
            if (url.contains("/authserver/reAuthCheck/reAuthLoginView.do")) {
                // MFA 页面的 .mobile-page-center-box 依赖 100vh，WebView 里高度会算成 0 → 白屏。
                // 页面脚本渲染有先后，按多轮重试覆盖延迟渲染。
                listOf(0L, 400L, 1_200L).forEach { delayMs ->
                    view.postDelayed({
                        if (!isFinishing) applyMfaViewportFix(view)
                    }, delayMs)
                }
            }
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
            LogUtils.w(
                "Shenzhen aTrust login page load failed: " +
                    "code=${error.errorCode} url=${safeUrlForLog(request.url.toString())}"
            )
            errorRes = R.string.atrust_login_error_load
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: android.webkit.WebResourceResponse,
        ) {
            super.onReceivedHttpError(view, request, errorResponse)
            if (!request.isForMainFrame) return
            LogUtils.w(
                "Shenzhen aTrust login page HTTP error: " +
                    "status=${errorResponse.statusCode} url=${safeUrlForLog(request.url.toString())}"
            )
            ShenzhenATrustDebugLog.write(
                "http error status=${errorResponse.statusCode} " +
                    "url=${safeUrlForLog(request.url.toString())}"
            )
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

    /** 统一身份认证的 MFA 页面用 100vh 排版，WebView 里会算成 0 高度，这里补上真实高度。 */
    private fun applyMfaViewportFix(view: WebView) {
        val script = """
            (function() {
              try {
                var height = Math.round(window.innerHeight ||
                  (document.documentElement && document.documentElement.clientHeight) || 0);
                if (height <= 0) return 'ZERO_VIEWPORT_HEIGHT';
                var style = document.getElementById('hita-mfa-viewport-fix');
                if (!style) {
                  style = document.createElement('style');
                  style.id = 'hita-mfa-viewport-fix';
                  (document.head || document.documentElement).appendChild(style);
                }
                var centerHeight = Math.max(0, height - 44);
                var whiteBoxHeight = Math.max(0, height - 112);
                style.textContent =
                  'html,body{min-height:' + height + 'px!important;}' +
                  '.mobile-page-center-box{height:' + centerHeight + 'px!important;}' +
                  '.mobile-page-content-box{max-height:' + centerHeight + 'px!important;}' +
                  '.mobile-page-white-box{min-height:' + whiteBoxHeight + 'px!important;}';
                if (document.documentElement) document.documentElement.offsetHeight;
                return 'OK_' + height;
              } catch (e) { return 'ERR'; }
            })();
        """.trimIndent()
        view.evaluateJavascript(script) { result ->
            LogUtils.d("Shenzhen aTrust MFA viewport fix: ${result?.take(40)}")
            ShenzhenATrustDebugLog.write("mfa fix result=${result?.take(40)}")
        }
        view.evaluateJavascript(
            "(function(){try{return (document.body&&document.body.innerText||'').slice(0,120)}catch(e){return 'ERR'}})()"
        ) { text ->
            ShenzhenATrustDebugLog.write("mfa body=${text?.take(160)}")
        }
    }

    /** @return true 表示已识别为 CAS 回调页并取消了这次导航。 */
    private fun captureShortcut(url: String): Boolean {
        if (!ShenzhenATrustCASPayloadParser.isShortcutUrl(url)) return false
        if (authConfigHandled) submitPayload(url)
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
        ShenzhenATrustDebugLog.write(
            "captured payload origins=${cookieHeaders.size} " +
                "unityDataLength=${payload.unityData.length} " +
                "cookiesLength=${payload.netscapeCookies.length}"
        )
        logPayloadDiagnostics(payload)
        probeCapturedSession(cookieHeaders)
        connect(payload)
    }

    private fun logPayloadDiagnostics(payload: ShenzhenATrustPayload) {
        val unity = runCatching { JSONObject(payload.unityData) }.getOrNull()
        val keys = unity?.keys()?.asSequence()?.toList().orEmpty()
        val ticketLength = unity?.optString("ticket").orEmpty().length
        val cookieSummary = payload.netscapeCookies.lineSequence()
            .map { it.split('\t') }
            .filter { it.size >= 7 }
            .map { "${it[0]}:${it[5]}" }
            .toList()
        ShenzhenATrustDebugLog.write(
            "payload unityKeys=$keys ticketLength=$ticketLength cookies=$cookieSummary"
        )
    }

    /**
     * 调试探针：直接用 WebView 抓到的 Cookie 查一次 aTrust 在线态，确认
     * “session not found” 是 cookie 本身失效，还是 SDK 没把 cookie 存进去。
     */
    private fun probeCapturedSession(cookieHeaders: Map<String, String>) {
        val cookie = cookieHeaders[PROBE_COOKIE_ORIGIN].orEmpty()
        if (cookie.isBlank()) return
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val connection = (URL(PROBE_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    setRequestProperty("Cookie", cookie)
                }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }
                    ?.replace('\n', ' ')
                    ?.take(200)
                    .orEmpty()
                ShenzhenATrustDebugLog.write("onlineInfo probe code=$code body=$body")
            }.onFailure { error ->
                ShenzhenATrustDebugLog.write(
                    "onlineInfo probe failed ${error.javaClass.simpleName}:${error.message}"
                )
            }
        }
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
            ShenzhenATrustDebugLog.write("connect result=$result")
            when (result) {
                true -> {
                    setResult(RESULT_OK)
                    finish()
                }
                null -> {
                    // 管理器自身的 25 秒超时之外仍无回调：兜底撤销 SDK 侧认证。
                    manager.disconnect()
                    errorRes = R.string.atrust_login_error_timeout
                }
                else -> {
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
        errorRes = null
    }

    /** CAS 票据只能兑换一次；重试从网关重新取票。 */
    private fun reloadPortal() {
        if (connecting) return
        authConfigHandled = false
        webView?.stopLoading()
        errorRes = null
        payloadSubmitted = false
        pageProgress = 0
        // 重试时重新清一次网关会话，避免上一次失败留下的半截会话把 CAS 直接打回空白回调页。
        gatewayCookiesCleared = false
        clearGatewayCookiesIfNeeded()
        webView?.loadUrl(AUTH_CONFIG_URL)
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

    /** 日志里只保留 scheme/host/path，避免把 ticket、cookie 之类的查询串带出去。 */
    private fun safeUrlForLog(url: String): String {
        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return "invalid"
        return "${uri.scheme}://${uri.host}${uri.path.orEmpty()}"
    }

    companion object {
        /** 与 iOS 一致的 CAS 认证超时；对齐 [ShenzhenATrustTunnelManager.connect] 的默认值。 */
        private const val AUTH_TIMEOUT_MS = 25_000L

        /** 兜底看门狗：比管理器超时多留 5 秒，防止认证协程永久挂起。 */
        private const val WATCHDOG_TIMEOUT_MS = 30_000L

        /** 直达的是统一身份认证移动表单，用移动 UA 才能拿到手机端适配的登录页。 */
        private const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 6) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/146.0.0.0 Mobile Safari/537.36"

        /** 只清 aTrust 网关会话的域；ids 域不在其中，CASTGC 会保留。 */
        private val GATEWAY_COOKIE_ORIGINS = listOf(
            "https://trust.hitsz.edu.cn/",
            "https://jw-hitsz-edu-cn.hitsz.edu.cn/",
            "https://hitsz.edu.cn/",
        )

        /** 先取认证配置，aTrust 会在这里下发会话 Cookie / CSRF，后续 CAS 回调才不会被 400。 */
        private const val AUTH_CONFIG_URL =
            "https://trust.hitsz.edu.cn/passport/v1/public/authConfig?needTicket=1"

        /** 调试探针：用 trust 域的 Cookie 查在线态，验证抓到的会话是否真的有效。 */
        private const val PROBE_COOKIE_ORIGIN = "https://trust.hitsz.edu.cn/"
        private const val PROBE_URL =
            "https://trust.hitsz.edu.cn/passport/v1/user/onlineInfo"

        /** CAS 链路涉及的 origin；带路径的条目用来取 path 限定 Cookie（CASTGC/JSESSIONID/route）。 */
        private val COOKIE_ORIGINS = listOf(
            "https://trust.hitsz.edu.cn/",
            "https://trust.hitsz.edu.cn/portal/",
            "https://trust.hitsz.edu.cn/passport/",
            "https://ids-hit-edu-cn-s.hitsz.edu.cn/",
            "https://ids-hit-edu-cn-s.hitsz.edu.cn/authserver/",
            "https://ids-hit-edu-cn-s.hitsz.edu.cn/authserver/login",
            "https://hitsz.edu.cn/",
        )
    }
}
