package cn.limpu.hita.data.source.web.atrust

import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * 解析深圳校区统一身份认证 `shortcut.html` 页面捕获的 CAS 凭据。
 *
 * 纯 Kotlin 实现，不依赖 Android：WebView 侧只负责把当前 URL 与 cookie 头传进来，
 * 这里统一生成 Sangfor `UnityData` JSON 与 Netscape cookie 文本，便于 JVM 单测覆盖。
 */
object ShenzhenATrustCASPayloadParser {

    private const val ATRUST_HOST = "trust.hitsz.edu.cn"
    private const val ATRUST_SHORTCUT_PATH_MARKER = "shortcut.html"
    private const val CAS_SOURCE = "auth_cas"
    private const val EMPTY_JSON = "{}"

    /** 2100-01-01 的秒级时间戳，仅作 SDK cookie 会话的占位过期时间。 */
    private const val FALLBACK_EXPIRY_SECONDS = 4_102_444_800L

    /** `UnityData` 里除 `data` 外还需要保留的 shortcut 查询字段。 */
    private val UNITY_QUERY_KEYS = listOf("source", "dest", "nextService", "subtype", "username")

    /** 只接受深信服 aTrust 认证域相关的 cookie，避免把其他站点的凭据交给 SDK。 */
    private val ALLOWED_COOKIE_DOMAINS = setOf(
        "trust.hitsz.edu.cn",
        ".trust.hitsz.edu.cn",
        "hitsz.edu.cn",
        ".hitsz.edu.cn",
        "ids-hit-edu-cn-s.hitsz.edu.cn",
        ".ids-hit-edu-cn-s.hitsz.edu.cn",
    )

    private val COOKIE_ATTRIBUTE_NAMES = setOf(
        "domain",
        "path",
        "expires",
        "max-age",
        "secure",
        "httponly",
        "samesite",
        "priority",
        "partitioned",
    )

    /**
     * 是否为 aTrust 的 CAS shortcut 回调页。
     *
     * 依据 iOS 端已验证规则：域名必须是 trust.hitsz.edu.cn、路径包含 shortcut.html，
     * 且带 `source=auth_cas` 或同时带 `data` 与 `nextService`（兼容不同门户版本）。
     */
    fun isShortcutUrl(url: String): Boolean {
        val parsed = parseUrl(url) ?: return false
        if (!parsed.host.equals(ATRUST_HOST, ignoreCase = true)) return false
        if (!parsed.path.contains(ATRUST_SHORTCUT_PATH_MARKER)) return false
        val query = parseQuery(parsed.query)
        if (query["source"] == CAS_SOURCE) return true
        return !query["data"].isNullOrEmpty() && !query["nextService"].isNullOrEmpty()
    }

    /**
     * 合成 Sangfor `UnityData` JSON：优先解析 `data` 查询参数里的 JSON，再把未出现过的
     * 顶层 shortcut 字段合并进去；任何格式错误都退回只含可解析字段的 JSON，不抛异常。
     */
    fun extractUnityDataJson(url: String): String {
        val parsed = parseUrl(url) ?: return EMPTY_JSON
        val query = parseQuery(parsed.query)
        val unityData = JSONObject()
        val rawData = query["data"]
        if (!rawData.isNullOrEmpty()) {
            try {
                val decoded = JSONObject(rawData)
                val keys = decoded.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = decoded.opt(key)
                    if (value != null && value != JSONObject.NULL) {
                        unityData.put(key, value)
                    }
                }
            } catch (ignored: JSONException) {
                // 门户偶尔返回被截断的 data；继续用顶层字段构造可用的 UnityData。
            }
        }
        UNITY_QUERY_KEYS.forEach { key ->
            val value = query[key]
            if (!value.isNullOrEmpty() && !unityData.has(key)) {
                unityData.put(key, value)
            }
        }
        return unityData.toString()
    }

    /**
     * 把「URL -> cookie 头」映射合成为 Netscape cookie 文本。
     *
     * 同一个 URL 的值既可以是 `CookieManager.getCookie()` 返回的请求头
     * （`name=value; name2=value2`），也可以是多条以换行分隔的 `Set-Cookie`。
     * 只保留 aTrust 相关域名；同 domain/path/name 的凭据以后出现者为准。
     */
    fun buildNetscapeCookies(cookieHeadersByUrl: Map<String, String>): String {
        if (cookieHeadersByUrl.isEmpty()) return ""
        val merged = LinkedHashMap<String, NetscapeCookie>()
        cookieHeadersByUrl.forEach { (url, cookieHeader) ->
            if (cookieHeader.isBlank()) return@forEach
            val parsedUrl = parseUrl(url) ?: return@forEach
            if (!isAllowedCookieDomain(parsedUrl.host)) return@forEach
            cookieHeader.split('\n').forEach { line ->
                parseCookies(line, parsedUrl).forEach cookieLoop@{ cookie ->
                    if (!isAllowedCookieDomain(cookie.domain)) return@cookieLoop
                    merged[cookie.cacheKey()] = cookie
                }
            }
        }
        return merged.values.joinToString(separator = "\n") { it.toNetscapeLine() }
    }

    /** 一步生成 SDK 需要的 CAS 载荷。 */
    fun parse(url: String, cookieHeadersByUrl: Map<String, String>): ShenzhenATrustPayload =
        ShenzhenATrustPayload(
            unityData = extractUnityDataJson(url),
            netscapeCookies = buildNetscapeCookies(cookieHeadersByUrl),
        )

    private fun parseCookies(rawLine: String, url: ParsedUrl): List<NetscapeCookie> {
        val line = rawLine.trim()
        if (line.isEmpty()) return emptyList()
        val parts = line.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return emptyList()

        val attributes = parts.drop(1)
        if (attributes.none { isCookieAttribute(it) }) {
            // 请求头形态：分号分隔多个 name=value，作用域取自 URL。
            return parts.mapNotNull { pair ->
                val separator = pair.indexOf('=')
                if (separator <= 0) return@mapNotNull null
                val name = pair.substring(0, separator).trim()
                val value = pair.substring(separator + 1).trim()
                if (!isUsableCookie(name, value)) return@mapNotNull null
                NetscapeCookie(
                    domain = url.host.lowercase(Locale.US),
                    path = "/",
                    secure = url.scheme == "https",
                    expiresAt = fallbackExpirySeconds(),
                    httpOnly = false,
                    name = name,
                    value = value,
                )
            }
        }

        val firstSeparator = parts.first().indexOf('=')
        if (firstSeparator <= 0) return emptyList()
        val name = parts.first().substring(0, firstSeparator).trim()
        val value = parts.first().substring(firstSeparator + 1).trim()
        if (!isUsableCookie(name, value)) return emptyList()

        var domain = url.host.lowercase(Locale.US)
        var path = "/"
        var secure = url.scheme == "https"
        var httpOnly = false
        var expiresAt = fallbackExpirySeconds()
        attributes.forEach { attribute ->
            val separator = attribute.indexOf('=')
            val attributeName =
                (if (separator >= 0) attribute.substring(0, separator) else attribute)
                    .trim()
                    .lowercase(Locale.US)
            val attributeValue = if (separator >= 0) attribute.substring(separator + 1).trim() else ""
            when (attributeName) {
                "domain" -> if (attributeValue.isNotEmpty()) {
                    domain = attributeValue.lowercase(Locale.US)
                }
                "path" -> if (attributeValue.isNotEmpty()) path = attributeValue
                "secure" -> secure = true
                "httponly" -> httpOnly = true
                "expires" -> parseExpiresAt(attributeValue)?.let { expiresAt = it }
                else -> Unit
            }
        }
        return listOf(
            NetscapeCookie(
                domain = domain,
                path = path,
                secure = secure,
                expiresAt = expiresAt,
                httpOnly = httpOnly,
                name = name,
                value = value,
            )
        )
    }

    private fun isCookieAttribute(part: String): Boolean {
        val name = part.substringBefore('=').trim().lowercase(Locale.US)
        return name in COOKIE_ATTRIBUTE_NAMES
    }

    private fun parseExpiresAt(rawValue: String): Long? {
        if (rawValue.isEmpty()) return null
        return try {
            ZonedDateTime.parse(rawValue, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()
        } catch (ignored: DateTimeParseException) {
            null
        }
    }

    /**
     * Netscape 行以 tab 分列，空值或含控制字符的 cookie 会让 SDK 的 cookie 落盘失败
     * （真机见过 `key : sid , result : 7`），这里直接丢弃这类条目。
     */
    private fun isUsableCookie(name: String, value: String): Boolean {
        if (name.isEmpty() || value.isEmpty()) return false
        if (name.any { it == '\t' || it == '\n' || it == '\r' }) return false
        if (value.any { it == '\t' || it == '\n' || it == '\r' }) return false
        return true
    }

    /**
     * WebView 的 CookieManager 只给 name=value，拿不到真实过期时间。SDK 的 cookie 解析
     * 会把 expires=0 当过期条目丢弃，导致 reportEnv/authCheck 找不到 aTrust 会话；
     * 这里给一个固定的未来时间（2100-01-01），仅用于把 cookie 传给 SDK 完成一次认证。
     */
    private fun fallbackExpirySeconds(): Long = FALLBACK_EXPIRY_SECONDS

    private fun isAllowedCookieDomain(domain: String): Boolean =
        domain.trim().lowercase(Locale.US) in ALLOWED_COOKIE_DOMAINS

    private fun parseQuery(rawQuery: String): Map<String, String> {
        if (rawQuery.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        rawQuery.split('&').forEach { part ->
            if (part.isEmpty()) return@forEach
            val separator = part.indexOf('=')
            val rawName = if (separator >= 0) part.substring(0, separator) else part
            val rawValue = if (separator >= 0) part.substring(separator + 1) else ""
            val name = decodePercent(rawName)
            if (name.isNotEmpty()) {
                result[name] = decodePercent(rawValue)
            }
        }
        return result
    }

    /**
     * 百分号解码。与 `URLDecoder` 不同，`+` 保持原样，避免破坏 base64 形态的 ticket。
     */
    private fun decodePercent(value: String): String {
        if (value.indexOf('%') < 0) return value
        val output = ByteArrayOutputStream(value.length)
        var index = 0
        while (index < value.length) {
            val current = value[index]
            if (current == '%' && index + 2 < value.length) {
                val high = Character.digit(value[index + 1], 16)
                val low = Character.digit(value[index + 2], 16)
                if (high >= 0 && low >= 0) {
                    output.write((high shl 4) or low)
                    index += 3
                    continue
                }
            }
            val codePoint = Character.codePointAt(value, index)
            output.write(String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8))
            index += Character.charCount(codePoint)
        }
        return String(output.toByteArray(), Charsets.UTF_8)
    }

    private fun parseUrl(url: String): ParsedUrl? {
        val trimmed = url.trim()
        val schemeSeparator = trimmed.indexOf("://")
        if (schemeSeparator <= 0) return null
        val scheme = trimmed.substring(0, schemeSeparator).lowercase(Locale.US)
        var remainder = trimmed.substring(schemeSeparator + 3)
        val fragmentIndex = remainder.indexOf('#')
        if (fragmentIndex >= 0) remainder = remainder.substring(0, fragmentIndex)
        val queryIndex = remainder.indexOf('?')
        val authorityAndPath = if (queryIndex >= 0) remainder.substring(0, queryIndex) else remainder
        val query = if (queryIndex >= 0) remainder.substring(queryIndex + 1) else ""
        val pathIndex = authorityAndPath.indexOf('/')
        val authority = if (pathIndex >= 0) authorityAndPath.substring(0, pathIndex) else authorityAndPath
        val path = if (pathIndex >= 0) authorityAndPath.substring(pathIndex) else ""
        val host = extractHost(authority)
        if (host.isEmpty()) return null
        return ParsedUrl(scheme = scheme, host = host, path = path, query = query)
    }

    private fun extractHost(authority: String): String {
        val hostAndPort = authority.substringAfterLast('@')
        if (hostAndPort.startsWith("[")) {
            val closingBracket = hostAndPort.indexOf(']')
            return if (closingBracket > 1) hostAndPort.substring(1, closingBracket) else ""
        }
        return hostAndPort.substringBefore(':')
    }

    private data class ParsedUrl(
        val scheme: String,
        val host: String,
        val path: String,
        val query: String,
    )

    private data class NetscapeCookie(
        val domain: String,
        val path: String,
        val secure: Boolean,
        val expiresAt: Long,
        val httpOnly: Boolean,
        val name: String,
        val value: String,
    ) {
        fun cacheKey(): String = "$domain|$path|$name"

        fun toNetscapeLine(): String {
            // aTrust APP 侧的已知坑：Set-Cookie 写成精确 host 域时，APP 的 cookie 容器
            // 不会把该 Cookie 带到请求上（Sangfor 社区 CAS 排障帖）。这里统一抬成
            // .trust.hitsz.edu.cn 的域 Cookie，确保 SDK 请求 trust 时能带上 sid。
            val lineDomain = if (domain == ATRUST_HOST) ".$ATRUST_HOST" else domain
            val includeSubdomains = lineDomain.startsWith(".")
            val domainField = if (httpOnly) "#HttpOnly_$lineDomain" else lineDomain
            return listOf(
                domainField,
                if (includeSubdomains) "TRUE" else "FALSE",
                path.ifEmpty { "/" },
                if (secure) "TRUE" else "FALSE",
                expiresAt.toString(),
                name,
                value,
            ).joinToString(separator = "\t")
        }
    }
}
