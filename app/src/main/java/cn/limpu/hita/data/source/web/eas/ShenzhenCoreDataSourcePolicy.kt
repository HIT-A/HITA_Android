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
