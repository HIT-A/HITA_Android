# 应用内更新：检查、下载与安装

面向维护者的说明：更新链路怎么走、哪些系统限制绕不过、以及改代码时容易踩的坑。

## 公测源码与推荐

1. 版本修改先合入主仓库的 `beta` 分支，记录干净构建的完整提交 ID。版本名使用 `X.Y.Z-beta.N` 或 `X.Y.Z-rc.N`，构建号高于两渠道历史最高值。
2. 在 [公测分发仓库](https://github.com/HIT-A/HITA_Android_Beta) 创建 Pre-release，附上版本化 APK 和 `SHA256SUMS.txt`。该仓库的新发布标签指向分发记录，构建来源由 `sourceCommit` 标识。禁止在主仓库发布 Beta 或 RC 附件，旧正式版会选到这些版本。
3. 按[公测流程](https://github.com/HIT-A/HITA_Android_Beta/blob/main/docs/release.md)核验签名、附件和镜像，在分发仓库运行 `python -B -m tools.check_source --fetch` 校验构建来源，通过后再单独更新分发仓库的 `main/update.json`。仅推送客户端代码不会改变推荐。

公测标签和附件都在分发仓，复现安装包时必须按发布记录或清单中的 `sourceCommit` 检出主仓库源码，不能默认把分发标签指向的提交当作 Android 源码提交：

| 公测版本 | 构建号 `versionCode` | Android 源码提交 `sourceCommit` | 说明 |
| --- | --- | --- | --- |
| `3.3.6-beta.6` | `2026122601` | `27c4827be8ab503b06c62fa5e39a68a711cae725` | 原始预发布标签指向整合前的分发记录，原始标签与附件保持不变，按该源码提交检出 |
| `3.3.6-beta.7` | `2026122701` | `26c429ae3d702a9960dbcefdc8776a5df45f06e6` | 合并本部 HTTPS 网关 400 修复与本科 12 节作息的构建提交 |
| `3.3.6-beta.8` | `2026122702` | `20a9c3e8ae4bef0e64d51c80568ff80de63268ed` | 课表同步公测包构建提交 |
| `3.3.6-beta.9` | `2026122801` | `c4e7247123fdb36bbcd28bbf083034595f2d5f02` | PR #121（`fix/beta9-timetable-safety`）合入提交；版本名与默认构建号由 `1e62fff3` 写入 |

以上构建号与 `sourceCommit` 已与各预发布说明核对；`3.3.6-beta.9` 另经分发仓 `main/update.json` 于 2026-12-29 核实（`enabled: true`）。当前推荐始终以分发仓清单为准；`1e62fff3` 这类本地版本准备提交本身不会开启公测或改变推荐。`3.3.6-beta.6` 原始源码见[提交 `27c4827b`](https://github.com/HIT-A/HITA_Android/commit/27c4827be8ab503b06c62fa5e39a68a711cae725)。

## 更新渠道

在「今日」或「更多」页面，点右上角「账号与设置」，在侧栏选择「关于HITA」。从 `3.3.6-beta.1` 起，启动时自动检查和这个页面的「检查更新」使用同一套规则。版本历史只列出正式版。

- 默认仅检查 [HITA Android 正式发布](https://github.com/HIT-A/HITA_Android/releases)。只接受明确标为公开正式版且标签完整匹配的条目。正式版仓库里即使有漏勾预发布的 Beta 或 RC 标签，也不作为正式更新。
- 在「关于HITA」打开「接收公测更新」，点击「加入公测」后订阅才生效。选择「取消」会保持关闭。自 beta.2 起，加入时会立即检查一次，之后启动和手动检查时也会读取[公测清单](https://github.com/HIT-A/HITA_Android_Beta/blob/main/update.json)。手动安装 Beta 不代表已订阅。开关只在正式包名 `cn.limpu.hita` 且非 debug（`!BuildConfig.DEBUG`）时支持；诊断版 `.diag` 和基准版 `.benchmark` 不显示开关，也不读取清单。
- 自 beta.4 起，清单优先从 GitHub Contents API 读取 `HIT-A/HITA_Android_Beta` 主分支的 `update.json`（`Accept: application/vnd.github.raw+json`、`Cache-Control: no-cache, no-store`），不跟随重定向，大小上限 16 KiB，整个请求调用限时 5 秒（`callTimeout`）。仅当遇到网络传输失败（非证书错误）、HTTP 408 或 5xx 且 `mayContinue()` 为真时，才改走 GitHub Raw 一次。以下情况不换源：停发/暂停（`enabled=false` 或 `release=null`，属于有效无推荐结果）、HTTP 429 或带限流标识的 403、其他非 200 状态（含 3xx 重定向）、TLS/证书错误、清单格式或字段校验失败（含解析阶段抛出的 `IOException`）以及退出订阅。
- 检查更新时先读上述清单，再经 GitHub Releases API 按 `v<versionName>` 核对预发布元数据（标签、`publishedAt`、非草稿且 `prerelease=true`、唯一同名 APK 附件、`uploaded`、大小与下载地址；附件 `digest` 若存在也必须与清单 `sha256` 一致）。下载阶段在镜像尝试前和 GitHub 原包回退尝试前各复核一次清单（Contents → 可回退 Raw）与订阅标识；交给系统安装器前只调 `confirm()` 走 Contents API，**不回退 Raw**，并要求页面 `RESUMED`、清单整条记录与预期一致。
- 排查公测更新时可用 `adb logcat -s HitaUpdate:W` 查看日志，格式为 `stage=<contents|raw|release> reason=<NETWORK|TLS|RATE_LIMIT|SERVICE|INVALID> http=<状态码或-> type=<异常简单类名或->`。日志不包含响应正文、订阅标识或账号信息。
- 公测只认[清单 v1](https://github.com/HIT-A/HITA_Android_Beta/blob/main/docs/manifest.md)指定的预发布（`X.Y.Z-beta.N` 或 `X.Y.Z-rc.N`），核对标签、时间和 APK 附件，读取对应更新说明。暂停（`enabled=false` / `release=null`）按无公测推荐处理，正常展示正式渠道结果；请求失败或清单无效时不沿用旧推荐——若有可升级的正式版仍返回正式更新，若没有更高正式版则返回 `FETCH_FAILED` 并提示检查失败（带 `BetaProblem` 名称），不显示「已是最新」。退出订阅后保留本机版本和数据；每次加入都签发新的随机订阅标识（`UUID`），旧订阅下的检查结果与安装确认全部作废。
- 两个渠道按完整版本名排序，同一基础版本按 `beta.2 < beta.10 < rc.1 < 正式版` 排列。公测候选要优先于正式版展示，必须同时满足：订阅标识未变、完整版本名高于本机且高于当前最新正式版（`target > stableVersion`）、真实构建号高于本机 `versionCode`。正式版只接受 `draft=false`、`prerelease=false` 且标签解析无预发布后缀（`preLabel == null`）的版本，只按版本名比较；`latestVersionCode` 由版本名推算，仅作跳过/暂缓提示键，不是 APK 真实构建号。正式与公测包必须共用递增的构建号序列。

启动自动检查（`MainStartupCoordinator`）有 5 分钟节流，手动「检查更新」走 `ActivityAbout` → `AboutViewModel` → `UpdateRepository.checkUpdate`；两者共用 `UpdatePolicy.check`，最终都进入 `ActivityUtils.downloadAndInstall()`。自动弹窗有「跳过」与暂缓冷却（按 `latestVersionCode` 字符串作提示键），手动检查弹窗无「跳过」按钮；两者弹出前都会核对当前订阅标识与结果一致（`canPresent`）。

公测安装另走前台流程。下载前和安装前都重新读取清单，核对订阅和整条记录。APK 暂存于应用私有缓存，核对文件大小、SHA-256、包名、版本名、构建号和正式签名证书后，通过 FileProvider 只读交给系统安装器。在下载或校验时离开页面会取消该次操作。失败时请重新检查更新，没有后台安装通知或外部下载兜底。

### 维护者验收

1. 首次接入的用户用正式签名的公测包手动覆盖安装，核查原有数据仍在、默认开关关闭、旧版用户没有收到推送。不要将公测包或公测公告投放至正式版仓库和普通用户公告渠道。
2. 在隔离设备上验证主动订阅、退订和订阅后重启。模拟下载期间暂停或更换推荐、撤回授权，确认不会拉起安装器。验证回到更高构建号正式版时的数据兼容性。
3. 本地用 `testDebugUnitTest` 检查版本排序、订阅隔离、清单和安装校验。包体用[公测仓离线验收](https://github.com/HIT-A/HITA_Android_Beta/blob/main/docs/apk.md)核对。构建或合并代码都不会自动开启清单。

## 镜像下载（3.3.6-beta.2 起）

应用只从发布仓库获取更新信息。镜像只返回安装包，不提供推荐版本、签名或校验值。无需在公测清单中新增字段或改写 GitHub 链接。

| 渠道 | 版本和摘要的来源 | 镜像路径 | 安装方式 |
| --- | --- | --- | --- |
| 正式版 | `HIT-A/HITA_Android` Release 的 `v<版本>` 正式标签（`X.Y.Z`）与唯一匹配、名为 `HITA_v<版本>.apk` 的 `uploaded` 附件；附件 [digest](https://docs.github.com/en/rest/releases/releases#list-releases) 须为 `sha256:<64位小写hex>`，大小 `1..Int.MAX_VALUE` | `/stable/v<版本>/HITA_v<版本>.apk` | 后台任务，成功后在前台打开安装器或发出安装通知 |
| 公测与 RC | 公测清单及对应的 GitHub 预发布。若附件提供摘要，也必须和清单相同 | `/beta/v<版本>/HITA_v<版本>.apk` | 仅在前台下载。退出公测、停发或离开页面时停止安装 |

两个渠道只访问 `https://download.hita.haoyanhit.cn` 上的精确路径（公测与 RC 共用 `/beta/` 前缀）。镜像不跟随重定向，连接超时 6 秒、读取超时 15 秒，整个下载调用 `callTimeout` 为 5 分钟。非 200、网络失败、长度或 SHA-256 不符时，丢弃整个临时文件，最多再尝试一次原 GitHub 附件；两次尝试各自重写完整文件，**不拼接断点续传**。每次尝试前都会执行 `beforeAttempt` 复核（公测此时重新读清单并核对订阅）。显示当前下载来源和进度。主动取消（含离开页面 `onStop`、取消弹窗）直接取消请求，不切源；原包也失败则停止并删除未通过校验的文件。

GitHub 原包回退（`ApkDownload`）不自动跟随重定向，而是手动处理最多 5 次 3xx（超限抛 `Too many release redirects`），每一跳必须是 443 端口 HTTPS、无 userinfo，且 host 属于 `github.com`、`release-assets.githubusercontent.com`、`objects.githubusercontent.com`、`github-releases.githubusercontent.com`；原包读取超时 30 秒。公测交给安装器前还会核对候选文件大小、SHA-256，并确认页面处于 `RESUMED` 且已允许安装未知应用。

校验字节后再核对 APK 身份与签名（`UpdateApkVerifier`）：包名等于已安装包名且等于 `cn.limpu.hita`、`versionCode` 严格大于已安装版本（公测还须等于清单中的 `versionCode`）、`versionName` 与目标一致、已安装包和候选包都非 `FLAG_DEBUGGABLE`、已安装包与候选包都只有一个签名者且证书 SHA-256 等于内置正式证书摘要并彼此相等。正式版附件缺失合规摘要、文件名不是 `HITA_v<版本>.apk`（`HITAv…` 进不了 `StableUpdate`）或标签非 `v<版本>` 时，`ApkTarget` 为 `null`，不交给镜像和 `StableApkWorker`。

从 3.3.5 首次加入公测时，在隔离设备上手动覆盖安装已核验的公测 APK，进入「关于 HITA」主动订阅。验证自动升级时使用构建号低于推荐版本的兼容签名包，分别检查镜像成功下载和回退到 GitHub 两条路径。

### 验证镜像回退

1. 在仓库根目录运行 `./gradlew :app:testDebugUnitTest --tests 'cn.limpu.hita.update.*' --tests 'cn.limpu.hita.data.repository.UpdatePolicyTest' --tests 'cn.limpu.hita.data.repository.BetaManifestTest' --tests 'cn.limpu.hita.data.repository.BetaManifestSourceTest'`。离线响应覆盖两个渠道、Contents/Raw 回退、超时、篡改、回退、取消与停发。
2. 在隔离模拟器运行 `MirrorUpdateInstrumentedTest` 和 `MainUpdatePresenterInstrumentedTest`。用正式签名候选包复测订阅入口，诊断包不提供公测开关。
3. 发布前用正式下载域名复核整包与续传。只在测试者同意后推荐公测，确认退订或撤回推荐后不能继续安装。

## 兼容旧版正式附件的 DownloadManager 流程

`ActivityUtils.downloadAndInstall()` 先按结果类型分流：`BetaUpdate` 走前台 `BetaInstaller`；`StableUpdate` 仅在非调试且正式包名 `cn.limpu.hita` 时走 `StableApkWorker`（WorkManager 唯一任务 `hita-stable-apk`，`ExistingWorkPolicy.REPLACE`，下载到私有缓存 `cacheDir/stable-updates/`；下载完成若前台且可拉起安装器则直接拉起，否则发安装就绪通知，未授权安装未知应用则发授权引导通知）。公测 APK 暂存于 `cacheDir/beta-updates/<UUID>.apk`，通过 FileProvider 只读交给系统安装器。

以下旧 DownloadManager 流程只在两种情况进入：

- 正式 Release 有匹配下载 URL 的 `.apk` 附件，但因缺合规 `sha256` digest、文件名为 `HITAv…` 或标签非 `v<版本>` 等导致 `ApkTarget` 为 `null`（`stableResult` 仍返回普通 `CheckUpdateResult`，`downloadUrl` 为该附件直链）；
- debug 包（如诊断版）检查到正式更新（`!BuildConfig.DEBUG` 不满足，跳过 `StableApkWorker`）。

若 `downloadUrl`（为空则取 `latestUrl`）不含 `.apk`（如无 APK 附件时回退为 Release 网页），直接交给系统浏览器打开发布页，不弹安装授权。这条兼容路径**不经过 `UpdateApkVerifier` 的 SHA-256 与固定证书预校验**，只依赖系统安装器的签名一致与版本检查；下载文件写入公共 `Download/` 目录（`HITA_v<版本>_<时间戳>.apk`）。流程如下：

```mermaid
flowchart TD
    A["检查更新<br/>UpdateRepository（GitHub Releases）"] --> B{"有新版本？"}
    B -->|否| Z["结束"]
    B -->|是| C["PopUpUpdate 更新弹窗"]
    C -->|点击下载| D{"APK 直链？"}
    D -->|否| M["交给浏览器下载"]
    D -->|是| E{"已允许安装未知应用？"}
    E -->|否| F["提示 + 跳系统设置<br/>InstallPermissionGate 记住本次更新"]
    F -->|授权后返回| E
    E -->|是| G["DownloadManager 入队<br/>文件名带时间戳"]
    G --> H["进度对话框（轮询状态）"]
    H -->|下载成功| I["ACTION_DOWNLOAD_COMPLETE<br/>ApkInstallReceiver"]
    I --> J{"App 在前台？"}
    J -->|是| K["直接拉起系统安装器"]
    J -->|否| L["通知「新版本已下载，点击安装」"]
    H -->|下载失败| N["读取 COLUMN_REASON<br/>重试 / 浏览器下载"]
```

## 代码入口

| 文件 | 职责 |
| --- | --- |
| `data/repository/UpdateRepository.kt` | 拉取 GitHub Releases 列表（`per_page=20`），委托 `UpdatePolicy` 仲裁双渠道，产出 `CheckUpdateResult`（含 `downloadUrl`） |
| `data/repository/UpdatePolicy.kt` | 硬编码过滤正式版（`draft=false`、`prerelease=false`、无预发布后缀）、比较双渠道版本与构建号、处理公测失败回退 |
| `data/repository/BetaManifest.kt`、`BetaManifestSource.kt`、`BetaFeed.kt` | 解析并校验清单 v1（上限 16 KiB），Contents API / Raw 换源规则与预发布元数据核对，`HitaUpdate` 警告日志 |
| `data/repository/BetaSubscription.kt` | 正式包名且非 debug 才启用公测订阅；每次加入签发新 UUID 标识并持久化 |
| `data/repository/ApkTarget.kt`、`update/ApkDownload.kt` | 约束镜像与原包路径、白名单重定向、整文件重写并核对大小和摘要 |
| `update/StableApkWorker.kt`、`update/BetaInstaller.kt` | 分别处理后台正式更新（`hita-stable-apk`）和前台公测更新（离开页面取消、安装前 `confirm`） |
| `update/UpdateApkVerifier.kt` | 核对包身份、单签名者固定证书 SHA-256 和递增构建号 |
| `utils/ActivityUtils.kt` | `downloadAndInstall()` 三路分流（公测前台 `BetaInstaller`、正式包 `StableApkWorker`、兼容 DownloadManager / 浏览器）与安装授权预检 |
| `update/ApkInstallReceiver.kt` | 静态注册，接收下载完成广播；核对持久化的 downloadId；转发给安装启动器 |
| `update/ApkInstallLauncher.kt` | 构造安装 Intent（content uri 优先）、前台判断、直接启动或发通知 |
| `update/InstallPermissionGate.kt` | 用 Activity Result 承接安装授权返回；只续接触发这次授权的更新，不全局重放 |

## 维护时容易踩的坑

1. **不要从 `BroadcastReceiver` 里 `startActivity`**。Android 10+ 的后台启动限制会静默丢弃，国产 ROM 还叠加"后台弹出界面"开关。授权引导必须在 Activity 中发起；安装确认页改由用户点击通知触发。
2. **不要把 APK 复制进 `PackageInstaller` 会话再提交**。旧实现就是在广播的 `onReceive` 主线程里复制 30 MB+ 文件，广播预算约 10 秒，超时会被系统杀掉，表现为"下载完了却没有安装界面"。现在直接对下载好的 content uri 发起 `ACTION_VIEW`。
3. **下载目标文件名必须唯一**。同名文件会让 `DownloadManager` 直接返回 `STATUS_FAILED`（`ERROR_FILE_ALREADY_EXISTS`），第二次点下载会立刻失败。当前用 `HITA_v<版本>_<时间戳>.apk`。
4. **`clearPendingDownload()` 会同步更新 SharedPreferences 的内存副本**，所以文件名、版本号必须在清理之前读取。
5. **安装用 `DownloadManager.getUriForDownloadedFile()` 的 content uri + `FLAG_GRANT_READ_URI_PERMISSION`**，不要依赖 `/sdcard/Download/...` 路径本身（Android 11+ 分区存储下不一定可读）。FileProvider 只作兜底。
6. **通知渠道**：`app_update`（`ApkInstallLauncher` 内创建）；Android 13+ 需要 `POST_NOTIFICATIONS`。
7. **安装授权续接只存在于发起它的 Activity 实例**。Activity 重建后不会自动重放旧下载；用户重新发起更新即可。授权返回时以 `canRequestPackageInstalls()` 的实际能力判断，不假定用户一定授予。
8. **不要恢复 `UPDATE_ALLOW_PRERELEASE` 开关**。beta.1（`5a4a7a4e`）已删除该 BuildConfig 字段；正式版是否接受预发布由 `UpdatePolicy.stableVersion` 硬编码过滤，预发布只能通过主动订阅的公测清单进入。
9. **Retrofit `suspend` 接口依赖 `Continuation` 泛型签名**。自 beta.1 起 `GitHubService.listReleases` 改为 `suspend` 返回 `List<GitHubRelease>`（不再返回 `LiveData`），`app/proguard-rules.pro` 用 `-keep,allowoptimization,allowobfuscation interface kotlin.coroutines.Continuation` 保证 R8 后 Retrofit 仍能解析参数泛型；不要删这条规则。

## 绕不过去的系统限制

- **App 在后台时无法直接弹出安装界面**：只能发通知，由用户点击后再安装（用户发起才不受后台启动限制）。
- **用户关闭了通知权限且 App 在后台**：只能手动到下载目录安装，客户端无解。
- **首次使用需要"安装未知应用"授权**：下载前已引导，若用户中途撤销，会发"去授权"通知。

## 已知限制

- 版本检查仍依赖 GitHub。更新清单或预发布元数据无法读取时，镜像不参与版本判断。新旧正式下载方式的安装通知均需要系统通知权限。
- 后台下载任务可能受到系统电源策略限制。旧附件的兼容流程可在失败时跳转浏览器。公测没有跳过核验的浏览器入口。

## 手工验证方法

1. **造出"有新版本"**：临时把 `app/build.gradle` 的 `appVersionNameValue` 调低（例如 `3.0.0`）后构建，安装后即可把线上更高版本识别为新版本；验证完记得还原。
2. **撤销安装授权**（debug 包名为 `cn.limpu.hita.diag`）：
   ```bash
   adb shell appops set cn.limpu.hita.diag REQUEST_INSTALL_PACKAGES deny
   ```
3. **恢复授权**：
   ```bash
   adb shell appops set cn.limpu.hita.diag REQUEST_INSTALL_PACKAGES allow
   ```
4. **观察日志**：过滤 `InstallPermissionGate:`、`resumeUpdateDownload:`、`ApkInstallLauncher:`、`ApkInstallReceiver:` 前缀即可看到整条链路。
