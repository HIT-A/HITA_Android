package cn.limpu.hita.ui.widgets

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class WidgetRefreshSchedulerTest {
    @Test
    fun schedulesNextMidnightAcrossTheYearBoundary() {
        val now = Instant.parse("2026-12-31T15:59:59.999Z")
        val zone = ZoneId.of("Asia/Shanghai")
        assertEquals(
            Instant.parse("2026-12-31T16:00:00Z").toEpochMilli(),
            WidgetRefreshScheduler.nextRefreshAt(now, zone),
        )
        assertEquals(
            Instant.parse("2027-01-01T16:00:00Z").toEpochMilli(),
            WidgetRefreshScheduler.nextRefreshAt(now.plusMillis(1), zone),
        )
    }

    @Test
    fun recomputesTheNextLocalMidnightAfterATimeZoneChange() {
        val now = Instant.parse("2026-03-08T05:00:00Z")
        assertEquals(
            Instant.parse("2026-03-09T04:00:00Z").toEpochMilli(),
            WidgetRefreshScheduler.nextRefreshAt(now, ZoneId.of("America/New_York")),
        )
        assertEquals(
            Instant.parse("2026-03-08T16:00:00Z").toEpochMilli(),
            WidgetRefreshScheduler.nextRefreshAt(now, ZoneId.of("Asia/Shanghai")),
        )
    }
}
