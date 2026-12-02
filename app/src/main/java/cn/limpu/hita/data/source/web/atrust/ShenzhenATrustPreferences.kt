package cn.limpu.hita.data.source.web.atrust

/**
 * 内置 aTrust 通道的本地开关与会话元数据。
 *
 * 只保存非敏感状态：认证凭据（ticket、cookie）一律不落盘。
 */
interface ShenzhenATrustPreferences {

    /** 用户是否开启深圳校区内置通道。 */
    var enabled: Boolean

    /** 最近一次认证成功的时间戳（毫秒），0 表示从未成功。 */
    var lastConnectedAt: Long
}
