package cn.limpu.hita.ui.main

import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.AutoImportResult

/** Immutable identity: cookie refreshes keep the attempt, logout/account changes invalidate it. */
internal data class MainSession(val key: String?, val generation: Long, val undergraduate: Boolean) {
    companion object {
        fun from(token: EASToken): MainSession {
            val account = token.username?.takeIf(String::isNotBlank)
                ?: token.stuId?.takeIf(String::isNotBlank)
                ?: token.id?.takeIf(String::isNotBlank) ?: "authenticated"
            return MainSession(
                if (token.isLogin()) "${token.campus.name}:$account" else null,
                token.sessionGeneration,
                token.stutype == EASToken.TYPE.UNDERGRAD,
            )
        }
    }
}

internal const val AUTO_IMPORT_INTERVAL_MS = 10 * 60 * 1000L

internal interface MainStartupSettings {
    fun autoImportEnabled(): Boolean
    fun lastSuccessfulImport(): Long
    fun saveSuccessfulImport(time: Long)
}

internal sealed interface MainStartupAction {
    data class Import(val session: MainSession, val sequence: Long) : MainStartupAction
    data object SyncBlog : MainStartupAction
    data class CheckUpdate(val versionCode: Long) : MainStartupAction
}

/** Pure startup policy; Android work and lifecycle delivery belong to the caller. */
internal class MainStartupCoordinator(
    private val settings: MainStartupSettings,
    private val now: () -> Long,
) {
    private var session = MainSession(null, 0, true)
    private var lastImportAttempt: Long? = null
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
        if (next.key != session.key) {
            lastImportAttempt = null
            expiredPromptShown = false
        }
        if (next.key != session.key || next.generation != session.generation) activeImport = null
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

    private fun initialActions(): List<MainStartupAction> = buildList {
        nextImport()?.let(::add)
        if (blogVisible && !blogAttempted) {
            blogAttempted = true
            add(MainStartupAction.SyncBlog)
        }
    }

    fun nextImport(): MainStartupAction.Import? {
        if (closed || !settings.autoImportEnabled() || session.key == null || activeImport != null || expiredPromptShown) {
            return null
        }
        val time = now()
        if (!importAfterRelogin && importCooldownRemaining(time) > 0) return null
        importAfterRelogin = false
        lastImportAttempt = time
        return MainStartupAction.Import(session, ++importSequence).also { activeImport = it }
    }

    fun nextImportCheckDelay(): Long {
        val remaining = importCooldownRemaining(now())
        // A request may finish between checks. Recheck within a minute to account for its completion time.
        return if (remaining > 0) remaining.coerceAtMost(60_000L) else 60_000L
    }

    private fun importCooldownRemaining(time: Long): Long {
        fun remaining(since: Long): Long {
            val elapsed = time - since
            return if (elapsed in 0 until AUTO_IMPORT_INTERVAL_MS) AUTO_IMPORT_INTERVAL_MS - elapsed else 0
        }
        val lastSuccess = settings.lastSuccessfulImport()
        return maxOf(
            lastImportAttempt?.let(::remaining) ?: 0,
            if (lastSuccess > 0) remaining(lastSuccess) else 0,
        )
    }

    /**
     * Silent WebView renewal is offered at most once per coordinator: it must never loop through
     * renew → import → renew. When it is refused or fails, [importFinished] delivers the prompt.
     *
     * This only answers whether renewal applies; the budget is spent by [silentRenewalConsumed]
     * once a host can actually launch it, so a stopped Activity cannot swallow the one chance.
     */
    fun silentRenewalNeeded(request: MainStartupAction.Import, result: AutoImportResult): Boolean {
        if (closed || request != activeImport || request.session != session) return false
        if (result != AutoImportResult.NOT_LOGGED_IN || silentRenewalOffered) return false
        return true
    }

    /** Spends the one-shot renewal budget; call right before the effect reaches a live host. */
    fun silentRenewalConsumed() {
        silentRenewalOffered = true
    }

    /** Returns true exactly once when the current session needs a relogin prompt. */
    fun importFinished(request: MainStartupAction.Import, result: AutoImportResult): Boolean {
        if (closed || request != activeImport || request.session != session) return false
        activeImport = null
        if (result == AutoImportResult.SUCCESS) settings.saveSuccessfulImport(now())
        if (result != AutoImportResult.NOT_LOGGED_IN || expiredPromptShown) return false
        expiredPromptShown = true
        return true
    }

    /**
     * A fresh login or silent renewal resets the per-session gates so the caller schedules
     * another import; the silent-renewal budget itself is not refilled.
     */
    fun reloginSucceeded() {
        importAfterRelogin = true
        expiredPromptShown = false
        lastImportAttempt = null
        activeImport = null
    }
    fun retryInterruptedUpdate() { checkedUpdate = false }
    fun close() { closed = true; activeImport = null }
}
