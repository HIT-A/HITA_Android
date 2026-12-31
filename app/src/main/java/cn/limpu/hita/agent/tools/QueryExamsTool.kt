package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.gateway.AgentExamEntry
import cn.limpu.hita.agent.gateway.AgentSessionGuard
import cn.limpu.hita.agent.gateway.AndroidAgentContextProvider
import org.json.JSONArray
import org.json.JSONObject

class QueryExamsTool(
    private val contextFactory: (ReActToolInput) -> cn.limpu.hita.agent.gateway.AgentToolContext = {
        AndroidAgentContextProvider.fromInput(it)
    },
) : SuspendingReActTool {

    override suspend fun execute(input: ReActToolInput): String =
        run(contextFactory(input), input.actionInput)

    suspend fun run(context: cn.limpu.hita.agent.gateway.AgentToolContext, actionInput: String): String {
        val before = context.gateway.session()
        AgentToolAccess.authorize("query_exams", before.loggedIn, before.campus, actionInput)?.let { return it }

        val obj = ReActToolArgs.parseObject(actionInput)
        val term = ReActToolArgs.optString(obj, "term", "term_id").ifBlank { null }
        val keyword = ReActToolArgs.optString(obj, "keyword", "query").ifBlank { null }
        val online = ReActToolArgs.optBoolean(obj, "online") ?: true
        val includeLocal = ReActToolArgs.optBoolean(obj, "include_local_timetable") ?: true
        val limit = (ReActToolArgs.optInt(obj, "limit") ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)

        val bundle = context.gateway.queryExams(term, online)
        if (!AgentSessionGuard.sameAuthenticatedSession(before, context.gateway.session())) {
            return AgentToolAccess.sessionChangedJson()
        }

        val filteredOfficial = bundle.officialAndMemoExams.filter { matchesKeyword(it, keyword) }
        val shownOfficial = filteredOfficial.take(limit)
        val filteredLocal = bundle.localTimetableExams.filter { matchesKeyword(it, keyword) }

        val officialArr = JSONArray()
        shownOfficial.forEach { entry ->
            officialArr.put(
                JSONObject()
                    .put("course_name", entry.courseName)
                    .put("date", entry.date)
                    .put("time", entry.time)
                    .put("type", entry.type)
                    .put("location", entry.location)
                    .putTextIfPresent("term_name", entry.termName)
                    .put("origin", if (entry.origin == "memo") "考试备忘录" else "教务考试"),
            )
        }

        val root = JSONObject()
            .put("ok", true)
            .put("campus", AgentToolAccess.agentCampusCode(before.campus))
            .put("term_label", bundle.termLabel ?: JSONObject.NULL)
            .put("official_source", bundle.officialSource)
            .put("is_stale", bundle.officialIsStale)
            .put("cached_at", bundle.officialCachedAtMs?.let { formatAgentDate(it, "yyyy-MM-dd HH:mm") } ?: JSONObject.NULL)
            .put("total_matching_official_and_memo", filteredOfficial.size)
            .put("returned_official_and_memo", officialArr.length())
            .put("truncated", filteredOfficial.size > officialArr.length())
            .put("exams", officialArr)
        root.putTextIfPresent("message", bundle.officialMessage)
        if (includeLocal) {
            val localArr = JSONArray()
            filteredLocal.take(MAX_LOCAL_SHOWN).forEach { entry ->
                localArr.put(
                    JSONObject()
                        .put("course_name", entry.courseName)
                        .put("date", entry.date)
                        .put("time", entry.time)
                        .put("location", entry.location),
                )
            }
            root.put("local_timetable_exams", localArr)
        }
        return root.toString()
    }

    private fun matchesKeyword(entry: AgentExamEntry, keyword: String?): Boolean {
        if (keyword.isNullOrBlank()) return true
        return entry.courseName.contains(keyword, ignoreCase = true) ||
            entry.location.contains(keyword, ignoreCase = true) ||
            entry.type.contains(keyword, ignoreCase = true)
    }

    private companion object {
        const val DEFAULT_LIMIT = 30
        const val MAX_LIMIT = 50
        const val MAX_LOCAL_SHOWN = 30
    }
}
