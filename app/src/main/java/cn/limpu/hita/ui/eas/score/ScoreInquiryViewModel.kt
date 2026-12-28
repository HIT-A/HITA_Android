package cn.limpu.hita.ui.eas.score

import cn.limpu.hita.data.analytics.UsageAnalyticsClient
import cn.limpu.hita.data.analytics.UsageAnalyticsEvent
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.map
import androidx.lifecycle.switchMap
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import com.limpu.component.data.DataState
import com.limpu.component.data.MTransformations
import com.limpu.component.data.Trigger
import cn.limpu.hita.data.model.eas.CourseScoreItem
import cn.limpu.hita.data.model.eas.ScoreQueryResult
import cn.limpu.hita.data.model.eas.ScoreSummary
import cn.limpu.hita.data.model.eas.ScoreSummaryScope
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.source.web.service.EASService
import cn.limpu.hita.ui.eas.EASViewModel
import cn.limpu.hita.ui.eas.TermQueryLiveData
import cn.limpu.hita.ui.eas.academicRefreshFailure
import cn.limpu.hita.ui.eas.mapTerms
import cn.limpu.hita.ui.eas.TermSelectionDisplay
import cn.limpu.hita.ui.eas.TermSelectionDisplaySource
import cn.limpu.hita.ui.eas.sameTermKey
import cn.limpu.hita.utils.WeightedScoreCalculator
import cn.limpu.hita.utils.TermUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class ScoreInquiryViewModel @Inject constructor(
    easRepo: EASRepository,
    private val savedStateHandle: SavedStateHandle
) : EASViewModel(easRepo) {

    companion object {
        private const val STATE_SELECTED_TERM_ID = "score_selected_term_id"
        private const val STATE_SELECTED_TERM_YEAR = "score_selected_term_year"
        private const val STATE_SELECTED_TERM_CODE = "score_selected_term_code"
        private const val STATE_START_YEAR = "score_start_year"
        private const val STATE_START_CODE = "score_start_code"
        private const val STATE_SELECTED_TEST_TYPE = "score_selected_test_type"
    }

    /**
     * LiveData区
     */
    private var termScope = easRepo.querySessions.value
    internal val hasShenzhenApiSession: Boolean
        get() = termScope.campus == cn.limpu.hita.data.model.eas.EASToken.Campus.SHENZHEN && termScope.hasBearer
    private var refreshScoresAfterTermLoad = false
    private val termQueries = TermQueryLiveData(viewModelScope, easRepo.querySessions,
        createRequest = { easRepo.createTermQueryRequest() },
        transform = { session, state -> state.mapTerms {
            if (session.campus == cn.limpu.hita.data.model.eas.EASToken.Campus.WEIHAI &&
                session.studentType == cn.limpu.hita.data.model.eas.EASToken.TYPE.GRAD
            ) {
                TermUtils.filterTermsForGraduate(it)
            } else {
                TermUtils.filterTermsForStudent(it, session.grade, session.calendarYear, session.calendarMonth)
            }
        } },
        onSessionChanged = {
            val current = easRepo.querySessions.value
            if (current.campus != termScope.campus || current.ownerKey != termScope.ownerKey ||
                current.studentType != termScope.studentType
            ) {
                savedStateHandle.remove<String>(STATE_SELECTED_TERM_ID)
                savedStateHandle.remove<String>(STATE_SELECTED_TERM_YEAR)
                savedStateHandle.remove<String>(STATE_SELECTED_TERM_CODE)
                savedStateHandle.remove<String>(STATE_START_YEAR)
                savedStateHandle.remove<String>(STATE_START_CODE)
            }
            termScope = current
            selectedTermLiveData.value = null
            scoreTermOptions = emptyList()
            selectedTermDisplay.updateOptions(emptyList())
            selectedStartTermDisplay.value = null
            selectedTerms.value = emptyList()
        },
        onResult = { _, state ->
            if (state.state == DataState.STATE.SUCCESS) {
                val previous = selectedTerms.value
                reconcileTerms(state.data.orEmpty())
                if (refreshScoresAfterTermLoad && selectedTerms.value === previous) retryCurrentQuery()
                refreshScoresAfterTermLoad = false
            }
        },
    )
    val termsLiveData: LiveData<DataState<List<TermItem>>> = termQueries

    val selectedTermLiveData: MutableLiveData<TermItem?> = MutableLiveData<TermItem?>()
    internal val selectedTermDisplay = TermSelectionDisplaySource(selectedTermLiveData)
    internal val selectedStartTermDisplay = MutableLiveData<TermSelectionDisplay?>()
    private val selectedTerms = MutableLiveData<List<TermItem>>()
    internal val selectedTermsLiveData: LiveData<List<TermItem>> = selectedTerms
    internal var scoreTermOptions: List<TermItem> = emptyList()
        private set
    val selectedTestTypeLiveData: MutableLiveData<EASService.TestType> = MutableLiveData()

    init {
        savedStateHandle.get<String>(STATE_SELECTED_TEST_TYPE)
            ?.let { saved -> runCatching { EASService.TestType.valueOf(saved) }.getOrNull() }
            ?.let { selectedTestTypeLiveData.value = it }
    }

    private val scoresWithSummaryLiveData =
        selectedTerms.switchMap { terms -> selectedTestTypeLiveData.switchMap testType@{ testType ->
            if (terms.isEmpty() || testType == null) {
                return@testType MutableLiveData(DataState<ScoreQueryResult>(DataState.STATE.NOTHING))
            }
            val operation = UsageAnalyticsClient.begin(UsageAnalyticsEvent.SCORES_REFRESH_STARTED)
            var analyticsFinished = false
            val capturedSession = easRepo.captureQuerySession()
            val currentTerms = terms.map { term ->
                scoreTermOptions.firstOrNull { sameTermKey(term, it) } ?: term
            }
            queryScoreTerms(currentTerms) { term ->
                easRepo.getPersonalScoresWithSummaryFlow(capturedSession, term, testType)
            }.asLiveData(viewModelScope.coroutineContext, timeoutInMs = 0).map { result ->
                when (result.state) {
                    DataState.STATE.SUCCESS -> if (!analyticsFinished) {
                        analyticsFinished = true
                        UsageAnalyticsClient.finish(operation, UsageAnalyticsEvent.SCORES_REFRESH_SUCCEEDED)
                    }
                    DataState.STATE.NOTHING, DataState.STATE.LOADING -> Unit
                    else -> if (!analyticsFinished) {
                        analyticsFinished = true
                        UsageAnalyticsClient.finish(operation, UsageAnalyticsEvent.SCORES_REFRESH_FAILED, mapOf("error_category" to "unknown"))
                    }
                }
                result
            }
        } }

    val scoresLiveData: LiveData<DataState<List<CourseScoreItem>>> =
        scoresWithSummaryLiveData.map { state ->
            DataState(state.data?.items ?: emptyList(), state.state).also {
                it.message = state.message
                it.fromCache = state.fromCache
                it.cachedAtMillis = state.cachedAtMillis
                it.refreshFailed = state.refreshFailed
                it.listAction = state.listAction
                it.stateRetried = state.stateRetried
            }
        }

    val scoreSummaryLiveData: LiveData<ScoreSummary?> =
        scoresWithSummaryLiveData.map { it.data?.summary }

    /** 当前筛选结果中，仅使用可解析数字成绩得到的本页估算。 */
    val localScoreLiveData: LiveData<WeightedScoreCalculator.ScoreResult> =
        scoresLiveData.map { state ->
            WeightedScoreCalculator.calculate(state.data ?: emptyList())
        }

    /**
     * 方法区
     */
    fun startRefresh() {
        termQueries.refresh()
    }

    fun refreshGrades() {
        if (academicRefreshFailure(termsLiveData.value) != null || !retryCurrentQuery()) {
            refreshScoresAfterTermLoad = true
            startRefresh()
        }
    }

    fun reconcileTerms(terms: List<TermItem>) {
        scoreTermOptions = scoreTermsNewestFirst(terms)
        selectedTermDisplay.updateOptions(scoreTermOptions)
        val current = selectedTermLiveData.value
        val year = current?.yearCode ?: savedStateHandle.get<String>(STATE_SELECTED_TERM_YEAR)
        val code = current?.termCode ?: savedStateHandle.get<String>(STATE_SELECTED_TERM_CODE)
        val selected = terms.firstOrNull { it.yearCode == year && it.termCode == code }
            ?: chooseScoreTerm(terms, if (year == null || code == null) savedStateHandle[STATE_SELECTED_TERM_ID] else null)
        if (selected == null) {
            selectedTermLiveData.value = null
            selectedStartTermDisplay.value = null
            selectedTerms.value = emptyList()
            savedStateHandle.remove<String>(STATE_SELECTED_TERM_ID)
            savedStateHandle.remove<String>(STATE_SELECTED_TERM_YEAR)
            savedStateHandle.remove<String>(STATE_SELECTED_TERM_CODE)
            savedStateHandle.remove<String>(STATE_START_YEAR)
            savedStateHandle.remove<String>(STATE_START_CODE)
            return
        }
        val startYear = savedStateHandle.get<String>(STATE_START_YEAR)
        val startCode = savedStateHandle.get<String>(STATE_START_CODE)
        val start = scoreTermOptions.firstOrNull { it.yearCode == startYear && it.termCode == startCode }
            ?: selected
        updateSelection(scoreTermRange(scoreTermOptions, start, selected).ifEmpty { listOf(selected) })
    }

    fun selectTerm(term: TermItem) = updateSelection(listOf(term))

    internal fun selectRangeEndpoint(term: TermItem, isStart: Boolean) {
        val chosen = scoreTermOptions.firstOrNull { sameTermKey(it, term) } ?: return
        val current = selectedTerms.value.orEmpty()
        val start = if (isStart) chosen else current.lastOrNull() ?: chosen
        val end = if (isStart) current.firstOrNull() ?: chosen else chosen
        updateSelection(scoreTermRange(scoreTermOptions, start, end).ifEmpty { listOf(chosen) })
    }

    private fun updateSelection(terms: List<TermItem>) {
        val term = terms.first()
        val start = terms.last()
        val startDisplay = TermSelectionDisplay.from(start)
        if (selectedStartTermDisplay.value != startDisplay) selectedStartTermDisplay.value = startDisplay
        savedStateHandle[STATE_START_YEAR] = start.yearCode
        savedStateHandle[STATE_START_CODE] = start.termCode
        selectedTermDisplay.updateTerm(term)
        savedStateHandle[STATE_SELECTED_TERM_ID] = term.id
        savedStateHandle[STATE_SELECTED_TERM_YEAR] = term.yearCode
        savedStateHandle[STATE_SELECTED_TERM_CODE] = term.termCode
        if (!sameTermKey(selectedTermLiveData.value, term)) {
            selectedTermLiveData.value = term
        }
        val previous = selectedTerms.value.orEmpty()
        if (previous.size != terms.size || previous.zip(terms).any { (old, new) -> !sameTermKey(old, new) }) {
            selectedTerms.value = terms
        }
    }

    fun ensureDefaultTestType() {
        if (selectedTestTypeLiveData.value == null) {
            selectTestType(EASService.TestType.NORMAL)
        }
    }

    fun selectTestType(testType: EASService.TestType) {
        savedStateHandle[STATE_SELECTED_TEST_TYPE] = testType.name
        if (selectedTestTypeLiveData.value != testType) {
            selectedTestTypeLiveData.value = testType
        }
    }

    fun retryCurrentQuery(): Boolean {
        val terms = selectedTerms.value.orEmpty()
        if (terms.isEmpty() || selectedTestTypeLiveData.value == null) return false
        selectedTerms.value = terms
        return true
    }

}

internal fun chooseScoreTerm(terms: List<TermItem>, selectedId: String?): TermItem? {
    return terms.firstOrNull { it.id == selectedId }
        ?: terms.firstOrNull { it.isCurrent }
        ?: terms.firstOrNull()
}
