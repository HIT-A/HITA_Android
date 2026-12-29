# HITA Android 公测开发指南

## 项目简介
HITA Agent 是一款面向哈工大三校区的 Android 校园助手 App，集成课表管理、成绩查询、课程资源、AI 助手等功能。

## 获取源码

在 Android Studio 打开主仓库根目录。日常开发无需克隆分发仓库。

```bash
git clone -b beta https://github.com/HIT-A/HITA_Android.git
cd HITA_Android
```

复现公测包时按[分发清单](https://github.com/HIT-A/HITA_Android_Beta/blob/main/update.json)中的 `sourceCommit` 检出主仓库源码（`3.3.6-beta.6`–`3.3.6-beta.9` 的构建号与 `sourceCommit` 对照见[应用内更新](docs/app-update.md)）。历史版本按对应的构建记录定位，不要默认把分发仓标签指向的提交当作源码提交。

### `beta` 分支的跨仓合并拓扑

`beta` 历史包含两个根提交：主仓 Android 源码历史，以及 2026-12-22 初始化的原公测分发仓历史（根提交 `f5214fa1`）。合并时序如下：

1. `27c4827b` 合入课表同步与分组调课确认分支（`d4ce9f52` 一线），准备 `3.3.6-beta.6`。
2. `ad2a3e9b` 把原分发仓 `main`（`7ce58ce8`）与 `27c4827b` 合并为双父提交（第一父是分发仓线），把源码、清单工具和 Android CI 放到同一棵树。
3. `411860b7` 合入 `178e1a73`（MockJW 三校区同步与本科 12 节作息），`26c429ae` 再合入 `66872749`（本部 HTTPS 网关 400 修复）并准备 `3.3.6-beta.7`。
4. `54a2e29e` 将分发职责还给 [HITA_Android_Beta](https://github.com/HIT-A/HITA_Android_Beta)：从本仓删除 `update.json`、`tools/check_manifest.py` 等清单脚本、`docs/manifest.md` / `docs/release.md` 等分发文档、`.github/workflows/verify-beta.yml` 及配套 Python 测试，把资源清单迁到 `scripts/android_resources.json` 并保留 `scripts/check_android_resources.py`。
5. 其后 `220c19d3`、`382efbd8` 完成课次核对与手改保护并发布 `3.3.6-beta.8`（`20a9c3e8`）；`c4e72471` 以 PR #121（来源分支 `fix/beta9-timetable-safety`）合入归属统一、调课提醒重排、身份不完整恢复与深圳成绩校验（版本号先由 `1e62fff3` 推进到 `3.3.6-beta.9`）。

注意两点：本仓 `tools/` 下找不到 `check_manifest.py` / `check_apk.py` / `check_source.py` 是预期现象，相关命令须到分发仓执行（本仓 `tools/check_yxkc_fields.py` 是 v1.5.0 起就存在的旧脚本，与公测分发无关）。由于 `ad2a3e9b` 的第一父来自分发仓，直接沿第一父看日志会看到 `Update update.json` 等分发提交；追溯 Android 功能改动请按具体文件路径或提交图查看。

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
HITA_Android/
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

[回放用例](app/src/test/java/cn/limpu/hita/data/repository/MockJwReplayTest.kt)（4 项 `@Test`）读取[合成学期快照](app/src/test/resources/mock_jw/term.json)，检查第 17 周周三调至周五、跨周换教室与换教师的部分采纳、课程暂时消失（3 次观察且跨 48 小时）以及模拟全量替换后旧提案对象拒绝写入。其中最后一项验证的是内存旧提案在 `applyRows` / `forDisplay` 层被拦截，不是真正执行 Room `REPLACE`；覆盖导入清理待确认提醒由下方设备端 `replaceSingleOwner` / `replaceWithConflictingHistory` 验证。用例直接推进模拟时间，旧提醒由测试显式构造，仅验证不会覆盖新课程。更新快照时对照独立 MockJW 仓库的 `fixtures/term.json`，仅提交虚构数据。

### 可选设备联调

以下 MockJW 设备测试共 8 个 runner 类（7 个文件），全部只在显式传入 `mockJw=true` 时运行，否则由 `assumeTrue` 跳过：

- [MockJwUndergraduateSyncTest](app/src/androidTest/java/cn/limpu/hita/data/repository/MockJwUndergraduateSyncTest.kt)（`MockJwUndergraduateSyncTest`，22 项）：三校区本科同步与检查。同文件还定义了夹具 `replayUndergraduate` 和 `MockJwReplay`，负责请求服务器、解析学期与课表并断言初始契约。
- [MockJwLoopbackTest.kt](app/src/androidTest/java/cn/limpu/hita/data/repository/MockJwLoopbackTest.kt)（一个文件含 3 个顶层 runner 类）：深圳 `MockJwLoopbackTest`、本部 `MockJwHarbinLoopbackTest`、威海 `MockJwWeihaiLoopbackTest`，各继承执行同一组 14 项课次回放。
- [MockJwAccountIsolationTest](app/src/androidTest/java/cn/limpu/hita/data/repository/MockJwAccountIsolationTest.kt)（31 项）与 [MockJwIncompleteIdentityTest](app/src/androidTest/java/cn/limpu/hita/data/repository/MockJwIncompleteIdentityTest.kt)（14 项）：多账号归属、考试写入隔离与不完整身份恢复。
- [MockJwPersonalEditTest](app/src/androidTest/java/cn/limpu/hita/data/repository/MockJwPersonalEditTest.kt)（6 项）与 [MockJwSemester62Test](app/src/androidTest/java/cn/limpu/hita/data/repository/MockJwSemester62Test.kt)（16 项）：`semester62` 大课表场景下的个人编辑保护与批量变更。

它们都直接或间接经 `replayUndergraduate` 用真实教务 HTTP 客户端与解析器访问 `http://127.0.0.1:18765/case/<场景>/...`（本部前缀 `/case/<场景>/campus/harbin`，威海 `/case/<场景>/campus/weihai`，深圳挂在 `/case/<场景>` 下；本部/威海分别解析学期和整学期 HTML，深圳解析分周 JSON），通过 `TimetableImportFlowHarness` 写入隔离的内存 Room 数据库，不操作正式版数据库或自动点击界面。登录身份是虚构的；默认夹具的考试查询返回空，仅 `MockJwAccountIsolationTest` 和 `MockJwIncompleteIdentityTest` 覆盖 `fetchExams` 返回一条模拟考试（2026-12-31 09:00–11:00 `B101`），用于验证考试落库的归属边界。

1. 在团队维护的独立 MockJW 仓库根目录运行 `python -B server.py --port 18765`，保持终端开启。测试代码本身只请求 `/case/<场景>/...`，不请求 `/state`；`/state` 仅作人工确认服务状态的入口（应能看到 `campusPeriods.harbin`、`campusPeriods.weihai`、`campusPeriods.shenzhen`）。服务须支持固定场景路径 `/case/<场景>/...`，运行时无需切换网页按钮。跑齐下方全部 8 个 runner 需要 **16 个场景**：`before`、`moved`、`rooms`、`changed`、`terms403`、`week403`、`unavailable`、`broken`、`empty`、`missing`、`wedfri`、`monwedfri`、`semester62`、`rooms62`、`whitespace62`、`names62`。若只跑前 4 个类（64 项冒烟集），仍需要除后 4 个 `*62` 外的 12 个场景。

   夹具初始契约：`before` 等基础场景须为 `2026-2027-1` 学期、`2026-08-31` 开学、本科 12 节作息（`importInitial` 强断言，不满足会直接失败而非跳过）；`semester62` 须展开为 62 个课次、6 门课，教室分布为 `T2803:16, T2804:12, T2805:12, T2806:10, T2807:6, T2808:6`（首条 `T2803` 为周二第 9–10 节）。场景预期方面，`terms403` / `week403` 模拟 403（深圳检查期望 `DENIED`，本部/威海期望 `NOT_LOGGED_IN`），`unavailable` / `broken` / `empty` 期望检查失败且原表与 12 节作息不变，`missing` 期望 `OBSERVING`。

2. 只连接一台专用 Android 测试设备。Gradle 会安装测试组件，避免使用存有日常诊断数据的设备。确认 ADB 可用，在 Android 仓库根目录另开 PowerShell 运行以下命令。

```powershell
$rules = adb reverse --list
if ($LASTEXITCODE -ne 0 -or $rules -match 'tcp:18765\s') { throw "请检查设备和已有的 18765 转发" }
adb reverse tcp:18765 tcp:18765
if ($LASTEXITCODE -ne 0) { throw "未能建立测试转发" }
try {
    $tests = @("MockJwUndergraduateSyncTest", "MockJwHarbinLoopbackTest", "MockJwWeihaiLoopbackTest", "MockJwLoopbackTest", "MockJwAccountIsolationTest", "MockJwIncompleteIdentityTest", "MockJwPersonalEditTest", "MockJwSemester62Test")
    $classes = ($tests | ForEach-Object { "cn.limpu.hita.data.repository.$_" }) -join ","
    .\gradlew.bat :app:connectedDebugAndroidTest --max-workers=2 --no-parallel `
        "-Pandroid.testInstrumentationRunnerArguments.class=$classes" `
        "-Pandroid.testInstrumentationRunnerArguments.mockJw=true"
    if ($LASTEXITCODE -ne 0) { throw "联调执行失败" }
} finally {
    adb reverse --remove tcp:18765
}
```

3. 在 `app/build/reports/androidTests/connected/` 核对 **131 个设备用例**的实际结果，确认没有跳过或失败。按当前源码 `@Test` 与继承关系静态计算，预期执行数为 `22 + 14×3 + 31 + 14 + 6 + 16 = 131`（静态计数不等于已实测通过，以 JUnit XML 为准）。只跑原前 4 个类时对应 64 项冒烟集。普通 CI 不传 `mockJw` 参数，这组测试全部跳过；一旦传入 `mockJw=true` 而服务器未启动或场景缺失，测试会失败而不是跳过。也可缩小 `$tests` 只跑其中一组。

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

其余 4 个联调测试类的重点：

- `MockJwAccountIsolationTest`（31 项）：三校区双账号隔离、多归属检查与手动 `REPLACE` 确认、只有对方历史版本记录不能认领表、归属来源集合变化后旧选择失效、本人表仅课程网络失败时模拟考试可独立落库、归属不符时模拟考试不落库。
- `MockJwIncompleteIdentityTest`（14 项）：无学号 Cookie 会话隔离为 `unverified:` 临时键、拒绝覆盖或自动同步已有表、同次会话补齐学号后手动 `REPLACE` 衔接来源、换会话重登后须经首页手动检查确认按表恢复（不直接覆盖课程，模拟考试同样受归属约束）。
- `MockJwPersonalEditTest`（6 项，`semester62` ↔ `rooms62`）：62 课次规模下编辑/隐藏/删除产生个人副本并被批量接受跳过，恢复历史版本不取消隐藏也不删个人副本。
- `MockJwSemester62Test`（16 项，`semester62` / `rooms62` / `whitespace62` / `names62`）：62 条教室变更的批量与逐次处理及撤回、空白格式噪声不产生差异（三校区 `NO_PENDING`）、仅课程名变化产生 `LESSON_DETAILS`（`names62` 仅深圳）。

## 构建

```bash
./gradlew assembleDebug          # Debug APK
./gradlew assembleRelease        # Release APK
./gradlew testDebugUnitTest      # Android 模块的 JVM 单元测试
./gradlew :timetable-core:test :timetable-core:jar # 独立纯 JVM 领域测试与 JAR
./gradlew connectedAndroidTest   # 仪器测试（需连接设备/模拟器）
./gradlew :style:verifyReleaseResources :style:assembleRelease # style Release 资源校验与 AAR
./project_health_check.sh        # 项目文件与仓库卫生检查
python3 scripts/test_check_repository.py    # 仓库检查器自测
python3 scripts/test_android_resources.py   # 受控资源检查器自测
python3 scripts/check_android_resources.py  # 检查 Git 索引全量文件的资源清单与禁入项
python3 scripts/check_repository.py         # 仓库卫生、Markdown 本地链接与分层引用检查
```

Windows 上若命令名为 `python` 或只有 `py -3`（`python3` 不在 PATH 时），用对应解释器执行上述 Python 脚本。`scripts/ci/repository-checks.sh` 在 CI 中依次执行这四个脚本，并在调用最后的 `check_repository.py` 时传入 `--base-ref`（见下文「分层依赖检查」）。

- 在 [app/build.gradle](app/build.gradle) 维护公测版本名 `appVersionNameValue` 和默认构建号 `appVersionCodeValue`。`VERSION_CODE` 环境变量为纯数字（`\d+`）时优先采用，否则回退默认值；当前 `android-ci.yml` 未注入 `VERSION_CODE`，CI Debug 包使用默认构建号。配置阶段强制检查 `appVersionCodeValue` 必须高于内置下限（当前 `3.3.6-beta.9` 下限为 `2026122702`，即须高于 beta.8），否则抛 `GradleException`。每次准备新公测包须同时上调 `appVersionNameValue`、默认 `appVersionCodeValue` 和下限值（beta.3 曾把下限设为 `3.3.5-recovery.1` 的 `2026122402` 以避开恢复包构建号）。手动或外部脚本注入 `VERSION_CODE` 时，核对 APK 实际构建号与发版记录一致。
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
- `UPDATE_URL` — 版本公告弹窗「更新」按钮用浏览器打开的固定发布页（`releases/latest`，`MainNoticePresenter` 使用）；检查更新与公测清单不读取此字段
- `UPDATE_VERSION_NAME` / `UPDATE_VERSION_CODE` / `UPDATE_LOG` — 旧版遗留 BuildConfig 字段，当前源码未引用；检查更新实际使用 `BuildConfig.VERSION_NAME` 和 `BuildConfig.VERSION_CODE`
- `DEEPSEEK_API_KEY` / `ZHIPU_API_KEY` — LLM 提供商密钥（本地构建留空时走默认配置）
- `ATRUST_SDK_ENABLED` — 构建时是否带深圳 aTrust SDK（由 `app/libs/SangforSDK.aar` 是否存在自动决定，不要手改）

`UPDATE_ALLOW_PRERELEASE` 已自 beta.1（`5a4a7a4e`）删除，正式渠道是否包含预发布由 `UpdatePolicy.stableVersion` 硬编码过滤。除上述 10 个自定义字段外，AGP 还会自动生成 `APPLICATION_ID`、`DEBUG`、`VERSION_NAME`、`VERSION_CODE`；更新与公测订阅代码用 `APPLICATION_ID` 和 `DEBUG` 判断包身份，用 `VERSION_NAME` / `VERSION_CODE` 比较本机版本。

## 权限

- `INTERNET` / `ACCESS_NETWORK_STATE`
- `POST_NOTIFICATIONS`（Android 13+）
- `REQUEST_INSTALL_PACKAGES`（应用内更新）

## 贡献与公测发布

从 `origin/beta` 创建功能分支，向 `HIT-A/HITA_Android` 的 `beta` 提交 PR。正式版使用 `main`，验收期间的修复同步回 `beta`。

1. 版本修改先合入主仓库的 `beta` 分支，记录干净构建的完整提交 ID。版本名使用 `X.Y.Z-beta.N` 或 `X.Y.Z-rc.N`，构建号高于两渠道历史最高值。
2. 在 [公测分发仓库](https://github.com/HIT-A/HITA_Android_Beta) 创建 Pre-release，附上版本化 APK 和 `SHA256SUMS.txt`。该仓库的新发布标签指向分发记录，构建来源由 `sourceCommit` 标识。禁止在主仓库发布 Beta 或 RC 附件，旧正式版会选到这些版本。
3. 按[公测流程](https://github.com/HIT-A/HITA_Android_Beta/blob/main/docs/release.md)核验签名、附件和镜像，在分发仓库运行 `python -B -m tools.check_source --fetch` 校验构建来源，通过后再单独更新分发仓库的 `main/update.json`。仅推送客户端代码不会改变推荐。

正式版查询和下载继续使用 [HIT-A/HITA_Android Releases](https://github.com/HIT-A/HITA_Android/releases)。双渠道更新、镜像和安装流程见[应用内更新](docs/app-update.md)。

## 联系方式

- 问题反馈：[Issues](https://github.com/HIT-A/HITA_Android/issues)
- 邮箱：2720649216@qq.com、859635282@qq.com、2916118707@qq.com

## 常见陷阱

- **EAS HTML 解析**：三校区（深圳/本部/威海）页面结构不同，改动解析逻辑需同时验证三校区
- **数据库迁移**：Room schema 变更必须升 `@Database` version 并写 migration，否则老用户升级崩溃
- **主线程网络**：所有 EAS / Retrofit 调用必须在协程中执行
- **硬编码中文**：UI 文案放 `strings.xml`（当前仅中文 `values/`）
- **本部网关别名**：改本部入口只改 `BenbuGateway`（门户 `i-hit-edu-cn-s` 带 `-s`，教务与业务子系统不带 `-s`，全部 HTTPS `:1080`）；不要改回 `http://` 或给教务域加 `-s`，否则在 `:1080` 网关复现 `400 Bad Request`。`network_security_config.xml` 对 `*.vpn.hit.edu.cn` 保留的明文放行只是兼容旧链接/跳转，不代表业务入口仍用 HTTP
- **正式版预发布过滤**：不要恢复 `UPDATE_ALLOW_PRERELEASE` 或在主仓 Releases 勾选 Pre-release 发 Beta/RC；预发布只走分发仓清单与主动订阅。Retrofit `suspend` 接口依赖 `app/proguard-rules.pro` 的 `kotlin.coroutines.Continuation` keep 规则，不要删
- **实用网址维护**：条目定义在 `app/src/main/java/cn/limpu/hita/ui/links/UsefulLinksActivity.kt`，标题资源在 `app/src/main/res/values/strings.xml`，按校区和栏目分别维护；新增或调整链接时核对这两个文件与明文/HTTPS 放行规则（早期 `docs/useful-links.md` 为一次性新增流水，仅作历史参考）

## 教务登录与外部待办

- 本部 Web 登录与数据源统一走 `BenbuGateway` 的 HTTPS `:1080` 入口：门户 `https://i-hit-edu-cn-s.vpn.hit.edu.cn:1080/portal/home/`（带 `-s`），教务 `https://jwts-hit-edu-cn.vpn.hit.edu.cn:1080/loginCAS` 及实践、电子实验、研究生服务（不带 `-s`）。门户首页只引导打开 `/loginCAS`；教务会话要求教务域 `JSESSIONID` + `HIT`（研究生 Cookie 校验另要求 `sdp_user_token`），主框架错误页与迟到回调不会提前判成功。完整规则见[登录态持久化](docs/login-session-persistence.md)。
- 威海登录可选择本科生或研究生。研究生使用独立教务入口及 `/user/me` 身份验证，不要求浏览器提供内层 JSESSIONID；目前只接入认证和身份恢复，尚未支持的研究生教务查询明确提示不支持，不转发到本科网站。
- 在「更多」的「设置 → 底部功能」统一管理待办、资讯和助手。关闭待办会隐藏底栏入口和今日页卡片，保留任务数据。
- 待办列表按截止日期分组，默认收起已完成项。在待办标签页或独立页点右上角「＋」可以添加待办或管理外部服务。新建默认今天 23:59，可改期或不设截止日期。只有日期的旧记录按当天 23:59 截止，未安排日期的记录仍保留。
- Grader 和 GeniusTA 共用登录界面，账号和会话按平台隔离。用户可选择在本机加密保存账号密码以便下次自动登录，也可在登录页清除。保存的凭据不参与云备份或设备迁移。
- 从「＋」里的 Grader 入口通过学校统一认证单独登录，按账号读取所有课程的完整作业集合，只显示已发布且未过期的任务。截止时间按北京时间展示。手动待办勾选完成只保存本地状态；Grader 作业通过「提交作业」流程写入网站，已完成区可「重新提交」，本地勾选不会撤销远端记录。
- Grader 会话、缓存和按账号隔离的完成状态采用加密偏好原子保存，排除云备份及设备迁移。校园网直连 `grader.hitsz.edu.cn`，校外经 aTrust 网关 `grader-hitsz-edu-cn-s.hitsz.edu.cn`；写请求绑定入口会话与 CSRF，预签名上传直送签发地址且不带会话 cookie。校外对象存储不可达时提示改用校园网或 aTrust 客户端；最终请求无明确回执时提示先到 Grader 核对，不自动重发。刷新失败保留已有数据，过期会话需要重新登录。
- 教务与校园服务页面（考试、成绩、空教室、个人成绩明细、培养方案、深圳课程浏览、实验中心）会把上一次成功的结果缓存在本机：进页面先渲染缓存、后台再刷新，刷新失败保留内容并在顶部提示数据时间与原因（深圳 `NOT_AVAILABLE` 受限回退失败也属于保留缓存的分支），而不是把整页换成错误卡片。缓存按账号隔离（实验中心快照与考试快照存在偏好里，教务查询结果存在 `score_detail_cache`；仅远端 `SUCCESS` 且非缓存、非刷新失败时才写回缓存）。登录身份不完整时的会话与归属隔离规则见[教务课表同步](docs/timetable-source-sync.md)。

### 深圳成绩查询与学期区间（3.3.6-beta.9）

- **主通道与回退**：深圳「本研」API 通道成绩列表走 `POST /app/cjgl/xscjList`（本科/研究生由 `token.getStudentType()` 选定唯一角色，请求体带 `xn`、`xq`、`qzqmFlag` 等）。主 API 认证过期直接返回 `NOT_LOGGED_IN`；HTTP 403（含 HTTP 200 但 `code == 403`）且已有网页会话时回退网页接口 `/cjgl/grcjcx/grcjcx`（`RESIT` 走 `/qzcjcx`，带 `pylx`、`pageSize=1000` 与 `RoleCode`、Referer，走网页 Cookie 不带 bearer），响应在 `content.list`。
- **可选汇总不污染主成绩**：本研成绩列表成功后，累计汇总 `/app/cjgl/xfj` 和网页学期 GPA `/cjgl/grcjcx/getgpa` 都是可选补查。`/app/cjgl/xfj` 返回 401 时直接原样返回响应，不触发 API 静默续登、不置 `token.shenzhenApiRejected`（因此后续学期仍走 API）；网页 `/getgpa` 会话过期只不更新学期 GPA，保留已发出的成绩与累计汇总。只有成绩列表本身来自网页、后续 `/getgpa` 过期时才调用 `ScoreQueryStatePolicy.sessionExpired` 置 `stateRetried = NOT_LOGGED_IN`（`state` 仍为 `SUCCESS`，保留列表和汇总并附「深圳 Web 会话已失效」）。学期列表刷新失败但本研成绩新鲜成功时，单独提示 `score_terms_stale`（「成绩已更新，学期列表暂用缓存，请重试刷新学期列表。」），不弹重新登录横幅。
- **响应结构与逐行校验**（`4206975b` 后叠加 `1d389376`）：本研 API 须 HTTP 200、含 `code` 时 `code` 为 `200`、含 `success` 时为真、`content` 为 JSON 数组，且每行 `kcdm` 或 `kcmc` 至少一个非空（排除字符串 `"null"`）。网页解析要求 `code`（若有）为整数 `0` 或 `200`（其他业务码抛出带 `msg`/`message` 的错误）、`success`（若有）为 `"true"`（忽略大小写）、`content` 为含 `list` 数组的对象且每行 `kcdm`/`kcmc` 至少一个非空。维护页或错误包里的空壳/坏行一律判 `FETCH_FAILED`，绝不覆盖 `score_detail_cache`；显式合法的空数组 `[]` 才是有效空成绩，允许更新/清空缓存。
- **区分两种登录/受限状态**：
  - 纯网页会话过期（非本研 403 回退或纯网页通道过期）：返回 `NOT_LOGGED_IN` +「深圳 Web 会话已失效」，界面提示重新登录并保留原缓存成绩与时间。
  - 本研 403 受限（`apiDenied = true`）回退网页且网页也过期：返回 `state = NOT_AVAILABLE` + `ShenzhenImportApi.DENIED`（合并区间或经缓存映射时体现为 `stateRetried = NOT_AVAILABLE`）。它**不置 `shenzhenApiRejected`**、不标主会话过期，后续本研接口恢复后仍直接走 API；页面顶部走普通警告/重试横幅而非「重新登录」横幅，文案为 `score_api_denied_web_expired`（「本研拒绝了成绩请求（403），深圳网页会话也已过期。请重新网页登录或稍后重试。」）加当前缓存时间说明。无网页会话时本研 403 直接返回 `FETCH_FAILED` + `DENIED`。
- **学期区间与合并**：可选学期先按校区/培养类型过滤（威海研究生与本科规则不同），按 `(yearCode, termCode)` 去重，学年降序、同学年内按夏(`3`) → 春(`2`) → 寒(`4`) → 秋(`1`) 排序。起止学期取闭区间（含两端，按从新到旧顺序串行查询）；选起始学期保留当前终止学期、选终止保留当前起始，若选成倒置区间则 `.ifEmpty { listOf(chosen) }` 退化为只查刚选的单学期，不交换两端；手动选单学期也切为单学期，切换账号/校区/培养类型清空已保存的学期选择。多学期合并时，任一学期最终非 `SUCCESS` 或无数据立即发出失败，不展示残缺合并列表；全部成功时对 `termName` 匹配 `20\d{2}.*[秋冬寒春夏]` 或 `20\d{2}-20\d{2}-?[1-4]` 的记录按完整 Gson JSON 跨学期去重，汇总只保留首个 `CUMULATIVE`（网页 `SELECTED_TERM` 学期 GPA 不作跨学期累计汇总），展示缓存时 `cachedAtMillis` 取最旧缓存学期；重登标记 `NOT_LOGGED_IN` 优先于 `NOT_AVAILABLE`。
- **验证入口与边界**：`ScoreTermSelectionTest`、`ScoreQueryStatePolicyTest`（JVM）与 `ShenzhenAcademicScoreContractTest`（插桩契约）覆盖上述排序、状态保留、信封拒绝与缓存不改写规则；真实深圳账号触发 403 与网页 GPA 过期的端到端组合仍需真机验证。

协议依据、验收记录和未验证范围见[威海研究生登录与 Grader 待办设计](docs/superpowers/specs/2026-11-07-weihai-graduate-grader-todos-design.md)。

## 文档与构建产物

文档入口见 [docs/README.md](docs/README.md)：`docs/` 根目录只放当前有效的功能说明与协议约定，已完成的一次性审计、重构台账与测试体系建设期记录归入 [docs/archive/](docs/archive/README.md)（分 `refactor/`、`audits/`、`testing/` 三类，不再随代码更新）。

完整架构与开发约定见 `CLAUDE.md`（Codex 适配副本为 `AGENTS.md`，内容一致）。使用统计契约和验证范围见 [统计 v2](docs/analytics-v2.md)。课表分享、双人对比与课表管理重构的交付说明见 [docs/timetable-sharing.md](docs/timetable-sharing.md)、[docs/timetable-comparison.md](docs/timetable-comparison.md) 和 [docs/timetable-display-management.md](docs/timetable-display-management.md)；教务源同步、变更确认与账号归属的现行规则见 [docs/timetable-source-sync.md](docs/timetable-source-sync.md)。登录态与网络入口见 [登录态持久化](docs/login-session-persistence.md)、[通知门户登录](docs/notice-portal-login.md) 和 [威海教务入口](docs/weihai-eas-network-entry.md)。设计说明保留在 `docs/superpowers/specs/`。

APK 和构建元信息从 CI / Release 获取；源码树不保存旧 `app/debug/` 安装包。`app/schemas/` 和 `hitauser/schemas/` 是 Room 数据库历史结构，供迁移验证使用，不能作为旧生成数据删除。

运行 `./project_health_check.sh` 检查必要项目文件和仓库卫生，`./code_consistency_check.sh` 为兼容入口。检查器验证本地 Markdown 文件链接，并阻止运行数据库、APK 和旧可执行文件重新进入 Git；它不检查外部链接和标题锚点，不使用命名数量作为质量评分。CI（`android-ci.yml`，`push` 分支含 `main`、`beta`、`master`、`dev`，PR 不限目标分支）在 `repository-checks` 中执行 `scripts/ci/repository-checks.sh`（含仓库检查器与资源检查器自测、全量索引资源检查、Markdown 链接与分层检查，checkout 使用 `fetch-depth: 0`），随后编排四个 Android 模块及 timetable-core 的 JVM 测试、core JAR 和 app Debug 编译和全部设备测试（API 35 模拟器串行执行，含中文 PDF 回归；不传 `mockJw` 或 `benbuPublicEntry` 参数，这两类可选联调默认跳过），按模块上传原始 JVM/设备 XML。style 当前的实际测试位于 androidTest，其 JVM 任务为 NO-SOURCE，不计作测试通过。CI 还显式执行 `:style:verifyReleaseResources :style:assembleRelease`，使用 `--rerun-tasks --no-build-cache` 确保 Release 资源校验实际运行；该库构建不需要应用 Release 签名。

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
python3 scripts/check_repository.py --base-ref origin/beta # 另外校验例外只能删减
./project_health_check.sh
./code_consistency_check.sh
./gradlew :app:testDebugUnitTest :app:assembleDebug --console=plain
```

PR 与 push CI 都会运行 `scripts/ci/repository-checks.sh` 并传入 `LAYER_BASE_SHA`（PR 取 `github.event.pull_request.base.sha`，push 取 `github.event.before`；新分支 push 的 `before` 全为 `0` 时脚本回退为 `origin/main`）。存在基线时要求当前例外集合是基线名单的子集，新增、替换例外均失败。首次引入名单时若基线尚无名单，仅允许基线源码中已存在的精确引用；空名单不会触发重新初始化。基线获取或读取失败会报错，不会跳过比较。只有本地不带 `--base-ref` 的检查才只检查当前状态。
