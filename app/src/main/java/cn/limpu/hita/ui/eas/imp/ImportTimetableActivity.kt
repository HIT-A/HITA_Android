package cn.limpu.hita.ui.eas.imp

import android.content.Intent
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.widget.EditText
import android.widget.Toast
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.appcompat.app.AlertDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limpu.component.data.DataState
import cn.limpu.hita.R
import cn.limpu.hita.data.analytics.UsageAnalyticsClient
import cn.limpu.hita.data.analytics.UsageAnalyticsDimensions
import cn.limpu.hita.data.analytics.UsageAnalyticsEvent
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.canImportOpenLab
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.data.repository.SnapshotRetention
import cn.limpu.hita.data.repository.TimetableSnapshotKind
import cn.limpu.hita.data.repository.TimetableVersionSnapshot
import cn.limpu.hita.ui.base.ComposeViewBinding
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaTheme
import cn.limpu.hita.ui.eas.EASActivity
import cn.limpu.hita.ui.eas.login.PopUpLoginEAS
import cn.limpu.hita.ui.widgets.PopUpCalendarPicker
import cn.limpu.hita.ui.widgets.PopUpTimePeriodPicker
import cn.limpu.hita.ui.widgets.WidgetUtils
import cn.limpu.hita.utils.ActivityUtils
import cn.limpu.hita.utils.TermNameFormatter
import cn.limpu.hita.utils.TextTools
import com.limpu.style.widgets.PopUpCheckableList
import dagger.hilt.android.AndroidEntryPoint
import java.text.DateFormat
import java.util.Date

private data class ImportAccessProblem(val message: String, val canRetry: Boolean = false)

@AndroidEntryPoint
class ImportTimetableActivity :
    EASActivity<ImportTimetableViewModel, ComposeViewBinding>() {

    override val supportsShenzhenApiLogin = true
    override val viewModel: ImportTimetableViewModel by viewModels()

    override fun shouldRefreshOnStart(): Boolean = false
    // 深圳的学期查询本身就是登录校验，不能再并发发起第二轮验证。
    override fun shouldCheckLoginOnStart(): Boolean {
        val token = easRepository.getEasToken()
        return token.campus != EASToken.Campus.SHENZHEN || (!token.isLogin() && !autoImportPending)
    }

    private var autoImportPending: Boolean = false
    private var autoImportTriggered: Boolean = false
    private var accessProblem by mutableStateOf<ImportAccessProblem?>(null)
    private var termQueryInFlight: Boolean = false
    private var calibrationPromptTermCode: String? = null
    private var openTermPickerWhenLoaded: Boolean = false
    private var isRefreshing by mutableStateOf(false)
    private var importEnabled by mutableStateOf(false)
    private var importing by mutableStateOf(false)
    private var importSuccess: Boolean? by mutableStateOf(null)
    private var snapshots: List<TimetableVersionSnapshot> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    override fun initViewBinding(): ComposeViewBinding {
        return ComposeViewBinding(ComposeView(this))
    }

    override fun initViews() {
        super.initViews()
        bindLiveData()
        autoImportPending = intent.getBooleanExtra("autoImport", false)
        refreshLocalUiOnly()
        (binding.root as ComposeView).setContent {
            HitaComposeTheme {
                val token by easRepository.observeEasToken().observeAsState(easRepository.getEasToken())
                ImportTimetableScreen(
                    viewModel = viewModel,
                    isRefreshing = isRefreshing,
                    importEnabled = importEnabled,
                    importing = importing,
                    importSuccess = importSuccess,
                    getDisplayTermName = ::getDisplayTermName,
                    onBack = { onBackPressedDispatcher.onBackPressed() },
                    onRefresh = {
                        ensureLoggedInForImport {
                            refresh()
                        }
                    },
                    accessProblem = accessProblem,
                    onRelogin = { launchQueryLogin() },
                    onWebLogin = { launchCurrentWebLogin() },
                    onShowSnapshots = { showSnapshotHistory() },
                    onPickTerm = { pickTerm() },
                    onImportOpenLab = if (token.canImportOpenLab()) {
                        {
                            startActivity(Intent(this, OpenLabImportActivity::class.java)
                                .putExtra(OpenLabImportActivity.EXTRA_FROM_TIMETABLE_IMPORT, true))
                        }
                    } else null,
                    onImport = {
                        ensureLoggedInForImport {
                            if (
                                viewModel.isBenbuTerm() &&
                                viewModel.benbuCalibrationConfirmedLiveData.value != true
                            ) {
                                showBenbuCalibrationPrompt(force = true)
                                return@ensureLoggedInForImport
                            }
                            confirmForceReplaceImport()
                        }
                    },
                    onPickDate = { pickStartDate() },
                    onShiftWeek = { viewModel.shiftStartDateByWeek(it) },
                    onEditPeriod = { period, position -> editTimePeriod(period, position) }
                )
            }
        }
        if (easRepository.getEasToken().isLogin()) {
            refresh()
        } else if (autoImportPending) {
            ensureLoggedInForImport {
                refresh()
            }
        }
    }

    override fun refresh() {
        accessProblem = null
        importEnabled = false
        importing = false
        importSuccess = null
        isRefreshing = true
        termQueryInFlight = true
        viewModel.startRefreshTerms()
    }

    override fun onWebSessionVerificationFailed() {
        if (!viewModel.hasShenzhenSession()) return
        accessProblem = ImportAccessProblem(getString(R.string.import_shenzhen_web_failed))
        importEnabled = false
        autoImportTriggered = true
    }

    override fun onLoginCheckSuccess(retry: Boolean) {
        refresh()
    }

    private fun refreshLocalUiOnly() {
        importEnabled = false
        importing = false
        importSuccess = null
        isRefreshing = false
        updateBenbuCalibrationVisibility()
    }

    private fun ensureLoggedInForImport(onSuccess: () -> Unit) {
        if (easRepository.getEasToken().isLogin()) {
            onSuccess()
            return
        }
        ActivityUtils.showEasVerifyWindow<android.app.Activity>(
            from = this,
            easRepository = easRepository,
            directTo = null,
            onResponseListener = object : PopUpLoginEAS.OnResponseListener {
                override fun onSuccess(window: PopUpLoginEAS) {
                    window.dismiss()
                    onSuccess()
                }

                override fun onFailed(window: PopUpLoginEAS) = Unit
            }
        )
    }

    private fun bindLiveData() {
        viewModel.selectedTermLiveData.observe(this) {
            it?.let {
                updateBenbuCalibrationVisibility()
                maybeAutoImport()
            }
        }
        viewModel.termsLiveData.observe(this) { data ->
            isRefreshing = false
            if (showShenzhenAccessProblem(data)) {
                termQueryInFlight = false
                openTermPickerWhenLoaded = false
                return@observe
            }
            when (data.state) {
                DataState.STATE.SUCCESS -> {
                    importEnabled = !viewModel.scheduleStructureLiveData.value?.data.isNullOrEmpty()
                    termQueryInFlight = false
                    resetSessionRetryState()
                    val terms = data.data.orEmpty()
                    if (terms.isNotEmpty()) {
                        if (openTermPickerWhenLoaded) {
                            openTermPickerWhenLoaded = false
                            showTermPicker(terms)
                        }
                    }
                }

                DataState.STATE.NOT_LOGGED_IN -> {
                    if (termQueryInFlight) {
                        if (!handleSessionExpired {
                                termQueryInFlight = true
                                isRefreshing = true
                                viewModel.startRefreshTerms()
                                true
                            }) {
                            termQueryInFlight = false
                        }
                    }
                }

                DataState.STATE.NOTHING -> Unit

                else -> {
                    termQueryInFlight = false
                    resetSessionRetryState()
                    openTermPickerWhenLoaded = false
                }
            }
            maybeAutoImport()
        }
        viewModel.startDateLiveData.observe(this) {
            updateBenbuCalibrationVisibility()
            maybeShowBenbuCalibrationPrompt()
            maybeAutoImport()
            recoverImportSessionIfNeeded(it)
        }
        viewModel.benbuCalibrationConfirmedLiveData.observe(this) {
            updateBenbuCalibrationVisibility()
            maybeShowBenbuCalibrationPrompt()
            maybeAutoImport()
        }
        viewModel.scheduleStructureLiveData.observe(this) {
            importEnabled = !it.data.isNullOrEmpty()
            maybeAutoImport()
            recoverImportSessionIfNeeded(it)
        }
        viewModel.importTimetableResultLiveData.observe(this) {
            if (it.state == DataState.STATE.LOADING) {
                importing = true
                importSuccess = false
                return@observe
            }
            if (it.state == DataState.STATE.NOTHING) {
                importing = false
                return@observe
            }
            importing = false
            importSuccess = it.state == DataState.STATE.SUCCESS
            if (showShenzhenAccessProblem(it)) return@observe
            when {
                it.state == DataState.STATE.SUCCESS -> {
                    resetSessionRetryState()
                    val notice = it.message?.takeIf(String::isNotBlank)
                    if (notice == null) {
                        Toast.makeText(this, R.string.import_success, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, getString(R.string.import_with_notice, notice), Toast.LENGTH_LONG).show()
                    }
                }

                it.state == DataState.STATE.NOT_LOGGED_IN -> {
                    if (!handleSessionExpired { retryImportFlow() }) {
                        showImportFailureWithRelogin(it.message)
                    }
                }

                viewModel.hasShenzhenSession() && it.state == DataState.STATE.FETCH_FAILED -> {
                    // 身份校验由上面的分支处理，无法解析数据时不引导用户重复输入密码。
                    resetSessionRetryState()
                    AlertDialog.Builder(this)
                        .setTitle(R.string.import_failed)
                        .setMessage(it.message?.takeIf(String::isNotBlank) ?: getString(R.string.import_incomplete))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }

                else -> {
                    // 失效页特征漏匹配时归类为普通失败：toast 升级为带重登入口的对话框。
                    resetSessionRetryState()
                    showImportFailureWithRelogin(it.message)
                }
            }
            WidgetUtils.sendRefreshToAll(this)
        }
        viewModel.snapshotsLiveData.observe(this) { state ->
            if (state.state == DataState.STATE.SUCCESS) {
                snapshots = state.data.orEmpty()
            }
        }
        viewModel.snapshotActionErrorLiveData.observe(this) { message ->
            if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
        viewModel.restoreSnapshotLiveData.observe(this) { state ->
            when (state.state) {
                DataState.STATE.SUCCESS -> {
                    Toast.makeText(this, "课表版本已恢复", Toast.LENGTH_SHORT).show()
                    WidgetUtils.sendRefreshToAll(this)
                }
                DataState.STATE.FETCH_FAILED -> Toast.makeText(
                    this,
                    state.message ?: "课表版本恢复失败",
                    Toast.LENGTH_LONG
                ).show()
                else -> Unit
            }
        }
    }

    /**
     * 导入失败兜底对话框：会话失效页特征漏匹配（归类为普通失败）时
     * 仍保留一键重登入口，不再只有 toast 后无路可走。
     */
    private fun showImportFailureWithRelogin(message: String?) {
        val msg = message?.trim().orEmpty().ifEmpty { getString(R.string.import_failed) }
        AlertDialog.Builder(this)
            .setTitle(R.string.import_failed)
            .setMessage(msg)
            .setPositiveButton(R.string.eas_relogin_now) { _, _ ->
                // 用户显式点重登是新一轮尝试：重置计数，否则 3 次上限后按钮失效。
                resetSessionRetryState()
                handleSessionExpired { retryImportFlow() }
            }
            .setNegativeButton(R.string.eas_relogin_later, null)
            .show()
    }

    // 学期、日期、作息和导入可能先后失败。只显示一个可操作的提示，不由回调反复打开认证。
    private fun showShenzhenAccessProblem(state: DataState<*>): Boolean {
        if (!viewModel.hasShenzhenSession()) return false
        accessProblem = when (state.state) {
            DataState.STATE.NOT_AVAILABLE -> {
                val token = easRepository.getEasToken()
                val missingRole = !token.accessToken.isNullOrBlank() && token.shenzhenApiRole == null
                val reason = state.message ?: getString(R.string.import_shenzhen_api_unavailable)
                ImportAccessProblem(
                    if (missingRole) getString(R.string.import_shenzhen_missing_role, reason) else reason,
                    canRetry = !missingRole
                )
            }
            DataState.STATE.NOT_LOGGED_IN, DataState.STATE.TOKEN_INVALID ->
                ImportAccessProblem(getString(R.string.import_shenzhen_login_required))
            else -> return false
        }
        importEnabled = false
        autoImportTriggered = true
        return true
    }

    private fun recoverImportSessionIfNeeded(state: DataState<*>) {
        if (showShenzhenAccessProblem(state)) return
        if (state.state != DataState.STATE.NOT_LOGGED_IN &&
            state.state != DataState.STATE.TOKEN_INVALID
        ) {
            return
        }
        handleSessionExpired {
            refresh()
            true
        }
    }

    private fun pickTerm() {
        val terms = viewModel.startGetAllTerms()
        if (terms.isEmpty()) {
            openTermPickerWhenLoaded = true
            ensureLoggedInForImport {
                refresh()
            }
            return
        }
        showTermPicker(terms)
    }

    private fun pickStartDate() {
        viewModel.startDateLiveData.value?.data?.let {
            PopUpCalendarPicker().setInitValue(it.timeInMillis)
                .setOnConfirmListener(object : PopUpCalendarPicker.OnConfirmListener {
                    override fun onConfirm(c: java.util.Calendar) {
                        viewModel.changeStartDate(c)
                    }
                }).show(supportFragmentManager, "pick")
        }
    }

    private fun editTimePeriod(period: TimePeriodInDay, position: Int) {
        PopUpTimePeriodPicker().setInitialValue(period.from, period.to)
            .setDialogTitle(R.string.pick_time_period)
            .setOnDialogConformListener(object : PopUpTimePeriodPicker.OnDialogConformListener {
                override fun onClick(timePeriodInDay: TimePeriodInDay) {
                    viewModel.setStructureData(timePeriodInDay, position)
                }
            }).show(supportFragmentManager, "pick")
    }

    private fun maybeAutoImport() {
        if (!autoImportPending || autoImportTriggered || accessProblem != null) return
        if (viewModel.isBenbuTerm() && viewModel.benbuCalibrationConfirmedLiveData.value != true) return
        if (startImportFlow()) {
            autoImportTriggered = true
        }
    }

    private fun startImportFlow(): Boolean {
        if (viewModel.startImportTimetable()) {
            importing = true
            importSuccess = null
            if (viewModel.isBenbuTerm()) {
                viewModel.saveBenbuCalibration()
            }
            return true
        }
        return false
    }

    private fun retryImportFlow(): Boolean {
        if (viewModel.retryImportTimetable()) {
            importing = true
            importSuccess = null
            return true
        }
        return false
    }

    private fun updateBenbuCalibrationVisibility() = Unit

    private fun maybeShowBenbuCalibrationPrompt() {
        showBenbuCalibrationPrompt(force = false)
    }

    private fun showBenbuCalibrationPrompt(force: Boolean) {
        val term = viewModel.selectedTermLiveData.value ?: return
        val startDate = viewModel.startDateLiveData.value?.data ?: return
        if (!viewModel.isBenbuTerm(term)) return
        if (!force && viewModel.benbuCalibrationConfirmedLiveData.value == true) return
        if (!force && calibrationPromptTermCode == term.getCode()) return
        calibrationPromptTermCode = term.getCode()
        AlertDialog.Builder(this)
            .setTitle(R.string.benbu_start_date_confirm_title)
            .setMessage(
                getString(R.string.benbu_start_date_confirm_message) + "\n\n" +
                    TextTools.getNormalDateText(this, startDate)
            )
            .setPositiveButton(R.string.benbu_start_date_confirm_positive) { _, _ ->
                viewModel.saveBenbuCalibration()
                maybeAutoImport()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showTermPicker(terms: List<TermItem>) {
        val filteredTerms = viewModel.filterTermOptions(terms)
        val names = filteredTerms.map { getDisplayTermName(it) }
        PopUpCheckableList<TermItem>()
            .setListData(names, filteredTerms)
            .setTitle(getString(R.string.pick_import_term))
            .setOnConfirmListener(object : PopUpCheckableList.OnConfirmListener<TermItem> {
                override fun OnConfirm(title: String?, key: TermItem) {
                    viewModel.changeSelectedTerm(key)
                }
            }).show(supportFragmentManager, "terms")
    }

    private fun getDisplayTermName(term: TermItem): String {
        return TermNameFormatter.fullTermName(term)
    }

    /**
     * 手动导入 = 课表源全量替换（[cn.limpu.hita.data.repository.TimetableImportMode.REPLACE]）。
     * 打开应用时自动刷新保留的课程也会被覆盖，替换前必须让用户确认；
     * 刷新前快照仍可在“课表版本记录”中恢复。
     */
    private fun confirmForceReplaceImport() {
        AlertDialog.Builder(this)
            .setTitle(R.string.timetable_import_force_replace_title)
            .setMessage(R.string.timetable_import_force_replace_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.button_confirm) { _, _ ->
                if (startImportFlow()) {
                    (binding.root as ComposeView).performHapticFeedback(
                        HapticFeedbackConstants.CONTEXT_CLICK
                    )
                }
            }
            .show()
    }

    private fun showSnapshotHistory() {
        if (snapshots.isEmpty()) {
            Toast.makeText(this, "当前学期还没有可恢复的课表版本", Toast.LENGTH_SHORT).show()
            return
        }
        val dateFormat = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        val labels = snapshots.map { snapshot ->
            val kind = when (snapshot.kind) {
                TimetableSnapshotKind.BEFORE_REFRESH -> "刷新前"
                TimetableSnapshotKind.IMPORTED -> "教务导入"
                TimetableSnapshotKind.BEFORE_RESTORE -> "恢复前"
                TimetableSnapshotKind.BEFORE_USER_ADOPT -> "用户采纳前"
            }
            val title = snapshot.note.ifBlank { kind }
            "$title · ${dateFormat.format(Date(snapshot.createdAtMillis))}\n" +
                "$kind · ${snapshot.courseCount} 门课程 · ${snapshot.lessonCount} 个课次"
        }
        val listView = android.widget.ListView(this).apply {
            adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = labels.size
                override fun getItem(position: Int) = labels[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup?): android.view.View {
                    val view = convertView ?: android.widget.TextView(this@ImportTimetableActivity).apply {
                        val padH = (20 * resources.displayMetrics.density).toInt()
                        val padV = (14 * resources.displayMetrics.density).toInt()
                        setPadding(padH, padV, padH, padV)
                        setTextAppearance(android.R.style.TextAppearance_Material_Body1)
                    }
                    (view as android.widget.TextView).text = labels[position]
                    return view
                }
            }
            setOnItemClickListener { _, _, position, _ -> confirmRestoreSnapshot(snapshots[position]) }
            setOnItemLongClickListener { _, _, position, _ ->
                showSnapshotActions(snapshots[position])
                true
            }
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.timetable_versions_legacy)
            .setView(listView)
            .setMessage("点击版本恢复；长按可改备注或删除")
            .setNeutralButton("保留上限") { _, _ -> chooseSnapshotRetention() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** 长按列表项进入备注 / 删除；列表本身保持「点一下就是恢复」的主路径。 */
    private fun showSnapshotActions(snapshot: TimetableVersionSnapshot) {
        val options = arrayOf(
            if (snapshot.note.isBlank()) "添加备注" else "修改备注",
            "删除这个版本",
        )
        AlertDialog.Builder(this)
            .setTitle("管理这个版本")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> editSnapshotNote(snapshot)
                    else -> confirmDeleteSnapshot(snapshot)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun editSnapshotNote(snapshot: TimetableVersionSnapshot) {
        val input = EditText(this).apply {
            setText(snapshot.note)
            hint = "例如：期末备份、换教材前"
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("版本备注")
            .setView(input)
            .setPositiveButton("保存") { _, _ -> viewModel.setSnapshotNote(snapshot.id, input.text.toString()) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteSnapshot(snapshot: TimetableVersionSnapshot) {
        AlertDialog.Builder(this)
            .setTitle("删除这个版本？")
            .setMessage("只删除这一条版本记录，不会影响当前课表和其它版本。")
            .setPositiveButton("删除") { _, _ -> viewModel.deleteSnapshot(snapshot.id) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun chooseSnapshotRetention() {
        // 上限由 SnapshotRetention.MAX_LIMIT 决定，避免这里给一个会被静默压掉的选项。
        val limits = intArrayOf(5, 12, 30, SnapshotRetention.MAX_LIMIT)
        val options = limits.map { "保留最新 $it 条" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("每个学期保留多少个版本")
            .setItems(options) { _, which ->
                AlertDialog.Builder(this)
                    .setTitle("确认裁剪？")
                    .setMessage("只保留最新 ${limits[which]} 条版本，更旧的会从本机删除。")
                    .setPositiveButton("裁剪") { _, _ -> viewModel.trimSnapshots(limits[which]) }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmRestoreSnapshot(snapshot: TimetableVersionSnapshot) {
        AlertDialog.Builder(this)
            .setTitle("恢复这个课表版本？")
            .setMessage("当前教务课程会先自动保存为“恢复前”版本，然后替换为所选版本；手动活动和考试不受影响。")
            .setPositiveButton("恢复") { _, _ -> viewModel.restoreSnapshot(snapshot.id) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImportTimetableScreen(
    viewModel: ImportTimetableViewModel,
    isRefreshing: Boolean,
    importEnabled: Boolean,
    importing: Boolean,
    importSuccess: Boolean?,
    getDisplayTermName: (TermItem) -> String,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    accessProblem: ImportAccessProblem?,
    onRelogin: () -> Unit,
    onWebLogin: () -> Unit,
    onShowSnapshots: () -> Unit,
    onPickTerm: () -> Unit,
    onImportOpenLab: (() -> Unit)?,
    onImport: () -> Unit,
    onPickDate: () -> Unit,
    onShiftWeek: (Int) -> Unit,
    onEditPeriod: (TimePeriodInDay, Int) -> Unit
) {
    val tokens = HitaTheme.tokens
    val termState by viewModel.termsLiveData.observeAsState()
    val selectedTermDisplay by viewModel.selectedTermDisplay.observeAsState()
    val selectedTerm = selectedTermDisplay?.toTermItem()
    val startDateState by viewModel.startDateLiveData.observeAsState()
    val scheduleState by viewModel.scheduleStructureLiveData.observeAsState()
    val isBenbu = viewModel.isBenbuTerm(selectedTerm)
    val context = androidx.compose.ui.platform.LocalContext.current
    val dateText = startDateState?.data?.let { TextTools.getNormalDateText(context, it) }
        ?: stringResource(R.string.no_valid_date)
    val periods = scheduleState?.data.orEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
            .background(MaterialTheme.colorScheme.background)
    ) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.title_import_timetable),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.rotate(180f)
                    )
                }
            },
            actions = {
                FilledTonalButton(
                    onClick = onShowSnapshots,
                    modifier = Modifier.height(40.dp),
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_settings_backup_restore_24),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.timetable_versions_legacy),
                        maxLines = 1,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                IconButton(onClick = onRefresh) {
                    if (isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_settings_backup_restore_24),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background
            )
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = tokens.spacing.xl)
        ) {
            if (accessProblem != null) {
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = tokens.spacing.lg)) {
                        Text(accessProblem.message, color = MaterialTheme.colorScheme.error)
                        Row {
                            TextButton(onClick = onWebLogin) { Text(stringResource(R.string.import_shenzhen_web)) }
                            if (accessProblem.canRetry) {
                                TextButton(onClick = onRefresh, enabled = !isRefreshing) {
                                    val label = if (termState?.state == DataState.STATE.NOT_AVAILABLE) {
                                        R.string.import_retry_terms
                                    } else R.string.stale_data_retry
                                    Text(stringResource(label))
                                }
                            } else {
                                TextButton(onClick = onRelogin) { Text(stringResource(R.string.eas_relogin_entry)) }
                            }
                        }
                    }
                }
            }
            item {
                ImportHeader(
                    termText = selectedTerm?.let(getDisplayTermName)
                        ?: stringResource(R.string.pick_import_term),
                    importEnabled = importEnabled && accessProblem == null && startDateState?.state == DataState.STATE.SUCCESS,
                    importing = importing,
                    importSuccess = importSuccess,
                    onPickTerm = onPickTerm,
                    onImport = onImport
                )
            }
            if (onImportOpenLab != null) {
                item {
                    TextButton(
                        onClick = onImportOpenLab,
                        modifier = Modifier.padding(horizontal = tokens.spacing.lg),
                        enabled = !importing,
                    ) {
                        Icon(painterResource(R.drawable.ic_import), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(tokens.spacing.xs))
                        Text(stringResource(R.string.weihai_lab_import_entry))
                    }
                }
            }
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = tokens.spacing.lg),
                    horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm)
                ) {
                    InfoCard(
                        title = selectedTerm?.let(getDisplayTermName)
                            ?: stringResource(R.string.timetable_name),
                        subtitle = stringResource(R.string.timetable_name),
                        icon = R.drawable.ic_timetable,
                        modifier = Modifier
                            .weight(1f)
                            .height(144.dp)
                    )
                    InfoCard(
                        title = dateText,
                        subtitle = stringResource(R.string.start_date_of_curriculum),
                        icon = R.drawable.ic_baseline_timetable_24,
                        modifier = Modifier
                            .weight(1f)
                            .height(144.dp)
                            .clickable(onClick = onPickDate)
                    )
                }
            }
            if (isBenbu) {
                item {
                    BenbuCalibrationCard(
                        onPrev = { onShiftWeek(-1) },
                        onNext = { onShiftWeek(1) }
                    )
                }
            }
            item {
                ScheduleStructureCard(
                    periods = periods,
                    onEditPeriod = onEditPeriod
                )
            }
        }
    }
}

@Composable
private fun ImportHeader(
    termText: String,
    importEnabled: Boolean,
    importing: Boolean,
    importSuccess: Boolean?,
    onPickTerm: () -> Unit,
    onImport: () -> Unit
) {
    val tokens = HitaTheme.tokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = tokens.spacing.xl, vertical = tokens.spacing.lg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onPickTerm)
                .padding(vertical = tokens.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = termText,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 32.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                painter = painterResource(R.drawable.ic_expand),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.outline,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .size(20.dp)
            )
        }
        Button(
            onClick = onImport,
            enabled = importEnabled && !importing,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (importEnabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                }
            ),
            contentPadding = PaddingValues(horizontal = tokens.spacing.lg)
        ) {
            if (importing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(modifier = Modifier.size(tokens.spacing.sm))
            }
            Text(
                text = when (importSuccess) {
                    true -> stringResource(R.string.import_success)
                    false -> stringResource(R.string.import_failed)
                    null -> stringResource(R.string.button_import)
                },
                fontSize = 16.sp
            )
        }
    }
}

@Composable
private fun InfoCard(
    title: String,
    subtitle: String,
    icon: Int,
    modifier: Modifier
) {
    val tokens = HitaTheme.tokens
    Card(
        modifier = modifier.padding(vertical = tokens.spacing.sm),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(tokens.spacing.lg)) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(30.dp)
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                modifier = Modifier.padding(top = 4.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun BenbuCalibrationCard(
    onPrev: () -> Unit,
    onNext: () -> Unit
) {
    val tokens = HitaTheme.tokens
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = tokens.spacing.lg, vertical = tokens.spacing.xs),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(tokens.spacing.lg)) {
            Text(
                text = stringResource(R.string.benbu_start_date_calibration_hint),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = tokens.spacing.md),
                horizontalArrangement = Arrangement.spacedBy(tokens.spacing.md)
            ) {
                TextButton(onClick = onPrev, modifier = Modifier.weight(1f)) {
                    Text(text = stringResource(R.string.benbu_start_date_prev_week))
                }
                TextButton(onClick = onNext, modifier = Modifier.weight(1f)) {
                    Text(text = stringResource(R.string.benbu_start_date_next_week))
                }
            }
        }
    }
}

@Composable
private fun ScheduleStructureCard(
    periods: List<TimePeriodInDay>,
    onEditPeriod: (TimePeriodInDay, Int) -> Unit
) {
    val tokens = HitaTheme.tokens
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = tokens.spacing.lg, vertical = tokens.spacing.sm),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = tokens.spacing.lg, top = tokens.spacing.lg, end = tokens.spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.timetable_structure_label),
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(tokens.spacing.sm))
            periods.forEachIndexed { index, period ->
                StructureRow(
                    index = index,
                    period = period,
                    showDivider = index != periods.lastIndex,
                    onClick = { onEditPeriod(period, index) }
                )
            }
            Spacer(modifier = Modifier.height(tokens.spacing.sm))
        }
    }
}

@Composable
private fun StructureRow(
    index: Int,
    period: TimePeriodInDay,
    showDivider: Boolean,
    onClick: () -> Unit
) {
    val tokens = HitaTheme.tokens
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(
                start = tokens.spacing.lg,
                top = 10.dp,
                end = tokens.spacing.lg,
                bottom = 10.dp
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.schedule_list_item_pattern, index + 1),
                modifier = Modifier
                    .weight(1f)
                    .alpha(0.3f),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = period.toString(),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = tokens.spacing.lg),
                color = MaterialTheme.colorScheme.outlineVariant
            )
        }
    }
}
