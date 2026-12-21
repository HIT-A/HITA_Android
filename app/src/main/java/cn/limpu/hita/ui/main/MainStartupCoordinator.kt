package cn.limpu.hita.ui.main

import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.EasQueryScope
import cn.limpu.hita.data.repository.AutoImportResult

/** Immutable identity: cookie refreshes keep the attempt, logout/account changes invalidate it. */
internal data class MainSession(val key: String?, val generation: Long, val undergraduate: Boolean) {
    companion object {
        fun from(token: EASToken): MainSession {
            val account = EasQueryScope.termCacheOwnerKey(token)
            return MainSession(
                if (token.isLogin()) account else null,
                token.sessionGeneration,
                token.stutype == EASToken.TYPE.UNDERGRAD,
            )
        }
    }
}

internal interface MainStartupSettings {
    fun autoImportEnabled(): Boolean
    fun lastSuccessfulImport(session: MainSession): Long
    fun saveSuccessfulImport(session: MainSession, time: Long)
}

internal sealed interface MainStartupAction {
    data class Import(val session: MainSession, val sequence: Long, val silent: Boolean = false) : MainStartupAction
    data object SyncBlog : MainStartupAction
    data class CheckUpdate(val versionCode: Long) : MainStartupAction
}

/** Pure startup policy; Android work and lifecycle delivery belong to the caller. */
internal class MainStartupCoordinator(
    private val settings: MainStartupSettings,
    private val now: () -> Long,
) {
    private var session = MainSession(null, 0, true)
    private var attempted = false
    private var lastFailure: Long? = null
    private var blockedByAuth = false
    private var importAfterRelogin = false
    private var importSequence = 0L
    private var activeImport: MainStartupAction.Import? = null
    private var blogVisible = false
    private var blogAttempted = false
    private var checkedUpdate = false
    private var lastUpdate = 0L
    private var expiredPromptShown = false
    private var silentRenewalOffered = false
    private var closed = false

    fun accountChanged(next: MainSession, showsBlogTab: Boolean): List<MainStartupAction> {
        if (closed) return emptyList()
        if (next.key == null) importAfterRelogin = false
        if (next.key != session.key || next.undergraduate != session.undergraduate) {
            attempted = false
            lastFailure = null
            blockedByAuth = false
            expiredPromptShown = false
        }
        // 其他教务页完成同账号登录时，主界面只收到新会话，不会收到登录页的回调。
        if (next.generation != session.generation) blockedByAuth = false
        if (next != session) activeImport = null
        session = next
        if (!blogVisible && showsBlogTab) blogAttempted = false
        blogVisible = showsBlogTab
        return initialActions()
    }

    fun start(hasLocalUser: Boolean, versionCode: Long): List<MainStartupAction> {
        if (closed) return emptyList()
        val actions = initialActions().toMutableList()
        if (now() - lastUpdate > 5 * 60 * 1000L) checkedUpdate = false
        if (!checkedUpdate) {
            // Preserve the legacy contract: logged-out starts also check, without setting the throttle.
            if (hasLocalUser) {
                checkedUpdate = true
                lastUpdate = now()
            }
            actions += MainStartupAction.CheckUpdate(versionCode)
        }
        return actions
    }

    // 只接受真实的应用回前台事件。普通 Activity 重开及 Cookie 通知不解除首次检查限制。
    fun foregroundReturn(current: MainSession): List<MainStartupAction> {
        if (closed || session != current || blockedByAuth) return emptyList()
        return listOfNotNull(nextImport(silent = true))
    }

    private fun nextImport(silent: Boolean): MainStartupAction.Import? {
        if (activeImport != null || !settings.autoImportEnabled() || session.key == null) return null
        if (attempted && !silent) return null
        attempted = true
        if (!importAfterRelogin) {
            val last = settings.lastSuccessfulImport(session)
            if (last > 0 && now() - last in 0L until 30 * 60 * 1000L) return null
            if (lastFailure?.let { now() - it in 0L until 10 * 60 * 1000L } == true) return null
        }
        importAfterRelogin = false
        return MainStartupAction.Import(session, ++importSequence, silent).also { activeImport = it }
    }

    private fun initialActions(): List<MainStartupAction> = buildList {
        nextImport(silent = false)?.let { add(it) }
        if (blogVisible && !blogAttempted) {
            blogAttempted = true
            add(MainStartupAction.SyncBlog)
        }
    }

    /**
     * Silent WebView renewal is offered at most once per coordinator: it must never loop through
     * renew → import → renew. When it is refused or fails, [importFinished] delivers the prompt.
     *
     * This only answers whether renewal applies; the budget is spent by [silentRenewalConsumed]
     * once a host can actually launch it, so a stopped Activity cannot swallow the one chance.
     */
    fun silentRenewalNeeded(request: MainStartupAction.Import, result: AutoImportResult): Boolean {
        if (!isCurrentImport(request)) return false
        if (request.silent || result != AutoImportResult.NOT_LOGGED_IN || silentRenewalOffered) return false
        return true
    }

    /** Spends the one-shot renewal budget; call right before the effect reaches a live host. */
    fun silentRenewalConsumed() {
        silentRenewalOffered = true
    }

    fun isCurrentImport(request: MainStartupAction.Import) =
        !closed && request == activeImport && request.session == session

    /** Returns true exactly once when the current session needs a relogin prompt. */
    fun importFinished(request: MainStartupAction.Import, result: AutoImportResult): Boolean {
        if (!isCurrentImport(request)) return false
        activeImport = null
        when (result) {
            AutoImportResult.SUCCESS -> {
                lastFailure = null
                settings.saveSuccessfulImport(session, now())
            }
            AutoImportResult.FAILED -> lastFailure = now()
            AutoImportResult.NOT_LOGGED_IN -> blockedByAuth = true
            AutoImportResult.SKIPPED_IN_PROGRESS -> Unit
        }
        if (request.silent || result != AutoImportResult.NOT_LOGGED_IN || expiredPromptShown) return false
        expiredPromptShown = true
        return true
    }

    /**
     * A fresh login or silent renewal resets the per-session gates so the caller schedules
     * another import; the silent-renewal budget itself is not refilled.
     */
    fun reloginSucceeded() {
        importAfterRelogin = true
        blockedByAuth = false
        lastFailure = null
        expiredPromptShown = false
        attempted = false
        activeImport = null
    }
    fun retryInterruptedUpdate() { checkedUpdate = false }
    fun close() { closed = true; activeImport = null }
}
