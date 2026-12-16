package cn.limpu.hita.ui.eas.exam

import cn.limpu.hita.data.analytics.UsageAnalyticsEvent
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.switchMap
import androidx.lifecycle.viewModelScope
import com.limpu.component.data.DataState
import com.limpu.component.data.Trigger
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.ExamItem
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.repository.ExamImportRepository
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.source.preference.ExamCacheStore
import cn.limpu.hita.data.source.preference.ExamMemoCodec
import cn.limpu.hita.data.source.preference.ExamMemoStore
import cn.limpu.hita.ui.eas.EASViewModel
import cn.limpu.hita.ui.eas.TermQueryLiveData
import cn.limpu.hita.ui.eas.TermSelectionDisplaySource
import cn.limpu.hita.ui.eas.requiresAcademicLogin
import cn.limpu.hita.ui.eas.sameTermKey
import cn.limpu.hita.utils.LogUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.*
import javax.inject.Inject

@HiltViewModel
class ExamViewModel internal constructor(
    easRepo: EASRepository,
    private val context: Context,
    private val examImportRepository: ExamImportRepository,
    private val inputs: ExamPageInputs,
) : EASViewModel(easRepo) {
    @Inject constructor(
        easRepo: EASRepository,
        @ApplicationContext context: Context,
        examImportRepository: ExamImportRepository,
    ) : this(
        easRepo, context, examImportRepository,
        ExamPageInputs({ easRepo.createTermQueryRequest() }, easRepo::createExamQueryRequest),
    )
    /**
     * LiveData区
     */
    private val termLoadGate = ExamTermLoadGate()
    private val examQueries = ExamQueryCoordinator(viewModelScope)
    private var termSession = easRepo.captureQuerySession()
    private var termToRestore: TermItem? = null

    private val termQueries = TermQueryLiveData(viewModelScope, easRepo.querySessions, inputs.getTerms,
        onSessionChanged = {
            val next = easRepo.querySessions.value
            termToRestore = if (next.ownerKey != null && next.ownerKey == termSession.ownerKey &&
                next.campus == termSession.campus && next.studentType == termSession.studentType
            ) selectedTermDisplay.current() ?: termToRestore else null
            examQueries.cancel()
            termLoadGate.begin()
            previousTerm = null
            lastRefreshTime = 0L
            lastRemoteExams = emptyList()
            lastRemoteFetchedAtMillis = null
            remoteRefreshFailure.value = false
            selectedTermLiveData.value = null
            selectedTermDisplay.updateOptions(emptyList())
            rawExamLiveData.value = mergeExamDataState(lastRemoteExams, examMemoStore.getAll(), null)
        },
        onResult = { session, state ->
            termSession = session
            if (state.state == DataState.STATE.SUCCESS) selectedTermDisplay.updateOptions(state.data.orEmpty())
        },
    )
    val termsLiveData: LiveData<DataState<List<TermItem>>> = termQueries

    val selectedTermLiveData: MutableLiveData<TermItem?> = MutableLiveData<TermItem?>()
    internal val selectedTermDisplay = TermSelectionDisplaySource(selectedTermLiveData)
    val selectedExamTypeLiveData: MutableLiveData<ExamType> = MutableLiveData()
    private val examMemoStore = ExamMemoStore(context)
    private val examCacheStore = ExamCacheStore(context)
    private val rawExamLiveData = MutableLiveData<DataState<List<ExamItem>>>()
    private val main = Handler(Looper.getMainLooper())
    private var memoUpdatePosted = false
    private var lastRemoteExams: List<ExamItem> = emptyList()
    // lastRemoteExams 的拉取时间：来自本地快照时是那次成功的时间，刷新失败时提示条用它。
    private var lastRemoteFetchedAtMillis: Long? = null
    // The merged list can keep cached exams and memos even when the remote refresh fails.
    private val remoteRefreshFailure = MutableLiveData(false)
    internal val remoteRefreshFailed: LiveData<Boolean> = remoteRefreshFailure
    val examInfoLiveData = MediatorLiveData<DataState<List<ExamItem>>>()

    init {
        // 初始化默认值，避免筛选时把所有数据都过滤掉
        selectedExamTypeLiveData.value = ExamType.ALL
        // Term loading follows the screen lifecycle rather than a permanent observer.
        examInfoLiveData.addSource(termsLiveData) { handleTermLoad(it) }
        examInfoLiveData.addSource(rawExamLiveData) { publishFilteredExamState() }
        examInfoLiveData.addSource(selectedTermLiveData) { publishFilteredExamState() }
        examInfoLiveData.addSource(selectedExamTypeLiveData) { publishFilteredExamState() }
        rawExamLiveData.value = mergeExamDataState(lastRemoteExams, examMemoStore.getAll(), null)
    }

    /**
     * 方法区
     */

    /**
     * 判断是否需要显示考试类型筛选
     *
     * 不同校区的差异：
     * - 深圳校区：API返回的所有考试都是"期末"类型，没有实际分类意义，不显示筛选器
     * - 本部：有明确的期中期末分类，显示筛选器
     * - 威海：暂不支持考试查询
     */
    fun shouldShowExamTypeFilter(): Boolean {
        return easRepo.getCurrentCampus() == EASToken.Campus.BENBU
    }
    fun startRefresh() = refresh(refreshTerms = true)

    fun refreshAfterWebLogin() = refresh(refreshTerms = true, bypassThrottle = true)

    fun filterTermOptions(terms: List<TermItem>): List<TermItem> =
        if (termSession.campus == EASToken.Campus.WEIHAI &&
            termSession.studentType == EASToken.TYPE.GRAD
        ) {
            cn.limpu.hita.utils.TermUtils.filterTermsForGraduate(terms)
        } else {
            cn.limpu.hita.utils.TermUtils.filterTermsForStudent(
                terms, termSession.grade, termSession.calendarYear, termSession.calendarMonth,
            )
        }

    private fun refresh(refreshTerms: Boolean, bypassThrottle: Boolean = false) {
        LogUtils.d("=== 🔄 startRefresh called ===", "ExamViewModel")

        val currentTime = inputs.nowMillis()
        val selectedTerm = selectedTermDisplay.current()
        val termJustChanged = selectedTerm != null && !sameTermKey(selectedTerm, previousTerm)

        LogUtils.d("🌐 current selected term: ${selectedTerm?.name}, previous term: ${previousTerm?.name}, termJustChanged: $termJustChanged", "ExamViewModel")

        // 防止重复调用，但如果学期刚变化了则允许刷新
        val previous = rawExamLiveData.value
        val canRetry = previous.requiresAcademicLogin() || previous?.refreshFailed == true ||
            previous?.state == DataState.STATE.NOT_AVAILABLE ||
            previous?.state == DataState.STATE.FETCH_FAILED ||
            previous?.stateRetried == DataState.STATE.FETCH_FAILED
        if (!bypassThrottle && !canRetry && !termJustChanged && currentTime - lastRefreshTime in 0L..999L) {
            LogUtils.d("⚠️ Refresh called too frequently, skipping", "ExamViewModel")
            return
        }
        lastRefreshTime = currentTime
        if (!sameTermKey(selectedTerm, previousTerm)) {
            lastRemoteExams = emptyList()
            lastRemoteFetchedAtMillis = null
        }
        previousTerm = selectedTerm
        val refreshGeneration = examQueries.cancel()
        remoteRefreshFailure.value = false

        if (selectedTerm == null) {
            termLoadGate.begin()
            rawExamLiveData.value = DataState(
                ExamMemoCodec.merge(lastRemoteExams, examMemoStore.getAll()),
                DataState.STATE.LOADING
            )
            if (!examQueries.isCurrent(refreshGeneration)) return
            termQueries.refresh()
            return
        }
        termLoadGate.cancel()
        seedFromCache(selectedTerm)
        rawExamLiveData.value = DataState(
            ExamMemoCodec.merge(lastRemoteExams, examMemoStore.getAll()),
            DataState.STATE.LOADING
        )

        if (!examQueries.isCurrent(refreshGeneration)) return
        if (refreshTerms) termQueries.refresh()
        if (!examQueries.isCurrent(refreshGeneration)) return

        // 调用API获取服务器考试数据，传递学期参数
        LogUtils.d("🌐 calling getExamInfo API with term: ${selectedTerm.name}", "ExamViewModel")

        val operation = inputs.beginOperation(UsageAnalyticsEvent.EXAMS_REFRESH_STARTED)
        val requestScope = easRepo.querySessions.value
        val request = inputs.createExamQueryRequest(selectedTerm)
        if (!examQueries.isCurrent(refreshGeneration)) return
        examQueries.start(request) { result ->
            // The main-thread delivery may be queued when the account changes.
            if (requestScope != easRepo.querySessions.value) return@start
            val failedWithData = result.state == DataState.STATE.SUCCESS &&
                (result.refreshFailed || result.requiresAcademicLogin() || result.stateRetried == DataState.STATE.FETCH_FAILED)
            remoteRefreshFailure.value = result.state == DataState.STATE.FETCH_FAILED || failedWithData
            if (failedWithData) {
                // A stale success is a fallback, not a new sync. Never move its timestamp forward.
                inputs.finishOperation(operation, UsageAnalyticsEvent.EXAMS_REFRESH_FAILED, mapOf("error_category" to "unknown"))
                result.data?.let { lastRemoteExams = it.filterNot(ExamItem::isMemo) }
                lastRemoteFetchedAtMillis = result.cachedAtMillis ?: lastRemoteFetchedAtMillis
                rawExamLiveData.value = mergeExamDataState(lastRemoteExams, examMemoStore.getAll(), result).apply {
                    if (lastRemoteFetchedAtMillis != null) setFromCache(true).setStale(lastRemoteFetchedAtMillis, result.message)
                }
                return@start
            }
            when (result.state) {
                DataState.STATE.SUCCESS -> inputs.finishOperation(operation, UsageAnalyticsEvent.EXAMS_REFRESH_SUCCEEDED, emptyMap())
                DataState.STATE.NOTHING, DataState.STATE.LOADING -> Unit
                else -> inputs.finishOperation(operation, UsageAnalyticsEvent.EXAMS_REFRESH_FAILED, mapOf("error_category" to "unknown"))
            }
            when (result.state) {
                DataState.STATE.SUCCESS -> {
                    lastRemoteExams = result.data.orEmpty().filterNot(ExamItem::isMemo)
                    if (result.fromCache) {
                        lastRemoteFetchedAtMillis = result.cachedAtMillis
                    } else {
                        lastRemoteFetchedAtMillis = System.currentTimeMillis()
                        requestScope.ownerKey?.let { ownerKey ->
                            examCacheStore.save(ownerKey, selectedTerm.id, lastRemoteExams)
                        }
                    }
                    rawExamLiveData.value = mergeExamDataState(lastRemoteExams, examMemoStore.getAll(), result)
                }
                DataState.STATE.FETCH_FAILED, DataState.STATE.NOT_LOGGED_IN, DataState.STATE.TOKEN_INVALID -> {
                    rawExamLiveData.value = mergeExamDataState(lastRemoteExams, examMemoStore.getAll(), result).apply {
                        // 还有旧数据可看时只标记「数据是旧的」，页面提示刷新失败但仍展示列表。
                        if (result.stateRetried != DataState.STATE.NOT_LOGGED_IN &&
                            result.stateRetried != DataState.STATE.TOKEN_INVALID
                        ) setRetryState(result.state)
                        if (lastRemoteFetchedAtMillis != null) {
                            setFromCache(true).setStale(lastRemoteFetchedAtMillis, result.message)
                        }
                    }
                }
                else -> rawExamLiveData.value = result
            }
        }
    }

    /** 先显示这个学期的快照；没有落盘快照时保留同一学期的内存结果。 */
    private fun seedFromCache(term: TermItem) {
        if (!termSession.isCurrent()) return
        val ownerKey = termSession.ownerKey ?: return
        val cached = examCacheStore.read(ownerKey, term.id) ?: return
        if (!termSession.isCurrent()) return
        lastRemoteExams = cached.exams
        lastRemoteFetchedAtMillis = cached.cachedAtMillis
    }

    private fun handleTermLoad(state: DataState<List<TermItem>>) {
        when (val outcome = termLoadGate.consume(state)) {
            is ExamTermLoadOutcome.Selected -> {
                val preferred = termToRestore
                termToRestore = null
                selectedTermLiveData.value = state.data?.firstOrNull { sameTermKey(it, preferred) } ?: outcome.term
                refresh(refreshTerms = false)
            }
            is ExamTermLoadOutcome.Failed -> {
                rawExamLiveData.value = DataState(
                    ExamMemoCodec.merge(lastRemoteExams, examMemoStore.getAll()),
                    outcome.state
                ).apply {
                    message = outcome.message?.takeIf(String::isNotBlank)
                        ?: context.getString(cn.limpu.hita.R.string.exam_term_load_failed)
                }
            }
            ExamTermLoadOutcome.Waiting, ExamTermLoadOutcome.Ignored -> Unit
        }
    }

    fun saveExamMemo(item: ExamItem): String? {
        return runCatching {
            examMemoStore.upsert(item)
            publishMergedExamState()
        }.exceptionOrNull()?.message
    }

    fun hasExamMemos(): Boolean = examMemoStore.getAll().isNotEmpty()

    fun deleteExamMemo(item: ExamItem): String? {
        val memoId = item.memoId?.trim().orEmpty()
        if (memoId.isEmpty()) return "这不是本地考试备忘录"
        return runCatching {
            examMemoStore.delete(memoId)
            publishMergedExamState()
        }.exceptionOrNull()?.message
    }

    fun defaultMemoCampusName(): String = when (easRepo.getCurrentCampus()) {
        EASToken.Campus.SHENZHEN -> "深圳校区"
        EASToken.Campus.BENBU -> "哈尔滨本部"
        EASToken.Campus.WEIHAI -> "威海校区"
    }

    private fun publishMergedExamState() {
        if (memoUpdatePosted) return
        memoUpdatePosted = true
        main.post {
            memoUpdatePosted = false
            // Memo edits remain independent of remote cancellation. Compute at delivery so an
            // earlier queued query cannot be overwritten by an old remote-list snapshot.
            val current = rawExamLiveData.value
            rawExamLiveData.value = DataState(
                ExamMemoCodec.merge(lastRemoteExams, examMemoStore.getAll()),
                current?.state?.takeUnless { it == DataState.STATE.LOADING }
                    ?: DataState.STATE.SUCCESS,
            ).apply {
                message = current?.message
                if (current != null) {
                    fromCache = current.fromCache
                    cachedAtMillis = current.cachedAtMillis
                    refreshFailed = current.refreshFailed
                    stateRetried = current.stateRetried
                }
            }
        }
    }

    private fun publishFilteredExamState() {
        val state = rawExamLiveData.value ?: return
        val data = state.data
        if (data.isNullOrEmpty()) {
            examInfoLiveData.value = state
            return
        }
        val term = selectedTermDisplay.current()
        val type = selectedExamTypeLiveData.value
        val filtered = data.filter { item ->
            matchTerm(item, term) && matchType(item.examType, type)
        }
        examInfoLiveData.value = DataState(filtered, state.state).apply {
            message = state.message
            fromCache = state.fromCache
            cachedAtMillis = state.cachedAtMillis
            refreshFailed = state.refreshFailed
            stateRetried = state.stateRetried
            listAction = state.listAction
        }
    }

    private var lastRefreshTime: Long = 0
    private var previousTerm: TermItem? = null

    override fun onCleared() {
        termLoadGate.cancel()
        examQueries.cancel()
        super.onCleared()
    }

    /**
     * 学期匹配逻辑 - 使用统一的ID进行精确匹配
     *
     * 设计原则：
     * 1. 使用 termId 和 id 进行精确匹配，不使用 name 或 termName
     * 2. 避免字符串匹配带来的问题（格式不一致、边界情况等）
     * 3. 三个校区的数据统一使用相同的匹配逻辑
     *
     * 为什么使用ID匹配：
     * - API返回的termName可能是"2026春季"、"2026Spring"等不同格式
     * - TermItem.name可能是"2025-2026 2026春季"，与API数据不一致
     * - 使用ID匹配可以避免所有这些格式问题
     *
     * 注意事项：
     * - 确保考试数据解析时正确设置了termId（格式：yearCode-termCode）
     * - 确保学期数据初始化时正确设置了id（格式：yearCode-termCode）
     *
     * @param item 考试项，必须包含有效的termId
     * @param term 选中的学期，必须包含有效的id
     * @return true表示该考试属于选中的学期
     */
    private fun matchTerm(item: ExamItem, term: TermItem?): Boolean {
        if (term == null) return true
        if (item.isMemo() && item.termId.isNullOrBlank()) return true

        // 使用统一的termId进行匹配
        val itemTermId = item.termId
        val selectedTermId = term.id

        LogUtils.d("🔍 matchTerm: item.termId='$itemTermId', selected term.id='$selectedTermId'", "ExamViewModel")

        val result = itemTermId != null && itemTermId == selectedTermId
        LogUtils.d("🔍 matchTerm: ID匹配结果=$result", "ExamViewModel")

        return result
    }

    private fun matchType(examType: String?, type: ExamType?): Boolean {
        if (type == null || type == ExamType.ALL) return true
        val raw = (examType ?: "").trim()
        if (raw.isBlank()) return true
        return when (type) {
            ExamType.MIDTERM -> raw.contains("期中")
            ExamType.FINAL -> raw.contains("期末")
            ExamType.ALL -> true
        }
    }

    enum class ExamType {
        ALL,
        MIDTERM,
        FINAL
    }

    /**
     * 批量导入考试到用户确认的课表的结果
     */
    data class ImportResult(
        val totalCount: Int,
        val successCount: Int,
        val skippedCount: Int
    )

    /**
     * 批量导入考试到用户确认的课表
     *
     * 功能：
     * 1. 验证用户选择的目标课表仍存在
     * 2. 在目标课表内按统一考试身份键检查是否已导入
     * 3. 只导入未导入的考试
     * 4. 返回导入统计结果
     *
     * 线程安全：此方法应在后台线程调用
     *
     * @param exams 要导入的考试列表
     * @return ImportResult 包含总数、成功数、跳过数
     */
    fun importAllExams(exams: List<ExamItem>, timetableId: String): ImportResult {
        val result = examImportRepository.importIntoTimetable(exams, timetableId)
        return ImportResult(
            totalCount = result.totalCount,
            successCount = result.importedCount,
            skippedCount = result.skippedCount,
        )
    }

}

internal fun mergeExamDataState(
    remoteExams: List<ExamItem>,
    memoExams: List<ExamItem>,
    remoteState: DataState<List<ExamItem>>?
): DataState<List<ExamItem>> {
    val merged = ExamMemoCodec.merge(remoteExams, memoExams)
    if (remoteState == null) return DataState(merged)
    if (merged.isEmpty() && remoteState.state != DataState.STATE.SUCCESS && !remoteState.requiresAcademicLogin()) {
        return remoteState
    }
    val state = if (remoteState.requiresAcademicLogin()) remoteState.state else DataState.STATE.SUCCESS
    return DataState(merged, state).apply {
        message = remoteState.message
        fromCache = remoteState.fromCache
        cachedAtMillis = remoteState.cachedAtMillis
        refreshFailed = remoteState.refreshFailed
        stateRetried = remoteState.stateRetried
        listAction = remoteState.listAction
    }
}
