package cn.limpu.hita.ui.main

import android.app.Application
import android.net.Uri
import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import cn.limpu.hita.data.repository.TimetableCheckResult
import cn.limpu.hita.data.repository.TimetableCheck
import cn.limpu.hita.data.repository.TimetableRecovery
import cn.limpu.hita.data.repository.AutoImportResult
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.limpu.hita.BuildConfig
import cn.limpu.hita.R
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.timetable.DisplayScope
import cn.limpu.hita.data.notice.AppNoticeCenter
import cn.limpu.hita.data.repository.DisplayScopeResolver
import cn.limpu.hita.data.repository.DisplayScopeSelector
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.repository.EasSettingsRepository
import cn.limpu.hita.data.notice.AppNotice
import cn.limpu.hita.data.source.preference.hasTeachingIdentity
import cn.limpu.hita.data.source.preference.IdentityVisibilityStore
import cn.limpu.hita.data.source.preference.OptionalTabStore
import com.limpu.hitauser.data.model.CheckUpdateResult
import com.limpu.hitauser.data.repository.LocalUserRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlin.coroutines.resume

internal sealed interface MainEffect {
    data object SessionExpired : MainEffect
    data class SilentRenewal(val campus: EASToken.Campus, val studentType: EASToken.TYPE) : MainEffect
    data class Update(val result: CheckUpdateResult) : MainEffect
    data class Notice(val selection: MainNoticeSelection) : MainEffect
    data class Message(val stringId: Int) : MainEffect
}

internal data class MainHostEffect(val host: Long, val session: MainSession?, val value: MainEffect)

/** A silent-renewal request held until the host is attached and the WebView login is launched. */
internal data class PendingSilentRenewal(
    val request: MainStartupAction.Import,
    val effect: MainEffect.SilentRenewal,
)

@HiltViewModel
internal class MainViewModel @Inject constructor(
    private val application: Application,
    private val localUsers: LocalUserRepository,
    private val eas: EASRepository,
    private val requests: MainRequests,
    private val settings: EasSettingsRepository,
    private val wallpapers: WallpaperStore,
    private val scopeSelector: DisplayScopeSelector,
    private val timetableRepository: cn.limpu.hita.data.repository.TimetableRepository,
) : ViewModel() {
    private val mutableState = MutableStateFlow(MainUiState())
    val state = mutableState.asStateFlow()
    private val effectQueue = Channel<MainHostEffect>(Channel.UNLIMITED)
    val effects = effectQueue.receiveAsFlow()
    private var hostSequence = 0L
    private var activeHost: Long? = null
    private var initialized = false
    private var updateJob: Job? = null
    private var noticeJob: Job? = null
    private var wallpaperJob: Job? = null
    private var pendingUpdate: CheckUpdateResult? = null
    private var pendingSessionExpired: MainSession? = null
    private var pendingSilentRenewal: PendingSilentRenewal? = null
    private var activeSilentRenewal: PendingSilentRenewal? = null
    private var noticeFetched = false
    private var pendingNotice: MainNoticeSelection = MainNoticeSelection.None
    private val promptLedger = StartupPromptLedger()
    private val startup = MainStartupCoordinator(object : MainStartupSettings {
        override fun autoImportEnabled() = settings.isAutoReimportEnabled()
        override fun lastSuccessfulImport(session: MainSession) =
            settings.getLastAutoReimportTs(requireNotNull(session.key), session.undergraduate)
        override fun saveSuccessfulImport(session: MainSession, time: Long) =
            settings.setLastAutoReimportTs(requireNotNull(session.key), session.undergraduate, time)
    }, System::currentTimeMillis)

    fun initialize(name: String?, index: Int) {
        if (initialized) return
        initialized = true
        mutableState.value = state.value.copy(
            navigation = MainNavigationState.restore(visibleTabs(), name, index),
            todayTitle = application.getString(R.string.maintab_today),
        )
    }

    fun attachHost(): Long {
        val host = ++hostSequence
        activeHost = host
        // Pending prompts already claimed their version key; host recreation must replay, not reclaim.
        if (pendingNotice != MainNoticeSelection.None) {
            emit(host, MainEffect.Notice(pendingNotice))
        }
        pendingUpdate?.let { result ->
            emit(host, MainEffect.Update(result))
        }
        pendingSilentRenewal?.takeIf { it.request.session == MainSession.from(eas.getEasToken()) }?.let {
            startup.silentRenewalConsumed()
            emit(host, it.effect, it.request.session)
        }
        pendingSessionExpired?.takeIf { it == MainSession.from(eas.getEasToken()) }?.let {
            emit(host, MainEffect.SessionExpired, it)
        }
        return host
    }

    fun detachHost(host: Long) {
        if (activeHost != host) return
        activeHost = null
        if (updateJob?.isActive == true) {
            updateJob?.cancel()
            startup.retryInterruptedUpdate()
        }
        noticeJob?.cancel()
        noticeJob = null
    }

    fun accepts(effect: MainHostEffect, host: Long): Boolean =
        activeHost == host && effect.host == host &&
            (effect.session == null || effect.session == MainSession.from(eas.getEasToken()))

    fun start(host: Long, versionCode: Long) {
        if (activeHost != host) return
        accountChanged(eas.getEasToken())
        execute(startup.start(localUsers.getLoggedInUser().isValid(), versionCode))
        requestNotices(host)
    }

    private var pendingForegroundCheck = false

    fun appBackgrounded(host: Long) {
        if (activeHost == host) pendingForegroundCheck = true
    }

    fun foregroundReturn(host: Long) {
        if (activeHost != host || !pendingForegroundCheck) return
        pendingForegroundCheck = false
        execute(startup.foregroundReturn(MainSession.from(eas.getEasToken())))
    }

    private var summarySession: MainSession? = null

    fun accountChanged(token: EASToken) {
        val session = MainSession.from(token)
        if (session != summarySession) {
            summarySession = session
            mutableState.value = state.value.copy(manualCheckSummary = null, autoCheckSummary = null, recovery = null)
        }
        refreshVisibleTabs()
        refreshUser()
        execute(startup.accountChanged(session, MainTab.BLOG in state.value.navigation.visibleTabs))
    }

    /** 底部功能开关变化后立刻重算底栏。今日、时间表、更多始终保留。 */
    fun refreshVisibleTabs() {
        mutableState.value = state.value.copy(
            navigation = state.value.navigation.withVisibleTabs(visibleTabs())
        )
    }

    private fun visibleTabs() = MainTab.visibleFor(eas.getEasToken(), OptionalTabStore(application).features())

    fun refreshUser() {
        mutableState.value = state.value.copy(drawer = MainDrawerMapper.map(
            MainLocalUserSnapshot.from(localUsers.getLoggedInUser()),
            MainEasUserSnapshot.from(eas.getEasToken()), eas.isSessionExpired(),
            MainDrawerText(
                application.getString(R.string.eas_account_not_logged_in_title),
                application.getString(R.string.eas_account_not_logged_in_subtitle),
                application.getString(R.string.eas_session_expired_short),
            ),
            hideIdentity = IdentityVisibilityStore(application).isHidden(),
            signedInTitle = application.getString(R.string.identity_hidden_title),
            campusLabel = campusLabel(eas.getEasToken().campus),
        ))
    }

    private fun campusLabel(campus: EASToken.Campus): String = application.getString(
        when (campus) {
            EASToken.Campus.SHENZHEN -> R.string.eas_campus_shenzhen
            EASToken.Campus.BENBU -> R.string.eas_campus_benbu
            EASToken.Campus.WEIHAI -> R.string.eas_campus_weihai
        }
    )

    internal val teachingOwner = timetableRepository.observeTeachingOwner().asLiveData()

    private fun refreshSummary(format: Int, message: Int): String = application.getString(
        format, java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")),
        application.getString(message)
    )

    fun answerRecovery(offer: TimetableRecovery, confirm: Boolean, tableIds: Set<String>) {
        if (state.value.recovery !== offer) return
        mutableState.value = state.value.copy(recovery = null, manualCheckSummary = if (confirm) null else refreshSummary(
            R.string.timetable_check_summary, R.string.timetable_recovery_cancelled
        ))
        if (confirm) checkTimetable(tableIds, offer)
    }

    fun checkTimetable(tableIds: Set<String>, approved: TimetableRecovery? = null) {
        val token = eas.getEasToken()
        val session = MainSession.from(token)
        val scope = state.value.currentScope
        fun notify(text: Int) {
            if (scope != state.value.currentScope || session != MainSession.from(eas.getEasToken())) return
            mutableState.value = state.value.copy(manualCheckSummary = refreshSummary(R.string.timetable_check_summary, text))
            activeHost?.let { emit(it, MainEffect.Message(text), session) }
        }
        if (!token.isLogin()) return notify(R.string.timetable_check_login)
        if (session.key == null || !token.hasTeachingIdentity()) return notify(R.string.timetable_identity_incomplete)
        if (approved != null && (approved.tableId !in tableIds || approved.generation != session.generation)) {
            return notify(R.string.timetable_owner_changed)
        }
        if (tableIds.isEmpty()) return notify(R.string.timetable_check_scope)
        if (state.value.timetableChecking || state.value.recovery != null) return
        mutableState.value = state.value.copy(timetableChecking = true)
        viewModelScope.launch {
            try {
                val check = TimetableCheck(tableIds, approved)
                val result = awaitMainCallback<TimetableCheckResult> { callback ->
                    eas.checkCurrentTimetable(check, callback)
                }
                if (result == TimetableCheckResult.OWNER_MISMATCH && check.offer != null &&
                    scope == state.value.currentScope && session == MainSession.from(eas.getEasToken())) {
                    mutableState.value = state.value.copy(recovery = check.offer, manualCheckSummary = null)
                    return@launch
                }
                // 这里只比对课程，不延后下一次包含考试的自动同步。
                notify(result.messageId())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notify(R.string.timetable_check_failed)
            } finally {
                mutableState.value = state.value.copy(timetableChecking = false)
            }
        }
    }

    private fun execute(actions: List<MainStartupAction>) {
        actions.forEach { action ->
            when (action) {
                is MainStartupAction.Import -> {
                    viewModelScope.launch {
                        mutableState.value = state.value.copy(autoCheckSummary = application.getString(R.string.timetable_auto_running))
                        val result = requests.importTimetable(action.session.undergraduate)
                        // Re-read account identity even while the Activity is stopped and observes no token.
                        val token = eas.getEasToken()
                        if (action.session != MainSession.from(token) || !startup.isCurrentImport(action)) return@launch
                        mutableState.value = state.value.copy(
                            autoCheckSummary = refreshSummary(R.string.timetable_auto_summary, result.summaryId())
                        )
                        // 深圳两个来源可以各自失效，后台同步无权触发网页验证或标记整个账号。
                        if (action.silent || token.campus == EASToken.Campus.SHENZHEN) {
                            startup.importFinished(action, result)
                            return@launch
                        }
                        // Silent WebView renewal first: it reuses still-valid identity cookies so the
                        // user is not asked to log in again on every cold start. The prompt stays as
                        // the fallback for a genuinely expired login.
                        if (startup.silentRenewalNeeded(action, result)) {
                            val effect = MainEffect.SilentRenewal(token.campus, token.stutype)
                            pendingSilentRenewal = PendingSilentRenewal(action, effect)
                            // 没有 Activity 承接就发不出续期：此时不消耗续期预算，
                            // 否则挂上宿主后只能直接弹过期提示，等于白白跳过续期机会。
                            activeHost?.let {
                                startup.silentRenewalConsumed()
                                emit(it, effect, action.session)
                            }
                            return@launch
                        }
                        if (startup.importFinished(action, result)) {
                            eas.markSessionExpired()
                            refreshUser()
                            pendingSessionExpired = action.session
                            activeHost?.let { emit(it, MainEffect.SessionExpired, action.session) }
                        }
                    }
                }
                MainStartupAction.SyncBlog -> requests.syncBlog()
                is MainStartupAction.CheckUpdate -> checkUpdate(action.versionCode)
            }
        }
    }

    private fun checkUpdate(versionCode: Long) {
        updateJob?.cancel()
        val host = activeHost ?: return
        updateJob = viewModelScope.launch {
            val result = requests.checkUpdate(versionCode)
            val update = result.data
            if (update?.shouldUpdate == true && claimUpdate(update)) {
                pendingUpdate = update
                emit(host, MainEffect.Update(update))
            }
        }
    }

    private fun requestNotices(host: Long) {
        if (noticeFetched || noticeJob?.isActive == true) return
        noticeJob = viewModelScope.launch {
            val notices = requests.notices()
            val seen = AppNoticeCenter.seenNoticeIds(application)
            pendingNotice = MainNoticePolicy.select(notices, seen, BuildConfig.VERSION_CODE.toLong())
            noticeFetched = true
            publishNotices(notices)
            if (pendingNotice == MainNoticeSelection.None) return@launch
            // 关键公告按队列最多展示一条：已确认过的不在当前进程里重放，宿主重建不算已处理。
            if (pendingNotice is MainNoticeSelection.Critical) {
                val queued = promptLedger.nextCritical(notices, seen, System.currentTimeMillis())
                if (queued == null) {
                    pendingNotice = MainNoticeSelection.None
                    return@launch
                }
                pendingNotice = MainNoticeSelection.Critical(queued)
            }
            if (claimNotice(pendingNotice)) {
                emit(host, MainEffect.Notice(pendingNotice))
            } else {
                pendingNotice = MainNoticeSelection.None
            }
        }
    }

    /**
     * 版本公告与更新对话框共用一次提示：键都是「被提示的那个版本号」。
     *
     * 版本公告的 `minAppVersion` 是它要求升级到的版本；更新对话框是
     * `latestVersionCode`。用同一个键才能让两者互斥，而不是各记各的。
     */
    private fun claimNotice(selection: MainNoticeSelection): Boolean {
        if (selection !is MainNoticeSelection.Version) return true
        val prompted = selection.notice.minAppVersion ?: BuildConfig.VERSION_CODE.toLong() + 1
        return promptLedger.claimVersionPrompt(prompted)
    }

    private fun claimUpdate(result: CheckUpdateResult): Boolean {
        val remote = result.latestVersionCode
        if (remote <= BuildConfig.VERSION_CODE.toLong()) return true
        return promptLedger.claimVersionPrompt(remote)
    }

    fun noticeFinished(selection: MainNoticeSelection) {
        if (selection is MainNoticeSelection.Critical) promptLedger.acknowledge(selection.notice)
        if (pendingNotice == selection) pendingNotice = MainNoticeSelection.None
        // 关掉之后重新计数：入口保留，已处理的不再计入未读。
        publishNotices(AppNoticeCenter.mergedActiveNotices(application))
    }

    private val noticePrefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AppNoticeCenter.SEEN_KEY || key == AppNoticeCenter.CACHE_KEY) refreshNoticeUnread()
    }
    private var noticePrefsRegistered = false

    /** 公告列表页标记已读或缓存更新后重算未读数，驱动汉堡按钮、更多 Tab 与抽屉红点。 */
    fun refreshNoticeUnread() {
        if (!noticePrefsRegistered) {
            noticePrefsRegistered = true
            application.getSharedPreferences(
                AppNoticeCenter.PREFS_NAME,
                android.content.Context.MODE_PRIVATE,
            ).registerOnSharedPreferenceChangeListener(noticePrefsListener)
        }
        publishNotices(AppNoticeCenter.mergedActiveNotices(application))
    }

    /** The host is about to launch the silent WebView login; keep the request for its result. */
    fun silentRenewalLaunched(): Boolean {
        if (activeSilentRenewal != null) return false
        val pending = pendingSilentRenewal ?: return false
        pendingSilentRenewal = null
        if (pending.request.session != MainSession.from(eas.getEasToken())) return false
        activeSilentRenewal = pending
        return true
    }

    /** Campus/student type of the renewal currently in flight, for the Activity result handler. */
    fun activeSilentRenewal(): MainEffect.SilentRenewal? = activeSilentRenewal
        ?.takeIf { it.request.session == MainSession.from(eas.getEasToken()) }?.effect

    /**
     * Silent renewal restored the session: schedule a fresh import and skip the expired prompt.
     * [MainStartupCoordinator.reloginSucceeded] re-arms the import attempt, and accountChanged
     * re-runs the startup actions with the refreshed token.
     */
    fun silentRenewalSucceeded() {
        if (activeSilentRenewal == null) return
        pendingSessionExpired = null
        pendingSilentRenewal = null
        activeSilentRenewal = null
        startup.reloginSucceeded()
        accountChanged(eas.getEasToken())
    }

    /** Silent renewal could not restore the session (needs credentials, MFA, or failed): prompt. */
    fun silentRenewalFailed() {
        val failed = activeSilentRenewal ?: return
        activeSilentRenewal = null
        // A late cancellation/failure belongs to the old account or login, not the current one.
        if (failed.request.session != MainSession.from(eas.getEasToken())) return
        eas.markSessionExpired()
        refreshUser()
        val session = MainSession.from(eas.getEasToken())
        pendingSessionExpired = session
        activeHost?.let { emit(it, MainEffect.SessionExpired, session) }
    }

    fun updateFinished(result: CheckUpdateResult) { if (pendingUpdate === result) pendingUpdate = null }
    fun sessionExpiredPresented() { pendingSessionExpired = null }

    private fun emit(host: Long, effect: MainEffect, session: MainSession? = null) {
        if (activeHost == host) effectQueue.trySend(MainHostEffect(host, session, effect))
    }

    fun saveAvatar(uri: Uri) {
        val host = activeHost ?: return
        viewModelScope.launch {
            val success = requests.saveAvatar(uri)
            refreshUser()
            emit(host, MainEffect.Message(if (success) R.string.main_avatar_changed else R.string.main_avatar_failed))
        }
    }

    fun wallpaperCrop() = wallpapers.crop()
    fun saveWallpaper(uri: Uri, crop: WallpaperCrop) = changeWallpaper(uri, crop)
    fun removeWallpaper() = changeWallpaper(null)
    fun validateWallpaperPath(path: String?) {
        if (path.isNullOrBlank()) return
        viewModelScope.launch {
            try {
                wallpapers.clearMissingSelection(path)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                cn.limpu.hita.utils.LogUtils.e("Cannot clear missing wallpaper selection", error)
            }
        }
    }

    private fun changeWallpaper(uri: Uri?, crop: WallpaperCrop = WallpaperCrop()) {
        val request = wallpapers.beginChange()
        wallpaperJob?.cancel()
        val host = activeHost
        wallpaperJob = viewModelScope.launch {
            try {
                if (uri == null) wallpapers.remove(request) else wallpapers.replace(request, uri, crop)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (host != null) emit(host, MainEffect.Message(R.string.wallpaper_save_failed))
            }
        }
    }

    fun reloginSucceeded() {
        pendingSessionExpired = null
        pendingSilentRenewal = null
        activeSilentRenewal = null
        startup.reloginSucceeded()
        accountChanged(eas.getEasToken())
    }
    fun selectTab(index: Int) { mutableState.value = state.value.copy(navigation = state.value.navigation.selectIndex(index)) }
    /** 按 Tab 选择，避免调用方自己算可见列表下标。 */
    fun selectTab(tab: MainTab) {
        mutableState.value = state.value.copy(navigation = state.value.navigation.select(tab))
    }
    fun setDrawer(open: Boolean) { if (open) refreshUser(); mutableState.value = state.value.copy(drawerOpen = open) }
    fun setTimelineTitle(title: String) { mutableState.value = state.value.copy(todayTitle = title) }
    fun setTimelineSubtitle(subtitle: String) { mutableState.value = state.value.copy(todaySubtitle = subtitle) }
    fun setTimetableTitle(title: String, showName: Boolean) { mutableState.value = state.value.copy(timetableTitle = title, showTimetableName = showName) }
    fun setTimetableName(name: String) { mutableState.value = state.value.copy(timetableName = name, showTimetableName = true) }
    fun setScopes(options: List<DisplayScopeResolver.ScopeOption>) { mutableState.value = state.value.copy(scopeOptions = options.toList()) }
    fun setScope(scope: DisplayScope?) {
        if (scope != state.value.currentScope) {
            mutableState.value = state.value.copy(currentScope = scope, manualCheckSummary = null, recovery = null)
        }
    }
    fun setTimetableActions(teachingVersions: Boolean, deletionHistory: Boolean) {
        mutableState.value = state.value.copy(
            showTeachingVersions = teachingVersions,
            showDeletionHistory = deletionHistory,
        )
    }
    /**
     * 公告入口常驻，未读数只影响文案。
     * 普通公告不再靠一次性弹窗触达，被关掉后仍能从入口重新读到。
     */
    fun publishNotices(notices: List<AppNotice>) {
        val unread = notices.count { it.id !in AppNoticeCenter.seenNoticeIds(application) }
        if (state.value.noticeEntryVisible && state.value.noticeUnreadCount == unread) return
        mutableState.value = state.value.copy(noticeEntryVisible = true, noticeUnreadCount = unread)
    }
    fun setBlogDot(show: Boolean) { mutableState.value = state.value.copy(blogDotVisible = show) }
    fun selectScope(scope: DisplayScope): Long? {
        val option = state.value.scopeOptions.firstOrNull { it.scope == scope } ?: return null
        scopeSelector.select(option.scope)
        return mainScopeTargetMonday(option.startMillis, option.endMillis, System.currentTimeMillis())
    }

    override fun onCleared() {
        if (noticePrefsRegistered) {
            application.getSharedPreferences(
                AppNoticeCenter.PREFS_NAME,
                android.content.Context.MODE_PRIVATE,
            ).unregisterOnSharedPreferenceChangeListener(noticePrefsListener)
        }
        activeHost = null
        startup.close()
        effectQueue.close()
        super.onCleared()
    }
}

/** Main-confined LiveData observation; cancellation removes the observer on Main as well. */
internal suspend fun <T> LiveData<T>.awaitMainValue(): T = suspendCancellableCoroutine { continuation ->
    val completed = AtomicBoolean(false)
    lateinit var observer: Observer<T>
    observer = Observer { value ->
        if (value != null && completed.compareAndSet(false, true)) {
            removeObserver(observer)
            if (continuation.isActive) continuation.resume(value)
        }
    }
    continuation.invokeOnCancellation {
        completed.set(true)
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) removeObserver(observer)
        else android.os.Handler(android.os.Looper.getMainLooper()).post { removeObserver(observer) }
    }
    if (continuation.isActive) observeForever(observer)
}

internal fun AutoImportResult.summaryId(): Int = when (this) {
    AutoImportResult.SUCCESS -> R.string.timetable_auto_completed
    AutoImportResult.FAILED -> R.string.timetable_auto_failed
    AutoImportResult.NOT_LOGGED_IN -> R.string.timetable_check_login
    AutoImportResult.SKIPPED_IN_PROGRESS -> R.string.timetable_auto_skipped
}

internal fun TimetableCheckResult.messageId(): Int = when (this) {
    TimetableCheckResult.PENDING -> R.string.timetable_check_pending
    TimetableCheckResult.OBSERVING -> R.string.timetable_check_observing
    TimetableCheckResult.BASELINE_CREATED -> R.string.timetable_check_baseline
    TimetableCheckResult.NO_PENDING -> R.string.timetable_check_no_pending
    TimetableCheckResult.NOT_DISPLAYED -> R.string.timetable_check_scope
    TimetableCheckResult.OTHER_BATCH -> R.string.timetable_check_batch
    TimetableCheckResult.OWNER_MISMATCH -> R.string.timetable_check_owner
    TimetableCheckResult.OWNER_MISSING -> R.string.timetable_owner_missing
    TimetableCheckResult.IDENTITY_INCOMPLETE -> R.string.timetable_identity_incomplete
    TimetableCheckResult.OWNER_CONFLICT -> R.string.timetable_owner_conflict
    TimetableCheckResult.OWNER_CHANGED -> R.string.timetable_owner_changed
    TimetableCheckResult.NOT_LOGGED_IN -> R.string.timetable_check_login
    TimetableCheckResult.DENIED -> R.string.timetable_check_denied
    TimetableCheckResult.BUSY -> R.string.timetable_check_busy
    TimetableCheckResult.FAILED -> R.string.timetable_check_failed
}
