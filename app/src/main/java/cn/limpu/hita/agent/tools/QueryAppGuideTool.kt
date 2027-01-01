package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.guide.AppFeatureGuide
import cn.limpu.hita.agent.gateway.AndroidAgentContextProvider
import org.json.JSONArray
import org.json.JSONObject

class QueryAppGuideTool(
    private val contextFactory: (ReActToolInput) -> cn.limpu.hita.agent.gateway.AgentToolContext = {
        AndroidAgentContextProvider.fromInput(it)
    },
) : SuspendingReActTool {

    override suspend fun execute(input: ReActToolInput): String =
        run(contextFactory(input), input.actionInput)

    suspend fun run(context: cn.limpu.hita.agent.gateway.AgentToolContext, actionInput: String): String {
        val session = context.gateway.session()
        val obj = ReActToolArgs.parseObject(actionInput)
        val query = ReActToolArgs.optString(obj, "query", "keyword", "topic").ifBlank { null }
        val limit = (ReActToolArgs.optInt(obj, "limit") ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)

        val allMatches = AppFeatureGuide.search(query, limit = AppFeatureGuide.entries.size)
        val shown = allMatches.take(limit)

        val entriesArr = JSONArray()
        shown.forEach { entry ->
            val visibleNow = entry.isVisibleNow(session.loggedIn, session.campus, session.stutype)
            val reason = when {
                visibleNow -> null
                !session.loggedIn && entry.loginRequired -> "当前未登录，该功能需教务登录后才显示/可用"
                else -> "当前账号不满足校区/培养类型条件（${entry.campusNote}）"
            }
            val item = JSONObject()
                .put("title", entry.title)
                .put("path", entry.path)
                .put("summary", entry.summary)
                .put("requires_login", entry.loginRequired)
                .put("campus_rule", entry.campusNote)
                .put("currently_visible_to_user", visibleNow)
            item.putTextIfPresent("visibility_reason", reason)
            entriesArr.put(item)
        }

        val root = JSONObject()
            .put("ok", true)
            .put("logged_in", session.loggedIn)
            .put("query", query ?: JSONObject.NULL)
            .put("total_matches", allMatches.size)
            .put("returned_count", entriesArr.length())
            .put("entries", entriesArr)
        if (session.loggedIn) {
            root.put("campus", AgentToolAccess.agentCampusCode(session.campus))
            root.put("campus_title", AgentToolAccess.agentCampusTitle(session.campus))
        }
        return root.toString()
    }

    private companion object {
        const val DEFAULT_LIMIT = 8
        const val MAX_LIMIT = 20
    }
}
