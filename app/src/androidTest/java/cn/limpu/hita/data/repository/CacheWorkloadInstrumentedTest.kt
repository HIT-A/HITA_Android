package cn.limpu.hita.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.model.eas.ExamItem
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.data.source.preference.ExamCacheStore
import cn.limpu.hita.ui.main.timetable.prepareTimetableCards
import java.sql.Timestamp
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Deterministic synthetic inputs. Pass -e hitaPerf true for warm median timings on one device. */
@RunWith(AndroidJUnit4::class)
class CacheWorkloadInstrumentedTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val measure = InstrumentationRegistry.getArguments().getString("hitaPerf") == "true"

    @Test fun repeatedReadsPreserveSessionAndTermIsolation() {
        BackgroundTermConsumerHarness.IsolatedApplication(instrument.targetContext).use { context ->
            val eas = EasPreferenceSource(context)
            val token = BackgroundTermConsumerHarness.account().apply {
                webCookies["SESSION"] = "fixture-session"
                grade = "2025"
                name = "fixture"
                school = "test-school"
                major = "test-major"
            }
            eas.saveEasToken(token)
            runSamples("token-read", 100) {
                val copy = eas.getEasToken()
                assertEquals("student", copy.stuId)
                assertEquals("fixture-session", copy.webCookies.remove("SESSION"))
            }
            runSamples("source-open-and-read", 10) {
                assertEquals("fixture-session", EasPreferenceSource(context).getEasToken().webCookies["SESSION"])
            }
            runSamples("unchanged-token-save", 12) { eas.saveEasToken(token) }
            val exams = ExamCacheStore(context)
            repeat(8) { term ->
                exams.save("BENBU:student", "term-$term", List(12) { index ->
                    ExamItem().apply {
                        courseName = "exam-$term-$index"
                        examDate = "2026-12-18"
                        examTime = "09:00-11:00"
                        examLocation = "room-$index"
                        examType = "final"
                        termId = "term-$term"
                    }
                })
            }
            runSamples("exam-read", 80) {
                val snapshot = requireNotNull(exams.read("BENBU:student", "term-3"))
                assertEquals("exam-3-2", snapshot.exams[2].courseName)
                snapshot.exams[2].courseName = "mutated"
            }
        }
    }

    @Test fun weeklyCardsRetainAllOccurrences() {
        val zone = ZoneId.of("Asia/Shanghai")
        val start = LocalDate.of(2026, 12, 7).atStartOfDay(zone)
        val events = List(84) { i ->
            val millis = start.plusDays((i / 12).toLong()).plusHours(8L + i % 12).toInstant().toEpochMilli()
            EventItem().apply {
                id = "fixture-$i"
                from = Timestamp(millis)
                to = Timestamp(millis + 45 * 60_000)
            }
        }
        runSamples("week-84-cards", 80) {
            val cards = prepareTimetableCards(events, zone)
            assertEquals(84, cards.size)
            assertEquals(7, cards.last().day)
        }
    }

    private inline fun runSamples(name: String, count: Int, block: () -> Unit) {
        if (!measure) {
            repeat(3) { block() }
            return
        }
        repeat(count) { block() }
        val timings = List(7) {
            val start = System.nanoTime()
            repeat(count) { block() }
            (System.nanoTime() - start) / count
        }.sorted()
        println("HITA_PERF $name medianNs=${timings[3]} samplesNs=$timings")
    }
}
