# CI 失败经验库与排障手册

本文集中记录本仓 GitHub Actions（主要是 `Android CI`）**历次失败的已证实根因、修复方式与 CI 流程易错细节**，供团队开发者与 Agent 在 CI 失败时先查复用，并在每次修复后持续回填。
本文是现行维护文档，**不是归档文件**；不要另建零散的 CI 复盘文档（见 `docs/README.md` 维护规范与 `AGENTS.md`/`CLAUDE.md` 的「CI 失败处理与经验回填」）。

## 1. 标准排查与复现流程（CI 失败先查这里）

### 1.1 30 秒看清「到底是哪个 job、哪一步、哪个用例挂了」

本仓 `Android CI`（`.github/workflows/android-ci.yml`）有 4 个并行 job：

| Job 名称 | 跑什么 | 本地对应命令/注意 |
| --- | --- | --- |
| `Repository checks` | `scripts/ci/repository-checks.sh`（Python 自测、资源索引检查、断链、文档索引、分层与分层基线） | 本地用 `python`/`python3` 跑同一套脚本；分层基线检查要显式传 `--base-ref` |
| `JVM tests` | `:timetable-core:test :timetable-core:jar` + 4 个 Android 模块 `testDebugUnitTest`（`scripts/ci/gradle.sh`） | `style` 的 `testDebugUnitTest` 是 `NO-SOURCE`，不能算通过；`timetable-core` 要单独跑 `:timetable-core:test` |
| `Debug build and style release resources` | 可选注入 aTrust AAR → `:app:assembleDebug` → `:style:verifyReleaseResources :style:assembleRelease --rerun-tasks --no-build-cache` | `assembleDebug` 不编译 `src/androidTest`；`style` Release 资源检查是独立门禁 |
| `API 35 instrumentation` | API 35 `google_apis` 模拟器上跑 `:app`、`:component`、`:hitauser`、`:style` 的 `connectedDebugAndroidTest`（`scripts/ci/instrumentation.sh`，`--no-parallel`） | 单条 Gradle 命令串行执行，实际模块顺序受依赖拓扑影响（见 4.2 节第 5 条）；修完红点后确认 4 个模块 XML 都实际产出 |

**按下面顺序取证，不要盲目 `gh run rerun`：**

1. 找到对应 commit 的失败 run（注意看 `conclusion` 区分 `failure` 和 `cancelled`）：

```bash
gh run list --repo HIT-A/HITA_Android --branch beta --limit 10 \
  --json databaseId,headSha,displayTitle,status,conclusion,event,url
```

2. 查失败 job 和失败步骤（输出小、几乎不会超时）：

```bash
gh run view <runId> --repo HIT-A/HITA_Android --json jobs
# 只看 conclusion == "failure" 的 job 及其 conclusion == "failure" 的 steps
```

3. **只拉失败 job 的日志，不要一上来拉整 run `--log-failed`**：
   - 实测踩坑：`gh run view <runId> --log-failed` 在 run 含多个失败 job 或日志流较大时，多次出现 90 秒拉取超时（本仓 run `45784388210`、`44657812316` 都卡过）；改用 `gh api repos/HIT-A/HITA_Android/actions/runs/<runId>/jobs` 拿到失败 job 的 `id`，再拉单 job 日志在十几秒内就能拿到：

```bash
gh api repos/HIT-A/HITA_Android/actions/jobs/<jobId>/logs > "$TEMP/ci-job-<jobId>.log"
```

   - 注意 `gh api .../jobs/<id>/logs` 返回的是**纯时间戳前缀**日志（没有 `job\tstep` 列），`gh run view --log-failed` 返回的是 `job名\t步骤名\t时间戳` 三列格式，解析时区分两种格式。

4. 如果是仪器测试失败，**下载 `device-test-results` 产物看 XML 与按用例切分的 logcat**（产物只保留 14 天，失败后第一时间下载）：

```bash
gh run download <runId> --repo HIT-A/HITA_Android -n device-test-results -D "$TEMP/ci-device-<runId>"
```

   - Windows 本地解包大坑（实测踩中）：该压缩包里 `emulator-5554 - 15/logcat-<全限定类名>-<超长方法名>.txt` 路径很长，在 Windows 上直接 `zipfile.extractall()` 会因路径过长抛 `FileNotFoundError`。**不要整包解压**：用 Python `zipfile.ZipFile` 打开后按成员名只读内存中的 `TEST-*.xml`（本仓 AGP 合并成 `TEST-<设备>-_app-.xml` 单文件）和目标失败的 `logcat-<类>-<方法>.txt`。
   - `device-test-results` 里的 `logcat-<类>-<方法>.txt` 是按测试用例切分的 logcat，比 `emulator-diagnostics` 里仅在脚本退出时抓的「最后 400 行 logcat」（`instrumentation.sh` 的 `capture_diagnostics`）有用得多——后者在测试已跑完甚至卸载后才抓，往往全是关模拟器和系统噪声。

5. 用报错原文关键词（异常类名、方法名、报错文案）在本文第 2、3、4 节和全仓 `docs/` 里 `rg` 检索，看是否已有根因与修复记录。

### 1.2 本地复现与模拟器参数对齐（实测差异教训）

- **只用专用测试 AVD，绝不往日常手机或存有真实账号的设备装测试包**（可用 `adb devices -l` 先确认目标）。本仓 `hita_test`、`hita_ci_agent06` 等 AVD 都是 API 35 测试用模拟器。
- **CI 的模拟器配置（`android-ci.yml` `device-tests`）**：

```yaml
api-level: 35
arch: x86_64
target: google_apis
profile: pixel_6
cores: 2
ram-size: 4096M
disable-animations: true
emulator-options: -no-window -gpu swiftshader_indirect -no-snapshot -no-audio -no-boot-anim
```

- **实测环境不一致会严重干扰排障**（2026-12-29 本机实录）：直接拿本地现有 AVD `hita_ci_agent06` 启动时，它的 `config.ini` 是 `hw.ramSize=2G`、`hw.gpu.enabled=no`，且没关动画——结果测试帧间隔高达 233ms、跑 UI 时连 `adb shell uiautomator dump` 进程都因内存压力被 SIGKILL（退出码 `137`）。显式加上 CI 参数启动（`-memory 4096 -cores 2 -no-window -no-audio -no-snapshot -no-boot-anim -gpu swiftshader_indirect`）并把三个动画缩放设为 `0` 后，`uiautomator` 正常，测试复现率才与 CI 对得上。
- 开启常亮避免主机休眠/锁屏干扰长循环：`adb shell svc power stayon true`（注意电脑本身睡眠/关机仍会让模拟器挂起，长循环期间保持主机不睡眠）。
- **推荐的本地仪器测试稳定性循环方式（本次实测可靠，避开 `installDebug` 卡死与 `connectedDebugAndroidTest` 自动卸载两个坑）**：

```bash
# 1. 先打包（不要用 installDebug / connectedDebugAndroidTest 接后续 am instrument）
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --no-watch-fs --console=plain
# 2. 用 adb 安装两个 APK（包名为 .diag 后缀的调试包）
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# 3. 用 am instrument -w -r 循环跑目标类/方法，断言 stdout 含 "OK (N test" 且无 "FAILURES!!!" 且退出码为 0
adb shell am instrument -w -r -e class 'cn.limpu.hita.e2e.MoreDirectoryE2eTest#方法名' \
  cn.limpu.hita.diag.test/androidx.test.runner.AndroidJUnitRunner
```

  循环外层用 Python `try/finally` 包住，并在每轮结束及 `finally` 里执行 `adb shell am force-stop cn.limpu.hita.diag.test` 和 `adb shell am force-stop cn.limpu.hita.diag`；每轮 `subprocess.run(..., timeout=60)` 单轮超时不要让整批中断。注意每次 `am instrument` 输出里的 `OK (N tests)` 是用例数不是循环次数，不要把「脚本循环 25 次」写成「跑了 25 个测试用例」。
- 每次测完一个循环若中途失败或人工中断，记得在设备里清掉残留测试进程：`adb shell am force-stop cn.limpu.hita.diag.test` 与 `adb shell am force-stop cn.limpu.hita.diag`。**在 PC 端杀掉 `am instrument` 客户端进程不会杀掉模拟器内的 instrumentation 进程**，孤儿测试进程会一直占着 instrumentation 锁，导致后续 `am instrument` 和安装全部排队卡死。

---

## 2. 本次失败修复实录（2026-12-29，run `52541864998`，`beta` push）

### 2.1 失败事实与触发链路（已用 `gh api` 与 job 日志核实）

- **触发提交**：`beta` 分支 push 到 `9e197214c35f752f9f1db96b9c8065c0f065991f`（`Merge branch 'docs/beta-sync' into beta`），触发 `Android CI` run **`52541864998`**（`event=push`，创建时间 `2026-12-29T14:30:44Z`）。上一次远端 `beta`（`c4e72471`）的 CI run `52340310085` 是绿的。
- **为什么表面像「改文档把 CI 改红了」**：本地 `beta` 上当时已积压 2 个未推远端、也**从未单独触发过 CI** 的提交——`68ad492c`（`test: stabilize Today summary layout assertions`）和 `dd100a5f`（`feat: reorganize More and import Weihai lab courses`，新增 `MoreDirectoryE2eTest.kt`），用 `gh api .../actions/runs?head_sha=...` 查这两个 SHA 的 workflow run 数均为 `0`。它们随 `9e197214` 合并首次进入远端 `beta`，CI 只对合并后的 `9e197214` 跑了一次。**所以不要把这次失败归咎于文档改动，也不能因为「这次是 merge/docs 推送」就跳过排查测试本身**（同因教训见 3.9 节纯文档提交 CI 失败案例）。
- **各 job 结果**（run `52541864998`）：
  - `Repository checks`（job `162561478627`）：`success`
  - `JVM tests`（job `162561478778`）：`success`
  - `Debug build and style release resources`（job `162561478177`）：`success`
  - `API 35 instrumentation`（job `162561478793`）：**`failure`**，失败 step 为 `Connected tests on API 35`（`bash scripts/ci/instrumentation.sh`），`BUILD FAILED in 20m 42s`。
- **唯一失败用例与报错原文**（job `162561478793` 日志，注意 job 日志含 ANSI 转义码，本地脚本检索前先用正则 `\x1b\[[0-9;]*m` 剥掉，否则精确子串会漏匹配）：

  ```text
  2026-12-29T14:42:56.6076032Z cn.limpu.hita.e2e.MoreDirectoryE2eTest > aDrawerNoticeMarksAllThreeIndicatorsReadWithoutRemovingTheEntry[emulator-5554 - 15] FAILED
  2026-12-29T14:42:56.6077260Z     java.lang.AssertionError: Timed out waiting for 更多 unread=true
  2026-12-29T14:42:56.6083484Z         at cn.limpu.hita.e2e.MoreDirectoryE2eTest.waitFor(MoreDirectoryE2eTest.kt:274)
  ```

  `:app` 的进度计数显示其余用例继续跑完（无进程崩溃、无 XML 损坏），最终 `Execution failed for task ':app:connectedDebugAndroidTest' -> There were failing tests.`；`MoreDirectoryE2eTest.kt` 由 `dd100a5f` 引入。

### 2.2 根因定位（已实证，不是推断）

失败点是 `MoreDirectoryE2eTest.kt:130` 首次调用 `awaitUnread(R.string.title_navigation, true)`（`strings.xml` 中 `title_navigation` 的值就是「更多」，同时用作底栏「更多」Tab 的标识；另一个参数 `today_account` 的值是「账号与设置」，对应顶栏汉堡按钮）：测试在 `withMore` 里切到底栏「更多」页、把本地以外通知 ID 写入 `AppNoticeCenter.SEEN_KEY` 后，等待底栏「更多」Tab 的未读 `stateDescription`（`R.string.notice_unread_dot` = 「有未读公告」）出现。我们在本机按 CI 参数起的 API 35 `google_apis` / `x86_64` / 4G RAM / `swiftshader_indirect` / 关动画专用模拟器上复现（无 `refresh()` 时连续 10 跑 **7 次失败、3 次通过**），用进程内插桩逐层对比得到以下事实：

1. **业务状态与 Compose 合并语义树一直是对的**：失败时刻读取 `MainViewModel`（`noticeUnreadCount = 1`、`noticeDotVisible = true`）以及 `AndroidComposeView.getSemanticsOwner().getRootSemanticsNode()`（合并语义树，用 `getChildren$ui_release(true, false, false)` 遍历合并子节点）均显示底部「更多」节点（合并树 `id` 随组合变化，本次抓到的实例 `id=60`）`contentDescription = [更多]`、`stateDescription = 有未读公告`，`getInfoStateDescriptionOrNull` 返回 `有未读公告`，边界 `Rect(613, 2206, 760, 2326)` 正确。
2. **Compose 写无障碍节点的字节码也没漏**：反汇编当前依赖实际解析到的 Compose UI `1.9.4`（BOM `2025.09.01`，`gradlew :app:dependencyInsight` 核实，注意本地缓存还可能有 `1.9.2` AAR，反汇编前要确认用的是哪个版本）的 `AndroidComposeViewAccessibilityDelegateCompat.populateAccessibilityNodeInfoProperties`：offset 619 调 `access$getInfoStateDescriptionOrNull(node, resources)`（读 `node.getUnmergedConfig()` 中的 `StateDescription`）并在 offset 625 `setStateDescription` 写入 `AccessibilityNodeInfoCompat`。
3. **丢值发生在测试侧 `UiAutomation` 节点缓存**：同一个时刻，`instrumentation.uiAutomation.rootInActiveWindow` 遍历出的无障碍节点中，底部「更多」节点 `contentDescription = 更多`、`stateDescription = null`，而顶栏抽屉汉堡按钮（每次打开抽屉新建的节点）能读到 `stateDescription = 有未读公告`。原因是「更多」Tab 常驻屏幕，测试点进「更多」后其 `text`/`contentDescription`（`更多`）、坐标、`selected` 都不变，**只有 `stateDescription` 从 null 变成非空**；`UiAutomation`/`AccessibilityInteractionClient` 客户端节点缓存未及时把这条增量更新反映到 `rootInActiveWindow` 返回的节点对象上，测试每 100ms 重读都拿到缓存里的 `stateDescription = null` 直到 15s 超时。

### 2.3 走过的弯路（后续 Agent 不要再走）

定位前期误以为是 Compose `Modifier.semantics` 挂载层级/`mergeDescendants` 合并策略导致属性丢失，在 `MainTabBar.kt` 上连续改了 4 种方案（`Modifier.semantics` 移到 `.selectable` 前、合并成单个 `semantics(mergeDescendants = true)` 块、`clickable` 替代 `selectable`、外层 `Box` 包 `semantics(mergeDescendants = true)`）——**4 种全部在连跑中失败**。在没确认「生产合并语义树里是否已经有 `stateDescription`」之前改生产 UI 语义结构，属于盲改；最后 `MainTabBar.kt` **完整还原到 HEAD，生产代码一行未改**。

### 2.4 修复内容与验证证据（均已实际执行）

- **修改文件（唯一代码改动）**：`app/src/androidTest/java/cn/limpu/hita/e2e/MoreDirectoryE2eTest.kt` 的 `awaitUnread` `matches()` 内，读取 `stateDescription` 前对 `node` 及向上 2 级祖先链执行 `refresh()`：

  ```diff
                       // Compose may expose the text/description as a child of the control with the state.
  +                    // Long-lived tabs hit a stale UiAutomation node cache on stateDescription-only updates.
                       val badge = generateSequence(node) { it.parent }.take(3)
  +                        .onEach { it.refresh() }
                           .any { it.stateDescription?.toString() == unread }
  ```

  `AccessibilityNodeInfo.refresh()`（API 18+ 公开方法）强制 `AccessibilityInteractionClient` 从应用源头重新获取该节点并就地刷新字段，绕过陈旧缓存；用 `.onEach { it.refresh() }` 放在 `.any` 前，既保证检查某节点前先刷新它，又保持 `.any` 命中即短路的行为。

- **本地设备验证结果**（本机 API 35 `google_apis` x86_64 4G 模拟器，`MainTabBar.kt` 与 HEAD 完全一致，生产 `app-debug.apk` 与测试 `app-debug-androidTest.apk` 均重新 `assemble` 后用 `adb install -r -t` 安装，`am instrument` 直跑并核对 `OK (N tests)`）：
  1. **原版对照基线（无 `refresh()`，同一模拟器同一会话连跑 10 次）**：**3/10 通过、7/10 失败**（失败耗时均约 20s，与 15s 超时一致）。
  2. **修复版目标方法 25 连跑**：`MoreDirectoryE2eTest#aDrawerNoticeMarksAllThreeIndicatorsReadWithoutRemovingTheEntry` **25/25 全部通过**（每次约 9.1–10.2s，无超时）。
  3. **相关回归测试**（最终修复版代码与 APK）：
     - `cn.limpu.hita.e2e.MoreDirectoryE2eTest`（全类）：`OK (3 tests)` 通过；
     - `cn.limpu.hita.e2e.LoggedOutVisibilityE2eTest`：`OK (3 tests)` 通过；
     - `cn.limpu.hita.ui.main.MainBottomBarGeometryInstrumentedTest`：`OK (1 test)` 通过；
     - 每次收尾均在 `finally` 中 `am force-stop` 测试包与目标包，避免孤儿 instrumentation 进程残留锁死后续会话。
  4. **对照基线跑完后恢复修复源码、重新编译并安装最终测试 APK，再抽跑 5 次**：5/5 全部通过（确认落盘源码与设备上安装的包都是最终修复版）。
- **未覆盖项（如实说明）**：本地未跑完整 `connectedDebugAndroidTest` 全量 4 模块套件（全量约 20 分钟），也未在 GitHub Actions Linux KVM runner 上重跑该历史 run（历史 run 不可变）；本次修复推送到 `beta` 后由新的 CI run 验证。MockJW 联调（`mockJw=true`）按默认关闭跳过，未在本轮开启。

---

## 3. 历史与典型案例库（2026-10 ~ 2026-12，按根因分类）

> **数据覆盖与保留期说明（如实核对）**：2026-12-29 通过 `gh run list --status failure --limit 100` 拉取仓库历史失败记录，其中属于 `Android CI` 的失败 run 共 **48 个**（时间跨度 `2026-08-08` 至 `2026-12-29`）。其中 **46 个拉到了失败日志正文**并逐个提取了报错签名（44 份 run 级日志 + 对卡超时的 run 补拉单 job 日志）；**1 个**（run `31247143866`，2026-08-08 `main` `5f237afa`，`build-and-test` 失败）日志已过 GitHub 约 90 天保留期（单 job 日志接口返回非 0，仅返回 151 字节错误信息），根因无法核实，不编造；其余失败 run 与本文按根因合并归类，同一根因连续失败的多个 run 合并记录。另有部分 `conclusion == "cancelled"` 的运行是快速连推触发 `cancel-in-progress: true` 被顶掉的（如 `2026-11-20` 的 `34abe9c3`、`2026-11-21` 的 `2d755cb4`），**不是测试失败**。

### 3.1 工具链 / JDK 字节码版本不匹配（`UnsupportedClassVersionError`）

- **失败记录**：run `38219868571`（2026-10-12，`main` `b0604fca`）、run `38226346862`（2026-10-12，`main` `c08872f4`），当时 job 名为 `build-and-test`（`Unit tests` 步骤）。
- **报错签名**：`LiquidGlassSurfaceTest > liquidGlassSurface_requiresCornerBasedShape FAILED` → `java.lang.UnsupportedClassVersionError at LiquidGlassSurfaceTest.kt:12`（当时单测 `612 tests completed, 1 failed, 1 skipped`）。
- **已证实根因**：`AndroidLiquidGlass/backdrop` 以 **Java 21 字节码**发布（`gradle.properties` 中也留有 `# AndroidLiquidGlass/backdrop is compiled for Java 21 class files.` 注释），而当时 CI 用 **JDK 17** 跑 `testDebugUnitTest`，类加载时直接抛版本错误。
- **修复与验证**：提交 `2c75586e`（`fix(ci): CI 升级 JDK 21 修复单测 UnsupportedClassVersionError`）把 CI `setup-java` 升级到 Temurin 21，并同步更新 README_DEV 与 AGENTS/CLAUDE 的 JDK 要求；修复后 `main` 绿色 CI run `38228730610`。
- **预防**：CI 与本地 JDK 必须保持 21；本地若 `JAVA_HOME` 指向 JDK 17 会同类报错，指向 JDK 25 会在 Gradle 插件层出现 `Type T not present` 等问题（另见 [JDK 21 经验](2026-12-29-jdk21-windows-gradle-invocation.md)）。

### 3.2 时区依赖与日期/周次边界漂移（UTC CI runner）

- **失败记录**：2026-11-26 连续 4 个 run：
  - run `45784388210`（`feat/tab-mutual-push` `d09f3b46`）：`TimetableCalendarTitleTest > personalTimetablePastItsEndStaysOutsideTerm`（`TimetableCalendarTitleTest.kt:53`）断言失败；
  - run `45796301398`（同分支 `ec5e12a3`）、`45796517067`（`main` `ec5e12a3`）、`45802445728`（PR 分支 `fix/benbu-verification-window` `614eb71d`）：`TimetableWeekNumberTest > week number returns holiday outside timetable range`（`TimetableWeekNumberTest.kt:30`）断言失败。
- **已证实根因**：`ec5e12a3`（标题虽写「周次按中国时区归一，修复 CI 周次偏移」）只把周起点归一到 `Asia/Shanghai`，但 `getWeekNumber` 把**归一后的周一时间戳**与**原始 `endTime`** 比较，两者基准不同——在 UTC 时区的 CI runner 上，表尾之后的日期被判回学期内。第一次「修 CI 时区」没抓全两个时间量的时区基准，推上去接着红。
- **修复与验证**：提交 `34f71ac1`（`fix(timetable): 周次边界改用原始时间戳，去掉时区漂移`）：范围边界比较改用原始时间戳、周起点归一继续固定 `Asia/Shanghai`、测试构造固定 `Asia/Shanghai`，并新增 UTC / `New_York` / Shanghai 切换设备时区的回归测试（提交说明明确记录已先在旧实现验证失败、修复后通过）；修复后 `main` 绿色 CI run `45820057663`。
- **预防**：涉及日期/周次的逻辑同时测试非上海时区（至少 UTC），不要在代码里只修一半时区转换；测试构造固定时区、不依赖机器默认时区。

### 3.3 测试夹具陈旧未对齐生产契约 / 迁移链（v20/v21 升级后集中爆发）

- **失败记录**：2026-11-18 至 11-20 反复出现（`main` 与 PR 同时红）：
  - run `44657812316`（2026-11-20，`main` `81fe258d`「发布 3.3.0」）、`44666624777`（`88315a23`）、`44562667617`（PR `4f22822c`）、`44453265601`（PR `dce66271`）：大量 `NoSuchElementException: List is empty`、`TimeoutCancellationException`（20s/10s）、`Timed out waiting for text: 作业`，以及 `A migration from 14 to 21 / 15 to 21 / 16 to 21 was required but not found`。
  - 同簇 run `44326696601`（`85d66855`）JVM 侧还有 `MiniCourseResolverTest > class starting within fifteen minutes reports upcoming`（`MiniCourseResolverTest.kt:50` ComparisonFailure）。
- **已证实根因**（由修复提交 `e134d974` 说明逐条确认）：生产契约已升级但仪器测试夹具没同步——① 删除教务课已改为软隐藏写 `teaching_visibility`，旧测试仍查旧编辑历史；② 批量/生命周期测试夹具仍用只读的 `EAS_IMPORT` 课次（设计已改为只能用手动课）；③ 迁移测试没跑完整迁移链且没断言新加的 `groupId`/`hidden`；④ 登出测试等待了生命周期跟 `applicationScope` 一样长的 exam collector 导致 20 秒超时；⑤ 快照导入路径现在会写 `timetable_version` 但测试未播种兼容文件；⑥ 路径作用域断言前没清残留 Cookie。
- **修复与验证**：提交 `e134d974`（`test(android): align instrumentation tests with v20/v21 contracts`），绿色 CI run `44683601896`（提交说明记录已在隔离 API 35 模拟器验证 app 979/979、component 7/7、hitauser 11/11、style 8/8）。
- **预防**：改数据写入契约（软隐藏、只读来源、版本快照）时必须同 PR 更新受影响的仪器测试预期；迁移测试跑全量迁移链，不测缺中间迁移的跳级路径。历史 run `40458469633`（`733681c6`，2026-10-27）报的 `migration from 14/15/16 to 18 required but not found` 也是同类迁移测试/路径未同步问题。

### 3.4 `room-testing` `MigrationTestHelper` 序列化版本冲突（已定为硬约束）

- **失败记录**：run `40173913593`（2026-10-25，分支 `test/room-upgrade-paths` `b28f02e3`「覆盖已发布数据库版本升级到当前版本」）。
- **报错签名**：`java.lang.AbstractMethodError: abstract method "kotlinx.serialization.KSerializer[] kotlinx.serialization.internal.GeneratedSerializer.typeParametersSerializers()"`，导致测试失败与进程异常。
- **根因与现状**：`androidx.room:room-testing` 传递依赖 `kotlinx-serialization 1.8`，与应用经 lifecycle 锁定的序列化版本冲突，设备运行期接口方法签名不匹配。`room-testing` 已从仓库移除并写入 [测试硬约束](../testing/README.md) 第 3 条：禁止使用 `MigrationTestHelper`，改用 `createLegacyAppDatabase` 自建旧库升级。

### 3.5 Android 设备端第三方库能力差异与反射签名漂移（附件解析）

- **失败记录**：2026-10-27 附件重构相关分支的多个 run（如 `40461400291` `3aff9859`、`40465909446` `2c4c42f6`）。
- **报错签名**：
  - `org.apache.poi.ooxml.POIXMLException: java.lang.RuntimeException: http://xml.org/sax/properties/declaration-handler`（栈顶 `org.apache.poi.xslf.usermodel.XMLSlideShow.<init>`，解析 PPTX 时）；
  - `NoSuchMethodException: cn.limpu.hita.agent.attachment.DocumentTextParser.parseDocx [class java.io.File, interface kotlin.jvm.functions.Function0]`（测试反射调旧签名方法）；
  - `ClassCastException: ChatAttachmentResult$Failure cannot be cast to ...ChatAttachmentResult$Text`（解析在设备端失败后测试仍强转 Text 结果）。
- **教训**：桌面 JVM 上 POI 能正常走的 SAX 配置在 Android 内置 SAX 解析器上不支持；反射调用内部方法时编译器不校验签名，签名一改运行期才炸。**POI/文档解析改动必须跑设备端仪器测试**（JVM 单测覆盖不了），测试优先直接调用方法而非反射。

### 3.6 Hilt EntryPoint 与测试自定义 Application 不兼容

- **失败记录**：run `40492630300`（2026-10-27，`codex/eas-repository-injection` `0db5d26c`「refactor: inject EAS repository dependencies」）。
- **报错签名**：`ClassCastException: Cannot cast cn.limpu.hita.DaggerHApplication_...$SingletonCImpl to ...EasRepositoryWiringEntryPoint`，以及 `ExecutionException: IllegalStateException: Given component holder class ...BackgroundTermConsumerHarness$IsolatedApplication does not implement interface dagger.hilt.internal.GeneratedComponent...`。
- **教训**：改动 Hilt 注入装配 / `EntryPointAccessors` 入口接口后，自定义测试 Harness 的 `IsolatedApplication` 若替换了 Application，就可能不是 Hilt 生成的组件持有者，取 EntryPoint 强转直接崩。改 DI 装配后必须跑涉及 `EntryPointAccessors.fromApplication` 的全部仪器测试。

### 3.7 后台线程 `setValue`、协程/Room 取消异常导致整个测试进程崩溃

- **失败记录**：
  - run `40165736104`（2026-10-25，分支 `chore/ci-device-tests` `a4f603c2`「CI 在模拟器上运行全部设备测试」）：`IllegalStateException: Cannot invoke setValue on a background thread`（`LiveData.assertMainThread`）——CI 扩到全量设备测试后首次暴露后台线程改 LiveData 的问题。
  - run `48474121225`（2026-12-10 `main` `aabcc9a2`）与 run `49303881031`（2026-12-14 PR `8a23e7f9`，`hitauser` 模块）：`RuntimeException: Exception while computing database live data`（内部为协程取消 `JobCancellationException`），随后 `Test run failed to complete. Instrumentation run failed due to Process crashed`（崩溃进程分别为 `cn.limpu.hita.diag` 与 `com.limpu.hitauser.test`）。
  - run `40171621896`（2026-10-25，分支 `fix/pending-confirmation-recovery` `333b4882`）：除断言失败外还出现 `Could not load test results from '.../TEST-emulator-5554 - 15-_app-.xml'`（测试进程中途崩溃导致 XML 结果文件不完整/读取失败）。
- **教训**：
  - `LiveData` 更新必须主线程 `setValue` 或后台 `postValue`；长期存活的全局 collector（如 `applicationScope` 里的 Room 观察者）在测试关库/取消作用域时若把取消异常漏成未捕获异常，会**杀死整个 instrumentation 进程**——后面的测试根本没跑，Gradle 还会报 XML 加载失败。
  - 看到 `Process crashed` 或 `Could not load test results` 时，不要只看 `There were failing tests` 汇总，要下载 `device-test-results` 里的 `logcat` 找 `FATAL EXCEPTION` 栈。

### 3.8 UI 组件未完成渲染、时序竞争与模拟器图形栈报错（历史最高频类型）

> **检索提示**：如果你的报错也是 `AssertionError: Timed out waiting for ...`（特别是 `MoreDirectoryE2eTest` 或带 `unread=true` / 状态文案的断言），**先读第 2 节排除 `UiAutomation` 节点缓存未刷新 `stateDescription` 的情况**，再按本节排查界面渲染/挂载慢——两类故障表面报错文本相同但根因与修法完全不同（本节是界面没渲染出来，第 2 节是生产已渲染但测试读到缓存旧值）。

- **高频重复历史簇（均实测出现在多次 CI 失败日志中）**：
  - `Expected real timetable component state was not rendered`：runs `48453319600`（`df0453e7`）、`48107124322`（`c4aff705`）、`40479103471`、`40477319428`、`40473148659`、`40468349727`、`40455792368`（10-27 多个重构分支反复出现，直到 12-10 `df0453e7`、12-08 `c4aff705` 仍出现）。
  - `Main did not render its timetable tab`：runs `41099740345`（`9b7af217`）、`40630959587`（`bb6f767c`）、`40624655203`（`3fa77078`）、`40511968025`（`ecdd736c`）；`Expected click: 添加作业 was not visible` / `Expected homework UI node was not visible`：runs `41096879401`（`5ba4ee40`）、`41093916154`（`dd9dd773`）。
  - 上述很多日志同时出现模拟器图形错误 `ERROR | Failed to find ColorBuffer: xxx` 与 `Failed to bind to texture: invalid color buffer`。
- **规律与教训**：这类失败大量重复出现在不同 PR 上，部分在后续测试/夹具或组件挂载逻辑调整后消失（如 `Expected real timetable component state was not rendered` 在 `e134d974` 等对齐测试后减少）。**单次在本地跑绿一个组件测试完全不能证明它在 CI 全量模拟器套件（串行上千个测试、共享进程、CPU 负载高）里不抖**——修复这类问题时要在模拟器上多次循环验证，而不是跑一次变绿就宣布修好。

### 3.9 跨测试状态泄漏（纯文档提交也被打挂的真实案例）

- **失败记录**：
  - **run `42613393236`（2026-11-09，`main` `864ca2b4`，提交标题是 `docs: 补全 3.2.0 测试版更新日志（自 3.1.2 起）`）**——纯文档提交在 CI 红！报错为 `未登录时必须至少显示 2 个本地 Tab；实际 [更多]` 与 `TimeoutCancellationException: Timed out waiting for 10000 ms`。
  - run `43628785322`（2026-11-14，PR `14f14a78`）：连续出现 `expected:<FAILED> but was:<SUCCESS>`、`未登录时底栏必须存在「时间表」入口`、`未登录时必须显示今日/时间表/更多；超时 45000ms 后实际 [更多]`、`expected:<NAVIGATION> but was:<HOMEWORK>`。
- **教训**：CI 的 `app` 模块仪器测试在**同一台模拟器、同一个共享 app 进程**里串行跑上千个测试，若前一个测试留下的 `SharedPreferences`（如 `optional_tabs`、登录 token、主题偏好、当前 Tab 索引）或后台 Activity/弹窗没有彻底恢复，后一个测试就会读到「不是本测试种下的状态」（例如默认应显示「今日/时间表/更多」却只剩「更多」）。**纯文档提交遇到 CI 红，先怀疑既有测试抖动/状态泄漏或工作流检查，不要慌着回滚文档，也不能直接把锅甩给环境不重查**——用 `gh run view` 看失败类是不是本次改动根本碰不到的测试。

### 3.10 状态机、写入原子性与异步竞态断言失败（真逻辑 bug）

历史日志中还有一批明确的生产逻辑/契约测试失败，不能当 flaky 重跑：

- **过期会话/异步结果归属**：run `42450457956`（`470b4c9c`）`MainViewModelInstrumentedTest` `expected:<1> but was:<0>`（旧会话/账号的异步结果影响了新会话状态）。
- **课表写入原子性与并发保护**：run `40167097823`（`c7dd1fe4` `TimetableScheduleWriteAtomicityTest` 期望 `已重命名` 被覆盖成 `秋季课表`、`structureFailureLeavesStoredStructure...` 失败）；run `40201120033`（`3451c895` `TimetableEventWriteAtomicityTest` `extensionFailureRollsBackNewSubject...`、`staleCallerCannotShorten...` 等 4 项）——当时全库原子写入/旧快照覆盖逻辑确有缺陷，由开发修复后转绿。
- **协程生命周期与迟到结果**：run `40261668427`（`791a5ca2` 考试查询 ViewModel clear 后仍发出旧结果、重入刷新归属错误 3 项）；run `40284404402`（`00a2c776` 空教室默认周次迟到结果覆盖用户选择 `The next term's default week has not arrived` 等 4 项）。
- **时间精度差异**：run `40458965597`（`17b652a9`）`expected:<1772409617013> but was:<1772409600000>`（期望精确毫秒，实际被截断到秒/归一化精度差 1713ms）。

### 3.11 编译错误（`assembleDebug` 查不出来）

- **测试源码构造签名未同步**：run `40458607673`（2026-10-27 `fe217541`）——`compileDebugAndroidTestKotlin` 失败：`ChatAttachmentLegacyBoundaryTest.kt:23:39 None of the following candidates is applicable: constructor(application: Application, easPreferenceSource: EasPreferenceSour...)`。生产类构造参数改了，`src/androidTest` 里直接 `new`/构造实例的测试没同步；本地只跑 `assembleDebug` + JVM 单测完全编译不到它。
- **字符串资源引用名写错**：run `38038424681`（2026-10-10 `main` `e6021960`「fix: 下载完成后自动唤起安装」）——`compileDebugKotlin` 失败：`ApkInstallReceiver.kt:53:46 Unresolved reference 'install_apk_unreadable'`、`ActivityUtils.kt:563:55 Unresolved reference 'install_starting'`。代码里引用的 `R.string.*` 名称在 `strings.xml` 中不存在（合并或改名时丢了资源），本地没编译直接推了 `main`。

### 3.12 日志过期无法核实的历史 run（如实留档）

- run `31247143866`（2026-08-08，`main` `5f237afa`「feat: notice center (client + list UI + startup...)」）：`gh run view --json jobs` 显示旧 `build-and-test` job `conclusion=failure`，但 step 结论列表未保留失败步骤名；拉取整 run 日志返回 `rc=1`，单 job `/logs` 接口返回 151 字节错误体（日志已过期）。**根因不可考，不编造**。这也说明排查 CI 失败必须趁早留档。

---

## 4. CI 流程易错细节清单

以下每一条都对照当前仓库的 `.github/workflows/android-ci.yml`、`scripts/ci/` 脚本、`app/build.gradle`、`gradle.properties` 或本次实测核实过。

### 4.1 触发与并发规则（为什么有些代码没跑过 CI 就进了 `beta`）

1. **`push` 只监听 `[main, beta, master, dev]`**：推 `feat/xxx`、`fix/xxx` 等特性分支到远端**不会触发 CI**；CI 对特性分支只在 **`pull_request` 事件**（不限目标分支）触发。`push` 监听 `beta` 是 2026-12-27（`54a2e29e`）才加入的配置。所以「本地把未开 PR 的特性分支合进 `beta` 再推 `origin/beta`」会让远端 CI **第一次**跑这些代码——本次 `dd100a5f` / `68ad492c` 正是这样把未测过的测试推红 `beta` 的。想提前用 CI 验证：开 PR（或推临时 PR 分支开 draft PR），不要拿 `beta` 当第一次试运行的场所。
2. **`concurrency` 设了 `cancel-in-progress: true`**：`group` 为 `android-ci-<workflow>-<PR号或ref>`。同一分支/同一 PR 上快速连续 push 会把前一次运行取消为 `cancelled`。**`cancelled` 不是 `failure`**，被取消的 run 不能当作通过证据；也不要用连推把红 run 顶掉就当问题消失了。
3. **安全权限**：workflow 用 `pull_request` 而非 `pull_request_target`（不可信 PR 不会在特权上下文执行），`permissions: contents: read`，fork PR 的 Gradle 缓存 `cache-read-only` 为 `true`。fork PR 没有私有 secret `ATRUST_SDK_AAR_BASE64` 时不注入 `app/libs/SangforSDK.aar`，走 `ATRUST_SDK_ENABLED=false` 分支——排查 fork PR 的 aTrust 相关编译差异时注意这点，不要为了 CI 把私有 AAR 提交进仓库（资源清单检查也会拦截未登记二进制）。

### 4.2 Job 拆分与脚本执行细节

4. **四个 job 独立并行**：经常 3 绿 1 红（本次就是 `Repository checks`、`JVM tests`、`Debug build` 全绿，只有 `API 35 instrumentation` 红）。先看失败的是哪个 job，别把所有 CI 红都当成单测挂。
5. **`API 35 instrumentation` 把 4 个模块放进同一条 `./gradlew` 命令跑**：`scripts/ci/instrumentation.sh`（`set -euo pipefail`）执行 `./gradlew :app:connectedDebugAndroidTest :component:connectedDebugAndroidTest :hitauser:connectedDebugAndroidTest :style:connectedDebugAndroidTest --console=plain --no-daemon --no-parallel --stacktrace`。Gradle 实际执行顺序受项目依赖拓扑影响，**不等于命令行书写顺序**——实测 run `52541864998` 日志中 `:component`（14:33:34）、`:hitauser`（14:33:56）、`:style`（14:34:10）先执行，`:app`（14:38:45）后执行，最后只有 `:app:connectedDebugAndroidTest` 标 `FAILED`，脚本因 Gradle 返回非 0 退出。所以看到设备 job 红不能假设「其余模块都没跑」也不能假设「其余模块都跑过了」，要看日志里各模块 `Task :xxx:connectedDebugAndroidTest` 与 `FAILED` 标记；本地修完后应确认 4 个模块的测试 XML 都实际产出。
6. **job 超时上限**：`repository-checks` 10 分钟，`jvm-tests` / `build` 30 分钟，`device-tests` **45 分钟**。目前全量设备测试一次约 20–25 分钟，若新增大量慢测试/网络等待测试接近上限会被 runner 强杀（`timed_out`），表现为半截 XML 或 `Process crashed` 之外的超时取消。
7. **模拟器 acceleration（`scripts/ci/enable-kvm.sh`）只在 Linux 跑**：脚本判断 `uname -s != Linux` 直接 `exit 2`，不要在本机 Windows/macOS 手动跑它。

### 4.3 编译、单测与缓存陷阱

8. **`assembleDebug` + `testDebugUnitTest` 完全覆盖不到 `src/androidTest`**：既不编译测试 APK（抓不到测试构造签名不匹配），也不跑仪器断言。改了 `src/main` UI 或 `src/androidTest` 后，推送前至少跑 `:app:compileDebugAndroidTestKotlin`（或 `assembleDebugAndroidTest`），并实际运行受影响的仪器测试类。
9. **`testDebugUnitTest` 的 `UP-TO-DATE` 与 build-cache 可能让旧 XML 留在目录里**：`gradle.properties` 开了 `org.gradle.caching=true`。在共享构建目录里，如果 `testDebugUnitTest` 显示 `UP-TO-DATE` 或 `FROM-CACHE`，`build/test-results/testDebugUnitTest/` 里可能留着已删除测试类的旧 XML（本次实测发现多出 1 个旧 XML 文件，或 mtime 是几天前的缓存解包文件）。要拿准确通过数时，跑 `:app:cleanTestDebugUnitTest :app:testDebugUnitTest`（只清测试结果重跑测试，不重编 Kotlin，热缓存下约 1 分钟），再核对 XML 的 mtime 都是本次新生成的。
10. **测试任务的统计口径**：`style` 的 `testDebugUnitTest` 是 `NO-SOURCE`（`style` 的测试在 `androidTest`）；`timetable-core` 是纯 JVM 模块跑 `:timetable-core:test`（不在 `testDebugUnitTest` 里），CI `JVM tests` 已单独跑它。
11. **可选联调开关在 CI 默认跳过**：`mockJw` 默认不传（8 个 MockJW runner 共 131 项设备测试在 CI `skipped`）；`benbuPublicEntry` 默认不传时 `BenbuWebEntryInstrumentedTest` 等公开入口用例也显示 `SKIPPED`（run `52541864998` 日志可见 `publicEntryShowsAuthenticationBeforeAnySubmission ... SKIPPED`）。所以 CI 进度行里的 `(135/136 skipped)` 是上述条件跳过的总和，**跳过不等于通过**，看到几百项 `completed` 但 `skipped` 很大时不要误以为测试缺失；本地传 `mockJw=true` 时若本机 18765 MockJW 服务没启动，测试是**失败**而不是跳过。

### 4.4 设备测试安装、卸载与进程残留（本次实测踩坑）

12. **AGP `connectedDebugAndroidTest` 跑完会自动卸载测试包与目标包**：所以在 `connectedDebugAndroidTest` 之后再执行 `adb shell am instrument` 会报 `Unable to find instrumentation info`（本次误把这个报错当成测试跑完循环，出现 1.5 秒「跑完」5 次的假现象）。想用 `am instrument` 循环测稳定性，先用 `:app:assembleDebug :app:assembleDebugAndroidTest` 编译，再用 `adb install -r -t` 安装两个 APK 并确认输出 `Success`。
13. **Gradle 的 `installDebug` / `installDebugAndroidTest` 在模拟器有残留测试进程或包安装会话时会卡死超时**（本次实测卡过 400s+）：改用 `assemble` 打包 + 系统 `adb install -r -t`（单命令加 `timeout` 控制），安装前 `adb shell am force-stop` 两个包，并确保 `adb` 连接正常。
14. **杀 PC 上的 Python/`am` 客户端不会停掉模拟器内的测试进程**：残留的 `cn.limpu.hita.diag.test` instrumentation 进程会一直持有 ActivityManager instrumentation 锁，后续 `am instrument`、安装、甚至 `adb` 查询全部排队卡死。中断循环必须用 `try/finally` 在设备侧执行 `am force-stop cn.limpu.hita.diag.test` 和 `am force-stop cn.limpu.hita.diag`；发现 `adb shell date` 返回空或模拟器异常时，宁可干净重启专用测试模拟器。

### 4.5 时区、时钟与网络回调

15. **CI runner 时区是 UTC，本机常是 `Asia/Shanghai`**：所有日期/周次/学期范围比较必须固定时区基准并区分归一化边界与原始时间戳（见 3.2 节）。
16. **测试与真实时钟耦合**：如 `MiniCourseResolverTest`「15 分钟内即将开始」边界用例（历史 run `44326696601`）及跨午夜时间比较，在 CI 负载高、执行跨秒/跨分钟时容易翻车；测试里应注入固定时钟，少依赖 `System.currentTimeMillis()` 瞬时值。
17. **测试内 App 会访问真实外网接口**：`MainActivity` 启动时会异步触发公告拉取（`/api/notices`）与更新检查。CI 网络连不上 `api.hita.limpu.cn` 时通常几百毫秒就失败回调（本次 logcat `AppNoticeCenter: fetch failed`），但**回调时机不固定**（网络好的时候可能几秒后才返回）。若回调里触发弹窗、状态刷新或标记已读，就可能和测试中途的断言竞争。写涉及主界面状态/弹窗的测试时，要隔离这些异步入口（关闭/隔离对应 presenter、seed 稳定缓存）或等状态稳定后断言。

### 4.6 Compose 无障碍语义与 UiAutomation 缓存陷阱（本次失败的真正根因，详见第 2 节）

18. **`stateDescription` 在测试里偶发读到 `null` 时，先排除 UiAutomation 节点缓存陈旧，不要急着改生产 Compose 语义**：
    - 本次把应用运行时合并语义树（`SemanticsOwner.getRootSemanticsNode()`，子节点必须用 `getChildren$ui_release(true, false, false)` 取合并子树——无参 `getChildren()` 默认 `mergingEnabled = false` 展开的是未合并子树）打印出来，底部「更多」对应节点同时具备 `contentDescription=[更多]` 与 `stateDescription=有未读公告`；反汇编 Compose `1.9.4` 的 `populateAccessibilityNodeInfoProperties` 也确认它会调用 `getInfoStateDescriptionOrNull`（读 `node.getUnmergedConfig()`）写入 `setStateDescription`，**生产语义生成完全正常**。
    - 但测试反复遍历 `instrumentation.uiAutomation.rootInActiveWindow` 时，底栏常驻「更多」节点的 `contentDescription` 能读到 `更多`、`stateDescription` 却一直是 `null`；根因是客户端 `UiAutomation` / `AccessibilityInteractionClient` 节点缓存对「文字、坐标、选中态都不变、只有 `stateDescription` 从 null 变为有值」的增量更新未及时刷新到已缓存节点（顶栏抽屉汉堡按钮是每次打开抽屉新出现的节点，首次进缓存就带 `stateDescription`，所以从不出现这个现象）。
    - **正确做法**：在测试读取 `stateDescription` 前对目标节点（及向上 2 级祖先链，兼容文字/描述在子节点、状态在父节点的布局）调用公开 API `AccessibilityNodeInfo.refresh()`（API 18+）强制从应用源头刷新该节点，再比较 `stateDescription`；同时 `stateDescription` 属性本身仅 API 30+ 支持，相关用例保留 `@SdkSuppress(minSdkVersion = 30)`（本仓 `MoreDirectoryE2eTest` 已带）。
    - **排查纪律**：先区分「生产语义没写进去」还是「测试读的是旧缓存」。本次前期一度在 `MainTabBar.kt` 尝试 4 种外层语义/修饰符重排（外层 `Box` 包裹、`mergeDescendants` 单块、`clickable` 替代 `selectable` 等）全部无效，改回原版 `MainTabBar.kt` 只在测试侧加 `refresh()` 后 25/25 全过——**没有验证生产侧输出前就改生产 UI 结构，既掩盖不了测试缓存问题又引入无意义布局改动**。

### 4.7 Python 门禁、资源索引与分层基线

19. **`check_android_resources.py` 检查的是 Git 暂存区（index）的 blob**：本地改了受控资源但没 `git add` 时它查的是旧内容；CI checkout 里 index==HEAD 才会查到最新。提交前确保受控文件已暂存，新增受控资源同步更新 `scripts/android_resources.json`。
20. **分层检查不带 `--base-ref` 只查当前状态**：CI 传 `--base-ref`（PR 取 base SHA，push 取 `before` 且新分支全 0 回退 `origin/main`），要求 `scripts/layer_allowlist.txt` 只减不增。本地推送前必须跑 `python3 scripts/check_repository.py --base-ref origin/beta`（Windows `python3` 不在 PATH 时用 `python`）。
21. **仓库检查器在 `docs/README.md` 存在时检查文档索引**：`docs/` 根目录直属 `.md`（除 `README.md` 和 `document-inventory.md`）必须被 `docs/README.md` 用真实 Markdown 链接引用；「现行有效」二级标题区不得链接归档路径或带「历史归档」横幅的文件；删掉该标题会报错。新加 `docs/` 根目录文档记得在 `docs/README.md` 现行区加链接（放 `docs/experience/` 等子目录的文件不在这项根目录检查范围内，但仍建议在索引登记方便查找）。
22. **Windows 本地 Python 自测与 CI 差异**：`scripts/test_check_repository.py` 中有 symlink 测试（本机无 symlink 特权时报 `WinError 1314`），Linux CI 上可正常执行通过——本地跑自测看到这项错误时按环境限制记录，不要误判成逻辑回归，也不要删这个测试。

### 4.8 日志/产物保留期与历史 job 命名

23. **保留期（`android-ci.yml` 明文配置 + 实测过期验证）**：
    - `device-test-results`、`unit-test-results`、`hita-debug-apk`：`retention-days: 14`；
    - `emulator-diagnostics`：`retention-days: 7`（只有失败时上传，文件为 `/tmp/hita-ci-diagnostics/emulator.txt`）；
    - GitHub 运行日志约 **90 天**（实测 2026-08-08 的 run `31247143866` 在 12-29 已拉不到日志正文）。
    - **结论**：CI 一红就先把失败 XML/logcat 或失败 job 日志存到本地临时目录再慢慢分析；拖超过两周连 XML 都下载不到。
24. **历史 job 名称随时间变过**：2026-10-25 之前的失败 run 里 job 名是 `build-and-test`、`pdf-resources`（设备 PDF 测试曾在独立 `pdf-resources` job 跑），2026-10-25 改为 `device-tests`，后来才改名为现在的 `API 35 instrumentation`；`main` 与 `beta` 工作流结构也有差异（`54a2e29e` 合并分发仓前后）。查老失败记录时不要只按现在的 job 名过滤。

---

## 5. 追加案例的统一模板（修复后回填复制此块）

每次 CI 失败修复后，在本文「第 3 节 历史与典型案例库」找到对应类别追加一条（没有对应类别就新建 `3.x` 小节，并到 `docs/experience/README.md` 的 CI 专库表补一行类别名）；同时如果是新的流程坑，在「第 4 节 CI 流程易错细节清单」补一条。复制下面格式：

```markdown
- **案例（YYYY-MM-DD，分支 `分支名` / PR #N，run `<runId>`，commit `<短 SHA>`，job `<job 名>`）**：
  - 报错签名：`<异常类/测试全限定名或 Gradle 任务> + 关键报错原文一行>`。
  - 根因：<一句话根因；标明「已用日志/本地复现实证」或「推断（证据：…）」，不要把未验证猜测写成定论>。
  - 为什么之前没拦住：<未开 PR 直推 beta / 只跑了 assembleDebug+JVM / 单次本地通过掩盖 flaky / 未加 --base-ref / 状态跨测试泄漏等>。
  - 修复与验证：<修复提交或改动要点；本地跑了哪些命令、多少次循环、XML 实测结果；若只跑了部分检查如实写剩余未验证项>。
```

**回填红线**：禁止写「重跑了一次 CI 绿了就已修复」（偶发问题没消除根因还会再挂）；禁止伪造没跑过的本地循环次数；禁止删除失败测试来让 CI 变绿（遵守 [测试硬约束](../testing/README.md) 第 2 条，确需改测试契约时说明业务依据与替代覆盖）。
