package cn.limpu.hita.data.source.web.eas

import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.utils.JsonUtils
import org.jsoup.Connection

/** Source selection for Shenzhen core academic data shared by the normal app flows. */
internal object ShenzhenCoreDataSourcePolicy {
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
    const val PREFER_WEB_TERMS_MS = 30_000L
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
