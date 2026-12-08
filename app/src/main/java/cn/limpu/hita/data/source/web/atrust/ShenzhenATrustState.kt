package cn.limpu.hita.data.source.web.atrust

/**
 * 深圳校区内置 aTrust 通道的对外状态。
 *
 * - [DISABLED]：构建未启用 aTrust SDK，或用户没有开启内置通道。
 * - [UNSUPPORTED]：构建启用了 SDK，但当前设备/ABI 或 SDK 初始化不可用。
 * - [DISCONNECTED]：可用但尚未认证。
 * - [CONNECTING]：正在完成 CAS 认证。
 * - [CONNECTED]：认证成功，TCP 应用级代理可用。
 * - [FAILED]：最近一次认证或服务端会话失效。
 */
enum class ShenzhenATrustState {
    DISABLED,
    UNSUPPORTED,
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    FAILED,
    ONLINE_FAILED,
}
