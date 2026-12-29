package cn.limpu.hita.ui.eas.imp

import cn.limpu.hita.data.source.web.eas.OpenLabCapture
import java.time.Instant
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenLabProtocolTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val row = """{"scheduleId":1,"subjectName":"光的干涉","classDate":"2026-10-16","startTime":"14:00:00","endTime":"15:45"}"""

    @Test fun physicsUsesEarlyStartAndOrdinaryScheduleUsesRealEnd() {
        val physics = capture(row, true).lessons.single()
        assertEquals(Instant.parse("2026-10-16T05:45:00Z").toEpochMilli(), physics.start)
        assertEquals(Instant.parse("2026-10-16T07:30:00Z").toEpochMilli(), physics.end)
        assertEquals(5 to 2, physics.first to physics.count)
        val ordinary = capture(row, false).lessons.single()
        assertEquals(Instant.parse("2026-10-16T06:00:00Z").toEpochMilli(), ordinary.start)
        assertEquals(Instant.parse("2026-10-16T07:45:00Z").toEpochMilli(), ordinary.end)
        assertEquals(5 to 2, ordinary.first to ordinary.count)
    }

    @Test fun captureDeduplicatesAndRejectsAnEntireInvalidBatch() {
        assertEquals(1, capture("$row,$row", true).lessons.size)
        val invalid = row.replace("2026-10-16", "2026-02-29")
        assertEquals(OpenLabCapture.Status.INVALID, OpenLabCapture.parse("""{"status":"ok","rows":[$row,$invalid]}""", true, zone))
        assertEquals(OpenLabCapture.Status.AUTH, OpenLabCapture.parse("""{"status":"auth"}""", true, zone))
        assertTrue(capture("", true).lessons.isEmpty())
        assertTrue(capture(row.replace("14:00:00", "14:10:00"), true).lessons.single().estimated)
        assertEquals(OpenLabCapture.Status.INVALID, OpenLabCapture.parse("""{"status":"ok","rows":[${row.replace("14:00:00", "23:00:00")}]}""", true, zone))
    }

    @Test fun onlyExactSchoolOriginsCanHostThePortalAndCas() {
        val site = OpenLabSite.SCHOOL
        assertTrue(site.isSchedule("http://openlab.hitwh.edu.cn/dxwl/booking/#/lesson"))
        assertTrue(site.isCas("https://ids.hit.edu.cn/authserver/login?service=test"))
        assertFalse(site.isSchedule("http://openlab.hitwh.edu.cn/dxwl/nested/booking/#/lesson"))
        assertFalse(site.isSchedule("http://openlab.hitwh.edu.cn:8080/dxwl/booking/#/lesson"))
        assertFalse(site.isPortal("http://openlab.hitwh.edu.cn.evil.test/"))
        assertFalse(site.isPortal("http://some-user@openlab.hitwh.edu.cn/"))
        assertFalse(site.isCas("http://ids.hit.edu.cn/authserver/login"))
    }

    private fun capture(rows: String, physics: Boolean) = OpenLabCapture.parse(
        JSONObject.quote("""{"status":"ok","rows":[$rows]}"""), physics, zone,
    ) as OpenLabCapture.Schedule
}
