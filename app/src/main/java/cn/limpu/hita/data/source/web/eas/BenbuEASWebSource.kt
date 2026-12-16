package cn.limpu.hita.data.source.web.eas

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import com.limpu.component.data.DataState
import cn.limpu.hita.utils.LogUtils
import cn.limpu.hita.utils.AppConstants
import cn.limpu.hita.data.model.eas.*
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.TimeInDay
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.data.source.web.service.EASService
import cn.limpu.hita.data.model.classroom.BuildingItem
import cn.limpu.hita.data.model.classroom.ClassroomItem
import org.json.JSONObject
import org.jsoup.Connection
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.time.LocalDate
import java.util.*
import java.util.concurrent.Executors

class BenbuEASWebSource internal constructor(
    private val teachingBuildingsHostOverride: String?,
    onCookiesUpdated: ((EASToken) -> Unit)?,
    private val examHostOverride: String? = null,
    private val classroomHostOverride: String? = null,
    private val termsHostOverride: String? = null,
    private val graduateTermsHostOverride: String? = null,
    private val timetableHostOverride: String? = null,
    private val experimentHostOverride: String? = null,
    private val electronicExperimentHostOverride: String? = null,
    private val graduateTimetableHostOverride: String? = null,
    private val graduateBridgeHostOverride: String? = null,
    private val loginHostOverride: String? = null,
) : AbstractEASWebSource(onCookiesUpdated) {
    constructor(onCookiesUpdated: ((EASToken) -> Unit)? = null) : this(null, onCookiesUpdated)

    override val hostName = "http://jwts-hit-edu-cn.vpn.hit.edu.cn:1080"
    override val teachingBuildingsHostName: String
        get() = teachingBuildingsHostOverride?.trimEnd('/') ?: hostName
    override val termsHostName: String
        get() = termsHostOverride?.trimEnd('/') ?: hostName
    override val timetableHostName: String get() = timetableHostOverride?.trimEnd('/') ?: hostName
    override val campusDisplayName: String = "本部"

    override fun getGraduateTermsOrNull(
        token: EASToken,
        isGraduate: Boolean,
        checkCancelled: (() -> Unit)?,
    ): List<TermItem>? = if (isGraduate) getGraduateTerms(token, checkCancelled) else null

    override fun loadCoursesForSchedule(term: TermItem, token: EASToken, account: TimetableCourseAccount, checkCancelled: () -> Unit): List<CourseItem> =
        getCachedOrFetchCourses(term, token, account, checkCancelled)


    // 2026-10 学校把零信任网关的应用域名从 ivpn.hit.edu.cn 换成了 vpn.hit.edu.cn，别名与端口不变
    private val experimentHostName = "http://sjjx-hit-edu-cn.vpn.hit.edu.cn:1080"
    private val electronicExpHostName = "http://eelabinfo-hit-edu-cn.vpn.hit.edu.cn:1080"
    private val graduateHostName = "http://yjsgl-hit-edu-cn.vpn.hit.edu.cn:1080"
    private val graduateCourseHostName = "http://gcourse-hit-edu-cn.vpn.hit.edu.cn:1080"

    // Cache to avoid double-fetching in import flow (getScheduleStructure + getTimetableOfTerm)
    private data class CourseCacheKey(val term: String, val current: Boolean, val account: TimetableCourseAccount)
    private data class CourseCacheEntry(val key: CourseCacheKey, val courses: List<CourseItem>)
    private val courseCacheLock = Any()
    private var courseCache: CourseCacheEntry? = null

    override fun login(
        username: String,
        password: String,
        code: String?
    ): LiveData<DataState<EASToken>> {
        val result = MutableLiveData<DataState<EASToken>>()

        executor.execute {
            try {
                val cookiesMap = parseCookiesFromJson(username)

                if (cookiesMap.isEmpty()) {
                    LogUtils.e("login: cookies EMPTY")
                    result.postValue(DataState(DataState.STATE.FETCH_FAILED, "cookies 为空"))
                    return@execute
                }

                val isGraduate = password == "graduate"
                val requiredCookies = if (isGraduate) listOf("JSESSIONID", "sdp_user_token") else listOf("JSESSIONID", "HIT")
                val missingCookies = requiredCookies.filter { cookiesMap[it].isNullOrBlank() }
                if (missingCookies.isNotEmpty()) {
                    LogUtils.e("login: missing required cookies: $missingCookies")
                    result.postValue(DataState(DataState.STATE.FETCH_FAILED, "缺少必需的cookies: $missingCookies"))
                    return@execute
                }

                val url = if (isGraduate) "$graduateHostName/yjsgl/common/getXsJbxx?sf_request_type=ajax"
                    else "${loginHostOverride?.trimEnd('/') ?: hostName}/kjscx/queryJxlListBySjid?sf_request_type=ajax"

                val response = Jsoup.connect(url)
                    .cookies(cookiesMap)
                    .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15")
                    .header("Accept", "application/json, text/javascript, */*; q=0.01")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    .apply { if (!isGraduate) data("id", "1") }
                    .timeout(timeout)
                    .ignoreContentType(true)
                    .ignoreHttpErrors(true)
                    .method(Connection.Method.POST)
                    .execute()

                val graduateLoginValid = !isGraduate || runCatching {
                    JSONObject(response.body()).optBoolean("isSuccess", false)
                }.getOrDefault(false)
                // A CAS/VPN login page may also return HTTP 200 after redirects.
                // Do not persist stale cookies as a successful undergraduate login.
                val undergraduateLoginValid = isGraduate || (
                    !isAuthExpiredResponse(response, response.body()) && runCatching {
                        // This probe returns a JSON building array, including [] for an empty list.
                        // A maintenance page or a JSON error with HTTP 200 is not proof of login.
                        val buildings = org.json.JSONArray(response.body())
                        (0 until buildings.length()).all { buildings.optJSONObject(it) != null }
                    }.getOrDefault(false)
                )
                if (response.statusCode() == 200 && graduateLoginValid && undergraduateLoginValid) {
                    val token = EASToken().apply {
                        cookies.putAll(cookiesMap)
                        cookies.putAll(response.cookies())
                        campus = EASToken.Campus.BENBU
                        stutype = if (isGraduate) EASToken.TYPE.GRAD else EASToken.TYPE.UNDERGRAD
                        if (isGraduate) {
                            val data = runCatching { JSONObject(response.body()).optJSONObject("module")?.optJSONObject("data") }.getOrNull()
                            val profileUsername = data?.optString("XH")?.takeIf { it.isNotBlank() }
                            this.username = profileUsername
                            name = data?.optString("XM")?.takeIf { !it.isNullOrBlank() }
                            stuId = profileUsername
                        }
                        this.username = this.username ?: extractLoginIdentity(cookiesMap)
                        this.password = password.ifBlank { username }
                    }
                    LogUtils.success("login: Benbu login ok")
                    result.postValue(DataState(token, DataState.STATE.SUCCESS))
                } else {
                    LogUtils.e("login: Benbu login failed, status=${response.statusCode()}")
                    result.postValue(DataState(DataState.STATE.FETCH_FAILED, "登录验证失败 HTTP ${response.statusCode()}"))
                }
            } catch (e: Exception) {
                LogUtils.e("login: Benbu login exception", e)
                result.postValue(DataState(DataState.STATE.FETCH_FAILED, e.message ?: "登录失败"))
            }
        }

        return result
    }


    override fun loginCheck(token: EASToken): LiveData<DataState<Pair<Boolean, EASToken>>> {
        val result = MutableLiveData<DataState<Pair<Boolean, EASToken>>>()
        result.value = DataState(DataState.STATE.NOTHING)
        executor.execute {
            try {
                if (token.campus == EASToken.Campus.BENBU && token.stutype == EASToken.TYPE.GRAD) {
                    val response = Jsoup.connect("$graduateHostName/yjsgl/common/getXsJbxx?sf_request_type=ajax")
                        .cookies(token.cookies).header("Accept", "application/json, text/plain, */*")
                        .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                        .header("X-Requested-With", "XMLHttpRequest").timeout(timeout)
                        .ignoreContentType(true).ignoreHttpErrors(true).method(Connection.Method.POST).execute()
                    val valid = response.statusCode() == 200 && runCatching {
                        JSONObject(response.body()).optBoolean("isSuccess", false)
                    }.getOrDefault(false)
                    if (!valid && !isAuthExpiredResponse(response, response.body())) {
                        result.postValue(DataState(DataState.STATE.FETCH_FAILED))
                        return@execute
                    }
                    if (valid) onCookiesUpdated?.invoke(token)
                    result.postValue(DataState(Pair(valid, token), DataState.STATE.SUCCESS))
                    return@execute
                }
                val response = Jsoup.connect("${loginHostOverride?.trimEnd('/') ?: hostName}/xswhxx/queryXswhxx")
                    .cookies(token.cookies)
                    .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .timeout(timeout)
                    .ignoreContentType(true)
                    .ignoreHttpErrors(true)
                    .method(Connection.Method.GET)
                    .execute()
                val expired = isAuthExpiredResponse(response, response.body())
                if (!expired && (response.statusCode() != 200 || response.body().isBlank())) {
                    result.postValue(DataState(DataState.STATE.FETCH_FAILED))
                    return@execute
                }
                val valid = !expired
                if (valid) {
                    token.cookies.putAll(response.cookies())
                    onCookiesUpdated?.invoke(token)
                }
                LogUtils.d("loginCheck: valid=$valid status=${response.statusCode()}")
                result.postValue(DataState(Pair(valid, token), DataState.STATE.SUCCESS))
            } catch (e: Exception) {
                LogUtils.w("loginCheck: exception, message=${e.message}")
                result.postValue(DataState(DataState.STATE.FETCH_FAILED, e.message))
            }
        }
        return result
    }


    private fun getCachedOrFetchCourses(term: TermItem, token: EASToken, account: TimetableCourseAccount, checkCancelled: () -> Unit = {}): List<CourseItem> {
        checkCancelled()
        val key = CourseCacheKey(term.getCode(), term.isCurrent, account)
        synchronized(courseCacheLock) {
            checkCancelled()
            courseCache?.takeIf { it.key == key }?.let {
                courseCache = null
                return it.courses
            }
        }
        val courses = getTimetableOfTermSync(term, token, account, checkCancelled)
        synchronized(courseCacheLock) {
            checkCancelled()
            courseCache = CourseCacheEntry(key, courses)
        }
        return courses
    }

    override fun getTimetableOfTerm(term: TermItem, token: EASToken): LiveData<DataState<List<CourseItem>>> =
        legacyTimetableQuery(DataState.STATE.NOTHING) { getTimetableOfTermOnce(term, token) }

    override suspend fun getTimetableOfTermOnce(term: TermItem, token: EASToken): DataState<List<CourseItem>> {
        val selected = term.timetableQueryCopy()
        val account = captureTimetableAccount(token)
        return withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            try {
                val courses = getCachedOrFetchCourses(selected, token, account) { context.ensureActive() }
                synchronized(courseCacheLock) {
                    if (courseCache?.courses === courses) courseCache = null
                }
                context.ensureActive()
                DataState(courses)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (expired: EastSessionExpiredException) {
                context.ensureActive()
                DataState(DataState.STATE.NOT_LOGGED_IN, expired.message)
            } catch (error: Exception) {
                context.ensureActive()
                DataState(DataState.STATE.FETCH_FAILED, error.message)
            }
        }
    }

    override fun getTeachingBuildings(token: EASToken): LiveData<DataState<List<BuildingItem>>> {
        val result = MutableLiveData<DataState<List<BuildingItem>>>()
        result.value = DataState(DataState.STATE.NOTHING)
        executor.execute {
            val state = try {
                requestTeachingBuildings(token)
            } catch (cancelled: CancellationException) {
                DataState(DataState.STATE.FETCH_FAILED, cancelled.message)
            }
            result.postValue(state)
        }
        return result
    }

    override suspend fun getTeachingBuildingsOnce(token: EASToken): DataState<List<BuildingItem>> =
        withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            requestTeachingBuildings(token) { context.ensureActive() }
        }

    private fun requestTeachingBuildings(
        token: EASToken,
        checkCancelled: () -> Unit = {},
    ): DataState<List<BuildingItem>> = try {
        val buildings = mutableListOf<BuildingItem>()
        checkCancelled()
        buildings.addAll(queryBuildingsByCampusId(token, "1"))
        checkCancelled()
        buildings.addAll(queryBuildingsByCampusId(token, "2"))
        checkCancelled()
        DataState(buildings)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        DataState(DataState.STATE.FETCH_FAILED, error.message)
    }

    protected override fun parseTermsFromDoc(doc: Document, selectName: String): List<TermItem> {
        return BenbuTermParser.parseTerms(doc, selectName)
    }

    protected override fun mergeTerms(primary: List<TermItem>, secondary: List<TermItem>): MutableList<TermItem> {
        return BenbuTermParser.mergeTerms(primary, secondary)
    }


    private fun getTimetableOfTermSync(term: TermItem, token: EASToken, account: TimetableCourseAccount, checkCancelled: () -> Unit = {}): List<CourseItem> {
        checkCancelled()
        if (account.type == EASToken.TYPE.GRAD) {
            return getGraduateTimetable(term, token, account.studentId ?: account.username, checkCancelled)
        }
        // 查询普通课程
        val regularCourses = getRegularCourses(term, token, checkCancelled)

        // 查询实验课程
        val experimentCourses = try {
            getExperimentCourses(term, token, checkCancelled)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            checkCancelled()
            LogUtils.w("getTimetableOfTermSync: failed to fetch experiment courses, message=${e.message}")
            emptyList()
        }

        // 查询电子实验中心课程
        val electronicExperimentCourses = try {
            getElectronicExperimentCourses(term, token, account.experimentToken, checkCancelled)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            checkCancelled()
            LogUtils.w("getTimetableOfTermSync: failed to fetch electronic experiment courses, message=${e.message}")
            emptyList()
        }

        checkCancelled()
        // 合并所有课程
        val allCourses = regularCourses + experimentCourses + electronicExperimentCourses
        val mergedCourses = mergeAdjacentCourses(allCourses, scheduleFor(account.type))

        LogUtils.d(
            "getTimetableOfTermSync: term=${term.getCode()} " +
            "regular=${regularCourses.size} " +
            "experiment=${experimentCourses.size} " +
            "electronicExp=${electronicExperimentCourses.size} " +
            "merged=${mergedCourses.size}"
        )

        return mergedCourses
    }

    private fun getGraduateTerms(token: EASToken, checkCancelled: (() -> Unit)? = null): List<TermItem> {
        checkCancelled?.invoke()
        val termsGraduateHost = graduateTermsHostOverride?.trimEnd('/') ?: graduateHostName
        val response = Jsoup.connect("$termsGraduateHost/yjsgl/common/getSemester")
            .cookies(token.cookies)
            .header("Accept", "application/json, text/plain, */*")
            .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            .header("X-Requested-With", "XMLHttpRequest")
            .timeout(timeout).ignoreContentType(true).ignoreHttpErrors(true)
            .method(Connection.Method.POST).execute()
        checkCancelled?.invoke()
        if (response.statusCode() !in 200..299) throw IllegalStateException("HTTP ${response.statusCode()}")
        val terms = BenbuGraduateScheduleParser.parseTerms(response.body())
        checkCancelled?.invoke()
        if (terms.isNotEmpty()) return terms

        val page = establishGraduateCourseSession(token, graduateTermsHostOverride, checkCancelled)
        return parseTermsFromDoc(page, "xnxq").also { checkCancelled?.invoke() }
    }

    private fun getGraduateTimetable(term: TermItem, token: EASToken, selectedStudentId: String?, checkCancelled: () -> Unit = {}): List<CourseItem> {
        val studentId = selectedStudentId ?: throw IllegalStateException("研究生学号为空")
        checkCancelled()
        establishGraduateCourseSession(token, graduateBridgeHostOverride, checkCancelled)
        checkCancelled()
        val courseHost = graduateTimetableHostOverride?.trimEnd('/') ?: graduateCourseHostName
        val endpoint = if (term.isCurrent) "queryXsckcb" else "queryXsckcbyy"
        val response = Jsoup.connect("$courseHost/kbgl/$endpoint")
            .cookies(token.cookies)
            .header("Accept", "application/json, text/plain, */*")
            .header("Referer", "$courseHost/kbgl/queryxskbxsy")
            .header("X-Requested-With", "XMLHttpRequest")
            .data("xh", studentId)
            .data("xnxq", term.getCode())
            .apply { if (term.isCurrent) data("ys", "1") }
            .timeout(timeout).ignoreContentType(true).ignoreHttpErrors(true)
            .method(Connection.Method.GET).execute()
        checkCancelled()
        val statusCode = response.statusCode()
        val body = response.body()
        // 错误分类对齐 iOS：登录特征 / 401 / 403 → 会话失效；5xx → 上游不可用。
        if (statusCode == 401 || statusCode == 403 || isAuthExpiredResponse(response, body)) {
            throw EastSessionExpiredException("登录已失效，请重新登录")
        }
        if (statusCode in 500..599) throw IllegalStateException("服务器错误，请稍后重试")
        if (statusCode !in 200..299) throw IllegalStateException("HTTP $statusCode")
        val courses = BenbuGraduateScheduleParser.parseTimetable(body)
        if (courses.isEmpty() && body.contains("/common/login")) {
            throw EastSessionExpiredException("研究生登录已过期")
        }
        return courses
    }

    private fun establishGraduateCourseSession(
        token: EASToken,
        hostOverride: String? = null,
        checkCancelled: (() -> Unit)? = null,
    ): Document {
        checkCancelled?.invoke()
        val bridgeHost = hostOverride?.trimEnd('/') ?: graduateHostName
        val response = Jsoup.connect("$bridgeHost/yjsgl/outInterface/grkb")
            .cookies(token.cookies)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15")
            .timeout(timeout).ignoreContentType(true).ignoreHttpErrors(true)
            .followRedirects(true)
            .method(Connection.Method.GET).execute()
        checkCancelled?.invoke()
        token.cookies.putAll(response.cookies())
        if (response.statusCode() !in 200..299) {
            throw IllegalStateException("研究生课表桥接失败 HTTP ${response.statusCode()}")
        }
        val finalHost = response.url().host
        // The internal term-test endpoint must return to its exact host; production retains
        // the existing gcourse redirect requirement, including timetable callers.
        val validHost = if (hostOverride == null) finalHost.contains("gcourse", ignoreCase = true)
            else finalHost.equals(java.net.URI(hostOverride).host, ignoreCase = true)
        if (!validHost) {
            throw IllegalStateException("研究生课表会话建立失败")
        }
        return response.parse().also { checkCancelled?.invoke() }
    }

    private fun getRegularCourses(term: TermItem, token: EASToken, checkCancelled: () -> Unit = {}): List<CourseItem> {
        checkCancelled()
        val response = Jsoup.connect("$timetableHostName/kbcx/queryGrkb")
            .cookies(token.cookies)
            .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15")
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh-Hans;q=0.9")
            .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            .data("fhlj", "kbcx/queryGrkb")
            .data("xnxq", term.getCode())
            .timeout(timeout)
            .ignoreContentType(true)
            .ignoreHttpErrors(true)
            .method(Connection.Method.POST)
            .execute()
        checkCancelled()
        val statusCode = response.statusCode()
        val body = response.body()

        // 错误分类对齐 iOS AcademicConnectorHTTPResponseValidator：
        // - 登录页特征 / 401 / 403 → 会话失效（引导重登）
        // - 5xx（上游不可用）→ 提示稍后重试，不引导重登
        // - 200 但非课表页 → 非权威响应，提示稍后重试
        if (statusCode == 401 || statusCode == 403 || isAuthExpiredResponse(response, body)) {
            LogUtils.w("getRegularCourses: session expired, term=${term.getCode()} status=$statusCode")
            throw EastSessionExpiredException("登录已失效，请重新登录")
        }
        if (statusCode in 500..599) {
            LogUtils.w("getRegularCourses: upstream unavailable, term=${term.getCode()} status=$statusCode")
            throw IllegalStateException("服务器错误，请稍后重试")
        }
        if (statusCode != 200) {
            throw IllegalStateException("HTTP $statusCode")
        }
        ensureTimetableResponse(term, body, statusCode)
        val parsedCourses = BenbuScheduleParser.parseScheduleHtml(body)
        logEmptyTimetableDetails(term, body, parsedCourses)
        return parsedCourses
    }

    private fun getExperimentCourses(term: TermItem, token: EASToken, checkCancelled: () -> Unit = {}): List<CourseItem> {
        checkCancelled()
        val experimentCookies = HashMap<String, String>(token.cookies)
        val experimentHost = experimentHostOverride?.trimEnd('/') ?: experimentHostName

        try {
            val loginResponse = Jsoup.connect("$timetableHostName/loginsysj/loginSygl")
                .cookies(token.cookies)
                .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.3.1 Safari/605.1.15")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh-Hans;q=0.9")
                .header("Upgrade-Insecure-Requests", "1")
                .timeout(timeout)
                .ignoreContentType(true)
                .followRedirects(true)
                .ignoreHttpErrors(true)
                .method(Connection.Method.GET)
                .execute()

            checkCancelled()
            loginResponse.cookies().forEach { (key, value) ->
                experimentCookies[key] = value
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            checkCancelled()
            LogUtils.e("getExperimentCourses: session auth failed, ${e.message}")
        }

        checkCancelled()
        val getResponse = Jsoup.connect("$experimentHost/xskb/queryXszkb")
            .cookies(experimentCookies)
            .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.3.1 Safari/605.1.15")
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh-Hans;q=0.9")
            .header("Upgrade-Insecure-Requests", "1")
            .timeout(timeout)
            .ignoreContentType(true)
            .ignoreHttpErrors(true)
            .method(Connection.Method.GET)
            .execute()

        checkCancelled()
        if (getResponse.statusCode() != 200) {
            LogUtils.e("getExperimentCourses: HTTP ${getResponse.statusCode()}")
            return emptyList()
        }

        val body = getResponse.body()

        if (body.contains("页面过期") || body.contains("请重新登录")) {
            LogUtils.w("getExperimentCourses: session expired")
            return emptyList()
        }

        val parsedCourses = BenbuScheduleParser.parseExperimentHtml(body)
        LogUtils.d("getExperimentCourses: term=${term.getCode()} count=${parsedCourses.size}")

        return parsedCourses
    }

    private fun getElectronicExperimentCourses(term: TermItem, token: EASToken, jwtToken: String?, checkCancelled: () -> Unit = {}): List<CourseItem> {
        checkCancelled()
        val electronicHost = electronicExperimentHostOverride?.trimEnd('/') ?: electronicExpHostName
        if (jwtToken.isNullOrBlank()) {
            LogUtils.w("getElectronicExpCourses: JWT token is empty, skipping")
            return emptyList()
        }
        LogUtils.d("getElectronicExpCourses: JWT token ready, length=${jwtToken.length}")

        try {
            val url = "$electronicHost/api/stu/viewCKKB?sf_request_type=ajax"

            val response = Jsoup.connect(url)
                .cookies(token.cookies)
                .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.3.1 Safari/605.1.15")
                .header("Accept", "*/*")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Origin", electronicHost)
                .header("Referer", "$electronicHost/stu_ckkb.html")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Accept-Language", "zh-CN,zh-Hans;q=0.9")
                .header("VcTchType", "stu")
                .header("VcTchToken", jwtToken)
                .timeout(5000)
                .ignoreContentType(true)
                .ignoreHttpErrors(true)
                .method(Connection.Method.POST)
                .execute()

            checkCancelled()
            LogUtils.d("getElectronicExpCourses: HTTP ${response.statusCode()}, body length=${response.body().length}")
            if (response.statusCode() != 200) {
                LogUtils.e("getElectronicExpCourses: request failed")
                return emptyList()
            }

            val parsedCourses = parseElectronicExperimentJson(response.body())
            LogUtils.d("getElectronicExpCourses: term=${term.getCode()} count=${parsedCourses.size}")

            return parsedCourses

        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            checkCancelled()
            LogUtils.e("getElectronicExpCourses: query failed", e)
            return emptyList()
        }
    }

    /**
     * 解析电子实验中心返回的JSON数据
     *
     * JSON格式：
     * {
     *   "code": 0,
     *   "codeMessage": "成功",
     *   "data": [
     *     {
     *       "subjectName": "电路实验",
     *       "classDate": "2026-05-12",
     *       "startTime": "13:00",
     *       "endTime": "18:10",
     *       "teacher": "张三",
     *       "address": "一校区-电机楼-301",
     *       "labsName": "电路实验室"
     *     }
     *   ]
     * }
     */
    private fun parseElectronicExperimentJson(json: String): List<CourseItem> {
        val courses = mutableListOf<CourseItem>()

        try {
            val jsonObj = org.json.JSONObject(json)
            val code = jsonObj.optInt("code", -1)
            val codeMessage = jsonObj.optString("codeMessage", "")

            if (code != 0) {
                LogUtils.e("parseElectronicExpJson: API error code=$code message=$codeMessage")
                return courses
            }

            val dataArray = jsonObj.optJSONArray("data")
            if (dataArray == null) {
                LogUtils.w("parseElectronicExpJson: data field is null")
                return courses
            }

            for (i in 0 until dataArray.length()) {
                try {
                    val item = dataArray.getJSONObject(i)

                    val subjectName = item.optString("subjectName", "").trim()
                    val classDate = item.optString("classDate", "").trim()
                    val startTimeRaw = item.optString("startTime", "").trim()
                    val endTimeRaw = item.optString("endTime", "").trim()
                    val teacher = item.optString("teacher", "").trim()
                    val address = item.optString("address", "").trim()
                    val labsName = item.optString("labsName", "").trim()

                    val startTime = parseTimeField(startTimeRaw)
                    val endTime = if (endTimeRaw.isBlank()) {
                        deriveEndTime(startTime, durationMinutes = 120)
                    } else {
                        parseTimeField(endTimeRaw)
                    }

                    if (subjectName.isEmpty()) continue

                    val date = LocalDate.parse(classDate)
                    courses.add(CourseItem().apply {
                        name = subjectName
                        dow = date.dayOfWeek.value
                        scheduledDate = date.toString()
                        this.teacher = teacher
                        classroom = if (labsName.isNotEmpty()) "$address($labsName)" else address
                        this.startTime = startTime
                        this.endTime = endTime
                        begin = -1
                        last = -1
                    })

                } catch (e: Exception) {
                    LogUtils.e("parseElectronicExpJson: record #$i failed", e)
                }
            }

        } catch (e: Exception) {
            LogUtils.e("parseElectronicExpJson: failed", e)
        }

        return courses
    }

    /** 将 "HH:MM" 或 "HH:MM:SS" 统一为 "HH:MM"，无法解析时返回 null */
    private fun parseTimeField(raw: String): String? {
        if (raw.isBlank()) return null
        val parts = raw.split(":")
        if (parts.size < 2) return null
        val hour = parts[0].toIntOrNull() ?: return null
        val minute = parts[1].toIntOrNull() ?: return null
        return String.format(Locale.ROOT, "%02d:%02d", hour, minute)
    }

    /** 从 startTime 推算 endTime，默认加 durationMinutes 分钟 */
    private fun deriveEndTime(startTime: String?, durationMinutes: Int): String? {
        if (startTime == null) return null
        val parts = startTime.split(":")
        if (parts.size < 2) return null
        val hour = parts[0].toIntOrNull() ?: return null
        val minute = parts[1].toIntOrNull() ?: return null
        val total = hour * 60 + minute + durationMinutes
        return String.format(Locale.ROOT, "%02d:%02d", total / 60, total % 60)
    }

    internal fun mergeAdjacentCourses(
        courses: List<CourseItem>,
        schedule: List<TimePeriodInDay>
    ): List<CourseItem> {
        if (courses.isEmpty()) return courses

        // Separate free time courses (experiment courses) from period-based courses
        val freeTimeCourses = courses.filter {
            it.startTime != null && it.endTime != null && it.begin == -1 && it.last == -1
        }
        val periodCourses = courses.filter {
            it.startTime == null || it.endTime == null || it.begin != -1 || it.last != -1
        }

        // Only merge period-based courses
        val sorted = periodCourses.sortedWith(
            compareBy<CourseItem> { it.dow }
                .thenBy { it.begin }
                .thenBy { normalized(it.name) }
                .thenBy { normalized(it.teacher) }
                .thenBy { it.weeks.sorted().joinToString(",") }
        )

        val merged = mutableListOf<CourseItem>()
        for (course in sorted) {
            val last = merged.lastOrNull()
            if (last != null && canMergeCourses(last, course, schedule)) {
                last.last += course.last
                if (last.classroom.isNullOrBlank()) {
                    last.classroom = course.classroom
                }
                if (last.code.isNullOrBlank()) {
                    last.code = course.code
                }
            } else {
                merged.add(copyCourse(course))
            }
        }

        // Deduplicate free time courses, keeping occurrences on distinct dates separate
        val deduplicatedFreeTime = freeTimeCourses.distinctBy { course ->
            "${normalized(course.name)}_${course.dow}_${course.weeks.sorted()}_${normalized(course.teacher)}_${course.classroom}_${course.startTime}_${course.endTime}_${course.scheduledDate}"
        }

        merged.addAll(deduplicatedFreeTime)

        return merged
    }


    /**
     * 本部**研究生**作息（yjsgl）。下午 14:00 起，与本科生 13:45 起不同。
     * 本科生作息统一收敛到 [CampusDefaultSchedule]，不要再在此文件重复定义。
     */
    private val graduateSchedule by lazy {
        mutableListOf(
            TimePeriodInDay(TimeInDay(8, 0), TimeInDay(8, 50)),
            TimePeriodInDay(TimeInDay(8, 55), TimeInDay(9, 45)),
            TimePeriodInDay(TimeInDay(10, 0), TimeInDay(10, 50)),
            TimePeriodInDay(TimeInDay(10, 55), TimeInDay(11, 45)),
            TimePeriodInDay(TimeInDay(14, 0), TimeInDay(14, 50)),
            TimePeriodInDay(TimeInDay(14, 55), TimeInDay(15, 45)),
            TimePeriodInDay(TimeInDay(16, 0), TimeInDay(16, 50)),
            TimePeriodInDay(TimeInDay(16, 55), TimeInDay(17, 45)),
            TimePeriodInDay(TimeInDay(18, 45), TimeInDay(19, 35)),
            TimePeriodInDay(TimeInDay(19, 40), TimeInDay(20, 30)),
            TimePeriodInDay(TimeInDay(20, 45), TimeInDay(21, 35)),
            TimePeriodInDay(TimeInDay(21, 40), TimeInDay(22, 30))
        )
    }

    private fun scheduleFor(type: EASToken.TYPE): List<TimePeriodInDay> =
        if (type == EASToken.TYPE.UNDERGRAD) {
            CampusDefaultSchedule.undergraduate(EASToken.Campus.BENBU)
        } else {
            graduateSchedule
        }

    /**
     * 本部默认作息：本科生用 [CampusDefaultSchedule] 的本部表；研究生用 [graduateSchedule]。
     */
    protected override fun defaultScheduleStructure(isUndergraduate: Boolean): MutableList<TimePeriodInDay> =
        if (isUndergraduate) {
            CampusDefaultSchedule.undergraduate(EASToken.Campus.BENBU)
        } else {
            graduateSchedule.toMutableList()
        }

    override fun queryEmptyClassroom(
        token: EASToken,
        term: TermItem,
        building: BuildingItem,
        weeks: List<String>
    ): LiveData<DataState<List<ClassroomItem>>> {
        val result = MutableLiveData<DataState<List<ClassroomItem>>>()
        result.value = DataState(DataState.STATE.NOTHING)
        executor.execute {
            result.postValue(requestEmptyClassroom(token, term, building, weeks))
        }
        return result
    }

    override suspend fun queryEmptyClassroomOnce(
        token: EASToken,
        term: TermItem,
        building: BuildingItem,
        weeks: List<String>,
    ): DataState<List<ClassroomItem>> {
        val snapshot = EmptyClassroomQuerySnapshot(term, building, weeks)
        return withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            requestEmptyClassroom(token, snapshot.term, snapshot.building, snapshot.weeks) {
                context.ensureActive()
            }
        }
    }

    private fun requestEmptyClassroom(
        token: EASToken,
        term: TermItem,
        building: BuildingItem,
        weeks: List<String>,
        checkCancelled: (() -> Unit)? = null,
    ): DataState<List<ClassroomItem>> = try {
        checkCancelled?.invoke()
        val weekStart = weeks.firstOrNull() ?: "1"
        val weekEnd = weeks.lastOrNull() ?: weekStart

        val classroomHostName = classroomHostOverride?.trimEnd('/') ?: hostName
        val endpoint = "$classroomHostName/kjscx/queryKjs"
        val classrooms = mutableListOf<ClassroomItem>()
        val pager = BenbuClassroomPager(endpoint)
        val previousRooms = mutableSetOf<Pair<String, Int>>()
        var page: BenbuClassroomPager.Page? = null
        var remainingBytes = 8 * 1024 * 1024
        do {
            checkCancelled?.invoke()
            val current = page
            val response = Jsoup.connect(endpoint)
                .cookies(token.cookies)
                .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh-Hans;q=0.9")
                .data("pageXnxq", term.getCode())
                .data("pageZc1", weekStart)
                .data("pageZc2", weekEnd)
                .data("pageXiaoqu", "")
                .data("pageLhdm", building.id)
                .data("pageCddm", "")
                .apply { if (current != null) data(current.fields) }
                .maxBodySize(remainingBytes + 1)
                .timeout(timeout)
                .ignoreContentType(true)
                .ignoreHttpErrors(true)
                .method(Connection.Method.POST)
                .execute()

            checkCancelled?.invoke()
            check(response.statusCode() == 200) { "HTTP ${response.statusCode()}" }
            // Read one byte beyond the limit so a truncated table cannot replace the cached schedule.
            remainingBytes -= response.bodyAsBytes().size
            check(remainingBytes >= 0) { "空教室数据过大，未能完整加载" }
            checkCancelled?.invoke()
            val document = response.parse()
            val rooms = BenbuClassroomParser.parse(document, checkCancelled)
            val number = current?.number ?: 1
            val next = pager.nextPage(document, number, classrooms.size + rooms.size)
            if (current != null || next != null) {
                // Identical names may occur within one table. A repeated slice across pages is unsafe to cache.
                val keys = rooms.map { it.name to it.capacity }
                check(keys.isNotEmpty() && keys.none { it in previousRooms }) {
                    "空教室分页数据缺失或重复，请重试"
                }
                previousRooms.addAll(keys)
            }
            check(next == null || next.number <= 20) { "空教室分页超出上限，未能完整加载" }
            classrooms.addAll(rooms)
            page = next
        } while (page != null)
        checkCancelled?.invoke()
        DataState<List<ClassroomItem>>(classrooms)
    } catch (error: Exception) {
        checkCancelled?.invoke()
        if (checkCancelled != null && error is CancellationException) throw error
        DataState(DataState.STATE.FETCH_FAILED, error.message)
    }


    override fun requestScores(
        term: TermItem,
        token: EASToken,
        testType: EASService.TestType
    ): Connection.Response {
        val (path, params) = when (testType) {
            EASService.TestType.ALL -> {
                "/xfj/queryListXfj" to linkedMapOf(
                    "pageXnxqks" to term.getCode(),
                    "pageXnxqjs" to term.getCode(),
                    "pageKcmc" to ""
                )
            }
            EASService.TestType.NORMAL -> {
                "/cjcx/queryQmcj" to linkedMapOf(
                    "pageXnxq" to term.getCode(),
                    "pageBkcxbj" to "0",
                    "pageSfjg" to "",
                    "pageKcmc" to ""
                )
            }
            EASService.TestType.RESIT -> {
                "/cjcx/queryQzcj" to linkedMapOf(
                    "pageXnxq" to term.getCode(),
                    "pageKcmc" to ""
                )
            }
            EASService.TestType.RETAKE -> {
                "/cjcx/queryQmcj" to linkedMapOf(
                    "pageXnxq" to term.getCode(),
                    "pageBkcxbj" to "2",
                    "pageSfjg" to "",
                    "pageKcmc" to ""
                )
            }
        }
        LogUtils.d( "requestScores: term=${term.getCode()} name=${term.termName} testType=$testType path=$path params=$params")

        val url = hostName + path
        fun executeOnce(): Connection.Response =
            Jsoup.connect(url)
                .cookies(token.cookies)
                .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh-Hans;q=0.9")
                .timeout(timeout)
                .ignoreContentType(true)
                .ignoreHttpErrors(true)
                .data(params)
                .method(Connection.Method.POST)
                .execute()

        var response = executeOnce()
        if (isAuthExpiredResponse(response, response.body()) && tryRelogin(token)) {
            response = executeOnce()
        }
        val body = response.body()
        if (response.statusCode() == 200 && !isAuthExpiredResponse(response, body)) {
            val sameOrigin = isSameAcademicOrigin(url, response)
            val doc = Jsoup.parse(body)
            val validSummary = testType == EASService.TestType.ALL && doc.selectFirst("#pjxfj, #zrs") != null
            if (!sameOrigin || (!validSummary && !BenbuScoreParser.isScoreResultPage(doc))) {
                LogUtils.w("requestScores: invalid response status=200 sameOrigin=$sameOrigin bodyLength=${body.length}")
                error("教务未返回有效成绩页面，请稍后刷新或重新登录后重试")
            }
            saveAcademicResponseCookies(token, url, response)
        }
        return response
    }


    override fun isAuthExpiredResponse(response: Connection.Response, body: String): Boolean {
        val status = response.statusCode()
        if (status >= 500) return false
        if (status == 401 || status == 403) return true
        if (status == 200) {
            // The teaching gateway can redirect an expired session to a portal shell with no visible form.
            val host = response.url().host.lowercase(Locale.ROOT)
            if (host == "ivpn.hit.edu.cn" || host == "vpn.hit.edu.cn") return true
        }
        val doc = Jsoup.parse(body)
        val title = doc.title().lowercase()
        val text = doc.body()?.text()?.replace(Regex("\\s+"), " ")?.lowercase().orEmpty()
        val hasScoreTable = doc.selectFirst("table.bot_line") != null
        val hasLoginForm = doc.select("input[name=mm], input[name=password], form[action*=login], form[action*=authentication]").isNotEmpty()
        val isJsChallengePage = text.contains("your browser does not support javascript")
                || text.contains("javascript is disabled in your browser")
                || text.contains("please enable javascript")
                || text.contains("enable javascript to continue")
                || title.contains("just a moment")
                || title.contains("attention required")
        if (isJsChallengePage) return true
        if (hasLoginForm && !hasScoreTable) return true
        val hasExamTable = BenbuExamParser.hasExamTable(doc)
        if (!hasScoreTable && (
                title.contains("登录") || title.contains("统一身份认证") || title.contains("vpn") ||
                (!hasExamTable && (text.contains("登录") || text.contains("未登录") || text.contains("认证")))
            )) {
            return true
        }
        return false
    }

    override fun fetchScoreSummary(token: EASToken): ScoreSummary? {
        return try {
            val response = Jsoup.connect("$hostName/xfj/queryListXfj")
                .cookies(token.cookies)
                .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh-Hans;q=0.9")
                .timeout(timeout)
                .ignoreContentType(true)
                .ignoreHttpErrors(true)
                .method(Connection.Method.GET)
                .execute()
            if (response.statusCode() != 200) {
                return null
            }
            extractBenbuScoreSummary(Jsoup.parse(response.body()))
        } catch (_: Exception) {
            null
        }
    }

    private fun extractBenbuScoreSummary(doc: Document): ScoreSummary? {
        val values = mutableMapOf<String, String>()
        doc.select("span[id]").forEach { span ->
            val id = span.id().trim()
            val value = span.text().replace(Regex("\\s+"), " ").trim()
            if (id.isNotBlank() && value.isNotBlank()) {
                values[id] = value
            }
        }
        val weightedAverage = values["pjxfj"].orEmpty()
        val rankRaw = values["zrs"].orEmpty()
        val rankParts = rankRaw.split("/").map { it.trim() }.filter { it.isNotBlank() }
        val rank = rankParts.getOrNull(0).orEmpty()
        val total = rankParts.getOrNull(1).orEmpty()
        if (weightedAverage.isBlank() && rank.isBlank() && total.isBlank()) {
            return null
        }
        return ScoreSummary(
            weightedAverage = weightedAverage,
            rank = rank,
            total = total,
            scope = ScoreSummaryScope.CUMULATIVE
        )
    }


    /**
     * 获取考试信息
     *
     * 设计说明：
     * 1. API需要两个参数：xnxq（学年学期）和kssjd（考试时间段）
     * 2. 需要调用三次API分别获取期末、期中、补考的考试信息
     * 3. 解析HTML表格提取考试数据
     * 4. 转换为统一的ExamItem格式
     *
     * @param token 登录凭证
     * @param term 学期信息
     * @return 考试列表
     */
    override fun getExamItems(
        token: EASToken,
        term: TermItem?
    ): LiveData<DataState<List<ExamItem>>> {
        val result = MutableLiveData<DataState<List<ExamItem>>>()
        executor.execute {
            val state = try {
                requestExamItems(token, term)
            } catch (cancelled: CancellationException) {
                DataState(DataState.STATE.FETCH_FAILED, cancelled.message ?: "查询失败")
            }
            result.postValue(state)
        }
        return result
    }

    override suspend fun getExamItemsOnce(token: EASToken, term: TermItem?): DataState<List<ExamItem>> =
        withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            requestExamItems(token, term) { context.ensureActive() }
        }

    private fun requestExamItems(
        token: EASToken,
        term: TermItem?,
        checkCancelled: (() -> Unit)? = null,
    ): DataState<List<ExamItem>> = try {
        checkCancelled?.invoke()
        if (term == null) {
            LogUtils.e("getExamItems: term is null")
            DataState(DataState.STATE.FETCH_FAILED, "学期参数为空")
        } else {
            val termCode = term.getCode()
            val fetch: (String, String) -> List<ExamItem> = { kssjd, typeName ->
                val examHostName = examHostOverride?.trimEnd('/') ?: hostName
                val url = "$examHostName/kscx/queryKcForXs1"
                val response = Jsoup.connect(url)
                    .cookies(token.cookies)
                    .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .data("xnxq", termCode)
                    .data("kssjd", kssjd)
                    .timeout(timeout)
                    .ignoreHttpErrors(true)
                    .followRedirects(true)
                    .method(Connection.Method.GET)
                    .execute()

                checkCancelled?.invoke()
                val body = response.body()
                if (isAuthExpiredResponse(response, body)) {
                    throw ExamSessionExpiredException()
                }
                if (response.statusCode() != 200) {
                    throw IllegalStateException("${typeName}考试查询失败：HTTP ${response.statusCode()}")
                }
                try {
                    BenbuExamParser.parse(body, typeName, term)
                } catch (invalidPage: IllegalArgumentException) {
                    val sameOrigin = isSameAcademicOrigin(url, response)
                    LogUtils.w("getExamItems: invalid response status=200 sameOrigin=$sameOrigin bodyLength=${body.length}")
                    throw invalidPage
                }
            }
            if (checkCancelled == null) {
                BenbuExamQuery.load(fetch)
            } else {
                BenbuExamQuery.loadCancellable(checkCancelled, fetch)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        LogUtils.e("getExamItems: failed", e)
        DataState(DataState.STATE.FETCH_FAILED, e.message ?: "查询失败")
    }


}
