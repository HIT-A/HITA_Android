package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.remote.AgentBackendClient

class RagSearchTool : ReActTool {
    override fun execute(input: ReActToolInput): String? {
        return try {
            val query = extractParam(input.actionInput)
            if (query.isBlank()) {
                return "RAG 查询失败: 缺少查询词"
            }
            AgentBackendClient.ragQuerySync(query) ?: "无法执行 RAG 查询"
        } catch (e: Exception) {
            "RAG 查询失败：${e.message ?: "未知错误"}"
        }
    }

    private fun extractParam(actionInput: String): String =
        ReActToolArgs.stringParam(actionInput, listOf("query", "keyword", "param"))
}
