package cn.limpu.hita.data.source.web.eas

/** 本部 aTrust 应用代理。门户的 HTTPS 别名带 -s，其他应用沿用各自的别名。 */
internal object BenbuGateway {
    private const val DOMAIN = "vpn.hit.edu.cn"
    const val PORTAL_HOST = "i-hit-edu-cn-s.$DOMAIN"
    const val TEACHING_HOST = "jwts-hit-edu-cn.$DOMAIN"
    const val PORTAL_BASE = "https://$PORTAL_HOST:1080"
    const val TEACHING_BASE = "https://$TEACHING_HOST:1080"
    const val PORTAL_HOME = "$PORTAL_BASE/portal/home/"
    const val TEACHING_LOGIN = "$TEACHING_BASE/loginCAS"
    const val PRACTICE_BASE = "https://sjjx-hit-edu-cn.$DOMAIN:1080"
    const val ELECTRONIC_BASE = "https://eelabinfo-hit-edu-cn.$DOMAIN:1080"
    const val GRADUATE_BASE = "https://yjsgl-hit-edu-cn.$DOMAIN:1080"
    const val GRADUATE_COURSE_BASE = "https://gcourse-hit-edu-cn.$DOMAIN:1080"

    // 优先使用教务本身的会话，避免门户同名 Cookie 覆盖教务会话。
    val cookieUrls = listOf(TEACHING_LOGIN, "$PORTAL_BASE/", PORTAL_HOME)
}
