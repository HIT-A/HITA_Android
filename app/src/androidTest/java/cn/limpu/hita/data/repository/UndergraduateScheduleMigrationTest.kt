package cn.limpu.hita.data.repository

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.model.eas.EASToken.Campus
import cn.limpu.hita.data.model.timetable.TimeInDay
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.source.web.eas.CampusDefaultSchedule
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UndergraduateScheduleMigrationTest {
    @Test fun emptyUndergraduateTableUsesCampusHoursAndKeepsSavedTimes() {
        for (campus in Campus.entries) {
            TimetableImportFlowHarness(campus).use { f ->
                val repository = TimetableRepository(f.application, f.database, DisplayScopeSelector {
                    error("Creating a blank timetable must not switch the display scope")
                })
                val expected = CampusDefaultSchedule.undergraduate(campus)
                val empty = repository.ensureDefaultCustomTimetableSync {}
                assertEquals(12, empty.scheduleStructure.size)
                assertEquals(expected, empty.scheduleStructure)
                assertEquals(0, f.events().size)
                val custom = expected.map { it.clone() }.also { it.first().from.minute = 12 }
                f.timetablePreferences.saveSchedules(custom)
                f.database.timetableDao().deleteTimetablesSync(listOf(empty))
                assertEquals(custom, repository.ensureDefaultCustomTimetableSync {}.scheduleStructure)
            }
        }
    }

    @Test fun oldInstallExpandsOnlyIdentifiableUndergraduatePrefixesOnce() {
        TimetableImportFlowHarness().use { f ->
            val dao = f.database.timetableDao()
            val prefs = f.application.getSharedPreferences("timetable_structure_migration", Context.MODE_PRIVATE)
            prefs.edit().putBoolean("obsolete_structure_v1_done", true)
                .putBoolean("shenzhen_repair_v1_done", true).apply()
            val expected = mutableMapOf<String, List<TimePeriodInDay>>()
            fun add(code: String?, periods: List<TimePeriodInDay>, target: List<TimePeriodInDay> = periods): Timetable {
                val table = Timetable().apply {
                    this.code = code
                    scheduleStructure = periods
                    name = "已改名"
                    groupId = "group"
                }
                dao.saveTimetableSync(table)
                expected[table.id] = target
                return table
            }

            val benbu = CampusDefaultSchedule.undergraduate(Campus.BENBU)
            val weihai = CampusDefaultSchedule.undergraduate(Campus.WEIHAI)
            val shenzhen = CampusDefaultSchedule.undergraduate(Campus.SHENZHEN)
            val partial = add("BENBU:2026-20271", benbu.take(8), benbu)
            add("WEIHAI:2026-20271", weihai.take(2), weihai)
            add("SHENZHEN:2026-20271", shenzhen.take(10), shenzhen)
            add(null, benbu.take(8))
            add("2026-20271", weihai.take(6))
            add("BENBU:2025-20261", benbu.take(4))
            add("WEIHAI_GRAD:2026-20271", weihai.take(8))
            add("BENBU:2024-20251", benbu.take(4) + TimePeriodInDay(TimeInDay(14, 0), TimeInDay(14, 50)))
            val custom = weihai.take(8).map { it.clone() }.also { it[6].from.minute = 3 }
            f.timetablePreferences.saveSchedules(custom)
            add("WEIHAI:2025-20261", custom)
            add("SHENZHEN:2025-20261", shenzhen + TimePeriodInDay(TimeInDay(22, 35), TimeInDay(23, 15)))

            TimetableScheduleStructureMigration.run(f.application, f.database)
            assertEquals(expected, f.tables().associate { it.id to it.scheduleStructure })
            assertEquals(custom, f.timetablePreferences.getSchedule(true))
            assertEquals("已改名", dao.getTimetableByIdSync(partial.id)?.name)
            assertEquals("group", dao.getTimetableByIdSync(partial.id)?.groupId)
            assertEquals(0, f.events().size)

            // 标记成功后，不重复扫描或改动日后导入的表。
            val later = add("WEIHAI:2024-20251", weihai.take(8))
            TimetableScheduleStructureMigration.run(f.application, f.database)
            assertEquals(weihai.take(8), dao.getTimetableByIdSync(later.id)?.scheduleStructure)
        }
    }
}
