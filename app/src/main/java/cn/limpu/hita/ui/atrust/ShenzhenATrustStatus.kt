package cn.limpu.hita.ui.atrust

import androidx.annotation.StringRes
import cn.limpu.hita.R
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustState

/**
 * aTrust 通道状态到界面文案的映射。
 *
 * 只做枚举 → 资源 id 的对应，所有中文都留在 `strings.xml`：
 * 状态机属于 core，展示文案属于 ui，两边互不复制中文。
 */

/** 状态的短标签（未启用 / 未连接 / 连接中 / 已连接 / 失败）。 */
@StringRes
internal fun ShenzhenATrustState.labelRes(): Int = when (this) {
    ShenzhenATrustState.DISABLED -> R.string.atrust_state_disabled
    ShenzhenATrustState.UNSUPPORTED -> R.string.atrust_state_unsupported
    ShenzhenATrustState.DISCONNECTED -> R.string.atrust_state_disconnected
    ShenzhenATrustState.CONNECTING -> R.string.atrust_state_connecting
    ShenzhenATrustState.CONNECTED -> R.string.atrust_state_connected
    ShenzhenATrustState.ONLINE_FAILED -> R.string.atrust_state_online_failed
    ShenzhenATrustState.FAILED -> R.string.atrust_state_failed
}

/** 状态对应的一句话说明：告诉用户当前发生了什么、下一步能做什么。 */
@StringRes
internal fun ShenzhenATrustState.descriptionRes(): Int = when (this) {
    ShenzhenATrustState.DISABLED -> R.string.atrust_state_description_disabled
    ShenzhenATrustState.UNSUPPORTED -> R.string.atrust_state_description_unsupported
    ShenzhenATrustState.DISCONNECTED -> R.string.atrust_state_description_disconnected
    ShenzhenATrustState.CONNECTING -> R.string.atrust_state_description_connecting
    ShenzhenATrustState.CONNECTED -> R.string.atrust_state_description_connected
    ShenzhenATrustState.ONLINE_FAILED -> R.string.atrust_state_description_online_failed
    ShenzhenATrustState.FAILED -> R.string.atrust_state_description_failed
}
