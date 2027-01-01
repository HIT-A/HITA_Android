package cn.limpu.hita.data.repository

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.webkit.MimeTypeMap
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.map
import androidx.lifecycle.switchMap
import cn.limpu.hita.data.model.eas.*
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.data.source.dao.ScoreCacheDao
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.data.source.web.service.EASShenzhenService
import cn.limpu.hita.utils.LiveDataUtils
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.limpu.component.data.DataState
import java.lang.reflect.Type
import java.util.*
import java.util.concurrent.atomic.AtomicLong
import cn.limpu.hita.utils.LogUtils
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class EASShenzhenRepository(
    private val shenzhenService: EASShenzhenService,
    private val easPreferenceSource: EasPreferenceSource,
    private val scoreCacheDao: ScoreCacheDao,
    private val gson: Gson,
    private val appContext: Context,
    private val courseSelectionExecutionTokens: CourseSelectionExecutionTokenStore,
    private val tokenStateLock: Any,
    private val authEpoch: AtomicLong,
    private val publishEasToken: (EASToken) -> Unit,
    private val nextCredentialScopeGeneration: () -> Long,
    private val scoreCacheOwnerKey: (EASToken) -> String?,
) : ShenzhenCourseSelectionGateway {
    private val querySessionState = easPreferenceSource.querySessionState
    private val queryCoordinator = EasQueryCoordinator.forSession(querySessionState)
    private val shenzhenGradeCourseListType = object : TypeToken<List<ShenzhenGradeCourse>>() {}.type
    private val shenzhenTrainingPlanListType = object : TypeToken<List<ShenzhenTrainingPlan>>() {}.type

    companion object {
        private const val JW_DIRECT_BASE_URL = "https://jw.hitsz.edu.cn"
        private const val JW_PROXY_BASE_URL = "https://jw-hitsz-edu-cn.hitsz.edu.cn"
        private const val SCORE_CACHE_RETENTION_MS = 365L * 24L * 60L * 60L * 1000L
    }
    private val selectionBatchContexts = java.util.concurrent.ConcurrentHashMap<String, cn.limpu.hita.data.model.eas.CourseSelectionSubmissionContext>()

    override suspend fun prepareBatch(job: CourseSelectionJob): String? = withContext(Dispatchers.IO) {
        val contextGateway = shenzhenService as? cn.limpu.hita.data.source.web.eas.ShenzhenSelectionContextGateway
            ?: return@withContext null
        val token = courseSelectionExecutionTokens.requireToken(job)
        val term = TermItem(job.termYearCode, job.termYearCode, job.termCode, "")
        val batch = contextGateway.fetchSelectionBatchContextOnce(token, term, job.courses.first().poolCode)
            ?: return@withContext "网络异常，未能确认教务选课开放状态，本次未提交任何课程"
        if (batch.authRequired) {
            return@withContext "深圳 Web 会话已失效，请重新登录后再选课"
        }
        batch.errorMessage?.let { rawError ->
            val sanitized = cn.limpu.hita.data.model.eas.CourseSelectionMessageSanitizer.sanitize(rawError)
            return@withContext sanitized.ifBlank { "教务选课查询暂不可用，本次未提交任何课程" }
        }
        if (!batch.httpOk) {
            return@withContext "教务选课服务暂不可用，本次未提交任何课程"
        }
        batch.submissionContext?.let { selectionBatchContexts[job.id] = it }
        val availability = batch.availability
        val open = availability?.isOpenForSelection
        when (open) {
            true -> null
            false -> {
                val rawMessage = availability.serverExplanation
                val fallback = if (!availability.startsAt.isNullOrBlank() && !availability.endsAt.isNullOrBlank()) {
                    "当前不在选课开放时间内（开放时段：${availability.startsAt} 至 ${availability.endsAt}），本次未提交任何课程"
                } else {
                    "当前不在选课开放时间内，本次未提交任何课程"
                }
                val message = rawMessage
                    ?.let { cn.limpu.hita.data.model.eas.CourseSelectionMessageSanitizer.sanitize(it) }
                    ?.takeIf { it.isNotBlank() }
                    ?: fallback
                message
            }
            null -> "教务未确认当前选课开放状态，当前仅可浏览，本次未提交任何课程"
        }
    }

    override suspend fun beginExecution(
        job: CourseSelectionJob,
        owner: Any
    ) {
        withContext(Dispatchers.IO) {
            courseSelectionExecutionTokens.begin(job, owner)
        }
    }

    override suspend fun endExecution(
        job: CourseSelectionJob,
        owner: Any
    ) {
        selectionBatchContexts.remove(job.id)
        withContext(Dispatchers.IO) {
            courseSelectionExecutionTokens.end(job.id, owner)
        }
    }

    override suspend fun submitOnce(
        job: CourseSelectionJob,
        course: CourseSelectionJobCourse
    ): CourseSelectionCourseResult = withContext(Dispatchers.IO) {
        val token = courseSelectionExecutionTokens.requireToken(job)
        val contextGateway = shenzhenService as? cn.limpu.hita.data.source.web.eas.ShenzhenSelectionContextGateway
        if (contextGateway != null) {
            contextGateway.submitShenzhenCourseOnceWithContext(
                token, job, course, selectionBatchContexts[job.id],
            )
        } else {
            shenzhenService.submitShenzhenCourseOnce(token, job, course)
        }
    }

    override suspend fun submitOnceWithFilters(
        job: CourseSelectionJob,
        course: CourseSelectionJobCourse,
        filterOverrides: Map<String, String>,
    ): CourseSelectionCourseResult {
        if (filterOverrides.isEmpty()) return submitOnce(job, course)
        val token = withContext(Dispatchers.IO) { courseSelectionExecutionTokens.requireToken(job) }
        val contextGateway = shenzhenService as? cn.limpu.hita.data.source.web.eas.ShenzhenSelectionContextGateway
        val base = selectionBatchContexts[job.id]
        if (contextGateway != null && base != null) {
            val merged = base.copy(
                filtersConflictingCourses = filterOverrides["p_sfhlctkc"] ?: base.filtersConflictingCourses,
                filtersCapacityLimitedCourses = filterOverrides["p_sfhllrlkc"] ?: base.filtersCapacityLimitedCourses,
            )
            return withContext(Dispatchers.IO) {
                contextGateway.submitShenzhenCourseOnceWithContext(token, job, course, merged)
            }
        }
        return submitOnce(job, course)
    }

    override suspend fun selectedRequestIds(job: CourseSelectionJob): Set<String> =
        withContext(Dispatchers.IO) {
            shenzhenService.getShenzhenSelectedRequestIdsOnce(
                courseSelectionExecutionTokens.requireToken(job),
                job
            )
        }

    internal fun currentCourseSelectionCredentialScopeGeneration(): Long =
        synchronized(tokenStateLock) {
            val token = easPreferenceSource.getEasToken()
            require(token.campus == EASToken.Campus.SHENZHEN) {
                "Course selection is available for Shenzhen only"
            }
            require(token.hasShenzhenWebSession()) {
                "A Shenzhen Web session is required"
            }
            if (token.sessionGeneration <= 0L) {
                token.sessionGeneration = nextCredentialScopeGeneration()
                authEpoch.set(token.sessionGeneration)
                easPreferenceSource.saveEasToken(token)
                publishEasToken(token)
            }
            token.sessionGeneration
        }
    fun isSubjectMetaSupported(campus: EASToken.Campus = easPreferenceSource.getEasToken().campus): Boolean {
        return campus == EASToken.Campus.SHENZHEN
    }

    fun hasShenzhenWebSession(): Boolean {
        return easPreferenceSource.getEasToken().hasShenzhenWebSession()
    }

    fun getShenzhenWebTerms(): LiveData<DataState<List<TermItem>>> {
        return shenzhenService.getShenzhenWebTerms(easPreferenceSource.getEasToken())
    }

    fun queryShenzhenAvailableCourses(
        term: TermItem,
        pool: ShenzhenSelectionPool,
        keyword: String,
        page: Int,
        pageSize: Int = 20,
        filters: cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters = cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters(),
    ): LiveData<DataState<ShenzhenCourseCatalogPage>> {
        val token = easPreferenceSource.getEasToken()
        val ownerKey = scoreCacheOwnerKey(token)
            ?: return shenzhenService.queryShenzhenAvailableCoursesWithFilters(
                token, term, pool, keyword, page, pageSize, filters
            )
        return getCachedPayload(
            scope = EasQueryScope.from(token),
            ownerKey = ownerKey,
            cacheKey = "catalog:available:${term.id}:${pool.name}:$keyword:$page:$pageSize:${filters.cacheKeyFragment}",
            payloadType = ShenzhenCourseCatalogPage::class.java,
            canRefreshRemotely = token.isLogin(),
            remote = {
                shenzhenService.queryShenzhenAvailableCoursesWithFilters(
                    token, term, pool, keyword, page, pageSize, filters
                )
            },
        )
    }

    fun queryShenzhenSchoolCourses(
        term: TermItem,
        studentType: String,
        keyword: String,
        page: Int,
        pageSize: Int = 20
    ): LiveData<DataState<ShenzhenCourseCatalogPage>> {
        val token = easPreferenceSource.getEasToken()
        val ownerKey = scoreCacheOwnerKey(token)
            ?: return shenzhenService.queryShenzhenSchoolCourses(
                token, term, studentType, keyword, page, pageSize
            )
        return getCachedPayload(
            scope = EasQueryScope.from(token),
            ownerKey = ownerKey,
            cacheKey = "catalog:school:${term.id}:$studentType:$keyword:$page:$pageSize",
            payloadType = ShenzhenCourseCatalogPage::class.java,
            canRefreshRemotely = token.isLogin(),
            remote = {
                shenzhenService.queryShenzhenSchoolCourses(
                    token, term, studentType, keyword, page, pageSize
                )
            },
        )
    }

    fun getShenzhenCourseRecommendations(
        term: TermItem,
        pools: List<ShenzhenSelectionPool>,
        options: ShenzhenRecommendationOptions
    ): LiveData<DataState<ShenzhenCourseRecommendationResult>> {
        val token = easPreferenceSource.getEasToken()
        return shenzhenService.getShenzhenCreditProgress(
            token,
            selectedTerm = null,
            includeDetails = false,
            includeCourseRecords = true,
            trackCoursesOnly = false,
        ).switchMap { progressState ->
            val progress = progressState.data
            val hasRecommendationRequirements = progress?.categories?.any { requirement ->
                requirement.name.contains("跨专业发展") ||
                    requirement.name.contains("文理通识")
            } == true
            if (progressState.state == DataState.STATE.SUCCESS &&
                progress != null && hasRecommendationRequirements
            ) {
                shenzhenService.getShenzhenCourseRecommendations(
                    token,
                    term,
                    pools,
                    options,
                    progress.categories
                )
            } else if (progressState.state == DataState.STATE.SUCCESS) {
                LiveDataUtils.getMutableLiveData(
                    DataState<ShenzhenCourseRecommendationResult>(
                        DataState.STATE.FETCH_FAILED,
                        "教务系统未返回跨专业或文理通识学分要求"
                    )
                )
            } else {
                LiveDataUtils.getMutableLiveData(
                    DataState<ShenzhenCourseRecommendationResult>(
                        progressState.state,
                        progressState.message
                    )
                )
            }
        }
    }

    fun getShenzhenSelectedCourses(
        term: TermItem
    ): LiveData<DataState<List<ShenzhenCourseCatalogItem>>> =
        shenzhenService.getShenzhenSelectedCourses(easPreferenceSource.getEasToken(), term)

    fun getShenzhenRecommendationTracks(): LiveData<DataState<List<ShenzhenRecommendationTrack>>> {
        return shenzhenService.getShenzhenCreditProgress(
            easPreferenceSource.getEasToken(),
            selectedTerm = null,
            includeDetails = true,
            includeCourseRecords = false,
            trackCoursesOnly = true
        ).map { state ->
            val tracks = state.data?.groups.orEmpty()
                .filter { group -> group.name.contains("轨道") && group.courses.isNotEmpty() }
                .map { group ->
                    ShenzhenRecommendationTrack(
                        id = group.id,
                        name = group.name,
                        courseCodes = group.courses.asSequence()
                            .map { it.courseCode.trim().uppercase(Locale.ROOT) }
                            .filter { it.isNotBlank() }
                            .toSet(),
                        compulsoryCourseCodes = group.courses.asSequence()
                            .filter { it.courseNature.contains("必修") }
                            .map { it.courseCode.trim().uppercase(Locale.ROOT) }
                            .filter { it.isNotBlank() }
                            .toSet()
                    )
                }
            DataState(tracks, state.state).apply { message = state.message }
        }
    }

    fun getShenzhenCourseAttachments(
        course: ShenzhenCourseCatalogItem
    ): LiveData<DataState<List<ShenzhenCourseAttachment>>> {
        return shenzhenService.getShenzhenCourseAttachments(
            easPreferenceSource.getEasToken(),
            course.courseId,
            course.taskNumber
        )
    }

    fun getShenzhenGradeCourses(
        term: TermItem
    ): LiveData<DataState<List<ShenzhenGradeCourse>>> {
        val token = easPreferenceSource.getEasToken()
        val ownerKey = scoreCacheOwnerKey(token)
            ?: return shenzhenService.getShenzhenGradeCourses(token, term)
        return getCachedPayload(
            scope = EasQueryScope.from(token),
            ownerKey = ownerKey,
            cacheKey = "grade-courses:${term.id}",
            payloadType = shenzhenGradeCourseListType,
            canRefreshRemotely = token.isLogin(),
            remote = { shenzhenService.getShenzhenGradeCourses(token, term) }
        )
    }

    fun getShenzhenGradeAnalysis(
        course: ShenzhenGradeCourse
    ): LiveData<DataState<ShenzhenGradeAnalysis>> {
        val token = easPreferenceSource.getEasToken()
        val ownerKey = scoreCacheOwnerKey(token)
            ?: return shenzhenService.getShenzhenGradeAnalysis(token, course)
        return getCachedPayload(
            scope = EasQueryScope.from(token),
            ownerKey = ownerKey,
            cacheKey = gradeAnalysisCacheKey(course),
            payloadType = ShenzhenGradeAnalysis::class.java,
            canRefreshRemotely = token.isLogin(),
            remote = { shenzhenService.getShenzhenGradeAnalysis(token, course) }
        )
    }

    private fun gradeAnalysisCacheKey(course: ShenzhenGradeCourse): String {
        return listOf(
            "grade-analysis",
            course.termCode,
            course.taskId,
            course.courseCode,
        ).joinToString(":")
    }

    private fun <T : Any> getCachedPayload(
        scope: EasQueryScope,
        ownerKey: String,
        cacheKey: String,
        payloadType: Type,
        canRefreshRemotely: Boolean,
        acceptGradeUpdate: Boolean = false,
        remote: () -> LiveData<DataState<T>>,
    ): LiveData<DataState<T>> {
        val result = MediatorLiveData<DataState<T>>()
        val ticket = ScoreQueryCoordinator.forSession(querySessionState).begin(ownerKey, "detail|$cacheKey")
        val cacheRevision = AtomicLong()
        fun isCurrent(): Boolean {
            val current = querySessionState.current()
            return scope == current || acceptGradeUpdate && scope.copy(grade = current.grade) == current
        }

        queryCoordinator.applicationScope.launch {
            val cached = try {
                if (queryCoordinator.cleanOwnerSync(ownerKey, scoreCacheDao) && isCurrent()) {
                    scoreCacheDao.getDetailSync(ownerKey, cacheKey)?.let { row ->
                        gson.fromJson<T>(row.payloadJson, payloadType)?.let { payload -> payload to row.cachedAt }
                    }
                } else null
            } catch (error: Exception) {
                LogUtils.w("EAS detail cache read failed: ${error.javaClass.simpleName}")
                null
            }

            Handler(Looper.getMainLooper()).post {
                if (!isCurrent()) return@post
                fun fallback(failure: DataState<T>): DataState<T> {
                    if (queryCoordinator.hasPendingCleanup(ownerKey)) return failure
                    val (payload, fetchedAt) = cached ?: return failure
                    val reason = if (failure.stateRetried.endsWithoutData()) failure.stateRetried else failure.state
                    return DataState(payload).setFromCache(true)
                        .setStale(fetchedAt, failure.message).setRetryState(reason)
                }

                if (!canRefreshRemotely) {
                    result.value = fallback(DataState(DataState.STATE.NOT_LOGGED_IN))
                    return@post
                }
                cached?.takeUnless { queryCoordinator.hasPendingCleanup(ownerKey) }?.let { (payload, fetchedAt) ->
                    result.value = DataState(payload).setFromCache(true).apply { cachedAtMillis = fetchedAt }
                }
                if (!isCurrent()) return@post
                val remoteSource = remote()
                result.addSource(remoteSource) { state ->
                    if (!isCurrent()) return@addSource
                    val payload = state.data
                    when {
                        state.state.endsWithoutData() || state.stateRetried.endsWithoutData() ->
                            result.value = fallback(state)
                        state.state != DataState.STATE.SUCCESS || payload == null ||
                            (payload is ShenzhenCreditProgress && payload.loadingDetails) -> {
                            if (cached == null) result.value = state
                        }
                        else -> {
                            result.value = state
                            val revision = cacheRevision.incrementAndGet()
                            queryCoordinator.applicationScope.launch {
                                try {
                                    if (queryCoordinator.cleanOwnerSync(ownerKey, scoreCacheDao)) {
                                        saveScoreDetailCache(ownerKey, cacheKey, payload) {
                                            isCurrent() && !queryCoordinator.hasPendingCleanup(ownerKey) &&
                                                ticket?.isCurrent() == true && cacheRevision.get() == revision
                                        }
                                    }
                                } catch (error: Exception) {
                                    LogUtils.w("EAS detail cache save failed: ${error.javaClass.simpleName}")
                                }
                            }
                        }
                    }
                }
            }
        }
        return result
    }

    private fun saveScoreDetailCache(ownerKey: String, cacheKey: String, payload: Any, canSave: () -> Boolean) {
        val cachedAt = System.currentTimeMillis()
        scoreCacheDao.saveDetailIfCurrentSync(
            ScoreDetailCacheEntity(
                ownerKey = ownerKey,
                cacheKey = cacheKey,
                payloadJson = gson.toJson(payload),
                cachedAt = cachedAt,
            ), cachedAt - SCORE_CACHE_RETENTION_MS, canSave,
        )
    }

    fun getShenzhenHistoricalTeacherFailureRates(
        referenceTerm: TermItem,
        studentType: String,
        referenceCourse: ShenzhenCourseCatalogItem,
        yearsBack: Int = 2
    ): LiveData<DataState<ShenzhenHistoricalFailureReport>> {
        return shenzhenService.getShenzhenHistoricalTeacherFailureRates(
            easPreferenceSource.getEasToken(),
            referenceTerm,
            studentType,
            referenceCourse,
            yearsBack
        )
    }

    fun getShenzhenTrainingPlans(): LiveData<DataState<List<ShenzhenTrainingPlan>>> {
        val token = easPreferenceSource.getEasToken()
        val ownerKey = scoreCacheOwnerKey(token)
            ?: return shenzhenService.getShenzhenTrainingPlans(token)
        return getCachedPayload(
            scope = EasQueryScope.from(token),
            ownerKey = ownerKey,
            cacheKey = "training-plans",
            payloadType = shenzhenTrainingPlanListType,
            canRefreshRemotely = token.isLogin(),
            // 查询会把“2024级”等年级值规范化。保留账号、会话与培养类型校验。
            acceptGradeUpdate = true,
            remote = { shenzhenService.getShenzhenTrainingPlans(token) },
        )
    }

    fun getShenzhenCreditProgress(term: TermItem? = null): LiveData<DataState<ShenzhenCreditProgress>> {
        val token = easPreferenceSource.getEasToken()
        val ownerKey = scoreCacheOwnerKey(token)
            ?: return shenzhenService.getShenzhenCreditProgress(
                token,
                selectedTerm = term,
                includeDetails = true,
                includeCourseRecords = true,
                trackCoursesOnly = false,
            )
        return getCachedPayload(
            scope = EasQueryScope.from(token),
            ownerKey = ownerKey,
            cacheKey = "credit-progress:${term?.id ?: "current"}",
            payloadType = ShenzhenCreditProgress::class.java,
            canRefreshRemotely = token.isLogin(),
            acceptGradeUpdate = true,
            remote = {
                shenzhenService.getShenzhenCreditProgress(
                    token,
                    selectedTerm = term,
                    includeDetails = true,
                    includeCourseRecords = true,
                    trackCoursesOnly = false,
                )
            },
        )
    }

    fun getShenzhenTrainingPlanCourses(
        plan: ShenzhenTrainingPlan
    ): LiveData<DataState<ShenzhenTrainingPlanDetail>> {
        return shenzhenService.getShenzhenTrainingPlanCourses(
            easPreferenceSource.getEasToken(),
            plan
        )
    }

    fun downloadShenzhenCourseAttachment(attachment: ShenzhenCourseAttachment): Long {
        val token = easPreferenceSource.getEasToken()
        check(token.hasShenzhenWebSession()) { "深圳 Web 会话不可用" }
        val baseUrl = if (token.webBaseUrl?.trimEnd('/') == JW_PROXY_BASE_URL) {
            JW_PROXY_BASE_URL
        } else {
            JW_DIRECT_BASE_URL
        }
        val uri = when (attachment.kind) {
            ShenzhenCourseAttachmentKind.COURSE_DESCRIPTION -> {
                check(attachment.serverPath.isNotBlank()) { "课程简介缺少文件路径" }
                Uri.parse("$baseUrl/kck/kcxxwh/downkcjjFj").buildUpon()
                    .appendQueryParameter("sname", attachment.serverPath)
                    .appendQueryParameter("fname", attachment.name)
                    .build()
            }
            ShenzhenCourseAttachmentKind.CHINESE_SYLLABUS,
            ShenzhenCourseAttachmentKind.ENGLISH_SYLLABUS -> {
                check(attachment.courseId.isNotBlank()) { "课程大纲缺少课程标识" }
                val flag = if (
                    attachment.kind == ShenzhenCourseAttachmentKind.CHINESE_SYLLABUS
                ) "zwfj" else "ywfj"
                Uri.parse("$baseUrl/kck/kcxxwh/downFj").buildUpon()
                    .appendQueryParameter("kcid", attachment.courseId)
                    .appendQueryParameter("fjflag", flag)
                    .appendQueryParameter("downFlag", "")
                    .build()
            }
        }
        val fileName = attachment.name
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\u0000-\\u001f/:*?\"<>|]"), "_")
            .trim()
            .ifBlank { "课程附件" }
        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
        val cookies = token.webCookies.entries
            .filter { it.key.isNotBlank() && it.value.isNotBlank() }
            .joinToString("; ") { "${it.key}=${it.value}" }
        val request = DownloadManager.Request(uri)
            .setTitle(fileName)
            .setDescription("正在下载 $fileName")
            .setMimeType(mimeType)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            .addRequestHeader("Referer", "$baseUrl/Xsxk/query/1")
        if (cookies.isNotBlank()) {
            request.addRequestHeader("Cookie", cookies)
        }
        val manager = appContext.getSystemService(DownloadManager::class.java)
            ?: error("系统下载服务不可用")
        return manager.enqueue(request)
    }
}
