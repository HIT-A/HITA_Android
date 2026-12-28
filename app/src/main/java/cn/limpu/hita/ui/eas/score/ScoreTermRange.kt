package cn.limpu.hita.ui.eas.score

import cn.limpu.hita.data.model.eas.CourseScoreItem
import cn.limpu.hita.data.model.eas.ScoreQueryResult
import cn.limpu.hita.data.model.eas.ScoreSummary
import cn.limpu.hita.data.model.eas.ScoreSummaryScope
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.ui.eas.academicRefreshFailure
import cn.limpu.hita.ui.eas.requiresAcademicLogin
import cn.limpu.hita.ui.eas.sameTermKey
import com.google.gson.Gson
import com.limpu.component.data.DataState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.onStart

private val namedScoreTerm = Regex("""20\d{2}.*[秋冬寒春夏]|20\d{2}-20\d{2}-?[1-4]$""")

internal fun scoreTermsNewestFirst(terms: List<TermItem>): List<TermItem> = terms
    .distinctBy { it.yearCode to it.termCode }
    .sortedWith(compareByDescending<TermItem> { it.yearCode }
        .thenByDescending {
            when (it.termCode.toIntOrNull()) {
                1 -> 1 // 秋季
                4 -> 2 // 寒假
                2 -> 3 // 春季
                3 -> 4 // 夏季
                else -> 0
            }
        })

/** Returns all available terms between the boundaries, newest first. */
internal fun scoreTermRange(
    newestFirst: List<TermItem>,
    start: TermItem,
    end: TermItem,
): List<TermItem> {
    val startIndex = newestFirst.indexOfFirst { sameTermKey(it, start) }
    val endIndex = newestFirst.indexOfFirst { sameTermKey(it, end) }
    return if (endIndex >= 0 && startIndex >= endIndex) {
        newestFirst.subList(endIndex, startIndex + 1)
    } else {
        emptyList()
    }
}

/** 深圳本研成绩已成功，而学期列表只读到了缓存时，区分这两个请求的结果。 */
internal fun scoreRefreshFeedback(
    shenzhenApi: Boolean, scores: DataState<*>?, terms: DataState<*>?, cachedTermMessage: String,
    deniedWebMessage: String,
): DataState<*>? {
    if (shenzhenApi && scores != null && !scores.requiresAcademicLogin() &&
        (scores.state == DataState.STATE.NOT_AVAILABLE || scores.stateRetried == DataState.STATE.NOT_AVAILABLE)
    ) {
        // 原始状态继续保留缓存标记。只让本页显示两种来源分别失败的原因。
        return DataState<Unit>(DataState.STATE.FETCH_FAILED, deniedWebMessage)
    }
    val failure = academicRefreshFailure(scores, terms) ?: return null
    if (shenzhenApi && terms?.fromCache == true && failure === terms && terms.refreshFailed &&
        terms.requiresAcademicLogin() && scores?.state == DataState.STATE.SUCCESS &&
        scores.data != null && !scores.fromCache && academicRefreshFailure(scores) == null
    ) {
        return DataState<Unit>(DataState.STATE.FETCH_FAILED, cachedTermMessage)
    }
    return failure
}

internal fun queryScoreTerms(
    terms: List<TermItem>,
    query: (TermItem) -> Flow<DataState<ScoreQueryResult>>,
): Flow<DataState<ScoreQueryResult>> {
    if (terms.size == 1) {
        return query(terms.single()).onStart { emit(DataState(DataState.STATE.LOADING)) }
    }
    return flow {
        emit(DataState(DataState.STATE.LOADING))
        val rows = mutableListOf<CourseScoreItem>()
        val gson = Gson()
        val seenInOtherResponses = mutableSetOf<String>()
        var officialSummary: ScoreSummary? = null
        var stale: DataState<ScoreQueryResult>? = null
        var requiresLogin = false
        var unavailable = false

        // Each call retains the existing per-term cache and session checks.
        for (term in terms) {
            val result = query(term)
                .filter { it.state != DataState.STATE.LOADING && it.state != DataState.STATE.NOTHING }
                .lastOrNull() ?: DataState<ScoreQueryResult>(DataState.STATE.FETCH_FAILED)
            val data = result.data
            if (result.state != DataState.STATE.SUCCESS || data == null) {
                val failure = result.state.takeUnless { it == DataState.STATE.SUCCESS }
                    ?: DataState.STATE.FETCH_FAILED
                val reason = if (requiresLogin) DataState.STATE.NOT_LOGGED_IN else failure
                emit(DataState(reason, result.message))
                return@flow
            }
            // Some teaching systems return the same dated record for more than one query.
            val responseRecords = mutableSetOf<String>()
            for (score in data.items) {
                val key = score.termName?.takeIf(namedScoreTerm::containsMatchIn)?.let {
                    gson.toJson(score)
                }
                if (key == null || key !in seenInOtherResponses) rows += score
                if (key != null) responseRecords += key
            }
            seenInOtherResponses += responseRecords
            if (officialSummary == null && data.summary?.scope == ScoreSummaryScope.CUMULATIVE) {
                officialSummary = data.summary
            }
            if (result.requiresAcademicLogin()) {
                requiresLogin = true
            }
            if (result.stateRetried == DataState.STATE.NOT_AVAILABLE) unavailable = true
            if (result.refreshFailed && (stale == null ||
                    (result.cachedAtMillis ?: Long.MAX_VALUE) < (stale.cachedAtMillis ?: Long.MAX_VALUE))
            ) {
                stale = result
            }
        }
        emit(DataState(ScoreQueryResult(rows, officialSummary)).apply {
            stale?.let {
                setFromCache(true).setStale(it.cachedAtMillis, it.message)
            }
            if (requiresLogin) setRetryState(DataState.STATE.NOT_LOGGED_IN)
            else if (unavailable) setRetryState(DataState.STATE.NOT_AVAILABLE)
        })
    }
}
