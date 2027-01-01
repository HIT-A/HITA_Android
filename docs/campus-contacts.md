# 校园通讯录与 More 资源入口

本文说明从 iOS HITA-Aura 移植到 Android 的一校三区「校园通讯录」离线数据、搜索、界面与登录/校区隔离规则，以及「更多资源」入口和 More 页相关条目的可见性规则（移植源基线：iOS 仓库 `HITA-Aura` `main` 最新提交 `eeb081a167bda56a8ab65b979bf2256d2be59d06`，已用 GitHub API 核对其与远端 `main` 一致）。Agent 如何通过工具查询通讯录见 [agent.md](agent.md)，成绩/登录会话本身的规则见 [score-query.md](score-query.md) 与 [login-session-persistence.md](login-session-persistence.md)。

## 代码入口与数据流

- **入口与页面**：
  - More 一级目录模型：`app/src/main/java/cn/limpu/hita/ui/main/navigation/MoreNavigationModel.kt` 的 `MoreDirectory`；纯函数可见性策略：`MoreVisibilityPolicy.kt`（`MoreVisibilityPolicy` 与 `AcademicFunctionItem`）。
  - More 一级 Fragment：`NavigationFragment.kt`（注入 `EASRepository` 观察 `observeEasToken()`，经 `MoreVisibilityPolicy.topDirectories(loggedIn)` 渲染）。
  - 二级目录 Activity：`FunctionExtensionActivity`、`AcademicFunctionsActivity`、`CourseResourcesActivity`（页面标题为 `navi_course_resource_title` = 「更多资源」）、`SettingsFunctionsActivity`、`MoreFeaturesActivity`，共用组件 `NavigationWidgets.kt`（`NavigationGroup` / `NavigationRow` / `MoreDirectoryScaffold`）。
  - 校园通讯录页面：`app/src/main/java/cn/limpu/hita/ui/campus/contacts/CampusContactsActivity.kt`（含 `CampusContactsScreen`）与 `CampusContactsWidgets.kt`；在 `AndroidManifest.xml` 注册且 `android:exported="false"`。
- **数据与搜索（纯 Kotlin，不依赖 Android View）**：
  - 模型与 JSON 解析：`data/contacts/CampusContactModels.kt`（`ContactsCampus`、`ContactCategory`、`ContactTint`、`CampusContactsDirectory`、`ContactDepartment`、`ContactEntry`、`EmergencyHotline`、`ContactsSearchResult` 等）、`CampusContactsParser.kt`（`CampusContactsParser.parse`，严格区分 JSON `null` 与空串）。
  - 搜索与拼音：`data/contacts/CampusContactsSearch.kt`（`CampusContactsSearch.search`、`personSections`、`ContactsSearchIndex`）与 `ContactsPinyinTable.kt`（覆盖数据集全部 594 个汉字的默认音节表 + 多音姓氏/名字覆盖表，不依赖运行时 ICU 或新增第三方依赖）。拼音表离线由 `pypinyin` 生成默认读音，多音字覆盖表与 DFS 打分对齐 iOS `CampusContactsRepository`。
  - 缓存仓库：`data/contacts/CampusContactsRepository.kt`（`@Singleton`，`EnumMap` + 锁按校区各解码与建索引一次，线程安全）。
  - 内置资产：`app/src/main/assets/campus_contacts/shenzhen-contacts.json`、`harbin-contacts.json`、`weihai-contacts.json`——与 iOS `HITAAura/Resources/CampusContacts/` 对应文件**内容与字段完全一致**（统一 LF 行尾后的 SHA-256 与字节长度由 `CampusContactsDataTest` 钉死，兼容 Windows CRLF / Linux LF checkout；每个文件约 70–166 KiB 的 UTF-8 JSON，不属于二进制资源清单受管后缀）。

## 现行规则与行为

### 移植数据来源与校区映射

- 数据来自 iOS 最近 25 个提交内的通讯录/办事查提交（核心提交 `8059bb5` 首次内置三校区数据与搜索、`1c82fa5` 工作台入口调整、`7b1c588` 办事查扩展与深圳 JSON 补充、`6109c25` 与 `eeb081a` 界面微调），全部离线随包内置，不调用 iOS 后端接口。
- 校区映射唯一入口 `ContactsCampus.fromEastCampus`：

| Android 登录 `EASToken.campus` | `ContactsCampus` | 资产文件 | JSON `campus` / `campusTitle` | 规模（部门 / 条目 / 具名人） |
| --- | --- | --- | --- | --- |
| `SHENZHEN` | `SHENZHEN` | `shenzhen-contacts.json` | `shenzhen` / `哈尔滨工业大学（深圳）` | 27 / 303 / 286 |
| `BENBU` | `HARBIN` | `harbin-contacts.json` | `harbin` / `哈尔滨工业大学（校本部）` | 24 / 213 / 179 |
| `WEIHAI` | `WEIHAI` | `weihai-contacts.json` | `weihai` / `哈尔滨工业大学（威海）` | 17 / 126 / 110 |

### 「更多资源」入口与 More 页可见性（已与用户确认的两项边界）

- 更多页原「课程资源」改名为「更多资源」（`navi_course_resource_title` 改为 `更多资源`；内部资源搜索页标题仍用 `course_resource_title` = 「课程资源」，不受影响）。
- 「更多资源」内部只有一个 `NavigationGroup` 卡片：查询资源（公开课程资料，未登录可见）、提交课程资料 PR（公开资料贡献，未登录可见）、实用网址（`MoreVisibilityPolicy.showUsefulLinks`：仅登录显示），以及末尾的「校园通讯录」（电话图标 + 简介，`MoreVisibilityPolicy.showCampusContacts`：仅登录显示）。校园通讯录与上方条目在同一卡片 `Column` 内按 56dp 行高紧密相邻排列，不再单独用第二个 `NavigationGroup` 隔开；未登录时不显示实用网址与校园通讯录、不留空卡片。点击校园通讯录进入 `CampusContactsActivity`。
- 已确认的两项边界：
  1. 一级「教务功能」目录未登录整体隐藏，登录后显示（未登录 More 一级只显示课表管理、功能扩展、更多资源、设置，不留空目录页）。
  2. 单一校区/培养类型专属接口条目**保留原有校区/培养类型条件**，同时补齐未登录一律隐藏（修复未登录时 `EASToken.campus` 默认 `SHENZHEN` 导致深圳专属项误显示的问题）。

More 全量审计表（基线 `origin/beta` `2c862145`，所有校区相关项判断均查过目标代码）：

| 位置 | 条目 | 代码证据 | 现行规则 |
| --- | --- | --- | --- |
| More 一级 | 课表管理 | 本地 Room 课表与好友快照管理，`LoggedOutVisibilityE2eTest` 证明未登录可看本地课表 | 保持未登录可见 |
| More 一级 | 功能扩展 | 内含底部功能开关 | 保持未登录可见（内部按子项过滤） |
| More 一级 | 教务功能 | 7 个子项全部走教务数据 | **未登录隐藏整个一级入口**，登录显示 |
| More 一级 | 更多资源（原课程资源） | 含公开资料与登录专属子项 | 保持未登录可见（内部按子项过滤） |
| 功能扩展 | 深圳组：校园卡 / 静音舱 / 大学城图书馆 / 电子实验中心 | `CampusExtension.available`（依赖深圳 hitsz/dxcdp/utszlib/lab 会话） | 仅深圳且登录 |
| 功能扩展 | 本部组：校园卡 / 图书馆 | `CampusExtension.available`（本部 i.hit.edu.cn 与 lib.hit.edu.cn） | 仅本部且登录（不与深圳/威海项交叉） |
| 功能扩展 | 威海组：校园卡 / 图书馆 | `CampusExtension.available`（威海 sinojy 与 lib.hitwh.edu.cn） | 仅威海且登录（不与深圳/本部项交叉） |
| 功能扩展 | 评教（独立中间组） | `MoreVisibilityPolicy.showTeachingEvaluation`（深圳麦可思评教） | 仅深圳且登录，位于上方扩展组与底部功能组之间 |
| 功能扩展 | 底部功能 | 开关本地底栏；资讯开关内部 `MainTab.showsInfo` 已按登录过滤 | 保持可见 |
| 教务功能 | 考试安排 / 成绩查询 / 空教室 / 培养方案(深)或学分统计(其他) | EAS 教务查询（`ExamActivity`、`ScoreInquiryActivity`、`EmptyClassroomActivity` 的 `AcademicReloginButton`、`CreditStatsActivity`） | **未登录隐藏**，登录后三校区均显示 |
| 教务功能 | 个人成绩明细 | `ShenzhenGradeAnalysisActivity` 深圳专属接口 | 未登录隐藏；登录后**仅深圳校区**显示 |
| 教务功能 | 开放实验导入 | `canImportOpenLab()` 已要求威海 + 本科 + 登录 + 教学身份 | 已合规，不改 |
| 教务功能 | 课程目录 / 研究生课程目录 | `courseCatalogMode()` 仅深圳或威海研究生非空；未登录曾误显示 | 未登录隐藏；登录后维持 `courseCatalogMode()` 校区/培养条件 |
| 更多资源 | 查询资源 / 提交课程资料 PR | 跨三校区公开 HOA/HITCS 资料与公开 PR 贡献 | 保持未登录可见 |
| 更多资源 | 实用网址 | `UsefulLinksActivity` 按 `token.campus` 分三组且原已 `isLogin()` 隐藏 | 登录显示（维持） |
| 更多资源 | 校园通讯录（新增） | 本文档与 `CampusContactsActivity` | **仅登录显示**；登录后只显示当前账号所属校区 |
| 设置 | 课程提醒 / 实时课程（含子项）/ 使用统计 / 重置本地设置 | 本地 `TimetableRepository` / `CourseReminderStore` / `LiveCourseSettings` / 埋点偏好 | 保持未登录可见 |
| 设置 | aTrust 设置 | `ShenzhenATrustSettingsActivity` 深圳 VPN；原先只判 `campus == SHENZHEN` | 改为 `MoreVisibilityPolicy.showATrust`：构建含 SDK + **登录** + 深圳校区 |
| 侧边栏抽屉 | 主题、协议、公告、反馈、关于、账号头部 | `MainDrawer.kt` 无校区专属业务条目 | 不改 |

### 校园通讯录界面与交互规则（UI/UX 设计依据）

设计前已完成联网调研并参考以下成熟规范与案例：

- Material Design 3 Lists（`https://m3.material.io/components/lists/guidelines`）：主文本、辅助文本与操作位置在每行保持一致，标签简短、辅助信息限制行数，按逻辑顺序分组。
- Material Design 3 Search（`https://m3.material.io/components/search/guidelines`）与 Chips（`https://m3.material.io/components/chips/guidelines`）：大列表提供固定在顶部的搜索入口；用 filter chips 收窄结果范围。
- Employee Directory App 案例（`https://www.andreacourtin.com/user-experience/employee-directory-app`）：持久顶部搜索栏，筛选器紧邻搜索栏下方。
- 多伦多大学电话簿重设计（`https://easi.its.utoronto.ca/new-u-of-t-phonebook-directory-searching-made-easy`）：人名与部门一个搜索框可查、紧急/安全电话放在显眼位置、移动端可读与无障碍对比度。

落到 Android 的具体设计（保持 `HitaComposeTheme` / Material3 卡片与配色风格一致）：

- **严格校区隔离**：顶部常驻当前校区名称徽标（只读徽标，不提供跨校区切换菜单）；只加载 `ContactsCampus.fromEastCampus(easToken.campus)` 对应资产；搜索只在当前校区 `directory` 与索引上进行；不做 iOS 的「其他校区也找到」跨校区提示。若账号在页面内切换到另一校区，`key(campus)` 重建界面状态并加载新校区目录；退出登录（`!easToken.isLogin()`）立即 `LaunchedEffect` `finish()` 关闭页面。
- **深链/直接启动拦截**：`onCreate` 先检查 `getEasToken().isLogin()`，未登录直接 `finish()` 且不 `setContentView`，不渲染任何联系电话。
- **一目了然的首页**：
  - 顶部搜索框（`OutlinedTextField`，占位提示「姓名、拼音、部门或电话」），下方一行横向滚动 `FilterChip`（`全部` + 当前校区实际存在的分类简称）。
  - 高频场景一键查询：利用 JSON 自带的 `quickScenarios`（每校区 12 个，如补办学生证、成绩单、宿舍报修、报警求助）渲染一行 `SuggestionChip`，点一下即填入搜索词，不用手打字。
  - 「常用与紧急热线」以 **2 列卡片网格**展示全部 6 条热线（标题 ≥14sp、号码 14sp，不用 iOS 的 48dp 小圆钮加 caption2 小字），一屏看全报警/急诊/报修/网信/心理/总机：卡片主体点开底部弹层查看详情与细分线路（`options`），右侧电话图标一键拨主号。
  - 部门按 7 个 `ContactCategory` 分类分组（分类标题 + 部门数），每行左侧 2 字缩写徽标、16sp 部门名、14sp 简介/匹配预览、岗位/匹配计数、右侧一键拨号图标与箭头。
- **搜索结果分区**：只展示非空分区——「常用与紧急热线」「联系人」（姓名 16sp 加粗、部门/科室/地点 14sp、职责 14sp 最多两行、号码 14sp 主题色）、「部门与学部」（含匹配预览与匹配项数）。点人员行打开 Material3 `ModalBottomSheet` 名片（完整电话逐行「拨打/复制」、邮箱「发邮件/复制」、办公地点复制、所属部门跳转）；点部门行进入部门详情。搜索为空时给出一条未找到提示和「拨打总机」按钮，无防御性段落、无跨校区跳转提示。
- **部门详情页**：部门名、办公地点/总机、职责摘要、来源备注（JSON `accessNote`，仅在有该来源备注时以正常 14sp 文本展示）、拨号/复制/官网原页按钮、`externalAction` 外部入口行（如深圳 `http://10.248.98.2` 校园网登录，用外部浏览器打开）、科室分组规则与 iOS 一致（不同 `unit` 数 ≥2 且条目数 ≥6 时按科室分组，否则平铺）。`BackHandler` 保证返回键先回列表再退出页面。
- **字号与文案约束**：界面所有文本最小 14sp（`bodyMedium` 及以上；不使用 10–12sp 小字），所有界面文案来自 `strings.xml`；拨号统一用 `Intent.ACTION_DIAL`（预填号码到系统拨号器、无需 `CALL_PHONE` 权限、不会未经确认直接呼出），`mailto:` 用 `ACTION_SENDTO`，网页用 `ACTION_VIEW` 外部浏览器（沿用 `UsefulLinksActivity.openLink` 惯例，失败时复制链接到剪贴板）。未新增埋点事件名（`analytics-v2` 规定事件目录由后端统一维护）。

### 搜索能力规则

- 与 iOS `CampusContactsRepository` 对齐的能力：中文全名、姓+称谓/职务（如「王老师」「陈主任」这类称呼形式）、全拼（如 `wang`）、首字母（如 `wls`）、单姓氏字母（如 `w`，只匹配人名姓氏首字母不扫邮箱/房间号噪音）、汉拼混写（如 `王w`、`wang老` 这类姓氏汉字与拼音混排形式）、多音姓氏与多音字（单 `shan/dan`、曾 `zeng/ceng` 等覆盖表）、办事场景词、部门/学部/学院名、办公房间号、邮箱与电话反查（忽略连字符，数字段 ≥4 位可匹配）。
- 搜索安全边界：纯字母匹配最多 32 字符，DFS 节点预算上限 120,000（防模型传入超长恶意串造成指数回溯卡顿）；结果按分数排序并以稳定 ID 次序作同分决胜。

## 影响与边界

- 不改 Room 数据库 schema、不升 `AppDatabase.VERSION`（数据全在 `assets` 内置离线快照，搜索全在内存索引）。新增资产为 UTF-8 JSON，不含 NUL，不需要登记 `scripts/android_resources.json`。
- 不同校区切换登录账号后展示不同校区通讯录；未登录用户本机仍可见本地课表与公开课程资料，但看不到 More 的「教务功能」与「校园通讯录」「实用网址」。
- 通讯录是核验日期 `2026-12-31`（各 JSON `updatedAt`）的内置离线快照，不是实时联网数据；界面底部标明「资料更新：日期」与官方机构总览链接。数据更新需要替换三份 JSON 并同步 `CampusContactsDataTest` 的 SHA-256/规模断言。
- `CampusContactsActivity` 的 `dialAction` / `urlAction` / `emailAction` 仅作为内部测试接缝（默认 `null` 时走真实 Intent），不对外导出。

## 验证方式与未覆盖项

以下为本地分支 `feat/campus-directory-agent`（基线 `origin/beta` `2c862145`）上的实际执行结果；跳过项单独计数，从不并入通过数。

- **JVM 单测与构建检查（实跑通过）**
  - 命令：`:app:assembleDebug :app:assembleDebugAndroidTest :timetable-core:test :timetable-core:jar :app:testDebugUnitTest :component:testDebugUnitTest :hitauser:testDebugUnitTest :style:testDebugUnitTest :style:verifyReleaseResources :style:assembleRelease`（`--max-workers=4`），以及标准入口 `./gradlew assembleDebug`、`./gradlew testDebugUnitTest`；退出码均为 `0`（`BUILD SUCCESSFUL`）。最后一次 `src/main` 代码改动之后的全量 JVM 任务退出码为 `0`，交付前又复跑 `./gradlew assembleDebug` 与 `./gradlew testDebugUnitTest` 确认通过。
  - 按各模块当轮生成 JUnit XML 统计（`test-results` 目录先清空后统计）：`app` 1795 项（实际通过 1794、跳过 1，失败/错误 0），唯一跳过项为既有 `HoaMultiProjectCompatibilityTest`（需显式 `HOA_INTEGRATION_TEST=1` 连接已部署服务器，CI 默认同样跳过）；`component` 7 项、`hitauser` 4 项、`timetable-core` 57 项全部通过、0 跳过。四模块合计 1863 项中实际通过 **1862** 项、跳过 **1** 项、失败/错误 **0**。`style` 的 JVM `testDebugUnitTest` 为 `NO-SOURCE`（不计入通过），其 `verifyReleaseResources` 与 `assembleRelease` 均实际执行通过；`style` 的真实设备测试见下。
  - 本专题重点单测：`CampusContactsDataTest`（LF 归一化后的 SHA-256 与字节长度和 iOS 快照一致、三校区规模/唯一 ID/无合并人名/电话可拨/运营商细分项，兼容 Windows CRLF 与 Linux LF 检出）、`CampusContactsSearchTest`（iOS 检索用例移植、运营商/场景/电话反查、分类/限制/跨校区约束、病态输入不死循环）、`MoreVisibilityPolicyTest`（More 一级/二级/教务子页/aTrust 门禁的三校区与培养类型矩阵）、`CampusExtensionTest`（原有扩展门禁回归，含在上述通过项中）。

- **设备仪器与端到端测试（模拟器实跑，非性能套件）**
  - 环境：本机专用 AVD `hita_test`（API 35 `google_apis/x86_64`、4 GB 内存、`-cores 2`、`-gpu swiftshader_indirect`、关动画/关锁屏、端口 `5582` 即 `emulator-5582`；运行期间无真机连接）。
  - 实际执行方式说明：本机 AGP 8.10 默认 UTP 运行器在宿主侧报 `Failed to receive the UTP test results`（连纯 `:component` 与关闭参数对照也失败，`utp.0.log` 内 runner 在构造后 Fatal exit，且在另一项目目录留下同样失败残留）；期间还遇到残留守护进程持有 `.gradle` 文件锁导致锁超时。因此按 `docs/experience/ci-failures.md` 1.2 推荐的稳定方式，使用 `adb install -r -t` 安装四模块已编译 APK 后，以 `adb shell am instrument -w -r -e notClass cn.limpu.hita.perf.StartupLatencyPerfTest <runner>` 直接驱动 `AndroidJUnitRunner` 执行非性能测试。原始输出逐字保存；JUnit XML 由观测到的逐测试 `INSTRUMENTATION_STATUS` 事件（`current` 序号关联 start/终态，`0` 通过、`-2` 失败、`-1` 错误、`-3`/`-4` 跳过）生成，随后用独立 XML 解析器重读并核对（XML 内测试数/失败/错误/跳过与子节点数全一致、无重复 `(模块,类,方法)`、启动数与 runner `numtests` 一致）。这批 XML 为原始 runner 事件转换产物而非 `connectedDebugAndroidTest` 任务直出文件，原始日志与 XML 一并留档可查。
  - 性能排除验证：先用 `-e package cn.limpu.hita.perf -e notClass cn.limpu.hita.perf.StartupLatencyPerfTest` 对照实测（`cn.limpu.hita.perf` 内非性能 3 个类 7 项通过，`StartupLatencyPerfTest` 未出现）；全量执行后所有 XML 与原始日志中 `StartupLatencyPerfTest` 出现次数均为 **0**，未做任何性能测试。
  - 设备分模块结果（均为非性能套件）：
    - `app`：**172/172 个非性能测试类**（源码枚举与测试 APK dex 交叉核验，已剔除性能类，未漏多类文件中的测试类）全部产生 XML；1405 项启动，实际通过 **1269**、失败 **0**、错误 **0**、跳过 **136**（172 个 XML 文件）。
    - `component`：2 个测试类，7 通过 / 0 跳过 / 0 失败；`hitauser`：3 个测试类，11 通过 / 0 跳过 / 0 失败。
    - `style`：2 个测试类，**8 个真实设备测试全部通过**、0 跳过（对应 `style` 无 JVM 测试源码的真实测试证据）。
    - 四模块合计：**179 个 XML**，1431 项启动，实际通过 **1295**、失败 **0**、错误 **0**、跳过 **136**。
    - 136 项跳过全部为 `code=-4` `assumeTrue` 条件跳过，按开启参数核实：**131 项 MockJW `mockJw=true` 门控**（用户明确本次不需要 `mockJw`，其中 127 项带自定义跳过文案、4 项 `MockJwIncompleteIdentityTest` 为默认 matcher 文案）、**4 项深圳真实 API 只读联调门控**（`hitaReadOnlyShenzhen=true` 与 `hitaApiOnly=true` 才跑）、**1 项本部公网入口门控**（`benbuPublicEntry=true` 才跑）；这些在 CI 默认参数下同样跳过。
  - 设备覆盖说明：`CampusContactsAndMoreGateE2eTest` 定向复跑 `OK (4 tests)`（More 一级与「更多资源」入口登录可见性、教务子页未登录隐藏与三校区规则、未登录直接启动通讯录立即关闭、实时切换深/本/威账号隔离、校园网弹层滚动核对全部 6 个运营商细分行与关闭、一键拨号回调不跳外部拨号器、拼音 `lzy` 搜索名片手机号与教务部门详情进出导航）；`MoreDirectoryE2eTest` `OK (3 tests)`（含登录态「校园通讯录」行断言）。
  - 一次失败与修正记录：全量首轮 `OpenLabImportInstrumentedTest.academicDirectoryShowsExperimentEntryOnlyForWeihaiUndergraduates` 失败（旧断言 `assertTrue(By.text(ade_exam))` 要求未登录 `EASToken()` 也显示「考试安排」，与本次教务二级目录未登录隐藏的新规则冲突；`MoreVisibilityPolicy.academicFunctions` 的未登录隐藏为需求 2 预期改动）。已将该断言更新为新契约（`token.isLogin()` 时显示考试安排，否则不显示；开放实验导入始终按 `weihai_lab_import_entry` 条件断言）并重新编译测试包单独重跑该类，得 `OK (2 tests)` 通过；最终统计中该类使用重跑后的新 XML。

- **仓库检查（实跑）**
  - `python scripts/test_android_resources.py`：5 项测试 OK，退出码 `0`。
  - `python scripts/check_android_resources.py`：`Verified 1908 tracked files`，退出码 `0`（核对暂存 blob SHA-256 与文件许可）。
  - `python scripts/check_repository.py --base-ref origin/beta`：`Repository checks passed: source artifacts, local Markdown file links, doc index and layer dependencies`，退出码 `0`。
  - `python scripts/test_check_repository.py`：28 项中 **27 项通过**、1 项报错；唯一报错 `test_external_symlink_source_is_rejected_without_reading_its_content` 是在测试自身执行 `os.symlink` 时本机 Windows 无符号链接特权抛 `OSError: [WinError 1314] 客户端没有所需的特权`（尚未进入被测断言，属 Windows 权限环境限制，Linux CI 具备该权限；未修改或删除该测试）。

- **未覆盖 / 未验证项（不记为通过）**
  - 未启用 MockJW（131 项门控测试未执行）以及 `hitaReadOnlyShenzhen`/`hitaApiOnly`（4 项）、`benbuPublicEntry`（1 项）真实联调测试；按用户明确指示与 CI 默认参数执行。
  - 按用户选择的本地验证方式（B），未推送任何远程分支、未创建 PR、未触发 GitHub 远端 CI；上述结论均来自本地等价检查。
  - `README.md` 中更新后的 Mermaid ReAct 流程图已做节点定义、箭头端点、引号与括号配对静态自检（全部闭合、无未定义端点），本机未安装 `mermaid-cli` 故未做渲染截图验证。
  - 在真实手机上拨打电话动作确认、真实浏览器打开内网 `http://10.248.98.2`、七种主题风格与深色模式下逐页人工视觉走查，留待用户真机确认测试包时进行。
