package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.gateway.AgentSessionGuard
import cn.limpu.hita.agent.gateway.AgentWeekTime
import cn.limpu.hita.agent.gateway.AndroidAgentContextProvider
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

class QueryFriendTimetablesTool(
    private val contextFactory: (ReActToolInput) -> cn.limpu.hita.agent.gateway.AgentToolContext = {
        AndroidAgentContextProvider.fromInput(it)
    },
) : SuspendingReActTool {

    override suspend fun execute(input: ReActToolInput): String =
        run(contextFactory(input), input.actionInput)

    suspend fun run(
        context: cn.limpu.hita.agent.gateway.AgentToolContext,
        actionInput: String,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val before = context.gateway.session()
        AgentToolAccess.authorize("query_friend_timetables", before.loggedIn, before.campus, actionInput)?.let {
            return it
        }

        val obj = ReActToolArgs.parseObject(actionInput)
        val friendQuery = ReActToolArgs.optString(obj, "friend", "keyword", "name").ifBlank { null }
        val mode = ReActToolArgs.optString(obj, "mode").ifBlank { "list" }.lowercase(Locale.ROOT)
        if (mode !in VALID_MODES) {
            return AgentToolAccess.invalidParamJson("mode", "mode 仅支持 list、schedule、free_time")
        }
        val weekOffset = (ReActToolArgs.optInt(obj, "week_offset") ?: 0).coerceIn(-26, 52)
        val mondayMs = AgentWeekTime.mondayStartMs(weekOffset, nowMs)

        val allFriends = context.gateway.listFriends()
        if (!AgentSessionGuard.sameAuthenticatedSession(before, context.gateway.session())) {
            return AgentToolAccess.sessionChangedJson()
        }

        val matched = if (friendQuery.isNullOrBlank()) {
            allFriends
        } else {
            allFriends.filter { friend ->
                friend.displayName.contains(friendQuery, ignoreCase = true) ||
                    friend.shareId.equals(friendQuery, ignoreCase = true)
            }
        }

        if (mode == "list") {
            val arr = JSONArray()
            matched.forEach { friend ->
                arr.put(
                    JSONObject()
                        .put("display_name", friend.displayName)
                        .put("term_name", friend.termName)
                        .put("mode", friend.mode)
                        .put("start_date", formatAgentDate(friend.startMs, "yyyy-MM-dd"))
                        .put("end_date", formatAgentDate(friend.endMs, "yyyy-MM-dd"))
                        .put("updated_at", formatAgentDate(friend.updatedAtMs, "yyyy-MM-dd HH:mm")),
                )
            }
            return JSONObject()
                .put("ok", true)
                .put("mode", "list")
                .put("total_saved_friends", allFriends.size)
                .put("matched_friend_count", matched.size)
                .put("friends", arr)
                .putTextIfPresent("hint", if (matched.isEmpty()) "本地还没有匹配的好友课表快照；可在课表页「分享与好友」导入好友口令。" else null)
                .toString()
        }

        if (matched.isEmpty()) {
            return JSONObject()
                .put("ok", true)
                .put("mode", mode)
                .put("matched_friend_count", 0)
                .put("message", "未找到匹配「$friendQuery」的已导入好友课表快照。")
                .toString()
        }

        val target = matched.first()
        val otherMatchedNames = matched.drop(1).map { it.displayName }

        if (mode == "schedule") {
            val snapshot = context.gateway.friendWeekSchedule(target.shareId, mondayMs)
            if (!AgentSessionGuard.sameAuthenticatedSession(before, context.gateway.session())) {
                return AgentToolAccess.sessionChangedJson()
            }
            if (snapshot == null) {
                return AgentToolAccess.invalidParamJson("friend", "好友快照不存在或数据校验失败")
            }

            val slotsArr = JSONArray()
            snapshot.slots.forEach { slot ->
                val objSlot = JSONObject()
                    .put("date", formatAgentDate(slot.startMs, "yyyy-MM-dd"))
                    .put("start_time", formatAgentDate(slot.startMs, "HH:mm"))
                    .put("end_time", formatAgentDate(slot.endMs, "HH:mm"))
                if (snapshot.friend.mode == "FULL" && !slot.courseName.isNullOrBlank()) {
                    objSlot.put("course_name", slot.courseName)
                }
                slotsArr.put(objSlot)
            }
            return JSONObject()
                .put("ok", true)
                .put("mode", "schedule")
                .put("friend", snapshot.friend.displayName)
                .put("share_mode", snapshot.friend.mode)
                .put("week_start", formatAgentDate(mondayMs, "yyyy-MM-dd"))
                .put("slot_count", snapshot.slots.size)
                .putTextIfPresent("other_matched_friends", otherMatchedNames.joinToString("、"))
                .put("slots", slotsArr)
                .toString()
        }

        // mode == "free_time"
        val free = context.gateway.commonFreeTime(target.shareId, mondayMs)
        if (!AgentSessionGuard.sameAuthenticatedSession(before, context.gateway.session())) {
            return AgentToolAccess.sessionChangedJson()
        }
        if (free.status != "ok") {
            val message = when (free.status) {
                "missing_own_timetable" -> "当前没有可用的本地显示目标课表，无法计算共同空闲。"
                "incompatible_periods" -> "好友课表与当前显示课表的节次作息结构不一致，不能按共同节次比较；可分别查看各自课表时间。"
                else -> "暂时无法计算该周共同空闲（${free.status}）。"
            }
            return JSONObject()
                .put("ok", false)
                .put("error", free.status)
                .put("message", message)
                .toString()
        }

        val windowsArr = JSONArray()
        free.freeWindows.forEach { window ->
            windowsArr.put(
                JSONObject()
                    .put("date", window.date)
                    .put("start_time", formatAgentDate(window.startMs, "HH:mm"))
                    .put("end_time", formatAgentDate(window.endMs, "HH:mm")),
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("mode", "free_time")
            .put("friend", free.friendName)
            .put("share_mode", free.mode)
            .put("week_start", formatAgentDate(free.weekStartMs, "yyyy-MM-dd"))
            .put("rule", "共同空闲表示该节双方均无课程占用（仅按课表 CLASS 与好友占用比较，不含考试或其他个人日程）")
            .putTextIfPresent("other_matched_friends", otherMatchedNames.joinToString("、"))
            .put("free_window_count", windowsArr.length())
            .put("free_windows", windowsArr)
            .toString()
    }

    private companion object {
        val VALID_MODES = setOf("list", "schedule", "free_time")
    }
}
