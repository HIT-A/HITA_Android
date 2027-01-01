package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.timetable.TimetableAgentInput

class SearchTimetableTool : SuspendingReActTool {
    override suspend fun execute(input: ReActToolInput): String {
        if (!input.easRepository.getEasToken().isLogin()) {
            return AgentToolAccess.loginRequiredJson("课表搜索")
        }
        val keyword = ReActToolArgs.stringParam(
            input.actionInput,
            listOf("keyword", "query", "name", "param"),
        )
        if (keyword.isBlank()) {
            return "搜索失败：缺少关键词 keyword（正确示例：{\"keyword\":\"计算机网络\"}）"
        }

        val agentInput = TimetableAgentInput(
            application = input.application,
            action = TimetableAgentInput.Action.SEARCH_TIMETABLE,
            timetableId = input.timetableId,
            keyword = keyword,
        )

        return ToolHelper.formatTimetableResult(
            ToolHelper.runTimetableTool(agentInput, input.agentProvider, input.onTrace),
        )
    }
}
