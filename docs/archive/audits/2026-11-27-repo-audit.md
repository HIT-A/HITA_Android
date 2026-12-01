# 仓库审计与修复记录（2026-11-27）

分支 `refactor/repo-audit`（自 `main`）已于 2026-11-27 通过 `91f19838` 合并并推送至 `main`。范围为整个仓库：`app`、`hitauser`、`component`、`style`、`timetable-core`、`scripts`、`docs` 与构建配置。以下正文保留审计时的事实；其中“正式版本仍是 3.3.1”已被 3.3.2 发版更新取代。

本报告的每条发现只有三种状态：**已修复**（附 commit）、**不修**（附理由与影响）、**待验证**（附具体缺口）。P0/P1 条目全部为「已修复」或「不修（不可修证据）」。

## 一、已修复

| # | 级别 | 发现 | 影响 | 修复 |
|---|---|---|---|---|
| 1 | P1 | `SubjectDao.getSubjectById` / `TimetableDao.getTimetableById` 声明为**非空** `LiveData`，但 Room 单行查询无行时投递 `null`（生成的 `SubjectDao_Impl` 存在 `_result = null` 分支） | 非空类型让 Kotlin 把调用方判空视为恒真并从字节码移除：删除课程后 `SubjectViewModel.subjectObserver` 的 `subject != null` 消失，观察器直接解引用即 NPE；同页课表观察器同样失效 | `a76681f8` 按 Room 契约把两条单行观察链改为可空，并对齐 `SubjectPageInputs`、`SubjectViewModel`、`EventItemViewModel`、`TimetableDetailViewModel`；设备测试又暴露同源的第二处：课表行被删后页面仍持有已删除的 `Timetable`，已在 `timetableObserver` 收到 `null` 时清空 |
| 2 | P1 | `CourseReminderWorker` / `ExamReminderWorker` 是自调度的一次性链，`doWork` 内任一异常会让 WorkManager 判失败且不重跑 | 一轮数据库或通知异常即永久断链，用户此后收不到课程/考试提醒，且无任何恢复入口 | `91850267` `doWork` 包住整轮计算，异常时按默认间隔重排下一次；重抛 `CancellationException` |
| 3 | P1 | `CourseReminderWorker.getTodayEventsSync` 只把时、分归零，秒/毫秒沿用当前时刻，今日窗口起点落在 `00:00:00.345` | 恰好在 `00:00` 开始的事件（跨天事件、手填 0 点）被排除在「今天」之外；桌面小组件与今日页共用该窗口 | `c46d31e5` 抽出 `todayWindow()` 一并清零秒/毫秒 |
| 4 | P1 | `UserLocal.setGender` 写成 `if (gender == "MALE") MALE else FEMALE` | 设置页提供「其他」，保存 `OTHER` 后每次读取都被改写成 `FEMALE`，用户选择被永久覆盖且无法察觉 | `7c0401f0` 显式映射 MALE/FEMALE/OTHER，未知值仍回退 FEMALE；同步修正把该缺陷当契约的既有测试 |
| 5 | P2 | `CourseReminderStore.getReminderMinutes()` 直接 `leads.first()` | 提前量档位缺失时抛 `NoSuchElementException` 进入设置页 | `69649b4d` 改为 `firstOrNull() ?: DEFAULT_LEAD_MINUTES` |
| 6 | P2 | `AdditionalWebSource` 讲座条目解析对缺失字段整条 `return null` | 单条讲座缺字段会让整页列表少数据；对爬取型来源应尽量保留条目 | `71cca87d` 缺字段降级为空串，只丢失该字段 |
| 7 | P2 | 时间/日期格式化使用设备默认 `Locale`（`SimpleDateFormat`、`String.format`） | 泰语（佛历）等区域会输出 `2569` 这类年份、阿拉伯语区域输出阿拉伯-印度数字，污染机器可读的课表时间与日期 | `6742d32e` 机器可读格式固定 `Locale.ROOT`；用户可见显示格式保持本地化 |
| 8 | P2 | `PopUpCheckableList.setListData` 把 `MutableList<ItemData<T>>` 强转成 `ArrayList<ItemData<T?>>` | 依赖具体实现类的 unchecked cast，类型参数不一致 | `a6d4f574` 直接构造本类型列表，行为不变 |
| 9 | P2 | `SubjectRepository.getSubjectColors` 与 `getSubjectById` 实现相同；`EventItemDao.getEventsDurin` 是 `getEventsDuringSync` 的拼写副本 | 零调用方的重复声明，误导后续维护 | `772d53fc` 删除 |
| 10 | P2 | `TimetableRepository.getTimetableByEasCode`、`getRecentTimetable`、`TimetableDao.getTimetableByEASCode`、`getTimetableClosestToTimestamp` 均无调用方；`getCurrentWeekOfTimetable(null)` 还先观察一张必然为空的课表再返回常量 1 | 死代码 + 一次无意义 Room 观察 | `f014b863` 删除死方法，`termItem == null` 直接返回 `MutableLiveData(1)` |
| 11 | P2 | `FileProviderUtils` 保留整套「Uri → 文件路径」解析代码（184 行），全仓库零调用方 | 无触发路径的死代码，却暴露任意 URI 路径拼接的维护风险 | `93671402` 删除 |
| 12 | P2 | `BaseActivity` / `HiltBaseActivity.setToolbarActionBack` 零调用方 | 死代码 | `ad95d4df` 删除 |
| 13 | P2 | `ShenzhenTimetableWebSource` 保留未被调用的学期起始日期探测 | 死代码，且易被误认为深圳校区的有效数据源 | `c600362e` 删除 |
| 14 | P2 | 根目录残留已执行完毕的 `migrate_remaining_logs.sh` | 一次性迁移脚本混在仓库根，误导后续维护者 | `a2f33922` 删除 |
| 15 | P2 | `docs/audit/2026-11-14-ios-android-feature-diff.md` 中今日页代码引用已失效 | 审计文档指向不存在的位置，复核时误导 | `ce11fbae` 修正为现存符号 |

## 二、不修

| # | 发现 | 理由 |
|---|---|---|
| 1 | `LocalUserRepository.getLoggedInUser()` 返回非空 `UserLocal`，未登录时字段全为 null | 契约由 `isValid()` 承担，全部调用方在读取前已判空；改为可空会波及 hitauser 全部调用方，属接口契约变更，超出「只修缺陷」边界 |
| 2 | `TimetableAgentEngine` / `SubjectReadmeAgentEngine` 与聊天 `ReActTool` 两套工具接口并存 | 二者是可复用领域引擎与聊天会话层的分层，不是重复实现；合并会改变架构 |
| 3 | `EventEditHistoryStore` 等 `RoomDatabase.withTransaction` 内部分支的编译器告警（条件恒真/恒假） | 告警来自 Room 生成代码与 Kotlin 空类型推断的交互，当前分支防护无害；修改需重构事务边界，风险高于收益 |
| 4 | `gradle/libs.versions.toml` 依赖版本 | 无已确认 CVE 证据，按边界清单不动 |
| 5 | 已发布 Room schema JSON（`app/schemas/`） | 只能新增，历史 schema 是升级测试的输入 |
| 6 | `README.md` 与其它文档中的版本徽标、「最新版本」文字 | 本轮为本地测试包，正式版本仍是 3.3.1，文档保持 3.3.1 |
| 7 | 门禁脚本硬编码 `python3`（`code_consistency_check.sh`、`project_health_check.sh`、`README_DEV.md` 复现命令同） | Windows 的 Git Bash 不带 `python3`（实测 `no python3 on PATH`），脚本在任何 PATH 配置下都返回 127/9009；属跨平台脚本可用性问题，改脚本或文档会触碰本轮「不动 CI/脚本约定」边界，故记录不修并给出本机绕行方式（见第四节）。功能修复不受影响 |

## 三、待验证

| # | 项 | 缺口 |
|---|---|---|
| 1 | 单行 LiveData 可空化（#1） | 已补两条仪器用例 `deletedSubjectRowResetsScreenInsteadOfCrashing`、`deletedTimetableRowDropsScreenTimetableInsteadOfCrashing`，在 API 35 模拟器上直接投递 `null` 覆盖崩溃路径；真实设备删除手势仍需人工点一次 |
| 2 | 提醒链异常防护（#2） | 需真机注入异常或断网观察下一轮是否重排；无可用自动化注入点 |
| 3 | 性别「其他」往返（#4） | `UserPreferenceSourceInstrumentedTest` 需真机/模拟器执行 |
| 4 | 机器可读格式固定 `Locale.ROOT`（#7） | 需把设备语言切到泰语/阿拉伯语确认课表时间不错乱 |

## 四、验证口径

- 静态审查为主，逐条读实现、调用方与生成代码；关键结论用 `javap` 反编译字节码、读取 Room 生成的 DAO 实现确认。
- 门禁命令见仓库 `CLAUDE.md`：`./gradlew assembleDebug`、`./gradlew testDebugUnitTest`、`:timetable-core:test`、`:timetable-core:jar`、`python3 scripts/check_repository.py`、`./code_consistency_check.sh`、`./project_health_check.sh`。
- 本轮版本号：代码内 `appVersionNameValue = 3.3.2`（本地测试包用），文档保持正式版 3.3.1。
- 基线：本分支自本地 `main`（`89f97e2f`）拉出；本地 `main` 当时已领先 `origin/main`（`34f71ac1`）一个本地提交，属既有状态，本轮未改动 `main`、未合并、未推送。
- 实测结果（本机 Windows，JDK 21）：
  - `:app:assembleDebug :app:testDebugUnitTest :hitauser:testDebugUnitTest :component:testDebugUnitTest :style:testDebugUnitTest :timetable-core:test :timetable-core:jar` → BUILD SUCCESSFUL，用时 9m51s。
  - 单测汇总：app 1533 / hitauser 4 / component 7 / timetable-core 57，共 1601 项，0 失败 0 错误 1 跳过。`style` 无 JVM 测试源（NO-SOURCE），不计为测试证据。
  - `:component:testDebugUnitTest :timetable-core:test :timetable-core:jar` 以 `--rerun-tasks` 强制重跑 → BUILD SUCCESSFUL（45s），18:33 重新生成 7 / 57 项报告且全部通过，`timetable-core.jar` 同时产出。
  - 门禁脚本实跑（Git Bash 5.3.15）：`code_consistency_check.sh`、`project_health_check.sh` 均输出 `Repository checks passed…` 且退出码 0。
    - 前提：仓库脚本调用 `python3`，而本机 Git Bash 无此命令（实测 `no python3 on PATH`）。本轮用一次性 PATH shim（`python3` → `/c/Python314/python.exe`）满足脚本约定，未修改仓库文件；shim 已在收尾时删除。
  - 根目录 `app-debug.apk` 已替换为本轮产物：`cn.limpu.hita.diag`、versionCode 2026112712、versionName 3.3.2，sha256 `98583549…6ecbf8`，与 `app/build/outputs/apk/debug/app-debug.apk` 哈希一致；构建时间 19:41 晚于全部源码改动（最晚 19:30）。
  - 交叉核对：`aapt2 dump badging` 报 `versionName='3.3.2'`；dex 内可见 `C/api/notices?app_id=hita-android&app_version=3.3.2&build=2026112712`。
  - 仪器测试（API 35 / google_apis / x86_64 模拟器，`hita_test` AVD；关闭动画，与 CI 一致）：
    - `:component:connectedDebugAndroidTest` 7 项、`:hitauser:connectedDebugAndroidTest` 11 项、`:style:connectedDebugAndroidTest` 8 项，全部 0 失败。
    - `:app:connectedDebugAndroidTest` 全量 **1003 项，0 失败 0 错误**（重启后的干净模拟器，关闭动画）。
    - 过程记录：首轮全量跑出 988 项、2 项失败（`MainSwipeInstrumentedTest.committedSwipeLeavesExactlyOnePageVisible`、`DeletionHistoryDialogInstrumentedTest.restoredRowDisablesFurtherRestoration`，失败信息为「页面未在超时内切到目标页」的时序断言，与本轮改动无代码引用关系）。重启模拟器、关闭动画后单独重跑这两个类 9 项全部通过，随后全量重跑 1003 项全绿，判定为低内存设备上的时序抖动，非回归。
    - 新增两条回归用例 `deletedSubjectRowResetsScreenInsteadOfCrashing`、`deletedTimetableRowDropsScreenTimetableInsteadOfCrashing` 已在上述全量运行中通过。
  - `:style:verifyReleaseResources :style:assembleRelease --rerun-tasks --no-build-cache`（CI `build` job 的最后一步）→ BUILD SUCCESSFUL（1m20s）。
  - 本机无法执行 `scripts/ci/enable-kvm.sh`（脚本自身限定 Linux），该项属 CI runner 专属，未在本机测试。
  - 本机内存约束：整机 16GB、测试期间可用常低于 300MB，Gradle 与 Kotlin 守护进程各自 4GB 堆会把宿主压到 OOM（实测产生 `hs_err_pid*.log`）。本轮改用 JDK 21 + `--no-daemon --max-workers=1` + 收敛堆上限后稳定跑完；CI runner 内存充足，不受此限。
