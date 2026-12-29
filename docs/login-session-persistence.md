# 网页登录态持久化与静默续期

## 问题

本部、威海通过教务网页登录获取课表，深圳通过统一身份认证（aTrust + CAS）网页登录。
网页登录产生的**业务会话 cookie** 是服务端会话级（`JSESSIONID` / `SESSION` / `HIT` / `route` /
`wengine_vpn_ticket`），应用每次冷启动后携带旧 cookie 请求，服务端判定失效，于是每次重开
应用都会弹一次「教务登录已过期」（`eas_session_expired_message`：课表自动刷新失败）。

## 分层事实（2026-11-08 实测，深圳账号）

| cookie | 域 | 有效期 |
|---|---|---|
| `CASTGC`（CAS 票据授予票据） | `ids-hit-edu-cn-s.hitsz.edu.cn` | **14 天** |
| `MULTIFACTOR_BROWSER_FINGERPRINT` | 同上 | 400 天 |
| `sdp_user_token`（aTrust） | `.hitsz.edu.cn` | 会话级 |
| `SESSION`（jw 代理业务会话） | `jw-hitsz-edu-cn.hitsz.edu.cn` | 会话级 |
| `JSESSIONID` / `route`（CAS 会话） | `ids-hit-edu-cn-s.hitsz.edu.cn` | 会话级 |

结论：**身份层票据长期有效、业务会话短期有效**。只要身份层还在，重走一次登录链即可在
无凭据输入的情况下换回新的业务会话——这正是持久化的抓手。

## 实现

0. **登录页自动勾选「N 天免登录」**（`EasWebCredentialPolicy.rememberMeScript` +
   `WebViewLoginActivity.prepareLoginPageCredentials`）。这是整条链路的前提：
   CAS 只有在 `rememberMe` 勾选时才下发**持久** `CASTGC`，不勾选时 `CASTGC` 为
   `is_persistent=0` 的会话 cookie，进程被杀即失效——此前手机实测正是因此拿到
   会话级票据（见下方取证），冷启动必然需要重新输密码。脚本同时兼容原生
   `input[type=checkbox]` 与自定义 label 两种控件，只写 `checked=true` 且已勾选时
   直接返回，多次注入不会取消勾选；`onPageFinished` 后按 0/400/1200/2500ms 四轮重试，
   覆盖页面延迟渲染的情况。
1. **登录成功即落盘**（`WebViewLoginActivity.finishWithCookies`）追加
   `CookieManager.flush()`，避免进程被杀时身份票据尚未写入磁盘。
2. **启动导入失败先静默续期**（`MainViewModel` + `MainActivity`）：
   - 自动导入返回 `NOT_LOGGED_IN` 且本进程尚未用过续期预算时，发
     `MainEffect.SilentRenewal`，由宿主以 `EXTRA_SILENT_MODE` 启动
     `WebViewLoginActivity`（透明主题、18s 超时）。
   - 该活动复用 CookieManager 中仍有效的身份票据走完 aTrust/CAS/VPN 链路，遇到
     需要输入密码/验证码/二次验证的页面即以 `RESULT_CANCELED` 退出。
   - `RESULT_OK` 后由 `EASRepository.loginWithWebSession` 校验并落库新会话，随后
     `MainStartupCoordinator.reloginSucceeded()` 重置导入门控并重排一次导入。
3. **续期失败仍照常通知**：改为 `RESULT_CANCELED`、校验失败，或该进程已用掉续期预算，
   都回落到原有的 `MainEffect.SessionExpired` 通知，不隐藏任何真实过期。
4. 三端走同一条链路：`loginWithWebSession` 的元数据映射
   （`EASRepository.webSessionLoginMetadata`）被交互登录与静默续期共用。

## 预期免登录窗口

客户端不做额外 TTL 截断，会话按服务端签发的时间存活；免登录窗口由最长的身份票据决定：

- 深圳：`CASTGC` 14 天 → 目标「一周只重新登录一次」成立，上限约 14 天。
- 本部：收集的是 aTrust 网关应用域（`jwts-hit-edu-cn.vpn.hit.edu.cn:1080` 等）上的教务会话
  `JSESSIONID` + `HIT`，`vpn.hit.edu.cn` / `ivpn.hit.edu.cn` 根门户只作引导与连接页（见下文「本部 aTrust 网关 Web 登录」）。
- 威海：`webvpn.hitwh.edu.cn` 网关票据与 `wengine_vpn_ticket` 的生命周期由服务端决定，
  未持有账号未实测。

## 取证

手机实测（2026-11-08，Android 16 / PJW110，深圳账号）：
- 冷启动 ×3 全部免登录成功，课表直接加载，`0` 条「课表更新失败 / 教务登录已过期」通知。
- 未勾选免登录时导出 cookie 库，`ids-hit-edu-cn-s.hitsz.edu.cn` 的 `CASTGC` 为
  `is_persistent=0`（会话级）；`MULTIFACTOR_BROWSER_FINGERPRINT` 为 399.4 天；
  `grader.hitsz.edu.cn` 的 `sessionid` 为 7.4 天。即持久化能力完全取决于
  `rememberMe` 是否勾选，这是本次补上自动勾选的原因。

`app/src/debug` 的 `EasSessionDebugReceiver`（仅 debug 包，发布包不包含）可导出 cookie jar
当前持有的 cookie 名：

```
adb shell am broadcast -a cn.limpu.hita.action.DUMP_EAS_SESSION
adb logcat -d | grep eas-cookie-jar
```

cookie 库本身可整份取出核对过期时间戳（WebView 的库不受应用数据加密保护）：

```
adb exec-out run-as <pkg> cat app_webview/Default/Cookies > ck.db
# cookies 表：expires_utc 为 1601 起的微秒数，0 表示会话级；is_persistent=1 才是持久 cookie
```

## aTrust 门户的两种状态（2026-11-09 复核）

深圳教务入口 `https://jw-hitsz-edu-cn.hitsz.edu.cn/authentication/main` 在**没有有效 aTrust
会话**时，会被网关 302 到信任门户：

```
/authentication/main
  → trust.hitsz.edu.cn/controller/v1/public/verify?t=<jwt>
  → trust.hitsz.edu.cn/portal/shortcut.html?dest=%23%21%2Flogin&appUrl=<教务入口>
  → trust.hitsz.edu.cn/portal/?redirectid=… #/login      ← 统一身份认证表单
```

`/portal` 因此有两种完全不同的含义：

| 形态 | URL 特征 | 含义 |
|---|---|---|
| 认证/引导页 | `shortcut.html`、`#/login`、`#/down_client_*`、`#/app_center/auth` | **还没连上**，需要认证 |
| 已连接门户 | 其余 `#/…` 路由（服务页、用户信息等） | 已放行，可续跳教务 |

判定见 `WebLoginSuccessPolicy.isShenzhenTrustPortalAuthPage` /
`isShenzhenTrustPortalConnected`。把认证页当成"已连接"并回跳教务入口，会形成
`门户 → 教务 → verify → 门户` 的无限重定向，WebView 永远停在 `shortcut.html` 的
`Loading...`。`resumeAcademicLoginAfterVpn` 因此在三校区统一保留一次性续跳防护。

登录完成的落点：aTrust 放行后 jw 代理会回跳到 `https://jw-hitsz-edu-cn.hitsz.edu.cn/cas`，
页面内容就是教务首页，因此 `/cas` 也计入深圳的已登录落点。

## 本部 aTrust 网关 Web 登录（3.3.6-beta.7，`66872749`）

本部 WebView 登录、数据源请求与调试导出统一使用 `BenbuGateway` 常量。旧配置使用明文 `http://` 且门户不带 `-s` 别名，在 `:1080` 网关触发 `400 Bad Request`；现全部切到 `https://` + 端口 `1080`，并区分门户别名：

| 用途 | 地址 |
| --- | --- |
| 门户首页 `PORTAL_HOME` | `https://i-hit-edu-cn-s.vpn.hit.edu.cn:1080/portal/home/`（门户 HTTPS 别名带 `-s`） |
| 教务入口 `TEACHING_LOGIN` | `https://jwts-hit-edu-cn.vpn.hit.edu.cn:1080/loginCAS`（教务别名不带 `-s`） |
| 实践 / 电子实验 / 研究生 / 研究生课 | `https://sjjx-hit-edu-cn.vpn.hit.edu.cn:1080`、`https://eelabinfo-hit-edu-cn.vpn.hit.edu.cn:1080`、`https://yjsgl-hit-edu-cn.vpn.hit.edu.cn:1080`、`https://gcourse-hit-edu-cn.vpn.hit.edu.cn:1080`（均不带 `-s`） |

- **跳转顺序与网关壳页**（`BenbuLoginNavigation`）：
  - `isPortalHome` 认可新 HTTPS 门户（必须 `https` 且端口 `1080`）以及旧别名 `i-hit-edu-cn.vpn.hit.edu.cn` / `i-hit-edu-cn.ivpn.hit.edu.cn`（端口 `-1` 或 `1080`）的 `/portal/home` 或 `/portal`；到达门户首页只触发打开 `/loginCAS`，不结束登录。
  - `isConnectedVpnPage` 要求 `https://vpn.hit.edu.cn` 或 `https://ivpn.hit.edu.cn`（端口 `-1` 或 `443`），path 为 `/portal` 或 `/portal/index`，hash route 为 `/service`、`/user_info` 或 `/portal/index` 空 route；`shortcut.html`、`#/login`、`#/mfa` 和空 route 的 `/portal/` 都不算已连接，也不按深圳信任门户规则处理。
  - `resumeAcademicLoginAfterVpn` 每次登录最多自动续跳一次，要求未完成、未发生本部页面失败、`view.url == url` 且非成功页、非 `/authserver/login`、非 `/authserver/reAuthCheck/`。本部 `isIvpnRedirectPage` 分支已删除静默模式未连上立即取消的旧逻辑。
- **会话收集与成功判定**（`WebLoginSuccessPolicy` + `WebViewLoginActivity`）：
  - `canCollectBenbuSession` 只允许教务 host（`jwts.hit.edu.cn`、`jwts-hit-edu-cn.vpn.hit.edu.cn`、`jwts-hit-edu-cn.ivpn.hit.edu.cn`）且 path 不含 `authserver`（忽略大小写）；门户页和身份认证页不能收集会话。
  - `isBenbuAuthenticatedPage` 还要求 path 不含 `login`（因此 `/loginCAS` 本身不算已登录成功页），且 `JSESSIONID` 与 `HIT` 均非空白。Cookie 轮询的 `hasRequiredCookies` 对本部检查 `JSESSIONID`（或 URL `jsessionid` 参数）与 `HIT` 存在。
  - `cookieUrls` 顺序为 `TEACHING_LOGIN` → `PORTAL_BASE/` → `PORTAL_HOME`，`collectCookies()` 逐个读取并用 `putIfAbsent` 合并，教务域自身的 `JSESSIONID` 不会被门户同名 Cookie 覆盖。
- **落库前二次校验与退登边界**（`BenbuEASWebSource`、`EASRepository`）：
  - 本科 Cookie 登录要求 `JSESSIONID` + `HIT`，并 POST `/kjscx/queryJxlListBySjid` 得到 HTTP 200、非会话失效且 body 为 JSON 对象数组（含合法空数组 `[]`，防止 CAS/VPN 登录页跟随跳转后的 HTTP 200 被误判成功）。
  - 本部研究生（`password == "graduate"`）要求 `JSESSIONID` + `sdp_user_token`，并请求 `/yjsgl/common/getXsJbxx` 返回 JSON `isSuccess == true`。
  - `WEB_SESSION_COOKIE_TARGETS` 的本部项包含 `TEACHING_BASE`、`PORTAL_BASE`、`https://vpn.hit.edu.cn`、`https://ivpn.hit.edu.cn` 下的 `JSESSIONID` / `HIT`；不包含共享身份域 `ids.hit.edu.cn`，退登不清共享 CAS 票据。
- **错误页、迟到回调与手动重试**：
  - 主框架 `onReceivedError` / `onReceivedHttpError` 只在当前文档（`isCurrentPage` 比较去 `#` 后的 URL）触发 `markBenbuLoadFailure`：置 `benbuPageFailed = true`（`onPageStarted` 新导航重置），停止 Cookie 轮询、隐藏进度与 MFA 提示、作废凭据捕获状态。
  - `benbuPageFailed` 或非当前文档会使后续 `onPageCommitVisible`、`onPageFinished`、Cookie 收尾与 VPN 续跳直接忽略，防止错误页或迟到回调提前跳转/提前成功。
  - 附加电子实验 token 阶段失败（`navigatingToEelab`）用已收集的教务 Cookie 继续收尾；其余失败在静默模式返回 `RESULT_CANCELED`，交互模式保留 WebView 并显示 `benbu_gateway_load_failed`（「本部登录页面加载失败。请点右上角“重试”重新打开校园门户。」）。「重试」只重置状态并加载固定 `BenbuGateway.PORTAL_HOME`，不重放带临时参数的认证回调 URL。
- **验证与边界**：`BenbuLoginNavigationTest`（JVM）覆盖上述 URL 规则；`BenbuWebEntryInstrumentedTest` 覆盖 HTTPS 登录/退登域规则，其中公开入口不出现 400 并到达认证表单的用例需显式传 `-Pandroid.testInstrumentationRunnerArguments.benbuPublicEntry=true` 才启用（不输入账号、只观察 DOM，上限 45 秒）。真实本部账号端到端登录仍需真机验证。

## 身份不完整时的登录会话隔离（3.3.6-beta.9，`46e29929`）

网页 Cookie 登录证明会话可用，但未必证明学号。`EASRepository` 在 `saveEasToken(..., freshLogin = true)` 且新 token `!hasTeachingIdentity()`（`stuId`、`id`、`username` 无一为有效标识，有效指非空白且不等于 `"null"` / `"value"`）时：

- 不调用 `mergeWithStoredEasToken` 继承旧 token 的学号、内部 `id` 或旧 Cookie；新会话自己的 Cookie 正常落盘用于查询，`password` 置空。
- 强制分配新的 `sessionGeneration` 并按账号变更处理（清理已忽略调课指纹、断开旧深圳隧道），避免旧请求结果写入新会话。
- `TeachingOwner` 为本次登录生成随机的内存态 `unverified:<CAMPUS>:<UUID>` 归属键（不持久化映射），只允许首次手动导入一张全新课表；关联已有课表须经学号补齐和首页按表确认，具体权限矩阵与恢复流程见[教务课表同步、变更确认与账号归属](timetable-source-sync.md#身份不完整会话隔离与按表确认恢复)。

## 无感登录（三校区）

1. aTrust 门户登录页（`#/login`）自动勾选《用户协议》并点「登录」
   （`ShenzhenTrustPortalAutoLogin`）。
2. 到达统一身份认证表单后，用已保存的账号密码自动填充并**自动提交**一次
   （`EasWebCredentialPolicy.autofillAndSubmitScript`）。同一张登录页只提交一次，
   单次登录最多提交 2 张页面，避免密码失效时触发风控。
3. 账号密码来源：用户手动登录成功后由 `EasWebCredentialCaptureState` 捕获并写入
   `EasCredentialStore`（EncryptedSharedPreferences）。三校区现在都在
   `finishWithCookies` 统一提交，不再只有深圳的 API 登录路径会保存。
4. 会话过期时 `MainViewModel` 的静默续期用同一套逻辑重走链路；失败才提示用户。

依赖 Web 会话的页面（可选课程、成绩分析、培养方案、课表导入）点「连接 web 教务」时
由 `EASActivity.launchDirectWebLogin` 直接打开 `WebViewLoginActivity`，不再弹校区/
账号选择弹窗。

## 静默续期与 CAS 自动提交（2026-11-09 修正）

静默续期（`EXTRA_SILENT_MODE=true`）原本在遇到统一身份认证页时立即
`finishWithCancelledResult()`，导致 `prepareLoginPageCredentials` 调度的自动填充/提交
根本来不及执行，无感登录在会话过期路径上完全失效。现在的规则：

| 到达页面 | 有已保存账号密码 | 没有凭据 |
|---|---|---|
| CAS `/authserver/login`（三校区） | 不中止，自动填充并提交一次 | 取消，交回宿主提示手动登录 |
| 深圳 aTrust 信任门户认证页（`#/login`、`shortcut.html`） | 不中止，自动勾选协议并点登录 | 取消 |
| MFA / 滑块等交互页 | 取消 | 取消 |
| 提交脚本返回 `submitted:false` | 立即取消，不空等到 18 s 超时 | — |

静默窗口不会置 `leftForExternalVpn`：它不会真正外跳 aTrust 客户端，若置位会让回到
前台时再触发一次续跳，抢在自动填充之前打断流程。

## 代理根地址失效时的直连回退（2026-11-21 复核）

旧登录可能把 `EASToken.webBaseUrl` 存成校外代理 `https://jw-hitsz-edu-cn.hitsz.edu.cn`。
该地址现在由 aTrust 网关接管：没有有效 aTrust 会话时，`/component/queryXnxq` 等接口会被
302 到 `trust.hitsz.edu.cn`，Jsoup 默认跟随跳转，最终拿到的是网关 HTML，学期列表解析不出来，
页面会报「学期列表解析失败」。

处理方式：

- `ShenzhenWebAuthenticationClassifier` 把 `trust.hitsz.edu.cn`、`/controller/v1/public/verify`
  与 aTrust 页面判为会话失效，界面从「解析失败」改为提示重新登录。
- `EASWebSource.jwFormPost` / `jwJsonPost` 在代理根地址返回非 2xx 或登录 / 网关页面时，用同一份
  cookie 改走直连 `https://jw.hitsz.edu.cn` 重试一次；直连成功就把 `webBaseUrl` 写成直连地址并
  落盘。注意不能写 `null`：`mergeWithStoredEasToken` 会用存储里的旧代理值回填。
- 直连只在校内网可达。纯蜂窝网络下直连超时，页面按会话失效提示登录，不会伪装成数据解析错误。

## Grader 独立会话与校外入口

Grader 与教务 WebView 使用独立会话，不复用教务 cookie：

- 默认直连 `https://grader.hitsz.edu.cn`；直连探测失败后使用 aTrust 网关 `https://grader-hitsz-edu-cn-s.hitsz.edu.cn`，并保留网关返回的完整 cookie 头。入口选择会持久化，后续请求始终使用建立会话时的入口。
- 直连写请求需要 Grader 的 `sessionid`、`csrftoken` 与 `X-CSRFTOKEN`；网关写请求同时保留 aTrust 会话 cookie。登出或更换会话后，尚未进入最后一步的提交不再继续。
- 服务端签发的上传地址按预签名目标直送，不携带会话 cookie；只有目标恰好等于当前入口时才按普通请求携带凭据。校外蜂窝网络下对象存储可能仍不可达，此时提示改用校园网或 aTrust 客户端。
- 最终请求没有明确回执时按“结果未知”处理，提示先到 Grader 核对，不自动重发。远端已确认的作业显示「重新提交」，本地勾选不会撤销远端记录。
