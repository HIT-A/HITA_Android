package cn.limpu.hita.ui.campus

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import cn.limpu.hita.R
import cn.limpu.hita.data.model.campus.BenbuCardBalanceResult
import cn.limpu.hita.data.model.campus.CampusPortalCardSnapshot
import cn.limpu.hita.data.model.campus.PortalCardSpending
import cn.limpu.hita.data.model.campus.WeihaiCardPollResult
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.source.preference.CampusPortalCardSnapshotStore
import cn.limpu.hita.data.source.web.campus.BenbuCampusCardProtocol
import cn.limpu.hita.data.source.web.campus.CampusPortalCardValueParser
import cn.limpu.hita.data.source.web.campus.WeihaiCampusCardProtocol
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaTheme
import cn.limpu.hita.ui.design.hitaGlassCardBorder
import cn.limpu.hita.ui.design.hitaGlassCardColors
import cn.limpu.hita.ui.design.hitaGlassCardModifier
import dagger.hilt.android.AndroidEntryPoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * 本部/威海校园卡页面：WebView 内完成站点登录与页面脚本读取，原生卡片展示非敏感余额与消费数据。
 * 严格校验学号一致后才展示与缓存；Cookie 不写入教务偏好，不做跨校区拼接。
 */
@AndroidEntryPoint
class CampusPortalCardActivity : AppCompatActivity() {

    @Inject lateinit var easRepository: EASRepository

    private var webView: WebView? = null
    private var runtime: PortalCardRuntime? = null
    private var cardCampus: EASToken.Campus = EASToken.Campus.BENBU

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cardCampus = resolveRequestedCampus()
        val token = easRepository.getEasToken()
        if (!canDisplay(cardCampus, token.campus, token.isLogin())) {
            Toast.makeText(this, R.string.campus_extension_wrong_campus, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val expectedStudentId = token.stuId?.trim()?.takeIf { it.isNotEmpty() } ?: token.username?.trim().orEmpty()
        val ownerKey = "${cardCampus.name}:$expectedStudentId"
        val snapshotStore = CampusPortalCardSnapshotStore(applicationContext)
        val rt = PortalCardRuntime(lifecycleScope, snapshotStore, cardCampus, expectedStudentId, ownerKey)
        runtime = rt

        val wv = createConfiguredWebView()
        webView = wv

        easRepository.observeEasToken().observe(this) { current ->
            if (isFinishing || current == null) return@observe
            if (!canDisplay(cardCampus, current.campus, current.isLogin())) {
                Toast.makeText(this, R.string.campus_extension_wrong_campus, Toast.LENGTH_SHORT).show()
                finish()
            }
        }

        setContent {
            HitaComposeTheme {
                val state = remember(rt) { MutablePortalCardState(rt.uiState()) }
                rt.onStateChanged = {
                    val next = rt.uiState()
                    state.applyFrom(next)
                }
                PortalCardScreen(
                    campus = cardCampus,
                    state = state,
                    webView = wv,
                    onBack = { finish() },
                    onRefresh = { rt.refresh() },
                    onOpenPortalPage = { rt.openManualPortalView() },
                    onCloseWebView = { rt.closeWebView() },
                    onRelogin = { rt.relogin() },
                    onRetrySpending = { rt.retryBenbuSpending() },
                )
            }
        }
        rt.start(wv)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(): WebView {
        val wv = WebView(this)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            @Suppress("DEPRECATION")
            saveFormData = false
            loadWithOverviewMode = true
            useWideViewPort = true
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(wv, false)
        }
        wv.webChromeClient = WebChromeClient()
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                handleUrlOverride(request.url?.toString())

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String?): Boolean =
                handleUrlOverride(url)

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                runtime?.onPageStarted(url)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (url != null) runtime?.onPageFinished(view, url)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) runtime?.onMainFrameError()
            }

            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                handler?.cancel()
                runtime?.onMainFrameError()
            }
        }
        return wv
    }

    private fun handleUrlOverride(url: String?): Boolean {
        if (url == null) return true
        val allowed = when (cardCampus) {
            EASToken.Campus.BENBU -> BenbuCampusCardProtocol.isAllowedWebNavigation(url)
            else -> WeihaiCampusCardProtocol.isAllowedWebNavigation(url)
        }
        if (allowed) return false
        val scheme = runCatching { Uri.parse(url).scheme?.lowercase(Locale.ROOT) }.getOrNull()
        if (scheme == "http" || scheme == "https") {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }
        return true
    }

    override fun onDestroy() {
        runtime?.stop()
        runtime = null
        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.webChromeClient = null
            wv.webViewClient = WebViewClient()
            wv.destroy()
        }
        webView = null
        super.onDestroy()
    }

    private fun resolveRequestedCampus(): EASToken.Campus {
        val raw = intent.getStringExtra(EXTRA_CAMPUS)
        return runCatching { EASToken.Campus.valueOf(raw.orEmpty()) }.getOrDefault(easRepository.getEasToken().campus)
    }

    companion object {
        const val EXTRA_CAMPUS = "campus"

        fun canDisplay(requested: EASToken.Campus, current: EASToken.Campus, loggedIn: Boolean): Boolean =
            loggedIn && requested == current &&
                (requested == EASToken.Campus.BENBU || requested == EASToken.Campus.WEIHAI)
    }
}

private data class PortalCardUiState(
    val snapshot: CampusPortalCardSnapshot? = null,
    val isSyncingBalance: Boolean = true,
    val isSyncingSpending: Boolean = false,
    val balanceError: String? = null,
    val spendingError: String? = null,
    val webHint: String? = null,
    val showWebView: Boolean = false,
)

private class MutablePortalCardState(initial: PortalCardUiState) {
    var snapshot by mutableStateOf(initial.snapshot)
    var isSyncingBalance by mutableStateOf(initial.isSyncingBalance)
    var isSyncingSpending by mutableStateOf(initial.isSyncingSpending)
    var balanceError by mutableStateOf(initial.balanceError)
    var spendingError by mutableStateOf(initial.spendingError)
    var webHint by mutableStateOf(initial.webHint)
    var showWebView by mutableStateOf(initial.showWebView)

    fun applyFrom(next: PortalCardUiState) {
        snapshot = next.snapshot
        isSyncingBalance = next.isSyncingBalance
        isSyncingSpending = next.isSyncingSpending
        balanceError = next.balanceError
        spendingError = next.spendingError
        webHint = next.webHint
        showWebView = next.showWebView
    }
}

private class PortalCardRuntime(
    private val scope: CoroutineScope,
    private val store: CampusPortalCardSnapshotStore,
    private val campus: EASToken.Campus,
    private val expectedStudentId: String,
    private val ownerKey: String,
) {
    private var snapshot: CampusPortalCardSnapshot? =
        if (expectedStudentId.isNotBlank()) store.load(campus, ownerKey) else null
    private var isSyncingBalance = true
    private var isSyncingSpending = false
    private var balanceError: String? = null
    private var spendingError: String? = null
    private var webHint: String? = null
    private var showWebView = false
    private var manualMode = false
    private var manualBalanceRead = false
    private var openedBenbuDetail = false
    private var balancePollJob: Job? = null
    private var spendingPollJob: Job? = null
    private var balanceRevision = 0
    private var spendingRevision = 0
    private var started = false
    private var stopped = false
    private var currentWebView: WebView? = null

    var onStateChanged: (() -> Unit)? = null

    fun uiState(): PortalCardUiState = PortalCardUiState(
        snapshot = snapshot,
        isSyncingBalance = isSyncingBalance,
        isSyncingSpending = isSyncingSpending,
        balanceError = balanceError,
        spendingError = spendingError,
        webHint = webHint,
        showWebView = showWebView,
    )

    private fun publish() {
        onStateChanged?.invoke()
    }

    private val initialUrl: String
        get() = if (campus == EASToken.Campus.BENBU) BenbuCampusCardProtocol.PORTAL_HOME_URL else WeihaiCampusCardProtocol.LOGIN_URL

    fun start(webView: WebView) {
        if (started || stopped) return
        started = true
        currentWebView = webView
        webView.loadUrl(initialUrl)
        publish()
    }

    fun stop() {
        stopped = true
        cancelBalanceTasks()
        cancelSpendingTasks()
        onStateChanged = null
        currentWebView = null
    }

    private fun cancelBalanceTasks() {
        balancePollJob?.cancel()
        balancePollJob = null
    }

    private fun cancelSpendingTasks() {
        spendingPollJob?.cancel()
        spendingPollJob = null
    }

    fun refresh() {
        val wv = currentWebView ?: return
        balanceError = null
        spendingError = null
        webHint = null
        if (campus == EASToken.Campus.WEIHAI &&
            WeihaiCampusCardProtocol.isCardPageUrl(wv.url) && !isSyncingBalance
        ) {
            startWeihaiBalancePoll(wv)
            return
        }
        manualMode = false
        showWebView = false
        isSyncingBalance = true
        openedBenbuDetail = false
        wv.loadUrl(initialUrl)
        publish()
    }

    fun openManualPortalView() {
        manualMode = true
        showWebView = true
        webHint = null
        val wv = currentWebView
        if (campus == EASToken.Campus.BENBU && wv != null && BenbuCampusCardProtocol.isPortalHomeUrl(wv.url)) {
            openBenbuDetailPage(wv)
        }
        publish()
    }

    fun closeWebView() {
        manualMode = false
        if (snapshot != null) showWebView = false
        publish()
    }

    fun relogin() {
        val wv = currentWebView ?: return
        cancelBalanceTasks()
        cancelSpendingTasks()
        manualMode = false
        balanceError = null
        spendingError = null
        showWebView = true
        webHint = null
        isSyncingBalance = true
        openedBenbuDetail = false
        if (campus == EASToken.Campus.BENBU) {
            wv.loadUrl("https://ids.hit.edu.cn/authserver/logout?service=${Uri.encode(BenbuCampusCardProtocol.PORTAL_HOME_URL)}")
        } else {
            wv.loadUrl(initialUrl)
        }
        publish()
    }

    private fun openBenbuDetailPage(webView: WebView) {
        cancelBalanceTasks()
        openedBenbuDetail = true
        webHint = null
        webView.loadUrl(BenbuCampusCardProtocol.CARD_DETAIL_URL)
    }

    fun retryBenbuSpending() {
        val wv = currentWebView ?: return
        if (campus != EASToken.Campus.BENBU) return
        if (BenbuCampusCardProtocol.isCardDetailUrl(wv.url)) {
            startBenbuSpendingPoll(wv)
        } else {
            wv.loadUrl(BenbuCampusCardProtocol.CARD_DETAIL_URL)
        }
    }

    fun onPageStarted(url: String?) {
        cancelBalanceTasks()
        if (campus == EASToken.Campus.BENBU) {
            if (url != null && BenbuCampusCardProtocol.isCasAuthUrl(url)) {
                openedBenbuDetail = false
                if (!manualMode) showWebView = true
            }
        } else {
            if (url != null && !WeihaiCampusCardProtocol.isCardPageUrl(url)) {
                isSyncingBalance = false
                showWebView = true
            }
        }
        publish()
    }

    fun onMainFrameError() {
        if (stopped) return
        cancelBalanceTasks()
        isSyncingBalance = false
        showWebView = true
        balanceError = if (campus == EASToken.Campus.WEIHAI) "威海缴费平台加载失败，请检查网络后重试" else "门户页面加载失败，请检查网络后重试"
        publish()
    }

    fun onPageFinished(webView: WebView, url: String) {
        currentWebView = webView
        if (stopped) return
        if (campus == EASToken.Campus.BENBU) {
            if (BenbuCampusCardProtocol.isCasAuthUrl(url)) {
                openedBenbuDetail = false
                isSyncingBalance = false
                showWebView = true
                publish()
                return
            }
            val isHome = BenbuCampusCardProtocol.isPortalHomeUrl(url)
            val isDetail = BenbuCampusCardProtocol.isCardDetailUrl(url)
            if (isHome || isDetail) {
                if (!manualMode) showWebView = false
                isSyncingBalance = true
                startBenbuBalancePoll(webView, initialDelayMs = if (isHome) 1200L else 300L)
                publish()
                return
            }
            if (!BenbuCampusCardProtocol.isBenbuPortalOrigin(url)) {
                isSyncingBalance = false
                showWebView = true
                publish()
            }
        } else {
            if (WeihaiCampusCardProtocol.isCardPageUrl(url)) {
                startWeihaiBalancePoll(webView)
            } else {
                cancelBalanceTasks()
                isSyncingBalance = false
                showWebView = true
                publish()
            }
        }
    }

    private fun startBenbuBalancePoll(webView: WebView, initialDelayMs: Long) {
        cancelBalanceTasks()
        isSyncingBalance = true
        val revision = ++balanceRevision
        balancePollJob = scope.launch {
            if (initialDelayMs > 0) delay(initialDelayMs)
            val deadline = SystemClock.elapsedRealtime() + 15_000L
            while (isActive && !stopped && revision == balanceRevision) {
                val currentUrl = webView.url
                if (BenbuCampusCardProtocol.isPortalHomeUrl(currentUrl)) {
                    openBenbuDetailPage(webView)
                    return@launch
                }
                if (BenbuCampusCardProtocol.isCardDetailUrl(currentUrl)) {
                    val raw = evaluateJs(webView, BenbuCampusCardProtocol.BALANCE_SCRIPT)
                    if (!isActive || stopped || revision != balanceRevision) return@launch
                    val verifiedUrl = webView.url
                    if (!BenbuCampusCardProtocol.isCardDetailUrl(verifiedUrl)) {
                        delay(300)
                        continue
                    }
                    when (val parsed = BenbuCampusCardProtocol.parseBalance(raw, expectedStudentId)) {
                        is BenbuCardBalanceResult.Ready -> {
                            cancelBalanceTasks()
                            isSyncingBalance = false
                            if (!manualMode) showWebView = false
                            balanceError = null
                            webHint = null
                            val now = System.currentTimeMillis()
                            val updated = CampusPortalCardSnapshot(
                                campus = EASToken.Campus.BENBU,
                                ownerKey = ownerKey,
                                balanceCents = parsed.cents,
                                statusText = parsed.statusText,
                                spending = snapshot?.spending,
                                fetchedAtMillis = now,
                            )
                            snapshot = updated
                            if (expectedStudentId.isNotBlank()) store.save(updated)
                            publish()
                            startBenbuSpendingPoll(webView)
                            return@launch
                        }
                        BenbuCardBalanceResult.AccountMismatch -> {
                            cancelBalanceTasks()
                            isSyncingBalance = false
                            showWebView = true
                            balanceError = "门户账号与当前教务账号不一致，请切换账号"
                            webHint = "当前门户登录账号与教务学号不一致，请在下方退出后重新登录"
                            publish()
                            return@launch
                        }
                        BenbuCardBalanceResult.NotReady -> Unit
                    }
                } else if (currentUrl != null && !BenbuCampusCardProtocol.isBenbuPortalOrigin(currentUrl)) {
                    isSyncingBalance = false
                    showWebView = true
                    publish()
                    return@launch
                }
                if (SystemClock.elapsedRealtime() >= deadline) {
                    finishBenbuWithHint("余额查询超时，请重试或打开门户页面确认")
                    return@launch
                }
                delay(300)
            }
        }
        publish()
    }

    private fun finishBenbuWithHint(message: String) {
        cancelBalanceTasks()
        isSyncingBalance = false
        balanceError = message
        if (manualMode || showWebView) webHint = message else webHint = null
        publish()
    }

    private fun startBenbuSpendingPoll(webView: WebView) {
        cancelSpendingTasks()
        spendingError = null
        isSyncingSpending = true
        val revision = ++spendingRevision
        spendingPollJob = scope.launch {
            val deadline = SystemClock.elapsedRealtime() + 32_000L
            while (isActive && !stopped && revision == spendingRevision) {
                val raw = evaluateJs(webView, BenbuCampusCardProtocol.spendingScript(revision, true))
                if (!isActive || stopped || revision != spendingRevision) return@launch
                val normalized = CampusPortalCardValueParser.decodeJsBridgeValue(raw)
                if (normalized.isEmpty()) {
                    if (SystemClock.elapsedRealtime() >= deadline) {
                        spendingError = "等待门户返回消费统计超时"
                        isSyncingSpending = false
                        publish()
                        return@launch
                    }
                    delay(350)
                    continue
                }
                isSyncingSpending = false
                val parsed = BenbuCampusCardProtocol.parseSpending(normalized)
                if (parsed != null) {
                    spendingError = null
                    val current = snapshot
                    val merged = parsed.mergeTransactions(current?.spending?.transactions.orEmpty())
                    val now = System.currentTimeMillis()
                    if (current != null) {
                        val updated = current.copy(spending = merged, fetchedAtMillis = now)
                        snapshot = updated
                        if (expectedStudentId.isNotBlank()) store.save(updated)
                    }
                } else {
                    spendingError = BenbuCampusCardProtocol.spendingErrorMessage(normalized)
                }
                publish()
                return@launch
            }
        }
        publish()
    }

    private fun startWeihaiBalancePoll(webView: WebView) {
        cancelBalanceTasks()
        balanceError = null
        isSyncingBalance = true
        val revision = ++balanceRevision
        balancePollJob = scope.launch {
            var deadline = SystemClock.elapsedRealtime() + 20_000L
            while (isActive && !stopped && revision == balanceRevision) {
                val raw = evaluateJs(webView, WeihaiCampusCardProtocol.balanceScript(revision, expectedStudentId))
                if (!isActive || stopped || revision != balanceRevision) return@launch
                when (val result = WeihaiCampusCardProtocol.parseBalanceResult(raw)) {
                    WeihaiCardPollResult.Guest -> {
                        isSyncingBalance = false
                        showWebView = true
                        deadline = Long.MAX_VALUE
                        publish()
                        delay(1200)
                    }
                    WeihaiCardPollResult.Pending -> {
                        delay(500)
                        if (SystemClock.elapsedRealtime() >= deadline) {
                            cancelBalanceTasks()
                            isSyncingBalance = false
                            showWebView = true
                            balanceError = "威海缴费平台响应超时，请重试"
                            publish()
                            return@launch
                        }
                    }
                    WeihaiCardPollResult.AccountMismatch -> {
                        cancelBalanceTasks()
                        isSyncingBalance = false
                        showWebView = true
                        balanceError = "缴费平台账号与威海教务学号不一致，请重新登录"
                        webHint = "请在下方退出当前缴费平台账号后重新登录"
                        publish()
                        return@launch
                    }
                    WeihaiCardPollResult.AuthExpired -> {
                        cancelBalanceTasks()
                        isSyncingBalance = false
                        balanceError = "威海缴费平台登录已失效，请重新登录"
                        publish()
                        return@launch
                    }
                    WeihaiCardPollResult.Failed -> {
                        cancelBalanceTasks()
                        isSyncingBalance = false
                        balanceError = "未获取到有效余额，请重试"
                        publish()
                        return@launch
                    }
                    is WeihaiCardPollResult.Balance -> {
                        cancelBalanceTasks()
                        isSyncingBalance = false
                        if (!manualMode) showWebView = false
                        balanceError = null
                        webHint = null
                        val updated = CampusPortalCardSnapshot(
                            campus = EASToken.Campus.WEIHAI,
                            ownerKey = ownerKey,
                            balanceCents = result.cents,
                            statusText = "威海校区",
                            spending = snapshot?.spending,
                            fetchedAtMillis = System.currentTimeMillis(),
                        )
                        snapshot = updated
                        if (expectedStudentId.isNotBlank()) store.save(updated)
                        publish()
                        return@launch
                    }
                }
            }
        }
        publish()
    }

    private suspend fun evaluateJs(webView: WebView, script: String): String? =
        suspendCancellableCoroutine { cont ->
            try {
                webView.evaluateJavascript(script) { value ->
                    if (cont.isActive) cont.resume(value)
                }
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(null)
            }
        }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PortalCardScreen(
    campus: EASToken.Campus,
    state: MutablePortalCardState,
    webView: WebView,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenPortalPage: () -> Unit,
    onCloseWebView: () -> Unit,
    onRelogin: () -> Unit,
    onRetrySpending: () -> Unit,
) {
    val tokens = HitaTheme.tokens
    val snapshot = state.snapshot
    val balanceError = state.balanceError
    val spendingError = state.spendingError
    val isSyncingBalance = state.isSyncingBalance
    val isSyncingSpending = state.isSyncingSpending
    val title = stringResource(
        if (campus == EASToken.Campus.BENBU) R.string.portal_card_title_benbu else R.string.portal_card_title_weihai,
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                            contentDescription = stringResource(R.string.today_back),
                            modifier = Modifier.rotate(180f),
                        )
                    }
                },
                actions = {
                    if (state.showWebView && state.snapshot != null) {
                        TextButton(onClick = onCloseWebView) { Text(stringResource(R.string.portal_card_done)) }
                    }
                    IconButton(onClick = onOpenPortalPage) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_link_24),
                            contentDescription = stringResource(R.string.portal_card_open_portal),
                        )
                    }
                    IconButton(onClick = onRefresh, enabled = !state.isSyncingBalance) {
                        if (state.isSyncingBalance) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                painter = painterResource(R.drawable.ic_baseline_settings_backup_restore_24),
                                contentDescription = stringResource(R.string.portal_card_refresh),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (state.isSyncingBalance) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
            }

            // WebView 固定在组合索引 0 处，仅切换外层尺寸与约束，不销毁重建，保证登录态与页面脚本连续。
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (state.showWebView) Modifier.weight(1f)
                        else Modifier.size(0.dp).clipToBounds(),
                    ),
            ) {
                AndroidView(
                    factory = { ctx ->
                        (webView.parent as? ViewGroup)?.removeView(webView)
                        FrameLayout(ctx).apply {
                            addView(webView, ViewGroup.LayoutParams(-1, -1))
                        }
                    },
                    modifier = if (state.showWebView) {
                        Modifier.fillMaxSize().testTag("campus_portal_webview")
                    } else {
                        Modifier.requiredSize(360.dp, 640.dp)
                    },
                    update = { view ->
                        view.requestLayout()
                    },
                )
            }

            if (state.showWebView) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = tokens.spacing.lg, vertical = tokens.spacing.sm),
                ) {
                    state.webHint?.let {
                        Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    }
                    Button(onClick = onRefresh, modifier = Modifier.padding(top = tokens.spacing.xs)) {
                        Text(stringResource(R.string.portal_card_refresh))
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().testTag("campus_portal_native_content"),
                    contentPadding = PaddingValues(tokens.spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(tokens.spacing.md),
                ) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth().testTag("campus_portal_balance_card"),
                            shape = RoundedCornerShape(tokens.radius.lg),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        ) {
                            Column(modifier = Modifier.padding(tokens.spacing.xl)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        stringResource(R.string.portal_card_balance_label),
                                        fontSize = 14.sp,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                    Spacer(modifier = Modifier.weight(1f))
                                    if (snapshot?.statusText?.isNotBlank() == true) {
                                        Text(
                                            snapshot.statusText,
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                    }
                                }
                                Text(
                                    text = snapshot?.let { "¥ ${CampusPortalCardSnapshot.formatCents(it.balanceCents)}" } ?: "¥ --",
                                    fontSize = 34.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(top = tokens.spacing.sm),
                                )
                                if (snapshot != null) {
                                    Text(
                                        stringResource(
                                            R.string.campus_library_updated_at,
                                            SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(snapshot.fetchedAtMillis)),
                                        ),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                                        modifier = Modifier.padding(top = tokens.spacing.xs),
                                    )
                                } else if (state.isSyncingBalance) {
                                    Text(
                                        stringResource(R.string.portal_card_syncing_balance),
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(top = tokens.spacing.xs),
                                    )
                                }
                            }
                        }
                    }

                    if (balanceError != null) {
                        item {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                            ) {
                                Column(modifier = Modifier.padding(tokens.spacing.lg)) {
                                    Text(balanceError, color = MaterialTheme.colorScheme.onErrorContainer, fontSize = 14.sp)
                                    Row(modifier = Modifier.padding(top = tokens.spacing.sm), horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm)) {
                                        Button(onClick = onRefresh) { Text(stringResource(R.string.portal_card_refresh)) }
                                        OutlinedButton(onClick = onRelogin) { Text(stringResource(R.string.portal_card_relogin)) }
                                    }
                                }
                            }
                        }
                    }

                    if (campus == EASToken.Campus.BENBU) {
                        val spending = snapshot?.spending
                        item {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(tokens.radius.lg),
                                colors = hitaGlassCardColors(),
                                border = hitaGlassCardBorder(),
                            ) {
                                Column(modifier = Modifier.padding(tokens.spacing.lg)) {
                                    Text(stringResource(R.string.portal_card_spending_summary), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                    if (spending != null) {
                                        Row(modifier = Modifier.fillMaxWidth().padding(top = tokens.spacing.md)) {
                                            MetricCell(stringResource(R.string.portal_card_yesterday_spent), spending.yesterdayCents, Modifier.weight(1f))
                                            MetricCell(stringResource(R.string.portal_card_week_spent), spending.weekCents, Modifier.weight(1f))
                                            MetricCell(stringResource(R.string.portal_card_month_spent), spending.monthCents, Modifier.weight(1f))
                                        }
                                        DailyBars(spending.dailyCents, snapshot.fetchedAtMillis)
                                    } else {
                                        Text(
                                            if (state.isSyncingSpending) stringResource(R.string.portal_card_syncing_spending) else stringResource(R.string.portal_card_no_spending),
                                            fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(top = tokens.spacing.sm),
                                        )
                                    }
                                    if (spendingError != null) {
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = tokens.spacing.sm)) {
                                            Text(spendingError, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                            TextButton(onClick = onRetrySpending) { Text(stringResource(R.string.portal_card_retry_spending)) }
                                        }
                                    }
                                }
                            }
                        }
                        item { SpendingTransactionsSection(spending) }
                    } else {
                        item {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(tokens.radius.lg),
                                colors = hitaGlassCardColors(),
                                border = hitaGlassCardBorder(),
                            ) {
                                Column(modifier = Modifier.padding(tokens.spacing.lg)) {
                                    Text(stringResource(R.string.portal_card_weihai_no_spending), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    OutlinedButton(onClick = onOpenPortalPage, modifier = Modifier.padding(top = tokens.spacing.sm)) {
                                        Text(stringResource(R.string.portal_card_open_portal))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricCell(label: String, cents: Int, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("¥ ${CampusPortalCardSnapshot.formatCents(cents)}", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun DailyBars(daily: List<Int>, referenceMillis: Long) {
    if (daily.size != 7) return
    val tokens = HitaTheme.tokens
    val maxVal = daily.maxOrNull()?.coerceAtLeast(1) ?: 1
    val cal = java.util.Calendar.getInstance().apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }
    val labels = daily.indices.map { index ->
        if (index == 6) stringResource(R.string.portal_card_today_short) else {
            cal.timeInMillis = referenceMillis
            cal.add(java.util.Calendar.DAY_OF_MONTH, index - 6)
            (cal.get(java.util.Calendar.DAY_OF_MONTH)).toString()
        }
    }
    Column(modifier = Modifier.padding(top = tokens.spacing.md)) {
        Text(stringResource(R.string.portal_card_daily_trend), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            modifier = Modifier.fillMaxWidth().height(96.dp).padding(top = tokens.spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
            verticalAlignment = Alignment.Bottom,
        ) {
            daily.forEachIndexed { index, cents ->
                Column(modifier = Modifier.weight(1f).height(88.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.7f)
                            .height((54 * (cents.toFloat() / maxVal)).coerceAtLeast(if (cents > 0) 3f else 1f).dp)
                            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)),
                    )
                    Text(labels[index], fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun SpendingTransactionsSection(spending: PortalCardSpending?) {
    val tokens = HitaTheme.tokens
    var rangeIndex by rememberSaveable { mutableIntStateOf(0) }
    val labels = listOf(
        stringResource(R.string.portal_card_range_recent10),
        stringResource(R.string.portal_card_range_week),
        stringResource(R.string.portal_card_range_month),
        stringResource(R.string.portal_card_range_all),
    )
    val shanghai = TimeZone.getTimeZone("Asia/Shanghai")
    val nowCal = java.util.Calendar.getInstance(shanghai)
    fun ymd(cal: java.util.Calendar): String =
        String.format(Locale.ROOT, "%04d%02d%02d", cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH))
    val mondayCal = java.util.Calendar.getInstance(shanghai).apply {
        timeInMillis = nowCal.timeInMillis
        val dow = get(java.util.Calendar.DAY_OF_WEEK)
        val offset = if (dow == java.util.Calendar.SUNDAY) 6 else dow - java.util.Calendar.MONDAY
        add(java.util.Calendar.DAY_OF_MONTH, -offset)
    }
    val mondayPrefix = ymd(mondayCal)
    val monthPrefix = ymd(nowCal).take(6)

    val filtered = spending?.transactions.orEmpty().filter { tx ->
        val digits = tx.occurredAtText.filter { it.isDigit() }.take(8)
        val day = digits.takeIf { it.length == 8 }
        when (rangeIndex) {
            0 -> true
            1 -> day != null && day >= mondayPrefix
            2 -> day != null && day.startsWith(monthPrefix)
            else -> true
        }
    }.let { list -> if (rangeIndex == 0) list.take(10) else list }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(tokens.radius.lg),
        colors = hitaGlassCardColors(),
        border = hitaGlassCardBorder(),
    ) {
        Column(modifier = Modifier.padding(tokens.spacing.lg)) {
            Text(stringResource(R.string.portal_card_transactions), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = tokens.spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(tokens.spacing.xs),
            ) {
                labels.forEachIndexed { index, label ->
                    FilterChip(
                        selected = rangeIndex == index,
                        onClick = { rangeIndex = index },
                        label = { Text(label, fontSize = 11.sp, maxLines = 1) },
                    )
                }
            }
            if (filtered.isEmpty()) {
                Text(
                    stringResource(R.string.portal_card_empty_transactions),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = tokens.spacing.md),
                )
            } else {
                filtered.forEach { tx ->
                    HorizontalDivider(modifier = Modifier.padding(vertical = tokens.spacing.xs), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(tx.merchant, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOf(tx.occurredAtText.take(16), tx.method).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text("¥ ${CampusPortalCardSnapshot.formatCents(tx.amountCents)}", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}
