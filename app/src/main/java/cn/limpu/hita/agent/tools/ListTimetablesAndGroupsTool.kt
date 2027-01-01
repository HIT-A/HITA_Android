package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.gateway.AgentSessionGuard
import cn.limpu.hita.agent.gateway.AndroidAgentContextProvider
import org.json.JSONArray
import org.json.JSONObject

class ListTimetablesAndGroupsTool(
    private val contextFactory: (ReActToolInput) -> cn.limpu.hita.agent.gateway.AgentToolContext = {
        AndroidAgentContextProvider.fromInput(it)
    },
) : SuspendingReActTool {

    override suspend fun execute(input: ReActToolInput): String =
        run(contextFactory(input), input.actionInput)

    suspend fun run(context: cn.limpu.hita.agent.gateway.AgentToolContext, actionInput: String): String {
        val before = context.gateway.session()
        AgentToolAccess.authorize("list_timetables_and_groups", before.loggedIn, before.campus, actionInput)?.let {
            return it
        }
        val overview = context.gateway.listTimetablesAndGroups()
        if (!AgentSessionGuard.sameAuthenticatedSession(before, context.gateway.session())) {
            return AgentToolAccess.sessionChangedJson()
        }

        val timetablesArr = JSONArray()
        overview.timetables.forEach { table ->
            timetablesArr.put(
                JSONObject()
                    .put("timetable_id", table.id)
                    .put("name", table.name)
                    .put("start_date", formatAgentDate(table.startMs, "yyyy-MM-dd"))
                    .put("end_date", formatAgentDate(table.endMs, "yyyy-MM-dd"))
                    .put("current_week", if (table.currentWeek > 0) table.currentWeek else JSONObject.NULL)
                    .putTextIfPresent("group_name", table.groupName),
            )
        }
        val groupsArr = JSONArray()
        overview.groups.forEach { group ->
            groupsArr.put(
                JSONObject()
                    .put("name", group.name)
                    .put("member_count", group.memberNames.size)
                    .put("members", stringJsonArray(group.memberNames)),
            )
        }

        return JSONObject()
            .put("ok", true)
            .put("campus", AgentToolAccess.agentCampusCode(before.campus))
            .put("current_week", overview.currentWeek ?: JSONObject.NULL)
            .put(
                "display_scope",
                overview.displayScope?.let { scope ->
                    JSONObject()
                        .put("type", scope.kind)
                        .put("name", scope.name)
                        .put("timetable_count", scope.timetableCount)
                        .put("current_week", scope.currentWeek ?: JSONObject.NULL)
                } ?: JSONObject.NULL,
            )
            .put("timetable_count", overview.timetables.size)
            .put("group_count", overview.groups.size)
            .put("timetables", timetablesArr)
            .put("groups", groupsArr)
            .toString()
    }
}
