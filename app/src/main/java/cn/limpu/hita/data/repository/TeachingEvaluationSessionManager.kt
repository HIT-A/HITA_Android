package cn.limpu.hita.data.repository

import cn.limpu.hita.data.source.web.evaluation.ShenzhenTeachingEvaluationClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 深圳评教内存会话持有者：绑定教务账号作用域键（ownerKey + sessionGeneration）。
 * 切换账号或重新登录教务后，旧评教 Token 自动失效，绝不跨账号使用；Token 不持久化到磁盘。
 */
@Singleton
class TeachingEvaluationSessionManager @Inject constructor() {
    internal var client: ShenzhenTeachingEvaluationClient = ShenzhenTeachingEvaluationClient()

    @Volatile
    private var entry: Pair<String, ShenzhenTeachingEvaluationClient.SessionState>? = null

    internal fun currentSession(scopeKey: String): ShenzhenTeachingEvaluationClient.SessionState? {
        if (scopeKey.isBlank()) return null
        val current = entry ?: return null
        return if (current.first == scopeKey) current.second else null
    }

    internal fun storeSession(scopeKey: String, session: ShenzhenTeachingEvaluationClient.SessionState) {
        if (scopeKey.isBlank()) return
        entry = scopeKey to session
    }

    internal fun clear(scopeKey: String? = null) {
        val current = entry ?: return
        if (scopeKey == null || current.first == scopeKey) entry = null
    }
}
