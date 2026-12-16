package cn.limpu.hita.ui.eas.classroom

import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.model.classroom.ClassroomItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmptyClassroomStatusTest {
    @Test fun benbuNumericOrderKeepsRepeatedRoomsAndTheirDetails() {
        val rooms = listOf("正心603", "正心1008", "正心103", "正心11", "正心205", "正心103")
            .mapIndexed { index, label -> ClassroomItem().apply { name = label; capacity = index } }
        assertEquals(listOf(3, 2, 5, 4, 0, 1), sortBenbuClassrooms(rooms).map { it.capacity })
    }

    @Test fun sameNamesDoNotShareOccupancyAndCurrentTakesPriority() {
        val free = ClassroomItem().apply { name = "正心101" }
        val busy = ClassroomItem().apply {
            name = free.name
            scheduleList.add(JSONObject().put("XQJ", 1).put("XJ", 2).put("JYBJ", "占用"))
            scheduleList.add(JSONObject().put("XQJ", 1).put("XJ", 1).put("PKBJ", "占用"))
        }
        assertEquals("空闲", getClassroomState(free, 10, 1))
        assertEquals("被占", getClassroomState(busy, 10, 1))
        assertEquals("将占", getClassroomState(busy, 15, 1))
        assertEquals("空闲", getClassroomState(busy, 10, 2))
        assertEquals("未知", getClassroomState(busy, null, 1))
    }
}
