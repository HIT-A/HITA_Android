package cn.limpu.hita.data.source.web.notice

import cn.limpu.hita.BuildConfig
import java.io.IOException
import java.io.OutputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody

internal class CampusNoticeLoginRequired : IOException("Notice login required")

/** One transport for lists, articles and files. Each redirect needs a new, scoped request. */
internal class CampusNoticeTransport(
    client: OkHttpClient,
    private val portalCookies: (String) -> String,
) {
    private val loginField = Regex("""<input\b[^>]*\btype\s*=\s*["']?password\b""", RegexOption.IGNORE_CASE)
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    fun page(url: String, article: Boolean): Pair<String, String> =
        fetch(url, referer = null, article = article) { body, finalUrl ->
            if (body.source().request(2L * 1024 * 1024 + 1)) throw IOException("Notice page too large")
            val html = body.string()
            if (loginField.containsMatchIn(html)) {
                throw CampusNoticeLoginRequired()
            }
            html to finalUrl
        }

    suspend fun saveFile(pageUrl: String, url: String, create: () -> OutputStream) {
        if (!CampusNoticeArticleParser.isCampusArticle(pageUrl) ||
            !CampusNoticeArticleParser.isSchoolFileHost(url)) throw IOException("Invalid attachment")
        val job = coroutineContext
        fetch(url, referer = pageUrl, article = false) { body, finalUrl ->
            val source = body.source()
            if (source.exhausted()) throw IOException("Empty attachment")
            // Some expired portal sessions return HTTP 200 with a login form instead of a file.
            val type = body.contentType()?.subtype.orEmpty()
            source.request(512L)
            val prefix = source.peek().readUtf8(minOf(512L, source.buffer.size))
                .trimStart('\uFEFF', ' ', '\n', '\r', '\t')
            if (type.contains("html", true) || prefix.startsWith("<!doctype html", true) ||
                prefix.startsWith("<html", true) || prefix.startsWith("<form", true) ||
                prefix.startsWith("<head", true) || loginField.containsMatchIn(prefix)) {
                if (InfoPortalLoginPolicy.isPortalPage(finalUrl)) throw CampusNoticeLoginRequired()
                throw IOException("A page was returned instead of an attachment")
            }
            job.ensureActive()
            create().use { output ->
                val buffer = ByteArray(32 * 1024)
                val input = body.byteStream()
                while (true) {
                    job.ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    private inline fun <T> fetch(
        startUrl: String,
        referer: String?,
        article: Boolean,
        consume: (ResponseBody, String) -> T,
    ): T {
        val start = startUrl.toHttpUrlOrNull() ?: throw IOException("Malformed notice URL")
        var url = start
        val file = referer != null
        val parent = referer?.toHttpUrlOrNull()
        var allowPortalCookie = start.host == InfoPortalLoginPolicy.PORTAL_HOST &&
            (!file || parent?.host == InfoPortalLoginPolicy.PORTAL_HOST)
        repeat(5) {
            val target = url.toString()
            if (InfoPortalLoginPolicy.isLoginTransitPage(target) || InfoPortalLoginPolicy.isMultifactorPage(target)) {
                throw CampusNoticeLoginRequired()
            }
            val allowed = when {
                file -> CampusNoticeArticleParser.isSchoolFileHost(target)
                article -> url.host == start.host && CampusNoticeArticleParser.isCampusArticle(target)
                else -> url.host == start.host && ((url.port == start.port && url.scheme == start.scheme) ||
                    (!start.isHttps && url.isHttps && url.port == 443))
            }
            if (!allowed || url.username.isNotEmpty() || url.password.isNotEmpty() || (start.isHttps && !url.isHttps)) throw IOException("Unexpected notice destination")
            val request = Request.Builder().url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36 HITA/${BuildConfig.VERSION_NAME}")
                .header("Accept", if (file) "*/*" else "text/html,application/xhtml+xml")
                .apply {
                    if (parent != null && parent.host == url.host && parent.scheme == url.scheme) {
                        header("Referer", parent.toString())
                    }
                    if (allowPortalCookie && InfoPortalLoginPolicy.isPortalPage(target)) {
                        portalCookies(target).takeIf { it.isNotBlank() }?.let { header("Cookie", it) }
                    }
                }.build()
            http.newCall(request).execute().use { response ->
                if (response.isRedirect) {
                    val location = response.header("Location") ?: throw IOException("Missing notice redirect")
                    val next = url.resolve(location) ?: throw IOException("Invalid notice redirect")
                    if (url.isHttps && !next.isHttps) throw IOException("Insecure notice redirect")
                    if (url.host != next.host) allowPortalCookie = false
                    url = next
                } else {
                    if (response.code == 401 || response.code == 403) throw CampusNoticeLoginRequired()
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    return consume(response.body ?: throw IOException("Empty notice body"), target)
                }
            }
        }
        throw IOException("Too many notice redirects")
    }
}
