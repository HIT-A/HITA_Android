package cn.limpu.hita.data.repository

import android.app.Application
import android.webkit.CookieManager
import androidx.lifecycle.LiveData
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.notice.CampusNotice
import cn.limpu.hita.data.source.preference.CampusNoticePreferenceSource
import cn.limpu.hita.data.source.web.notice.BenbuNoticeParser
import cn.limpu.hita.data.source.web.notice.CampusNoticeParser
import cn.limpu.hita.data.source.web.notice.CampusNoticeArticleParser
import cn.limpu.hita.data.source.web.notice.CampusNoticeLoginRequired
import cn.limpu.hita.data.source.web.notice.CampusNoticeTransport
import cn.limpu.hita.data.source.web.notice.InfoPortalLoginPolicy
import cn.limpu.hita.data.source.web.notice.WeihaiNoticeParser
import cn.limpu.hita.utils.LogUtils
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

internal sealed interface CampusNoticeArticleResult {
    data class Ready(val html: String) : CampusNoticeArticleResult
    data object LoginRequired : CampusNoticeArticleResult
    data object Unavailable : CampusNoticeArticleResult
}

internal data class CampusNoticeFeedState(val refreshing: Boolean = false, val error: CampusNoticeSyncError? = null)

enum class CampusNoticeSyncError {
    NEED_LOGIN,
    NEED_CAMPUS_NET,
    FAILED,
}

@Singleton
class CampusNoticeRepository internal constructor(
    application: Application,
    private val transport: CampusNoticeTransport,
) {
    @Inject constructor(application: Application) : this(
        application,
        CampusNoticeTransport(
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build(),
            ::portalCookieHeader,
        ),
    )

    private val dao = AppDatabase.getDatabase(application).campusNoticeDao()
    private val prefsByCampus = mapOf(
        EASToken.Campus.SHENZHEN to CampusNoticePreferenceSource(application, CampusNoticeParser.SHENZHEN_CAMPUS),
        EASToken.Campus.BENBU to CampusNoticePreferenceSource(application, BenbuNoticeParser.CAMPUS),
        EASToken.Campus.WEIHAI to CampusNoticePreferenceSource(application, WeihaiNoticeParser.CAMPUS),
    )
    private val executor = Executors.newFixedThreadPool(prefsByCampus.size)
    private val feedStates = prefsByCampus.mapValues { MutableStateFlow(CampusNoticeFeedState()) }

    internal fun observeFeed(campus: EASToken.Campus) = feedStates.getValue(campus).asStateFlow()

    private val noticesByCampus = ConcurrentHashMap<EASToken.Campus, LiveData<List<CampusNotice>>>()

    fun observeNotices(campus: EASToken.Campus): LiveData<List<CampusNotice>> =
        noticesByCampus.getOrPut(campus) { dao.observeLatest(campus.name) }

    fun syncOnPageOpen(campus: EASToken.Campus) {
        refresh(campus, force = false)
    }

    @Synchronized
    fun refresh(campus: EASToken.Campus, force: Boolean) {
        val state = feedStates.getValue(campus)
        if (state.value.refreshing) return
        state.update { it.copy(refreshing = true) }
        executor.execute {
            var error: CampusNoticeSyncError? = CampusNoticeSyncError.FAILED
            try {
                error = refreshFeed(campus, force)
            } catch (failure: Exception) {
                LogUtils.e("campus notice sync failed", failure)
                error = classify(failure)
            } finally {
                state.value = CampusNoticeFeedState(error = error)
            }
        }
    }

    private fun refreshFeed(campus: EASToken.Campus, force: Boolean): CampusNoticeSyncError? {
        val source = sourceFor(campus)
        val prefs = prefsByCampus.getValue(campus)
        val cached = dao.getLatest(campus.name)
        val invalidCache = cacheIsJunk(source, cached)
        if (!force && !invalidCache && prefs.isFetchedToday() && prefs.parserVersion >= source.parserVersion) return null

        try {
            val notices = fetchLatestNotices(source)
            if (notices.isNotEmpty()) {
                dao.replaceAll(campus.name, notices)
                prefs.markFetchedToday(source.parserVersion)
                return null
            }
            if (!invalidCache) return null
            if (cached.isNotEmpty()) dao.replaceAll(campus.name, emptyList())
            return if (campus == EASToken.Campus.SHENZHEN && !hasPortalCookie()) CampusNoticeSyncError.NEED_LOGIN
            else CampusNoticeSyncError.FAILED
        } catch (failure: Exception) {
            if (invalidCache && cached.isNotEmpty()) dao.replaceAll(campus.name, emptyList())
            if (failure is CampusNoticeLoginRequired && campus == EASToken.Campus.SHENZHEN) {
                return CampusNoticeSyncError.NEED_LOGIN
            }
            throw failure
        }
    }

    private interface NoticeSource {
        val parserVersion: Int
        val pagesForCap: Int
        val maxNotices: Int
        fun listPageUrl(page: Int): String
        fun parse(html: String, baseUrl: String): List<CampusNotice>
        fun isPersistedNotice(notice: CampusNotice): Boolean
    }

    private fun sourceFor(campus: EASToken.Campus): NoticeSource = when (campus) {
        EASToken.Campus.SHENZHEN -> object : NoticeSource {
            override val parserVersion = CampusNoticeParser.PARSER_VERSION
            override val pagesForCap = CampusNoticeParser.PAGES_FOR_CAP
            override val maxNotices = CampusNoticeParser.MAX_NOTICES
            override fun listPageUrl(page: Int) = CampusNoticeParser.listPageUrl(page)
            override fun parse(html: String, baseUrl: String) = CampusNoticeParser.parse(html, baseUrl)
            override fun isPersistedNotice(notice: CampusNotice) = CampusNoticeParser.isPersistedNotice(notice)
        }
        EASToken.Campus.BENBU -> object : NoticeSource {
            override val parserVersion = BenbuNoticeParser.PARSER_VERSION
            override val pagesForCap = BenbuNoticeParser.PAGES_FOR_CAP
            override val maxNotices = BenbuNoticeParser.MAX_NOTICES
            override fun listPageUrl(page: Int) = BenbuNoticeParser.listPageUrl(page)
            override fun parse(html: String, baseUrl: String) = BenbuNoticeParser.parse(html, baseUrl)
            override fun isPersistedNotice(notice: CampusNotice) = BenbuNoticeParser.isPersistedNotice(notice)
        }
        EASToken.Campus.WEIHAI -> object : NoticeSource {
            override val parserVersion = WeihaiNoticeParser.PARSER_VERSION
            override val pagesForCap = WeihaiNoticeParser.PAGES_FOR_CAP
            override val maxNotices = WeihaiNoticeParser.MAX_NOTICES
            override fun listPageUrl(page: Int) = WeihaiNoticeParser.listPageUrl(page)
            override fun parse(html: String, baseUrl: String) = WeihaiNoticeParser.parse(html, baseUrl)
            override fun isPersistedNotice(notice: CampusNotice) = WeihaiNoticeParser.isPersistedNotice(notice)
        }
    }

    private fun cacheIsJunk(source: NoticeSource, cached: List<CampusNotice>): Boolean {
        if (cached.isEmpty()) return true
        return cached.none { source.isPersistedNotice(it) }
    }

    private fun fetchLatestNotices(source: NoticeSource): List<CampusNotice> {
        val byId = LinkedHashMap<String, CampusNotice>()
        for (page in 1..source.pagesForCap) {
            val url = source.listPageUrl(page)
            val (html, finalUrl) = transport.page(url, article = false)
            val pageNotices = source.parse(html, finalUrl)
            if (pageNotices.isEmpty()) break
            for (notice in pageNotices) {
                if (notice.id !in byId) byId[notice.id] = notice
            }
            if (byId.size >= source.maxNotices) break
        }
        return byId.values
            .sortedWith(compareByDescending<CampusNotice> { it.pubDateMillis }.thenBy { it.title })
            .take(source.maxNotices)
    }

    private fun classify(error: Exception): CampusNoticeSyncError {
        return when (error) {
            is UnknownHostException, is SocketTimeoutException -> CampusNoticeSyncError.NEED_CAMPUS_NET
            is IOException -> CampusNoticeSyncError.FAILED
            else -> CampusNoticeSyncError.FAILED
        }
    }

    private fun hasPortalCookie(): Boolean =
        InfoPortalLoginPolicy.hasPortalSession(portalCookies())

    /** 门户域上的 cookie 表；scheme 取实际使用的 PORTAL_URL（http）。 */
    private fun portalCookies(): Map<String, String> {
        val header = portalCookieHeader(CampusNoticeParser.PORTAL_URL)
        if (header.isBlank()) return emptyMap()
        return header.split(';').mapNotNull { part ->
            val index = part.indexOf('=')
            if (index <= 0) null
            else part.substring(0, index).trim() to part.substring(index + 1).trim()
        }.toMap()
    }

    internal suspend fun readArticle(url: String): CampusNoticeArticleResult = withContext(Dispatchers.IO) {
        if (!CampusNoticeArticleParser.isCampusArticle(url)) return@withContext CampusNoticeArticleResult.Unavailable
        try {
            val (html, pageUrl) = transport.page(url, article = true)
            val article = CampusNoticeArticleParser.parse(html, pageUrl)
            if (article == null) CampusNoticeArticleResult.Unavailable else CampusNoticeArticleResult.Ready(article)
        } catch (_: CampusNoticeLoginRequired) {
            if (InfoPortalLoginPolicy.isPortalPage(url)) CampusNoticeArticleResult.LoginRequired
            else CampusNoticeArticleResult.Unavailable
        } catch (_: IOException) {
            CampusNoticeArticleResult.Unavailable
        }
    }

    internal suspend fun saveAttachment(article: String, url: String, create: () -> java.io.OutputStream) =
        withContext(Dispatchers.IO) { transport.saveFile(article, url, create) }
}

private fun portalCookieHeader(url: String): String = runCatching {
    CookieManager.getInstance().getCookie(url).orEmpty()
}.getOrDefault("")
