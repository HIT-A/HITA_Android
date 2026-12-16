package cn.limpu.hita.ui.eas.login

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.viewModels
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.limpu.component.data.DataState
import cn.limpu.hita.R
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.source.preference.EasCredentialStore
import cn.limpu.hita.ui.about.UserAgreementDialog
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaPasswordField
import cn.limpu.hita.ui.design.HitaTheme
import cn.limpu.hita.utils.ImageUtils
import cn.limpu.hita.utils.LogUtils
import dagger.hilt.android.AndroidEntryPoint
import org.json.JSONObject
import javax.inject.Inject

@AndroidEntryPoint
class PopUpLoginEAS : BottomSheetDialogFragment() {

    @Inject lateinit var easCredentialStore: EasCredentialStore

    var lock = false
    var autoLaunchWebLogin = false
    var preferredCampus: EASToken.Campus? = null
    var onResponseListener: OnResponseListener? = null
    private var pendingWebViewCampus: EASToken.Campus? = null
    private var autoLaunchTriggered = false
    private var silentWebLoginTried = false
    private var pendingNonSilentCampus by mutableStateOf<EASToken.Campus?>(null)
    private var loginInProgress by mutableStateOf(false)
    private var selectedStudentType by mutableStateOf(EASToken.TYPE.UNDERGRAD)

    /** 是否已经把结果（成功/失败）交给宿主；未交付就关闭视为"稍后"。 */
    private var resultDelivered = false

    private val viewModel: LoginEASViewModel by viewModels()

    private fun isUserAgreementAccepted(): Boolean {
        return requireContext().getSharedPreferences("user_agreement", Context.MODE_PRIVATE)
            .getBoolean("accepted", false)
    }

    private fun markUserAgreementAccepted() {
        requireContext().getSharedPreferences("user_agreement", Context.MODE_PRIVATE)
            .edit().putBoolean("accepted", true).apply()
    }

    interface OnResponseListener {
        fun onSuccess(window: PopUpLoginEAS)
        fun onFailed(window: PopUpLoginEAS)

        /**
         * 用户主动关闭（点"稍后"、下滑、返回键）。
         *
         * 与 [onFailed] 区分：登录失败说明这次授权尝试已作废，宿主要清掉待重放的动作；
         * 而"稍后"只是用户暂缓，宿主必须回滚"正在重登"的状态，否则该页之后再也弹不出
         * 过期提示，只能退出登录或大退应用才能恢复。
         */
        fun onCancelled(window: PopUpLoginEAS) {}
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("selected_student_type", selectedStudentType.name)
        outState.putString("pending_web_campus", pendingWebViewCampus?.name)
        outState.putBoolean("auto_web_triggered", autoLaunchTriggered)
        outState.putBoolean("silent_web_tried", silentWebLoginTried)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            selectedStudentType = savedInstanceState?.getString("selected_student_type")
                ?.let { runCatching { EASToken.TYPE.valueOf(it) }.getOrNull() }
                ?: viewModel.easRepo.getEasToken().stutype
            if (savedInstanceState != null) {
                autoLaunchTriggered = savedInstanceState.getBoolean("auto_web_triggered")
                silentWebLoginTried = savedInstanceState.getBoolean("silent_web_tried")
            }
            if (pendingWebViewCampus == null) {
                pendingWebViewCampus = savedInstanceState?.getString("pending_web_campus")
                    ?.let { runCatching { EASToken.Campus.valueOf(it) }.getOrNull() }
            }
            setContent {
                HitaComposeTheme() {
                    val loginResult by viewModel.loginResultLiveData.observeAsState()
                    val loginCheckResult by viewModel.loginCheckResult.observeAsState()

                    val webViewLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.StartActivityForResult()
                    ) { result ->
                        handleWebViewResult(result.resultCode, result.data)
                    }

                    LaunchedEffect(pendingNonSilentCampus) {
                        val campus = pendingNonSilentCampus ?: return@LaunchedEffect
                        pendingNonSilentCampus = null
                        launchCampusWebLogin(campus, silentMode = false, webViewLauncher)
                    }

                    LoginEASScreen(
                        viewModel = viewModel,
                        credentialStore = easCredentialStore,
                        loginResult = loginResult,
                        loginCheckResult = loginCheckResult,
                        isLoading = loginInProgress,
                        onLoadingChange = { loginInProgress = it },
                        isAgreementAccepted = isUserAgreementAccepted(),
                        onMarkAgreementAccepted = { markUserAgreementAccepted() },
                        initialCampus = preferredCampus ?: viewModel.easRepo.getEasToken().campus,
                        studentType = selectedStudentType,
                        onStudentTypeChange = { selectedStudentType = it },
                        onLogin = { campus, username, password ->
                            performLogin(campus, username, password, webViewLauncher)
                        },
                        onWebLogin = { campus ->
                            launchCampusWebLogin(campus, silentMode = false, webViewLauncher)
                        },
                        onAutoLaunch = { campus ->
                            if (!autoLaunchTriggered && pendingWebViewCampus == null && autoLaunchWebLogin &&
                                campus in setOf(
                                    EASToken.Campus.BENBU,
                                    EASToken.Campus.WEIHAI,
                                    EASToken.Campus.SHENZHEN
                                ) && isUserAgreementAccepted()
                            ) {
                                autoLaunchTriggered = true
                                silentWebLoginTried = true
                                LogUtils.d("auto launch silent web login for session recovery campus=$campus")
                                launchCampusWebLogin(campus, silentMode = true, webViewLauncher)
                            }
                        },
                        onSuccess = {
                            deliverSuccess()
                        },
                        onFailed = {
                            deliverFailure()
                        },
                        allowLater = !lock,
                        onLater = { dismissAllowingStateLoss() },
                        onShowAgreement = { pageIndex ->
                            UserAgreementDialog().apply {
                                setShowActionButtons(false)
                                initialPage = pageIndex
                            }.show(childFragmentManager, "user_agreement_view")
                        }
                    )
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        loginInProgress = pendingWebViewCampus != null || viewModel.verifyingWebSession
        observePendingWebSession()
    }

    private fun performLogin(
        campus: EASToken.Campus,
        username: String,
        password: String,
        launcher: androidx.activity.result.ActivityResultLauncher<Intent>
    ) {
        when (campus) {
            EASToken.Campus.SHENZHEN -> viewModel.startLogin(username, password, campus)
            EASToken.Campus.BENBU, EASToken.Campus.WEIHAI -> {
                launchCampusWebLogin(campus, silentMode = false, launcher)
            }
        }
    }

    private fun launchCampusWebLogin(
        campus: EASToken.Campus,
        silentMode: Boolean,
        launcher: androidx.activity.result.ActivityResultLauncher<Intent>
    ) {
        if (pendingWebViewCampus != null || viewModel.verifyingWebSession) return
        pendingWebViewCampus = campus
        loginInProgress = true
        launcher.launch(
            Intent(requireContext(), WebViewLoginActivity::class.java).apply {
                putExtra(WebViewLoginActivity.EXTRA_SILENT_MODE, silentMode)
                putExtra(WebViewLoginActivity.EXTRA_CAMPUS, campus.name)
                putExtra(
                    WebViewLoginActivity.EXTRA_STUDENT_TYPE,
                    if (selectedStudentType == EASToken.TYPE.GRAD) "2" else "1"
                )
            }
        )
    }

    private fun handleWebViewResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK) {
            loginInProgress = false
            val campus = pendingWebViewCampus
            pendingWebViewCampus = null
            if (autoLaunchWebLogin && silentWebLoginTried && campus in setOf(
                    EASToken.Campus.BENBU,
                    EASToken.Campus.WEIHAI,
                    EASToken.Campus.SHENZHEN
                )
            ) {
                LogUtils.i("silent session recovery needs interaction; opening visible login")
                silentWebLoginTried = false
                pendingNonSilentCampus = campus
            } else {
                LogUtils.e("WebView login FAILED")
                deliverFailure()
                // 非自动登录时宿主（如“更多”页）的 onFailed 通常为空实现，
                // 若只回调不消失，BottomSheet 会一直盖在原页面上，用户以为
                // 登录后“回不到更多界面”。这里兜底关闭弹窗。
                dismissAllowingStateLoss()
            }
            return
        }

        val cookiesJson = data?.getStringExtra("cookies")
        val campus = pendingWebViewCampus
        LogUtils.i("WebView returned RESULT_OK, campus=$campus")

        pendingWebViewCampus = null
        silentWebLoginTried = false

        if (cookiesJson != null && campus != null) {
            if (data.getStringExtra(WebViewLoginActivity.EXTRA_STUDENT_TYPE) !=
                if (selectedStudentType == EASToken.TYPE.GRAD) "2" else "1") {
                loginInProgress = false
                deliverFailure()
                return
            }
            try {
                val cookiesJsonObj = JSONObject(cookiesJson)
                val cookiesMap = HashMap<String, String>()
                val keys = cookiesJsonObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    cookiesMap[key] = cookiesJsonObj.getString(key)
                }

                val electronicExpToken = data.getStringExtra("electronic_exp_token")
                val webBaseUrl = data.getStringExtra("web_base_url")
                startCookieLogin(campus, cookiesMap, electronicExpToken, webBaseUrl)
            } catch (e: Exception) {
                loginInProgress = false
                LogUtils.e("Failed to parse cookies: ${e.message}")
                deliverFailure()
                dismissAllowingStateLoss()
            }
        } else {
            loginInProgress = false
            deliverFailure()
            dismissAllowingStateLoss()
        }
    }

    private fun startCookieLogin(
        campus: EASToken.Campus,
        cookiesMap: HashMap<String, String>,
        electronicExpToken: String?,
        webBaseUrl: String?,
    ) {
        val cookiesJson = JSONObject(cookiesMap as Map<*, *>).toString()
        val studentType = selectedStudentType
        viewModel.verifyWebSession {
            viewModel.easRepo.loginWithWebSession(
                cookiesJson, webBaseUrl, electronicExpToken, campus, studentType,
            )
        }
    }

    private fun observePendingWebSession() {
        viewModel.observeWebSession(viewLifecycleOwner) { state ->
            loginInProgress = false
            if (state.state == DataState.STATE.SUCCESS && state.data == true) {
                deliverSuccess()
                // 重建后的 Fragment 可能已没有原宿主的回调。
                if (onResponseListener == null) {
                    viewModel.easRepo.onEasReloginSuccess()
                    dismissAllowingStateLoss()
                }
            } else {
                LogUtils.e("WebView cookie login failed: state=${state.state}")
                Toast.makeText(requireContext(), state.message ?: "登录验证失败", Toast.LENGTH_SHORT).show()
                deliverFailure()
                dismissAllowingStateLoss()
            }
        }
    }

    private fun deliverSuccess() {
        resultDelivered = true
        onResponseListener?.onSuccess(this)
    }

    private fun deliverFailure() {
        resultDelivered = true
        onResponseListener?.onFailed(this)
    }

    /**
     * 未交付结果就关闭弹窗（点"稍后"、下滑、返回）统一按"稍后"回调宿主，
     * 让宿主回滚"正在重登"的状态；否则页面后续再也弹不出过期提示。
     */
    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        if (!resultDelivered && activity?.isChangingConfigurations != true) {
            LogUtils.d("session expired sheet dismissed without result; treat as postpone")
            onResponseListener?.onCancelled(this)
        }
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        if (lock) {
            if (context is Activity) {
                (context as Activity).finish()
            }
        }
    }
}

@Composable
private fun LoginEASScreen(
    viewModel: LoginEASViewModel,
    credentialStore: EasCredentialStore,
    loginResult: DataState<Boolean>?,
    loginCheckResult: DataState<Boolean>?,
    isLoading: Boolean,
    onLoadingChange: (Boolean) -> Unit,
    isAgreementAccepted: Boolean,
    onMarkAgreementAccepted: () -> Unit,
    initialCampus: EASToken.Campus,
    studentType: EASToken.TYPE,
    onStudentTypeChange: (EASToken.TYPE) -> Unit,
    onLogin: (EASToken.Campus, String, String) -> Unit,
    onWebLogin: (EASToken.Campus) -> Unit,
    onAutoLaunch: (EASToken.Campus) -> Unit,
    onSuccess: () -> Unit,
    onFailed: () -> Unit,
    allowLater: Boolean,
    onLater: () -> Unit,
    onShowAgreement: (Int) -> Unit
) {
    val tokens = HitaTheme.tokens
    val view = LocalView.current
    var selectedCampus by remember { mutableStateOf(initialCampus) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var agreementChecked by remember { mutableStateOf(isAgreementAccepted) }
    var lastHandledLoginResult by remember { mutableStateOf<DataState<Boolean>?>(null) }
    var lastHandledCheckResult by remember { mutableStateOf<DataState<Boolean>?>(null) }

    LaunchedEffect(Unit) {
        onAutoLaunch(initialCampus)
    }

    LaunchedEffect(selectedCampus) {
        val savedCredential = runCatching { credentialStore.get(selectedCampus) }.getOrNull()
        username = savedCredential?.username.orEmpty()
        password = savedCredential?.password.orEmpty()
    }

    LaunchedEffect(loginResult) {
        val result = loginResult ?: return@LaunchedEffect
        if (result === lastHandledLoginResult) return@LaunchedEffect
        lastHandledLoginResult = result
        onLoadingChange(false)
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        if (result.state == DataState.STATE.SUCCESS && result.data == true) {
            onSuccess()
        } else {
            Toast.makeText(
                view.context,
                result.message ?: view.context.getString(R.string.hint_eas_login),
                Toast.LENGTH_SHORT
            ).show()
            onFailed()
        }
    }

    LaunchedEffect(loginCheckResult) {
        val result = loginCheckResult ?: return@LaunchedEffect
        if (result === lastHandledCheckResult) return@LaunchedEffect
        lastHandledCheckResult = result
        onLoadingChange(false)
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        if (result.state == DataState.STATE.SUCCESS && result.data == true) {
            onSuccess()
        } else {
            Toast.makeText(
                view.context,
                result.message ?: "登录验证失败",
                Toast.LENGTH_SHORT
            ).show()
            onFailed()
        }
    }

    val isFormValid = when (selectedCampus) {
        EASToken.Campus.SHENZHEN -> username.isNotBlank() && password.isNotBlank()
        EASToken.Campus.BENBU, EASToken.Campus.WEIHAI -> true
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(tokens.spacing.lg)
    ) {
        // Title row with login button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.eas_verify_title),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.hint_eas_login),
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Button(
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    if (!agreementChecked && !isAgreementAccepted) {
                        Toast.makeText(
                            view.context,
                            R.string.user_agreement_required,
                            Toast.LENGTH_SHORT
                        ).show()
                        return@Button
                    }
                    onMarkAgreementAccepted()
                    onLoadingChange(true)
                    onLogin(selectedCampus, username, password)
                },
                enabled = isFormValid && !isLoading,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier
                    .height(36.dp)
                    .padding(start = tokens.spacing.sm)
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(
                        text = if (selectedCampus == EASToken.Campus.SHENZHEN) {
                            stringResource(R.string.eas_login_app_api)
                        } else {
                            stringResource(R.string.eas_login_web)
                        },
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        }

        // Campus selection
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = tokens.spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(
                EASToken.Campus.SHENZHEN to stringResource(R.string.eas_campus_shenzhen),
                EASToken.Campus.BENBU to stringResource(R.string.eas_campus_benbu),
                EASToken.Campus.WEIHAI to stringResource(R.string.eas_campus_weihai)
            ).forEachIndexed { index, (campus, label) ->
                if (index > 0) Spacer(modifier = Modifier.width(tokens.spacing.md))
                RadioButton(
                    selected = selectedCampus == campus,
                    onClick = { selectedCampus = campus },
                    colors = RadioButtonDefaults.colors(
                        selectedColor = MaterialTheme.colorScheme.primary
                    )
                )
                Text(
                    text = label,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(start = tokens.spacing.xs)
                )
            }
        }
        if (selectedCampus == EASToken.Campus.WEIHAI) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                listOf(
                    EASToken.TYPE.UNDERGRAD to R.string.eas_student_type_undergraduate,
                    EASToken.TYPE.GRAD to R.string.eas_student_type_graduate,
                ).forEach { (type, label) ->
                    RadioButton(
                        selected = studentType == type,
                        onClick = { if (!isLoading) onStudentTypeChange(type) },
                        enabled = !isLoading,
                    )
                    Text(
                        text = stringResource(label),
                        fontSize = 14.sp,
                        // 与上面的校区标签同一口径显式取色。此处历史上没写 color，靠
                        // LocalContentColor 的默认值（纯黑）落到界面上——暗色主题下就是
                        // 黑字压深背景，用户看到「本科生/研究生」几乎看不见。
                        // 主题根已统一绑定 LocalContentColor，这里再显式声明一次，
                        // 让该行的可读性不依赖任何外层容器的隐式行为。
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        // Username/password (only for Shenzhen)
        if (selectedCampus == EASToken.Campus.SHENZHEN) {
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = tokens.spacing.xs),
                label = { Text(stringResource(R.string.hint_eas_username)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Next
                )
            )
            HitaPasswordField(
                value = password,
                onValueChange = { password = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = tokens.spacing.xs),
                label = { Text(stringResource(R.string.hint_eas_password)) },
                imeAction = ImeAction.Done,
            )
            OutlinedButton(
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    if (!agreementChecked && !isAgreementAccepted) {
                        Toast.makeText(
                            view.context,
                            R.string.user_agreement_required,
                            Toast.LENGTH_SHORT
                        ).show()
                        return@OutlinedButton
                    }
                    onMarkAgreementAccepted()
                    onWebLogin(EASToken.Campus.SHENZHEN)
                },
                enabled = !isLoading,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = tokens.spacing.sm)
            ) {
                Text(stringResource(R.string.eas_login_shenzhen_web))
            }
            Text(
                text = stringResource(R.string.eas_login_shenzhen_web_hint),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = tokens.spacing.xs)
            )
        }

        // Agreement
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = tokens.spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = agreementChecked,
                onCheckedChange = {
                    agreementChecked = it
                    if (it) onMarkAgreementAccepted()
                },
                colors = CheckboxDefaults.colors(
                    checkedColor = MaterialTheme.colorScheme.primary
                )
            )
            val textColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
            AndroidView(
                factory = { context ->
                    TextView(context).apply {
                        text = createAgreementSpannable(context, onShowAgreement)
                        movementMethod = LinkMovementMethod.getInstance()
                        setTextColor(textColor)
                        textSize = 12f
                    }
                },
                modifier = Modifier.padding(start = tokens.spacing.xs)
            )
        }

        // 「稍后」：显式的暂缓入口，避免用户只能靠下滑关闭而不知道会发生什么
        if (allowLater) {
            TextButton(
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    onLater()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = tokens.spacing.xs)
            ) {
                Text(
                    text = stringResource(R.string.eas_relogin_later),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun createAgreementSpannable(
    context: Context,
    onShowAgreement: (Int) -> Unit
): android.text.SpannableString {
    val hint = context.getString(R.string.user_agreement_hint)
    val span = android.text.SpannableString(hint)
    val uaStart = hint.indexOf("《")
    val uaEnd = hint.indexOf("》") + 1
    val ppStart = hint.indexOf("《", uaEnd)
    val ppEnd = hint.indexOf("》", ppStart) + 1

    if (uaStart >= 0 && uaEnd > uaStart) {
        span.setSpan(object : android.text.style.ClickableSpan() {
            override fun onClick(widget: View) {
                onShowAgreement(0)
            }
        }, uaStart, uaEnd, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    if (ppStart >= 0 && ppEnd > ppStart) {
        span.setSpan(object : android.text.style.ClickableSpan() {
            override fun onClick(widget: View) {
                onShowAgreement(1)
            }
        }, ppStart, ppEnd, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return span
}
