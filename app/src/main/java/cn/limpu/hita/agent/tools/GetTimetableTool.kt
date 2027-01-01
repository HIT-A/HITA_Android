package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.timetable.TimetableAgentInput

class GetTimetableTool : SuspendingReActTool {
    override suspend fun execute(input: ReActToolInput): String {
        if (!input.easRepository.getEasToken().isLogin()) {
            return AgentToolAccess.loginRequiredJson("课表查询")
        }
        val range = TimetableQueryArgs.resolve(input.actionInput, input.userMessage)
        val explicitTimetableId = ReActToolArgs.optString(
            ReActToolArgs.parseObject(input.actionInput),
            "timetable_id",
        ).ifBlank { input.timetableId }

        val agentInput = TimetableAgentInput(
            application = input.application,
            action = TimetableAgentInput.Action.GET_LOCAL_TIMETABLE,
            timetableId = explicitTimetableId,
            fromMs = range.fromMs,
            toMs = range.toMs,
        )

        val info = ToolHelper.formatTimetableResult(
            ToolHelper.runTimetableTool(agentInput, input.agentProvider, input.onTrace),
        )
        val scopeNote = if (explicitTimetableId == null) "（当前显示目标课表）" else ""
        return if (info.isBlank()) {
            "[${range.dateLabel}]$scopeNote 没有已导入的课程/考试/活动安排"
        } else {
            "[${range.dateLabel}]$scopeNote\n$info"
        }
    }
}
