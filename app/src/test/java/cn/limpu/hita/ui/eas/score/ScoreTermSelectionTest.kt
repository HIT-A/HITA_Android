package cn.limpu.hita.ui.eas.score

import cn.limpu.hita.data.model.eas.CourseScoreItem
import cn.limpu.hita.data.model.eas.ScoreQueryResult
import cn.limpu.hita.data.model.eas.ScoreSummary
import cn.limpu.hita.data.model.eas.ScoreSummaryScope
import cn.limpu.hita.data.model.eas.TermItem
import com.limpu.component.data.DataState
import cn.limpu.hita.ui.eas.academicRefreshFailure
import cn.limpu.hita.ui.eas.requiresAcademicLogin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoreTermSelectionTest {
    @Test
    fun `refreshed term list preserves explicit selection`() {
        val spring = term("2025-2026", "2", current = false)
        val summer = term("2025-2026", "3", current = true)

        assertEquals(spring.id, chooseScoreTerm(listOf(summer, spring), spring.id)?.id)
    }

    @Test
    fun `current term is used only when saved selection is unavailable`() {
        val spring = term("2025-2026", "2", current = false)
        val summer = term("2025-2026", "3", current = true)

        assertEquals(summer.id, chooseScoreTerm(listOf(spring, summer), "missing")?.id)
    }

    @Test
    fun `range includes winter break and both endpoints across academic years`() {
        val summer = term("2024-2025", "3")
        val autumn = term("2025-2026", "1")
        val winter = term("2025-2026", "4")
        val spring = term("2025-2026", "2")
        val newestFirst = scoreTermsNewestFirst(listOf(winter, summer, spring, autumn))

        assertEquals(listOf(spring, winter, autumn, summer), scoreTermRange(newestFirst, summer, spring))
        assertEquals(listOf(winter), scoreTermRange(newestFirst, winter, winter))
        assertEquals(emptyList<TermItem>(), scoreTermRange(newestFirst, spring, autumn))
    }

    @Test
    fun `range keeps different terms and ignores repeat reports of a dated record`() = runBlocking {
        val autumn = term("2025-2026", "1")
        val spring = term("2025-2026", "2")
        val springScore = score("2025-2026 春季")
        val autumnScore = score("2025-2026 秋季")
        val calls = mutableListOf<TermItem>()
        val cumulative = ScoreSummary(gpa = "3.5", scope = ScoreSummaryScope.CUMULATIVE)
        val states = queryScoreTerms(listOf(spring, autumn)) { term ->
            calls += term
            if (term == spring) {
                flowOf(DataState(ScoreQueryResult(listOf(springScore),
                    ScoreSummary(gpa = "3.9", scope = ScoreSummaryScope.SELECTED_TERM))))
            } else {
                flowOf(DataState(ScoreQueryResult(listOf(score("2025-2026 春季"), autumnScore), cumulative))
                    .setStale(120L))
            }
        }.toList()

        assertEquals(listOf(spring, autumn), calls)
        assertEquals(DataState.STATE.LOADING, states.first().state)
        assertEquals(listOf(springScore, autumnScore), states.last().data?.items)
        assertEquals(cumulative, states.last().data?.summary)
        assertEquals(true, states.last().refreshFailed)
        assertEquals(120L, states.last().cachedAtMillis)
    }

    @Test
    fun `range reports a failed term without presenting partial results`() = runBlocking {
        val autumn = term("2025-2026", "1")
        val spring = term("2025-2026", "2")
        val states = queryScoreTerms(listOf(spring, autumn)) { term ->
            if (term == spring) flowOf(DataState(ScoreQueryResult(listOf(score("2025-2026 春季")))))
            else flowOf(DataState(DataState.STATE.NOT_LOGGED_IN))
        }.toList()

        assertEquals(listOf(DataState.STATE.LOADING, DataState.STATE.NOT_LOGGED_IN), states.map { it.state })
        assertEquals(null, states.last().data)
    }

    @Test
    fun `range keeps the oldest cache time and prioritizes reauthentication`() = runBlocking {
        val spring = term("2025-2026", "2")
        val autumn = term("2025-2026", "1")
        val results = queryScoreTerms(listOf(spring, autumn)) { selected ->
            val state = DataState(ScoreQueryResult(listOf(score(selected.id))))
            flowOf(if (selected == spring) {
                state.setStale(200L).setRetryState(DataState.STATE.TOKEN_INVALID)
            } else {
                state.setStale(100L).setRetryState(DataState.STATE.FETCH_FAILED)
            })
        }.toList()

        val cached = results.last()
        assertEquals(2, cached.data?.items?.size)
        assertEquals(100L, cached.cachedAtMillis)
        assertTrue(cached.requiresAcademicLogin())
        val networkError = DataState<String>(DataState.STATE.FETCH_FAILED, "offline")
        assertFalse(networkError.requiresAcademicLogin())
        assertEquals(cached, academicRefreshFailure(networkError, cached))
    }

    @Test
    fun `cached term failure does not invalidate fresh Shenzhen API scores`() {
        val live = DataState("live scores")
        val terms = DataState("terms").setFromCache(true).setStale(null).setRetryState(DataState.STATE.NOT_LOGGED_IN)
        val message = "学期列表待刷新"
        val result = scoreRefreshFeedback(true, live, terms, message, "denied")
        assertEquals(message, result?.message)
        assertFalse(result.requiresAcademicLogin())
        assertTrue(terms.requiresAcademicLogin())
        assertEquals(terms, scoreRefreshFeedback(false, live, terms, message, "denied"))
        val cached = DataState("cached scores").setFromCache(true)
        assertEquals(terms, scoreRefreshFeedback(true, cached, terms, message, "denied"))
        val expired = DataState("partial scores").setRetryState(DataState.STATE.TOKEN_INVALID)
        assertEquals(expired, scoreRefreshFeedback(true, expired, terms, message, "denied"))
        val unavailable = DataState<String>(DataState.STATE.NOT_LOGGED_IN)
        assertEquals(unavailable, scoreRefreshFeedback(true, live, unavailable, message, "denied"))
    }

    @Test
    fun `partial network failure offers retry and expired login still takes precedence`() {
        val partial = DataState("partial").setRetryState(DataState.STATE.FETCH_FAILED)
        val expired = DataState("current").setRetryState(DataState.STATE.TOKEN_INVALID)
        assertEquals(partial, academicRefreshFailure(partial))
        assertFalse(partial.requiresAcademicLogin())
        assertEquals(expired, academicRefreshFailure(partial, expired))
        assertEquals(null, academicRefreshFailure(DataState("ok"), DataState<String>(DataState.STATE.LOADING)))
    }

    @Test
    fun mixedSourceDenialKeepsTheCacheAndDoesNotMarkTheAppSessionExpired() = runBlocking {
        val terms = listOf(term("2026-2027", "1"), term("2026-2027", "2"))
        val sourceFailure = DataState<Unit>(DataState.STATE.NOT_AVAILABLE)
        val reason = "api denied, web expired"
        val cached = queryScoreTerms(terms) { term ->
            val state = DataState(ScoreQueryResult(listOf(score(term.id))))
            if (term == terms.first()) {
                state.setFromCache(true).setStale(200L).setRetryState(DataState.STATE.NOT_AVAILABLE)
            }
            flowOf(state)
        }.toList().last()
        assertTrue(cached.fromCache && cached.refreshFailed)
        assertEquals(200L, cached.cachedAtMillis)
        assertEquals(DataState.STATE.NOT_AVAILABLE, cached.stateRetried)
        for (result in listOf(sourceFailure, cached)) {
            val feedback = scoreRefreshFeedback(true, result, null, "term", reason)
            assertEquals(reason, feedback?.message)
            assertFalse(feedback.requiresAcademicLogin())
            assertEquals(result, scoreRefreshFeedback(false, result, null, "term", reason))
        }
        assertTrue(cached.fromCache && cached.refreshFailed)
        val expired = DataState<String>(DataState.STATE.NOT_LOGGED_IN)
        assertEquals(expired, scoreRefreshFeedback(true, expired, null, "term", reason))
    }

    private fun score(term: String) = CourseScoreItem().apply {
        courseCode = "TEST101"
        courseName = "示例课程"
        termName = term
        finalScores = 90
    }

    private fun term(year: String, code: String, current: Boolean = false): TermItem {
        return TermItem(year, year, code, "").apply { isCurrent = current }
    }
}
