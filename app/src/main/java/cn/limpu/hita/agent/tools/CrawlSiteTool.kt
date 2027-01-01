package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.remote.AgentBackendClient

class CrawlSiteTool : ReActTool {
    override fun execute(input: ReActToolInput): String? {
        return try {
            val (url, maxPages) = extractParams(input.actionInput)
            if (url.isBlank()) return "启动站点爬取失败：缺少 url 参数"
            AgentBackendClient.crawlSiteSync(url, maxPages.coerceIn(1, 50)) ?: "无法启动站点爬取"
        } catch (e: Exception) {
            "启动站点爬取失败：${e.message ?: "未知错误"}"
        }
    }

    private fun extractParams(actionInput: String): Pair<String, Int> {
        val url = ReActToolArgs.stringParam(actionInput, listOf("url", "param"))
        val maxPages = ReActToolArgs.optInt(ReActToolArgs.parseObject(actionInput), "max_pages") ?: 10
        return Pair(url, maxPages)
    }
}
