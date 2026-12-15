package cn.limpu.hita.data.repository

import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.ScoreDetailCacheEntity
import cn.limpu.hita.data.model.eas.ShenzhenCreditProgress
import cn.limpu.hita.data.model.eas.ShenzhenTrainingPlan
import cn.limpu.hita.data.model.eas.ShenzhenTrainingPlanLevel
import cn.limpu.hita.data.source.web.service.EASShenzhenService
import java.lang.reflect.Proxy
import cn.limpu.hita.data.model.eas.ScoreCacheEntity
import cn.limpu.hita.data.source.web.service.EASService
import com.google.gson.Gson
import com.limpu.component.data.DataState
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScoreQueryFlowInstrumentedTest {
    @Test
    fun firstTrainingPlanResultSurvivesGradeNormalization() = runBlocking {
        val remote = BackgroundTermConsumerHarness.ObservedValue<DataState<List<ShenzhenTrainingPlan>>>()
        val service = Proxy.newProxyInstance(
            EASShenzhenService::class.java.classLoader, arrayOf(EASShenzhenService::class.java)
        ) { _, method, _ ->
            check(method.name == "getShenzhenTrainingPlans")
            remote
        } as EASShenzhenService
        BackgroundTermConsumerHarness(service).use { h ->
            h.preferences.saveEasToken(BackgroundTermConsumerHarness.account().apply {
                campus = EASToken.Campus.SHENZHEN
                webCookies["SESSION"] = "fixture"
                grade = "2024级"
            })
            val plans = listOf(ShenzhenTrainingPlan("plan", name = "Test", level = ShenzhenTrainingPlanLevel.UNDERGRADUATE))
            val result = CompletableDeferred<List<ShenzhenTrainingPlan>>()
            val observer = Observer<DataState<List<ShenzhenTrainingPlan>>> { state ->
                state.data?.let { result.complete(it) }
            }
            lateinit var live: LiveData<DataState<List<ShenzhenTrainingPlan>>>
            BackgroundTermConsumerHarness.main {
                live = h.repository.getShenzhenTrainingPlans()
                live.observeForever(observer)
            }
            try {
                withTimeout(10_000) { remote.active.await() }
                h.preferences.saveEasToken(h.preferences.getEasToken().apply { grade = "2024" })
                BackgroundTermConsumerHarness.main { remote.value = DataState(plans) }
                assertEquals(plans, withTimeout(10_000) { result.await() })
            } finally {
                BackgroundTermConsumerHarness.main { live.removeObserver(observer) }
            }
        }
    }

    @Test
    fun partialRefreshKeepsCompleteCreditProgressAndOriginalCacheTime() = runBlocking {
        val remote = BackgroundTermConsumerHarness.ObservedValue<DataState<ShenzhenCreditProgress>>()
        val service = Proxy.newProxyInstance(
            EASShenzhenService::class.java.classLoader, arrayOf(EASShenzhenService::class.java)
        ) { _, method, _ ->
            check(method.name == "getShenzhenCreditProgress")
            remote
        } as EASShenzhenService
        BackgroundTermConsumerHarness(service).use { h ->
            h.preferences.saveEasToken(BackgroundTermConsumerHarness.account().apply {
                campus = EASToken.Campus.SHENZHEN
                webCookies["SESSION"] = "fixture"
            })
            val term = BackgroundTermConsumerHarness.term()
            val complete = ShenzhenCreditProgress(20.0, 10.0, 10.0)
            val partial = ShenzhenCreditProgress(20.0, 1.0, 19.0)
            val row = ScoreDetailCacheEntity(
                "SHENZHEN:student", "credit-progress:${term.id}", Gson().toJson(complete), 1234L
            )
            val dao = h.database.scoreCacheDao()
            dao.saveDetailSync(row)
            val results = mutableListOf<DataState<ShenzhenCreditProgress>>()
            val observer = Observer<DataState<ShenzhenCreditProgress>> { results += it }
            lateinit var live: LiveData<DataState<ShenzhenCreditProgress>>
            BackgroundTermConsumerHarness.main {
                live = h.repository.getShenzhenCreditProgress(term)
                live.observeForever(observer)
            }
            try {
                withTimeout(10_000) { remote.active.await() }
                BackgroundTermConsumerHarness.main {
                    remote.value = DataState(partial.copy(loadingDetails = true))
                    remote.value = DataState(partial).setRetryState(DataState.STATE.NOT_LOGGED_IN)
                }
                assertEquals(listOf(complete, complete), results.map { it.data })
                assertEquals(DataState.STATE.NOT_LOGGED_IN, results.last().stateRetried)
                assertTrue(results.last().refreshFailed)
                assertEquals(row.cachedAt, results.last().cachedAtMillis)
                assertEquals(row, dao.getDetailSync(row.ownerKey, row.cacheKey))
            } finally {
                BackgroundTermConsumerHarness.main { live.removeObserver(observer) }
            }
        }
    }

    @Test
    fun cacheThenRemoteEmitsOrderedStatesAndPersistsRemoteRows() = runBlocking {
        BackgroundTermConsumerHarness().use { harness ->
            val term = BackgroundTermConsumerHarness.term()
            val gson = Gson()
            harness.database.scoreCacheDao().saveScoreSync(
                ScoreCacheEntity(
                    ownerKey = "BENBU:student",
                    termYearCode = term.yearCode,
                    termTermCode = term.termCode,
                    testType = EASService.TestType.NORMAL.name,
                    scoresJson = gson.toJson(listOf(BackgroundTermConsumerHarness.score("cached"))),
                    summaryJson = null,
                    cachedAt = System.currentTimeMillis(),
                )
            )
            val remote = BackgroundTermConsumerHarness.score("remote")
            harness.scoresOnce = { _, _, _ -> DataState(listOf(remote)) }

            val states = harness.repository
                .getPersonalScoresWithSummaryFlow(term, EASService.TestType.NORMAL)
                .toList()

            assertEquals(listOf(true, false), states.map { it.fromCache })
            assertEquals("cached", states[0].data?.items?.single()?.courseName)
            assertEquals("remote", states[1].data?.items?.single()?.courseName)
            val persisted = harness.database.scoreCacheDao().getScoreSync(
                "BENBU:student", term.yearCode, term.termCode, EASService.TestType.NORMAL.name,
            )
            assertTrue(persisted?.scoresJson.orEmpty().contains("remote"))
        }
    }

    @Test
    fun failedRemoteKeepsCachedScoresAndMarksThemStale() = runBlocking {
        BackgroundTermConsumerHarness().use { harness ->
            val term = BackgroundTermConsumerHarness.term()
            val gson = Gson()
            val cachedAt = 1_700_000_000_000L
            harness.database.scoreCacheDao().saveScoreSync(
                ScoreCacheEntity(
                    ownerKey = "BENBU:student",
                    termYearCode = term.yearCode,
                    termTermCode = term.termCode,
                    testType = EASService.TestType.NORMAL.name,
                    scoresJson = gson.toJson(listOf(BackgroundTermConsumerHarness.score("cached"))),
                    summaryJson = null,
                    cachedAt = cachedAt,
                )
            )
            harness.scoresOnce = { _, _, _ -> DataState(DataState.STATE.FETCH_FAILED, "offline") }

            val states = harness.repository
                .getPersonalScoresWithSummaryFlow(term, EASService.TestType.NORMAL)
                .toList()

            assertEquals(2, states.size)
            assertEquals("cached", states[0].data?.items?.single()?.courseName)
            assertEquals(cachedAt, states[0].cachedAtMillis)
            assertEquals(DataState.STATE.SUCCESS, states[1].state)
            assertTrue(states[1].refreshFailed)
            assertEquals(cachedAt, states[1].cachedAtMillis)
            assertEquals("offline", states[1].message)
            assertEquals("cached", states[1].data?.items?.single()?.courseName)
        }
    }

    @Test
    fun cancelledRemoteDoesNotWriteScoreCache() = runBlocking {
        BackgroundTermConsumerHarness().use { harness ->
            val entered = CompletableDeferred<Unit>()
            harness.scoresOnce = { _, _, _ ->
                entered.complete(Unit)
                awaitCancellation()
            }
            val job = launch {
                harness.repository
                    .getPersonalScoresWithSummaryFlow(
                        BackgroundTermConsumerHarness.term(), EASService.TestType.NORMAL,
                    )
                    .collect()
            }
            withTimeout(10_000) { entered.await() }
            job.cancelAndJoin()
            assertEquals(
                null,
                harness.database.scoreCacheDao().getScoreSync(
                    "BENBU:student", "2025-2026", "1", EASService.TestType.NORMAL.name,
                ),
            )
        }
    }

    @Test
    fun uncachedQueryReturnsRemoteRowsWithoutReplacingExistingCache() = runBlocking {
        BackgroundTermConsumerHarness().use { harness ->
            val term = BackgroundTermConsumerHarness.term()
            val gson = Gson()
            harness.database.scoreCacheDao().saveScoreSync(
                ScoreCacheEntity(
                    ownerKey = "BENBU:student",
                    termYearCode = term.yearCode,
                    termTermCode = term.termCode,
                    testType = EASService.TestType.NORMAL.name,
                    scoresJson = gson.toJson(listOf(BackgroundTermConsumerHarness.score("original"))),
                    summaryJson = null,
                    cachedAt = System.currentTimeMillis(),
                ),
            )
            harness.scoresOnce = { _, _, _ ->
                DataState(listOf(BackgroundTermConsumerHarness.score("uncached")))
            }

            val states = harness.repository
                .getPersonalScoresWithSummaryFlow(
                    term,
                    EASService.TestType.NORMAL,
                    useCache = false,
                )
                .toList()

            assertEquals(1, states.size)
            assertEquals("uncached", states.single().data?.items?.single()?.courseName)
            val persisted = harness.database.scoreCacheDao().getScoreSync(
                "BENBU:student", term.yearCode, term.termCode, EASService.TestType.NORMAL.name,
            )
            assertTrue(persisted?.scoresJson.orEmpty().contains("original"))
            assertFalse(persisted?.scoresJson.orEmpty().contains("uncached"))
        }
    }

    @Test
    fun newerSameKeyQueryCancelsOlderBeforeItCanEmitOrWrite() = runBlocking {
        BackgroundTermConsumerHarness().use { harness ->
            val firstEntered = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val calls = AtomicInteger()
            harness.scoresOnce = { _, _, _ ->
                if (calls.getAndIncrement() == 0) {
                    firstEntered.complete(Unit)
                    releaseFirst.await()
                    DataState(listOf(BackgroundTermConsumerHarness.score("old")))
                } else {
                    DataState(listOf(BackgroundTermConsumerHarness.score("new")))
                }
            }
            val first = async {
                runCatching {
                    harness.repository
                        .getPersonalScoresWithSummaryFlow(
                            BackgroundTermConsumerHarness.term(), EASService.TestType.NORMAL,
                        )
                        .toList()
                }
            }
            withTimeout(10_000) { firstEntered.await() }
            val second = harness.repository
                .getPersonalScoresWithSummaryFlow(
                    BackgroundTermConsumerHarness.term(), EASService.TestType.NORMAL,
                )
                .toList()
            releaseFirst.complete(Unit)
            val firstResult = first.await()
            assertTrue(firstResult.isFailure)
            assertTrue(firstResult.exceptionOrNull() is CancellationException)
            assertFalse(second.any { it.data?.items?.singleOrNull()?.courseName == "old" })
            assertEquals("new", second.last().data?.items?.single()?.courseName)
            val persisted = harness.database.scoreCacheDao().getScoreSync(
                "BENBU:student", "2025-2026", "1", EASService.TestType.NORMAL.name,
            )
            assertTrue(persisted?.scoresJson.orEmpty().contains("new"))
            assertFalse(persisted?.scoresJson.orEmpty().contains("old"))
        }
    }
}
