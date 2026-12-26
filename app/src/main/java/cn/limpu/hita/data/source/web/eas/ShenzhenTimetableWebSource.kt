package cn.limpu.hita.data.source.web.eas

import android.annotation.SuppressLint
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import cn.limpu.hita.data.model.eas.*
import cn.limpu.hita.data.model.eas.CourseItem
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogItem
import cn.limpu.hita.data.model.eas.ShenzhenCourseCatalogSource
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.TimeInDay
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.utils.CourseCodeUtils
import cn.limpu.hita.utils.JsonUtils
import cn.limpu.hita.utils.LogUtils
import com.limpu.component.data.DataState
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Connection

/** 深圳课表查询与解析；通过注入函数使用宿主的 HTTP 请求和会话认证能力。 */
internal class ShenzhenTimetableWebSource(
    private val jwFormPost: (EASToken, String, Map<String, String>, String) -> Connection.Response,
    private val jsonPost: (EASToken, String, String) -> Connection.Response,
    private val isJwAuthenticationExpired: (Connection.Response) -> Boolean,
) {
    /** Blocking sockets finish on IO; cancellation prevents every subsequent request and delivery. */
    private suspend fun checkedJsonPost(token: EASToken, path: String, body: String): Connection.Response {
        val context = currentCoroutineContext()
        context.ensureActive()
        return try { jsonPost(token, path, body) } finally { context.ensureActive() }
    }

    private suspend fun checkedJwFormPost(token: EASToken, path: String, form: Map<String, String>, referer: String): Connection.Response {
        val context = currentCoroutineContext()
        context.ensureActive()
        return try { jwFormPost(token, path, form, referer) } finally { context.ensureActive() }
    }

    private suspend fun checkedSelectedSubjects(token: EASToken, term: TermItem, studentType: String): Connection.Response =
        checkedJwFormPost(token, "/Xsxk/queryYxkc?sf_request_type=ajax", shenzhenSelectedSubjectsForm(token, term, studentType), "/Xsxk/query/1")

    @SuppressLint("SimpleDateFormat")
    fun getStartDate(token: EASToken, term: TermItem): LiveData<DataState<Calendar>> =
        legacyTimetableQuery { getStartDateOnce(token, term) }

    suspend fun getStartDateOnce(token: EASToken, term: TermItem): DataState<Calendar> {
        val selected = term.timetableQueryCopy()
        return withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            readUsingWeek(token, selected,
                api = { requestStartDate(token, selected) },
                web = { requestCoursePlanningStartDate(token, selected) },
                validBackup = { true }
            )
        }
    }

    private suspend fun requestStartDate(token: EASToken, term: TermItem): DataState<Calendar> {
        try {
            val content = weekContent(token, term, 1)
            val firstDate = extractWeekDatesFromKbcx(content).firstOrNull()
                ?: return DataState(DataState.STATE.FETCH_FAILED, "未获取到第一教学周日期")
            val date = LocalDate.parse(firstDate)
            return DataState(Calendar.getInstance().apply {
                clear()
                firstDayOfWeek = Calendar.MONDAY
                set(date.year, date.monthValue - 1, date.dayOfMonth)
            })
        } catch (expired: WeekAccessFailure) {
            return expired.failure()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            LogUtils.e("getStartDate: failed, error=${e.message}", e)
            return DataState(DataState.STATE.FETCH_FAILED, e.message)
        }
    }

    fun getShenzhenCoursePlanningStartDate(token: EASToken, term: TermItem): LiveData<DataState<Calendar>> =
        legacyTimetableQuery { getShenzhenCoursePlanningStartDateOnce(token, term) }

    suspend fun getShenzhenCoursePlanningStartDateOnce(token: EASToken, term: TermItem): DataState<Calendar> {
        val selected = term.timetableQueryCopy()
        val hasWebSession = token.hasShenzhenWebSession()
        return withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            if (hasWebSession) requestCoursePlanningStartDate(token, selected)
            else DataState(DataState.STATE.NOT_LOGGED_IN, "请先连接深圳 Web 教务")
        }
    }

    private suspend fun requestCoursePlanningStartDate(token: EASToken, term: TermItem): DataState<Calendar> {
        try {
            val response = checkedJwFormPost(token, "/component/queryRlZcSj", mapOf("xn" to term.yearCode, "xq" to term.termCode, "djz" to "1"), "/Xsxk/query/1")
            if (isJwAuthenticationExpired(response)) {
                return DataState(DataState.STATE.NOT_LOGGED_IN, "深圳 Web 会话已失效")
            }
            val date = ShenzhenWebAcademicParser.parseStartDate(response.body())
            if (response.statusCode() != 200 || date == null) {
                return DataState(DataState.STATE.FETCH_FAILED, "未获取到第一教学周日期")
            }
            val calendar = Calendar.getInstance().apply {
                clear()
                firstDayOfWeek = Calendar.MONDAY
                set(date.year, date.monthValue - 1, date.dayOfMonth)
            }
            return DataState(calendar, DataState.STATE.SUCCESS)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            return DataState(DataState.STATE.FETCH_FAILED, error.message)
        }
    }

    fun getShenzhenCoursePlanningScheduleStructure(token: EASToken, term: TermItem): LiveData<DataState<MutableList<TimePeriodInDay>>> =
        legacyTimetableQuery { getShenzhenCoursePlanningScheduleStructureOnce(token, term) }

    suspend fun getShenzhenCoursePlanningScheduleStructureOnce(token: EASToken, term: TermItem): DataState<MutableList<TimePeriodInDay>> {
        val selected = term.timetableQueryCopy()
        val hasWebSession = token.hasShenzhenWebSession()
        val studentType = token.getStudentType()
        return withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            if (hasWebSession) requestCoursePlanningSchedule(token, selected, studentType)
            else DataState(DataState.STATE.NOT_LOGGED_IN, "请先连接深圳 Web 教务")
        }
    }

    private suspend fun requestCoursePlanningSchedule(token: EASToken, term: TermItem, studentType: String): DataState<MutableList<TimePeriodInDay>> {
        try {
            val selectionResponse = checkedSelectedSubjects(token, term, studentType)
            if (isJwAuthenticationExpired(selectionResponse)) {
                return DataState(DataState.STATE.NOT_LOGGED_IN, "深圳 Web 会话已失效")
            }
            val selectionSchedule = selectionResponse
                .takeIf { it.statusCode() == 200 }
                ?.let { ShenzhenWebAcademicParser.parseScheduleStructure(it.body()) }
            if (!selectionSchedule.isNullOrEmpty()) {
                return DataState(selectionSchedule, DataState.STATE.SUCCESS)
            }

            val response = checkedJwFormPost(token, "/component/queryKbjg", mapOf(
                    "xn" to term.yearCode,
                    "xq" to term.termCode,
                    "pylx" to studentType
                ), "/Xsxk/query/1")
            if (isJwAuthenticationExpired(response)) {
                return DataState(DataState.STATE.NOT_LOGGED_IN, "深圳 Web 会话已失效")
            }
            val schedule = ShenzhenWebAcademicParser.parseScheduleStructure(response.body())
            if (response.statusCode() != 200 || schedule.isNullOrEmpty()) {
                return DataState(DataState.STATE.FETCH_FAILED, "节次结构解析失败")
            } else {
                return DataState(schedule, DataState.STATE.SUCCESS)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            return DataState(DataState.STATE.FETCH_FAILED, error.message)
        }
    }

    // ================================================================ 已选课程
    fun getSubjectsOfTerm(token: EASToken, term: TermItem): LiveData<DataState<MutableList<TermSubject>>> =
        legacyTimetableQuery { getSubjectsOfTermOnce(token, term) }

    suspend fun getSubjectsOfTermOnce(token: EASToken, term: TermItem): DataState<MutableList<TermSubject>> {
        val selected = term.timetableQueryCopy()
        val useWeb = ShenzhenCoreDataSourcePolicy.shouldUseWebFallback(token)
        val studentType = token.getStudentType()
        return withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            if (useWeb) requestWebSubjects(token, selected, studentType)
            else requestSubjects(token, selected, studentType)
        }
    }

    private suspend fun requestSubjects(token: EASToken, term: TermItem, studentType: String): DataState<MutableList<TermSubject>> {
        val result: MutableList<TermSubject> = ArrayList()
        try {
            val pylxRaw = studentType
            val pylxPad = pylxRaw.padStart(2, '0')
            val pylxCandidates = linkedSetOf(pylxRaw, pylxPad)
            val xnxqCandidates = linkedSetOf(
                term.getCode(),
                "${term.yearCode}-${term.termCode}",
                term.yearCode + term.termCode.padStart(2, '0'),
                "${term.yearCode}-${term.termCode.padStart(2, '0')}"
            )
            val xkfsCandidates = listOf("yixuan", "")
            var yxkc: org.json.JSONArray? = null
            for (pylx in pylxCandidates) {
                for (xnxq in xnxqCandidates) {
                    for (xkfs in xkfsCandidates) {
                        val body =
                            """{"p_pylx":"$pylx","p_xn":"${term.yearCode}","p_xq":"${term.termCode}","p_xnxq":"$xnxq","p_gjz":"","p_kc_gjz":"","p_xkfsdm":"$xkfs"}"""
                        val resp = checkedJsonPost(token, "/app/Xsxk/queryYxkc?_lang=zh_CN", body)
                        val denied = ShenzhenImportApi.forbidden(resp)
                        if (denied || isJwAuthenticationExpired(resp)) {
                            if (token.hasShenzhenWebSession()) return requestWebSubjects(token, term, studentType)
                            return if (denied) DataState(DataState.STATE.NOT_AVAILABLE, ShenzhenImportApi.DENIED)
                            else DataState(DataState.STATE.NOT_LOGGED_IN)
                        }
                        if (resp.statusCode() >= 500) return DataState(DataState.STATE.FETCH_FAILED)
                        val jo = JsonUtils.getJsonObject(resp.body())
                        val list = extractYxkcList(jo)
                        if (list != null && list.length() > 0) {
                            yxkc = list
                            break
                        }
                    }
                    if (yxkc != null) break
                }
                if (yxkc != null) break
            }
            yxkc?.let {
                for (i in 0 until it.length()) {
                    val subject = it.optJSONObject(i) ?: continue
                    val s = TermSubject()
                    val rawCode = subject.optString("kcdm")
                    s.code = CourseCodeUtils.normalize(rawCode) ?: rawCode
                    s.name = subject.optString("kcmc", "")
                    s.school = subject.optString("kkyxmc")
                    s.teacher = extractSelectedTeacher(subject)
                    s.credit = subject.optString("xf").toFloatOrNull() ?: 0f
                    s.key = subject.optString("id")
                    s.field = optStringFirst(subject, listOf("kclbmc", "KCLBMC"))
                    s.selectCategory = optStringFirst(
                        subject,
                        listOf("rwlxmc", "RWLXMC", "xkfsmc", "XKFSMC", "xklbmc", "XKLBMC")
                    )
                    s.nature = optStringFirst(subject, listOf("kcxzmc", "KCXZMC"))
                    when (subject.optString("kcxzmc")) {
                        "必修" -> s.type = TermSubject.TYPE.COM_A
                        "限选" -> s.type = TermSubject.TYPE.OPT_A
                        "任选" -> s.type = TermSubject.TYPE.OPT_B
                    }
                    val rwlxmc = subject.optString("rwlxmc", "")
                    if (rwlxmc.contains("MOOC", ignoreCase = true))
                        s.type = TermSubject.TYPE.MOOC
                    result.add(s)
                }
            }
            return DataState(result)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            LogUtils.e("getSubjectsOfTerm: failed, error=${e.message}", e)
            return DataState(DataState.STATE.FETCH_FAILED, e.message)
        }
    }

    private suspend fun requestWebSubjects(token: EASToken, term: TermItem, studentType: String): DataState<MutableList<TermSubject>> {
        try {
            val response = checkedSelectedSubjects(token, term, studentType)
            if (isJwAuthenticationExpired(response)) {
                return DataState(DataState.STATE.NOT_LOGGED_IN, "深圳 Web 会话已失效")
            }
            val subjects = ShenzhenWebAcademicParser.parseSelectedSubjects(response.body())
            if (response.statusCode() != 200 || subjects == null) {
                return DataState(DataState.STATE.FETCH_FAILED, "已选课程解析失败")
            } else {
                return DataState(subjects, DataState.STATE.SUCCESS)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            return DataState(DataState.STATE.FETCH_FAILED, error.message)
        }
    }

    internal fun requestShenzhenWebSelectedSubjects(
        token: EASToken,
        term: TermItem
    ): Connection.Response = jwFormPost(token, "/Xsxk/queryYxkc?sf_request_type=ajax", shenzhenSelectedSubjectsForm(token, term), "/Xsxk/query/1")

    internal fun shenzhenSelectedSubjectsForm(
        token: EASToken,
        term: TermItem,
        studentType: String = token.getStudentType(),
    ): Map<String, String> = mapOf(
            "cxsfmt" to "0",
            "p_pylx" to studentType,
            "mxpylx" to studentType,
            "p_sfgldjr" to "0",
            "p_sfredis" to "0",
            "p_sfsyxkgwc" to "0",
            "p_xktjz" to "",
            "p_chaxunxh" to "",
            "p_gjz" to "",
            "p_skjs" to "",
            "p_xn" to term.yearCode,
            "p_xq" to term.termCode,
            "p_xnxq" to term.getCode(),
            "p_xkfsdm" to "yixuan",
            "p_xiaoqu" to "",
            "p_kkyx" to "",
            "p_kclb" to "",
            "p_xkxs" to "",
            "p_dyc" to "",
            "p_kkxnxq" to "",
            "p_id" to "",
            "p_sfhlctkc" to "0",
            "p_sfhllrlkc" to "0",
            "p_kxsj_xqj" to "",
            "p_kxsj_ksjc" to "",
            "p_kxsj_jsjc" to "",
            "p_kcdm_js" to "",
            "p_kcdm_cxrw" to "",
            "p_kcdm_cxrw_zckc" to "",
            "p_kc_gjz" to "",
            "p_xzcxtjz_nj" to "",
            "p_xzcxtjz_yx" to "",
            "p_xzcxtjz_zy" to "",
            "p_xzcxtjz_zyfx" to "",
            "p_xzcxtjz_bj" to "",
            "p_sfxsgwckb" to "1",
            "p_skyy" to "",
            "p_sfmxzj" to "",
            "p_chaxunxkfsdm" to "",
            "pageNum" to "1",
            "pageSize" to "200"
        )

    fun getShenzhenSelectedCourses(
        token: EASToken,
        term: TermItem
    ): LiveData<DataState<List<ShenzhenCourseCatalogItem>>> {
        val result = MutableLiveData<DataState<List<ShenzhenCourseCatalogItem>>>(
            DataState(DataState.STATE.NOTHING)
        )
        Thread {
            if (!token.hasShenzhenWebSession()) {
                result.postValue(DataState(DataState.STATE.NOT_LOGGED_IN, "请先连接深圳 Web 教务"))
                return@Thread
            }
            runCatching {
                val response = requestShenzhenWebSelectedSubjects(token, term)
                if (isJwAuthenticationExpired(response)) {
                    error("深圳 Web 会话已失效")
                }
                check(response.statusCode() == 200) { "已选课程读取失败" }
                ShenzhenCourseCatalogParser.parsePage(
                    response.body(),
                    ShenzhenCourseCatalogSource.AVAILABLE,
                    token.getStudentType()
                )?.items ?: error("已选课程解析失败")
            }.onSuccess {
                result.postValue(DataState(it, DataState.STATE.SUCCESS))
            }.onFailure { error ->
                val state = if (error.message?.contains("会话已失效") == true) {
                    DataState.STATE.NOT_LOGGED_IN
                } else {
                    DataState.STATE.FETCH_FAILED
                }
                result.postValue(DataState(state, error.message))
            }
        }.start()
        return result
    }

    // ================================================================ 周课表（按周矩阵：/app/Kbcx/query）
    fun getTimetableOfTerm(term: TermItem, token: EASToken): LiveData<DataState<List<CourseItem>>> =
        legacyTimetableQuery { getTimetableOfTermOnce(term, token) }

    suspend fun getTimetableOfTermOnce(term: TermItem, token: EASToken): DataState<List<CourseItem>> {
        val selected = term.timetableQueryCopy()
        val studentType = token.getStudentType()
        return withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            readUsingWeek(token, selected,
                api = { requestApiTimetable(token, selected) },
                web = { requestWebTimetable(token, selected, studentType) },
                // 缺周时只接受完整、非空的网页课表，不拼接两份残缺结果。
                validBackup = { it.isNotEmpty() }
            )
        }
    }

    /** 开始日期、作息和课表都依赖首周。每项查询最多切换一次，避免两端互相重试。 */
    private suspend fun <T> readUsingWeek(
        token: EASToken,
        term: TermItem,
        api: suspend () -> DataState<T>,
        web: suspend () -> DataState<T>,
        validBackup: ((T) -> Boolean)? = null
    ): DataState<T> {
        if (ShenzhenCoreDataSourcePolicy.shouldUseWebFallback(token)) return web()
        if (!token.hasShenzhenWebSession()) return api()
        val hints = token.shenzhenReadHints
        val key = EasTermKey.of(term)
        if (hints.preferWeb(key, android.os.SystemClock.elapsedRealtime())) {
            LogUtils.d("ShenzhenRead route=week source=web state=PREFERRED")
            val result = web()
            if (result.state != DataState.STATE.NOT_LOGGED_IN && result.state != DataState.STATE.TOKEN_INVALID) {
                return result
            }
            // 有 Cookie 不代表网页会话仍可用。给本研一次恢复机会，不能再绕回网页。
            hints.forgetWeek(key)
            return api()
        }
        val result = api()
        return when (result.state) {
            DataState.STATE.NOT_LOGGED_IN, DataState.STATE.NOT_AVAILABLE -> web()
            DataState.STATE.FETCH_FAILED -> {
                if (validBackup == null) return result
                val backup = web()
                if (backup.state == DataState.STATE.SUCCESS && backup.data?.let(validBackup) == true) backup else result
            }
            else -> result
        }
    }

    private class WeekAccessFailure(val forbidden: Boolean) : Exception() {
        fun <T> failure(): DataState<T> = if (forbidden) {
            DataState(DataState.STATE.NOT_AVAILABLE, ShenzhenImportApi.WEEK_DENIED)
        } else DataState(DataState.STATE.NOT_LOGGED_IN)
    }

    private suspend fun weekContent(token: EASToken, term: TermItem, week: Int): org.json.JSONArray {
        if (week != 1 || !token.hasShenzhenWebSession()) return fetchWeek(token, term, week)
        val hints = token.shenzhenReadHints
        val key = EasTermKey.of(term)
        return hints.firstWeek.withLock {
            if (hints.preferWeb(key, android.os.SystemClock.elapsedRealtime())) {
                // 等待期间另一项查询已收到 403，让调用者切到网页。
                LogUtils.d("ShenzhenRead route=week source=web state=PREFERRED")
                throw WeekAccessFailure(forbidden = true)
            }
            try {
                fetchWeek(token, term, week).also { hints.forgetWeek(key) }
            } catch (refused: WeekAccessFailure) {
                if (refused.forbidden) {
                    hints.rememberDeniedWeek(key, android.os.SystemClock.elapsedRealtime() + ShenzhenImportApi.PREFER_WEB_MS)
                }
                throw refused
            }
        }
    }

    private suspend fun fetchWeek(token: EASToken, term: TermItem, week: Int): org.json.JSONArray {
        val body = """{"xn":"${term.yearCode}","xq":"${term.termCode}","zc":"$week","type":"json"}"""
        suspend fun fetch(): Connection.Response {
            val response = checkedJsonPost(token, ShenzhenImportApi.WEEK, body)
            if (ShenzhenImportApi.forbidden(response)) throw WeekAccessFailure(forbidden = true)
            if (isJwAuthenticationExpired(response)) throw WeekAccessFailure(forbidden = false)
            return response
        }
        val first = try {
            fetch()
        } catch (_: java.net.SocketTimeoutException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (error: java.io.UncheckedIOException) {
            // Jsoup 读响应正文时会包装 socket 超时。其他 I/O 错误不重放。
            if (error.cause !is java.net.SocketTimeoutException) throw error
            currentCoroutineContext().ensureActive()
            null
        }
        // 只补一次当前周的网关瞬时失败，不重跑整学期或自动重放身份校验。
        val response = if (first == null || first.statusCode() in 502..504) fetch() else first
        val json = JsonUtils.getJsonObject(response.body())
        require(response.statusCode() == 200 && json?.optInt("code", -1) == 200) { "第${week}周课表请求失败" }
        return requireNotNull(json?.optJSONArray("content")) { "第${week}周课表数据不完整" }
    }

    private suspend fun requestApiTimetable(token: EASToken, term: TermItem): DataState<List<CourseItem>> {
        try {
            // 总览按日期返回且可能没有周次，不能当作全学期数据。先验证第一周，
            // 再并发读取其余周次。任何一周失败都不得用残缺结果覆盖本地课表。
            val merged = linkedMapOf<String, CourseItem>()
            val dayScheduleCache = ConcurrentHashMap<String, List<DayScheduleItem>>()
            val requests = Semaphore(4)
            val enrichmentNeeded = linkedSetOf<String>()
            data class WeekData(val week: Int, val kcxxList: org.json.JSONArray, val weekDates: List<String>)

            suspend fun readWeek(week: Int): WeekData {
                val content = weekContent(token, term, week)
                return WeekData(week, extractKcxxListFromKbcxContent(content), extractWeekDatesFromKbcx(content))
            }

            val firstWeek = readWeek(1)
            val allWeekData = listOf(firstWeek) + coroutineScope {
                (2..25).map { week -> async { requests.withPermit { readWeek(week) } } }.awaitAll()
            }

            // 第一遍：收集需要富化的日期
            for (wd in allWeekData) {
                val weekDates = wd.weekDates
                for (i in 0 until wd.kcxxList.length()) {
                    val kc = wd.kcxxList.optJSONObject(i) ?: continue
                    val kbxx = kc.optString("KBXX", "")
                    if (needsDayDetail(kc, kbxx)) {
                        val dow = kc.optInt("XQJ", -1)
                        val dateForDow = weekDates.getOrNull(dow - 1)
                        if (!dateForDow.isNullOrBlank()) {
                            enrichmentNeeded.add(dateForDow)
                        }
                    }
                }
            }

            // 并行请求所有需要富化的日期
            if (enrichmentNeeded.isNotEmpty()) {
                LogUtils.d("getTimetableOfTerm: fetching ${enrichmentNeeded.size} day schedules in parallel")
                coroutineScope {
                    enrichmentNeeded.map { date ->
                        async {
                            requests.withPermit {
                                dayScheduleCache[date] = fetchDaySchedule(token, date)
                            }
                        }
                    }.awaitAll()
                }
            }

            // 第二遍：解析课程数据（日课表已在缓存中）
            for (wd in allWeekData) {
                val week = wd.week
                val kcxxList = wd.kcxxList
                val weekDates = wd.weekDates
                for (i in 0 until kcxxList.length()) {
                    val kc = kcxxList.optJSONObject(i) ?: continue
                    val dow = kc.optInt("XQJ", -1)
                    val ksjc = kc.optInt("KSJC", -1)
                    val jsjc = kc.optInt("JSJC", -1)
                    require(dow in 1..7 && ksjc > 0 && (jsjc == -1 || jsjc >= ksjc)) { "课表节次不完整" }

                    val kbxx = kc.optString("KBXX", "")
                    val rawCode = kc.optString("KCDM", "")
                    val code = CourseCodeUtils.normalize(rawCode) ?: rawCode
                    val fallbackName = kc.optString("KCMC", "").trim().ifBlank { normalizedCourseName(kbxx) }
                    require(fallbackName.isNotBlank()) { "课表缺少课程名称" }

                    val classroom = weeklyClassroom(kbxx, kc.optString("CDMC", ""))
                    val sessionHint = extractSessionHint(kbxx)

                    val needsEnrichment = needsDayDetail(kc, kbxx)
                    val dateForDow = weekDates.getOrNull(dow - 1)
                    val canonicalName = if (needsEnrichment && !dateForDow.isNullOrBlank()) {
                        val daySchedules = dayScheduleCache[dateForDow]
                        if (daySchedules != null) bestDayScheduleRawName(daySchedules, dow, ksjc, jsjc, classroom) else null
                    } else null

                    // 日课表和 KCMC 可能只有母课程名，保留周表的实验标记。
                    val lab = kbxx.trimStart().startsWith("【实验】")
                    val labName = if (lab) normalizedCourseName(kbxx).takeIf {
                        it != "【实验】" && !it.contains("...") && !it.contains('…')
                    } else null
                    val title = composeCourseDisplayName(labName ?: canonicalName, fallbackName, sessionHint)
                    val displayName = if (lab && !title.startsWith("【实验】")) "【实验】$title" else title

                    val teacher = extractTeacher(kc, displayName, kbxx)
                    val last = if (jsjc >= ksjc) jsjc - ksjc + 1 else 1

                    val course = CourseItem().apply {
                        this.code = code
                        this.name = displayName
                        this.rawName = displayName
                        this.teacher = teacher
                        this.classroom = classroom
                        this.dow = dow
                        this.begin = ksjc
                        this.last = last
                        this.weeks = mutableListOf(week)
                    }
                    upsertCourse(merged, course)
                }
            }

            val result = merged.values.toMutableList()
            result.forEach { it.weeks = it.weeks.distinct().sorted().toMutableList() }
            result.sortWith(compareBy<CourseItem> { it.dow }.thenBy { it.begin }.thenBy { it.name })
            val mergedAdjacent = mergeAdjacentCourses(result)
            if (mergedAdjacent.isEmpty()) {
                return DataState(DataState.STATE.FETCH_FAILED, "未获取到课表数据")
            } else {
                return DataState(mergedAdjacent, DataState.STATE.SUCCESS)
            }
        } catch (expired: WeekAccessFailure) {
            return expired.failure()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            LogUtils.e("getTimetableOfTerm: failed, error=${e.message}", e)
            return DataState(DataState.STATE.FETCH_FAILED, e.message)
        }
    }

    private suspend fun requestWebTimetable(token: EASToken, term: TermItem, studentType: String): DataState<List<CourseItem>> {
        try {
            val timetableResponse = checkedJwFormPost(token, "/xszykb/queryxszykbzong", mapOf("xn" to term.yearCode, "xq" to term.termCode), "/xszykb/queryxszykb")
            if (isJwAuthenticationExpired(timetableResponse)) {
                return DataState(DataState.STATE.NOT_LOGGED_IN, "深圳 Web 会话已失效")
            }
            if (timetableResponse.statusCode() != 200) return DataState(DataState.STATE.FETCH_FAILED)
            // 已选课程仅用于补全名称和教师，失败时仍可读个人课表本身。
            val subjects = try {
                val response = checkedSelectedSubjects(token, term, studentType)
                if (response.statusCode() == 200 && !isJwAuthenticationExpired(response)) {
                    ShenzhenWebAcademicParser.parseSelectedSubjects(response.body()).orEmpty()
                } else emptyList()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: java.io.IOException) {
                currentCoroutineContext().ensureActive()
                emptyList()
            }
            var reason = "无法识别课程记录"
            var unscheduled = 0
            val courses = ShenzhenWebAcademicParser.parseTimetable(
                timetableResponse.body(), subjects, onUnscheduled = { unscheduled++ }, onInvalid = { reason = it }
            )
            if (courses == null) {
                return DataState(DataState.STATE.FETCH_FAILED, "个人课表解析失败，$reason。原课表已保留。")
            }
            if (unscheduled > 0 && courses.isEmpty()) {
                return DataState(DataState.STATE.FETCH_FAILED, "本学期暂无已排时间的课程，原课表已保留。")
            }
            return DataState(courses, DataState.STATE.SUCCESS).apply {
                if (unscheduled > 0) message = "有 $unscheduled 条记录未排时间，未加入课表"
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            return DataState(DataState.STATE.FETCH_FAILED, error.message)
        }
    }

    private fun needsDayDetail(row: JSONObject, text: String): Boolean =
        row.optString("KCMC", "").isBlank() && (text.contains("...") || text.contains("…") ||
            text.contains("【实验】") || extractSessionHint(text) != null)

    private fun extractKcxxListFromKbcxContent(contentArr: org.json.JSONArray): org.json.JSONArray {
        val rows = org.json.JSONArray()
        var found = false
        for (i in 0 until contentArr.length()) {
            val obj = requireNotNull(contentArr.optJSONObject(i)) { "课表分组无效" }
            if (!obj.has("kcxxList")) continue
            val list = requireNotNull(obj.optJSONArray("kcxxList")) { "课程列表无效" }
            found = true
            for (j in 0 until list.length()) {
                rows.put(requireNotNull(list.optJSONObject(j)) { "课程数据无效" })
            }
        }
        require(found || contentArr.length() == 0) { "课表缺少课程列表" }
        return rows
    }

    private fun extractWeekDatesFromKbcx(contentArr: org.json.JSONArray): List<String> {
        val dates = mutableListOf<String>()
        for (i in 0 until contentArr.length()) {
            val obj = contentArr.optJSONObject(i) ?: continue
            val rqList = obj.optJSONArray("rqList") ?: continue
            for (j in 0 until rqList.length()) {
                val rq = rqList.optJSONObject(j)?.optString("RQ")?.trim().orEmpty()
                if (rq.isNotBlank()) dates.add(rq.substringBefore(' ').substringBefore('T'))
            }
        }
        // rqList 可能只有有课的日期。矩阵已经按周查询，按该周周一对齐星期下标。
        return ShenzhenAcademicWeekResolver.resolveWeekDates(dates, week = 1)
    }

    // 实验课的末行有时把教师与房号并排写在一起。仅接受单一明确房号，保留歧义行的原规则。
    private val labTeacherAndRoom = Regex("""\[[^\[\]\d]+]\s*\[([A-Za-z]\d{3,4})]""")

    internal fun weeklyClassroom(kbxx: String, cdmc: String): String =
        cdmc.trim().ifBlank { extractClassroomFromKbxx(kbxx).orEmpty() }

    private fun extractClassroomFromKbxx(kbxx: String): String? {
        if (kbxx.isBlank()) return null
        val lines = kbxx.split("\n").map { it.trim() }.filter { it.isNotBlank() }
        val bracket = Regex("\\[([^\\]]+)]")
        if (lines.size > 1 && lines.first().startsWith("【实验】")) {
            labTeacherAndRoom.matchEntire(lines.last())?.let { return it.groupValues[1] }
        }
        for (line in lines.asReversed()) {
            val hit = bracket.find(line)?.groupValues?.getOrNull(1)?.trim()
            if (!hit.isNullOrBlank()) return hit
        }
        return null
    }

    private fun dayOfWeekFromDate(date: String): Int {
        return try {
            val df = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
            val c = Calendar.getInstance()
            c.time = df.parse(date) ?: return -1
            val dow = c.get(Calendar.DAY_OF_WEEK)
            if (dow == Calendar.SUNDAY) 7 else dow - 1
        } catch (_: Exception) {
            -1
        }
    }

    private fun weekIndexFromDate(termStart: Calendar, date: String): Int {
        return try {
            val df = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
            val target = Calendar.getInstance().apply {
                time = df.parse(date) ?: return -1
            }
            val start = Calendar.getInstance().apply {
                timeInMillis = termStart.timeInMillis
            }
            val diffDays = ((target.timeInMillis - start.timeInMillis) / (24L * 60L * 60L * 1000L)).toInt()
            if (diffDays < 0) -1 else diffDays / 7 + 1
        } catch (_: Exception) {
            -1
        }
    }

    private fun parseXszykbArray(raw: String): org.json.JSONArray? {
        if (raw.isBlank()) return null
        JsonUtils.getJsonArray(raw)?.let { return it }
        val jo = JsonUtils.getJsonObject(raw) ?: return null
        val keys = listOf("content", "data", "rows", "list", "result")
        for (key in keys) {
            val arr = jo.optJSONArray(key)
            if (arr != null) return arr
        }
        val dataObj = jo.optJSONObject("data")
        if (dataObj != null) {
            for (key in keys) {
                val arr = dataObj.optJSONArray(key)
                if (arr != null) return arr
            }
        }
        return null
    }

    private fun upsertCourse(target: MutableMap<String, CourseItem>, incoming: CourseItem) {
        val key = listOf(
            incoming.code.orEmpty().trim(),
            incoming.name.orEmpty().trim(),
            incoming.dow.toString(),
            incoming.begin.toString(),
            incoming.last.toString(),
            incoming.teacher.orEmpty().trim(),
            incoming.classroom.orEmpty().trim()
        ).joinToString("|")

        val existing = target[key]
        if (existing == null) {
            target[key] = incoming
            return
        }
        for (w in incoming.weeks) {
            if (!existing.weeks.contains(w)) existing.weeks.add(w)
        }
    }

    private fun mergeAdjacentCourses(courses: List<CourseItem>): List<CourseItem> {
        if (courses.isEmpty()) return courses

        var current = courses.map { copyCourse(it) }
        repeat(6) {
            val (next, changed) = mergeAdjacentCoursesSinglePass(current)
            current = next
            if (!changed) {
                return current.sortedWith(
                    compareBy<CourseItem> { it.dow }
                        .thenBy { it.begin }
                        .thenBy { normalized(it.name) }
                        .thenBy { it.weeks.sorted().joinToString(",") }
                )
            }
        }

        return current.sortedWith(
            compareBy<CourseItem> { it.dow }
                .thenBy { it.begin }
                .thenBy { normalized(it.name) }
                .thenBy { it.weeks.sorted().joinToString(",") }
        )
    }

    private fun mergeAdjacentCoursesSinglePass(courses: List<CourseItem>): Pair<List<CourseItem>, Boolean> {
        val sorted = courses.sortedWith(
            compareBy<CourseItem> { it.dow }
                .thenBy { it.begin }
                .thenBy { normalized(it.name) }
                .thenBy { normalized(it.teacher) }
                .thenBy { it.weeks.sorted().joinToString(",") }
        )

        if (sorted.isEmpty()) return Pair(emptyList(), false)

        val used = BooleanArray(sorted.size)
        val merged = mutableListOf<CourseItem>()
        val residualCourses = mutableListOf<CourseItem>()
        var changed = false

        for (index in sorted.indices) {
            if (used[index]) continue
            val base = copyCourse(sorted[index])
            used[index] = true

            while (true) {
                val expectedBegin = base.begin + base.last
                var mergedIndex = -1

                for (candidateIndex in (index + 1) until sorted.size) {
                    if (used[candidateIndex]) continue
                    val candidate = sorted[candidateIndex]

                    if (candidate.dow != base.dow) {
                        if (candidate.dow > base.dow) break
                        continue
                    }
                    if (candidate.begin < expectedBegin) continue
                    if (candidate.begin > expectedBegin) break

                    val weekSplitMerged = tryMergeWithWeekSplit(base, candidate, residualCourses)
                    if (weekSplitMerged) {
                        mergedIndex = candidateIndex
                        break
                    }

                    val canMerge = canMergeCourses(base, candidate)
                    if (canMerge) {
                        appendPeriods(base, candidate)
                        mergedIndex = candidateIndex
                        break
                    }
                }
                if (mergedIndex == -1) break
                used[mergedIndex] = true
                changed = true
            }

            merged.add(base)
        }

        if (residualCourses.isNotEmpty()) {
            merged.addAll(residualCourses)
            changed = true
        }

        return Pair(merged, changed)
    }


    private fun tryMergeWithWeekSplit(
        left: CourseItem,
        right: CourseItem,
        residualCourses: MutableList<CourseItem>
    ): Boolean {
        if (!canMergeBaseIgnoringWeeks(left, right)) return false

        val leftWeeks = left.weeks.distinct().sorted()
        val rightWeeks = right.weeks.distinct().sorted()
        if (leftWeeks == rightWeeks) return false

        val sharedWeeks = leftWeeks.intersect(rightWeeks.toSet()).sorted()
        if (sharedWeeks.isEmpty()) return false

        val leftOnlyWeeks = leftWeeks.filter { it !in sharedWeeks }
        val rightOnlyWeeks = rightWeeks.filter { it !in sharedWeeks }

        if (leftOnlyWeeks.isNotEmpty()) {
            residualCourses.add(copyCourse(left).apply {
                weeks = leftOnlyWeeks.toMutableList()
            })
        }
        if (rightOnlyWeeks.isNotEmpty()) {
            residualCourses.add(copyCourse(right).apply {
                weeks = rightOnlyWeeks.toMutableList()
            })
        }

        left.weeks = sharedWeeks.toMutableList()
        appendPeriods(left, right)
        return true
    }

    private fun appendPeriods(left: CourseItem, right: CourseItem) {
        left.last += right.last
        if (left.classroom.isNullOrBlank()) left.classroom = right.classroom
        if (left.code.isNullOrBlank()) left.code = right.code
        if (left.teacher.isNullOrBlank()) left.teacher = right.teacher
    }

    private fun canMergeCourses(left: CourseItem, right: CourseItem): Boolean {
        if (!canMergeBaseIgnoringWeeks(left, right)) return false
        return left.weeks.distinct().sorted() == right.weeks.distinct().sorted()
    }

    private fun canMergeBaseIgnoringWeeks(left: CourseItem, right: CourseItem): Boolean {
        if (left.dow != right.dow) return false
        // 相同课号可以对应正课、实验或不同项目，连堂还要核对具体名称和授课教师。
        if (normalized(left.name) != normalized(right.name)) return false
        if (!teacherCompatible(left, right)) return false

        val leftEndPeriod = left.begin + left.last - 1
        if (leftEndPeriod + 1 != right.begin) return false

        val leftClassroom = normalized(left.classroom)
        val rightClassroom = normalized(right.classroom)
        if (leftClassroom.isNotEmpty() && rightClassroom.isNotEmpty() && leftClassroom != rightClassroom) {
            return false
        }

        val leftCode = normalized(left.code)
        val rightCode = normalized(right.code)
        if (leftCode.isNotEmpty() && rightCode.isNotEmpty() && leftCode != rightCode) {
            return false
        }

        return true
    }

    private fun teacherCompatible(left: CourseItem, right: CourseItem): Boolean {
        if (left.teacher.isNullOrBlank() || right.teacher.isNullOrBlank()) return true
        return normalizedTeacher(left.teacher) == normalizedTeacher(right.teacher)
    }

    private fun normalized(value: String?): String {
        return value
            ?.replace("\u00A0", " ")
            ?.replace(Regex("\\s+"), "")
            ?.trim()
            .orEmpty()
    }

    private fun normalizedTeacher(value: String?): String {
        val raw = value
            ?.replace("\u00A0", " ")
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            .orEmpty()
        if (raw.isEmpty()) return ""

        val tokens = raw
            .split(Regex("[、,，/|；;]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { token ->
                token
                    .replace(Regex("^(教师|老师|Teacher)[:： ]*", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("\\(.*?\\)|（.*?）"), "")
                    .replace(Regex("\\p{Cntrl}"), "")
                    .trim()
            }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()

        if (tokens.isNotEmpty()) {
            return tokens.joinToString("|")
        }

        return normalized(raw)
    }

    private fun copyCourse(source: CourseItem): CourseItem {
        return CourseItem().apply {
            code = source.code
            name = source.name
            rawName = source.rawName
            notes = source.notes
            weeks = source.weeks.toMutableList()
            teacher = source.teacher
            classroom = source.classroom
            dow = source.dow
            begin = source.begin
            last = source.last
        }
    }

    private fun parseXszykbCourseRow(row: JSONObject, weekHint: Int?): CourseItem? {
        val ksjc = row.optInt("KSJC", -1)
        val jsjc = row.optInt("JSJC", -1)
        if (ksjc <= 0) return null
        val key = row.optString("KEY", "")
        val dow = Regex("xq(\\d+)_", RegexOption.IGNORE_CASE)
            .find(key)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: -1
        if (dow !in 1..7) return null

        val sksj = row.optString("SKSJ", "").trim()
        val name = extractXszykbName(sksj)
        if (name.isBlank()) return null

        val (teacher, classroom) = extractTeacherAndClassroomFromSksj(sksj)
        val codeRaw = extractCourseCodeFromRwh(row.optString("RWH", ""))
        val code = CourseCodeUtils.normalize(codeRaw) ?: codeRaw

        val weeks = parseWeeksFromZc(row.optString("ZC", ""), weekHint)
        val effectiveJsjc = if (jsjc >= ksjc) jsjc else ksjc

        return CourseItem().apply {
            this.code = code
            this.name = name
            this.teacher = teacher
            this.classroom = classroom
            this.dow = dow
            this.begin = ksjc
            this.last = (effectiveJsjc - ksjc + 1).coerceAtLeast(1)
            this.weeks = weeks.toMutableList()
        }
    }

    private fun extractXszykbName(sksj: String): String {
        if (sksj.isBlank()) return ""
        return sksj
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotBlank() }
            ?.substringBefore("备注:")
            ?.trim()
            .orEmpty()
    }

    private fun extractTeacherAndClassroomFromSksj(sksj: String): Pair<String?, String?> {
        if (sksj.isBlank()) return Pair(null, null)
        val bracketParts = Regex("\\[([^\\]]+)]")
            .findAll(sksj)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotBlank() }
            .toList()

        var teacher: String? = null
        var classroom: String? = null
        for (part in bracketParts) {
            val isWeekLike = part.contains("周") || part.contains("Week", ignoreCase = true)
            val isPeriodLike = part.contains("节")
            if (isWeekLike || isPeriodLike) continue
            if (classroom == null && looksLikeClassroom(part)) {
                classroom = part
                continue
            }
            if (teacher == null && !looksLikeClassroom(part)) {
                teacher = part
            }
        }
        return Pair(teacher, classroom)
    }

    private fun looksLikeClassroom(text: String): Boolean {
        if (text.isBlank()) return false
        if (text.contains("田径场") || text.contains("实验室") || text.contains("教室")) return true
        if (text.matches(Regex("^[A-Za-z]\\d{2,}.*$"))) return true
        if (text.matches(Regex("^[TGHKAtghka]?\\d{3,}.*$"))) return true
        if (text.contains("楼") || text.contains("馆") || text.contains("场")) return true
        return false
    }

    private fun extractCourseCodeFromRwh(rwh: String): String {
        if (rwh.isBlank()) return ""
        val parts = rwh.split("-")
        if (parts.size >= 5) return parts[3].trim()
        return ""
    }

    private fun parseWeeksFromZc(zc: String, weekHint: Int?): List<Int> {
        if (zc.isNotBlank()) {
            val weeks = mutableListOf<Int>()
            for (i in 1 until zc.length) {
                if (zc[i] == '1') weeks.add(i)
            }
            if (weeks.isNotEmpty()) return weeks
        }
        return if (weekHint != null) listOf(weekHint) else emptyList()
    }

    private fun extractTeacher(kc: org.json.JSONObject, courseName: String?, kbxx: String): String? {
        val keys = listOf("SKJS", "JSXM", "RKJS", "JS", "JSMC", "JSMC1", "JSMC2")
        for (key in keys) {
            val v = kc.optString(key, "").trim()
            if (v.isNotEmpty()) return v
        }
        val lines = kbxx.split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.contains("[") && it.contains("]") }
        val cleaned = if (courseName.isNullOrBlank()) {
            lines
        } else {
            lines.filterNot { it.replace(" ", "") == courseName.replace(" ", "") }
        }
        if (cleaned.isNotEmpty()) {
            val raw = cleaned.joinToString(" / ")
            return raw.replace(Regex("^(教师|老师|Teacher)[:： ]*"), "").trim()
        }
        return null
    }

    private fun extractSelectedTeacher(subject: org.json.JSONObject): String? {
        val keys = listOf(
            "DGJSMC", "dgjsmc",
            "SKJS", "SKJSXM", "SKJSMC", "SKJSXX",
            "JSXM", "JSMC", "RKJS", "JS",
            "skjs", "skjsxm", "skjsmc", "skjsxx",
            "jsxm", "jsmc", "rkjs", "js"
        )
        for (key in keys) {
            val v = subject.optString(key, "").trim()
            if (v.isNotEmpty()) return v
        }
        return null
    }

    private fun optStringFirst(subject: org.json.JSONObject, keys: List<String>): String {
        for (key in keys) {
            val v = subject.optString(key, "").trim()
            if (v.isNotEmpty()) return v
        }
        return ""
    }

    private fun extractYxkcList(jo: JSONObject?): org.json.JSONArray? {
        if (jo == null) return null
        val keys = listOf("yxkcList", "content", "data", "rows", "list")
        for (key in keys) {
            val arr = jo.optJSONArray(key)
            if (arr != null && arr.length() > 0) return arr
        }
        val dataObj = jo.optJSONObject("data")
        if (dataObj != null) {
            for (key in keys) {
                val arr = dataObj.optJSONArray(key)
                if (arr != null && arr.length() > 0) return arr
            }
        }
        val contentObj = jo.optJSONObject("content")
        if (contentObj != null) {
            val it = contentObj.keys()
            while (it.hasNext()) {
                val key = it.next()
                val arr = contentObj.optJSONArray(key) ?: continue
                if (arr.length() == 0) continue
                if (key.contains("yxkc", ignoreCase = true)) {
                    return arr
                }
                val first = arr.optJSONObject(0)
                if (first == null) return arr
                if (first.has("kcmc") || first.has("kcdm") || first.has("dgjsmc") || first.has("DGJSMC")) {
                    return arr
                }
                val scanLimit = minOf(arr.length(), 5)
                for (i in 1 until scanLimit) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (obj.has("kcmc") || obj.has("kcdm") || obj.has("dgjsmc") || obj.has("DGJSMC")) {
                        return arr
                    }
                }
            }
        }
        return null
    }

    internal fun buildTermDisplayName(yearName: String?, termName: String?): String {
        val year = yearName?.trim().orEmpty()
        val term = termName?.trim().orEmpty()
        if (year.isEmpty()) return term
        if (term.isEmpty()) return year
        return if (term.contains(year)) term else "$year $term"
    }

    // ================================================================ 课表时间结构
    @SuppressLint("SimpleDateFormat")
    fun getScheduleStructure(term: TermItem, isUndergraduate: Boolean?, token: EASToken): LiveData<DataState<MutableList<TimePeriodInDay>>> =
        legacyTimetableQuery { getScheduleStructureOnce(term, isUndergraduate, token) }

    suspend fun getScheduleStructureOnce(term: TermItem, isUndergraduate: Boolean?, token: EASToken): DataState<MutableList<TimePeriodInDay>> {
        val selected = term.timetableQueryCopy()
        val undergraduate = isUndergraduate ?: (token.stutype == EASToken.TYPE.UNDERGRAD)
        val studentType = token.getStudentType()
        return withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            readUsingWeek(token, selected,
                api = { requestSchedule(token, selected, undergraduate) },
                web = { requestWebSchedule(token, selected, studentType, undergraduate) }
            )
        }
    }

    private suspend fun requestSchedule(token: EASToken, term: TermItem, isUndergraduate: Boolean): DataState<MutableList<TimePeriodInDay>> {
        try {
            val contentArr = weekContent(token, term, 1)
            val df = SimpleDateFormat("HH:mm", Locale.ROOT)
            val slots: MutableList<TimePeriodInDay?> = mutableListOf()
            for (i in 0 until contentArr.length()) {
                val obj = contentArr.optJSONObject(i) ?: continue
                val jcList = obj.optJSONArray("jcList") ?: continue
                var maxPeriod = 0
                for (j in 0 until jcList.length()) {
                    val jc = jcList.optJSONObject(j) ?: continue
                    val jsjc = jc.optInt("JSJC", 0)
                    if (jsjc > maxPeriod) maxPeriod = jsjc
                }
                if (maxPeriod <= 0) continue
                val defaults = defaultScheduleStructure(
                    isUndergraduate
                )
                if (maxPeriod <= defaults.size) {
                    return DataState(if (isUndergraduate) defaults else defaults.take(maxPeriod).toMutableList())
                }
                while (slots.size < maxPeriod) slots.add(null)
                for (j in 0 until jcList.length()) {
                    val jc = jcList.optJSONObject(j) ?: continue
                    val ks = jc.optInt("KSJC", 0)
                    val js = jc.optInt("JSJC", 0)
                    val count = js - ks + 1
                    val sj = jc.optString("SJ", "")
                    val parts = sj.split("—", "–", "-")
                    if (count <= 0 || parts.size < 2) continue
                    try {
                        val start = df.parse(parts[0].trim()) ?: continue
                        val end = df.parse(parts[1].trim()) ?: continue
                        val totalMinutes = ((end.time - start.time) / 60000L).toInt()
                        if (totalMinutes <= 0) continue
                        val perSlot = totalMinutes / count
                        if (perSlot <= 0) continue
                        for (idx in 0 until count) {
                            val slotStart = (start.time / 60000L).toInt() + perSlot * idx
                            val slotEnd = if (idx == count - 1) {
                                (end.time / 60000L).toInt()
                            } else {
                                (start.time / 60000L).toInt() + perSlot * (idx + 1)
                            }
                            val from = TimeInDay(slotStart / 60, slotStart % 60)
                            val to = TimeInDay(slotEnd / 60, slotEnd % 60)
                            val pos = ks - 1 + idx
                            if (pos in slots.indices) {
                                slots[pos] = TimePeriodInDay(from, to)
                            }
                        }
                    } catch (_: Exception) { LogUtils.w("Failed to parse slot structure") }
                }
                if (slots.any { it != null }) break
            }
            val result = if (slots.isNotEmpty() && slots.all { it != null }) {
                slots.map { it!! }.toMutableList()
            } else {
                val defaults = defaultScheduleStructure(
                    isUndergraduate
                )
                val size = maxOf(slots.size, defaults.size)
                val filled = MutableList(size) { idx ->
                    slots.getOrNull(idx) ?: defaults.getOrNull(idx) ?: defaults.last()
                }
                filled
            }
            return DataState(result)
        } catch (expired: WeekAccessFailure) {
            return expired.failure()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            LogUtils.e("getScheduleStructure: failed, error=${e.message}", e)
            return DataState(defaultScheduleStructure(
                isUndergraduate
            ))
        }
    }

    private suspend fun requestWebSchedule(
        token: EASToken, term: TermItem, studentType: String, undergraduate: Boolean,
    ): DataState<MutableList<TimePeriodInDay>> {
        try {
            val response = checkedJwFormPost(token, "/component/queryKbjg", mapOf(
                    "xn" to term.yearCode,
                    "xq" to term.termCode,
                    "pylx" to studentType
                ), "/authentication/main")
            if (isJwAuthenticationExpired(response)) {
                return DataState(DataState.STATE.NOT_LOGGED_IN, "深圳 Web 会话已失效")
            }
            val schedule = ShenzhenWebAcademicParser.parseScheduleStructure(response.body())
            if (response.statusCode() != 200 || schedule == null) {
                return DataState(DataState.STATE.FETCH_FAILED, "节次结构解析失败")
            }
            val full = if (undergraduate) {
                CampusDefaultSchedule.completeDefaultPrefix(EASToken.Campus.SHENZHEN, schedule)
            } else null
            return DataState(full ?: schedule, DataState.STATE.SUCCESS)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            return DataState(DataState.STATE.FETCH_FAILED, error.message)
        }
    }

    @SuppressLint("SimpleDateFormat")
    private fun defaultScheduleStructure(isUndergraduate: Boolean): MutableList<TimePeriodInDay> {
        // 本科生作息收敛到 [CampusDefaultSchedule]，避免再持有一份会漂移的副本。
        if (isUndergraduate) {
            return CampusDefaultSchedule.undergraduate(EASToken.Campus.SHENZHEN)
        }
        val slots = listOf(
            "08:00" to "08:50", "08:55" to "09:45",
            "10:00" to "10:50", "10:55" to "11:45",
            "14:00" to "14:50", "14:55" to "15:45",
            "16:00" to "16:50", "16:55" to "17:45",
            "18:45" to "19:35", "19:40" to "20:30",
            "20:45" to "21:35", "21:40" to "22:30"
        )
        val df = SimpleDateFormat("HH:mm", Locale.ROOT)
        return slots.map { (s, e) ->
            val from = Calendar.getInstance().also { c -> c.timeInMillis = df.parse(s)!!.time }
            val to = Calendar.getInstance().also { c -> c.timeInMillis = df.parse(e)!!.time }
            TimePeriodInDay(TimeInDay(from), TimeInDay(to))
        }.toMutableList()
    }

    private fun extractSessionHint(kbxx: String): String? {
        if (kbxx.isBlank()) return null
        val firstLine = kbxx.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() } ?: return null
        val bracket = Regex("\\[([^\\]]+)]")
        for (match in bracket.findAll(firstLine)) {
            val content = match.groupValues.getOrNull(1)?.trim() ?: continue
            val cleaned = content.removeSuffix(".").removeSuffix("．").trim()
            if (cleaned.isBlank()) continue
            if (!isLikelyClassroomToken(cleaned)) {
                return cleaned
            }
        }
        return null
    }

    private fun composeCourseDisplayName(
        canonicalName: String?,
        fallbackName: String,
        sessionHint: String?
    ): String {
        val baseName = if (!canonicalName.isNullOrBlank()) canonicalName else fallbackName
        if (sessionHint.isNullOrBlank()) return baseName
        // 如果 baseName 已经包含 sessionHint，不再重复拼接
        if (baseName.contains(sessionHint)) return baseName
        return "$baseName [$sessionHint]"
    }

    private fun normalizedCourseName(kbxx: String): String {
        if (kbxx.isBlank()) return ""
        val firstLine = kbxx.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() } ?: return ""
        // 去掉所有 []
        return firstLine.replace(Regex("\\[[^\\]]*]"), "").trim()
    }

    private suspend fun fetchDaySchedule(
        token: EASToken,
        date: String
    ): List<DayScheduleItem> {
        return try {
            val body = """{"nyr":"$date"}"""
            val resp = checkedJsonPost(token, "/app/kbrcbyapp/querykbrcbyday", body)
            val jo = JsonUtils.getJsonObject(resp.body())
            val content = jo?.optJSONArray("content") ?: return emptyList()
            val result = mutableListOf<DayScheduleItem>()
            for (i in 0 until content.length()) {
                val item = content.optJSONObject(i) ?: continue
                result.add(DayScheduleItem(
                    kcmc = item.optString("KCMC", "").trim(),
                    cdmc = item.optString("CDMC", "").trim(),
                    ksjc = item.optInt("KSJC", -1),
                    jsjc = item.optInt("JSJC", -1),
                    dj = item.optInt("DJ", -1),
                    xqj = item.optInt("XQJ", -1)
                ))
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            LogUtils.e("fetchDaySchedule: failed, error=${e.message}", e)
            emptyList()
        }
    }

    private fun bestDayScheduleRawName(
        daySchedules: List<DayScheduleItem>,
        dow: Int,
        begin: Int,
        end: Int,
        classroom: String
    ): String? {
        val candidates = daySchedules.filter {
            it.xqj == dow && it.ksjc == begin && it.jsjc == end
        }
        if (candidates.isEmpty()) return null
        // 同节多门课时不能拿第一门课的名称覆盖另一门。只有唯一匹配才补全。
        return candidates.filter { classroom.isBlank() || it.cdmc.isBlank() || it.cdmc == classroom }
            .map { it.kcmc }.filter { it.isNotBlank() }.distinct().singleOrNull()
    }

    private data class DayScheduleItem(
        val kcmc: String,
        val cdmc: String,
        val ksjc: Int,
        val jsjc: Int,
        val dj: Int,
        val xqj: Int
    )

    private fun isLikelyClassroomToken(token: String): Boolean {
        val trimmed = token.trim()
        if (trimmed.isBlank()) return false
        // 必须同时包含字母和数字
        val hasLetter = trimmed.any { it.isLetter() && it in '\u0000'..'\u007F' }
        val hasDigit = trimmed.any { it.isDigit() }
        if (!hasLetter || !hasDigit) return false
        // 全部字符必须是 ASCII 字母、数字、-、_
        return trimmed.all { it.isLetterOrDigit() || it == '-' || it == '_' }
    }
}
