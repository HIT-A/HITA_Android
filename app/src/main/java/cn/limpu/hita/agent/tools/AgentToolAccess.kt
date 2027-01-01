package cn.limpu.hita.agent.tools

import cn.limpu.hita.data.contacts.ContactsCampus
import cn.limpu.hita.data.model.eas.EASToken
import org.json.JSONObject

/** 工具执行层确定性鉴权策略（纯函数，不依赖模型自觉遵守提示词）。 */
object AgentToolAccess {

    fun agentCampusCode(campus: EASToken.Campus): String = when (campus) {
        EASToken.Campus.SHENZHEN -> "shenzhen"
        EASToken.Campus.BENBU -> "benbu"
        EASToken.Campus.WEIHAI -> "weihai"
    }

    fun agentCampusTitle(campus: EASToken.Campus): String = when (campus) {
        EASToken.Campus.SHENZHEN -> "深圳校区"
        EASToken.Campus.BENBU -> "哈尔滨校本部"
        EASToken.Campus.WEIHAI -> "威海校区"
    }

    fun parseEastCampusOrNull(raw: String?): EASToken.Campus? {
        val normalized = raw?.trim()?.lowercase().orEmpty()
        return when (normalized) {
            "shenzhen", "sz" -> EASToken.Campus.SHENZHEN
            "benbu", "harbin", "hit" -> EASToken.Campus.BENBU
            "weihai", "wh" -> EASToken.Campus.WEIHAI
            else -> null
        }
    }

    fun loginRequiredJson(feature: String): String = JSONObject()
        .put("ok", false)
        .put("error", "login_required")
        .put("login_required", true)
        .put("message", "${feature}需要登录教务账号后使用。当前未登录，不返回任何个人或校区专属数据。")
        .toString()

    fun sessionChangedJson(): String = JSONObject()
        .put("ok", false)
        .put("error", "session_changed")
        .put("login_required", false)
        .put("message", "查询过程中账号或登录状态发生变化，已停止本次读取且未返回旧会话数据。")
        .toString()

    fun invalidParamJson(field: String, detail: String): String = JSONObject()
        .put("ok", false)
        .put("error", "invalid_param")
        .put("field", field)
        .put("message", detail)
        .toString()

    fun forbiddenScopeParamJson(): String = JSONObject()
        .put("ok", false)
        .put("error", "forbidden_scope_param")
        .put("message", "工具只按当前登录会话本人身份查询，不接受指定他人 owner_key 或学号身份参数。")
        .toString()

    fun campusMismatchJson(currentCampus: EASToken.Campus): String = JSONObject()
        .put("ok", false)
        .put("error", "campus_mismatch")
        .put("message", "只能查询当前登录校区的校园通讯录（当前为${agentCampusTitle(currentCampus)}），不能跨校区读取。")
        .toString()

    /**
     * 循环派发工具前的中央鉴权中间件：返回非空字符串表示已拦截，返回 null 表示放行。
     * 拦截时不调用工具本体，保证任何数据源都不会被触碰。
     */
    fun authorize(
        action: String,
        loggedIn: Boolean,
        currentCampus: EASToken.Campus,
        actionInput: String,
    ): String? {
        val spec = ReActToolCatalog.specFor(action)
        if (spec?.requiresLogin == true && !loggedIn) {
            return loginRequiredJson(spec.displayName)
        }

        val normalized = ReActToolRegistry.normalizeName(action)
        if (normalized == "search_campus_contacts") {
            val requestedCampus = ReActToolArgs.parseObject(actionInput)
                ?.let { obj -> if (obj.has("campus") && !obj.isNull("campus")) obj.optString("campus") else null }
            if (!requestedCampus.isNullOrBlank()) {
                val parsed = parseEastCampusOrNull(requestedCampus)
                if (parsed == null || parsed != currentCampus) {
                    return campusMismatchJson(currentCampus)
                }
            }
        }

        if (normalized == "query_scores" || normalized == "query_exams") {
            if (hasForeignOwnerParam(actionInput)) return forbiddenScopeParamJson()
        }
        return null
    }

    fun hasForeignOwnerParam(actionInput: String): Boolean {
        val obj = ReActToolArgs.parseObject(actionInput) ?: return false
        for (key in listOf("owner_key", "ownerKey", "stu_id", "student_id", "studentId")) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val value = obj.optString(key).trim()
            if (value.isNotEmpty()) return true
        }
        return false
    }
}
