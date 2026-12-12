package cn.limpu.hita.ui.main.homework

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import cn.limpu.hita.R
import cn.limpu.hita.data.model.homework.ImportedTodo
import cn.limpu.hita.data.repository.geniusta.GeniusTaRepository
import cn.limpu.hita.data.repository.grader.GraderError
import cn.limpu.hita.data.repository.grader.GraderRepository
import cn.limpu.hita.data.source.preference.TodoLoginCredential
import cn.limpu.hita.data.source.preference.TodoLoginProvider
import cn.limpu.hita.data.source.preference.TodoPlatformCredentialStore
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustGate
import cn.limpu.hita.data.source.web.eas.HttpCampusReachabilityProbe
import cn.limpu.hita.data.source.web.grader.GraderCasLoginPolicy
import cn.limpu.hita.data.source.web.grader.GraderSessionPolicy
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.eas.login.ShenzhenTrustPortalAutoLogin
import cn.limpu.hita.BuildConfig
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shared login surface. Only Grader opens a browser. Credentials never cross providers. */
@AndroidEntryPoint
class TodoPlatformLoginActivity : AppCompatActivity() {
    @Inject lateinit var repository: GraderRepository
    @Inject lateinit var geniusTa: GeniusTaRepository
    @Inject lateinit var credentialStore: TodoPlatformCredentialStore

    /** 只回答「直连通不通」，超时 2.5s；不通即按校外处理。 */
    private val reachability = HttpCampusReachabilityProbe()

    private lateinit var provider: TodoLoginProvider
    private var saved by mutableStateOf<TodoLoginCredential?>(null)
    private var autoSubmit = false
    private var loginForm by mutableStateOf<TodoLoginFormState?>(null)
    private val formReady get() = loginForm != null
    private var forgetting by mutableStateOf(false)
    private var attempt by mutableStateOf<BrowserAttempt?>(null)
    private var officialPage by mutableStateOf(false)
    private var loading by mutableStateOf(true)
    private var verifying by mutableStateOf(false)
    private var error by mutableStateOf<Int?>(null)
    private var navigationTimeout: Job? = null
    private var verification: Job? = null

    /** 每次重开登录流程递增；用来作废还在探测入口的那一次尝试。 */
    private var loginGeneration = 0

    /** 内置 aTrust 直连尝试失败过一次后，本轮登录改走探测/网关，避免反复撞同一堵墙。 */
    private var tunnelDirectFailed = false

    private class BrowserAttempt(
        val view: WebView,
        val cookies: CookieManager,
        val isolated: Boolean,
        val entry: GraderSessionPolicy.Entry,
        var expectedAccountId: String?,
        val proofToken: String?,
    ) {
        var pendingSave: Pair<String, String>? = null
        var navigation = 0
        var failedNavigation: Int? = null
        var formNavigation: Int? = null
        var formUrl: String? = null
        var accountTabOpened = false
        var exactSubmission = false
        var lastCookie: String? = null
        var trustPortalNavigation: Int? = null
        var trustPortalAttempts = 0
        var forceWebModeApplied = false
        var ssoNavigationStarted = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        provider = TodoLoginProvider.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_PROVIDER) }
            ?: return finish()
        title = getString(R.string.homework_platform_login, getString(provider.titleRes))
        autoSubmit = savedInstanceState == null
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setContent { HitaComposeTheme { LoginContent() } }

        lifecycleScope.launch {
            val credential = credentialStore.read(provider)
            if (isFinishing) return@launch
            val accountId = when (provider) {
                TodoLoginProvider.GRADER -> repository.state.value?.accountId
                TodoLoginProvider.GENIUSTA -> geniusTa.state.value?.accountId
            }
            saved = credential?.takeIf { accountId == null || it.accountId == accountId }
            when (provider) {
                TodoLoginProvider.GRADER -> beginLogin(saved?.accountId)
                TodoLoginProvider.GENIUSTA -> {
                    loading = false
                    prepareForm()
                }
            }
        }
    }

    @Composable
    private fun LoginContent() {
        TodoLoginPage(provider, loading, error) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val current = attempt
                if (current != null) GraderLoginBrowser(current.view, officialPage)
                if (!officialPage) Surface(Modifier.fillMaxSize()) {
                    val form = loginForm
                    if (form != null && !isFinishing) TodoLoginForm(
                        provider = provider,
                        form = form,
                        busy = loading || forgetting,
                        onForget = ::forgetCredential,
                        onLogin = ::submitLogin,
                        onDismiss = ::finish,
                        onUseWeb = if (current == null) null else ({
                            current.expectedAccountId = null
                            showOfficial()
                        }),
                    )
                }
            }
            if (!formReady) BrowserActions()
        }
    }

    @Composable
    private fun BrowserActions() {
        if (officialPage && saved != null) {
            TextButton(
                enabled = !loading && !forgetting,
                onClick = ::forgetCredential,
            ) { Text(stringResource(R.string.todo_platform_forget_password)) }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = { finish() }) { Text(stringResource(R.string.homework_cancel)) }
            if (provider == TodoLoginProvider.GRADER && (officialPage || error != null)) {
                TextButton(onClick = {
                    autoSubmit = false
                    beginLogin()
                }, enabled = !verifying && !forgetting) {
                    Text(stringResource(R.string.todo_platform_restart_login))
                }
                val current = attempt
                if (current?.lastCookie != null && error != null) {
                    TextButton(onClick = { retryCookie(current) }, enabled = !loading && !forgetting) {
                        Text(stringResource(R.string.homework_retry))
                    }
                }
            }
        }
    }

    private fun prepareForm() {
        loginForm = TodoLoginFormState(saved, autoSubmit)
        autoSubmit = false
    }

    private fun forgetCredential() {
        if (forgetting || loading || isFinishing) return
        forgetting = true
        lifecycleScope.launch {
            try {
                if (!credentialStore.forget(provider)) {
                    error = R.string.todo_platform_credential_error
                    return@launch
                }
                saved = null
                autoSubmit = false
                loginForm?.forgotten()
                attempt?.apply {
                    expectedAccountId = null
                    pendingSave = null
                }
                if (error == R.string.todo_platform_credential_error) error = null
            } finally {
                forgetting = false
            }
        }
    }

    private fun submitLogin(username: String, password: String, remember: Boolean, expectedId: String?) {
        if (loading || forgetting || !formReady || isFinishing) return
        currentFocus?.clearFocus()
        error = null
        if (provider == TodoLoginProvider.GRADER) {
            fillPreparedForm(username, password, remember, expectedId)
            return
        }
        loading = true
        lifecycleScope.launch {
            try {
                val connected = geniusTa.connect(username, password, expectedId)
                if (isFinishing) return@launch
                val state = geniusTa.state.value
                val accountId = state?.accountId
                if (!connected || state == null || state.needsLogin || accountId.isNullOrBlank() ||
                    (expectedId != null && accountId != expectedId)
                ) {
                    error = state?.failureMessageRes ?: R.string.geniusta_authentication_error
                    return@launch
                }
                finishLogin(accountId, state.tasks, if (remember) username to password else null, state.failureMessageRes)
            } finally {
                loading = false
            }
        }
    }

    private suspend fun finishLogin(
        accountId: String,
        tasks: List<ImportedTodo>,
        remember: Pair<String, String>?,
        readError: Int? = null,
    ) {
        val savedOk = remember == null || credentialStore.save(
            provider, TodoLoginCredential(remember.first, remember.second, accountId),
        )
        if (isFinishing) return
        val now = System.currentTimeMillis()
        val count = tasks.count { !it.completed && !it.submitted && it.dueAt >= now }
        val platform = getString(provider.titleRes)
        val message = when {
            !savedOk -> getString(R.string.todo_platform_credential_error)
            readError != null -> getString(readError)
            count == 0 -> getString(R.string.todo_platform_empty, platform)
            else -> getString(R.string.todo_platform_synced, platform, count)
        }
        setResult(Activity.RESULT_OK, Intent().putExtra(RESULT_MESSAGE, message))
        finish()
    }

    /**
     * 先选入口再开浏览器。
     *
     * `grader.hitsz.edu.cn` 只在内网可达（公网 DNS 给的是 `10.249.12.224`），校外必须走
     * aTrust 网关域。判据与威海的入口选择一致：探测不通就回落网关，宁可多走一层，
     * 也不把用户挡在门外。
     */
    private fun beginLogin(expectedAccountId: String? = null) {
        if (provider != TodoLoginProvider.GRADER || isFinishing) return
        resetBrowser()
        currentFocus?.clearFocus()
        loading = true
        // 重新打开或退出后，丢弃上一次的异步探测结果。
        val generation = ++loginGeneration
        lifecycleScope.launch {
            val entry = chooseEntry()
            if (isFinishing || generation != loginGeneration) return@launch
            openBrowser(entry, expectedAccountId)
        }
    }

    private suspend fun chooseEntry(): GraderSessionPolicy.Entry {
        val direct = GraderSessionPolicy.Entry.DIRECT
        // 内置 aTrust 通道已就绪时直连域可达：跳过直连探测，也不走网关的 forceWeb 流程。
        val tunnelReady = ShenzhenATrustGate.ensureReady(applicationContext)
        trace("atrust ready=$tunnelReady")
        if (tunnelReady && !tunnelDirectFailed) return direct
        val reachable = reachability.isReachable("${direct.origin}/home")
        trace("probe direct reachable=$reachable")
        return if (reachable) direct else GraderSessionPolicy.Entry.GATEWAY
    }

    private fun openBrowser(entry: GraderSessionPolicy.Entry, expectedAccountId: String?) {
        val view = try {
            WebView(this)
        } catch (_: RuntimeException) {
            if (entry == GraderSessionPolicy.Entry.DIRECT) tunnelDirectFailed = true
            loading = false
            error = R.string.grader_login_error
            return
        } catch (_: LinkageError) {
            if (entry == GraderSessionPolicy.Entry.DIRECT) tunnelDirectFailed = true
            loading = false
            error = R.string.grader_login_error
            return
        }
        val current = try {
            val isolated = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
            // Set the profile before any operation that can initialize the browser context.
            val cookies = if (isolated) {
                WebViewCompat.setProfile(view, GRADER_PROFILE)
                WebViewCompat.getProfile(view).cookieManager
            } else CookieManager.getInstance()
            val proofToken = if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                UUID.randomUUID().toString()
            } else null
            BrowserAttempt(view, cookies, isolated, entry, expectedAccountId, proofToken).also {
                configureBrowser(it)
            }
        } catch (_: RuntimeException) {
            view.destroy()
            loading = false
            error = R.string.grader_login_error
            return
        }
        attempt = current
        waitForNavigation(current)
        try {
            if (expectedAccountId != null) {
                startNavigation(current)
            } else if (current.isolated) {
                // Fresh manual credentials must not silently pick up an old Grader-profile CAS login.
                // This profile belongs only to Grader; do not clear the app's normal WebView profile.
                current.cookies.removeAllCookies { startNavigation(current) }
            } else {
                current.cookies.setCookie(
                    entry.origin, "sessionid=; Path=/; Max-Age=0; Secure; HttpOnly",
                ) { startNavigation(current) }
            }
        } catch (_: RuntimeException) {
            failBrowser(current)
        }
    }

    private fun startNavigation(current: BrowserAttempt) {
        if (!isCurrent(current)) return
        try {
            current.view.loadUrl(current.entry.startUrl)
        } catch (_: RuntimeException) {
            failBrowser(current)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureBrowser(current: BrowserAttempt) = with(current.view) {
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        // aTrust 门户页面会内嵌 http 子资源，校外入口必须放宽；直连保持最严格。
        settings.mixedContentMode = if (current.entry == GraderSessionPolicy.Entry.GATEWAY) {
            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        } else {
            WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        @Suppress("DEPRECATION")
        settings.saveFormData = false
        current.cookies.setAcceptCookie(true)
        current.cookies.setAcceptThirdPartyCookies(this, false)
        if (current.proofToken != null) {
            val casOrigins = GraderCasLoginPolicy.casOrigins(current.entry)
            WebViewCompat.addWebMessageListener(
                this, GraderCasLoginPolicy.BRIDGE_NAME, casOrigins,
            ) { _, message, origin, mainFrame, _ ->
                if (isCurrent(current) && mainFrame && origin.toString() in casOrigins) {
                    val formUrl = current.formUrl ?: return@addWebMessageListener
                    val proof = message.data ?: return@addWebMessageListener
                    val prefix = "${current.proofToken}:matched:"
                    when {
                        proof == "${current.proofToken}:changed" -> current.exactSubmission = false
                        proof.startsWith(prefix) -> current.exactSubmission = GraderCasLoginPolicy.matchesFormAction(
                            formUrl, proof.substring(prefix.length), current.entry,
                        )
                    }
                }
            }
        }
        webViewClient = GraderBrowserClient(current)
    }

    private inner class GraderBrowserClient(private val current: BrowserAttempt) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return request.url.scheme != "https"
            return rejectNavigation(current, request.url.toString())
        }

        @Suppress("DEPRECATION")
        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
            rejectNavigation(current, url)

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (!isCurrent(current)) return
            if (rejectNavigation(current, url)) return
            // Report only which endpoint was reached; parameters may contain authentication data.
            trace("nav[${current.navigation}] host=${Uri.parse(url).host}")
            current.navigation += 1
            if (formReady) showOfficial()
            error = null
            waitForNavigation(current)
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (!isCurrent(current) || view.url != url || current.failedNavigation == current.navigation) {
                return
            }
            if (!GraderCasLoginPolicy.mayNavigate(url, current.entry)) {
                return
            }
            trace("finish host=${Uri.parse(url).host}")
            if (GraderSessionPolicy.isCandidatePage(url, current.entry)) {
                verifyCandidate(current)
            } else {
                inspectOfficialPage(current, url)
            }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) failBrowser(current)
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
            if (!isCurrent(current) || !request.isForMainFrame) return
            trace("http ${errorResponse.statusCode} host=${request.url.host}")
            current.failedNavigation = current.navigation
            current.exactSubmission = false
            showOfficial(R.string.grader_login_error)
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            failBrowser(current)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            failBrowser(current)
            return true
        }
    }

    private fun rejectNavigation(current: BrowserAttempt, url: String): Boolean {
        if (!isCurrent(current)) return true
        if (GraderCasLoginPolicy.mayNavigate(url, current.entry)) return false
        // Defer destruction when the navigation callback is still on the stack.
        trace("blocked navigation")
        current.view.post { failBrowser(current) }
        return true
    }

    private fun inspectOfficialPage(current: BrowserAttempt, url: String) {
        // 网关先把请求送到 aTrust 的客户端探测页：不置 forceWeb 它不会前进。
        if (applyTrustForceWebMode(current, url)) return
        // 校外先过 aTrust 门户：门户登录页要勾协议再点「登录」才会跳统一认证。
        if (current.entry == GraderSessionPolicy.Entry.GATEWAY && ShenzhenTrustPortalAutoLogin.shouldAutoLogin(url)) {
            advanceTrustPortal(current)
            return
        }
        // Once the official page has been handed to the user, never interrupt MFA or a manual
        // portal login with a second native form on a later redirect.
        if (officialPage || current.formNavigation != null) {
            if (current.formNavigation != current.navigation) {
                if (GraderCasLoginPolicy.isLoginEndpoint(url, current.entry)) {
                    current.exactSubmission = false
                    current.pendingSave = null
                    current.formUrl = null
                }
                showOfficial()
            }
            return
        }
        val service = GraderCasLoginPolicy.loginService(url, current.entry)
        if (service == null) {
            if (current.entry == GraderSessionPolicy.Entry.GATEWAY && url.contains("/authserver/")) {
                trace("CAS did not match the expected Grader form")
            }
            showOfficial()
            return
        }
        val navigation = current.navigation
        current.formNavigation = navigation // Probe this document only once.
        current.formUrl = url
        current.view.evaluateJavascript(
            GraderCasLoginPolicy.probeScript(service, current.entry),
        ) { result ->
            if (!isCurrent(current) || current.navigation != navigation || current.view.url != url ||
                officialPage || current.failedNavigation == navigation
            ) return@evaluateJavascript
            if (result == "\"ready\"") {
                stopNavigationTimeout()
                loading = false
                prepareForm()
                return@evaluateJavascript
            }
            val accountTab = if (result == "\"accountTab\"" && !current.accountTabOpened) {
                GraderCasLoginPolicy.accountTabUrl(url, current.entry)
            } else null
            if (accountTab != null) {
                current.accountTabOpened = true
                // The probe found no form and did not fill or submit anything.
                current.formNavigation = null
                current.formUrl = null
                current.view.loadUrl(accountTab)
            } else {
                showOfficial()
            }
        }
    }

    private fun fillPreparedForm(username: String, password: String, remember: Boolean, expectedId: String?) {
        val current = attempt ?: return
        val url = current.formUrl
        val navigation = current.navigation
        val service = url?.let { GraderCasLoginPolicy.loginService(it, current.entry) }
        if (service == null || current.view.url != url || current.formNavigation != navigation ||
            current.failedNavigation == navigation || officialPage
        ) {
            showOfficial(R.string.grader_form_changed)
            return
        }
        current.expectedAccountId = expectedId
        current.pendingSave = if (remember && current.proofToken != null) username to password else null
        val proof = current.proofToken.takeIf { remember }
        // Keep the probed document alive. The script checks the URL and DOM again before writing.
        loginForm = null
        waitForNavigation(current)
        current.view.evaluateJavascript(
            GraderCasLoginPolicy.fillScript(service, username, password, proof, current.entry),
        ) { result ->
            if (!isCurrent(current) || current.navigation != navigation || current.view.url != url) return@evaluateJavascript
            if (result == "\"filled\"") showOfficial()
            else {
                current.pendingSave = null
                current.expectedAccountId = null
                showOfficial(R.string.grader_form_changed)
            }
        }
    }

    /**
     * aTrust 的 shortcut 页默认探测本机客户端；WebView 里没有客户端，只能置 forceWeb
     * 让它改走网页认证。只注入一次，并重载同一个签名 URL（令牌与回跳地址都在 query 里）。
     */
    private fun applyTrustForceWebMode(current: BrowserAttempt, url: String): Boolean {
        if (current.entry != GraderSessionPolicy.Entry.GATEWAY || current.forceWebModeApplied) return false
        if (!ShenzhenTrustPortalAutoLogin.shouldForceWebMode(url)) return false
        current.forceWebModeApplied = true
        trace("forceWeb applied")
        val navigation = current.navigation
        current.view.evaluateJavascript(ShenzhenTrustPortalAutoLogin.buildForceWebScript()) {
            if (isCurrent(current) && current.navigation == navigation && current.view.url == url) {
                current.view.loadUrl(url)
            }
        }
        return true
    }

    /**
     * aTrust 门户登录页是 SPA，脚本自带可见性判断，这里只做有界重试：
     * 页面渲染慢时再试几次，始终只操作当前这张官方页；重试用尽就交还用户手动操作。
     */
    private fun advanceTrustPortal(current: BrowserAttempt) {
        if (!isCurrent(current)) return
        if (current.trustPortalNavigation != current.navigation) {
            current.trustPortalNavigation = current.navigation
            current.trustPortalAttempts = 0
        }
        if (current.trustPortalAttempts >= TRUST_PORTAL_AUTO_LOGIN_ATTEMPTS) {
            showOfficial()
            return
        }
        val navigation = current.navigation
        current.trustPortalAttempts += 1
        trace("portal attempt ${current.trustPortalAttempts}")
        current.view.postDelayed({
            if (!isCurrent(current) || current.navigation != navigation) return@postDelayed
            current.view.evaluateJavascript(ShenzhenTrustPortalAutoLogin.buildLoginScript()) { }
            if (current.trustPortalAttempts < TRUST_PORTAL_AUTO_LOGIN_ATTEMPTS) {
                current.view.postDelayed({
                    if (isCurrent(current) && current.navigation == navigation) advanceTrustPortal(current)
                }, TRUST_PORTAL_AUTO_LOGIN_RETRY_DELAY_MS)
            } else {
                showOfficial()
            }
        }, TRUST_PORTAL_AUTO_LOGIN_DELAY_MS)
    }

    /**
     * 浏览器已经回到 Grader 的页面上，但 Grader 自己还没有会话：走一次它的 SSO 入口。
     *
     * 校外 aTrust 只解决网络可达性，Grader 的业务会话仍要靠它自己的 OAuth 回调建立。
     * aTrust 刚用统一认证登录过，CAS 会话还在，这一跳通常无感通过。只走一次，
     * 避免登录真的失败时在门户与 SSO 之间来回重定向。
     */
    private fun startSsoNavigation(current: BrowserAttempt): Boolean {
        if (current.ssoNavigationStarted) return false
        current.ssoNavigationStarted = true
        trace("sso navigation")
        current.view.loadUrl("${current.entry.origin}/api/login/sso")
        return true
    }

    /**
     * 诊断轨迹。
     *
     * vivo 设备默认关闭应用日志（`persist.sys.vivolog.state=off`，且改不了），Logcat 里
     * 收不到 `Log.d`，所以 debug 包额外写一份到应用私有目录：
     * `adb shell run-as cn.limpu.hita.diag cat files/grader-login-trace.log`
     */
    private fun trace(message: String) {
        if (!BuildConfig.DEBUG) return
        runCatching {
            val file = File(filesDir, TRACE_FILE)
            if (file.length() > TRACE_MAX_BYTES) file.delete()
            file.appendText("${TRACE_TIME_FORMAT.format(Date())} $message\n")
        }
    }

    private fun retryCookie(current: BrowserAttempt) {
        current.lastCookie = null
        verifyCandidate(current)
    }

    private fun verifyCandidate(current: BrowserAttempt) {
        val url = current.view.url ?: return
        if (!isCurrent(current) || verifying || !GraderSessionPolicy.isCandidatePage(url, current.entry)) return
        val rawCookie = current.cookies.getCookie(current.entry.origin).orEmpty()
        val cookie = GraderSessionPolicy.cookieHeader(current.entry, rawCookie)
        if (cookie == null) {
            trace("verify: no session cookie on ${current.entry.name}")
            if (startSsoNavigation(current)) return
            showOfficial(R.string.grader_login_error)
            return
        }
        if (cookie == current.lastCookie) {
            trace("verify: unchanged cookie")
            showOfficial(R.string.grader_login_error)
            return
        }
        current.lastCookie = cookie
        val submittedWithCurrentInput = current.exactSubmission
        stopNavigationTimeout()
        loading = true
        verifying = true
        error = null
        verification = lifecycleScope.launch {
            try {
                val connected = repository.connect(cookie, current.expectedAccountId, current.entry)
                val state = repository.state.value
                val accountId = state?.takeUnless { it.needsLogin }?.accountId
                trace("verify: connected=$connected")
                if (!isCurrent(current)) return@launch
                if (!connected || state == null || accountId.isNullOrBlank() ||
                    (current.expectedAccountId != null && current.expectedAccountId != accountId)
                ) {
                    // Retry a failed read with the same cookie. SSO is only for a rejected session.
                    if (state?.error == GraderError.AUTHENTICATION && startSsoNavigation(current)) return@launch
                    showOfficial(state?.error?.messageRes ?: R.string.grader_login_error)
                    return@launch
                }
                finishLogin(accountId, state.tasks, current.pendingSave.takeIf { submittedWithCurrentInput })
            } finally {
                if (isCurrent(current)) {
                    verifying = false
                    loading = false
                }
            }
        }
    }

    private fun waitForNavigation(current: BrowserAttempt) {
        if (verifying) return
        loading = true
        if (navigationTimeout?.isActive == true) return
        navigationTimeout = lifecycleScope.launch {
            delay(NAVIGATION_TIMEOUT_MS)
            failBrowser(current)
        }
    }

    private fun stopNavigationTimeout() {
        navigationTimeout?.cancel()
        navigationTimeout = null
    }

    private fun showOfficial(message: Int? = null) {
        stopNavigationTimeout()
        loginForm = null
        officialPage = true
        if (!verifying) loading = false
        error = message
    }

    private fun failBrowser(current: BrowserAttempt) {
        if (isCurrent(current)) {
            if (current.entry == GraderSessionPolicy.Entry.DIRECT) tunnelDirectFailed = true
            resetBrowser(R.string.grader_login_error)
        }
    }

    private fun isCurrent(current: BrowserAttempt): Boolean = !isFinishing && attempt === current

    private fun resetBrowser(message: Int? = null) {
        stopNavigationTimeout()
        loginGeneration++
        verification?.cancel()
        verification = null
        val current = attempt
        attempt = null
        officialPage = false
        loginForm = null
        loading = false
        verifying = false
        error = message
        current?.view?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            view.stopLoading()
            view.destroy()
        }
    }

    override fun onDestroy() {
        resetBrowser()
        saved = null
        super.onDestroy()
    }

    internal companion object {
        private const val EXTRA_PROVIDER = "todo.login.provider"
        const val RESULT_MESSAGE = "todo.login.result"

        fun intent(context: Context, provider: TodoLoginProvider): Intent =
            Intent(context, TodoPlatformLoginActivity::class.java).putExtra(EXTRA_PROVIDER, provider.name)

        private const val GRADER_PROFILE = "hita_grader_login"
        private const val NAVIGATION_TIMEOUT_MS = 25_000L

        /** aTrust 门户登录页是 SPA，等它渲染出「登录」按钮再自动点击。 */
        private const val TRUST_PORTAL_AUTO_LOGIN_DELAY_MS = 900L

        /** 勾选协议后按钮解禁有一个 tick 的延迟，重试次数与 EAS 的 aTrust 流程一致。 */
        private const val TRUST_PORTAL_AUTO_LOGIN_ATTEMPTS = 4
        private const val TRUST_PORTAL_AUTO_LOGIN_RETRY_DELAY_MS = 700L

        /** 设备侧应用日志可能被关闭，debug 包的诊断轨迹落在应用私有目录。 */
        private const val TRACE_FILE = "grader-login-trace.log"
        private const val TRACE_MAX_BYTES = 256L * 1024
        private val TRACE_TIME_FORMAT = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }
}

@Composable
internal fun GraderLoginBrowser(browser: WebView, officialPage: Boolean) {
    key(browser) {
        AndroidView(
            factory = { context ->
                FrameLayout(context).apply {
                    // A new host may be composed while the old one still owns the live CAS page.
                    // Move the same view so the verified form and ongoing challenge survive.
                    (browser.parent as? ViewGroup)?.removeView(browser)
                    addView(browser, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                    ))
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = { container ->
                container.importantForAccessibility = if (officialPage) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                container.descendantFocusability = if (officialPage) ViewGroup.FOCUS_AFTER_DESCENDANTS
                else ViewGroup.FOCUS_BLOCK_DESCENDANTS
            },
        )
    }
}
