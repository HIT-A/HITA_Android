package cn.limpu.hita.data.repository

import android.app.Application
import android.app.DownloadManager
import android.net.Uri
import android.os.Environment
import android.os.Handler
import javax.inject.Inject
import javax.inject.Singleton
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import androidx.annotation.WorkerThread
import androidx.lifecycle.LiveData
import androidx.lifecycle.liveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.map
import androidx.lifecycle.switchMap
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.limpu.component.data.DataState
import cn.limpu.hita.R
import cn.limpu.hita.BuildConfig
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.source.web.eas.BenbuGateway
import cn.limpu.hita.data.model.eas.*
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.data.source.preference.hasTeachingIdentity
import cn.limpu.hita.data.source.preference.EasCredential
import cn.limpu.hita.data.source.preference.EasCredentialStore
import cn.limpu.hita.data.source.preference.TimetablePreferenceSource
import cn.limpu.hita.data.source.dao.ClassroomCacheDao
import cn.limpu.hita.data.source.dao.EventItemDao
import cn.limpu.hita.data.source.dao.ScoreCacheDao
import cn.limpu.hita.data.source.dao.SubjectDao
import cn.limpu.hita.data.source.dao.TimetableDao
import cn.limpu.hita.data.source.dao.TimetableGroupDao
import cn.limpu.hita.data.source.web.service.EASService
import cn.limpu.hita.data.source.web.service.EASScoreSummaryService
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustAccess
import cn.limpu.hita.data.source.web.service.EASShenzhenService
import cn.limpu.hita.data.model.classroom.BuildingItem
import cn.limpu.hita.data.model.classroom.ClassroomItem
import cn.limpu.hita.utils.LiveDataUtils
import cn.limpu.hita.utils.TimeTools.getDateAtWOT
import cn.limpu.hita.utils.TermNameFormatter
import cn.limpu.hita.utils.TermUtils
import cn.limpu.hita.utils.CourseCodeUtils
import cn.limpu.hita.utils.ColorTools
import cn.limpu.hita.utils.CourseNameUtils
import java.sql.Timestamp
import java.lang.reflect.Type
import java.util.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.security.SecureRandom
import cn.limpu.hita.utils.LogUtils
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.collect
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface EasRepositoryWiringEntryPoint {
    fun easRepository(): EASRepository
    fun teachingEvaluationSessionManager(): TeachingEvaluationSessionManager
    fun appDatabase(): AppDatabase
    fun eventItemDao(): EventItemDao
    fun scoreCacheDao(): ScoreCacheDao
    fun timetableSnapshotStore(): TimetableSnapshotStore
    fun timetableMutationLock(): TimetableMutationLock
}

/** Source construction stays at the repository boundary, including its session-refresh callbacks. */
internal class EasRepositoryServiceFactories(
    val shenzhen: (
        (EASToken) -> Unit,
        (EASToken.Campus, String?) -> EasCredential?,
        (EASToken, String?, Map<String, String>) -> Unit,
    ) -> EASShenzhenService = LegacyEasRepositorySourceFactory::shenzhen,
    val benbu: ((EASToken) -> Unit) -> EASService = LegacyEasRepositorySourceFactory::benbu,
    val weihai: ((EASToken) -> Unit) -> EASService = LegacyEasRepositorySourceFactory::weihai,
)

@Singleton
class EASRepository @Inject internal constructor(
    application: Application,
    private val easPreferenceSource: EasPreferenceSource,
    private val easCredentialStore: EasCredentialStore,
    private val timetablePreferenceSource: TimetablePreferenceSource,
    private val timetableChangeStore: TimetableChangeStore,
    private val timetableMutationLock: TimetableMutationLock,
    private val database: AppDatabase,
    private val eventItemDao: EventItemDao,
    private val timetableDao: TimetableDao,
    private val subjectDao: SubjectDao,
    private val classroomCacheDao: ClassroomCacheDao,
    private val scoreCacheDao: ScoreCacheDao,
    private val timetableGroupDao: TimetableGroupDao,
    private val examImportRepository: ExamImportRepository,
    private val timetableSnapshotStore: TimetableSnapshotStore,
    private val gson: Gson,
    private val timetableImportGrouping: TimetableImportGrouping,
    serviceFactories: EasRepositoryServiceFactories,
) : ShenzhenCourseSelectionGateway {
    /** Explicit dependency seam retained for repository/source contract harnesses. */
    internal constructor(
        application: Application,
        easPreferenceSource: EasPreferenceSource,
        easCredentialStore: EasCredentialStore,
        timetablePreferenceSource: TimetablePreferenceSource,
        timetableChangeStore: TimetableChangeStore,
        timetableMutationLock: TimetableMutationLock,
        database: AppDatabase,
        serviceFactories: EasRepositoryServiceFactories,
    ) : this(
        application, easPreferenceSource, easCredentialStore, timetablePreferenceSource,
        timetableChangeStore, timetableMutationLock, database,
        database.eventItemDao(), database.timetableDao(), database.subjectDao(),
        database.classroomCacheDao(), database.scoreCacheDao(),
        database.timetableGroupDao(), ExamImportRepository(database, application),
        TimetableSnapshotStore(application, database), Gson(),
        LegacyTimetableImportGrouping(application, database), serviceFactories,
    )

    private val appContext = application.applicationContext
    private val querySessionState = easPreferenceSource.querySessionState
    private val queryCoordinator = EasQueryCoordinator.forSession(querySessionState)
    private val scoreQueryCoordinator = ScoreQueryCoordinator.forSession(querySessionState)
    private val examReadStore = ExamReadStateStore.forSession(querySessionState, queryCoordinator.applicationScope)
    val examReadState get() = examReadStore.state
    private val tokenStateLock = querySessionState.lock
    private val authEpoch = querySessionState.authEpoch
    private val credentialScopeRandom = SecureRandom()
    private val autoImportInProgress = queryCoordinator.autoImportInProgress
    private var acceptServiceTokenRefresh: Boolean
        get() = querySessionState.acceptServiceRefresh
        set(value) { querySessionState.acceptServiceRefresh = value }
    private val shenzhenService: EASShenzhenService = serviceFactories.shenzhen(
        { token -> saveRefreshedEasToken(token) },
        { campus, username -> easCredentialStore.get(campus, username) },
        ::saveShenzhenApiSession,
    )
    private val benbuService: EASService = serviceFactories.benbu { token ->
        saveRefreshedEasToken(token)
    }
    private val weihaiService: EASService = serviceFactories.weihai { token ->
        saveRefreshedEasToken(token)
    }
    private val weihaiGraduateService: EASService =
        cn.limpu.hita.data.source.web.eas.WeihaiGraduateEASWebSource { token ->
            cn.limpu.hita.data.source.web.eas.graduate.GraduateJsoupTransport(
                token,
                onCookiesUpdated = ::saveRefreshedEasToken,
            )
        }
    private val easTokenLiveData = MutableLiveData(easPreferenceSource.getEasToken())
    private val tokenDeliveryPending = AtomicBoolean(false)
    private val scoreListType = object : TypeToken<List<CourseScoreItem>>() {}.type
    private val courseSelectionExecutionTokens =
        CourseSelectionExecutionTokenStore(easPreferenceSource::getEasToken)

    // ===== 子仓库（按校区/功能拆分，原 EASRepository 方法的实际实现） =====
    private val shenzhenRepository = EASShenzhenRepository(
        shenzhenService = shenzhenService,
        easPreferenceSource = easPreferenceSource,
        scoreCacheDao = scoreCacheDao,
        gson = gson,
        appContext = appContext,
        courseSelectionExecutionTokens = courseSelectionExecutionTokens,
        tokenStateLock = tokenStateLock,
        authEpoch = authEpoch,
        publishEasToken = { publishCurrentToken() },
        nextCredentialScopeGeneration = ::nextCredentialScopeGeneration,
        scoreCacheOwnerKey = ::scoreCacheOwnerKey,
    )
    /**
     * 威海研究生只读课程目录；仅当实际会话是 WEIHAI + GRAD 且数据源实现该服务时可用。
     * 不缓存会话：每次调用都要求调用方传入它捕获的会话，避免账号切换后串用数据。
     */
    private val timetableImportRepository = EASTimetableImportRepository(
        easPreferenceSource = easPreferenceSource,
        eventItemDao = eventItemDao,
        timetableDao = timetableDao,
        subjectDao = subjectDao,
        timetableSnapshotStore = timetableSnapshotStore,
        timetableMutationLock = timetableMutationLock,
        timetableChangeStore = timetableChangeStore,
        timetablePreferenceSource = timetablePreferenceSource,
        appContext = application,
        authEpoch = authEpoch,
        tokenStateLock = tokenStateLock,
        autoImportInProgress = autoImportInProgress,
        captureSession = ::captureQuerySession,
        // 自动同步只消费远程结果，不抢占前台学期查询的缓存写入顺序。
        queryTerms = { it.service.getAllTermsOnce(it.token) },
        applicationScope = queryCoordinator.applicationScope,
        database = database,
        timetableGroupDao = timetableGroupDao,
        examImportRepository = examImportRepository,
        autoGroupImportedTimetable = timetableImportGrouping::autoGroupAfterEasImportSync,
        examReads = examReadStore,
        manualImports = queryCoordinator.manualImports,
    )

    companion object {
        private const val LOGIN_ENRICH_MAX_RETRIES = 3
        private const val LOGIN_ENRICH_RETRY_DELAY_MS = 800L
        private const val JW_DIRECT_BASE_URL = "https://jw.hitsz.edu.cn"
        private const val JW_PROXY_BASE_URL = "https://jw-hitsz-edu-cn.hitsz.edu.cn"
        private const val SCORE_CACHE_RETENTION_MS = 365L * 24L * 60L * 60L * 1000L

    /** 各校区 WebView 会话 cookie 的宿主与 cookie 名（见 [EASToken.hasShenzhenWebSessionCookies]）。 */
    val WEB_SESSION_COOKIE_TARGETS: Map<EASToken.Campus, List<Pair<String, List<String>>>> = mapOf(
        EASToken.Campus.SHENZHEN to listOf(
            "https://jw-hitsz-edu-cn.hitsz.edu.cn" to listOf("SESSION", "JSESSIONID", "route"),
            "https://jw.hitsz.edu.cn" to listOf("SESSION", "JSESSIONID", "route")
        ),
        EASToken.Campus.BENBU to listOf(
            BenbuGateway.TEACHING_BASE to listOf("JSESSIONID", "HIT"),
            BenbuGateway.PORTAL_BASE to listOf("JSESSIONID", "HIT"),
            "https://vpn.hit.edu.cn" to listOf("JSESSIONID", "HIT"),
            "https://ivpn.hit.edu.cn" to listOf("JSESSIONID", "HIT")
        ),
        EASToken.Campus.WEIHAI to listOf(
            "https://webvpn.hitwh.edu.cn" to listOf("JSESSIONID", "route")
        )
    )

        /**
         * WebViewLoginActivity hands the campus-specific extra back in `web_base_url` (Shenzhen,
         * Weihai graduate, Weihai undergraduate direct entry) or `electronic_exp_token`
         * (Benbu, Weihai undergraduate VPN entry). Keep the mapping in one place so interactive
         * and silent renewal authenticate identically.
         *
         * 威海本科有两种入口：走 WebVPN 时沿用历史上的 `electronic_exp_token` 槽位；
         * 校园网直连时该槽位承载教务 base，由 [WeihaiEASWebSource] 解析后决定请求 host。
         * 判据是 base 是否指向直连 host，而不是校区或学生类型——两者都用同一个传参通道。
         */
        fun webSessionLoginMetadata(
            campus: EASToken.Campus,
            studentType: EASToken.TYPE,
            webBaseUrl: String?,
            electronicExpToken: String?,
        ): String = if (campus == EASToken.Campus.SHENZHEN ||
            (campus == EASToken.Campus.WEIHAI && studentType == EASToken.TYPE.GRAD)
        ) {
            webBaseUrl.orEmpty()
        } else if (campus == EASToken.Campus.WEIHAI &&
            isWeihaiDirectEntryBase(webBaseUrl)
        ) {
            // 威海本科直连：优先用 base 覆盖 electronic_exp_token 槽位。
            webBaseUrl.orEmpty()
        } else {
            electronicExpToken.orEmpty()
        }

        /** 是否是把请求指向直连教务的 base（只有校园网直连才会出现）。 */
        private fun isWeihaiDirectEntryBase(webBaseUrl: String?): Boolean {
            val uri = runCatching { java.net.URI(webBaseUrl.orEmpty()) }.getOrNull() ?: return false
            if (uri.scheme?.lowercase() !in setOf("http", "https")) return false
            return uri.host.orEmpty().equals("jwts.hitwh.edu.cn", ignoreCase = true)
        }
    }

    /** Cookie login from a finished WebView session (interactive or silent renewal). */
    fun loginWithWebSession(
        cookiesJson: String,
        webBaseUrl: String?,
        electronicExpToken: String?,
        campus: EASToken.Campus,
        studentType: EASToken.TYPE = EASToken.TYPE.UNDERGRAD,
    ): LiveData<DataState<Boolean>> = login(
        cookiesJson,
        webSessionLoginMetadata(
            campus,
            studentType,
            if (campus == EASToken.Campus.SHENZHEN) {
                preferredShenzhenWebBaseUrl(webBaseUrl)
            } else {
                webBaseUrl
            },
            electronicExpToken,
        ),
        campus,
        studentType,
    )

    /**
     * 深圳登录落库时优先记录直连教务 base。
     *
     * 调用方（WebView 登录页）在直连模式下已把 `https://jw.hitsz.edu.cn` 交回来，这里直接沿用；
     * 只有调用方没给 base 且内置 aTrust 通道当前已连接时，才补上直连 base —— 否则合并已存 token
     * 时会把旧的代理 base 填回来，数据层就会拿着直连会话去打代理域。
     * 通道未连接、构建未启用或状态读取失败时保持原值，回退到既有代理链路。
     */
    private fun preferredShenzhenWebBaseUrl(webBaseUrl: String?): String? {
        if (!webBaseUrl.isNullOrBlank()) return webBaseUrl
        if (!BuildConfig.ATRUST_SDK_ENABLED) return webBaseUrl
        val connected = runCatching {
            ShenzhenATrustAccess.manager(appContext).isConnected
        }.getOrElse { error ->
            LogUtils.w(
                "Shenzhen aTrust state unavailable for web login metadata: " +
                    error.javaClass.simpleName
            )
            false
        }
        return if (connected) {
            LogUtils.d("Shenzhen web login recorded direct base from aTrust channel")
            JW_DIRECT_BASE_URL
        } else {
            webBaseUrl
        }
    }

    init {
        runCatching { easCredentialStore.migrateLegacyIfNeeded(easPreferenceSource) }
        queryCoordinator.replayPendingCleanup(scoreCacheDao)
    }

    /**
     * 三校区教务策略入口。
     *
     * UI 和导入流程只依赖 EASService 的统一模型；具体校区的登录方式、
     * HTML/JSON 字段、WebVPN 地址都应留在对应 WebSource 内部。
     */
    private fun getService(campus: EASToken.Campus, studentType: EASToken.TYPE): EASService {
        return when (campus) {
            EASToken.Campus.SHENZHEN -> shenzhenService
            EASToken.Campus.BENBU -> benbuService
            EASToken.Campus.WEIHAI -> if (studentType == EASToken.TYPE.GRAD) weihaiGraduateService else weihaiService
        }
    }

    /**
     * 获取当前校区
     * 用于UI层根据校区特性做不同的显示处理
     *
     * 注意：不同校区的差异：
     * - 深圳校区：考试无期中期末分类，所有考试都显示为"期末"
     * - 本部：有明确的期中期末分类
     * - 威海：暂不支持考试查询
     */
    fun getCurrentCampus(): EASToken.Campus {
        return easPreferenceSource.getEasToken().campus
    }

    // ===== 委托给 shenzhenRepository =====
    override suspend fun prepareBatch(job: CourseSelectionJob): String? =
        shenzhenRepository.prepareBatch(job)
    override suspend fun beginExecution(job: CourseSelectionJob,
        owner: Any) = shenzhenRepository.beginExecution(job, owner)
    override suspend fun endExecution(job: CourseSelectionJob,
        owner: Any) = shenzhenRepository.endExecution(job, owner)
    override suspend fun submitOnce(job: CourseSelectionJob,
        course: CourseSelectionJobCourse): CourseSelectionCourseResult = shenzhenRepository.submitOnce(job, course)
    override suspend fun submitOnceWithFilters(
        job: CourseSelectionJob,
        course: CourseSelectionJobCourse,
        filterOverrides: Map<String, String>,
    ): CourseSelectionCourseResult = shenzhenRepository.submitOnceWithFilters(job, course, filterOverrides)
    override suspend fun selectedRequestIds(job: CourseSelectionJob) = shenzhenRepository.selectedRequestIds(job)
    internal fun currentCourseSelectionCredentialScopeGeneration() = shenzhenRepository.currentCourseSelectionCredentialScopeGeneration()

    /**
     * 进行登录
     */
    fun login(username: String, password: String): LiveData<DataState<Boolean>> {
        return login(username, password, EASToken.Campus.SHENZHEN)
    }

    fun login(
        username: String,
        password: String,
        campus: EASToken.Campus,
        studentType: EASToken.TYPE = EASToken.TYPE.UNDERGRAD,
    ): LiveData<DataState<Boolean>> {
        timetableImportRepository.cancelAutomaticImport()
        val expectedEpoch = authEpoch.get()
        val result = MediatorLiveData<DataState<Boolean>>()
        val loginSource = getService(campus, studentType).login(username, password, null)
        result.addSource(loginSource) { state ->
            if (state.state == DataState.STATE.NOTHING) {
                return@addSource
            }
            if (state.state != DataState.STATE.SUCCESS) {
                result.value = DataState(false, state.state).apply { message = state.message }
                return@addSource
            }
            val token = state.data
            if (token == null) {
                result.value = DataState(false, DataState.STATE.FETCH_FAILED).apply { message = state.message }
                return@addSource
            }
            token.campus = campus
            val credentialToSave = if (
                campus == EASToken.Campus.SHENZHEN &&
                !username.trim().startsWith("{")
            ) {
                EasCredential(campus, username, password)
            } else {
                null
            }
            if ((campus == EASToken.Campus.BENBU || campus == EASToken.Campus.WEIHAI && studentType != EASToken.TYPE.GRAD) &&
                password.isNotBlank()
            ) {
                token.electronicExpToken = password
            }
            val verifiedShenzhenWeb = campus == EASToken.Campus.SHENZHEN && credentialToSave == null &&
                token.hasShenzhenWebSession() && !token.stuId.isNullOrBlank()
            if (verifiedShenzhenWeb || (campus == EASToken.Campus.WEIHAI && token.stutype == EASToken.TYPE.GRAD)) {
                // 深圳网页和威海研究生登录已经核验身份，不再重复请求个人信息。
                val saved = saveEasToken(token, expectedEpoch)
                result.value = DataState(saved, if (saved) DataState.STATE.SUCCESS else DataState.STATE.NOT_LOGGED_IN)
            } else {
                enrichLoginToken(
                    result,
                    token,
                    campus,
                    expectedEpoch = expectedEpoch,
                    credentialsToSave = credentialToSave,
                )
            }
            result.removeSource(loginSource)
        }
        return result
    }

    private fun enrichLoginToken(
        result: MediatorLiveData<DataState<Boolean>>,
        token: EASToken,
        campus: EASToken.Campus,
        attempt: Int = 0,
        expectedEpoch: Long,
        credentialsToSave: EasCredential? = null,
    ) {
        if (authEpoch.get() != expectedEpoch) {
            result.value = DataState(false, DataState.STATE.NOT_LOGGED_IN)
            return
        }
        val enrichSource = getService(campus, token.stutype).getSafePersonalInfo(token)
        result.addSource(enrichSource) enrichObserver@{ enrichedState ->
            if (enrichedState.state == DataState.STATE.NOTHING) {
                return@enrichObserver
            }
            result.removeSource(enrichSource)

            val enrichedToken = enrichedState.data
            val hasDisplayInfo = enrichedState.state == DataState.STATE.SUCCESS &&
                enrichedToken != null &&
                (!enrichedToken.name.isNullOrBlank() || !enrichedToken.stuId.isNullOrBlank())

            if (!hasDisplayInfo && attempt < LOGIN_ENRICH_MAX_RETRIES) {
                LogUtils.w(
                    "login: personal info not ready, retry=${attempt + 1}, " +
                        "state=${enrichedState.state}"
                )
                Handler(Looper.getMainLooper()).postDelayed(
                    {
                        enrichLoginToken(
                            result,
                            token,
                            campus,
                            attempt + 1,
                            expectedEpoch,
                            credentialsToSave,
                        )
                    },
                    LOGIN_ENRICH_RETRY_DELAY_MS
                )
                return@enrichObserver
            }

            val finalToken = enrichedToken ?: token
            finalToken.campus = campus
            if (finalToken.electronicExpToken.isNullOrBlank()) {
                finalToken.electronicExpToken = token.electronicExpToken
            }
            LogUtils.d("login: saving token campus=$campus hasDisplayInfo=$hasDisplayInfo")
            if (saveEasToken(finalToken, expectedEpoch, credentialsToSave, freshLogin = true)) {
                result.value = DataState(true, DataState.STATE.SUCCESS)
            } else {
                result.value = DataState(false, DataState.STATE.NOT_LOGGED_IN)
            }
        }
    }

    /**
     * 验证登录
     */
    fun loginCheck(): LiveData<DataState<Boolean>> {
        val expectedEpoch = authEpoch.get()
        val token = easPreferenceSource.getEasToken()
        LogUtils.d("loginCheck: isLogin=${token.isLogin()}, campus=${token.campus}")
        if (!token.isLogin()) {
            LogUtils.w("loginCheck: not logged in")
            return LiveDataUtils.getMutableLiveData(DataState(false))
        }

        val result = MediatorLiveData<DataState<Boolean>>()
        val checkSource = getService(token.campus, token.stutype).loginCheck(token)
        result.addSource(checkSource) { state ->
            if (state.state == DataState.STATE.NOTHING) {
                return@addSource
            }
            if (state.state != DataState.STATE.SUCCESS || state.data == null) {
                result.value = DataState(false, state.state).apply { message = state.message }
                return@addSource
            }

            val (isValid, checkedToken) = state.data!!
            if (!isValid) {
                LogUtils.w("loginCheck: token invalid, keeping cookies for retry")
                // Don't clear token on first failure - cookies might still be valid
                // clearEasToken()
                result.value = DataState(false, DataState.STATE.SUCCESS).apply {
                    message = "登录验证失败，请重试"
                }
                return@addSource
            }
            if (token.campus == EASToken.Campus.SHENZHEN) {
                // 本研与网页已分别回写自己的凭据。校验结束时整份写回会撤销并发续期。
                val current = synchronized(tokenStateLock) {
                    val stored = easPreferenceSource.getEasToken()
                    EasSessionGenerationGuard.acceptsServiceRefresh(
                        acceptServiceTokenRefresh, checkedToken.sessionGeneration, authEpoch.get(), stored.isLogin(),
                    ) && !EasSessionGenerationGuard.blocksStoredSessionInheritance(stored, checkedToken)
                }
                result.removeSource(checkSource)
                result.value = DataState(current, if (current) DataState.STATE.SUCCESS else DataState.STATE.NOT_LOGGED_IN)
                return@addSource
            }
            if (token.campus == EASToken.Campus.WEIHAI && token.stutype == EASToken.TYPE.GRAD) {
                result.value = DataState(saveEasToken(checkedToken, expectedEpoch), DataState.STATE.SUCCESS)
                result.removeSource(checkSource)
                return@addSource
            }

            LogUtils.d("loginCheck: token valid, fetching user info")
            // 验证成功后，获取用户信息（包括姓名）
            val enrichSource = getService(token.campus, token.stutype).getSafePersonalInfo(checkedToken)
            result.addSource(enrichSource) { enrichedState ->
                if (enrichedState.state == DataState.STATE.NOTHING) {
                    return@addSource
                }
                val finalToken = if (enrichedState.state == DataState.STATE.SUCCESS) {
                    enrichedState.data ?: checkedToken
                } else {
                    checkedToken
                }
                LogUtils.d("loginCheck: saving enriched token")
                if (saveEasToken(finalToken, expectedEpoch)) {
                    result.value = DataState(true, DataState.STATE.SUCCESS)
                } else {
                    result.value = DataState(false, DataState.STATE.NOT_LOGGED_IN)
                }
                result.removeSource(enrichSource)
            }
            result.removeSource(checkSource)
        }
        return result
    }

    internal suspend fun getStartDateOfTermOnce(session: EasQuerySession, term: TermItem): DataState<Calendar> {
        if (!session.loggedIn) return DataState(DataState.STATE.NOT_LOGGED_IN)
        val captured = term.copyForQuery()
        return session.whileCurrent { session.service.getStartDateOnce(session.token, captured) }
    }

    internal suspend fun getScheduleStructureOnce(
        session: EasQuerySession,
        term: TermItem,
        isUndergraduate: Boolean? = null,
    ): DataState<MutableList<TimePeriodInDay>> {
        if (!session.loggedIn) return DataState(DataState.STATE.NOT_LOGGED_IN)
        val captured = term.copyForQuery()
        return session.whileCurrent { session.service.getScheduleStructureOnce(captured, isUndergraduate, session.token) }
    }

    internal suspend fun getShenzhenCoursePlanningStartDateOnce(session: EasQuerySession, term: TermItem): DataState<Calendar> =
        session.whileCurrent { shenzhenService.getShenzhenCoursePlanningStartDateOnce(session.token, term.copyForQuery()) }

    internal suspend fun getShenzhenCoursePlanningScheduleStructureOnce(
        session: EasQuerySession, term: TermItem,
    ): DataState<MutableList<TimePeriodInDay>> = session.whileCurrent {
        shenzhenService.getShenzhenCoursePlanningScheduleStructureOnce(session.token, term.copyForQuery())
    }

    internal val querySessions get() = querySessionState.changes

    internal fun captureQuerySession(): EasQuerySession = synchronized(tokenStateLock) {
        val token = easPreferenceSource.getEasToken()
        EasQuerySession(EasQueryScope.from(token), token, getService(token.campus, token.stutype), querySessionState::current,
            scopes = querySessionState.changes)
    }

    internal fun createTermQueryRequest(
        session: EasQuerySession = captureQuerySession(),
        useCache: Boolean = true,
        kind: TermQueryKind = TermQueryKind.ACADEMIC,
        showCachedTerms: Boolean = true,
    ): TermQueryRequest {
        val cache = TermQueryCache(scoreCacheDao)
        val owner = session.ownerKey
        return TermQueryRequest.create(
            session, kind, useCache,
            begin = { queryCoordinator.begin(owner) },
            prepareCache = { owner != null && queryCoordinator.cleanOwnerSync(owner, scoreCacheDao) },
            cacheIsReady = { owner != null && !queryCoordinator.hasPendingCleanup(owner) },
            readCache = { if (showCachedTerms) owner?.let(cache::read).orEmpty() else emptyList() },
            saveCache = { terms, canReplace -> if (owner != null) cache.save(owner, terms, canReplace) },
            queryRemote = {
                when (kind) {
                    TermQueryKind.ACADEMIC -> session.service.getAllTermsOnce(session.token)
                    TermQueryKind.SHENZHEN_SELECTION_WEB -> shenzhenService.getShenzhenWebTermsOnce(session.token)
                }
            },
        )
    }

    internal suspend fun queryTermsRemoteOnce(
        session: EasQuerySession = captureQuerySession(),
        kind: TermQueryKind = TermQueryKind.ACADEMIC,
    ): DataState<List<TermItem>> = createTermQueryRequest(session, useCache = false, kind = kind)
        .states().filter { it.state != DataState.STATE.NOTHING && it.state != DataState.STATE.LOADING }.last()

    /** Legacy compatibility surface; production term consumers use a captured request. */
    fun getAllTerms(useCache: Boolean = true): LiveData<DataState<List<TermItem>>> {
        val easToken = easPreferenceSource.getEasToken()
        LogUtils.d("getAllTerms: isLogin=${easToken.isLogin()}, campus=${easToken.campus}")
        if (!useCache) {
            return getOnlineTerms(easToken)
        }
        val ownerKey = scoreCacheOwnerKey(easToken)
        if (ownerKey == null) {
            return getOnlineTerms(easToken)
        }

        val result = MediatorLiveData<DataState<List<TermItem>>>()
        val hasCachedResult = AtomicBoolean(false)
        thread(name = "score-term-cache-load") {
            val cachedTerms = scoreCacheDao.getTermsSync(ownerKey).map { it.toTermItem() }
            hasCachedResult.set(cachedTerms.isNotEmpty())
            if (cachedTerms.isNotEmpty()) {
                result.postValue(DataState(cachedTerms, DataState.STATE.SUCCESS).setFromCache(true))
            }

            if (!easToken.isLogin()) {
                if (!hasCachedResult.get()) {
                    result.postValue(DataState(DataState.STATE.NOT_LOGGED_IN))
                }
                return@thread
            }

            Handler(Looper.getMainLooper()).post {
                val remote = getService(easToken.campus, easToken.stutype).getAllTerms(easToken)
                result.addSource(remote) { state ->
                    if (state.state == DataState.STATE.SUCCESS && state.data != null) {
                        val terms = state.data.orEmpty()
                        result.value = state
                        thread(name = "score-term-cache-save") {
                            saveScoreTermsCache(ownerKey, terms)
                        }
                    } else if (!hasCachedResult.get()) {
                        result.value = state
                    }
                }
            }
        }
        return result
    }

    private fun getOnlineTerms(easToken: EASToken): LiveData<DataState<List<TermItem>>> {
        if (easToken.isLogin()) {
            return getService(easToken.campus, easToken.stutype).getAllTerms(easToken)
        }
        LogUtils.w("getAllTerms: not logged in")
        return LiveDataUtils.getMutableLiveData(DataState(DataState.STATE.NOT_LOGGED_IN))
    }



    /**
     * 获取教学楼列表
     */
    suspend fun getTeachingBuildingsOnce(): DataState<List<BuildingItem>> =
        createTeachingBuildingsRequest().execute()

    /** 初始界面状态和查询共享同一次登录信息与校区选择。 */
    internal fun createTeachingBuildingsRequest(): TeachingBuildingsRequest {
        return createTeachingBuildingsRequest(captureQuerySession())
    }

    internal fun createTeachingBuildingsRequest(session: EasQuerySession): TeachingBuildingsRequest =
        TeachingBuildingsRequest.forToken(session.token) { token ->
            session.whileCurrent { session.service.getTeachingBuildingsOnce(token) }
        }

    /** AI 同步工具的 LiveData 兼容入口，保留原有启动和等待方式。 */
    fun getTeachingBuildings(): LiveData<DataState<List<BuildingItem>>> {
        val easToken = easPreferenceSource.getEasToken()
        LogUtils.d("getTeachingBuildings: isLogin=${easToken.isLogin()}")
        if (easToken.isLogin()) {
            return getService(easToken.campus, easToken.stutype).getTeachingBuildings(easToken)
        }
        LogUtils.w("getTeachingBuildings: not logged in")
        return LiveDataUtils.getMutableLiveData(DataState(DataState.STATE.NOT_LOGGED_IN))

    }

    /** Capture one campus/session and selection before the page starts asynchronous work. */
    internal fun createEmptyClassroomQueryRequest(
        term: TermItem,
        buildingItem: BuildingItem,
        week: Int,
        useCache: Boolean = true,
    ): EmptyClassroomQueryRequest {
        return createEmptyClassroomQueryRequest(captureQuerySession(), term, buildingItem, week, useCache)
    }

    internal fun createEmptyClassroomQueryRequest(
        session: EasQuerySession,
        term: TermItem,
        buildingItem: BuildingItem,
        week: Int,
        useCache: Boolean = true,
    ): EmptyClassroomQueryRequest {
        val cache = ClassroomQueryCache(classroomCacheDao)
        val request = EmptyClassroomQueryRequest.forToken(
            session.token, term, buildingItem, week, useCache,
            readCache = cache::readRows,
            saveCache = { queryTerm, building, queryWeek, classrooms ->
                val context = currentCoroutineContext()
                cache.save(queryTerm, building, queryWeek, classrooms) {
                    context.ensureActive()
                    session.ensureCurrent()
                }
            },
            queryRemote = session.service::queryEmptyClassroomOnce,
        )
        return EmptyClassroomQueryRequest(flow { session.whileCurrent { emitAll(request.states()) } })
    }

    /** AI synchronous tools retain the eager, observer-driven LiveData entry point. */
    fun queryEmptyClassroom(
        term: TermItem,
        buildingItem: BuildingItem,
        week: Int,
        useCache: Boolean = true,
    ): LiveData<DataState<List<ClassroomItem>>> {
        val easToken = easPreferenceSource.getEasToken()
        val cache = ClassroomQueryCache(classroomCacheDao)
        return LegacyEmptyClassroomQuery(
            readCache = cache::readRows,
            saveCache = cache::save,
            queryRemote = { token, queryTerm, building, weeks ->
                getService(token.campus, token.stutype).queryEmptyClassroom(token, queryTerm, building, weeks)
            },
        ).query(easToken, term, buildingItem, week, useCache)
    }

    /**
     * 获取最终成绩
     */
    suspend fun getPersonalScoresOnce(
        term: TermItem,
        testType: EASService.TestType,
    ): DataState<List<CourseScoreItem>> =
        getPersonalScoresOnce(captureQuerySession(), term, testType)

    internal suspend fun getPersonalScoresOnce(
        session: EasQuerySession,
        term: TermItem,
        testType: EASService.TestType,
    ): DataState<List<CourseScoreItem>> {
        session.ensureCurrent()
        if (!session.loggedIn) return DataState(DataState.STATE.NOT_LOGGED_IN)
        val capturedTerm = term.copyForQuery()
        val key = "${capturedTerm.yearCode}|${capturedTerm.termCode}|${testType.name}"
        val ticket = scoreQueryCoordinator.begin(session.ownerKey, key)
        fun ensureTicket() {
            session.ensureCurrent()
            if (ticket != null && !ticket.isCurrent()) {
                throw kotlinx.coroutines.CancellationException("A newer score query owns this key")
            }
        }
        ensureTicket()
        return session.whileCurrent {
            withContext(Dispatchers.IO) {
                ensureTicket()
                queryPersonalScoresOnce(session, capturedTerm, testType).also { ensureTicket() }
            }
        }
    }

    /** Query the source without claiming a score ordering ticket. */
    private suspend fun queryPersonalScoresOnce(
        session: EasQuerySession,
        term: TermItem,
        testType: EASService.TestType,
    ): DataState<List<CourseScoreItem>> = try {
        session.service.getPersonalScoresOnce(term, session.token, testType)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        LogUtils.e("getPersonalScoresOnce: failed, error=${error.message}", error)
        DataState(DataState.STATE.FETCH_FAILED, error.message)
    }

    internal fun createScoreQueryRequest(
        session: EasQuerySession = captureQuerySession(),
        term: TermItem,
        testType: EASService.TestType,
        useCache: Boolean = true,
    ): ScoreQueryRequest {
        val capturedTerm = term.copyForQuery()
        val key = "${capturedTerm.yearCode}|${capturedTerm.termCode}|${testType.name}"
        val owner = session.ownerKey
        val cache = ScoreCacheDaoQuery(scoreCacheDao, gson, scoreListType)
        return ScoreQueryRequest(session, flow {
            val context = currentCoroutineContext()
            fun ensureCurrent() {
                context.ensureActive()
                session.ensureCurrent()
            }
            ensureCurrent()
            val ticket = scoreQueryCoordinator.begin(owner, key)
            fun ensureTicket() {
                ensureCurrent()
                if (ticket != null && !ticket.isCurrent()) {
                    throw kotlinx.coroutines.CancellationException("A newer score query owns this key")
                }
            }
            val cachedEntry = if (useCache && owner != null) {
                try {
                    withContext(Dispatchers.IO) {
                        ensureTicket()
                        if (queryCoordinator.cleanOwnerSync(owner, scoreCacheDao)) {
                            cache.readWithTime(owner, capturedTerm, testType)
                        } else null
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    LogUtils.e("Unable to read score cache", failure)
                    null
                }
            } else null
            val cached = cachedEntry?.first
            val cachedAt = cachedEntry?.second
            if (cached != null) {
                ensureTicket()
                emit(DataState(cached, DataState.STATE.SUCCESS).setFromCache(true).apply {
                    this.cachedAtMillis = cachedAt
                    if (!session.loggedIn) {
                        setStale(cachedAt, null).setRetryState(DataState.STATE.NOT_LOGGED_IN)
                    }
                })
            }

            if (!session.loggedIn) {
                if (cached == null) emit(DataState(DataState.STATE.NOT_LOGGED_IN))
                return@flow
            }
            ensureTicket()
            val remote = scoreFlow(session, capturedTerm, testType)
            var emittedRemote = false
            var emittedStale = false
            session.whileCurrent {
                remote.collect { state ->
                    ensureTicket()
                    if (state.state == DataState.STATE.SUCCESS && state.data != null) {
                        emittedRemote = true
                        val result = state.data!!
                        if (useCache && owner != null && ticket != null && !state.fromCache && !state.refreshFailed) {
                            try {
                                withContext(Dispatchers.IO) {
                                    ensureTicket()
                                    if (queryCoordinator.cleanOwnerSync(owner, scoreCacheDao)) {
                                        cache.save(owner, capturedTerm, testType, result, cached) {
                                            session.isCurrent() && ticket.isCurrent() &&
                                                !queryCoordinator.hasPendingCleanup(owner)
                                        }
                                    }
                                }
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                LogUtils.e("Unable to save score cache", failure)
                            }
                        }
                        ensureTicket()
                        emit(state)
                    } else if (cached != null && !emittedRemote && !emittedStale &&
                        (state.state.endsWithoutData() || state.state == DataState.STATE.NOT_AVAILABLE)
                    ) {
                        // 刷新失败时保留上次成绩，只标记「数据是旧的」，界面据此提示并可重试。
                        emittedStale = true
                        ensureTicket()
                        emit(DataState(cached, DataState.STATE.SUCCESS).setFromCache(true).apply {
                            this.cachedAtMillis = cachedAt
                            setStale(cachedAt, state.message).setRetryState(state.state)
                        })
                    } else if (cached == null && !emittedRemote) {
                        ensureTicket()
                        emit(state)
                    }
                }
            }
        })
    }

    internal fun getPersonalScoresWithSummaryFlow(
        session: EasQuerySession,
        term: TermItem,
        testType: EASService.TestType,
        useCache: Boolean = true,
    ): kotlinx.coroutines.flow.Flow<DataState<ScoreQueryResult>> =
        createScoreQueryRequest(session, term, testType, useCache).states()

    fun getPersonalScoresWithSummaryFlow(
        term: TermItem,
        testType: EASService.TestType,
        useCache: Boolean = true,
    ): kotlinx.coroutines.flow.Flow<DataState<ScoreQueryResult>> =
        getPersonalScoresWithSummaryFlow(captureQuerySession(), term, testType, useCache)

    private fun scoreFlow(
        session: EasQuerySession,
        term: TermItem,
        testType: EASService.TestType,
    ): kotlinx.coroutines.flow.Flow<DataState<ScoreQueryResult>> = flow {
        try {
            val service = session.service
            val summaryService = service as? EASScoreSummaryService
            if (summaryService != null) {
                summaryService.getPersonalScoresWithSummaryFlow(term, session.token, testType)
                    .collect { state ->
                        currentCoroutineContext().ensureActive()
                        emit(state)
                    }
                return@flow
            }
            val items = queryPersonalScoresOnce(session, term, testType)
            if (items.state == DataState.STATE.SUCCESS && items.data != null) {
                emit(DataState(ScoreQueryResult(items.data.orEmpty()), DataState.STATE.SUCCESS))
            } else {
                emit(DataState<ScoreQueryResult>(items.state, items.message))
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            emit(DataState(DataState.STATE.FETCH_FAILED, error.message))
        }
    }

    fun getPersonalScores(
        term: TermItem,
        testType: EASService.TestType
    ): LiveData<DataState<List<CourseScoreItem>>> {
        return getPersonalScoresWithSummary(term, testType).map { state ->
            DataState(state.data?.items ?: emptyList(), state.state).apply {
                message = state.message
                fromCache = state.fromCache
            }
        }
    }

    fun getPersonalScoresWithSummary(
        term: TermItem,
        testType: EASService.TestType,
        useCache: Boolean = true,
    ): LiveData<DataState<ScoreQueryResult>> {
        val session = captureQuerySession()
        val easToken = session.token
        LogUtils.d("getPersonalScoresWithSummary: isLogin=${easToken.isLogin()}, term=${term.getCode()}")
        if (!useCache) {
            return getOnlinePersonalScoresWithSummary(term, testType, easToken)
        }
        val ownerKey = scoreCacheOwnerKey(easToken)
        if (ownerKey == null) {
            return getOnlinePersonalScoresWithSummary(term, testType, easToken)
        }

        val result = MediatorLiveData<DataState<ScoreQueryResult>>()
        val hasCachedResult = AtomicBoolean(false)
        thread(name = "score-cache-load") {
            val canReadCache = queryCoordinator.cleanOwnerSync(ownerKey, scoreCacheDao) && session.isCurrent()
            (if (canReadCache) scoreCacheDao.getScoreSync(
                ownerKey = ownerKey,
                termYearCode = term.yearCode,
                termTermCode = term.termCode,
                testType = testType.name
            ) else null)?.toScoreQueryResultOrNull()?.let { cached ->
                hasCachedResult.set(true)
                result.postValue(DataState(cached, DataState.STATE.SUCCESS).setFromCache(true))
            }

            if (!easToken.isLogin()) {
                if (!hasCachedResult.get()) {
                    result.postValue(DataState(DataState.STATE.NOT_LOGGED_IN))
                }
                return@thread
            }

            Handler(Looper.getMainLooper()).post {
                if (!session.isCurrent()) return@post
                val remote = getOnlinePersonalScoresWithSummary(term, testType, easToken)
                result.addSource(remote) { state ->
                    if (!session.isCurrent()) return@addSource
                    if (state.state == DataState.STATE.SUCCESS && state.data != null) {
                        result.value = state
                        thread(name = "score-cache-save") {
                            if (queryCoordinator.cleanOwnerSync(ownerKey, scoreCacheDao)) {
                                saveScoreCache(ownerKey, term, testType, state.data!!) {
                                    session.isCurrent() && !queryCoordinator.hasPendingCleanup(ownerKey)
                                }
                            }
                        }
                    } else if (!hasCachedResult.get()) {
                        result.value = state
                    }
                }
            }
        }
        return result
    }

    internal fun getPersonalScoresWithSummary(
        session: EasQuerySession,
        term: TermItem,
        testType: EASService.TestType,
    ): LiveData<DataState<ScoreQueryResult>> {
        session.ensureCurrent()
        return getOnlinePersonalScoresWithSummary(term, testType, session.token)
    }

    private fun getOnlinePersonalScoresWithSummary(
        term: TermItem,
        testType: EASService.TestType,
        easToken: EASToken,
    ): LiveData<DataState<ScoreQueryResult>> {
        if (!easToken.isLogin()) {
            return LiveDataUtils.getMutableLiveData(DataState(DataState.STATE.NOT_LOGGED_IN))
        }
        val service = getService(easToken.campus, easToken.stutype)
        val summaryService = service as? EASScoreSummaryService
        return summaryService?.getPersonalScoresWithSummary(term, easToken, testType)
            ?: service.getPersonalScores(term, easToken, testType).map { state ->
                    if (state.state == DataState.STATE.SUCCESS) {
                        DataState(ScoreQueryResult(items = state.data ?: emptyList(), summary = null), state.state)
                    } else {
                        DataState<ScoreQueryResult>(state.state, state.message)
                    }
            }
    }

    /** 页面级缓存（考试快照等）按账号隔离时要用的 key；未登录时返回 null。 */
    fun cacheOwnerKey(): String? = scoreCacheOwnerKey(easPreferenceSource.getEasToken())

    private fun scoreCacheOwnerKey(token: EASToken): String? = EasQueryScope.termCacheOwnerKey(token)

    private fun saveScoreTermsCache(ownerKey: String, terms: List<TermItem>) {
        val cachedAt = System.currentTimeMillis()
        scoreCacheDao.deleteTermsByOwnerSync(ownerKey)
        if (terms.isNotEmpty()) {
            scoreCacheDao.saveTermsSync(
                terms.map { term ->
                    ScoreTermCacheEntity(
                        ownerKey = ownerKey,
                        termYearCode = term.yearCode,
                        yearName = term.yearName,
                        termTermCode = term.termCode,
                        termName = term.termName,
                        isCurrent = term.isCurrent,
                        cachedAt = cachedAt,
                    )
                }
            )
        }
        scoreCacheDao.deleteOldTermsSync(cachedAt - SCORE_CACHE_RETENTION_MS)
    }

    private fun saveScoreCache(
        ownerKey: String,
        term: TermItem,
        testType: EASService.TestType,
        result: ScoreQueryResult,
        canSave: () -> Boolean,
    ) {
        val cachedAt = System.currentTimeMillis()
        scoreCacheDao.saveScoreIfCurrentSync(
            ScoreCacheEntity(
                ownerKey = ownerKey,
                termYearCode = term.yearCode,
                termTermCode = term.termCode,
                testType = testType.name,
                scoresJson = gson.toJson(result.items),
                summaryJson = result.summary?.let(gson::toJson),
                cachedAt = cachedAt,
            ), cachedAt - SCORE_CACHE_RETENTION_MS, canSave,
        )
    }

    private fun ScoreCacheEntity.toScoreQueryResultOrNull(): ScoreQueryResult? {
        return runCatching {
            ScoreQueryResult(
                items = gson.fromJson<List<CourseScoreItem>>(scoresJson, scoreListType).orEmpty(),
                summary = summaryJson?.let { gson.fromJson(it, ScoreSummary::class.java) }
            )
        }.getOrNull()
    }

    private fun ScoreTermCacheEntity.toTermItem(): TermItem {
        return TermItem(
            yearCode = termYearCode,
            yearName = yearName,
            termCode = termTermCode,
            termName = termName,
        ).also { it.isCurrent = isCurrent }
    }

    /**
     * 获取考试信息
     */
    suspend fun getExamInfoOnce(term: TermItem? = null): DataState<List<ExamItem>> =
        createExamQueryRequest(term).execute()

    /** Query parameters and the campus initial state come from the same account selection. */
    internal fun createExamQueryRequest(term: TermItem?): ExamQueryRequest {
        val session = captureQuerySession()
        return ExamQueryRequest.forToken(session.token, term) { token, selectedTerm ->
            session.whileCurrent {
                val ticket = examReadStore.begin(session.scope, selectedTerm?.id)
                try {
                    val result = session.service.getExamItemsOnce(token, selectedTerm)
                    synchronized(tokenStateLock) {
                        session.ensureCurrent()
                        // Standalone results have no proven account-to-timetable binding.
                        examReadStore.finish(ticket, result)
                    }
                    result
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    examReadStore.finish(ticket, DataState(DataState.STATE.FETCH_FAILED))
                    throw failure
                } finally {
                    examReadStore.cancel(ticket)
                }
            }
        }
    }

    /** Compatibility observer with lifecycle cancellation and the same captured session guard. */
    fun getExamInfo(term: TermItem? = null): LiveData<DataState<List<ExamItem>>> {
        val request = createExamQueryRequest(term)
        return liveData(Dispatchers.IO, timeoutInMs = 0L) {
            request.initialState?.let { emit(it) }
            emit(request.execute())
        }
    }

    /**
     * 动作：导入课表。
     *
     * 这里是导入编排层，不解析各校区原始响应：
     * - WebSource 负责把不同校区接口规范化为 CourseItem；
     * - Repository 负责复用/创建本地 Timetable、生成 EventItem、保存 Subject；
     * - EasImportIdentity 负责结构化去重，避免同一课程因名称长短、校区 code 差异重复导入。
     *
     * 老教务解析逻辑不要挪到这里；如果某校区字段变化，应优先修改对应 WebSource 或 Parser。
     */
    // ===== 委托给 timetableImportRepository =====
    internal suspend fun importTimetableOfTerm(
        session: EasQuerySession,
        term: TermItem,
        startDate: Calendar,
        schedule: List<TimePeriodInDay>,
        importMode: TimetableImportMode = TimetableImportMode.REPLACE,
    ) = timetableImportRepository.importTimetableOfTerm(session, term, startDate, schedule, importMode)
    internal fun checkCurrentTimetable(check: TimetableCheck, onResult: (TimetableCheckResult) -> Unit) =
        timetableImportRepository.checkCurrentTimetable(check, onResult)

    fun startAutoImportCurrentTimetable(isUndergraduate: Boolean,
        onResult: ((AutoImportResult) -> Unit)? = null) = timetableImportRepository.startAutoImportCurrentTimetable(isUndergraduate, onResult = onResult)

    /** 由发起重登的页面重试原请求，避免同时强制导入课表和考试。 */
    fun onEasReloginSuccess() {
        clearSessionExpired()
    }

    private val sessionExpiredLiveData = MutableLiveData(false)

    /**
     * 教务会话是否已被判定为失效（仅内存态，登录成功或登出后清除）。
     *
     * `EASToken.isLogin()` 只表示本地还留着 token/cookie，过期后依然为 true，
     * 无法用来区分"有效"与"过期"。页面收到 NOT_LOGGED_IN 时调用 [markSessionExpired]，
     * 抽屉等常驻入口据此提供"重新登录"路径，避免用户只能退出登录或重启应用。
     */
    fun isSessionExpired(): Boolean = sessionExpiredLiveData.value == true &&
        expiredScope == querySessionState.current()

    private var expiredScope: EasQueryScope? = null

    fun observeSessionExpired(): LiveData<Boolean> = sessionExpiredLiveData

    fun markSessionExpired() {
        val scope = querySessionState.current()
        // 深圳本研和网页独立鉴权。某一来源失效时只在该功能内提示。
        if (scope.campus == EASToken.Campus.SHENZHEN) return
        expiredScope = scope
        if (sessionExpiredLiveData.value != true) {
            LogUtils.d("session: marked expired")
            sessionExpiredLiveData.value = true
        }
    }

    fun clearSessionExpired() {
        expiredScope = null
        if (sessionExpiredLiveData.value != false) {
            sessionExpiredLiveData.value = false
        }
    }

    // ===== 委托给 shenzhenRepository =====
    fun isSubjectMetaSupported(campus: EASToken.Campus = easPreferenceSource.getEasToken().campus): Boolean = shenzhenRepository.isSubjectMetaSupported(campus)
    fun hasShenzhenWebSession(): Boolean = shenzhenRepository.hasShenzhenWebSession()
    fun getShenzhenWebTerms(): LiveData<DataState<List<TermItem>>> = shenzhenRepository.getShenzhenWebTerms()
    fun queryShenzhenAvailableCourses(term: TermItem,
        pool: ShenzhenSelectionPool,
        keyword: String,
        page: Int,
        pageSize: Int = 20,
        filters: cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters = cn.limpu.hita.data.model.eas.ShenzhenCourseQueryFilters(),
    ): LiveData<DataState<ShenzhenCourseCatalogPage>> = shenzhenRepository.queryShenzhenAvailableCourses(term, pool, keyword, page, pageSize, filters)
    fun queryShenzhenSchoolCourses(term: TermItem,
        studentType: String,
        keyword: String,
        page: Int,
        pageSize: Int = 20): LiveData<DataState<ShenzhenCourseCatalogPage>> = shenzhenRepository.queryShenzhenSchoolCourses(term, studentType, keyword, page, pageSize)
    fun getShenzhenCourseRecommendations(term: TermItem,
        pools: List<ShenzhenSelectionPool>,
        options: ShenzhenRecommendationOptions): LiveData<DataState<ShenzhenCourseRecommendationResult>> = shenzhenRepository.getShenzhenCourseRecommendations(term, pools, options)
    fun getShenzhenSelectedCourses(term: TermItem) = shenzhenRepository.getShenzhenSelectedCourses(term)
    fun getShenzhenCourseAttachments(course: ShenzhenCourseCatalogItem): LiveData<DataState<List<ShenzhenCourseAttachment>>> = shenzhenRepository.getShenzhenCourseAttachments(course)
    fun getShenzhenGradeCourses(term: TermItem): LiveData<DataState<List<ShenzhenGradeCourse>>> = shenzhenRepository.getShenzhenGradeCourses(term)
    fun getShenzhenGradeAnalysis(course: ShenzhenGradeCourse): LiveData<DataState<ShenzhenGradeAnalysis>> = shenzhenRepository.getShenzhenGradeAnalysis(course)
    fun getShenzhenHistoricalTeacherFailureRates(referenceTerm: TermItem,
        studentType: String,
        referenceCourse: ShenzhenCourseCatalogItem,
        yearsBack: Int = 2): LiveData<DataState<ShenzhenHistoricalFailureReport>> = shenzhenRepository.getShenzhenHistoricalTeacherFailureRates(referenceTerm, studentType, referenceCourse, yearsBack)
    fun getShenzhenTrainingPlans(): LiveData<DataState<List<ShenzhenTrainingPlan>>> = shenzhenRepository.getShenzhenTrainingPlans()
    fun getShenzhenCreditProgress(term: TermItem? = null): LiveData<DataState<ShenzhenCreditProgress>> = shenzhenRepository.getShenzhenCreditProgress(term)
    fun getShenzhenTrainingPlanCourses(plan: ShenzhenTrainingPlan): LiveData<DataState<ShenzhenTrainingPlanDetail>> = shenzhenRepository.getShenzhenTrainingPlanCourses(plan)
    fun downloadShenzhenCourseAttachment(attachment: ShenzhenCourseAttachment): Long = shenzhenRepository.downloadShenzhenCourseAttachment(attachment)
    fun getShenzhenRecommendationTracks(): LiveData<DataState<List<ShenzhenRecommendationTrack>>> = shenzhenRepository.getShenzhenRecommendationTracks()

    fun getHoaCampus(@Suppress("UNUSED_PARAMETER") campus: EASToken.Campus = easPreferenceSource.getEasToken().campus): String {
        return "shenzhen"
    }

    fun getEasToken(): EASToken {
        return easPreferenceSource.getEasToken().withDerivedGrade()
    }

    /**
     * 深圳教务的 `/user/me` 不返回年级，只有培养方案接口才有；缺年级会让学期列表
     * 退化成"最近 4 年"，把入学前的学期也列出来。这里按学号兜底，仅作用于深圳校区，
     * 不影响本部/威海（它们的个人信息页本来就会返回年级）。
     */
    private fun EASToken.withDerivedGrade(): EASToken {
        if (!grade.isNullOrBlank()) return this
        if (campus != EASToken.Campus.SHENZHEN) return this
        grade = TermUtils.enrollmentGradeFromStudentId(stuId) ?: return this
        LogUtils.d("EAS token: derived grade=$grade from stuId")
        return this
    }

    // ===== 委托给 timetableImportRepository =====
    internal suspend fun getTimetableSnapshots(session: EasQuerySession, term: TermItem): DataState<List<TimetableVersionSnapshot>> = timetableImportRepository.getTimetableSnapshots(session, term)
    internal suspend fun restoreTimetableSnapshot(session: EasQuerySession, snapshotId: String): DataState<TimetableVersionSnapshot> = timetableImportRepository.restoreTimetableSnapshot(session, snapshotId)
    internal suspend fun setTimetableSnapshotNote(session: EasQuerySession, term: TermItem, snapshotId: String, note: String): DataState<Boolean> =
        timetableImportRepository.setTimetableSnapshotNote(session, term, snapshotId, note)
    internal suspend fun deleteTimetableSnapshot(session: EasQuerySession, term: TermItem, snapshotId: String): DataState<Boolean> =
        timetableImportRepository.deleteTimetableSnapshot(session, term, snapshotId)
    internal suspend fun trimTimetableSnapshots(session: EasQuerySession, term: TermItem, limit: Int): DataState<Int> =
        timetableImportRepository.trimTimetableSnapshots(session, term, limit)

    fun observeEasToken(): LiveData<EASToken> {
        return easTokenLiveData
    }

    private fun saveEasToken(
        token: EASToken,
        expectedEpoch: Long = authEpoch.get(),
        credentialsToSave: EasCredential? = null,
        freshLogin: Boolean = false,
    ): Boolean = synchronized(tokenStateLock) {
        if (authEpoch.get() != expectedEpoch) {
            LogUtils.d("saveEasToken: ignored result from an operation cancelled by logout")
            return@synchronized false
        }
        credentialsToSave?.let { easCredentialStore.save(it.campus, it.username, it.password) }
        token.password = null
        val storedToken = easPreferenceSource.getEasToken()
        // 刚验证的网页只拿到了 Cookie 时，不得借用上一个账号的学号、内部 ID 或 Cookie。
        val incompleteLogin = freshLogin && !token.hasTeachingIdentity()
        val accountChanged = storedToken.isLogin() && token.isLogin() &&
            (incompleteLogin || EasSessionGenerationGuard.blocksStoredSessionInheritance(storedToken, token))
        token.sessionGeneration = if (incompleteLogin) nextCredentialScopeGeneration()
        else EasSessionGenerationGuard.resolveCredentialScopeGeneration(
            storedToken = storedToken,
            incomingToken = token,
            currentGeneration = authEpoch.get(),
            // A complete native login was verified, even when WebView reused the same account.
            // Requests started with the previous cookie snapshot must not overwrite its result.
            verifiedBenbuLogin = freshLogin && token.campus == EASToken.Campus.BENBU,
            nextGeneration = ::nextCredentialScopeGeneration
        )
        authEpoch.set(token.sessionGeneration)
        val mergedToken = (if (incompleteLogin) token else mergeWithStoredEasToken(token, storedToken)).withDerivedGrade()
        if (accountChanged) {
            timetableImportRepository.clearIgnoredTimetableChangeFingerprints()
            disconnectShenzhenTunnelAfterLogout(storedToken)
        }
        easPreferenceSource.saveEasToken(mergedToken)
        acceptServiceTokenRefresh = mergedToken.isLogin()
        publishCurrentToken()
        true
    }

    // API and Web queries hold detached snapshots. A late cookie response must not restore
    // an old bearer, undo a different query's cookie rotation, or touch the other cookie jar.
    private fun saveShenzhenApiSession(
        token: EASToken,
        previousBearer: String?,
        previousCookies: Map<String, String>,
    ) {
        synchronized(tokenStateLock) {
            val stored = easPreferenceSource.getEasToken()
            if (token.campus != EASToken.Campus.SHENZHEN || stored.accessToken != previousBearer ||
                !EasSessionGenerationGuard.acceptsServiceRefresh(
                    acceptServiceTokenRefresh, token.sessionGeneration, authEpoch.get(), stored.isLogin()
                ) || EasSessionGenerationGuard.blocksStoredSessionInheritance(stored, token)
            ) return
            if (token.accessToken != previousBearer) {
                if (stored.cookies != previousCookies) return
                stored.accessToken = token.accessToken
                stored.shenzhenApiRole = token.shenzhenApiRole
                stored.shenzhenReadHints = token.shenzhenReadHints
                stored.refreshToken = token.refreshToken
                stored.cookies = HashMap(token.cookies)
            } else {
                token.cookies.forEach { (name, value) ->
                    if (value != previousCookies[name] && stored.cookies[name] == previousCookies[name]) {
                        stored.cookies[name] = value
                    }
                }
            }
            if (easPreferenceSource.saveEasToken(stored)) publishCurrentToken()
        }
    }

    private fun saveRefreshedEasToken(token: EASToken) {
        synchronized(tokenStateLock) {
            val storedToken = easPreferenceSource.getEasToken()
            if (!EasSessionGenerationGuard.acceptsServiceRefresh(
                    refreshEnabled = acceptServiceTokenRefresh,
                    tokenGeneration = token.sessionGeneration,
                    currentGeneration = authEpoch.get(),
                    storedSessionLoggedIn = storedToken.isLogin()
                ) || EasSessionGenerationGuard.blocksStoredSessionInheritance(storedToken, token)
            ) {
                LogUtils.d("saveRefreshedEasToken: ignored stale or mismatched session")
                return
            }
            // 同账号重新网页登录不会使本研查询失效，旧网页回调也不能再覆盖新 Cookie。
            if (token.campus == EASToken.Campus.SHENZHEN &&
                token.shenzhenWebRevision != storedToken.shenzhenWebRevision
            ) return
            token.password = null
            token.sessionGeneration = EasSessionGenerationGuard.resolveCredentialScopeGeneration(
                storedToken = storedToken,
                incomingToken = token,
                currentGeneration = authEpoch.get(),
                nextGeneration = ::nextCredentialScopeGeneration
            )
            authEpoch.set(token.sessionGeneration)
            val mergedToken = mergeWithStoredEasToken(token, storedToken)
            if (token.campus == EASToken.Campus.SHENZHEN) {
                // This callback belongs to Web traffic. Only saveShenzhenApiSession rotates App auth.
                mergedToken.restoreShenzhenApiSession(storedToken)
            }
            if (easPreferenceSource.saveEasToken(mergedToken)) publishCurrentToken()
        }
    }

    fun saveEasTokenSync(token: EASToken) {
        saveEasToken(token)
    }

    // Read the latest detached snapshot on delivery. A queued refresh must never republish a
    // previous account over a synchronous logout, nor expose the transport's mutable cookie jars.
    private fun publishCurrentToken() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            easTokenLiveData.value = easPreferenceSource.getEasToken()
        } else if (tokenDeliveryPending.compareAndSet(false, true)) {
            Handler(Looper.getMainLooper()).post {
                tokenDeliveryPending.set(false)
                easTokenLiveData.value = easPreferenceSource.getEasToken()
            }
        }
    }

    private fun EASToken.restoreShenzhenApiSession(stored: EASToken) {
        accessToken = stored.accessToken
        shenzhenApiRole = stored.shenzhenApiRole
        shenzhenReadHints = stored.shenzhenReadHints
        refreshToken = stored.refreshToken
        cookies = HashMap(stored.cookies)
        // 本研保存密码使用登录名，/user/me 可能只返回同一人的学号。
        if (!stored.accessToken.isNullOrBlank()) {
            stored.username?.takeIf { it.isNotBlank() && it != "value" }?.let { username = it }
        }
    }

    private fun mergeWithStoredEasToken(token: EASToken, stored: EASToken): EASToken {
        if (!stored.isLogin() ||
            stored.campus != token.campus ||
            EasSessionGenerationGuard.blocksStoredSessionInheritance(stored, token)
        ) {
            return token
        }

        token.name = token.name?.takeIf { it.isNotBlank() } ?: stored.name
        token.stuId = token.stuId?.takeIf { it.isNotBlank() } ?: stored.stuId
        token.school = token.school?.takeIf { it.isNotBlank() } ?: stored.school
        token.major = token.major?.takeIf { it.isNotBlank() } ?: stored.major
        token.grade = token.grade?.takeIf { it.isNotBlank() } ?: stored.grade
        token.className = token.className?.takeIf { it.isNotBlank() } ?: stored.className
        token.picture = token.picture?.takeIf { it.isNotBlank() } ?: stored.picture
        token.id = token.id?.takeIf { it.isNotBlank() } ?: stored.id
        token.email = token.email?.takeIf { it.isNotBlank() } ?: stored.email
        token.phone = token.phone?.takeIf { it.isNotBlank() } ?: stored.phone
        token.sfxsx = token.sfxsx?.takeIf { it.isNotBlank() } ?: stored.sfxsx
        if (token.campus == EASToken.Campus.SHENZHEN) {
            // 重新登录的一端使用完整的新凭据，不混入旧会话或另一域名的 Cookie。
            if (token.accessToken.isNullOrBlank()) token.restoreShenzhenApiSession(stored)
            if (token.webCookies.isEmpty()) {
                token.webCookies = HashMap(stored.webCookies)
                token.webBaseUrl = stored.webBaseUrl
            }
            return token
        }
        token.accessToken = token.accessToken?.takeIf { it.isNotBlank() } ?: stored.accessToken
        token.refreshToken = token.refreshToken?.takeIf { it.isNotBlank() } ?: stored.refreshToken
        token.electronicExpToken = token.electronicExpToken?.takeIf { it.isNotBlank() } ?: stored.electronicExpToken
        token.webBaseUrl = token.webBaseUrl?.takeIf { it.isNotBlank() } ?: stored.webBaseUrl
        token.username = token.username?.takeIf { it.isNotBlank() }
            ?: stored.username?.takeIf {
                stored.campus == EASToken.Campus.SHENZHEN && it.isNotBlank() && it != "value"
            }
        if (stored.cookies.isNotEmpty()) {
            val mergedCookies = HashMap(stored.cookies)
            mergedCookies.putAll(token.cookies)
            token.cookies = mergedCookies
        }
        if (stored.webCookies.isNotEmpty()) {
            val mergedWebCookies = HashMap(stored.webCookies)
            mergedWebCookies.putAll(token.webCookies)
            token.webCookies = mergedWebCookies
        }
        return token
    }

    fun logout() {
        clearSessionExpired()
        val previousToken: EASToken
        synchronized(tokenStateLock) {
            previousToken = easPreferenceSource.getEasToken()
            scoreCacheOwnerKey(previousToken)?.let(queryCoordinator::invalidateOwner)
            authEpoch.set(nextCredentialScopeGeneration())
            acceptServiceTokenRefresh = false
            easPreferenceSource.clearEasToken()
            publishCurrentToken()
        }
        scoreCacheOwnerKey(previousToken)?.let { ownerKey ->
            queryCoordinator.scheduleCleanup(ownerKey, scoreCacheDao)
        }
        // 显式登出才清「记住忽略」指纹：这是用户主动结束会话的明确动作，
        // 下次登录应重新看到上游现状。静默续期/会话过期重登不清，见 onEasReloginSuccess。
        timetableImportRepository.clearIgnoredTimetableChangeFingerprints()
        clearWebViewSessionCookies(previousToken.campus)
        disconnectShenzhenTunnelAfterLogout(previousToken)
    }

    /**
     * 深圳账号退出或切走时，内置 aTrust 通道必须一起注销；否则 SDK 票据会在后台
     * 继续保活，下一次启动还会自动恢复一个用户以为已经退出的会话。
     */
    private fun disconnectShenzhenTunnelAfterLogout(previousToken: EASToken?) {
        if (!BuildConfig.ATRUST_SDK_ENABLED) return
        if (previousToken?.campus != EASToken.Campus.SHENZHEN) return
        runCatching { ShenzhenATrustAccess.manager(appContext).disconnect() }
            .onFailure { LogUtils.w("Shenzhen aTrust disconnect on logout failed: ${it.message}") }
    }

    fun forgetCredentials(campus: EASToken.Campus, username: String) {
        easCredentialStore.remove(campus, username)
    }

    private fun nextCredentialScopeGeneration(): Long {
        var generated: Long
        do {
            generated = credentialScopeRandom.nextLong() and Long.MAX_VALUE
        } while (generated == 0L || generated == authEpoch.get())
        return generated
    }

    /**
     * 退出登录时只清该校区教务域的会话 cookie。
     *
     * 不能再用 `removeAllCookies()`：统一身份认证（`ids.hit.edu.cn`，三校区共用）
     * 会留下 `MULTIFACTOR_BROWSER_FINGERPRINT`（实测 400 天有效期），记录"这个
     * 浏览器的多因子认证已通过"。整库清空会把这枚指纹一起抹掉，用户下次登录必然
     * 重新触发短信/APP 验证码。MFA 是账号侧的设备信任策略，代码无法绕过，只能
     * 保住这枚 cookie 复用登录状态。
     */
    private fun clearWebViewSessionCookies(campus: EASToken.Campus) {
        val targets = WEB_SESSION_COOKIE_TARGETS[campus].orEmpty()
        if (targets.isEmpty()) return
        Handler(Looper.getMainLooper()).post {
            val manager = CookieManager.getInstance()
            // 各校区走不同的 WebView 宿主：深圳分 aTrust 代理域与直连域两套
            // （代理域是 SESSION，直连域是 JSESSIONID + route），本部与威海走
            // vpn/webvpn 网关。逐条按 Max-Age=0 定点删除，不用 removeAllCookies，
            // 以免波及 CAS 的设备信任指纹。
            targets.forEach { (origin, names) ->
                names.forEach { name ->
                    manager.setCookie(origin, "$name=; Path=/; Max-Age=0; Secure; HttpOnly")
                }
            }
            manager.flush()
        }
    }
}
