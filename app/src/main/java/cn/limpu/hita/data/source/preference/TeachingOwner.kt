package cn.limpu.hita.data.source.preference

import android.content.SharedPreferences
import cn.limpu.hita.data.model.eas.EASToken
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 和历史课表、版本与待确认指纹保持相同的编码。 */
internal fun teachingKey(token: EASToken, recordId: String? = token.id): String {
    val identity = listOf(token.campus.name, token.stuId.orEmpty(), token.username.orEmpty(), recordId.orEmpty())
        .joinToString("::")
    return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
        .take(12).joinToString("") { "%02x".format(it) }
}

/** Cookie 能证明登录成功，但不能唯一标识课表所属学生。 */
internal fun EASToken.hasTeachingIdentity(): Boolean =
    stuId.isIdentifier() || id.isIdentifier() || username.isIdentifier()

private fun String?.isIdentifier(): Boolean {
    val value = this?.trim()
    return !value.isNullOrEmpty() && !value.equals("null", true) && !value.equals("value", true)
}

private const val PENDING_IDENTITY = "unverified:"
internal fun String.isUnverifiedTeachingOwner() = startsWith(PENDING_IDENTITY)

private fun EASToken.continuesLogin(previous: EASToken): Boolean {
    if (campus != previous.campus || stutype != previous.stutype || !previous.isLogin() || !isLogin()) return false
    val session = cookies["JSESSIONID"] ?: webCookies["JSESSIONID"] ?: webCookies["SESSION"]
    val oldSession = previous.cookies["JSESSIONID"] ?: previous.webCookies["JSESSIONID"] ?: previous.webCookies["SESSION"]
    return if (!session.isNullOrBlank() || !oldSession.isNullOrBlank()) !session.isNullOrBlank() && session == oldSession
        else !accessToken.isNullOrBlank() && accessToken == previous.accessToken
}

internal val signedOutTeachingKey by lazy { teachingKey(EASToken()) }

private fun EASToken.hasShenzhenRecord() =
    campus == EASToken.Campus.SHENZHEN && stutype == EASToken.TYPE.UNDERGRAD &&
        isLogin() && !stuId.isNullOrBlank() && stuId == username && username != "value" && !id.isNullOrBlank()

// 只接受能从本次登录精确重算的旧键。不同的网页内部 ID、反向猜测和单凭课程相似均不成立。
internal fun matchesLegacyTeachingKey(token: EASToken, old: String, current: String): Boolean =
    token.hasShenzhenRecord() && !token.id.equals("null", ignoreCase = true) &&
        !token.id.equals("value", ignoreCase = true) && !token.stuId.equals("null", ignoreCase = true) &&
        old != current && current == teachingKey(token) &&
        old == teachingKey(token, null)

/** 只协调教务课表归属。API、网页会话、课程关注和选课草稿仍使用各自原来的身份。 */
internal class TeachingOwner(private val storage: SharedPreferences, initial: EASToken) {
    private companion object { const val PENDING = "teaching_owner_pending_v1" }
    private val owner = MutableStateFlow("")
    val changes: StateFlow<String> get() = owner
    val current: String get() = owner.value
    private var candidate: String? = null
    private var completedIdentity: String? = null

    init { update(null, initial) }

    // 在账号锁内调用。单独拿到一个含内部 ID 的账号不能证明它曾经持有旧课表。
    fun update(previous: EASToken?, next: EASToken) {
        val same = previous != null && previous.isLogin() && next.isLogin() &&
            previous.campus == next.campus && previous.stutype == next.stutype &&
            previous.username == next.username && previous.stuId == next.stuId
        val incomplete = next.isLogin() && !next.hasTeachingIdentity()
        if (same && previous != null && previous.id == next.id) {
            if (next.continuesLogin(previous) && (!incomplete || next.sessionGeneration == previous.sessionGeneration)) return
            completedIdentity = null
            if (!incomplete) return
        }
        // 只记住本次会话内补齐身份前的临时标识，不落盘 Cookie，不把同校区视为同一人。
        completedIdentity = owner.value.takeIf {
            it.isUnverifiedTeachingOwner() && !incomplete && previous != null && next.continuesLogin(previous)
        }
        candidate = null
        val raw = teachingKey(next)
        // 等待下一次前台检查期间进程可能被回收。持久化的候选键不授予访问权限。
        val pending = storage.getString(PENDING, null)
        if (pending != null && (previous != null || pending != raw || !next.isLogin())) {
            storage.edit().remove(PENDING).apply()
        }
        if (incomplete) {
            // 未知身份仅可首次手动导入新表。隔离每次登录，既不持久化 Cookie，也不授予已有表写权限。
            owner.value = "$PENDING_IDENTITY${next.campus.name}:${java.util.UUID.randomUUID()}"
            return
        }
        if (next.hasShenzhenRecord()) {
            val old = teachingKey(next, null)
            when (storage.getString("teaching_owner_v1.$old", null)) {
                raw -> { owner.value = old; return }
                null -> when {
                    same && previous?.id.isNullOrBlank() -> {
                        storage.edit().putString(PENDING, raw).apply()
                        candidate = old
                    }
                    previous == null && pending == raw -> candidate = old
                }
            }
        }
        owner.value = raw
    }

    // 调用方持有账号锁、课表锁，并已在同一数据库事务内核实旧源记录及全部历史归属。
    fun matchesPreviousOwner(old: String): Boolean = candidate == old

    fun canCompleteIdentity(token: EASToken, old: String): Boolean {
        val temporary = completedIdentity ?: return false
        if (!token.isLogin() || !token.hasTeachingIdentity() || current != teachingKey(token)) return false
        return old == temporary
    }

    // 仅用于前台确认。通用校区键无法证明属于本次会话，不能直接覆盖，也不能跨表关联。
    fun mayConfirmMissingIdentity(token: EASToken, old: String): Boolean {
        if (!token.isLogin() || !(token.stuId.isIdentifier() || token.id.isIdentifier())) return false
        return old.startsWith("$PENDING_IDENTITY${token.campus.name}:") ||
            old == teachingKey(EASToken().also { it.campus = token.campus })
    }

    fun confirmPreviousOwner(old: String): Boolean {
        if (!matchesPreviousOwner(old)) return false
        bind(old)
        return true
    }

    fun canRecover(token: EASToken, old: String): Boolean =
        matchesLegacyTeachingKey(token, old, current) && !storage.contains("teaching_owner_v1.$old")

    // 手动检查已要求确认，后续自动刷新不能再用连续登录候选绕过取消操作。
    fun requireConfirmation(old: String) {
        if (!matchesPreviousOwner(old)) return
        candidate = null
        storage.edit().remove(PENDING).apply()
    }

    // 仅用于手动确认。与连续登录补齐编号的自动路径分开，不能把重新登录变成自动授权。
    fun recoverConfirmed(token: EASToken, old: String) {
        check(canRecover(token, old))
        bind(old)
    }

    private fun bind(old: String) {
        storage.edit().remove(PENDING).putString("teaching_owner_v1.$old", current).apply()
        candidate = null
        owner.value = old
    }
}
