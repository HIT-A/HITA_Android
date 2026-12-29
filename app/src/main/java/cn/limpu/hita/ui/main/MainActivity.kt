package cn.limpu.hita.ui.main

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.remember
import cn.limpu.hita.data.repository.TimetableChangeStore
import cn.limpu.hita.data.repository.TimetableVersionStore
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cn.limpu.hita.BuildConfig
import cn.limpu.hita.R
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.BlogRepository
import cn.limpu.hita.data.repository.DisplayScopeResolver
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.repository.TimetableStyleRepository
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustAccess
import cn.limpu.hita.ui.about.ActivityAbout
import cn.limpu.hita.ui.about.UserAgreementDialog
import cn.limpu.hita.ui.base.HiltBaseActivity
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaTheme
import cn.limpu.hita.ui.eas.login.PopUpLoginEAS
import cn.limpu.hita.ui.event.add.PopupAddEvent
import cn.limpu.hita.ui.main.agent.AgentChatFragment
import cn.limpu.hita.ui.main.blog.BlogFragment
import cn.limpu.hita.ui.main.navigation.NavigationFragment
import cn.limpu.hita.ui.main.timeline.FragmentTimeLine
import cn.limpu.hita.ui.main.timetable.TimetableFragment
import cn.limpu.hita.ui.main.timetable.panel.FragmentTimetablePanel
import cn.limpu.hita.ui.notice.AppNoticesActivity
import cn.limpu.hita.ui.profile.AccountLogoutDialog
import cn.limpu.hita.ui.profile.AccountLogoutTarget
import cn.limpu.hita.update.InstallPermissionGate
import cn.limpu.hita.ui.widgets.WidgetDeepLink
import cn.limpu.hita.ui.widgets.WidgetUtils
import cn.limpu.hita.utils.ActivityUtils
import cn.limpu.hita.utils.EventsUtils
import cn.limpu.hita.utils.LogUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.limpu.hitauser.data.repository.LocalUserRepository
import com.limpu.style.ThemeTools
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import cn.limpu.hita.ui.main.blog.articleSection

@AndroidEntryPoint
class MainActivity : HiltBaseActivity<MainViewBinding>(),
    TimetableFragment.MainPageController, FragmentTimeLine.MainPageController {

    @Inject lateinit var localUserRepository: LocalUserRepository
    @Inject lateinit var easRepository: EASRepository
    @Inject lateinit var timetableStyleRepository: TimetableStyleRepository
    @Inject lateinit var blogRepository: BlogRepository
    @Inject lateinit var scopeResolver: DisplayScopeResolver
    @Inject lateinit var timetableChanges: TimetableChangeStore
    private val viewModel: MainViewModel by viewModels()
    private var savedState: Bundle? = null
    private var hostId = 0L
    private lateinit var tabHost: MainTabHost
    private lateinit var wallpaperLoader: WallpaperLoader
    private lateinit var noticePresenter: MainNoticePresenter
    private lateinit var updatePresenter: MainUpdatePresenter

    /** 安装授权续接：只服务本 Activity 发起的更新请求，重建后自然作废。 */
    internal val installGate = InstallPermissionGate(this)
    private var pendingEventTarget: Intent? = null
    private var eventTargetJob: Job? = null
    private var wallpaper by mutableStateOf(MainWallpaperState())
    private var cropSource by mutableStateOf<Uri?>(null)
    private val tokenObserver = Observer<EASToken> { viewModel.accountChanged(it) }

    private val pickAvatar = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) viewModel.saveAvatar(uri)
    }
    private val pickWallpaper = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) cropSource = uri
    }

    /**
     * Invisible session renewal: WebViewLoginActivity walks the campus login chain again, reusing
     * the identity cookies that are still in the shared jar (CAS CASTGC ≈14 days, aTrust session,
     * WebVPN ticket) so no credentials are ever typed. Cancellation means the identity layer is
     * really gone; only then is the user prompted.
     */
    private val silentRenewalLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result -> handleSilentRenewalResult(result.resultCode, result.data) }

    override fun initViewBinding() = MainViewBinding(this)

    // 只有应用整体退后台才记录。若先回到登录或查询页，等主界面恢复时再检查。
    private val returnObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) = viewModel.appBackgrounded(hostId)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        cropSource = savedInstanceState?.getString(STATE_CROP_SOURCE)?.let(Uri::parse)
        savedState = savedInstanceState
        super.onCreate(savedInstanceState)
        savedState = null
        ProcessLifecycleOwner.get().lifecycle.addObserver(returnObserver)
        @Suppress("DEPRECATION")
        pendingEventTarget = if (savedInstanceState == null) intent.takeIf { WidgetDeepLink.isTargetIntent(it) }
        else savedInstanceState.getParcelable(STATE_EVENT_TARGET)
        @Suppress("DEPRECATION")
        window.apply {
            clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            statusBarColor = android.graphics.Color.TRANSPARENT
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (WidgetDeepLink.isTargetIntent(intent)) {
            eventTargetJob?.cancel()
            eventTargetJob = null
            pendingEventTarget = intent
            openPendingEventTarget()
        }
    }

    private fun openPendingEventTarget() {
        val request = pendingEventTarget ?: return
        if (eventTargetJob?.isActive == true || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            supportFragmentManager.isStateSaved
        ) return

        viewModel.selectTab(MainTab.TIMELINE)
        eventTargetJob = lifecycleScope.launch {
            val target = WidgetDeepLink.fromIntent(request)
            val event = target?.let {
                withContext(Dispatchers.IO) {
                    runCatching {
                        AppDatabase.getDatabase(application).eventItemDao().getEventInIdsSync(listOf(it.eventId))
                            .singleOrNull()?.takeIf { event -> WidgetDeepLink.dateFor(event.from.time) == it.date }
                    }.onFailure { error -> LogUtils.e("Failed to read event target", error) }.getOrNull()
                }
            }
            if (pendingEventTarget !== request || isFinishing ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || supportFragmentManager.isStateSaved
            ) return@launch
            pendingEventTarget = null
            if (event == null) {
                Toast.makeText(this@MainActivity, R.string.widget_event_unavailable, Toast.LENGTH_SHORT).show()
            } else {
                (supportFragmentManager.findFragmentByTag("event") as? androidx.fragment.app.DialogFragment)?.dismissNow()
                EventsUtils.showEventItem(this@MainActivity, event)
            }
        }
    }

    override fun initViews() {
        // The restoration hint only selects an already visible tab. Never override saved navigation.
        val requestedTab = savedState?.getString(STATE_SELECTED_TAB_NAME)
            ?: if (savedState == null && intent.articleSection() != null) MainTab.BLOG.name else null
        viewModel.initialize(requestedTab, savedState?.getInt(STATE_SELECTED_TAB) ?: 0)
        hostId = viewModel.attachHost()
        tabHost = MainTabHost(supportFragmentManager, savedState, factory = { tab ->
            when (tab) {
                MainTab.TIMELINE -> FragmentTimeLine()
                MainTab.TIMETABLE -> TimetableFragment()
                MainTab.AGENT -> AgentChatFragment()
                MainTab.BLOG -> BlogFragment()
                MainTab.HOMEWORK -> cn.limpu.hita.ui.main.homework.HomeworkFragment()
                MainTab.NAVIGATION -> NavigationFragment()
            }
        })
        binding.parkTabContainers(tabHost.createView(this))
        noticePresenter = MainNoticePresenter(this, viewModel::noticeFinished)
        updatePresenter = MainUpdatePresenter(this, viewModel::updateFinished, installGate)
        wallpaperLoader = WallpaperLoader(this) { bitmap, visible, title, label ->
            wallpaper = wallpaper.copy(bitmap = bitmap, visible = visible, titleColor = title, labelColor = label)
            timetableStyleRepository.wallpaperDateColorLiveData.value = title
            timetableStyleRepository.wallpaperLabelColorLiveData.value = label
        }
        fun displayedTeachingIds() = scopeResolver.resolved.value?.timetables.orEmpty()
            .filter { !it.code.isNullOrBlank() && !TimetableVersionStore.isProjection(it) }
            .map { it.id }.toSet()
        val actions = MainActions(
            selectTab = viewModel::selectTab,
            openDrawer = { viewModel.setDrawer(true) }, closeDrawer = { viewModel.setDrawer(false) },
            selectTimetable = { scope -> selectTodayScope(scope); Unit },
            theme = { ThemeTools.switchTheme(this); WidgetUtils.sendRefreshToAll(this) },
            wallpaper = ::showWallpaperOptions, wallpaperLongPress = ::showWallpaperRemove,
            timetableSetting = { FragmentTimetablePanel().show(supportFragmentManager, "panel") },
            openHomeworkActions = {
                (tabHost.find(MainTab.HOMEWORK) as? cn.limpu.hita.ui.main.homework.HomeworkFragment)?.openActions()
            },
            checkTimetable = { viewModel.checkTimetable(displayedTeachingIds()) },
            answerRecovery = { offer, confirm ->
                viewModel.answerRecovery(offer, confirm, displayedTeachingIds())
            },
            timetableSocial = { (tabHost.find(MainTab.TIMETABLE) as? TimetableFragment)?.openTimetableSocialSheet() },
            timetableHistory = { (tabHost.find(MainTab.TIMETABLE) as? TimetableFragment)?.openDeletionHistory() },
            timetableVersions = { (tabHost.find(MainTab.TIMETABLE) as? TimetableFragment)?.openTimetableVersions() },
            notices = { showStartupNotice() },
            addEvent = { PopupAddEvent().show(supportFragmentManager, "add_event") },
            // 周号跳转：候选来自课表学期的起止时间，选中后直接翻到那一周。
            weekOptions = { (tabHost.find(MainTab.TIMETABLE) as? TimetableFragment)?.weekOptions().orEmpty() },
            pickWeek = { monday ->
                (tabHost.find(MainTab.TIMETABLE) as? TimetableFragment)?.navigateToWeek(monday)
            },
            drawerHeader = ::openDrawerHeader, drawerAvatar = ::showAvatarPicker,
            themeStyle = ::showThemeStyleMenu,
            agreement = { UserAgreementDialog().show(supportFragmentManager, "ua") },
            userFeedback = { openUrl("https://wj.qq.com/s2/27538298/9fr9/") },
            about = { ActivityUtils.startActivity(this, ActivityAbout::class.java) },
            githubUser = { openUrl("https://chami537.github.io/") },
            githubProject = { openUrl("https://github.com/LiPu-jpg") },
            githubMingyu = { openUrl("https://github.com/orgs/HIT-A/people/SpeechlessPanda") },
            githubRuannuo = { openUrl("https://github.com/orgs/HIT-A/people/StrayRN") },
            githubJixing = { openUrl("https://github.com/purple3899") },
            githubRadiant = { openUrl("https://github.com/radiant-abyss") },
            systemBars = { hasWallpaper, dark ->
                WindowInsetsControllerCompat(window, binding.root).apply {
                    isAppearanceLightStatusBars = !hasWallpaper && !dark
                    isAppearanceLightNavigationBars = !dark
                }
            },
        )
        binding.composeView.setContent {
            HitaComposeTheme {
                val state by viewModel.state.collectAsState()
                val changes by timetableChanges.observeState().observeAsState()
                val owner by viewModel.teachingOwner.observeAsState()
                val scope by scopeResolver.resolved.observeAsState()
                val showChanges = remember(changes, owner, scope) {
                    changes?.forDisplay(owner, scope?.timetableIds.orEmpty())?.pendingCount?.let { it > 0 } == true
                }
                cropSource?.let { source ->
                    WallpaperCropDialog(
                        source = source,
                        initial = if (source == currentWallpaperUri()) wallpaper.crop else WallpaperCrop(),
                        onCancel = { cropSource = null },
                        onApply = { crop ->
                            cropSource = null
                            viewModel.saveWallpaper(source, crop)
                        },
                    )
                }
                MainScreen(
                    state = state.copy(timetableDotVisible = showChanges), wallpaper = wallpaper, actions = actions,
                    themeIcon = when (HitaTheme.mode) {
                        ThemeTools.MODE.DARK -> R.drawable.ic_moon2
                        ThemeTools.MODE.LIGHT -> R.drawable.ic_sun
                        ThemeTools.MODE.FOLLOW -> R.drawable.ic_moon_auto
                    },
                    themeStyle = HitaTheme.preferenceStyle,
                    tabContent = { selected, visible, modifier ->
                        MainFragmentPager(tabHost, selected, visible, ::selectTabForSwipe, modifier)
                    },
                )
            }
        }
        scopeResolver.options.observe(this, viewModel::setScopes)
        scopeResolver.resolved.observe(this) { viewModel.setScope(it?.scope) }
        blogRepository.tabUnseenLiveData.observe(this) { viewModel.setBlogDot(it == true) }
        timetableStyleRepository.wallpaperPathLiveData.observe(this) {
            viewModel.validateWallpaperPath(it)
            val crop = viewModel.wallpaperCrop()
            wallpaper = wallpaper.copy(crop = crop)
            wallpaperLoader.load(it, crop)
        }
        timetableStyleRepository.wallpaperScrimLiveData.observe(this) { wallpaper = wallpaper.copy(scrimOpacity = it) }
        timetableStyleRepository.wallpaperDateColorLiveData.observe(this) { wallpaper = wallpaper.copy(titleColor = it) }
        timetableStyleRepository.wallpaperLabelColorLiveData.observe(this) { wallpaper = wallpaper.copy(labelColor = it) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                openPendingEventTarget()
                viewModel.effects.collect { effect ->
                    if (viewModel.accepts(effect, hostId) && !isFinishing && !isDestroyed) {
                        when (val value = effect.value) {
                            MainEffect.SessionExpired -> { showSessionExpired(); viewModel.sessionExpiredPresented() }
                            is MainEffect.SilentRenewal -> launchSilentRenewal(value)
                            is MainEffect.Notice -> noticePresenter.show(value.selection)
                            is MainEffect.Update -> updatePresenter.show(value.result)
                            is MainEffect.Message -> Toast.makeText(this@MainActivity, value.stringId, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (viewModel.state.value.drawerOpen) viewModel.setDrawer(false)
                else startActivity(Intent(Intent.ACTION_MAIN).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    addCategory(Intent.CATEGORY_HOME)
                })
            }
        })
    }

    @Suppress("DEPRECATION")
    override fun onStart() {
        super.onStart()
        easRepository.observeEasToken().observe(this, tokenObserver)
        try {
            val info = packageManager.getPackageInfo(packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
            viewModel.start(hostId, code)
        } catch (error: Exception) {
            LogUtils.e("Failed to get package info for update check", error)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing) viewModel.foregroundReturn(hostId)
        viewModel.refreshVisibleTabs()
        viewModel.refreshNoticeUnread()
        if (BuildConfig.ATRUST_SDK_ENABLED) {
            lifecycleScope.launch {
                runCatching { ShenzhenATrustAccess.manager(applicationContext).onForeground() }
            }
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        tabHost.resume()
    }

    fun refreshOptionalTabs() {
        viewModel.refreshVisibleTabs()
    }

    /** 滑动切页：按 Tab 身份换算成当前可见列表里的索引再交给 ViewModel。 */
    private fun selectTabForSwipe(tab: MainTab) {
        val index = viewModel.state.value.navigation.visibleTabs.indexOf(tab)
        if (index >= 0) viewModel.selectTab(index)
    }
    override fun onStop() { easRepository.observeEasToken().removeObserver(tokenObserver); super.onStop() }
    override fun onDestroy() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(returnObserver)
        viewModel.detachHost(hostId)
        wallpaperLoader.close()
        noticePresenter.close()
        updatePresenter.close()
        tabHost.close()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val navigation = viewModel.state.value.navigation
        outState.putInt(STATE_SELECTED_TAB, navigation.selectedIndex)
        outState.putString(STATE_SELECTED_TAB_NAME, navigation.selectedTab.name)
        tabHost.save(outState)
        pendingEventTarget?.let { outState.putParcelable(STATE_EVENT_TARGET, it) }
        cropSource?.let { outState.putString(STATE_CROP_SOURCE, it.toString()) }
        super.onSaveInstanceState(outState)
    }

    override fun setTitleText(string: String) = viewModel.setTimetableTitle(string, true)
    override fun setTimetableName(String: String) = viewModel.setTimetableName(String)
    override fun setSingleTitle(string: String) = viewModel.setTimetableTitle(string, false)
    override fun setTimetableActions(teachingVersions: Boolean, deletionHistory: Boolean) =
        viewModel.setTimetableActions(teachingVersions, deletionHistory)
    override fun selectTodayScope(scope: cn.limpu.hita.data.model.timetable.DisplayScope): Boolean {
        val monday = viewModel.selectScope(scope) ?: return false
        (tabHost.find(MainTab.TIMETABLE) as? TimetableFragment)?.navigateToWeek(monday)
        return true
    }
    override fun openTodayHomework() {
        if (MainTab.HOMEWORK in viewModel.state.value.navigation.visibleTabs) viewModel.selectTab(MainTab.HOMEWORK)
        else startActivity(Intent(this, cn.limpu.hita.ui.main.homework.HomeworkActivity::class.java))
    }

    override fun setTimelineTitleText(string: String) = viewModel.setTimelineTitle(string)
    override fun setTimelineSubtitleText(string: String) = viewModel.setTimelineSubtitle(string)

    private fun openUrl(url: String) = startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    /**
     * 从侧边栏的公告入口打开公告列表。
     * 这里只负责导航；弹窗式的前台打扰由 MainViewModel 的排队逻辑决定。
     */
    private fun showStartupNotice() {
        ActivityUtils.startActivity(this, AppNoticesActivity::class.java)
    }

    private fun showAvatarPicker() {
        MaterialAlertDialogBuilder(this).setTitle(R.string.main_avatar_change)
            .setItems(arrayOf(getString(R.string.main_avatar_pick), getString(R.string.main_action_cancel))) { _, index ->
                if (index == 0) pickAvatar.launch("image/*")
            }.show()
    }

    private fun openDrawerHeader() {
        val user = localUserRepository.getLoggedInUser()
        val token = easRepository.getEasToken()
        if (!user.isValid() && !token.isLogin()) { showEasLoginSheet(); return }
        val profile = user.isValid()
        val title = if (profile) user.nickname.orEmpty() else token.name ?: token.username.orEmpty()
        val targets = listOfNotNull(
            AccountLogoutTarget.hita(user),
            AccountLogoutTarget.academic(token),
        )
        val items = buildList {
            if (profile) add(getString(R.string.main_view_profile))
            add(getString(R.string.eas_relogin_entry))
            targets.forEach { add(getString(it.actionLabel)) }
        }
        MaterialAlertDialogBuilder(this).setTitle(title).setItems(items.toTypedArray()) { _, index ->
            when {
                profile && index == 0 -> user.id?.let { ActivityUtils.startProfileActivity(this, it, null) }
                index == (if (profile) 1 else 0) -> showEasLoginSheet()
                else -> {
                    // 只退出被点名的会话；本地课表、待办等数据保留。
                    val target = targets[index - (if (profile) 2 else 1)]
                    AccountLogoutDialog.show(this, target) {
                        target.signOut(this, localUserRepository, easRepository).also { signedOut ->
                            if (signedOut) viewModel.accountChanged(easRepository.getEasToken())
                        }
                    }
                }
            }
        }.show()
    }

    private fun showEasLoginSheet() {
        val succeeded = viewModel::reloginSucceeded
        ActivityUtils.showEasVerifyWindow<Activity>(this, easRepository, directTo = null,
            onResponseListener = object : PopUpLoginEAS.OnResponseListener {
                override fun onSuccess(window: PopUpLoginEAS) { succeeded(); window.dismiss() }
                override fun onFailed(window: PopUpLoginEAS) { window.dismiss() }
            })
    }

    private fun showSessionExpired() {
        MaterialAlertDialogBuilder(this).setTitle(R.string.eas_session_expired_title)
            .setMessage(R.string.eas_session_expired_message)
            .setPositiveButton(R.string.eas_relogin_now) { _, _ -> showEasLoginSheet() }
            .setNegativeButton(R.string.eas_relogin_later, null).show()
    }

    private fun launchSilentRenewal(effect: MainEffect.SilentRenewal) {
        if (!viewModel.silentRenewalLaunched()) return
        LogUtils.d("silent session renewal start campus=${effect.campus}")
        silentRenewalLauncher.launch(
            Intent(this, cn.limpu.hita.ui.eas.login.WebViewLoginActivity::class.java).apply {
                putExtra(cn.limpu.hita.ui.eas.login.WebViewLoginActivity.EXTRA_SILENT_MODE, true)
                putExtra(cn.limpu.hita.ui.eas.login.WebViewLoginActivity.EXTRA_CAMPUS, effect.campus.name)
                putExtra(
                    cn.limpu.hita.ui.eas.login.WebViewLoginActivity.EXTRA_STUDENT_TYPE,
                    if (effect.studentType == EASToken.TYPE.GRAD) "2" else "1"
                )
            }
        )
    }

    private fun handleSilentRenewalResult(resultCode: Int, data: Intent?) {
        val renewal = viewModel.activeSilentRenewal()
        if (resultCode != Activity.RESULT_OK || renewal == null) {
            LogUtils.w("silent session renewal needs interaction campus=${renewal?.campus} result=$resultCode")
            viewModel.silentRenewalFailed()
            return
        }
        val cookiesJson = data?.getStringExtra("cookies")
        if (cookiesJson.isNullOrBlank()) {
            viewModel.silentRenewalFailed()
            return
        }
        val campus = renewal.campus
        val studentType = if (data.getStringExtra(
                cn.limpu.hita.ui.eas.login.WebViewLoginActivity.EXTRA_STUDENT_TYPE
            ) == "2"
        ) EASToken.TYPE.GRAD else EASToken.TYPE.UNDERGRAD
        val loginSource = easRepository.loginWithWebSession(
            cookiesJson,
            data.getStringExtra("web_base_url"),
            data.getStringExtra("electronic_exp_token"),
            campus,
            studentType,
        )
        lifecycleScope.launch {
            val state = loginSource.awaitMainValue()
            if (state.state == com.limpu.component.data.DataState.STATE.SUCCESS && state.data == true) {
                LogUtils.success("silent session renewal restored campus=$campus")
                viewModel.silentRenewalSucceeded()
            } else {
                LogUtils.e("silent session renewal rejected campus=$campus state=${state.state}")
                viewModel.silentRenewalFailed()
            }
        }
    }

    private fun currentWallpaperUri(): Uri? = timetableStyleRepository.wallpaperPath()
        .takeIf { it.startsWith("local://") }
        ?.let { Uri.fromFile(java.io.File(it.removePrefix("local://"))) }

    private fun showWallpaperOptions() {
        if (timetableStyleRepository.wallpaperPath().isEmpty()) { pickWallpaper.launch("image/*"); return }
        MaterialAlertDialogBuilder(this).setTitle(R.string.timetable_wallpaper)
            .setItems(arrayOf(getString(R.string.wallpaper_change), getString(R.string.wallpaper_crop),
                getString(R.string.wallpaper_remove))) { _, index ->
                when (index) {
                    0 -> pickWallpaper.launch("image/*")
                    1 -> cropSource = currentWallpaperUri()
                    2 -> viewModel.removeWallpaper()
                }
            }.show()
    }

    private fun showWallpaperRemove() {
        MaterialAlertDialogBuilder(this).setTitle(R.string.timetable_wallpaper)
            .setItems(arrayOf(getString(R.string.wallpaper_remove))) { _, _ -> viewModel.removeWallpaper() }.show()
    }

    private fun showThemeStyleMenu() {
        val styles = listOf(ThemeTools.STYLE.CLASSIC, ThemeTools.STYLE.APPLE_GLASS, ThemeTools.STYLE.CYBER,
            ThemeTools.STYLE.SORA_CLOUD, ThemeTools.STYLE.P5, ThemeTools.STYLE.DEEP_SPACE, ThemeTools.STYLE.SUMI)
        val labels = styles.map { getString(it.mainDisplayName()) }.toTypedArray()
        MaterialAlertDialogBuilder(this).setTitle(R.string.main_drawer_menu_theme_style)
            .setSingleChoiceItems(labels, styles.indexOf(ThemeTools.getThemeStyle(this)).coerceAtLeast(0)) { dialog, index ->
                ThemeTools.setThemeStyle(this, styles[index])
                WidgetUtils.sendRefreshToAll(this)
                Toast.makeText(this, getString(R.string.theme_style_changed, labels[index]), Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }.show()
    }

    companion object {
        private const val STATE_SELECTED_TAB = "selected_tab"
        private const val STATE_SELECTED_TAB_NAME = "selected_tab_name"
        private const val STATE_CROP_SOURCE = "pending_wallpaper_crop"
        private const val STATE_EVENT_TARGET = "pending_event_target"
    }
}

internal fun ThemeTools.STYLE.mainDisplayName(): Int = when (this) {
    ThemeTools.STYLE.CLASSIC -> R.string.main_style_classic
    ThemeTools.STYLE.APPLE_GLASS -> R.string.main_style_glass
    ThemeTools.STYLE.CYBER -> R.string.main_style_cyber
    ThemeTools.STYLE.SORA_CLOUD -> R.string.main_style_sora
    ThemeTools.STYLE.P5 -> R.string.main_style_persona
    ThemeTools.STYLE.DEEP_SPACE -> R.string.main_style_deep_space
    ThemeTools.STYLE.SUMI -> R.string.main_style_sumi
}

/** Keep the reflective JVM entry point and CornerBasedShape contract used by existing callers. */
internal fun Modifier.liquidGlassSurface(
    backdropHandle: LiquidGlassBackdropHandle,
    shape: CornerBasedShape,
    blurRadius: Float,
    refractionHeight: Float,
    refractionAmount: Float,
): Modifier = mainLiquidGlassSurface(backdropHandle, shape, blurRadius, refractionHeight, refractionAmount)
