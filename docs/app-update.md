# 应用内更新：检查、下载与安装

面向维护者的说明：更新链路怎么走、哪些系统限制绕不过、以及改代码时容易踩的坑。

## 公测源码与推荐

1. 版本修改先合入主仓库的 `beta` 分支，记录干净构建的完整提交 ID。版本名使用 `X.Y.Z-beta.N` 或 `X.Y.Z-rc.N`，构建号高于两渠道历史最高值。
2. 在 [公测分发仓库](https://github.com/HIT-A/HITA_Android_Beta) 创建 Pre-release，附上版本化 APK 和 `SHA256SUMS.txt`。该仓库的新发布标签指向分发记录，构建来源由 `sourceCommit` 标识。禁止在主仓库发布 Beta 或 RC 附件，旧正式版会选到这些版本。
3. 按[公测流程](https://github.com/HIT-A/HITA_Android_Beta/blob/main/docs/release.md)核验签名、附件和镜像，在分发仓库运行 `python -B -m tools.check_source --fetch` 校验构建来源，通过后再单独更新分发仓库的 `main/update.json`。仅推送客户端代码不会改变推荐。
追溯 `3.3.6-beta.6` 时请使用[原始源码提交 `27c4827b`](https://github.com/HIT-A/HITA_Android/commit/27c4827be8ab503b06c62fa5e39a68a711cae725)。该版发布标签指向整合前的分发记录，原始标签和附件保持不变。

## 更新渠道

在「今日」或「更多」页面，点右上角「账号与设置」，在侧栏选择「关于HITA」。从 `3.3.6-beta.1` 起，启动时自动检查和这个页面的「检查更新」使用同一套规则。版本历史只列出正式版。

- 默认仅检查 [HITA Android 正式发布](https://github.com/HIT-A/HITA_Android/releases)。只接受明确标为公开正式版且标签完整匹配的条目。正式版仓库里即使有漏勾预发布的 Beta 或 RC 标签，也不作为正式更新。
- 在「关于HITA」打开「接收公测更新」，点击「加入公测」后订阅才生效。选择「取消」会保持关闭。自 beta.2 起，加入时会立即检查一次，之后启动和手动检查时也会读取[公测清单](https://github.com/HIT-A/HITA_Android_Beta/blob/main/update.json)。手动安装 Beta 不代表已订阅。诊断版和基准版不显示开关，也不读取清单。
- 自 beta.4 起，检查更新、每次尝试下载前和交给安装器前都会从 GitHub Contents API 读取主分支的原始清单。检查与下载前遇到网络传输失败、HTTP 408 或 5xx 时允许改走 GitHub Raw 一次，每个请求限时 5 秒。发布元数据与交给安装器前的最后确认仍要求 GitHub API 可用，以免旧副本绕过停发。停发、校验错误、证书错误、限流或退出订阅时不会换源继续推荐。安装包仍优先走下载镜像。
- 排查公测更新时可用 `adb logcat -s HitaUpdate:W` 查看失败阶段（contents、raw、release）、错误类别、状态码和异常类型。日志不包含响应正文、订阅标识或账号信息。
- 公测只认[清单 v1](https://github.com/HIT-A/HITA_Android_Beta/blob/main/docs/manifest.md)指定的预发布，核对标签、时间和 APK 附件，读取对应更新说明。暂停、请求失败或清单无效时不沿用旧推荐，仍可以收到可用的正式更新。退出后保留本机版本和数据，旧订阅下的结果作废。
- 两个渠道按完整版本名排序，同一基础版本按 `beta.2 < beta.10 < rc.1 < 正式版` 排列。公测还须确认真实构建号高于本机。原正式发布接口没有 APK 内部构建号，沿用版本名比较，历史提示键只用于跳过和暂缓。正式与公测包必须共用递增的构建号序列。

公测安装另走前台流程。下载前和安装前都重新读取清单，核对订阅和整条记录。APK 暂存于应用私有缓存，核对文件大小、SHA-256、包名、版本名、构建号和正式签名证书后，通过 FileProvider 只读交给系统安装器。在下载或校验时离开页面会取消该次操作。失败时请重新检查更新，没有后台安装通知或外部下载兜底。

### 维护者验收

1. 首次接入的用户用正式签名的公测包手动覆盖安装，核查原有数据仍在、默认开关关闭、旧版用户没有收到推送。不要将公测包或公测公告投放至正式版仓库和普通用户公告渠道。
2. 在隔离设备上验证主动订阅、退订和订阅后重启。模拟下载期间暂停或更换推荐、撤回授权，确认不会拉起安装器。验证回到更高构建号正式版时的数据兼容性。
3. 本地用 `testDebugUnitTest` 检查版本排序、订阅隔离、清单和安装校验。包体用[公测仓离线验收](https://github.com/HIT-A/HITA_Android_Beta/blob/main/docs/apk.md)核对。构建或合并代码都不会自动开启清单。

## 镜像下载（3.3.6-beta.2 起）

应用只从发布仓库获取更新信息。镜像只返回安装包，不提供推荐版本、签名或校验值。无需在公测清单中新增字段或改写 GitHub 链接。

| 渠道 | 版本和摘要的来源 | 镜像路径 | 安装方式 |
| --- | --- | --- | --- |
| 正式版 | `HIT-A/HITA_Android` Release 的正式标签和已上传的唯一匹配 APK。读取附件的 [digest](https://docs.github.com/en/rest/releases/releases#list-releases) 和大小 | `/stable/v<版本>/HITA_v<版本>.apk` | 后台任务，成功后在前台打开安装器或发出安装通知 |
| 公测与 RC | 公测清单及对应的 GitHub 预发布。若附件提供摘要，也必须和清单相同 | `/beta/v<版本>/HITA_v<版本>.apk` | 仅在前台下载。退出公测、停发或离开页面时停止安装 |

两个渠道只访问 `https://download.hita.haoyanhit.cn` 上的精确路径。镜像不跟随重定向，连接超时 6 秒，读取超时 15 秒。非 200、网络失败、长度或 SHA-256 不符时，丢弃镜像文件，最多再尝试一次原 GitHub 附件。显示当前下载来源和进度。公测每次尝试前、安装前均重新确认清单及订阅。主动取消不切源。原包也出错则停止。

校验通过后再核对 APK 的包名、版本名、非调试标志、正式签名和递增的真实构建号。公测还必须和清单中的构建号相符。正式版附件缺失摘要、文件名不规范或标签非标准时，沿用已有限定的 GitHub 下载或发布页，不将它交给镜像。

从 3.3.5 首次加入公测时，在隔离设备上手动覆盖安装已核验的公测 APK，进入「关于 HITA」主动订阅。验证自动升级时使用构建号低于推荐版本的兼容签名包，分别检查镜像成功下载和回退到 GitHub 两条路径。

### 验证镜像回退

1. 在仓库根目录运行 `./gradlew :app:testDebugUnitTest --tests 'cn.limpu.hita.update.*' --tests 'cn.limpu.hita.data.repository.UpdatePolicyTest' --tests 'cn.limpu.hita.data.repository.BetaManifestTest'`。离线响应覆盖两个渠道、超时、篡改、回退、取消与停发。
2. 在隔离模拟器运行 `MirrorUpdateInstrumentedTest` 和 `MainUpdatePresenterInstrumentedTest`。用正式签名候选包复测订阅入口，诊断包不提供公测开关。
3. 发布前用正式下载域名复核整包与续传。只在测试者同意后推荐公测，确认退订或撤回推荐后不能继续安装。

## 兼容旧版正式附件的 DownloadManager 流程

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
| `data/repository/UpdateRepository.kt` | 拉取 GitHub Releases，比较版本，产出 `CheckUpdateResult`（含 `downloadUrl`） |
| `data/repository/ApkTarget.kt`、`update/ApkDownload.kt` | 约束镜像路径、回退到同版本原包并核对摘要 |
| `update/StableApkWorker.kt`、`update/BetaInstaller.kt` | 分别处理后台正式更新和前台公测更新 |
| `update/UpdateApkVerifier.kt` | 核对包身份、签名和升级条件 |
| `utils/ActivityUtils.kt` | `downloadAndInstall()`：下载前授权预检、入队下载、进度轮询、失败原因与重试 |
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
