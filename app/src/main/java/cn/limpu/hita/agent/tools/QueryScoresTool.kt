package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.gateway.AgentSessionGuard
import cn.limpu.hita.agent.gateway.AndroidAgentContextProvider
import org.json.JSONArray
import org.json.JSONObject

class QueryScoresTool(
    private val contextFactory: (ReActToolInput) -> cn.limpu.hita.agent.gateway.AgentToolContext = {
        AndroidAgentContextProvider.fromInput(it)
    },
) : SuspendingReActTool {

    override suspend fun execute(input: ReActToolInput): String =
        run(contextFactory(input), input.actionInput)

    suspend fun run(context: cn.limpu.hita.agent.gateway.AgentToolContext, actionInput: String): String {
        val before = context.gateway.session()
        AgentToolAccess.authorize("query_scores", before.loggedIn, before.campus, actionInput)?.let { return it }

        val obj = ReActToolArgs.parseObject(actionInput)
        val term = ReActToolArgs.optString(obj, "term", "term_id").ifBlank { null }
        val allTerms = ReActToolArgs.optBoolean(obj, "all_terms") ?: false
        val online = ReActToolArgs.optBoolean(obj, "online") ?: true

        val result = context.gateway.queryScores(term, allTerms, online)
        // 先校验会话未切换，再返回错误明细（含可选学期列表）或成绩数据，杜绝跨会话回显。
        if (!AgentSessionGuard.sameAuthenticatedSession(before, context.gateway.session())) {
            return AgentToolAccess.sessionChangedJson()
        }

        if (result.errorCode != null) {
            return JSONObject()
                .put("ok", false)
                .put("error", result.errorCode)
                .put("message", result.errorMessage ?: "成绩查询失败")
                .toString()
        }

        val termsArr = JSONArray()
        result.terms.forEach { termData ->
            val summaryObj = JSONObject()
                .putTextIfPresent("weighted_average", termData.weightedAverage)
                .putTextIfPresent("gpa", termData.gpa)
                .putTextIfPresent("rank", termData.rank)
                .putTextIfPresent("earned_credits", termData.earnedCredits)
                .putTextIfPresent("passed_courses", termData.passedCourses)

            val coursesArr = JSONArray()
            termData.courses.take(MAX_COURSES_PER_TERM).forEach { course ->
                val obj = JSONObject()
                    .put("course_name", course.courseName)
                    .put("score", course.scoreText)
                    .put("credits", course.credits.toDouble())
                if (course.courseCode.isNotBlank()) obj.put("course_code", course.courseCode)
                if (course.courseProperty.isNotBlank()) obj.put("course_property", course.courseProperty)
                coursesArr.put(obj)
            }

            val termObj = JSONObject()
                .put("term_label", termData.termLabel)
                .put("year_code", termData.yearCode)
                .put("term_code", termData.termCode)
                .put("is_current", termData.isCurrent)
                .put("source", termData.source)
                .put("is_stale", termData.isStale)
                .put("cached_at", termData.cachedAtMs?.let { formatAgentDate(it, "yyyy-MM-dd HH:mm") } ?: JSONObject.NULL)
                .put("summary", summaryObj)
                .put("course_count", termData.courses.size)
                .put("courses_returned", coursesArr.length())
                .put("courses_truncated", termData.courses.size > coursesArr.length())
                .put("courses", coursesArr)
            termObj.putTextIfPresent("message", termData.message)
            termsArr.put(termObj)
        }

        val hasStale = result.terms.any { it.isStale }
        return JSONObject()
            .put("ok", true)
            .put("campus", AgentToolAccess.agentCampusCode(before.campus))
            .put("online_requested", online)
            .put("term_count", result.terms.size)
            .put("has_stale_data", hasStale)
            .put(
                "freshness_note",
                when {
                    result.terms.isEmpty() -> "没有可展示的成绩记录"
                    hasStale -> "包含本地缓存成绩（非实时拉取结果），请结合各学期 source、is_stale 与 cached_at 如实说明数据时间"
                    else -> "本次从教务系统实时拉取的成绩"
                },
            )
            .put("terms", termsArr)
            .toString()
    }

    private companion object {
        const val MAX_COURSES_PER_TERM = 60
    }
}
