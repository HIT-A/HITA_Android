package cn.limpu.hita.ui.atrust

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import cn.limpu.hita.BuildConfig
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustAccess
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.utils.LogUtils
import kotlinx.coroutines.launch

/**
 * 深圳校园网通道设置页宿主。
 *
 * 不持有任何网络会话：状态全部来自单例 [cn.limpu.hita.data.source.web.atrust.ShenzhenATrustTunnelManager]，
 * 页面只订阅 `state` 并把用户操作翻译成 manager 调用。
 *
 * 「连接」先尝试复用本地票据（`ShenzhenATrustTunnelManager.ensureConnected`），
 * 没有可用票据时自动进入统一身份认证页；「重新认证」总是先断开再走认证页。
 */
class ShenzhenATrustSettingsActivity : AppCompatActivity() {

    private val manager by lazy { ShenzhenATrustAccess.manager(this) }

    /** 系统 VPN / 代理冲突提示；每次回到前台重新探测。 */
    private var conflictDetected by mutableStateOf(false)

    /** 「连接」的静默票据尝试进行中，避免重复点击并发起第二次认证。 */
    private var busy by mutableStateOf(false)

    private val login = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            LogUtils.d("Shenzhen aTrust login activity finished with success")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 入口本来就按 BuildConfig 开关隐藏；这里再兜底，保证无 SDK 构建行为完全不变。
        if (!BuildConfig.ATRUST_SDK_ENABLED) {
            finish()
            return
        }
        manager.initializeIfNeeded()
        setContent {
            HitaComposeTheme {
                val state by manager.state.collectAsState()
                ShenzhenATrustSettingsScreen(
                    state = state,
                    sdkVersion = manager.currentSdkVersion(),
                    lastConnectedAt = manager.lastConnectedAt,
                    enabled = manager.isEnabled,
                    conflictDetected = conflictDetected,
                    busy = busy,
                    onBack = { finish() },
                    onConnect = { connect() },
                    onDisconnect = { manager.disconnect() },
                    onReauthenticate = { reauthenticate() },
                    onToggleEnabled = { enabled -> manager.setEnabled(enabled) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        conflictDetected = ShenzhenATrustConflictDetector.hasConflict(this)
    }

    private fun connect() {
        if (busy) return
        busy = true
        lifecycleScope.launch {
            val connected = runCatching { manager.ensureConnected() }.getOrDefault(false)
            busy = false
            if (isFinishing || isDestroyed) return@launch
            if (!connected) launchLogin()
        }
    }

    private fun reauthenticate() {
        if (busy) return
        // 已认证时 manager.connect 会直接返回成功，所以必须先断开才能真正重走一遍 CAS。
        manager.disconnect()
        launchLogin()
    }

    private fun launchLogin() {
        login.launch(Intent(this, ShenzhenATrustLoginActivity::class.java))
    }
}
