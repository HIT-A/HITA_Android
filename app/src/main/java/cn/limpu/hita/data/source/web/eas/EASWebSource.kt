package cn.limpu.hita.data.source.web.eas

import android.util.Base64
import androidx.annotation.WorkerThread
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import cn.limpu.hita.utils.LogUtils
import com.limpu.component.data.DataState
import cn.limpu.hita.data.model.eas.CourseSelectionCourseResult
import cn.limpu.hita.data.model.eas.CourseSelectionJob
import cn.limpu.hita.data.model.eas.CourseSelectionJobCourse
import cn.limpu.hita.data.model.eas.CourseItem
import cn.limpu.hita.data.model.eas.CourseScoreItem
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.EasQueryScope
import cn.limpu.hita.data.model.eas.EasTermKey
import cn.limpu.hita.data.model.eas.ExamItem
import cn.limpu.hita.data.model.eas.ScoreQueryResult
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogPage
import cn.limpu.hita.data.model.eas.ShenzhenCourseAttachment
import cn.limpu.hita.data.model.eas.ShenzhenGradeAnalysis
import cn.limpu.hita.data.model.eas.ShenzhenGradeCourse
import cn.limpu.hita.data.model.eas.ShenzhenHistoricalFailureReport
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogItem
import cn.limpu.hita.data.model.eas.ShenzhenCourseRecommendationResult
import cn.limpu.hita.data.model.eas.ShenzhenCreditProgress
import cn.limpu.hita.data.model.eas.ShenzhenCreditRequirement
import cn.limpu.hita.data.model.eas.ShenzhenRecommendationOptions
import cn.limpu.hita.data.model.eas.ShenzhenSelectionPool
import cn.limpu.hita.data.model.eas.ShenzhenTrainingPlan
import cn.limpu.hita.data.model.eas.ShenzhenTrainingPlanDetail
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.data.source.web.service.EASScoreSummaryService
import cn.limpu.hita.data.source.web.service.EASShenzhenService
import cn.limpu.hita.data.source.web.service.EASService
import cn.limpu.hita.data.repository.EasCredentialReloginPolicy
import cn.limpu.hita.data.source.preference.EasCredential
import cn.limpu.hita.data.model.classroom.BuildingItem
import cn.limpu.hita.data.model.classroom.ClassroomItem
import cn.limpu.hita.utils.JsonUtils
import org.json.JSONObject
import org.jsoup.Connection
import org.jsoup.Jsoup
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.RSAPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Calendar
import java.util.Collections
import javax.crypto.Cipher

internal fun interface ShenzhenCourseSelectionTransport {
    @Throws(IOException::class)
    fun execute(request: Connection): Connection.Response
}

/**
 * 教务系统 API 数据源 —— 新版接口 (mjw.hitsz.edu.cn/incoSpringBoot)
 *
 * 认证方式：
 *  - 登录三步之前用 Basic Auth = "Basic aW5jb246MTIzNDU="
 *  - 登录成功后所有请求用 Authorization: bearer <access_token>
 *  - route / JSESSIONID cookie 由 Jsoup session 维护；每次新建请求时手动注入已保存的 cookies
 */
class EASWebSource internal constructor(
    private val onTokenRefreshed: ((EASToken) -> Unit)? = null,
    private val courseSelectionHostOverride: String? = null,
    private val courseSelectionTimeoutMillis: Int? = null,
    private val courseSelectionTransport: ShenzhenCourseSelectionTransport =
        ShenzhenCourseSelectionTransport { request -> request.execute() },
    private val credentialProvider: (EASToken.Campus, String?) -> EasCredential? = { _, _ -> null },
    private val apiHostOverride: String? = null,
    private val webHostOverride: String? = null,
    private val examApiHostOverride: String? = null,
    private val onApiSessionChanged: ((EASToken, String?, Map<String, String>) -> Unit)? = null,
) : EASShenzhenService, EASScoreSummaryService, ShenzhenSelectionContextGateway {

    private val hostName = apiHostOverride?.trimEnd('/') ?: "https://mjw.hitsz.edu.cn/incoSpringBoot"
    private val jwDirectHostName = "https://jw.hitsz.edu.cn"
    private val jwProxyHostName = "https://jw-hitsz-edu-cn.hitsz.edu.cn"
    private val basicAuth = "Basic aW5jb246MTIzNDU="
    private val timeout = 15000
    private val slowQueryTimeout = 60000
    private data class OverviewKey(
        val owner: String, val generation: Long, val studentType: EASToken.TYPE,
        val termId: String, val term: EasTermKey,
    )

    private val overviewTermDatesCache = Collections.synchronizedMap(
        object : LinkedHashMap<OverviewKey, List<String>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<OverviewKey, List<String>>) = size > 12
        }
    )
    private val timetableSource = ShenzhenTimetableWebSource(
        jwFormPost = ::jwFormPost,
        jsonPost = ::jsonPost,
        isJwAuthenticationExpired = ::isJwAuthenticationExpired,
    )
    private val academicSource = ShenzhenAcademicWebSource(
        authedFormPost = ::authedFormPost,
        jwFormPost = ::jwFormPost,
        jwJsonPost = ::jwJsonPost,
        jwSelectionFormPostOnce = ::jwSelectionFormPostOnce,
        jsonPost = ::jsonPost,
        isAuthExpiredResponse = ::isAuthExpiredResponse,
        isAuthExpiredJson = ::isAuthExpiredJson,
        isJwAuthenticationExpired = ::isJwAuthenticationExpired,
        mergeShenzhenCourseSelectionCookies = ::mergeShenzhenCourseSelectionCookies,
        onTokenRefreshed = onTokenRefreshed,
        buildTermDisplayName = timetableSource::buildTermDisplayName,
        shenzhenSelectedSubjectsForm = timetableSource::shenzhenSelectedSubjectsForm,
        requestShenzhenWebSelectedSubjects = timetableSource::requestShenzhenWebSelectedSubjects,
    )

    private fun jwHostName(token: EASToken): String =
        ShenzhenDebugWebHostOverride.current()
            ?: webHostOverride?.trimEnd('/')
            ?: if (token.webBaseUrl?.trimEnd('/') == jwProxyHostName) jwProxyHostName else jwDirectHostName

    private fun jwRequestTimeout(path: String): Int = if (
        listOf(
            "/Xsxk/",
            "/Xsxktz/",
            "/cjgl/grcjcx/",
            "/cjgl/cjzhtjcx/",
            "/faxq/",
            "/Njpyfakc/",
            "/Zdxpyfakz/"
        ).any(path::contains)
    ) {
        slowQueryTimeout
    } else {
        timeout
    }

    // ---------------------------------------------------------------- 公共头
    private fun baseHeaders(authorization: String, rolecode: String): Map<String, String> =
        mapOf(
            "authorization" to authorization,
            "rolecode" to rolecode,
            "_lang" to "cn",
            "Accept" to "*/*",
            "Connection" to "keep-alive",
            "User-Agent" to "Mozilla/5.0 (Linux; Android 15; V2183A Build/AP3A.240905.015.A2; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/144.0.7559.132 Mobile Safari/537.36 uni-app Html5Plus/1.0 (Immersed/38.0)"
        )

    /** Form POST（登录流程，session 级别，维护 cookies） */
    private fun formPost(
        session: Connection,
        path: String,
        authorization: String,
        data: Map<String, String> = emptyMap()
    ): Connection.Response {
        val req = session.newRequest("$hostName$path")
            .headers(baseHeaders(authorization, ""))
            .timeout(timeout)
            .ignoreContentType(true)
            .ignoreHttpErrors(true)
            .method(Connection.Method.POST)
        data.forEach { (k, v) -> req.data(k, v) }
        return req.execute()
    }

    private fun jsonPost(
        token: EASToken,
        path: String,
        body: String
    ): Connection.Response = apiPost(token, path) { request ->
        request.header("Content-Type", "application/json").requestBody(body)
    }

    private fun authedFormPost(
        token: EASToken,
        path: String,
        data: Map<String, String> = emptyMap()
    ): Connection.Response = apiPost(token, path) { request ->
        data.forEach { (key, value) -> request.data(key, value) }
    }

    // Several weeks are read in parallel. Only serialize snapshot/renewal, never normal HTTP reads.
    private fun apiPost(
        token: EASToken,
        path: String,
        apiBase: String = hostName,
        omitMissingAuth: Boolean = false,
        verifyNewLogin: Boolean = false,
        checkCancelled: () -> Unit = {},
        configure: (Connection) -> Unit,
    ): Connection.Response {
        fun execute(bearer: String?, role: String?, sent: Map<String, String>): Connection.Response {
            checkCancelled()
            val headers = baseHeaders("bearer $bearer", role.orEmpty())
            return Jsoup.newSession()
                .url("$apiBase$path")
                .headers(if (omitMissingAuth && bearer.isNullOrBlank()) headers - "authorization" - "rolecode" else headers)
                .cookies(sent)
                .timeout(timeout)
                .ignoreContentType(true)
                .ignoreHttpErrors(true)
                .method(Connection.Method.POST)
                .also(configure)
                .execute().also { checkCancelled() }
        }

        fun denied(response: Connection.Response): Boolean {
            if (!ShenzhenImportApi.forbidden(response)) return false
            if (cn.limpu.hita.BuildConfig.DEBUG) {
                val stage = when (path) {
                    ShenzhenImportApi.TERMS -> if (verifyNewLogin) "login_terms" else "terms"
                    ShenzhenImportApi.WEEK -> "week"
                    "/app/commapp/queryjxllist" -> "buildings"
                    else -> "other"
                }
                LogUtils.d("ShenzhenDenied stage=$stage http=${response.statusCode()} " +
                    "category=${ShenzhenImportApi.denialCategory(response)} web=${token.hasShenzhenWebSession()}")
            }
            // 单个接口的 403 只由其调用方处理，不污染同一查询中的成绩、考试或其他学期。
            return true
        }

        val (bearer, role, sent) = synchronized(token) {
            Triple(token.accessToken, token.shenzhenApiRole, HashMap(token.cookies))
        }
        val response = execute(bearer, role, sent)
        if (denied(response)) return response
        if (!isAuthExpiredResponse(response)) {
            if (response.statusCode() in 200..299 && response.cookies().isNotEmpty()) synchronized(token) {
                if (token.accessToken == bearer && !token.shenzhenApiRejected) {
                    val previous = HashMap(token.cookies)
                    response.cookies().forEach { (key, value) ->
                        if (previous[key] == sent[key] && value.isNotBlank()) token.cookies[key] = value
                    }
                    if (!verifyNewLogin && token.cookies != previous) onApiSessionChanged?.invoke(token, bearer, previous)
                }
            }
            return response
        }
        // 累计成绩是可选补查。它返回 401 时不能消耗续登机会，也不能让下一学期改走网页。
        if (verifyNewLogin || path == SHENZHEN_CUMULATIVE_SCORE_PATH) return response

        // 只串行化同一份查询快照的续登，多个周次同时过期时只提交一次凭据。
        return synchronized(token) {
            checkCancelled()
            if (token.shenzhenApiRejected) return response
            val changed = token.accessToken != bearer
            val candidate = when {
                changed -> token
                !token.allowShenzhenApiRelogin || bearer.isNullOrBlank() -> null
                else -> {
                    token.allowShenzhenApiRelogin = false
                    renewApiToken(token)
                }
            }
            if (candidate == null) {
                token.shenzhenApiRejected = true
                return response
            }

            // LDAP 返回票据后仍可能被业务接口拒绝。原请求验证成功前保留原来的凭据。
            val verified = execute(candidate.accessToken, candidate.shenzhenApiRole, HashMap(candidate.cookies))
            if (denied(verified)) return verified
            if (isAuthExpiredResponse(verified)) {
                token.shenzhenApiRejected = true
                return verified
            }
            val accepted = if (path == ShenzhenImportApi.TERMS) ShenzhenImportApi.hasTerms(verified)
            else verified.statusCode() == 200 && JsonUtils.getJsonObject(verified.body())?.optInt("code") == 200
            if (accepted) {
                val previous = HashMap(token.cookies)
                val previousBearer = token.accessToken
                if (!changed) {
                    token.accessToken = candidate.accessToken
                    token.shenzhenApiRole = candidate.shenzhenApiRole
                    token.refreshToken = candidate.refreshToken
                    token.cookies = HashMap(candidate.cookies)
                }
                token.cookies.putAll(verified.cookies().filterValues { it.isNotBlank() })
                if (!changed || token.cookies != previous) {
                    if (onApiSessionChanged != null) onApiSessionChanged.invoke(token, previousBearer, previous)
                    else onTokenRefreshed?.invoke(token)
                }
            }
            verified
        }
    }

    private fun jwFormPost(
        token: EASToken,
        path: String,
        data: Map<String, String> = emptyMap(),
        refererPath: String = "/authentication/main"
    ): Connection.Response {
        val configuredHost = jwHostName(token)
        require(token.hasShenzhenWebSession()) { "A Shenzhen Web session is required" }

        fun executeAt(host: String): Connection.Response =
            executeJwFormAt(token, host, path, data, refererPath)

        var resp = executeAt(configuredHost)

        // 身份校验只能使用登录落点的票据。校验完成前不把匿名响应或新账号写回旧会话。
        if (path == "/user/me") return resp
        resp = fallbackToDirectHostIfNeeded(token, configuredHost, resp, ::executeAt)
        onTokenRefreshed?.invoke(token)
        return resp
    }

    private fun executeJwFormAt(
        token: EASToken,
        host: String,
        path: String,
        data: Map<String, String>,
        refererPath: String,
    ): Connection.Response {
        val base = host.trimEnd('/')
        val cookieJar = token.webCookies
        val req = Jsoup.newSession()
            .url("$base$path")
            .header("Accept", "*/*")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .header("RoleCode", "01")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Origin", base)
            .header("Referer", "$base$refererPath")
            .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36")
            .cookies(cookieJar)
            .timeout(jwRequestTimeout(path))
            .ignoreContentType(true)
            .ignoreHttpErrors(true)
            .method(Connection.Method.POST)
        data.forEach { (k, v) -> req.data(k, v) }
        return req.execute().also { response ->
            if (response.cookies().isNotEmpty() && !isUnusableJwResponse(response)) {
                cookieJar.putAll(response.cookies())
            }
        }
    }

    /** 旧 token 的 webBaseUrl 仍是 aTrust 代理域且响应不可用时，/user/me 需要直连复核。 */
    internal fun shouldRetryShenzhenUserMeDirect(responseUsable: Boolean): Boolean =
        webHostOverride == null && !responseUsable

    /**
     * 旧的校外代理根地址（jw-hitsz-edu-cn）现在挂在 aTrust 网关后面：请求会被 302 到
     * trust 域名，最终拿到的是网关 HTML，接口永远解析不出数据。直连可用时改走直连，
     * 并把 token 的 base 落成直连，避免之后每个页面都报「解析失败」。
     */
    private fun fallbackToDirectHostIfNeeded(
        token: EASToken,
        configuredHost: String,
        response: Connection.Response,
        executeAt: (String) -> Connection.Response,
    ): Connection.Response {
        val proxyConfigured = configuredHost.trimEnd('/').equals(jwProxyHostName, ignoreCase = true)
        if (!proxyConfigured || !isUnusableJwResponse(response)) return response
        LogUtils.w("jw: proxy host unusable, retrying direct host")
        val direct = executeAt(jwDirectHostName)
        if (isUnusableJwResponse(direct)) return response
        // 落成直连地址而不是 null：保存 token 时 null 会被合并逻辑用旧值（代理）填回来。
        token.webBaseUrl = jwDirectHostName
        onTokenRefreshed?.invoke(token)
        return direct
    }

    /** 拿不到可用数据：非 2xx，或者已经落到登录页 / aTrust 网关页。 */
    private fun isUnusableJwResponse(response: Connection.Response): Boolean =
        response.statusCode() !in 200..299 || isAuthExpiredResponse(response)

    private fun jwSelectionFormPostOnce(
        token: EASToken,
        path: String,
        data: Map<String, String>,
        refererPath: String = "/Xsxk/query/1"
    ): Connection.Response {
        require(token.hasShenzhenWebSession()) { "A Shenzhen Web session is required" }
        val jwHostName = courseSelectionHostOverride?.trimEnd('/') ?: jwHostName(token)
        val cookieSnapshot = synchronized(token) { HashMap(token.webCookies) }
        val request = Jsoup.newSession()
            .url("$jwHostName$path")
            .header("Accept", "*/*")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .header("RoleCode", "01")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Origin", jwHostName)
            .header("Referer", "$jwHostName$refererPath")
            .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36")
            .cookies(cookieSnapshot)
            .timeout(courseSelectionTimeoutMillis ?: jwRequestTimeout(path))
            .followRedirects(false)
            .ignoreContentType(true)
            .ignoreHttpErrors(true)
            .method(Connection.Method.POST)
        data.forEach { (key, value) -> request.data(key, value) }

        return courseSelectionTransport.execute(request)
    }

    private fun mergeShenzhenCourseSelectionCookies(
        token: EASToken,
        response: Connection.Response
    ) {
        synchronized(token) {
            token.webCookies.putAll(response.cookies())
        }
        onTokenRefreshed?.invoke(token)
    }

    private fun jwJsonPost(
        token: EASToken,
        path: String,
        body: String,
        refererPath: String = "/authentication/main"
    ): Connection.Response {
        val configuredHost = jwHostName(token)
        require(token.hasShenzhenWebSession()) { "A Shenzhen Web session is required" }
        val cookieJar = token.webCookies

        fun executeAt(host: String): Connection.Response {
            val base = host.trimEnd('/')
            return Jsoup.newSession()
                .url("$base$path")
                .header("Accept", "*/*")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .header("RoleCode", "01")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Origin", base)
                .header("Referer", "$base$refererPath")
                .header("Content-Type", "application/json;charset=UTF-8")
                .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36")
                .cookies(cookieJar)
                .requestBody(body)
                .timeout(jwRequestTimeout(path))
                .ignoreContentType(true)
                .ignoreHttpErrors(true)
                .method(Connection.Method.POST)
                .execute()
                .also { response -> if (response.cookies().isNotEmpty() && !isUnusableJwResponse(response)) cookieJar.putAll(response.cookies()) }
        }

        var response = executeAt(configuredHost)
        response = fallbackToDirectHostIfNeeded(token, configuredHost, response, ::executeAt)
        onTokenRefreshed?.invoke(token)
        return response
    }

    private fun isAuthExpiredResponse(resp: Connection.Response): Boolean {
        val body = resp.body()
        val expired = ShenzhenWebAuthenticationClassifier.isExpired(
            statusCode = resp.statusCode(),
            responseUrl = resp.url().toString(),
            body = body
        )
        if (expired) {
            val responseUrl = resp.url()
            LogUtils.w(
                "isAuthExpiredResponse: expired status=${resp.statusCode()} " +
                    "url=${responseUrl.protocol}://${responseUrl.host}${responseUrl.path} " +
                    "bodyLength=${body.length}"
            )
        }
        return expired
    }

    private fun isJwAuthenticationExpired(resp: Connection.Response): Boolean =
        isAuthExpiredResponse(resp)

    private fun isAuthExpiredJson(jo: JSONObject?): Boolean {
        return jo != null && ShenzhenWebAuthenticationClassifier.isExpired(
            statusCode = 200,
            responseUrl = null,
            body = jo.toString()
        )
    }

    private fun renewApiToken(token: EASToken): EASToken? {
        val username = token.username?.trim()?.takeIf { it.isNotEmpty() && it != "value" } ?: return null
        val password = EasCredentialReloginPolicy.passwordFor(
            tokenCampus = token.campus,
            tokenUsername = username,
            credential = runCatching {
                credentialProvider(EASToken.Campus.SHENZHEN, username)
            }.getOrNull()
        ).orEmpty()
        LogUtils.d("tryRelogin: hasUsername=${username.isNotBlank()}, hasPassword=${password.isNotBlank()}")
        if (password.isBlank()) {
            LogUtils.e("tryRelogin: failed, username or password blank")
            return null
        }
        val refreshed = try {
            loginCore(username, password)
        } catch (_: LdapDenied) {
            return null
        }
        if (refreshed == null) {
            LogUtils.e("tryRelogin: failed, loginCore returned null")
            return null
        }
        if (!token.stuId.isNullOrBlank() && !refreshed.stuId.isNullOrBlank() &&
            token.stuId?.trim() != refreshed.stuId?.trim()
        ) return null
        refreshed.password = null
        return refreshed
    }

    private fun buildCookieMap(vararg responses: Connection.Response): HashMap<String, String> {
        val cookies = HashMap<String, String>()
        responses.forEach { resp ->
            resp.cookies().forEach { (k, v) -> cookies[k] = v }
        }
        return cookies
    }

    private fun shenzhenStudentType(profile: JSONObject?): EASToken.TYPE? {
        if (profile == null) return null
        for (field in listOf("pylx", "PYLX", "pyccm")) {
            when (profile.optString(field).trim()) {
                "1", "本科", "本科生" -> return EASToken.TYPE.UNDERGRAD
                "2", "研究生", "硕士", "博士" -> return EASToken.TYPE.GRAD
            }
        }
        return null
    }

    private fun buildTokenFromPayload(
        payload: JSONObject?,
        username: String,
        password: String,
        cookies: Map<String, String>
    ): EASToken? {
        if (payload == null) return null
        val accessToken = (payload.opt("access_token") as? String)?.trim()
        if (accessToken.isNullOrEmpty() || accessToken.equals("null", ignoreCase = true)) return null
        if (!payload.isNull("code") && payload.optInt("code", -1) !in listOf(0, 200)) return null
        if (!payload.optBoolean("success", true) || (payload.opt("error") as? String)?.isNotBlank() == true) return null
        val token = EASToken()
        token.campus = EASToken.Campus.SHENZHEN
        token.accessToken = accessToken
        token.refreshToken = payload.optString("refresh_token")
        token.username = username
        token.password = password
        token.cookies = HashMap(cookies)
        val dataObj = payload.optJSONObject("data")
        val infoObj = payload.optJSONObject("info")
        // Some versions of the app service return only info.yhdm. Missing data does
        // not imply a postgraduate account. A renewal keeps the original account type.
        val type = shenzhenStudentType(dataObj) ?: shenzhenStudentType(infoObj)
        token.shenzhenApiRole = ShenzhenCoreDataSourcePolicy.studentRole(payload, type)
        token.stutype = type ?: if (token.shenzhenApiRole == "02") EASToken.TYPE.GRAD else token.stutype
        token.phone = dataObj?.optString("lxdh")
        token.name = dataObj?.optString("yhxm") ?: infoObj?.optString("xm")
        token.school = dataObj?.optString("bmmc")
        token.stuId = (infoObj?.opt("yhdm") ?: dataObj?.opt("yhdm"))
            ?.takeIf { it is String || it is Number }?.toString()?.trim()
            ?.takeUnless { it.isEmpty() || it.equals("null", ignoreCase = true) }
        return token
    }

    private fun parseRsaPublicKeysFromRaskey(body: String): List<PublicKey> {
        val keys = mutableListOf<PublicKey>()
        val jo = JsonUtils.getJsonObject(body) ?: return keys
        val keyBase64 = jo.optString("CLIENT_RSA_EXPONENT")
        if (keyBase64.isNotBlank()) {
            try {
                val keyBytes = Base64.decode(keyBase64, Base64.DEFAULT)
                val keySpec = X509EncodedKeySpec(keyBytes)
                keys.add(KeyFactory.getInstance("RSA").generatePublic(keySpec))
            } catch (_: Exception) {
                // fall back to modulus/exponent parsing below
            }
        }
        val modulusRaw = jo.optString("CLIENT_RSA_MODULUS")
        val exponentRaw = jo.optString("CLIENT_RSA_EXPONENT")
        if (modulusRaw.isBlank() || exponentRaw.isBlank()) return keys
        val candidates = listOf(
            parseBigInteger(modulusRaw, preferHex = true) to parseBigInteger(exponentRaw, preferHex = true),
            parseBigInteger(modulusRaw, preferHex = false) to parseBigInteger(exponentRaw, preferHex = false)
        )
        for ((modulus, exponent) in candidates) {
            if (modulus == null || exponent == null) continue
            runCatching {
                val spec = RSAPublicKeySpec(modulus, exponent)
                keys.add(KeyFactory.getInstance("RSA").generatePublic(spec))
            }.getOrNull()
        }
        return keys
    }

    private fun parseBigInteger(raw: String, preferHex: Boolean): BigInteger? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("0x", ignoreCase = true)) {
            return runCatching { BigInteger(trimmed.substring(2), 16) }.getOrNull()
        }
        val isNumeric = trimmed.all { it.isDigit() }
        if (preferHex) {
            if (isNumeric && trimmed.length <= 5) {
                // Common exponent "10001" usually means 0x10001 (65537)
                return runCatching { BigInteger(trimmed, 16) }.getOrNull()
            }
            return runCatching { BigInteger(trimmed, 16) }.getOrNull()
        }
        return runCatching { BigInteger(trimmed, if (isNumeric) 10 else 16) }.getOrNull()
    }

    private fun encryptPasswordWithRsa(password: String, publicKey: PublicKey): String? {
        return runCatching {
            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            cipher.init(Cipher.ENCRYPT_MODE, publicKey)
            val encrypted = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
            Base64.encodeToString(encrypted, Base64.NO_WRAP)
        }.getOrNull()
    }

    // ================================================================ 登录
    override fun login(
        username: String,
        password: String,
        code: String?
    ): LiveData<DataState<EASToken>> {
        val res = MutableLiveData<DataState<EASToken>>()
        Thread {
            try {
                if (username.trim().startsWith("{")) {
                    val webCookies = JsonUtils.jsonStringToMap(username)
                    val webToken = EASToken().apply {
                        campus = EASToken.Campus.SHENZHEN
                        this.webCookies.putAll(webCookies)
                        webBaseUrl = password.trimEnd('/').takeIf {
                            it == jwProxyHostName || it == jwDirectHostName
                        }
                    }
                    val enriched = if (webToken.hasShenzhenWebSession()) {
                        fetchShenzhenWebPersonalInfo(webToken, newLogin = true)
                    } else null
                    if (enriched == null) {
                        res.postValue(DataState(DataState.STATE.FETCH_FAILED, "深圳 Web 会话验证失败"))
                    } else {
                        res.postValue(DataState(enriched, DataState.STATE.SUCCESS))
                    }
                    return@Thread
                }
                val token = loginCore(username, password)
                if (token == null) {
                    res.postValue(DataState(DataState.STATE.FETCH_FAILED, "登录失败"))
                    return@Thread
                }
                // 只验证刚获取的本研凭据，不能用旧密码或已有网页会话代替本次验证。
                val probe = try {
                    apiPost(token, ShenzhenImportApi.TERMS, verifyNewLogin = true) {}
                } catch (_: java.io.IOException) {
                    res.postValue(DataState(DataState.STATE.FETCH_FAILED, "本研学期验证未完成，请检查网络后重试"))
                    return@Thread
                }
                if (ShenzhenImportApi.forbidden(probe)) {
                    val confirmed = ShenzhenImportApi.canKeepLoginAfterTermDenial(token, probe)
                    LogUtils.d("Shenzhen login: stage=terms http=${probe.statusCode()} " +
                        "denial=${if (probe.statusCode() == 403) "http" else "business"} confirmed=$confirmed")
                    if (confirmed) {
                        token.shenzhenReadHints.termsUntil =
                            android.os.SystemClock.elapsedRealtime() + ShenzhenImportApi.PREFER_WEB_MS
                        // 探测只决定学期查询的优先来源。只有实际查询仍失败时才提示用户。
                        res.postValue(DataState(token, DataState.STATE.SUCCESS))
                    } else {
                        res.postValue(DataState(DataState.STATE.FETCH_FAILED,
                            "本研学期验证被拒（403），未能确认身份，请用学号或深圳网页登录"))
                    }
                    return@Thread
                }
                if (!ShenzhenImportApi.hasTerms(probe) || isAuthExpiredResponse(probe)) {
                    res.postValue(DataState(DataState.STATE.FETCH_FAILED, "未能验证本研学期数据，请稍后重试或使用深圳网页登录"))
                    return@Thread
                }
                res.postValue(DataState(token, DataState.STATE.SUCCESS))
            } catch (_: LdapDenied) {
                res.postValue(DataState(DataState.STATE.FETCH_FAILED, "深圳本研账号认证被拒（403），请稍后重试或使用深圳网页登录"))
            } catch (e: Exception) {
                LogUtils.e("login: failed, type=${e.javaClass.simpleName}")
                res.postValue(DataState(DataState.STATE.FETCH_FAILED, "深圳教务登录未完成，请稍后重试"))
            }
        }.start()
        return res
    }

    private class LdapDenied : Exception()

    private fun loginCore(username: String, password: String): EASToken? {
        val session = Jsoup.newSession()
            .headers(
                mapOf(
                    "_lang" to "cn",
                    "Accept" to "*/*",
                    "User-Agent" to "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/144.0 Mobile Safari/537.36 uni-app",
                    "Accept-Encoding" to "gzip",
                    "Connection" to "Keep-Alive"
                )
            )

        val rsaResp = formPost(session, "/component/queryApplicationSetting/rsa", basicAuth)
        LogUtils.d("loginCore: RSA step status=${rsaResp.statusCode()}")

        val raskeyResp = formPost(session, "/c_raskey", basicAuth)
        LogUtils.d("loginCore: raskey step status=${raskeyResp.statusCode()}")

        val rsaPublicKeys = parseRsaPublicKeysFromRaskey(raskeyResp.body())
        LogUtils.d("loginCore: parsed ${rsaPublicKeys.size} RSA public keys")

        fun readLogin(response: Connection.Response): EASToken? {
            if (ShenzhenImportApi.forbidden(response)) throw LdapDenied()
            if (response.statusCode() !in 200..299) return null
            return buildTokenFromPayload(
                JsonUtils.getJsonObject(response.body()), username, password,
                buildCookieMap(rsaResp, raskeyResp, response)
            )
        }

        val ldapResp = formPost(
            session, "/authentication/ldap", basicAuth,
            data = mapOf("username" to username, "password" to password)
        )
        readLogin(ldapResp)?.let { return it }
        if (rsaPublicKeys.isNotEmpty()) {
            LogUtils.d("loginCore: trying RSA-encrypted login with ${rsaPublicKeys.size} keys")
            for (publicKey in rsaPublicKeys) {
                val encrypted = encryptPasswordWithRsa(password, publicKey) ?: continue
                val encryptedResponse = formPost(
                    session, "/authentication/ldap", basicAuth,
                    data = mapOf("username" to username, "password" to encrypted)
                )
                readLogin(encryptedResponse)?.let { return it }
            }
        }
        LogUtils.e("loginCore: ALL login attempts failed")
        return null
    }

    // ================================================================ 检查登录状态
    override fun loginCheck(token: EASToken): LiveData<DataState<Pair<Boolean, EASToken>>> {
        val res = MutableLiveData<DataState<Pair<Boolean, EASToken>>>()
        Thread {
            try {
                if (ShenzhenCoreDataSourcePolicy.shouldUseWebFallback(token)) {
                    res.postValue(checkWebLogin(token))
                    return@Thread
                }
                val resp = authedFormPost(token, ShenzhenImportApi.TERMS)
                val result = when {
                    ShenzhenImportApi.forbidden(resp) -> {
                        // 网页失效也不能证明本研账号失效。只接受网页明确校验成功的结果。
                        val web = if (token.hasShenzhenWebSession()) checkWebLogin(token) else null
                        if (web?.data?.first == true) web else DataState<Pair<Boolean, EASToken>>(
                            DataState.STATE.FETCH_FAILED,
                            if (web?.data?.first == false) ShenzhenImportApi.TERMS_WEB_EXPIRED
                            else ShenzhenImportApi.TERMS_DENIED
                        )
                    }
                    ShenzhenCoreDataSourcePolicy.shouldUseWebFallback(token) -> checkWebLogin(token)
                    isAuthExpiredResponse(resp) -> DataState(Pair(false, token))
                    ShenzhenImportApi.hasTerms(resp, allowStatusOnly = true) -> DataState(Pair(true, token))
                    else -> DataState(DataState.STATE.FETCH_FAILED)
                }
                res.postValue(result)
            } catch (e: Exception) {
                res.postValue(DataState(DataState.STATE.FETCH_FAILED))
            }
        }.start()
        return res
    }

    // ================================================================ 学业入口
    override fun getAllTerms(token: EASToken): LiveData<DataState<List<TermItem>>> =
        academicSource.getAllTerms(token)

    override suspend fun getAllTermsOnce(token: EASToken): DataState<List<TermItem>> =
        academicSource.getAllTermsOnce(token)

    override fun getShenzhenWebTerms(token: EASToken): LiveData<DataState<List<TermItem>>> =
        academicSource.getShenzhenWebTerms(token)

    /** Single Web-only term query, retaining the independent Shenzhen Web session route. */
    override suspend fun getShenzhenWebTermsOnce(token: EASToken): DataState<List<TermItem>> =
        academicSource.getShenzhenWebTermsOnce(token)

    override fun queryShenzhenAvailableCourses(
        token: EASToken,
        term: TermItem,
        pool: ShenzhenSelectionPool,
        keyword: String,
        page: Int,
        pageSize: Int
    ): LiveData<DataState<ShenzhenCourseCatalogPage>> =
        academicSource.queryShenzhenAvailableCourses(token, term, pool, keyword, page, pageSize)

    override fun queryShenzhenAvailableCoursesWithFilters(
        token: EASToken,
        term: TermItem,
        pool: ShenzhenSelectionPool,
        keyword: String,
        page: Int,
        pageSize: Int,
        filters: cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters,
    ): LiveData<DataState<ShenzhenCourseCatalogPage>> =
        academicSource.queryShenzhenAvailableCourses(token, term, pool, keyword, page, pageSize, filters)

    @WorkerThread
    override fun submitShenzhenCourseOnce(
        token: EASToken,
        job: CourseSelectionJob,
        course: CourseSelectionJobCourse
    ): CourseSelectionCourseResult =
        academicSource.submitShenzhenCourseOnce(token, job, course)

    override fun submitShenzhenCourseOnceWithContext(
        token: EASToken,
        job: CourseSelectionJob,
        course: CourseSelectionJobCourse,
        context: cn.limpu.hita.data.model.eas.CourseSelectionSubmissionContext?,
    ): CourseSelectionCourseResult =
        academicSource.submitShenzhenCourseOnce(token, job, course, context)

    override fun fetchSelectionBatchContextOnce(
        token: EASToken,
        term: cn.limpu.hita.data.model.eas.TermItem,
        poolCode: String,
    ): ShenzhenSelectionBatchContext? {
        return try {
            if (!token.hasShenzhenWebSession()) {
                return ShenzhenSelectionBatchContext(authRequired = true, httpOk = false, availability = null, submissionContext = null)
            }
            // 与选课页一致先用 queryYxkc 初始化学期/池会话状态，再从 queryKxrw 的 xsxkPage.xkgzszOne
            // 读取官方行内按钮使用的 dqsj/ksrq/jsrq 窗口与提交表单上下文。
            val form = buildShenzhenPoolQueryForm(
                studentType = token.getStudentType(),
                term = term,
                poolCode = poolCode,
                keyword = "",
                page = 1,
                pageSize = 1,
            )
            val initResponse = jwSelectionFormPostOnce(
                token, "/Xsxk/queryYxkc?sf_request_type=ajax", form, "/Xsxk/query/1",
            )
            mergeShenzhenCourseSelectionCookies(token, initResponse)
            if (isJwAuthenticationExpired(initResponse)) {
                return ShenzhenSelectionBatchContext(authRequired = true, httpOk = false, availability = null, submissionContext = null)
            }
            if (initResponse.statusCode() !in 200..299) {
                return ShenzhenSelectionBatchContext(authRequired = false, httpOk = false, availability = null, submissionContext = null)
            }
            val initBody = initResponse.body()
            val initFailure = ShenzhenCourseCatalogParser.failureMessage(initBody)
            val initAvailability = ShenzhenCourseCatalogParser.parseSelectionAvailabilityFromBody(initBody)
            val initContext = ShenzhenCourseCatalogParser.parseSubmissionContextFromBody(initBody)
            if (initFailure != null) {
                return ShenzhenSelectionBatchContext(
                    authRequired = false,
                    httpOk = false,
                    availability = initAvailability,
                    submissionContext = null,
                    errorMessage = initFailure,
                )
            }

            shenzhenSelectionQueryPacer.awaitTurn()
            Thread.sleep(150L)
            val response = jwSelectionFormPostOnce(
                token, "/Xsxk/queryKxrw?sf_request_type=ajax", form, "/Xsxk/query/1",
            )
            mergeShenzhenCourseSelectionCookies(token, response)
            if (isJwAuthenticationExpired(response)) {
                return ShenzhenSelectionBatchContext(authRequired = true, httpOk = false, availability = null, submissionContext = null)
            }
            if (response.statusCode() !in 200..299) {
                return ShenzhenSelectionBatchContext(authRequired = false, httpOk = false, availability = null, submissionContext = null)
            }
            val body = response.body()
            val failure = ShenzhenCourseCatalogParser.failureMessage(body)
            if (failure != null) {
                return ShenzhenSelectionBatchContext(
                    authRequired = false,
                    httpOk = false,
                    availability = initAvailability,
                    submissionContext = null,
                    errorMessage = failure,
                )
            }
            val pageAvailability = ShenzhenCourseCatalogParser.parseSelectionAvailabilityFromBody(body)
            ShenzhenSelectionBatchContext(
                authRequired = false,
                httpOk = true,
                availability = pageAvailability?.mergedWithFallback(initAvailability) ?: initAvailability,
                submissionContext = ShenzhenCourseCatalogParser.parseSubmissionContextFromBody(body) ?: initContext,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    @WorkerThread
    override fun getShenzhenSelectedRequestIdsOnce(
        token: EASToken,
        job: CourseSelectionJob
    ): Set<String> =
        academicSource.getShenzhenSelectedRequestIdsOnce(token, job)

    override fun queryShenzhenSchoolCourses(
        token: EASToken,
        term: TermItem,
        studentType: String,
        keyword: String,
        page: Int,
        pageSize: Int
    ): LiveData<DataState<ShenzhenCourseCatalogPage>> =
        academicSource.queryShenzhenSchoolCourses(token, term, studentType, keyword, page, pageSize)

    override fun getShenzhenCourseRecommendations(
        token: EASToken,
        term: TermItem,
        pools: List<ShenzhenSelectionPool>,
        options: ShenzhenRecommendationOptions,
        requirements: List<ShenzhenCreditRequirement>
    ): LiveData<DataState<ShenzhenCourseRecommendationResult>> =
        academicSource.getShenzhenCourseRecommendations(token, term, pools, options, requirements)

    override fun getShenzhenCourseAttachments(
        token: EASToken,
        courseId: String,
        taskNumber: String
    ): LiveData<DataState<List<ShenzhenCourseAttachment>>> =
        academicSource.getShenzhenCourseAttachments(token, courseId, taskNumber)

    override fun getShenzhenGradeCourses(
        token: EASToken,
        term: TermItem
    ): LiveData<DataState<List<ShenzhenGradeCourse>>> =
        academicSource.getShenzhenGradeCourses(token, term)

    override fun getShenzhenGradeAnalysis(
        token: EASToken,
        course: ShenzhenGradeCourse
    ): LiveData<DataState<ShenzhenGradeAnalysis>> =
        academicSource.getShenzhenGradeAnalysis(token, course)

    override fun getShenzhenHistoricalTeacherFailureRates(
        token: EASToken,
        referenceTerm: TermItem,
        studentType: String,
        referenceCourse: ShenzhenCourseCatalogItem,
        yearsBack: Int
    ): LiveData<DataState<ShenzhenHistoricalFailureReport>> =
        academicSource.getShenzhenHistoricalTeacherFailureRates(
            token,
            referenceTerm,
            studentType,
            referenceCourse,
            yearsBack,
        )

    override fun getShenzhenTrainingPlans(
        token: EASToken
    ): LiveData<DataState<List<ShenzhenTrainingPlan>>> =
        academicSource.getShenzhenTrainingPlans(token)

    override fun getShenzhenCreditProgress(
        token: EASToken,
        selectedTerm: TermItem?,
        includeDetails: Boolean,
        includeCourseRecords: Boolean,
        trackCoursesOnly: Boolean
    ): LiveData<DataState<ShenzhenCreditProgress>> =
        academicSource.getShenzhenCreditProgress(
            token,
            selectedTerm,
            includeDetails,
            includeCourseRecords,
            trackCoursesOnly,
        )

    override fun getShenzhenTrainingPlanCourses(
        token: EASToken,
        plan: ShenzhenTrainingPlan
    ): LiveData<DataState<ShenzhenTrainingPlanDetail>> =
        academicSource.getShenzhenTrainingPlanCourses(token, plan)

    // ================================================================ 课表入口
    override fun getStartDate(token: EASToken, term: TermItem): LiveData<DataState<Calendar>> =
        timetableSource.getStartDate(token, term)

    override fun getShenzhenCoursePlanningStartDate(
        token: EASToken,
        term: TermItem
    ): LiveData<DataState<Calendar>> =
        timetableSource.getShenzhenCoursePlanningStartDate(token, term)

    override fun getShenzhenCoursePlanningScheduleStructure(
        token: EASToken,
        term: TermItem
    ): LiveData<DataState<MutableList<TimePeriodInDay>>> =
        timetableSource.getShenzhenCoursePlanningScheduleStructure(token, term)

    override fun getSubjectsOfTerm(
        token: EASToken,
        term: TermItem
    ): LiveData<DataState<MutableList<TermSubject>>> =
        timetableSource.getSubjectsOfTerm(token, term)

    override fun getShenzhenSelectedCourses(
        token: EASToken,
        term: TermItem
    ): LiveData<DataState<List<ShenzhenCourseCatalogItem>>> =
        timetableSource.getShenzhenSelectedCourses(token, term)

    override fun getTimetableOfTerm(
        term: TermItem,
        token: EASToken
    ): LiveData<DataState<List<CourseItem>>> =
        timetableSource.getTimetableOfTerm(term, token)

    override fun getScheduleStructure(
        term: TermItem,
        isUndergraduate: Boolean?,
        token: EASToken
    ): LiveData<DataState<MutableList<TimePeriodInDay>>> =
        timetableSource.getScheduleStructure(term, isUndergraduate, token)

    override suspend fun getStartDateOnce(token: EASToken, term: TermItem): DataState<Calendar> =
        timetableSource.getStartDateOnce(token, term)

    override suspend fun getScheduleStructureOnce(
        term: TermItem,
        isUndergraduate: Boolean?,
        token: EASToken,
    ): DataState<MutableList<TimePeriodInDay>> =
        timetableSource.getScheduleStructureOnce(term, isUndergraduate, token)

    override suspend fun getSubjectsOfTermOnce(token: EASToken, term: TermItem): DataState<MutableList<TermSubject>> =
        timetableSource.getSubjectsOfTermOnce(token, term)

    override suspend fun getTimetableOfTermOnce(term: TermItem, token: EASToken): DataState<List<CourseItem>> =
        timetableSource.getTimetableOfTermOnce(term, token)

    override suspend fun getShenzhenCoursePlanningStartDateOnce(token: EASToken, term: TermItem): DataState<Calendar> =
        timetableSource.getShenzhenCoursePlanningStartDateOnce(token, term)

    override suspend fun getShenzhenCoursePlanningScheduleStructureOnce(
        token: EASToken,
        term: TermItem,
    ): DataState<MutableList<TimePeriodInDay>> =
        timetableSource.getShenzhenCoursePlanningScheduleStructureOnce(token, term)

    // ================================================================ 成绩入口
    override fun getPersonalScores(
        term: TermItem,
        token: EASToken,
        testType: EASService.TestType
    ): LiveData<DataState<List<CourseScoreItem>>> =
        academicSource.getPersonalScores(term, token, testType)

    override suspend fun getPersonalScoresOnce(
        term: TermItem,
        token: EASToken,
        testType: EASService.TestType,
    ): DataState<List<CourseScoreItem>> =
        academicSource.getPersonalScoresOnce(term, token, testType)

    override fun getPersonalScoresWithSummary(
        term: TermItem,
        token: EASToken,
        testType: EASService.TestType
    ): LiveData<DataState<ScoreQueryResult>> =
        academicSource.getPersonalScoresWithSummary(term, token, testType)

    override fun getPersonalScoresWithSummaryFlow(
        term: TermItem,
        token: EASToken,
        testType: EASService.TestType,
    ): Flow<DataState<ScoreQueryResult>> =
        academicSource.getPersonalScoresWithSummaryFlow(term, token, testType)

    // ================================================================ 教学楼列表
    // 同一次空教室查询只允许使用开始时已经存在的同账号网页会话。
    // 重新登录、切换账号或切换网页会话后，旧请求不能借用新身份重试。
    private class ClassroomRoute(token: EASToken) {
        val useWeb = ShenzhenCoreDataSourcePolicy.shouldUseWebFallback(token)
        private val hasBackup = !useWeb && token.hasShenzhenWebSession()
        private val generation = token.sessionGeneration
        private val revision = token.shenzhenWebRevision
        private val student = token.stuId
        private val username = token.username
        private val type = token.stutype

        fun canRetryOnWeb(token: EASToken) = hasBackup && token.hasShenzhenWebSession() &&
            token.sessionGeneration == generation && token.shenzhenWebRevision == revision &&
            token.stuId == student && token.username == username && token.stutype == type
    }

    override fun getTeachingBuildings(token: EASToken): LiveData<DataState<List<BuildingItem>>> {
        val route = ClassroomRoute(token)
        val result = MutableLiveData<DataState<List<BuildingItem>>>()
        Thread {
            val state = try {
                requestTeachingBuildings(token, route)
            } catch (cancelled: CancellationException) {
                // The legacy callback API still reports every Exception as a terminal failure.
                DataState(DataState.STATE.FETCH_FAILED, if (route.useWeb) cancelled.message else null)
            }
            result.postValue(state)
        }.start()
        return result
    }

    override suspend fun getTeachingBuildingsOnce(token: EASToken): DataState<List<BuildingItem>> {
        val route = ClassroomRoute(token)
        return withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            requestTeachingBuildings(token, route) { context.ensureActive() }
        }
    }

    private class ClassroomAccessFailure(val denied: Boolean) : Exception() {
        fun <T> result(): DataState<T> = if (denied) DataState(DataState.STATE.FETCH_FAILED, ShenzhenImportApi.DENIED)
        else DataState(DataState.STATE.NOT_LOGGED_IN)
    }

    private fun classroomPayload(response: Connection.Response, stage: String): JSONObject {
        val payload = JsonUtils.getJsonObject(response.body())
        val status = response.statusCode()
        val code = payload?.optInt("code", -1)
        // 诊断版只记录固定阶段、状态码和行数，不记录响应内容、日期、楼号或身份信息。
        LogUtils.d("ShenzhenRooms stage=$stage http=$status code=$code rows=${payload?.optJSONArray("content")?.length()}")
        if (ShenzhenImportApi.forbidden(response)) throw ClassroomAccessFailure(denied = true)
        if (isAuthExpiredResponse(response)) throw ClassroomAccessFailure(denied = false)
        require(status == 200)
        return requireNotNull(payload).also {
            require(!it.has("code") || it.optInt("code") == 200)
        }
    }

    private fun requestTeachingBuildings(
        token: EASToken,
        route: ClassroomRoute,
        checkCancelled: () -> Unit = {},
    ): DataState<List<BuildingItem>> {
        if (route.useWeb) return requestShenzhenWebTeachingBuildings(token, checkCancelled)
        return try {
            checkCancelled()
            val resp = authedFormPost(token, "/app/commapp/queryjxllist")
            checkCancelled()
            val content = requireNotNull(classroomPayload(resp, "buildings").optJSONArray("content"))
            val buildings = mutableListOf<BuildingItem>()
            for (i in 0 until content.length()) {
                val item = content.optJSONObject(i) ?: continue
                val building = BuildingItem()
                building.name = item.optString("MC")
                building.id = item.optString("DM")
                buildings.add(building)
            }
            DataState(buildings)
        } catch (access: ClassroomAccessFailure) {
            checkCancelled()
            if (route.canRetryOnWeb(token)) requestShenzhenWebTeachingBuildings(token, checkCancelled)
            else access.result()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DataState(DataState.STATE.FETCH_FAILED)
        }
    }

    private fun requestShenzhenWebTeachingBuildings(
        token: EASToken,
        checkCancelled: () -> Unit,
    ): DataState<List<BuildingItem>> = try {
        initializeShenzhenWebClassroomContext(token, checkCancelled)
        checkCancelled()
        val response = jwFormPost(token, "/pksd/queryjxlList", refererPath = "/cdkb/querycdzy")
        checkCancelled()
        if (isJwAuthenticationExpired(response)) {
            DataState(DataState.STATE.NOT_LOGGED_IN, "深圳 Web 会话已失效")
        } else {
            val buildings = ShenzhenWebAcademicParser.parseBuildings(response.body())
            if (response.statusCode() != 200 || buildings == null) {
                DataState(DataState.STATE.FETCH_FAILED, "教学楼列表解析失败")
            } else {
                DataState(buildings, DataState.STATE.SUCCESS)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        DataState(DataState.STATE.FETCH_FAILED, error.message)
    }

    private fun initializeShenzhenWebClassroomContext(
        token: EASToken,
        checkCancelled: () -> Unit = {},
    ) {
        listOf("/pksd/queryxiaoquList", "/pksd/querycdlbList", "/kbfbsz/querydqxnxq").forEach { path ->
            checkCancelled()
            val response = jwFormPost(token, path, refererPath = "/cdkb/querycdzy")
            checkCancelled()
            if (isJwAuthenticationExpired(response)) return
        }
    }

    // ================================================================ 空教室查询（按天）
    override fun queryEmptyClassroom(
        token: EASToken,
        term: TermItem,
        building: BuildingItem,
        weeks: List<String>
    ): LiveData<DataState<List<ClassroomItem>>> {
        val route = ClassroomRoute(token)
        val snapshot = EmptyClassroomQuerySnapshot(term, building, weeks)
        val result = MutableLiveData<DataState<List<ClassroomItem>>>()
        Thread {
            result.postValue(requestEmptyClassroom(token, snapshot.term, snapshot.building, snapshot.weeks, route))
        }.start()
        return result
    }

    override suspend fun queryEmptyClassroomOnce(
        token: EASToken,
        term: TermItem,
        building: BuildingItem,
        weeks: List<String>,
    ): DataState<List<ClassroomItem>> {
        val route = ClassroomRoute(token)
        val snapshot = EmptyClassroomQuerySnapshot(term, building, weeks)
        return withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            val result = requestEmptyClassroom(
                token, snapshot.term, snapshot.building, snapshot.weeks, route,
            ) { context.ensureActive() }
            context.ensureActive()
            result
        }
    }

    private fun requestEmptyClassroom(
        token: EASToken,
        term: TermItem,
        building: BuildingItem,
        weeks: List<String>,
        route: ClassroomRoute,
        checkCancelled: (() -> Unit)? = null,
    ): DataState<List<ClassroomItem>> {
        if (route.useWeb) return requestShenzhenWebEmptyClassroom(token, term, building, weeks, checkCancelled)
        val resMap = linkedMapOf<String, ClassroomItem>()
        return try {
            checkCancelled?.invoke()
            val week = (weeks.firstOrNull()?.trim() ?: "").ifBlank { "1" }
            val dates = resolveWeekDates(token, term, week, checkCancelled)
            checkCancelled?.invoke()
            if (dates.isEmpty()) {
                throw IllegalStateException("未获取到 ${term.name} 第${week}周的日期")
            }
            val datePairs = dates.mapIndexed { index, date -> index + 1 to date }

            for ((dow, date) in datePairs) {
                checkCancelled?.invoke()
                val resp = authedFormPost(
                    token, "/app/kbrcbyapp/querycdzyxx",
                    mapOf("nyr" to date, "jxl" to building.id)
                )
                checkCancelled?.invoke()
                val content = requireNotNull(classroomPayload(resp, "daily").optJSONArray("content"))
                for (i in 0 until content.length()) {
                    val item = content.optJSONObject(i) ?: continue
                    val name = item.optString("CDMC").trim()
                    if (name.isBlank()) continue
                    val classroom = resMap.getOrPut(name) {
                        ClassroomItem().apply {
                            this.name = name
                            this.id = name
                        }
                    }
                    for (dj in 1..6) {
                        val v = item.optString("DJ$dj", "0").trim()
                        if (v.isEmpty() || v == "0") continue
                        val start = (dj - 1) * 2 + 1
                        val end = start + 1
                        for (period in start..end) {
                            val scheduleJson = JSONObject()
                            scheduleJson.put("XQJ", dow)
                            scheduleJson.put("XJ", period)
                            scheduleJson.put("PKBJ", "占用")
                            classroom.scheduleList.add(scheduleJson)
                        }
                    }
                }
                checkCancelled?.invoke()
            }
            checkCancelled?.invoke()
            DataState(resMap.values.toList())
        } catch (access: ClassroomAccessFailure) {
            checkCancelled?.invoke()
            // 某一天失败时丢弃所有已读的日数据，网页必须重新给出整周结果。
            if (route.canRetryOnWeb(token)) {
                requestShenzhenWebEmptyClassroom(token, term, building, weeks, checkCancelled)
            } else access.result()
        } catch (error: Exception) {
            if (checkCancelled != null) {
                checkCancelled()
                if (error is CancellationException) throw error
            }
            LogUtils.d("ShenzhenRooms failure=${error.javaClass.simpleName}")
            DataState(DataState.STATE.FETCH_FAILED)
        }
    }

    private fun requestShenzhenWebEmptyClassroom(
        token: EASToken,
        term: TermItem,
        building: BuildingItem,
        weeks: List<String>,
        checkCancelled: (() -> Unit)?,
    ): DataState<List<ClassroomItem>> = try {
        checkCancelled?.invoke()
        val week = weeks.firstOrNull()?.toIntOrNull()?.coerceIn(1, 34) ?: 1
        val weekMask = buildString(34) {
            repeat(34) { index -> append(if (index == week - 1) '1' else '0') }
        }
        val form = linkedMapOf(
            "pxn" to term.yearCode,
            "pxq" to term.termCode,
            "dmmc" to "",
            "xiaoqu" to "",
            "jxl" to building.id,
            "cdlb" to "",
            "zc" to weekMask,
            "wpksfxs" to "0",
            "qsjsz" to "16",
            "kjs" to "0",
            "xsbkycd" to "0",
            "zws" to "",
            "lc" to ""
        )
        checkCancelled?.invoke()
        val leftResponse = jwFormPost(
            token,
            "/cdkb/querycdzyleftzhou?sf_request_type=ajax",
            form + mapOf("pageNum" to "1", "pageSize" to "500"),
            "/cdkb/querycdzy"
        )
        checkCancelled?.invoke()
        if (isJwAuthenticationExpired(leftResponse)) {
            DataState(DataState.STATE.NOT_LOGGED_IN, "深圳 Web 会话已失效")
        } else {
            checkCancelled?.invoke()
            val rightResponse = jwFormPost(
                token,
                "/cdkb/querycdzyrightzhou?sf_request_type=ajax",
                form,
                "/cdkb/querycdzy"
            )
            checkCancelled?.invoke()
            if (isJwAuthenticationExpired(rightResponse)) {
                DataState(DataState.STATE.NOT_LOGGED_IN, "深圳 Web 会话已失效")
            } else {
                val classrooms = ShenzhenWebAcademicParser.parseClassrooms(
                    leftResponse.body(),
                    rightResponse.body()
                )
                checkCancelled?.invoke()
                if (leftResponse.statusCode() != 200 || rightResponse.statusCode() != 200 || classrooms == null) {
                    DataState(DataState.STATE.FETCH_FAILED, "空教室数据解析失败")
                } else {
                    DataState(classrooms, DataState.STATE.SUCCESS)
                }
            }
        }
    } catch (error: Exception) {
        if (checkCancelled != null) {
            checkCancelled()
            if (error is CancellationException) throw error
        }
        DataState(DataState.STATE.FETCH_FAILED, error.message)
    }

    private fun resolveWeekDates(
        token: EASToken,
        term: TermItem,
        week: String,
        checkCancelled: (() -> Unit)?,
    ): List<String> {
        val matrixDates = try {
            checkCancelled?.invoke()
            val kbBody = """{"xn":"${term.yearCode}","xq":"${term.termCode}","zc":"$week","type":"json"}"""
            val kbResp = jsonPost(token, "/app/Kbcx/query", kbBody)
            checkCancelled?.invoke()
            val contentArr = classroomPayload(kbResp, "matrix").optJSONArray("content")
            val dates = mutableListOf<String>()
            for (i in 0 until (contentArr?.length() ?: 0)) {
                val obj = contentArr?.optJSONObject(i) ?: continue
                val rqList = obj.optJSONArray("rqList") ?: continue
                for (j in 0 until rqList.length()) {
                    val rq = rqList.optJSONObject(j)?.optString("RQ")?.trim().orEmpty()
                    if (rq.isNotBlank()) dates.add(rq)
                }
                if (dates.isNotEmpty()) break
            }
            checkCancelled?.invoke()
            dates
        } catch (access: ClassroomAccessFailure) {
            // 已明确拒绝或过期时不再轮询学期总览。
            throw access
        } catch (error: Exception) {
            // Legacy callbacks may throw CE here and still fall back; only the suspend entry propagates it.
            if (checkCancelled != null) {
                checkCancelled()
                if (error is CancellationException) throw error
            }
            emptyList()
        }
        checkCancelled?.invoke()
        if (matrixDates.isNotEmpty()) {
            // rqList 在部分周只返回一个或少数日期，不能把数组下标直接当星期。
            // 请求本身已经限定了目标周，因此从其中任一日期恢复该周完整 7 天即可。
            return ShenzhenAcademicWeekResolver.resolveQueryDates(
                matrixDates = matrixDates,
                overviewTermDates = emptyList(),
                requestedWeek = week.toIntOrNull() ?: 1
            )
        }

        val targetWeek = week.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val key = EasQueryScope.termCacheOwnerKey(token)?.let {
            OverviewKey(it, token.sessionGeneration, token.stutype, term.id, EasTermKey.of(term))
        }
        val termDates = key?.let { overviewTermDatesCache[it] }
            ?: fetchOverviewTermDates(token, term, checkCancelled).also { dates ->
                checkCancelled?.invoke()
                if (key != null && dates.isNotEmpty()) overviewTermDatesCache[key] = dates
            }
        checkCancelled?.invoke()
        return ShenzhenAcademicWeekResolver.resolveQueryDates(
            matrixDates = emptyList(),
            overviewTermDates = termDates,
            requestedWeek = targetWeek
        )
    }

    /**
     * 周课表矩阵在尚无个人课程时可能不给 rqList。总览接口按日期查询且返回 XN/XQ，
     * 因而可用于定位该学期真正的第一周；这里只在矩阵日期缺失时调用。
     */
    private fun fetchOverviewTermDates(
        token: EASToken,
        term: TermItem,
        checkCancelled: (() -> Unit)?,
    ): List<String> {
        val dates = linkedSetOf<String>()
        var stagnantCount = 0
        val anchor = ShenzhenAcademicWeekResolver.approximateAnchor(term)
        for (weekOffset in 0 until 26) {
            checkCancelled?.invoke()
            val queryDate = anchor.plusWeeks(weekOffset.toLong()).toString()
            val response = authedFormPost(
                token,
                "/app/kbrcbyapp/querykbrczong",
                mapOf("nyr" to queryDate)
            )
            checkCancelled?.invoke()
            val content = classroomPayload(response, "overview").optJSONArray("content")
            val sizeBefore = dates.size
            for (index in 0 until (content?.length() ?: 0)) {
                val row = content?.optJSONObject(index) ?: continue
                if (row.optString("XN").trim() != term.yearCode) continue
                if (row.optString("XQ").trim() != term.termCode) continue
                val date = row.optString("RQ").trim()
                if (date.isNotEmpty()) dates.add(date)
            }
            checkCancelled?.invoke()
            stagnantCount = if (dates.size == sizeBefore) stagnantCount + 1 else 0
            if (dates.isNotEmpty() && stagnantCount >= 4) break
        }
        checkCancelled?.invoke()
        return dates.sorted()
    }


    // ================================================================ 考试信息（深圳校区新接口）
    override fun getExamItems(token: EASToken, term: TermItem?): LiveData<DataState<List<ExamItem>>> {
        val useWebSession = ShenzhenCoreDataSourcePolicy.shouldUseWebFallback(token)
        val result = MutableLiveData<DataState<List<ExamItem>>>()
        Thread {
            val state = try {
                requestExamItems(token, term, useWebSession)
            } catch (cancelled: CancellationException) {
                DataState(DataState.STATE.FETCH_FAILED, if (useWebSession) cancelled.message else cancelled.message ?: "查询考试失败")
            }
            result.postValue(state)
        }.start()
        return result
    }

    override suspend fun getExamItemsOnce(token: EASToken, term: TermItem?): DataState<List<ExamItem>> {
        val useWebSession = ShenzhenCoreDataSourcePolicy.shouldUseWebFallback(token)
        return withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            requestExamItems(token, term, useWebSession) { context.ensureActive() }
        }
    }

    private fun requestExamItems(
        token: EASToken,
        term: TermItem?,
        useWebSession: Boolean,
        checkCancelled: () -> Unit = {},
    ): DataState<List<ExamItem>> {
        if (useWebSession) return requestShenzhenWebExamItems(token, term, checkCancelled)
        val apiResult = requestShenzhenApiExamItems(token, term, checkCancelled)
        val denied = apiResult.state == DataState.STATE.NOT_AVAILABLE
        if ((apiResult.state == DataState.STATE.NOT_LOGGED_IN || denied) && token.hasShenzhenWebSession()) {
            checkCancelled()
            return requestShenzhenWebExamItems(token, term, checkCancelled)
        }
        return if (denied) DataState(DataState.STATE.FETCH_FAILED, apiResult.message) else apiResult
    }

    private fun requestShenzhenApiExamItems(
        token: EASToken,
        term: TermItem?,
        checkCancelled: () -> Unit,
    ): DataState<List<ExamItem>> {
        try {
            checkCancelled()
            LogUtils.d("getExamItems: term=${term?.name}, yearCode=${term?.yearCode}, termCode=${term?.termCode}, campus=${token.campus}")

            // 使用传入的学期参数，如果没有则使用当前学期
            val xn = term?.yearCode ?: run {
                val currentYear = Calendar.getInstance().get(Calendar.YEAR)
                val nextYear = currentYear + 1
                "$currentYear-$nextYear"
            }
            val xq = term?.termCode ?: "2" // 默认查询第2学期

            // 构建请求体
            val requestBody = org.json.JSONObject().apply {
                put("type", "json")
                put("xn", xn)
                put("xq", xq)
                put("kssjddm", "")
                put("kcdmorkcmc", "")
                put("pageNum", 1)
                put("pageSize", 20)
            }.toString()

            // Keep the exam host override isolated for contract tests, but share API
            // renewal and cookie rotation with the timetable and score requests.
            val examHost = examApiHostOverride?.trimEnd('/') ?: hostName.removeSuffix("/incoSpringBoot")
            val response = apiPost(
                token, "/incoSpringBoot/app/kscx/queryKsxxByXs",
                apiBase = examHost,
                // Only the exam endpoint historically omits both headers without a bearer.
                omitMissingAuth = true,
                checkCancelled = checkCancelled,
            ) { request ->
                request.header("Content-Type", "application/json").requestBody(requestBody)
            }

            LogUtils.d("getExamItems: HTTP ${response.statusCode()}, body length=${response.body().length}")

            if (ShenzhenImportApi.forbidden(response)) {
                return DataState(DataState.STATE.NOT_AVAILABLE, ShenzhenImportApi.DENIED)
            }
            if (isAuthExpiredResponse(response)) {
                return DataState(DataState.STATE.NOT_LOGGED_IN, "深圳教务会话已失效")
            }

            if (response.statusCode() == 200) {
                val responseBody = response.body()
                val jsonResponse = org.json.JSONObject(responseBody)

                LogUtils.d("getExamItems: API code=${jsonResponse.optInt("code")}")

                if (jsonResponse.optInt("code") == 200) {
                    val content = jsonResponse.optJSONObject("content")
                    val examList = mutableListOf<ExamItem>()

                    if (content != null) {
                        LogUtils.d("getExamItems: total=${content.optInt("total")}, pageSize=${content.optInt("pageSize")}")
                    }

                    content?.optJSONArray("list")?.let { list ->
                        for (i in 0 until list.length()) {
                            try {
                                val examObj = list.getJSONObject(i)
                                val examItem = ExamItem().apply {
                                    courseName = examObj.optString("KCMC")
                                    examDate = examObj.optString("KSRQ")
                                    examTime = examObj.optString("KSJTSJ")
                                    examType = examObj.optString("KSSJDMC")
                                    examLocation = "${examObj.optString("JXLMC")} ${examObj.optString("JXCDMC")}"
                                    termName = examObj.optString("XNXQMC")
                                    campusName = examObj.optString("XIAOQUBMC")
                                    termId = if (term != null) {
                                        "${term.yearCode}-${term.termCode}"
                                    } else {
                                        "$xn-$xq"
                                    }
                                }
                                examList.add(examItem)
                            } catch (e: Exception) {
                                LogUtils.e("getExamItems: parse failed at item $i", e)
                            }
                        }
                    }

                    LogUtils.d("getExamItems: count=${examList.size}")
                    return DataState(examList, DataState.STATE.SUCCESS)
                } else {
                    val errorMsg = jsonResponse.optString("msg", "查询失败")
                    LogUtils.e("getExamItems: API error, code=${jsonResponse.optInt("code")}, msg=$errorMsg")
                    return DataState(DataState.STATE.FETCH_FAILED, errorMsg)
                }
            } else {
                LogUtils.e("getExamItems: HTTP ${response.statusCode()}")
                return DataState(DataState.STATE.FETCH_FAILED, "网络请求失败 HTTP ${response.statusCode()}")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            LogUtils.e("getExamItems: ${e.javaClass.simpleName} ${e.message}", e)
            return DataState(DataState.STATE.FETCH_FAILED, e.message ?: "查询考试失败")
        }
    }

    private fun requestShenzhenWebExamItems(
        token: EASToken,
        term: TermItem?,
        checkCancelled: () -> Unit,
    ): DataState<List<ExamItem>> {
        checkCancelled()
        if (term == null) {
            return DataState(DataState.STATE.FETCH_FAILED, "请选择学期后再查询考试安排")
        }
        try {
            val response = jwFormPost(
                token,
                "/kscxtj/queryXsksByxhList",
                mapOf(
                    "pxn" to term.yearCode,
                    "pxq" to term.termCode,
                    "pageNum" to "1",
                    "pageSize" to "500"
                ),
                "/kscxtj/queryXsksByxh"
            )
            checkCancelled()
            if (isJwAuthenticationExpired(response)) {
                return DataState(DataState.STATE.NOT_LOGGED_IN, "深圳 Web 会话已失效")
            }
            val exams = ShenzhenWebAcademicParser.parseExams(response.body(), term)
            if (response.statusCode() != 200 || exams == null) {
                return DataState(DataState.STATE.FETCH_FAILED, "考试数据解析失败")
            } else {
                return DataState(exams, DataState.STATE.SUCCESS)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return DataState(DataState.STATE.FETCH_FAILED, error.message)
        }
    }

    override fun getSafePersonalInfo(token: EASToken): LiveData<DataState<EASToken>> {
        // API login already supplies the account identity. Do not make an expired optional Web
        // session part of API login validation or account restoration.
        if (!ShenzhenCoreDataSourcePolicy.shouldUseWebFallback(token)) {
            return MutableLiveData(DataState(token, DataState.STATE.SUCCESS))
        }
        val result = MutableLiveData<DataState<EASToken>>()
        Thread {
            val enriched = fetchShenzhenWebPersonalInfo(token)
            if (enriched == null) {
                result.postValue(DataState(DataState.STATE.NOT_LOGGED_IN, "深圳 Web 会话已失效"))
            } else {
                result.postValue(DataState(enriched, DataState.STATE.SUCCESS))
            }
        }.start()
        return result
    }

    private fun checkWebLogin(token: EASToken): DataState<Pair<Boolean, EASToken>> {
        var expired = false
        val user = fetchShenzhenWebPersonalInfo(token, onExpired = { expired = true })
        return when {
            user != null -> DataState(true to user)
            expired -> DataState(false to token)
            else -> DataState(DataState.STATE.FETCH_FAILED)
        }
    }

    private fun fetchShenzhenWebPersonalInfo(
        token: EASToken,
        newLogin: Boolean = false,
        onExpired: () -> Unit = {},
    ): EASToken? {
        return try {
            var response = jwFormPost(token, "/user/me")
            var fellBackToDirect = false
            // 旧 token 的 webBaseUrl 仍是代理域时 /user/me 会打到回源 502 的 aTrust 代理；
            // 这里直连复核，但只有在学号与身份都校验通过后才把 webBaseUrl 落成直连。
            if (token.webBaseUrl?.trimEnd('/')?.equals(jwProxyHostName, ignoreCase = true) == true &&
                shouldRetryShenzhenUserMeDirect(!isUnusableJwResponse(response))
            ) {
                val direct = executeJwFormAt(
                    token, jwDirectHostName, "/user/me", emptyMap(), "/authentication/main"
                )
                if (!isUnusableJwResponse(direct)) {
                    response = direct
                    fellBackToDirect = true
                }
            }
            if (isJwAuthenticationExpired(response)) {
                onExpired()
                return null
            }
            if (response.statusCode() != 200) return null
            val payload = JsonUtils.getJsonObject(response.body()) ?: return null
            val studentId = sequenceOf("yhdm", "xh", "XH", "username")
                .mapNotNull { key -> when (val value = payload.opt(key)) {
                    is String, is Number -> value.toString().trim()
                    else -> null
                } }
                .firstOrNull { it.isNotEmpty() && !it.equals("null", true) && it != "value" }
                ?: return null
            if (!token.stuId.isNullOrBlank() && token.stuId != studentId) return null
            val name = payload.optString("xm", "").trim()

            token.campus = EASToken.Campus.SHENZHEN
            token.username = studentId
            token.stuId = studentId
            token.name = name.takeIf { it.isNotBlank() } ?: token.name
            token.id = payload.optString("id", "").trim().takeIf { it.isNotBlank() } ?: token.id
            token.school = payload.optString("bmmc", "").trim().takeIf { it.isNotBlank() } ?: token.school
            token.phone = payload.optString("lxdh", "").trim().takeIf { it.isNotBlank() } ?: token.phone
            shenzhenStudentType(payload)?.let { token.stutype = it }
            if (fellBackToDirect) token.webBaseUrl = jwDirectHostName
            if (!newLogin) onTokenRefreshed?.invoke(token)
            token
        } catch (error: Exception) {
            LogUtils.e("fetchShenzhenWebPersonalInfo: failed, error=${error.message}", error)
            null
        }
    }

    // ================================================================ 课程名合成（iOS 策略移植）
}
