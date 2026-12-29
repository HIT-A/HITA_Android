package cn.limpu.hita.data.repository

import android.app.Application
import android.content.Context
import android.webkit.CookieManager
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.notice.CampusNotice
import cn.limpu.hita.data.source.dao.CampusNoticeDao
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
import java.util.UUID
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

internal data class CampusNoticeFeedState(
    val notices: List<CampusNotice> = emptyList(),
    val refreshing: Boolean = false,
    val error: CampusNoticeSyncError? = null,
    val scrollToTopRequest: String? = null,
)

enum class CampusNoticeSyncError {
    NEED_LOGIN,
    NEED_CAMPUS_NET,
    FAILED,
}

@Singleton
class CampusNoticeRepository internal constructor(
    context: Context,
    private val transport: CampusNoticeTransport,
    private val dao: CampusNoticeDao = AppDatabase.getDatabase(context).campusNoticeDao(),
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

    private val prefsByCampus = mapOf(
        EASToken.Campus.SHENZHEN to CampusNoticePreferenceSource(context, CampusNoticeParser.SHENZHEN_CAMPUS),
        EASToken.Campus.BENBU to CampusNoticePreferenceSource(context, BenbuNoticeParser.CAMPUS),
        EASToken.Campus.WEIHAI to CampusNoticePreferenceSource(context, WeihaiNoticeParser.CAMPUS),
    )
    private val executor = Executors.newFixedThreadPool(prefsByCampus.size)
    private val feedStates = prefsByCampus.mapValues { MutableStateFlow(CampusNoticeFeedState()) }
    private val pendingForcedRefreshes = mutableSetOf<EASToken.Campus>()

    internal fun observeFeed(campus: EASToken.Campus) = feedStates.getValue(campus).asStateFlow()

    fun syncOnPageOpen(campus: EASToken.Campus) {
        refresh(campus, force = false)
    }

    @Synchronized
    fun refresh(campus: EASToken.Campus, force: Boolean) {
        val state = feedStates.getValue(campus)
        if (state.value.refreshing) {
            // A login can finish while a request using the old session is still running.
            if (force) pendingForcedRefreshes.add(campus)
            return
        }
        state.update { it.copy(refreshing = true) }
        executor.execute {
            var forceNext = force
            do {
                val result = refreshFeed(campus, forceNext, state)
                forceNext = finishRefresh(campus, result)
            } while (forceNext)
        }
    }

    @Synchronized
    private fun finishRefresh(campus: EASToken.Campus, result: CampusNoticeFeedState): Boolean {
        val repeat = pendingForcedRefreshes.remove(campus)
        feedStates.getValue(campus).value = result.copy(
            refreshing = repeat,
            error = result.error.takeUnless { repeat },
        )
        return repeat
    }

    private fun refreshFeed(
        campus: EASToken.Campus,
        force: Boolean,
        state: MutableStateFlow<CampusNoticeFeedState>,
    ): CampusNoticeFeedState {
        var feed = state.value
        try {
            val source = sourceFor(campus)
            val prefs = prefsByCampus.getValue(campus)
            val cached = dao.getLatest(campus.name)
            feed = feed.copy(notices = cached)
            state.value = feed
            val invalidCache = cacheIsJunk(source, cached)
            if (!force && !invalidCache && prefs.isFetchedToday() && prefs.parserVersion >= source.parserVersion) {
                return feed.copy(error = null)
            }

            val notices = try {
                fetchLatestNotices(source)
            } catch (failure: Exception) {
                if (invalidCache) feed = clearCachedNotices(campus, feed)
                throw failure
            }
            if (notices.isEmpty()) {
                if (!invalidCache) return feed.copy(error = null)
                feed = clearCachedNotices(campus, feed)
                val error = if (campus == EASToken.Campus.SHENZHEN && !hasPortalCookie()) {
                    CampusNoticeSyncError.NEED_LOGIN
                } else {
                    CampusNoticeSyncError.FAILED
                }
                return feed.copy(error = error)
            }

            if (notices != cached) {
                dao.replaceAll(campus.name, notices)
                feed = feed.copy(notices = dao.getLatest(campus.name))
            }
            prefs.markFetchedToday(source.parserVersion)
            // Publish the committed Room ordering and its scroll request in the same state.
            return feed.copy(
                error = null,
                scrollToTopRequest = if (force && feed.notices != cached) UUID.randomUUID().toString()
                else feed.scrollToTopRequest,
            )
        } catch (failure: Exception) {
            if (failure is CampusNoticeLoginRequired && campus == EASToken.Campus.SHENZHEN) {
                return feed.copy(error = CampusNoticeSyncError.NEED_LOGIN)
            }
            LogUtils.e("campus notice sync failed", failure)
            return feed.copy(error = classify(failure))
        }
    }

    private fun clearCachedNotices(campus: EASToken.Campus, feed: CampusNoticeFeedState): CampusNoticeFeedState {
        if (feed.notices.isEmpty()) return feed
        dao.replaceAll(campus.name, emptyList())
        return feed.copy(notices = emptyList())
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
