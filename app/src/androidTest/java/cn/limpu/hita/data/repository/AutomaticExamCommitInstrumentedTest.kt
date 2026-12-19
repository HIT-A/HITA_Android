package cn.limpu.hita.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.model.eas.ExamItem
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.repository.today.TodayReadState
import com.limpu.component.data.DataState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real complete new automatic import, including its exam transaction. */
@RunWith(AndroidJUnit4::class)
class AutomaticExamCommitInstrumentedTest {
    private fun exam(name: String) = ExamItem().apply {
        courseName = name; examDate = "2026-03-30"; examTime = "09:00-11:00"; examLocation = "A101"
    }

    @Test fun examInsertDoesNotMaskFailedTimetableCheck() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            fixture.import()
            fixture.fetchCourses = { DataState(DataState.STATE.FETCH_FAILED) }
            fixture.fetchExams = { DataState(listOf(exam("first"))) }
            val result = CompletableDeferred<AutoImportResult>()
            fixture.importer.startAutoImportCurrentTimetable(true) { result.complete(it) }!!.join()
            assertEquals(AutoImportResult.FAILED, result.await())
            assertEquals(1, fixture.database.eventItemDao().getExamEventsSync().size)
        }
    }

    @Test fun foregroundReadSupersedesDelayedAutomaticExamWrite() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            fixture.fetchExams = {
                started.complete(Unit)
                release.await()
                DataState(listOf(exam("older")))
            }
            val result = CompletableDeferred<AutoImportResult>()
            val task = fixture.importer.startAutoImportCurrentTimetable(true) { result.complete(it) }!!
            withTimeout(10_000) { started.await() }
            val ticket = fixture.examReads.begin(fixture.state.current(), TimetableImportFlowHarness.term().id)
            assertTrue(fixture.examReads.finish(ticket, DataState(listOf(exam("newer")))))
            release.complete(Unit)
            withTimeout(10_000) { task.join() }
            assertEquals(AutoImportResult.SUCCESS, result.await())
            assertTrue(fixture.database.eventItemDao().getExamEventsSync().isEmpty())
            val read = fixture.examReads.state.value.terms[TimetableImportFlowHarness.term().id] as TodayReadState.Ready
            assertEquals("newer", read.value.items.single().courseName)
        }
    }

    @Test fun cancellationWhileWaitingForSQLiteDoesNotInsertExams() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            val examReached = CompletableDeferred<Unit>(); val releaseExam = CompletableDeferred<Unit>()
            val examThread = AtomicReference<Thread>()
            fixture.fetchExams = {
                examReached.complete(Unit); releaseExam.await()
                examThread.set(Thread.currentThread())
                DataState(listOf(exam("first")))
            }
            val result = CompletableDeferred<AutoImportResult>()
            val task = fixture.importer.startAutoImportCurrentTimetable(true) { result.complete(it) }!!
            examReached.await()
            val held = CountDownLatch(1); val release = CountDownLatch(1)
            val executor = Executors.newSingleThreadExecutor()
            val holder = executor.submit { fixture.database.runInTransaction { held.countDown(); assertTrue(release.await(10, TimeUnit.SECONDS)) } }
            try {
                assertTrue(held.await(5, TimeUnit.SECONDS)); releaseExam.complete(Unit)
                withTimeout(5_000) { while (examThread.get()?.stackTrace?.none {
                    it.className.contains("SQLiteConnectionPool") || (it.className.contains("RoomDatabase") && it.methodName.contains("beginTransaction"))
                } != false) delay(5) }
                task.cancel(); release.countDown(); holder.get(5, TimeUnit.SECONDS); task.join()
                assertEquals(AutoImportResult.FAILED, result.await())
                assertTrue(fixture.database.eventItemDao().getExamEventsSync().isEmpty())
                assertTrue(fixture.examReads.state.value.terms.isEmpty())
                assertEquals("Earlier course commit remains committed", 2, fixture.events().count { it.type == EventItem.TYPE.CLASS })
            } finally { release.countDown(); task.join(); holder.get(5, TimeUnit.SECONDS); executor.shutdownNow() }
        }
    }

    @Test fun laterExamFailureRollsBackTheAutomaticBatch() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            fixture.tables()
            fixture.database.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_second_exam BEFORE INSERT ON events WHEN NEW.name = '[考试] second' BEGIN SELECT RAISE(ABORT, 'second exam failure'); END")
            fixture.fetchExams = { DataState(listOf(exam("first"), exam("second"))) }
            val result = CompletableDeferred<AutoImportResult>()
            fixture.importer.startAutoImportCurrentTimetable(true) { result.complete(it) }!!.join()
            assertEquals(AutoImportResult.FAILED, result.await())
            assertTrue("Failed exam batch is completely retryable", fixture.database.eventItemDao().getExamEventsSync().isEmpty())
            assertTrue(fixture.examReads.state.value.terms[TimetableImportFlowHarness.term().id] is TodayReadState.Failed)
            assertEquals(2, fixture.events().count { it.type == EventItem.TYPE.CLASS })
            fixture.database.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_second_exam")
            val retried = CompletableDeferred<AutoImportResult>()
            fixture.importer.startAutoImportCurrentTimetable(true) { retried.complete(it) }!!.join()
            assertEquals(AutoImportResult.SUCCESS, retried.await())
            assertEquals(2, fixture.database.eventItemDao().getExamEventsSync().size)
            val read = fixture.examReads.state.value.terms[TimetableImportFlowHarness.term().id] as TodayReadState.Ready
            assertEquals(fixture.tables().single().id, read.value.targetTimetableId)
            assertEquals(2, read.value.items.size)
        }
    }
    @Test fun incompleteExamTimeIsRetainedOnlyAfterSuccessfulTargetTransaction() = runBlocking {
        TimetableImportFlowHarness().use { fixture ->
            fixture.fetchExams = { DataState(listOf(exam("complete"), exam("time unknown").apply { examTime = null })) }
            val result = CompletableDeferred<AutoImportResult>()
            fixture.importer.startAutoImportCurrentTimetable(true) { result.complete(it) }!!.join()
            assertEquals(AutoImportResult.SUCCESS, result.await())
            val read = fixture.examReads.state.value.terms[TimetableImportFlowHarness.term().id] as TodayReadState.Ready
            assertEquals(fixture.tables().single().id, read.value.targetTimetableId)
            assertEquals(2, read.value.items.size)
            assertEquals(1, fixture.database.eventItemDao().getExamEventsSync().size)
        }
    }

}
