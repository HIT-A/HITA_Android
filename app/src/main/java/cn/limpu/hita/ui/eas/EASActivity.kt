package cn.limpu.hita.ui.eas

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.viewbinding.ViewBinding
import com.limpu.component.data.DataState
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.ui.eas.login.PopUpLoginEAS
import cn.limpu.hita.ui.eas.login.ShenzhenWebAutoLogin
import cn.limpu.hita.ui.eas.login.WebViewLoginActivity
import cn.limpu.hita.utils.ActivityUtils
import cn.limpu.hita.utils.LogUtils
import cn.limpu.hita.ui.base.HiltBaseActivity
import javax.inject.Inject

import androidx.activity.viewModels
import dagger.hilt.android.AndroidEntryPoint
import androidx.lifecycle.Lifecycle

abstract class EASActivity<T : EASViewModel, V : ViewBinding> : HiltBaseActivity<V>() {

    companion object {
        private const val REQUEST_CODE_SILENT_RELOGIN = 10001
        private const val REQUEST_CODE_DIRECT_WEB_LOGIN = 10002
        private const val QUERY_LOGIN_TAG = "eas.queryLogin"
        private const val STATE_WAITING_FOR_WEB_LOGIN = "eas.waitingForWebLogin"
        private const val STATE_SILENT_LOGIN_ATTEMPTED = "eas.silentLoginAttempted"
    }

    @Inject
    lateinit var easRepository: EASRepository

    protected abstract val viewModel: T
    private val sessionRecovery = EasSessionRecoveryState()
    private var waitingForWebLogin = false
    private var returningFromWebLogin = false
    private val verifyingWebSession get() = viewModel.verifyingWebSession
    private var silentLoginAttempted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        waitingForWebLogin = savedInstanceState?.getBoolean(STATE_WAITING_FOR_WEB_LOGIN) == true
        silentLoginAttempted = savedInstanceState?.getBoolean(STATE_SILENT_LOGIN_ATTEMPTED) == true
        super.onCreate(savedInstanceState)
        (supportFragmentManager.findFragmentByTag(QUERY_LOGIN_TAG) as? PopUpLoginEAS)?.let {
            bindQueryLogin(it)
        }
        observePendingWebSession()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_WAITING_FOR_WEB_LOGIN, waitingForWebLogin)
        outState.putBoolean(STATE_SILENT_LOGIN_ATTEMPTED, silentLoginAttempted)
    }

    // Only screens backed by both Shenzhen services may offer the app/API login.
    protected open val supportsShenzhenApiLogin: Boolean = false
    private var queryLogin: PopUpLoginEAS? = null

    protected open fun shouldRefreshOnStart(): Boolean = true

    protected open fun shouldCheckLoginOnStart(): Boolean = false

    /** Most academic pages need Web access for recovery; score queries can use the API alone. */
    protected open val autoLaunchWebLoginForSessionRecovery: Boolean = true

    override fun onStart() {
        val recoveringOnEntry = sessionRecovery.isRecovering || verifyingWebSession || returningFromWebLogin
        returningFromWebLogin = false
        super.onStart()
        // The login result owns the retry when returning from the authentication WebView.
        if (recoveringOnEntry || sessionRecovery.isRecovering ||
            waitingForWebLogin || verifyingWebSession || queryLogin != null
        ) return
        if (shouldRefreshOnStart()) {
            refresh()
        }
        if (shouldCheckLoginOnStart()) {
            viewModel.startLoginCheck()
        }
    }

    abstract fun refresh()

    open fun onLoginCheckSuccess(retry: Boolean) {
        refresh()
    }

    open fun onLoginCheckFailed() {}

    protected open fun onWebSessionRestored() = refresh()

    protected fun handleSessionExpired(retryAction: () -> Boolean): Boolean {
        if (!sessionRecovery.begin(retryAction)) return false
        easRepository.markSessionExpired()
        val tokenCampus = easRepository.getEasToken().campus

        ActivityUtils.showEasVerifyWindow<Activity>(
            this,
            easRepository,
            directTo = null,
            autoLaunchWebLogin = autoLaunchWebLoginForSessionRecovery &&
                !(supportsShenzhenApiLogin && tokenCampus == EASToken.Campus.SHENZHEN),
            preferredCampus = tokenCampus,
            onResponseListener = object : PopUpLoginEAS.OnResponseListener {
                override fun onSuccess(window: PopUpLoginEAS) {
                    window.dismiss()
                    sessionRecovery.loginSucceeded()
                }

                override fun onFailed(window: PopUpLoginEAS) {
                    sessionRecovery.cancel()
                }

                /**
                 * 用户主动"稍后"/下滑/返回：既不算失败也不消耗重试预算，
                 * 状态必须回滚，否则本页后续再也不会弹出过期提示（只能退出登录或重启应用）。
                 */
                override fun onCancelled(window: PopUpLoginEAS) {
                    LogUtils.d("session expired sheet dismissed by user; keep page usable")
                    sessionRecovery.cancel()
                }
            }
        )
        return true
    }

    protected fun resetSessionRetryState() {
        sessionRecovery.querySucceeded()
    }

    protected fun recoverAcademicSession(state: DataState<*>) {
        if (!state.requiresAcademicLogin()) return
        easRepository.markSessionExpired()
        // Shenzhen API requests own their renewal. An expired API must not start a portal challenge.
        if (supportsShenzhenApiLogin && easRepository.getEasToken().campus == EASToken.Campus.SHENZHEN) return
        if (silentLoginAttempted || waitingForWebLogin || verifyingWebSession ||
            easRepository.cacheOwnerKey() == null ||
            !getSharedPreferences("user_agreement", MODE_PRIVATE).getBoolean("accepted", false)
        ) return

        // A silent attempt can restore an existing session. Interactive verification stays
        // on the explicit relogin path, so cancelling never opens a second login window.
        silentLoginAttempted = true
        val token = easRepository.getEasToken()
        launchDirectWebLogin(token.campus, token.stutype, silent = true)
    }

    /**
     * 直接打开教务网页登录，不经过账号/校区选择弹窗。
     *
     * 依赖 Web 会话的页面（可选课程、成绩分析、培养方案、课表导入）只需要"连上 Web 教务"，
     * 弹一个让用户再选一次校区的 BottomSheet 纯属多余。校区与学历取自已登录身份，
     * 登录成功后再把 cookie 交给 `PopUpLoginEAS.startCookieLogin` 同一套落库逻辑。
     */
    protected fun launchDirectWebLogin(
        campus: EASToken.Campus,
        studentType: EASToken.TYPE,
        silent: Boolean = false,
    ) {
        if (waitingForWebLogin || verifyingWebSession || sessionRecovery.isRecovering) return
        // A manual login also spends the silent attempt. Cancel must never open a second WebView.
        silentLoginAttempted = true
        waitingForWebLogin = true
        val intent = Intent(this, WebViewLoginActivity::class.java).apply {
            putExtra(WebViewLoginActivity.EXTRA_SILENT_MODE, silent)
            putExtra(WebViewLoginActivity.EXTRA_CAMPUS, campus.name)
            putExtra(
                WebViewLoginActivity.EXTRA_STUDENT_TYPE,
                if (studentType == EASToken.TYPE.GRAD) ShenzhenWebAutoLogin.POSTGRAD
                else ShenzhenWebAutoLogin.UNDERGRAD
            )
        }
        startActivityForResult(intent, REQUEST_CODE_DIRECT_WEB_LOGIN)
    }

    /** Explicit retry on a dual-source page. Cancelling does not invalidate a usable session. */
    protected fun launchQueryLogin() {
        if (!supportsShenzhenApiLogin || easRepository.getEasToken().campus != EASToken.Campus.SHENZHEN) {
            launchCurrentWebLogin()
            return
        }
        if (queryLogin != null || waitingForWebLogin || verifyingWebSession ||
            sessionRecovery.isRecovering || supportFragmentManager.isStateSaved
        ) return
        val sheet = PopUpLoginEAS()
        bindQueryLogin(sheet)
        sheet.show(supportFragmentManager, QUERY_LOGIN_TAG)
    }

    private fun bindQueryLogin(sheet: PopUpLoginEAS) {
        queryLogin = sheet
        sheet.preferredCampus = EASToken.Campus.SHENZHEN
        sheet.autoLaunchWebLogin = false
        sheet.onResponseListener = object : PopUpLoginEAS.OnResponseListener {
            override fun onSuccess(window: PopUpLoginEAS) {
                if (queryLogin !== window) return
                queryLogin = null
                window.dismissAllowingStateLoss()
                // Same completion as ActivityUtils.showEasVerifyWindow. Never replace a local table.
                easRepository.onEasReloginSuccess()
                onWebSessionRestored()
            }

            override fun onFailed(window: PopUpLoginEAS) {
                // Leave the retry action available after a rejected login.
                if (queryLogin === window) queryLogin = null
                window.dismissAllowingStateLoss()
            }

            override fun onCancelled(window: PopUpLoginEAS) {
                if (queryLogin === window) queryLogin = null
            }
        }
    }

    protected fun launchCurrentWebLogin() {
        val token = easRepository.getEasToken()
        launchDirectWebLogin(token.campus, token.stutype)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == REQUEST_CODE_SILENT_RELOGIN) {
            LogUtils.d("silentReloginResult: resultCode=$resultCode")
            if (resultCode == Activity.RESULT_OK) {
                sessionRecovery.loginSucceeded()
            } else {
                sessionRecovery.cancel()
            }
        }

        if (requestCode == REQUEST_CODE_DIRECT_WEB_LOGIN) {
            waitingForWebLogin = false
            // A result can arrive before onStart. Only a verified session should retry the query.
            returningFromWebLogin = !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (resultCode != Activity.RESULT_OK || data == null) return
            if (verifyingWebSession) return
            val cookiesJson = data.getStringExtra("cookies") ?: return
            val campusName = data.getStringExtra(WebViewLoginActivity.EXTRA_CAMPUS)
            val campus = runCatching { EASToken.Campus.valueOf(campusName.orEmpty()) }.getOrNull()
                ?: return
            val studentType = if (
                data.getStringExtra(WebViewLoginActivity.EXTRA_STUDENT_TYPE) ==
                ShenzhenWebAutoLogin.POSTGRAD
            ) EASToken.TYPE.GRAD else EASToken.TYPE.UNDERGRAD
            viewModel.verifyWebSession {
                easRepository.loginWithWebSession(
                    cookiesJson = cookiesJson,
                    webBaseUrl = data.getStringExtra("web_base_url"),
                    electronicExpToken = data.getStringExtra("electronic_exp_token"),
                    campus = campus,
                    studentType = studentType,
                )
            }
        }
    }

    private fun observePendingWebSession() {
        viewModel.observeWebSession(this) { state ->
            if (state.state == DataState.STATE.SUCCESS && state.data == true) {
                easRepository.clearSessionExpired()
                onWebSessionRestored()
            } else {
                LogUtils.w("direct web login failed: state=${state.state}")
            }
        }
    }

    override fun initViews() {
        viewModel.loginCheckResult.observe(this) {
            if (it.state == DataState.STATE.SUCCESS) {
                if (it.data == true) {
                    onLoginCheckSuccess(false)
                } else {
                    easRepository.markSessionExpired()
                    ActivityUtils.showEasVerifyWindow<Activity>(
                        getThis(),
                        easRepository,
                        lock = true,
                        onResponseListener = object :
                            PopUpLoginEAS.OnResponseListener {
                            override fun onSuccess(window: PopUpLoginEAS) {
                                window.dismiss()
                                onLoginCheckSuccess(true)
                            }

                            override fun onFailed(window: PopUpLoginEAS) {
                                onLoginCheckFailed()
                            }

                            // lock=true 时没有"稍后"，取消会连同宿主页面一起关闭，无需额外处理。
                            override fun onCancelled(window: PopUpLoginEAS) = Unit
                        })
                }

            }
        }
    }

}
