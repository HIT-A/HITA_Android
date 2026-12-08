package cn.limpu.hita.data.source.web.atrust

/**
 * 从统一身份认证 shortcut 页面捕获的 CAS 凭据。
 *
 * @param unityData 深信服 `UnityData` JSON 字符串（ticket 等字段）。
 * @param netscapeCookies Netscape 格式的 cookie 文本，每行一条 cookie。
 */
data class ShenzhenATrustPayload(
    val unityData: String,
    val netscapeCookies: String,
) {
    companion object {
        val EMPTY = ShenzhenATrustPayload(unityData = "{}", netscapeCookies = "")
    }
}
