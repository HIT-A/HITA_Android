package cn.limpu.hita.data.source.web.eas

import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.utils.JsonUtils
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Connection

/** Source selection for Shenzhen core academic data shared by the normal app flows. */
internal object ShenzhenCoreDataSourcePolicy {
    /** 本研 5.2.4 只允许使用本次 LDAP 返回的角色。培养类型仅用于消除双角色歧义。 */
    fun studentRole(payload: JSONObject, type: EASToken.TYPE?): String? {
        val info = payload.optJSONObject("info")
        val data = payload.optJSONObject("data")
        // 优先采用主体的角色清单，不能用其他字段扩大授权范围。
        val raw = info?.opt("roles") ?: info?.opt("rolecode")
            ?: data?.opt("roles") ?: data?.opt("rolecode") ?: return null
        val roles = when (raw) {
            is JSONArray -> (0 until raw.length()).mapNotNull { raw.opt(it) as? String }
            is String -> listOf(raw)
            else -> return null
        }.map { it.trim() }.filter { it == "01" || it == "02" }.toSet()
        return roles.singleOrNull() ?: when {
            type == EASToken.TYPE.GRAD && "02" in roles -> "02"
            type == EASToken.TYPE.UNDERGRAD && "01" in roles -> "01"
            else -> null
        }
    }

    fun shouldUseWebFallback(token: EASToken): Boolean =
        (token.accessToken.isNullOrBlank() || token.shenzhenApiRejected) && token.hasShenzhenWebSession()
}

/** 本研接口的拒绝访问与导入校验。网页网关的 403 仍按原有的网页登录流程处理。 */
internal object ShenzhenImportApi {
    const val TERMS = "/app/commapp/queryxnxqlist"
    const val WEEK = "/app/Kbcx/query"
    const val DENIED = "深圳本研接口拒绝访问（403），请使用深圳网页登录或稍后重试"

    const val TERMS_DENIED = "本研拒绝了学期列表请求（403）。请用同一学号进行深圳网页登录，或稍后重试。"
    const val TERMS_WEB_EXPIRED = "本研拒绝了学期列表请求（403），深圳网页会话已过期。请用同一学号重新网页登录。"
    const val TERMS_WEB_UNAVAILABLE = "本研拒绝了学期列表请求（403），网页学期列表也暂时不可用。请稍后重试。"
    const val PREFER_WEB_MS = 30_000L
    const val WEEK_DENIED = "深圳本研周课表拒绝访问（403），请稍后重试或使用深圳网页登录"

    // 学期接口无权访问时，只接受本次认证明确返回的同一学号，不能借用旧会话校验。
    fun canKeepLoginAfterTermDenial(token: EASToken, response: Connection.Response): Boolean {
        val student = token.stuId?.trim().orEmpty()
        if (student.isBlank() || student == "value" ||
            token.username?.trim() != student || token.accessToken.isNullOrBlank()
        ) return false
        return !ShenzhenWebAuthenticationClassifier.isExpired(
            response.statusCode(), response.url().toString(), response.body(), forbiddenMeansExpired = false
        )
    }

    // 只记录固定枚举，不记录地址、请求头、服务端原文、账号或任何凭据。
    fun denialCategory(response: Connection.Response): String {
        val json = JsonUtils.getJsonObject(response.body()) ?: return "non_json"
        val reason = listOf("msg", "message", "error", "error_description", "content")
            .mapNotNull { json.opt(it) as? String }.joinToString(" ").lowercase()
        fun mentions(vararg hints: String) = hints.any { it in reason }
        return when {
            reason.isBlank() -> "unspecified"
            mentions("越权查询", "不属于当前用户") -> "role"
            mentions("版本", "更新客户端", "升级", "version", "upgrade") -> "version"
            mentions("签名", "验签", "signature") -> "signature"
            mentions("过期", "失效", "未登录", "重新登录", "invalid_token", "expired", "invalid token") -> "expired"
            mentions("无权", "权限", "拒绝", "denied", "forbidden", "scope") -> "permission"
            mentions("客户端", "设备", "client", "device") -> "client"
            mentions("参数", "格式", "parameter", "method") -> "request"
            mentions("频繁", "频率", "too many") -> "rate"
            mentions("非法", "不合法", "安全验证", "校验失败") -> "validation"
            mentions("禁止", "不允许", "限制", "受限", "不支持", "不提供", "禁用", "blocked") -> "restricted"
            mentions("登录", "登陆", "授权", "认证", "token", "令牌", "凭证", "票据", "无效", "验证", "auth") -> "authentication"
            mentions("app", "手机", "移动", "浏览器", "终端", "渠道", "来源", "环境") -> "channel"
            mentions("时间", "超时", "过快", "稍后", "系统繁忙") -> "temporary"
            mentions("ip", "网络", "校内", "地域", "网关", "防火墙") -> "network"
            mentions("访问", "请求", "操作", "服务", "接口") -> "access"
            else -> "other"
        }
    }

    fun forbidden(response: Connection.Response): Boolean =
        response.statusCode() == 403 || (response.statusCode() == 200 &&
            JsonUtils.getJsonObject(response.body())?.optInt("code") == 403)

    fun hasTerms(response: Connection.Response, allowStatusOnly: Boolean = false): Boolean {
        if (response.statusCode() != 200) return false
        val json = JsonUtils.getJsonObject(response.body()) ?: return false
        if (json.has("code") && json.optInt("code") != 200) return false
        return json.optJSONArray("content") != null ||
            (allowStatusOnly && !json.has("content") && json.optInt("code") == 200)
    }
}
