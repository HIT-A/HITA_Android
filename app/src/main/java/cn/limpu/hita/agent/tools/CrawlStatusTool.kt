package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.remote.AgentBackendClient

class CrawlStatusTool : ReActTool {
    override fun execute(input: ReActToolInput): String? {
        return try {
            val taskId = extractTaskId(input.actionInput)
            if (taskId.isBlank()) return "获取爬取状态失败：缺少 task_id 参数"
            AgentBackendClient.crawlStatusSync(taskId) ?: "无法获取爬取状态"
        } catch (e: Exception) {
            "获取爬取状态失败：${e.message ?: "未知错误"}"
        }
    }

    private fun extractTaskId(actionInput: String): String =
        ReActToolArgs.stringParam(actionInput, listOf("task_id", "param"))
}
