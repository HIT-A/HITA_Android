package cn.limpu.hita.data.repository

import cn.limpu.hita.data.model.eas.EASToken

internal object EasSessionGenerationGuard {
    fun acceptsServiceRefresh(
        refreshEnabled: Boolean,
        tokenGeneration: Long,
        currentGeneration: Long,
        storedSessionLoggedIn: Boolean
    ): Boolean = refreshEnabled &&
        tokenGeneration == currentGeneration &&
        storedSessionLoggedIn

    fun resolveCredentialScopeGeneration(
        storedToken: EASToken,
        incomingToken: EASToken,
        currentGeneration: Long,
        verifiedBenbuLogin: Boolean = false,
        nextGeneration: () -> Long
    ): Long {
        if (!verifiedBenbuLogin && currentGeneration > 0L && representsSameAccountSession(storedToken, incomingToken)) {
            return currentGeneration
        }
        return nextGeneration().also { generated ->
            require(generated > 0L && generated != currentGeneration) {
                "Credential scope generation must be a new positive opaque value"
            }
        }
    }

    /**
     * 两个已登录 token 都能确定账号且账号不同。此时不能继承旧会话的 cookie。
     * 任一侧还没有账号标识时返回 false，刷新中的同一会话仍可补齐空字段。
     */
    fun blocksStoredSessionInheritance(stored: EASToken, incoming: EASToken): Boolean {
        if (!stored.isLogin() || stored.campus != incoming.campus ||
            stored.campus == EASToken.Campus.WEIHAI && stored.stutype != incoming.stutype) return true
        // A login alias (or the old literal "value") may be shared by two student records.
        if (stored.stuId.conflictsWith(incoming.stuId) || stored.id.conflictsWith(incoming.id)) return true
        // 深圳网页用学号作用户名，本研允许别名。两端必须有相同学号，且内部 ID 不冲突。
        val student = stored.stuId?.trim()
        if (stored.campus == EASToken.Campus.SHENZHEN && !student.isNullOrEmpty() &&
            student == incoming.stuId?.trim() &&
            ((stored.username?.trim() == student && stored.hasShenzhenWebSession() && !incoming.accessToken.isNullOrBlank()) ||
                (incoming.username?.trim() == student && incoming.hasShenzhenWebSession() && !stored.accessToken.isNullOrBlank()))
        ) return false
        val storedAccount = stored.accountIdentity()
        val incomingAccount = incoming.accountIdentity()
        return storedAccount != null &&
            incomingAccount != null &&
            storedAccount != incomingAccount
    }

    private fun representsSameAccountSession(stored: EASToken, incoming: EASToken): Boolean {
        if (!incoming.isLogin() || blocksStoredSessionInheritance(stored, incoming)) return false

        val storedWebSession = stored.webSessionIdentity()
        val incomingWebSession = incoming.webSessionIdentity()
        return storedWebSession == null || incomingWebSession == null || storedWebSession == incomingWebSession
    }

    private fun String?.conflictsWith(other: String?): Boolean =
        !isNullOrBlank() && !other.isNullOrBlank() && trim() != other.trim()

    private fun EASToken.accountIdentity(): String? =
        username?.trim()?.takeIf { it.isNotEmpty() && it != "value" }
            ?: stuId?.trim()?.takeIf(String::isNotEmpty)
            ?: id?.trim()?.takeIf(String::isNotEmpty)

    private fun EASToken.webSessionIdentity(): String? =
        webCookies["JSESSIONID"]?.takeIf(String::isNotBlank)
            ?: webCookies["SESSION"]?.takeIf(String::isNotBlank)
}
