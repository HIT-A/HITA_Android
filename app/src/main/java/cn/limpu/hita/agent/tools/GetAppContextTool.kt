package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.gateway.AgentSessionGuard
import cn.limpu.hita.agent.gateway.AndroidAgentContextProvider
import cn.limpu.hita.agent.gateway.AgentWeekTime
import cn.limpu.hita.data.model.eas.EASToken
import java.util.Calendar
import org.json.JSONObject

/** 读取当前宿主环境与登录上下文；未登录只返回时间与未登录标记。 */
class GetAppContextTool(
    private val contextFactory: (ReActToolInput) -> cn.limpu.hita.agent.gateway.AgentToolContext = {
        AndroidAgentContextProvider.fromInput(it)
    },
) : SuspendingReActTool {

    override suspend fun execute(input: ReActToolInput): String =
        run(contextFactory(input), input.actionInput)

    suspend fun runWithClock(
        context: cn.limpu.hita.agent.gateway.AgentToolContext,
        nowMs: Long,
    ): String {
        val session = context.gateway.session()
        val dayOfWeekLabel = run {
            val cal = Calendar.getInstance(AgentWeekTime.campusTimeZone).apply { timeInMillis = nowMs }
            val idx = (cal.get(Calendar.DAY_OF_WEEK) - Calendar.MONDAY + 7) % 7
            listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")[idx]
        }
        val root = JSONObject()
            .put("ok", true)
            .put("current_time", formatAgentDate(nowMs, "yyyy-MM-dd HH:mm"))
            .put("day_of_week", dayOfWeekLabel)
            .put("time_zone", AgentWeekTime.campusTimeZone.id)
            .put("logged_in", session.loggedIn)

        if (!session.loggedIn) return root.toString()

        val env = context.gateway.environment()
        // 读取环境后再次确认仍是同一登录会话，避免跨账号返回旧课表显示目标。
        if (!AgentSessionGuard.sameAuthenticatedSession(session, context.gateway.session())) {
            return AgentToolAccess.sessionChangedJson()
        }

        root.put("campus", AgentToolAccess.agentCampusCode(session.campus))
            .put("campus_title", AgentToolAccess.agentCampusTitle(session.campus))
            .put("student_type", if (session.stutype == EASToken.TYPE.UNDERGRAD) "undergrad" else "grad")
            .put("student_type_label", if (session.stutype == EASToken.TYPE.UNDERGRAD) "本科" else "研究生")
            .put("teaching_week", env.currentWeek ?: JSONObject.NULL)
            .put("display_scope", env.displayScope?.let { scope ->
                JSONObject()
                    .put("type", scope.kind)
                    .put("name", scope.name)
                    .put("timetable_count", scope.timetableCount)
                    .put("current_week", scope.currentWeek ?: JSONObject.NULL)
            } ?: JSONObject.NULL)
            .put(
                "local_data_counts",
                JSONObject()
                    .put("timetables", env.timetableCount)
                    .put("groups", env.groupCount)
                    .put("friend_snapshots", env.friendCount),
            )
        return root.toString()
    }

    suspend fun run(
        context: cn.limpu.hita.agent.gateway.AgentToolContext,
        actionInput: String,
    ): String = runWithClock(context, System.currentTimeMillis())
}
