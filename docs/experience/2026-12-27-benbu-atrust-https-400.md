# 本部 aTrust `:1080` 网关 400：HTTPS 与 `-s` 别名

## 背景与现象

本部 WebView 登录或教务请求访问零信任网关时返回 `400 Bad Request`，或登录停在门户页/提示「本部登录页面加载失败」，旧配置使用 `http://` 访问 `:1080` 网关端口时复现。该问题在 `3.3.6-beta.7` 前影响本部用户登录，由 `66872749`（2026-12-27 合入，`26c429ae` 合入 beta）修复。

## 根因与证据

本部 aTrust 网关 `:1080` 入口要求 HTTPS，且门户别名与业务子系统别名规则不同：

- 门户 HTTPS 别名**带 `-s`**：`https://i-hit-edu-cn-s.vpn.hit.edu.cn:1080/portal/home/`（`BenbuGateway.PORTAL_HOME`）。
- 教务与业务子系统别名**不带 `-s`**：教务 `https://jwts-hit-edu-cn.vpn.hit.edu.cn:1080/loginCAS`，以及 `sjjx-`（实践）、`eelabinfo-`（电子实验）、`yjsgl-`（研究生）、`gcourse-`（研究生课），端口均为 `1080`、协议均为 `https`。

改回 `http://` 或给教务域名加 `-s` 会在 `:1080` 触发 `400`。同时，aTrust 根门户（`vpn.hit.edu.cn` / `ivpn.hit.edu.cn`）壳页不等于教务已登录：会话有效要求教务域 Cookie 同时具备非空白 `JSESSIONID` 和 `HIT`（本科 Cookie 登录落库前还需 POST `/kjscx/queryJxlListBySjid` 返回非会话失效的 JSON 对象数组；研究生 Cookie 校验要求 `JSESSIONID` + `sdp_user_token` 且 `/yjsgl/common/getXsJbxx` 返回 `isSuccess == true`）。

`network_security_config.xml` 对 `*.vpn.hit.edu.cn` 保留的明文放行只是兼容旧链接/网关内跳转，不代表业务入口仍用 HTTP（该 XML 顶部注释已于文档同步中修正此误导表述）。

## 影响范围

本部本科与研究生 WebView 登录、静默续期、Cookie 收集域、`BenbuEASWebSource` 等业务请求入口。

## 解决方案与预防

- 本部入口 URL 只改 `BenbuGateway` 常量；不要把门户 `-s` 复制到教务/业务域，也不要给教务域加 `-s`。
- 登录页失败判定以当前文档加载结果为准，忽略迟到回调；「重试」固定重新加载 `BenbuGateway.PORTAL_HOME`，不重放带临时参数的 CAS 回调 URL。
- 排障时先用 `adb logcat` / WebView 调试看完整 302 与 Cookie 域链，再对照 `docs/login-session-persistence.md` 的本部一节；改相关域名时同步更新该文档和经验库。

## 验证方式

- JVM：`BenbuLoginNavigationTest` 覆盖门户/教务/VPN 壳页 URL 判定规则。
- 设备：`BenbuWebEntryInstrumentedTest`（默认常规设备测试覆盖规则断言；公开入口真实不出现 400 的用例需显式传 `-Pandroid.testInstrumentationRunnerArguments.benbuPublicEntry=true`）。
- 真实本部账号端到端登录须真机验证。

## 关键词

`BenbuGateway`, `400 Bad Request`, `:1080`, `-s`, `i-hit-edu-cn-s`, `jwts-hit-edu-cn`, `HIT` Cookie, aTrust, `66872749`
