package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.remote.AgentBackendClient

class SearchTeacherTool : ReActTool {
    override fun execute(input: ReActToolInput): String? {
        return try {
            val query = extractParam(input.actionInput)
            if (query.isBlank()) {
                return "教师搜索失败: 缺少教师姓名"
            }
            AgentBackendClient.searchTeacherSync(query) ?: "无法执行教师搜索"
        } catch (e: Exception) {
            "教师搜索失败：${e.message ?: "未知错误"}"
        }
    }

    private fun extractParam(actionInput: String): String =
        ReActToolArgs.stringParam(actionInput, listOf("name", "teacher_name", "param"))
}
