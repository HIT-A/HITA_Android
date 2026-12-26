# HITA Android 公测开发指南

## 项目简介
HITA Agent 是一款面向哈工大三校区的 Android 校园助手 App，集成课表管理、成绩查询、课程资源、AI 助手等功能。

## 获取源码

`HIT-A/HITA_Android_Beta` 的 `main` 同时维护公测源码、发版工具和根目录的 [update.json](update.json)。获取完整历史后，用 Android Studio 打开仓库根目录。

```bash
git clone https://github.com/HIT-A/HITA_Android_Beta.git
cd HITA_Android_Beta
python -B -m tools.check_source --revision HEAD
```

源码检查会核对当前推荐的构建提交是否在 Git 历史中、版本是否匹配。开发中的 `HEAD` 可以比已推荐的版本更新。历史公测包 `3.3.6-beta.6`（构建号 `2026122601`）对应的原始源码是 [`27c4827b`](https://github.com/HIT-A/HITA_Android_Beta/commit/27c4827be8ab503b06c62fa5e39a68a711cae725)。该版发布标签指向整合前的分发记录，复现构建请使用上述源码提交。

## 技术栈
- **开发语言**：Kotlin
- **最低 SDK**：26 (Android 8.0)
- **目标 SDK**：35 (Android 15)
- **编译 SDK**：`app` 为 36 (Android 16)，`hitauser` / `component` / `style` 为 35
- **构建工具**：Gradle 8.11.1, AGP 8.10.1, Kotlin 2.2.21
- **JDK**：21（AndroidLiquidGlass/backdrop 为 Java 21 字节码，运行单元测试需要 JDK 21；JDK 17 只能编译）
- **架构**：MVVM + Repository，Hilt 依赖注入，Room 数据库，WorkManager 定时任务
- **UI**：Jetpack Compose（Material3）与 ViewBinding 混合，Markwon 渲染 Markdown
- **网络**：Retrofit + Jsoup（教务系统 HTML 解析），OkHttp

## 环境要求
- Android Studio 2025.3.2 或更高
- JDK 21
- Android SDK Platform 35 和 36（应用最低支持 API 26）

最低 API：app 为 26，hitauser 为 23（匹配 Room 2.8.4），component/style 为 21。timetable-core 使用 JDK 21 工具链生成 Java 8 字节码，不依赖 Android SDK。

## 项目结构

```
HITA_Android_Beta/
├── update.json     # 客户端读取的公测推荐
├── tools/          # 候选清单生成与发布校验
├── tests/          # 分发工具测试
├── app/           # 主应用模块 — UI、业务逻辑、数据层、Agent 系统
├── component/     # 共享基础组件 — DataState、Result、SharedPreferenceLiveData
├── hitauser/      # 用户模块 — 认证、个人信息、独立 Room DB
├── style/         # UI 基础 — BaseActivity/Fragment、自定义 Widget、主题工具
├── macrobenchmark/ # AndroidX Macrobenchmark — 体验与动效帧基准
└── timetable-core/ # 纯 JVM 领域 — 分享协议、规范化与课表比较
```

app 通过项目依赖使用 timetable-core 产出的 JAR；分享协议与比较保留原包名，Room 实体映射 `ShareSnapshotBuilder` 留在 app 的 `data/repository/`，与 `ShareSummaryBuilder` 共用跨学期事件筛选。共享样例只在 core 的 testFixtures 中供两侧测试使用，不进入产品 JAR。core 的 `verifyJvmDependencies` 校验实际生产编译/运行依赖，禁止 Android 制品与 app 等模块回依赖。

详见 `CLAUDE.md` 了解完整架构。

## Agent 调用路径

- **聊天助手**：`LlmChatService.chat()` 调用 `localReAct()`，在 Android 端执行推理与工具调用循环；模型请求通过 `LlmClient` 发往配置的提供商。聊天工具实现 `ReActTool`，由 `ReActToolRegistry` 注册，接收 `ReActToolInput` 并返回文本观察结果。
- **课表与课程资料智能体**：`TimetableAgentEngine` / `SubjectReadmeAgentEngine` 实现 `AgentEngine`，工具实现泛型 `AgentTool<I, O>`，由 `AgentToolRegistry` 注册；`AgentOrchestrator` 将调用委托给引擎，`AgentToolExecutor` 处理超时、重试和结果回调。这套接口与聊天用 `ReActTool` 不同。
- **数据来源**：课表等本地能力使用 Android 数据层，教务查询使用 `EASRepository`；课程资源使用 `PrServerClient`，搜索、RAG 和网页抓取使用 `AgentBackendClient`。聊天入口当前未启用后端 ReAct 循环。

## 本地模拟教务（MockJW）

### 离线回放

在 Android 仓库根目录执行以下命令即可测试深圳本科课表的变更比对，无需账号、设备或模拟服务。Windows 使用 `gradlew.bat`。

```bash
./gradlew :app:testDebugUnitTest --tests '*MockJwReplayTest' --max-workers=2 --no-parallel
```

[回放用例](app/src/test/java/cn/limpu/hita/data/repository/MockJwReplayTest.kt)读取[合成学期快照](app/src/test/resources/mock_jw/term.json)，检查第 17 周周三调至周五、跨周换教室、换教师、部分采纳、课程暂时消失和全量替换后再应用旧提醒。用例直接推进模拟时间。旧提醒由测试显式构造，仅验证不会覆盖新课程。更新快照时对照独立 MockJW 仓库的 `fixtures/term.json`，仅提交虚构数据。

### 可选设备联调

[三校区本科同步测试](app/src/androidTest/java/cn/limpu/hita/data/repository/MockJwUndergraduateSyncTest.kt)和[课次回放测试](app/src/androidTest/java/cn/limpu/hita/data/repository/MockJwLoopbackTest.kt)只在显式传入 `mockJw=true` 时运行。本部、威海分别解析各自的学期和整学期 HTML，深圳解析分周 JSON。测试通过实际的课表导入、检查和确认逻辑写入隔离的内存数据库。登录身份是虚构的，考试查询固定返回空，不会操作正式版或自动点击界面。

1. 在团队维护的独立 MockJW 仓库根目录运行 `python -B server.py --port 18765`，保持终端开启。确认地址为 `http://127.0.0.1:18765/`。服务支持固定场景路径 `/case/<场景>/...`，运行时无需切换网页按钮。请确认 `/state` 含 `campusPeriods.harbin`、`campusPeriods.weihai`、`campusPeriods.shenzhen` 和 `wedfri`、`monwedfri` 两个连续调课场景。
2. 只连接一台专用 Android 测试设备。Gradle 会安装测试组件，避免使用存有日常诊断数据的设备。确认 ADB 可用，在 Android 仓库根目录另开 PowerShell 运行以下命令。

```powershell
$rules = adb reverse --list
if ($LASTEXITCODE -ne 0 -or $rules -match 'tcp:18765\s') { throw "请检查设备和已有的 18765 转发" }
adb reverse tcp:18765 tcp:18765
if ($LASTEXITCODE -ne 0) { throw "未能建立测试转发" }
try {
    $tests = @("MockJwUndergraduateSyncTest", "MockJwHarbinLoopbackTest", "MockJwWeihaiLoopbackTest", "MockJwLoopbackTest")
    $classes = ($tests | ForEach-Object { "cn.limpu.hita.data.repository.$_" }) -join ","
    .\gradlew.bat :app:connectedDebugAndroidTest --max-workers=2 --no-parallel `
        "-Pandroid.testInstrumentationRunnerArguments.class=$classes" `
        "-Pandroid.testInstrumentationRunnerArguments.mockJw=true"
    if ($LASTEXITCODE -ne 0) { throw "联调执行失败" }
} finally {
    adb reverse --remove tcp:18765
}
```

3. 在 `app/build/reports/androidTests/connected/` 核对 64 个用例的实际结果，检查有没有跳过或失败。普通 CI 默认跳过这组联调。也可缩小 `$tests` 只跑其中一组。

- `MockJwUndergraduateSyncTest` 每校区 7 项，另有 1 项验证本部旧表在核实本科归属后补齐作息。三校区共同用例比较首次导入的时间和校区、接受调课、保留后撤回、换教室、自动刷新、异常恢复、新晚课的节次选择及退出后查看历史再登录的影响。接受周三第 7–8 节调至周五第 9–10 节后，除核对事件起止时间，还用周视图的时间定位函数检查 18:50，并在事件副本上试选第 9–10 节。尚无晚课时也要能选第 11–12 节。
- 本部 `MockJwHarbinLoopbackTest`、威海 `MockJwWeihaiLoopbackTest` 和深圳 `MockJwLoopbackTest` 各跑下表 14 项。同周碰撞用例从 `moved` 切换至 `wedfri` 或 `monwedfri`，确保作息和课程来自同一份完整课表。旧提醒用例在解析后修改教室，模拟新教室尚未同步的情况。

| 用例 | 操作与预期 |
| --- | --- |
| `mixedCourseChoicesLeaveOnlyTheDeferredOccurrencePending` | 从 `before` 切换到 `changed`，3 门课 6 个课次。两组不同日期的换教室分别处理，连同调课与换教师共接受 3 项、保留 2 项、稍后 1 项。刷新后只留下暂缓的课次。 |
| `newCourseCanBeAcceptedInTwoPassesWithoutRefreshing` | 首次导入过滤离散数学，再恢复两节课。中途不刷新，分两次接受，已添加的第一节课必须保留。 |
| `replayWithRealParserAndIsolatedDatabase` | 从 `before` 导入 7 个课次。接口拒绝或数据残缺时保留原表。切到 `changed` 后有 6 条变更，重复检查不增加，采纳后清零。 |
| `revertedRoomsDoNotBlockAnUnrelatedMove` | 保留 `rooms` 的 4 次原安排，切到 `moved` 后只需采纳 1 次调课。 |
| `aKeptMoveCanRevertAndBeProposedAgain` | 保留 `moved`，教务恢复 `before` 时不提示、不重写本地课。再次切到 `moved` 可正常采纳。 |
| `canAcceptAnotherRoomAfterKeepingTheFirstChange` | 保留 `rooms`，在测试端把解析后的两个课次改到第三个教室。确认后只有这两个课次改动，再次检查为零。 |
| `oldKeepsSurviveHandlingAnotherPendingCourseBeforeFirstRefresh` | 模拟升级后先处理另一门课的旧提醒。原来保留的教室仍能识别，教务撤回换教室时只剩教师变动。 |
| `movingMondayOntoKeptWednesdayPreservesFriday` | 保留周三，教务又把周一移到周三。对照本地周一与尚缺的周五，采纳后周三、周五各一节。 |
| `addingKeptWednesdayDoesNotDuplicateIt` | 保留周三，教务同时安排周一、周三和周五。采纳后同一节课只出现一次。 |
| `decliningAnOverlapKeepsTheActualLocalLessons` | 明确保留当前两节课，再次检查不重复提醒。 |
| `acceptingAnOldOfferRequiresFreshLocalComparison` | 从旧版本升级后直接采纳旧提醒。首次操作只在本地重新比对，确认新内容后才改课。 |
| `decliningAnOldOfferRetainsTheActualLesson` | 离线处理同一课次的旧提醒，再次保留后仍能采纳后续变化。 |
| `replaceSingleOwner` | 从 `before` 切到 `rooms`，出现 4 条换教室提醒。手动覆盖导入 `rooms` 后，旧提醒清零，再次检查也不出现。 |
| `replaceWithConflictingHistory` | 在上一步覆盖前给同一张表加入另一份模拟归属记录。检查应先报告冲突。用已有导入记录的原账号手动覆盖后，旧提醒清零，另一份来源记录保持不变。 |

两项覆盖测试最后都切到 `changed`，应只提示 1 次调课和 1 次换教师，采纳后再次检查为零。

## 构建

```bash
./gradlew assembleDebug          # Debug APK
./gradlew assembleRelease        # Release APK
./gradlew testDebugUnitTest      # Android 模块的 JVM 单元测试
./gradlew :timetable-core:test :timetable-core:jar # 独立纯 JVM 领域测试与 JAR
./gradlew connectedAndroidTest   # 仪器测试（需连接设备/模拟器）
./gradlew :style:verifyReleaseResources :style:assembleRelease # style Release 资源校验与 AAR
./project_health_check.sh        # 项目文件与仓库卫生检查
```

- 在 [app/build.gradle](app/build.gradle) 维护公测版本名 `appVersionNameValue` 和构建号 `appVersionCodeValue`。如 CI 注入 `VERSION_CODE`，须核对 APK 的实际构建号与发版记录一致。
- 插件和库的版本统一维护在 [gradle/libs.versions.toml](gradle/libs.versions.toml)；模块保留各自的依赖作用域、Compose BOM 及已有版本差异，调整版本时应分别验证受影响模块。
- 插件和库默认仅使用 [settings.gradle](settings.gradle) 中的远端仓库（阿里云 / 腾讯 / JitPack 等），不读取 Maven 本地仓库；CI 使用这一默认配置。
- 需要使用本机发布的插件或库时，运行 `./gradlew assembleDebug -Phita.useMavenLocal=true`。同一开关会在插件和库的两个仓库域中将 `mavenLocal()` 放在首位；未设置或设为 `false` 时均关闭。个人默认偏好可写入 `~/.gradle/gradle.properties`，不要在仓库中启用。
- Debug 包使用独立 applicationId `cn.limpu.hita.diag`（应用名"HITA 诊断版"），可与正式版共存安装
- 深圳校区「内置 aTrust 通道」需要深信服私有 AAR：把 `SangforSDK.aar`（2.7.10.2）放到 `app/libs/SangforSDK.aar`。该文件被 gitignore，不要提交；存在时 `ATRUST_SDK_ENABLED=true`，APK 会带 `libsangforsdk.so`，缺失时功能自动关闭并走原有 WebVPN 链路。CI 从仓库 secret `ATRUST_SDK_AAR_BASE64`（AAR 的 base64）注入，未配置时按无 SDK 构建。
- Release 签名需要本地配置 `keystore.properties`（`storeFile` / `storePassword` / `keyAlias` / `keyPassword`）及对应的 `.jks` 文件，二者均被 gitignore，不要提交
- 设备测试可在 Android Studio 创建 API 35 模拟器，选用 Google APIs x86_64 系统镜像。将 `ANDROID_HOME` 指向本机 SDK、`JAVA_HOME` 指向 JDK 21，不提交个人路径。

## 关键 BuildConfig

在 `app/build.gradle` 中定义：
- `HOA_BASE_URL` — 课程资源后端
- `AGENT_BACKEND_BASE_URL` — AI Agent 后端
- `HOA_API_KEY` — 课程资源 API 密钥（代码中为空，构建时注入）
- `UPDATE_URL` / `UPDATE_VERSION_NAME` / `UPDATE_VERSION_CODE` / `UPDATE_LOG` / `UPDATE_ALLOW_PRERELEASE` — 应用内检查更新
- `DEEPSEEK_API_KEY` / `ZHIPU_API_KEY` — LLM 提供商密钥（本地构建留空时走默认配置）
- `ATRUST_SDK_ENABLED` — 构建时是否带深圳 aTrust SDK（由 `app/libs/SangforSDK.aar` 是否存在自动决定，不要手改）

## 权限

- `INTERNET` / `ACCESS_NETWORK_STATE`
- `POST_NOTIFICATIONS`（Android 13+）
- `REQUEST_INSTALL_PACKAGES`（应用内更新）

## 贡献与公测发布

从 `origin/main` 创建功能分支，提交并向 `HIT-A/HITA_Android_Beta` 的 `main` 发起 PR。只合并源码不会改变客户端推荐。

1. **先推源码。** 合入版本改动后，记录实际用于构建的完整 Git 提交 ID，确认团队能从远端获取该提交。
2. **再发布安装包。** 从该提交构建正式签名 APK，在本仓库发布 Beta 或 RC 预发布。核对公开 APK、`SHA256SUMS.txt` 和镜像文件，操作见[公测发布流程](docs/release.md)。
3. **最后更新清单。** 单独提交 `update.json`，将 `release.sourceCommit` 指向实际构建提交，运行 `python -B -m tools.check_source --revision HEAD` 并完成[分发检查](docs/checks.md)。清单合入 `main` 后，已订阅用户才可能收到新推荐。

正式版查询和下载继续使用 [HIT-A/HITA_Android Releases](https://github.com/HIT-A/HITA_Android/releases)。双渠道更新、镜像和安装流程见[应用内更新](docs/app-update.md)。

## 联系方式

- 问题反馈：[Issues](https://github.com/HIT-A/HITA_Android/issues)
- 邮箱：2720649216@qq.com、859635282@qq.com、2916118707@qq.com

## 常见陷阱

- **EAS HTML 解析**：三校区（深圳/本部/威海）页面结构不同，改动解析逻辑需同时验证三校区
- **数据库迁移**：Room schema 变更必须升 `@Database` version 并写 migration，否则老用户升级崩溃
- **主线程网络**：所有 EAS / Retrofit 调用必须在协程中执行
- **硬编码中文**：UI 文案放 `strings.xml`（当前仅中文 `values/`）

## 教务登录与外部待办

- 威海登录可选择本科生或研究生。研究生使用独立教务入口及 `/user/me` 身份验证，不要求浏览器提供内层 JSESSIONID；目前只接入认证和身份恢复，尚未支持的研究生教务查询明确提示不支持，不转发到本科网站。
- 在「更多」的「设置 → 底部功能」统一管理待办、资讯和助手。关闭待办会隐藏底栏入口和今日页卡片，保留任务数据。
- 待办列表按截止日期分组，默认收起已完成项。在待办标签页或独立页点右上角「＋」可以添加待办或管理外部服务。新建默认今天 23:59，可改期或不设截止日期。只有日期的旧记录按当天 23:59 截止，未安排日期的记录仍保留。
- Grader 和 GeniusTA 共用登录界面，账号和会话按平台隔离。用户可选择在本机加密保存账号密码以便下次自动登录，也可在登录页清除。保存的凭据不参与云备份或设备迁移。
- 从「＋」里的 Grader 入口通过学校统一认证单独登录，按账号读取所有课程的完整作业集合，只显示已发布且未过期的任务。截止时间按北京时间展示。手动待办勾选完成只保存本地状态；Grader 作业通过「提交作业」流程写入网站，已完成区可「重新提交」，本地勾选不会撤销远端记录。
- Grader 会话、缓存和按账号隔离的完成状态采用加密偏好原子保存，排除云备份及设备迁移。校园网直连 `grader.hitsz.edu.cn`，校外经 aTrust 网关 `grader-hitsz-edu-cn-s.hitsz.edu.cn`；写请求绑定入口会话与 CSRF，预签名上传直送签发地址且不带会话 cookie。校外对象存储不可达时提示改用校园网或 aTrust 客户端；最终请求无明确回执时提示先到 Grader 核对，不自动重发。刷新失败保留已有数据，过期会话需要重新登录。
- 教务与校园服务页面（考试、成绩、空教室、个人成绩明细、培养方案、深圳课程浏览、实验中心）会把上一次成功的结果缓存在本机：进页面先渲染缓存、后台再刷新，刷新失败保留内容并在顶部提示数据时间，而不是把整页换成错误卡片。缓存按账号隔离（实验中心快照与考试快照存在偏好里，教务查询结果存在 `score_detail_cache`）。

协议依据、验收记录和未验证范围见[威海研究生登录与 Grader 待办设计](docs/superpowers/specs/2026-11-07-weihai-graduate-grader-todos-design.md)。

## 文档与构建产物

文档入口见 [docs/README.md](docs/README.md)：`docs/` 根目录只放当前有效的功能说明与协议约定，已完成的一次性审计、重构台账与测试体系建设期记录归入 [docs/archive/](docs/archive/README.md)（分 `refactor/`、`audits/`、`testing/` 三类，不再随代码更新）。

完整架构与开发约定见 `CLAUDE.md`（Codex 适配副本为 `AGENTS.md`，内容一致）。使用统计契约和验证范围见 [统计 v2](docs/analytics-v2.md)。课表分享、双人对比与课表管理重构的交付说明见 [docs/timetable-sharing.md](docs/timetable-sharing.md)、[docs/timetable-comparison.md](docs/timetable-comparison.md) 和 [docs/timetable-display-management.md](docs/timetable-display-management.md)。登录态与网络入口见 [登录态持久化](docs/login-session-persistence.md)、[通知门户登录](docs/notice-portal-login.md) 和 [威海教务入口](docs/weihai-eas-network-entry.md)。设计说明保留在 `docs/superpowers/specs/`。

APK 和构建元信息从 CI / Release 获取；源码树不保存旧 `app/debug/` 安装包。`app/schemas/` 和 `hitauser/schemas/` 是 Room 数据库历史结构，供迁移验证使用，不能作为旧生成数据删除。

运行 `./project_health_check.sh` 检查必要项目文件和仓库卫生，`./code_consistency_check.sh` 为兼容入口。检查器验证本地 Markdown 文件链接，并阻止运行数据库、APK 和旧可执行文件重新进入 Git；它不检查外部链接和标题锚点，不使用命名数量作为质量评分。CI 编排四个 Android 模块及 timetable-core 的 JVM 测试、core JAR 和 app Debug 编译和全部设备测试（API 35 模拟器串行执行，含中文 PDF 回归），按模块上传原始 JVM/设备 XML。style 当前的实际测试位于 androidTest，其 JVM 任务为 NO-SOURCE，不计作测试通过。CI 还显式执行 `:style:verifyReleaseResources :style:assembleRelease`，使用 `--rerun-tasks --no-build-cache` 确保 Release 资源校验实际运行；该库构建不需要应用 Release 签名。

PDF 依赖自带资源的约定、去重依据和回归命令见 [PDF 资源](docs/pdf-resources.md)。

测试分层、六个测试集、报告聚合与模拟机 E2E 的入口见 [测试体系](docs/testing/README.md)；该目录保留分层设计、架构决策、测试台账、功能映射、不稳定测试治理与删除依据。建设期的执行结果、基线报告、缺口清单与耗时对比已归档到 [docs/archive/testing/](docs/archive/testing/)。

### 分层依赖检查

同一检查器还禁止以下目录中的 `.kt` / `.java` 主源码引用 `cn.limpu.hita.ui.`，路径相对仓库根目录：

- `app/src/main/java/cn/limpu/hita/data/`
- `timetable-core/src/main/`
- 原 app 中的 `feature/timetableshare/protocol/` 与 `feature/timetablecompare/` 路径仍受检查，防止重新引入绕过边界的代码。

这是源码文本检查，覆盖 import、别名 import、Java static import、通配符 import 和完全限定名，也检查注释及字符串中的完整引用；不解析 Kotlin/Java 语义或间接依赖。范围外源码和测试目录不受此规则限制。与其他仓库检查一致，扫描已跟踪文件及未被 Git 忽略的新文件。

历史依赖暂记在 [scripts/layer_allowlist.txt](scripts/layer_allowlist.txt)：每行是「仓库相对路径 + 空白 + 完整引用」，空行和以 `#` 开头的整行注释允许保留。匹配不绑定行号，也不按前缀或通配符放行。同文件新增其他 UI 引用仍然失败。清理引用或删除文件时必须同步删除例外；重复、无效、过期例外均会失败。

```bash
python3 scripts/test_check_repository.py
python3 scripts/check_dark_contrast.py                    # 暗色模式对比度（WCAG AA）
python3 scripts/check_repository.py                       # 检查当前文件与例外是否一致
git fetch origin
python3 scripts/check_repository.py --base-ref origin/main # 另外校验例外只能删减
./project_health_check.sh
./code_consistency_check.sh
./gradlew :app:testDebugUnitTest :app:assembleDebug --console=plain
```

PR CI 会获取并使用该 PR 的 base SHA，要求当前例外集合是基线名单的子集，新增、替换例外均失败。首次引入名单时若基线尚无名单，仅允许基线源码中已存在的精确引用；空名单不会触发重新初始化。基线获取或读取失败会报错，不会跳过比较。普通检查命令和 push CI 仅检查当前状态，历史集合比较由 `--base-ref` 显式启用。
