package cn.limpu.hita.ui.eas.imp

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.OpenLabImportRepository.Platform
import cn.limpu.hita.data.source.web.eas.OpenLabCapture
import cn.limpu.hita.data.source.web.eas.OpenLabLesson
import java.net.URI
import java.net.URLEncoder
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal data class OpenLabSite(val origin: String, val cas: String) {
    val home = "$origin/"
    val login = "$cas?service=" + URLEncoder.encode("$origin/lmsAuthApi/auth/cas/loginSuccess", "UTF-8")
    val portalOrigins = if (origin == "http://openlab.hitwh.edu.cn") setOf(origin, "https://openlab.hitwh.edu.cn")
    else setOf(origin)

    fun isPortal(url: String) = portalOrigins.any { sameOrigin(url, it) }
    fun isCas(url: String) = sameOrigin(url, cas) && when (uri(url)?.path) {
        "/authserver/login", "/authserver/login/" -> true
        else -> uri(url)?.path.orEmpty().startsWith("/authserver/")
    }

    fun center(url: String): String? = if (!isPortal(url)) null else
        CENTER.matchEntire(uri(url)?.path.orEmpty())?.groupValues?.get(1)

    fun isDirectory(url: String) = isPortal(url) && uri(url)?.path in setOf("", "/", "/index", "/index/")
    fun isCallback(url: String) = isPortal(url) && uri(url)?.path in setOf("/lmsAuthApi/auth/cas/loginSuccess", "/dxwl", "/dxwl/")
    fun isLogin(url: String) = isPortal(url) && (uri(url)?.path.orEmpty().trimEnd('/').endsWith("/login") ||
        uri(url)?.fragment.orEmpty().startsWith("/login"))
    fun isSchedule(url: String) = center(url) != null && uri(url)?.fragment?.substringBefore('?') == "/lesson"

    private fun sameOrigin(url: String, base: String): Boolean {
        val actual = uri(url) ?: return false
        val expected = uri(base) ?: return false
        return actual.userInfo == null && !actual.host.isNullOrBlank() &&
            actual.scheme.equals(expected.scheme, ignoreCase = true) && actual.host.equals(expected.host, ignoreCase = true) &&
            port(actual) == port(expected)
    }

    private fun port(url: URI) = if (url.port >= 0) url.port else if (url.scheme.equals("https", true)) 443 else 80
    private fun uri(url: String) = try { URI(url) } catch (_: java.net.URISyntaxException) { null }

    companion object {
        private val CENTER = Regex("/([a-z][a-z0-9_]{1,19})/booking/?")
        val SCHOOL = OpenLabSite("http://openlab.hitwh.edu.cn", "https://ids.hit.edu.cn/authserver/login")
    }
}

/** A fresh, isolated browser never reuses another student's CAS session or reads login fields. */
internal class OpenLabPortal(
    context: Context,
    private val site: OpenLabSite,
    private val scope: CoroutineScope,
    private val onState: (State) -> Unit,
) : AutoCloseable {
    sealed interface State {
        data object Loading : State
        data object Login : State
        data class Centers(val names: List<String>) : State
        data class Read(val platform: Platform, val lessons: List<OpenLabLesson>) : State
        data class Failed(val message: Int) : State
    }

    val web = WebView(context)
    private val profile = "openlab-${UUID.randomUUID()}"
    private var profileCreated = false
    private var job: Job? = null
    private var closed = false
    private var loginAttempted = false
    private var selection: String? = null
    private var code: String? = null
    private var choices = emptyList<String>()
    private var browserState: State? = null

    @SuppressLint("SetJavaScriptEnabled")
    fun start() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            publish(State.Failed(R.string.weihai_lab_browser_update))
            return
        }
        WebViewCompat.setProfile(web, profile)
        profileCreated = true
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        val reader = web.context.assets.open("openlab-capture.js").bufferedReader().use { it.readText() }
        WebViewCompat.addDocumentStartJavaScript(web, reader, site.portalOrigins)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.isForMainFrame && reject(request.url.toString())

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (reject(url)) view.stopLoading()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && view.url == request.url.toString()) fail(R.string.weihai_lab_network)
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                if (!request.isForMainFrame || view.url != request.url.toString()) return
                if (site.isPortal(request.url.toString()) && error.statusCode in listOf(401, 403)) login()
                else fail(R.string.weihai_lab_network)
            }
        }
        web.loadUrl(site.home)
        poll()
    }

    fun choose(name: String) {
        if (closed || name !in choices) return
        choices = emptyList()
        selection = name
        poll()
    }

    private fun reject(url: String): Boolean {
        if (closed || site.isPortal(url) || site.isCas(url)) return closed
        fail(R.string.weihai_lab_read_error)
        return true
    }

    private fun login(): Boolean {
        if (closed) return false
        if (loginAttempted) {
            fail(R.string.weihai_lab_login_error)
            return false
        }
        loginAttempted = true
        web.loadUrl(site.login)
        return true
    }

    private fun poll() {
        job?.cancel()
        job = scope.launch {
            publish(State.Loading)
            var deadline = deadline()
            var previousPage: String? = null
            var clicked = false
            var wasCas = false
            var callbackAt: Long? = null
            while (!closed) {
                val url = web.url.orEmpty()
                val now = SystemClock.elapsedRealtime()
                if (url != previousPage) {
                    clicked = false
                    callbackAt = null
                    previousPage = url
                }
                if (site.isCas(url)) {
                    loginAttempted = true
                    wasCas = true
                    publish(State.Login)
                } else {
                    if (wasCas) {
                        deadline = deadline()
                        wasCas = false
                    }
                    publish(State.Loading)
                    val activeCenter = site.center(url)
                    val selected = selection
                    val finalRead = now >= deadline
                    when {
                        site.isLogin(url) -> {
                            if (!clicked) {
                                if (!login()) return@launch
                                clicked = true
                                deadline = deadline()
                            }
                        }
                        site.isCallback(url) -> {
                            if (callbackAt == null) callbackAt = now
                            else if (!clicked && web.progress == 100 && now - callbackAt >= 600) {
                                web.loadUrl(site.home)
                                clicked = true
                            }
                        }
                        site.isDirectory(url) -> if (selected == null) {
                            val raw = script(url, "list")
                            val names = decodeNames(raw)
                            if (names.isNotEmpty()) {
                                choices = names
                                publish(State.Centers(names))
                                return@launch
                            }
                        } else if (!clicked) clicked = script(url, "center", selected) == "true"
                        activeCenter != null -> {
                            val physics = selected?.removeSuffix("教学中心") == "大学物理实验"
                            if (selected == null || (code != null && code != activeCenter) || ((activeCenter == "dxwl") != physics)) {
                                fail(R.string.weihai_lab_read_error)
                                return@launch
                            }
                            code = activeCenter
                            if (site.isSchedule(url)) {
                                val raw = script(url, "read", finalRead = finalRead)
                                when (val capture = OpenLabCapture.parse(raw, physics)) {
                                    is OpenLabCapture.Schedule -> {
                                        publish(State.Read(Platform(activeCenter, if (physics) "大物实验" else selected), capture.lessons))
                                        return@launch
                                    }
                                    OpenLabCapture.Status.AUTH -> {
                                        if (!clicked) {
                                            if (!login()) return@launch
                                            clicked = true
                                            deadline = deadline()
                                        }
                                    }
                                    OpenLabCapture.Status.NETWORK -> { fail(R.string.weihai_lab_network); return@launch }
                                    OpenLabCapture.Status.SERVER -> { fail(R.string.weihai_lab_server); return@launch }
                                    OpenLabCapture.Status.INVALID, OpenLabCapture.Status.PENDING -> Unit
                                }
                            } else if (!clicked) clicked = script(url, "lessons") == "true"
                        }
                    }
                    if (SystemClock.elapsedRealtime() >= deadline) {
                        fail(if (site.isPortal(url)) R.string.weihai_lab_read_error else R.string.weihai_lab_network)
                        return@launch
                    }
                }
                delay(250)
            }
        }
    }

    private suspend fun script(url: String, action: String, label: String = "", finalRead: Boolean = false): String {
        if (!site.isPortal(url)) return "null"
        val raw = withTimeoutOrNull(1500) {
            suspendCancellableCoroutine { continuation ->
                web.evaluateJavascript("window.hitaOpenLab?.('$action', ${JSONObject.quote(label)}, $finalRead)") {
                    if (continuation.isActive) continuation.resume(it.orEmpty())
                }
            }
        }
        return raw.orEmpty().takeIf { !closed && web.url == url } ?: "null"
    }

    private fun decodeNames(raw: String): List<String> {
        if (raw.length > 8192) return emptyList()
        return try {
            val values = JSONArray(raw)
            if (values.length() > 32) emptyList() else List(values.length()) { values.optString(it) }
                .filter { Regex("[\\p{IsHan}A-Za-z0-9（）()·-]{2,32}").matches(it) }.distinct()
        } catch (_: org.json.JSONException) { emptyList() }
    }

    private fun deadline() = SystemClock.elapsedRealtime() + 20_000L

    private fun fail(message: Int) {
        job?.cancel()
        publish(State.Failed(message))
    }

    private fun publish(state: State) {
        if (!closed && browserState != state) {
            browserState = state
            onState(state)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        job?.cancel()
        web.stopLoading()
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
        // Deleting a profile can fail while the WebView provider is releasing it. Names never repeat.
        if (profileCreated) runCatching { ProfileStore.getInstance().deleteProfile(profile) }
    }
}
