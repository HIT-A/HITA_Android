# AGENTS.md

This file provides guidance to Codex (OpenAI Codex CLI) and other agents that follow the AGENTS.md convention when working with code in this repository.

> 本文件是 [CLAUDE.md](CLAUDE.md) 的 Codex 适配副本，内容与 CLAUDE.md 一致，仅将助手称谓改为 Codex。修改项目说明时请同步更新两份文件。Codex 读本文件；Claude Code 以 CLAUDE.md 为准；OMP 同深度会发现二者之一，内容相同，读哪份均可。

## Project Overview

HITA Agent is an Android app for Harbin Institute of Technology (HIT) students across three campuses (深圳/本部/威海). It provides timetable management, grade queries, course resources, and an AI assistant based on ReAct framework. Package name: `cn.limpu.hita`.

## Build Commands

```bash
./gradlew assembleDebug          # Build debug APK
./gradlew testDebugUnitTest      # Unit tests
./gradlew connectedAndroidTest   # Instrumentation tests (requires device/emulator)
./gradlew testClasses            # Alias for testDebugUnitTest
```

**Environment**: JDK 21, Gradle 8.11.1, AGP 8.10.1, Kotlin 2.2.21; target SDK 35; minimum SDK 26 for `app`, 23 for `hitauser` (Room 2.8.4), and 21 for `component`/`style`. Compile SDK is 36 for `app` and 35 for `hitauser`, `component`, and `style`; install Android SDK Platforms 35 and 36. Set `JAVA_HOME` locally; do not commit a machine-specific JDK path. The maintained setup and build instructions are in [README_DEV.md](README_DEV.md).

**Dependencies**: Plugin and library versions are maintained in [gradle/libs.versions.toml](gradle/libs.versions.toml), preserving module-specific versions and dependency scopes. [settings.gradle](settings.gradle) configures the remote repositories (Aliyun, Tencent, JitPack, and Grails). Maven local is disabled by default for both plugins and libraries; opt in with `-Phita.useMavenLocal=true` to put it first in both repository lists. CI uses the default remote-only configuration; keep personal opt-in settings in `~/.gradle/gradle.properties`.

## Architecture

### Multi-Module Structure

```
HITA_Android/
├── app/          # Main application — UI, business logic, agent system, data layer
├── component/    # Shared base classes: DataState, Result, BaseWebSource, ApiResponse
├── hitauser/     # User module — auth, profile, login, isolated Room DB (UserDatabase)
├── style/        # Base UI classes (BaseActivity, BaseFragment, BaseListAdapter), widgets, theme tools
└── timetable-core/ # JVM-only sharing protocol and timetable comparison domain
```

`settings.gradle` includes: `app`, `hitauser`, `component`, `style`, `timetable-core`. The app consumes the core JAR; Room entity adapters remain in `app/data/repository/`. Core production classpaths reject Android artifacts and dependencies back to application modules.

### Dependency Injection: Hilt

- `app/di/` contains `AgentModule`, `DatabaseModule`, `RepositoryModule`
- `hitauser/di/HitaUserModule` provides user-related dependencies
- `@Singleton` scope via `SingletonComponent`
- Fragment/Activity inject via `@AndroidEntryPoint`

### Data Layer Pattern (MVVM + Repository)

```
data/
├── model/           # Data classes (course, score, timetable, chat, resource, etc.)
├── repository/      # Business logic & data coordination
├── source/
│   ├── dao/         # Room DAOs (TimetableDao, TimetableGroupDao, TimetableShareDao, FriendTimetableDao, SubjectDao, EventItemDao, ChatSessionDao, etc.)
│   ├── preference/  # SharedPreferences wrappers
│   └── web/         # Retrofit services + HTML parsers (Jsoup)
│       ├── eas/     # EAS (教务系统) parsers: BenbuEASWebSource, WeihaiEASWebSource
│       └── service/ # Retrofit service interfaces
└── work/            # WorkManager workers (CourseReminder, ScoreReminder)
```

Room databases: `AppDatabase` (app module, currently version 21 — v15 added timetable sharing tables `timetable_share_identity`/`friend_timetable`, v16 added timetable groups via `timetable_group` + `timetable.groupId`, v17 grouped legacy manual course batches, v18 added the timetable file-publication outbox, v19 added event deletion recovery, v20 added course versions and account-scoped source baselines, v21 added personal teaching-occurrence visibility), `UserDatabase` (hitauser module), and the independent `UsageQueueDatabase` analytics queue. Keep historical exported schemas for migrations. See [analytics v2](docs/analytics-v2.md).

### Agent / AI System (ReAct Framework)

The AI assistant lives under `app/.../agent/`:

```
agent/
├── core/        # AgentEngine, AgentOrchestrator, AgentTool (interface), AgentToolRegistry
├── llm/         # LlmClient, LlmChatService, ReactPromptBuilder (configured model providers)
├── remote/      # AgentBackendClient (agent-backend HTTP), PrServerClient (course resource HTTP)
├── tools/       # Chat ReActTool interface, ReActToolRegistry, and concrete tools
├── subject/     # Subject README agent (course detail fetcher)
└── timetable/   # Timetable agent (local timetable queries + calendar add)
```

**Chat attachments**: `agent/attachment/AndroidChatAttachmentSource` owns Android URI/display-name adaptation, `ChatAttachmentProcessor` owns bounded byte caching and typed text/media/failure results, and `DocumentTextParser` owns bounded PDF/DOCX/XLSX/PPTX/TXT parsing. `AgentChatViewModel` only coordinates attachment results with session/request delivery; it does not parse documents or own temporary files. `ChatModule` wires the processor and loader through Hilt.

**Chat ReAct path**: `LlmChatService.chat()` calls `localReAct()` to run the reasoning/tool loop on Android. Chat tools implement `ReActTool`, are registered in `ReActToolRegistry`, receive `ReActToolInput`, and return textual observations. Model requests go through `LlmClient` and the configured provider. The chat entry point currently does not use the backend ReAct loop.

**Typed agent path**: `TimetableAgentEngine` and `SubjectReadmeAgentEngine` implement `AgentEngine`. Their tools implement `AgentTool<I, O>` and are registered in `AgentToolRegistry`. `AgentOrchestrator` delegates execution to the engine; `AgentToolExecutor` handles timeouts, retries, and result callbacks. These interfaces are distinct from the chat `ReActTool` interface.

**Tool data sources**: Local timetable capabilities use the Android data layer, and academic queries use `EASRepository`. Course resource queries use `PrServerClient`; search, RAG, and crawling use `AgentBackendClient`.

### Timetable Sharing, Source Sync & Comparison

- **Protocol**: `timetable-core/src/main/kotlin/cn/limpu/hita/feature/timetableshare/protocol/` — offline HITA1 token codec (Base64URL + GZIP + compact JSON), `StrictShareJson` bounded lexical validation, `ShareLimits` resource caps, FULL/BUSY privacy modes. No backend, no encryption or signing.
- **Comparison**: `timetable-core/src/main/kotlin/cn/limpu/hita/feature/timetablecompare/` — pure-Kotlin `TimetableComparisonEngine` (common free time / same-slot conflicts); standalone UI under `ui/main/timetable/compare/`.
- **Repositories**: `TimetableSharingRepository` (snapshot build), `FriendTimetableRepository` (transactional friend import/confirm), `TimetableExportRepository` (ICS/token export; oversized multi-token share falls back to a `.txt` attachment), `SharedTimetableImporter` (bounded friend token/ICS → entities, 8 MiB cap), `TimetableComparisonRepository` (transactional reads), `DisplayScopeResolver` (display target — single timetable or group — driving main grid, timeline, widgets, reminders and Agent queries).
- **Source sync & ownership**: `SourceTimetableDiff`/`SourceTimetableStore` (per-`(ownerKey, timetableId)` EAS baseline diff, `retained` links and 3-observation/48h removal gate), `TimetableChangeStore`/`TimetableChangeRecovery` (`pendingUpdates`/`heldBatch`, per-table `syncSources` and `permitsSource`, transactional `timetable_change_outbox`), `TimetableSourceApplier` (confirmed per-occurrence writes, `recheckPending` offline recheck before applying old offers, post-commit reminder reschedule when lesson times/periods change), `TeachingOwner` (`teachingKey` ownership, random `unverified:` incomplete-identity keys, per-table confirmed recovery), `CampusDefaultSchedule` (undergraduate 12-period defaults and exact-prefix completion; graduate schedules untouched). Exam writes share `permitsSource`; manual source checks do not write courses or exams. `TimetableSnapshotStore` is legacy snapshot restore only (new refreshes do not create file snapshots).
- Feature docs: [timetable-sharing](docs/timetable-sharing.md), [timetable-comparison](docs/timetable-comparison.md), [timetable-display-management](docs/timetable-display-management.md), [timetable-source-sync](docs/timetable-source-sync.md).

### Network Clients

- **PrServerClient**: GitHub HOA repo interactions (course resources, README, PR submission)
- **AgentBackendClient**: AI tool backend (Bocha search, RAG, web crawling)
- **EASWebSource**: 教务系统数据接口（Jsoup HTML / JSON）：`BenbuEASWebSource`（本部，URL 统一取 `BenbuGateway` 的 HTTPS `:1080` 常量，门户别名带 `-s`、教务等不带 `-s`）、`WeihaiEASWebSource` 与威海研究生源、`ShenzhenAcademicWebSource` / `ShenzhenTimetableWebSource`（深圳本研 API 与网页会话兜底）；成绩响应结构与 403/网页过期双状态规则见 [README_DEV](README_DEV.md)
- Retrofit services defined in `data/source/web/service/`

### UI Layer

- Compose + ViewBinding hybrid: UI is primarily Compose (Material3, 50+ files) hosted in Fragment shells via `ComposeViewBinding`
- Fragments extend `BaseFragment` / `BaseFragmentClassic` from style module
- Adapters extend `BaseListAdapter` / `BaseListAdapterClassic`
- Markdown rendering via Markwon library

### Key BuildConfig Fields

Defined in `app/build.gradle` (AGP also generates `APPLICATION_ID`, `DEBUG`, `VERSION_NAME`, `VERSION_CODE`):
- `HOA_BASE_URL` / `HOA_API_KEY` — course resource server and API key (key empty in code, injected at build)
- `AGENT_BACKEND_BASE_URL` — AI agent backend
- `DEEPSEEK_API_KEY` / `ZHIPU_API_KEY` — LLM provider keys (empty locally by default, runtime default applies)
- `ATRUST_SDK_ENABLED` — whether local/CI Sangfor aTrust AAR is bundled (auto-detected from `app/libs/SangforSDK.aar`, do not set manually)
- `UPDATE_URL` — fixed `releases/latest` page opened by the version-announcement dialog button; update checks do not read it
- `UPDATE_VERSION_NAME` / `UPDATE_VERSION_CODE` / `UPDATE_LOG` — legacy fields, unreferenced in current code (update checks use `BuildConfig.VERSION_NAME` / `VERSION_CODE`). `UPDATE_ALLOW_PRERELEASE` was removed in beta.1; stable filtering is hardcoded in `UpdatePolicy.stableVersion`.

## Coding Conventions

- Kotlin style: `kotlin.code.style=official`
- Package prefix: `cn.limpu.hita` (app), `com.limpu.component`, `com.limpu.hitauser`, `com.limpu.style`
- Commit messages follow conventional commits: `feat:`, `fix:`, `refactor:`, `docs:`, `perf:`, `test:`, `chore:`
- Null safety: prefer `?.` and `?.let{}` over `!!`
- Coroutines: use `viewModelScope.launch`, never `GlobalScope`
- Room schema exports to `app/schemas/`
- ProGuard enabled for release builds (`minifyEnabled true`, `shrinkResources true`)

### Repository and PDF checks

`./project_health_check.sh` validates required project files and repository hygiene. `./code_consistency_check.sh` runs the same hygiene gate; it does not assign arbitrary scores to names or constants. CI schedules JVM tests for all four Android modules and `:timetable-core:test :timetable-core:jar`, builds the app Debug APK, and runs all four modules' instrumentation tests serially on an API 35 emulator. JVM XML and device XML retain their module paths; `style` currently has real device tests and no JVM test sources, so its `NO-SOURCE` JVM task is not test evidence. CI explicitly runs `:style:verifyReleaseResources :style:assembleRelease` with `--rerun-tasks --no-build-cache`; keep Release resource verification enabled. This library build does not require app Release signing. Local Markdown file links, runtime databases, APKs and stale build artifacts are checked by `python3 scripts/check_repository.py`; Room JSON schemas and source fonts are retained. CI runs `scripts/ci/repository-checks.sh` (`test_check_repository.py`, `test_android_resources.py`, `check_android_resources.py`, then `check_repository.py`): `check_android_resources.py` checks every staged blob in the Git index against `scripts/android_resources.json` SHA-256 pins (allowlisted image/font/Gradle Wrapper/`hita.bks` paths only) and blocks unregistered binaries, APKs, keys and local config files. Stage resource edits with `git add` before running it locally.

The same checker rejects textual `cn.limpu.hita.ui.` references in Kotlin/Java sources under `app/src/main/java/cn/limpu/hita/data/` and `timetable-core/src/main/`; the original app protocol/comparison paths remain guarded if files are reintroduced there. Historical exceptions in `scripts/layer_allowlist.txt` match an exact source path plus reference; remove the entry when its reference disappears. PR CI compares exceptions with the PR base commit and rejects additions or replacements. Push CI (push branches include `main` and `beta`) also passes `github.event.before` as the baseline (falling back to `origin/main` for new branches with an all-zero `before`), and CI checkout uses `fetch-depth: 0`. Only local runs without `--base-ref` check current state alone. Run `python3 scripts/check_repository.py --base-ref origin/beta` locally after fetching; see [README_DEV.md](README_DEV.md) for scope and baseline initialization.

PDF resources come from the pinned PDFBox Android dependency. Initialize `PDFBoxResourceLoader` in `HApplication` before parsing; do not reflect into internal CMap caches or re-copy library assets. Chinese PDF regression tests use predefined GB1/CNS1 CMaps without embedded ToUnicode shortcuts; run `PdfResourceInstrumentedTest` on a device after changing PDF dependencies or packaging.

## 开发者守则（Agent 必遵）

本节由团队 10 条开发者守则提炼，规定其中与 Agent 工作直接相关的执行义务与边界。守则中明确属于人类开发者或 **r 老师**的动作（本人实机自测并确认结果、两名开发者交叉验证与期满复测、在协作群/用户群发送消息与安装包、beta 与正式发布操作）必须由人完成；Agent 负责准备证据、执行检查、拦截不满足门禁的提交/推送/合并/发布动作并提醒对应负责人，**严禁伪造、推测或冒充人类已完成这些动作**。

| 原守则 | Agent 相关规则与硬边界 |
| --- | --- |
| 1. 文档同步与经验库 | **功能或配置修改**：同步更新相关文档，写清**背景**（问题/需求来源、触发条件）、**影响**（涉及模块、校区/培养层次、兼容性与数据迁移、用户可感知变化）和**验证方式**（实际执行的命令/测试类与结果、手工或真机步骤、尚未验证项）。**发版或推送更新**：同步核对更新 `AGENTS.md`、`CLAUDE.md`、`README.md`、`README_DEV.md`、`docs/README.md` 及相关功能/更新文档，保证链接与版本溯源一致。**反复出现或有参考价值的问题**：按 [docs/experience/README.md](docs/experience/README.md) 的格式写入 `docs/experience/` 并登记关键词索引，不要只留在聊天记录里。 |
| 2. 提交前协作群说明 | **任何修改在本地 commit 前，须先在协作群说明「修改内容、影响范围、验证方式」三段信息**。Agent 必须主动整理好这三段可直接发送的文本（验证方式只写实际跑过的检查及结果，单列未验证项）。若当前环境有经用户明确授权的协作群消息工具，发送前仍须取得用户对外发送授权并核实发送回执；若**没有协作群发送工具**（常见情况），Agent 必须在提交前向用户展示三段说明并请用户在协作群发送（或由用户明确告知已发），**确认已发后才执行 `git commit`**。严禁把「在会话里汇报给用户」当作「已发协作群」，严禁编造发送记录。用户当次明确豁免群说明并指示直接提交时，按用户当次指令执行并在汇报中注明豁免项。 |
| 3. 本人实机自测与测试版来源 | **推送合并（push、合并 PR 到 `beta`）前，须由开发者本人实机测试通过**。编译通过、JVM 单测、模拟器测试或 Agent 自动化测试**均不能替代开发者的本人实机自测**。Agent 在本地验证通过后须停下来交付构建产物并明确标注「待本人实机测试」；只有用户明确告知本人实机测试通过并授权推送/合并后，才执行对应推送或合并。开发者本人自测可在本地功能分支构建 `.diag` 诊断包进行；**发至用户群的测试版必须是合入 `beta` 后从 `beta` 构建、且经测试无问题的版本**，不得把未合并的功能分支包或未测合并后的包发给用户群。 |
| 4. 新 beta 前置验证 | **发新 beta 前须同时满足**：至少**两名开发者**验证测试包（覆盖本次修改部分与未修改的核心回归部分），并**通过 Mock 等离线手段确认无回归**。Agent 可执行并汇总 Mock 回归（如本机 `MockJwReplayTest` JVM 回放、本地 MockJW 服务 `127.0.0.1:18765` 下传入 `-Pandroid.testInstrumentationRunnerArguments.mockJw=true` 的 8 个设备测试 runner）及 JVM/设备常规测试证据，但必须如实区分「已跑」与「未跑/跳过」（CI 默认不传 `mockJw`，MockJW 测试在 CI 里是跳过而非通过）。两名开发者的姓名与各自实测范围须由人确认，Agent 只能核对清单齐全，不能把自己或同一台机器重复计数为两人。 |
| 5. beta 48 小时观察与转正式 | **beta 发布后须观察不少于 48 小时，期满由两人复测通过且无遗留问题方可转正式；否则修复后进入新一轮 beta**。Agent 在准备 `beta` → `main` 正式发版或生成正式发版合并前，必须核对：当前 beta 的 GitHub `publishedAt`（或 r 老师发布记录）距今已满 48 小时、有两人期满复测通过的明确记录、遗留问题清单已闭环。未满 48 小时、只有一人复测或仍有未闭环问题时，Agent **不得执行或准备合 `main` 的发布合并**，只可提示补齐门禁；观察期内发现问题时，新版本号与构建号必须递增进入新一轮 beta（不得原地覆盖已发布 beta 包）。 |
| 6. 分支与构建来源 | **开发、PR 合并、测试包与 beta 构建发布均在 `beta` 分支体系；仅正式版发布时将 `beta` 改动合入 `main`**。Agent 开发分支一律从最新 `origin/beta` 切出（`feat/*` / `fix/*` / `refactor/*` / `chore/*` / `docs/*`），PR 目标分支一律为 `beta`，禁止直接向 `main` 提交代码或向 `main` 提日常开发/修复合并 PR。测试包与 beta 安装包从合入后的 `beta` 干净提交构建（记录完整 commit SHA）；紧急修复也在 `beta` 完成验证后随正式发版进入 `main`（对已发布稳定点做修补时可从稳定提交切临时构建分支，但修复必须同步合回 `beta`，日常 PR 不合 `main`）。 |
| 7. 远程临时分支与 PR 清理 | **工作完成后及时清理远程临时分支与未关闭 PR**。每次 PR 合入或任务结束时，Agent 主动列出本次产生或经手的远程临时分支与未关闭 PR（`gh pr list`、`git ls-remote --heads origin`），标明已合入可删、废弃可关闭、仍需保留及理由。删除远程分支、关闭 PR 属于远端写操作，须先向用户展示清单并取得明确授权（或在用户已授权的「合并后清理分支」范围内执行）；只操作 `origin`，不触碰他人正在使用的分支。 |
| 8. 版本号递增与签名 | **测试包版本号在当前版本基础上递增；签名配置不得与已有版本冲突**。Agent 准备测试包/beta 包构建时：递增 `app/build.gradle` 的 `appVersionCodeValue` 并同步上调配置期下限门禁（当前 `if (appVersionCodeValue <= 2026122702)` 一行随版本推进上调；或确认注入的 `VERSION_CODE` 高于所有已发布及测试包构建号且高于下限），`versionName` 按约定递增（新 beta 用更高 `X.Y.Z-beta.N`）。签名核对：`release` 变体用 `keystore.properties` 对应的正式 release 签名；`debug` 用固定本机 debug 密钥但强制 `applicationIdSuffix ".diag"`（可与正式版共存）；`benchmark` 用 debug 签名配 `.benchmark` 后缀。**禁止**给相同 `applicationId` 换用不同签名出包覆盖安装（会导致签名冲突），禁止把 debug 签名包当正式版分发。 |
| 9. 安装包发用户群留存 | **所有对外发出的测试版/beta/正式安装包须发至用户群留存，便于必要时回退**。Agent 产出准备分发或发布用的 APK 时，须同时给出：APK 文件名、完整 commit SHA、构建分支（须为 `beta`）、版本名与 `versionCode`、签名类型、文件大小与 `SHA-256`。发送 APK 到用户群由人执行（或用户明确授权且有对应群文件发送工具）；Agent 未实际发送时只能表述「待发送至用户群留存」，并提醒用户留存历史安装包，不得删除仍需回退的历史包。 |
| 10. 发布执行人 | **beta 版与正式版的发布由 r 老师执行**。Agent 不得擅自代替发布：不自行创建或发布 GitHub Release / Pre-release（含 `HITA_Android_Beta` 预发布与主仓正式版）、不上传正式/公测发布附件、不修改分发仓 `main/update.json` 开启或变更公测推荐、不执行 `beta` → `main` 的正式发布合并。Agent 的工作终点是「发布准备与核验完成 + 交接清单」，移交给 r 老师（或用户在会话中明确声明发布负责人身份并点名授权的具体单步操作，且仍须满足该步全部门槛）。 |

发生冲突时的优先级：**用户当次明确指令 > 团队守则（本节）> 本文其余默认流程说明**。其中本文旧有的「Review 与本地验证通过后 commit 无需再次确认」默认规则已被本节第 2 条（提交前协作群说明）取代；旧有的「紧急修复直接合入 `main`」表述已被第 6 条（日常 PR 只合 `beta`，正式版发布才合 `main`）取代。用户全局本地规则若与此处分支合并目标冲突，按本节第 6 条执行（不开往 `main` 合并的分支）。

## Development Workflow

### 每次会话开始时 — Codex 必须执行

先确认 `origin` 指向 `HIT-A/HITA_Android`，再获取 `beta` 的最新提交。

```bash
git fetch origin
git log HEAD..origin/beta --oneline
```

有差异 → 报告用户，等用户决定 merge/rebase 后再继续。

### 每次会话开始时 — 用户提供

告诉 Codex：
1. 要做什么功能（一句话目标）
2. 涉及哪些文件/模块（如果知道的话）
3. 是先出方案再写代码，还是直接动手

### 功能开发流程
```
明确需求 → [出方案] → 写代码 → Review → 构建与文档/经验库同步 → 协作群三段说明 → Commit → 本人实机自测 → 授权后 Push / PR 合入 beta
```

| 步骤 | 做什么 | 谁的职责 |
|------|--------|----------|
| 1. 明确需求 | 描述功能：数据来源、展示形式、边界情况 | 你 |
| 2. 出方案 | 列出实现路径和取舍，等你确认 | Codex（可选，大功能建议走） |
| 3. 写代码 | 按方案实现，修改最少文件 | Codex |
| 4. Review | 让 Codex 检查自己写的代码有没有问题 | Codex |
| 5. 构建与文档验证 | `./gradlew assembleDebug`、`./gradlew testDebugUnitTest`、仓库检查与文档/经验库同步 | Agent 或开发者 |
| 6. Commit | 确认协作群三段说明已发（或用户明确豁免）后按功能分类提交，conventional commits 格式 | Agent 执行（未确认群说明且未获豁免时停在待提交状态） |
| 7. 实机与合并 | 开发者本人实机测试通过后，经用户授权 push 并提 PR 到 `beta`；未自测不合并 | 开发者本人实机测试；Agent 仅在获授权后 push / 合 PR |

### 分支规范
```
feat/xxx        # 新功能
fix/xxx         # bug 修复
refactor/xxx    # 重构（不改行为）
chore/xxx       # 构建、发布、文档等维护
```
日常开发从最新 `origin/beta` 创建短期分支（含 `docs/*`），PR 一律提到 `beta`。**开发、PR 合并、测试包与 beta 构建发布均在 `beta` 分支体系；仅正式版发布时才将验收通过的 `beta` 合入 `main`**（紧急修复同样在 `beta` 修复验证后随正式发版进入 `main`，不向 `main` 提日常合并 PR、不直接在 `main` 提交）。测试包和 beta 包从合入后的 `beta` 干净提交构建；开发者本人自测阶段可用本地 `.diag` 诊断包。PR 合入后按开发者守则第 7 条清理远程临时分支（经授权后执行）。

### 提交与推送纪律

- **提交前先完成协作群说明（守则 2）**：任何修改本地 commit 前，Agent 先整理好「修改内容、影响范围、验证方式」三段说明（验证方式只写实际执行结果并单列未覆盖项）。有用户授权的群消息工具时按授权发送；没有群工具时交用户在协作群发送，**确认已发后再 commit**。用户当次明确要求不发群直接提交时按当次指令执行并注明豁免。
- **本地验证与 Review 通过后提交**：Review、`assembleDebug` / `testDebugUnitTest` 与仓库检查通过后，按功能分类 commit，message 遵循 conventional commits，与群说明内容一致。不得把未实机自测的改动写成「已全面验证」。若用户当次明确要求不提交，则遵从当次要求。
- **本人实机自测与 Push / 合并授权（守则 3）**：push 或合并 PR 到 `beta` 前，须由开发者本人实机测试通过（以用户明确告知的结果为准，编译与单测不能代替）。**Push 前必须先问用户确认**；获授权后只推送到 `origin`，不维护或推送 `fork`。Commit 授权不包含 Push；不得因已提交而自动推送、合并或替 r 老师发布。

### 提交前检查
- [ ] `./gradlew assembleDebug` 与 `./gradlew testDebugUnitTest` 通过
- [ ] 改动限定在功能范围内，没有顺手改无关文件
- [ ] 删掉调试用的 log / Toast
- [ ] 硬编码的字符串优先放 `strings.xml`
- [ ] 相关文档已同步（背景、影响、验证方式），反复性问题已沉淀到 `docs/experience/`
- [ ] 已准备「修改内容、影响范围、验证方式」三段说明，并确认已在协作群说明（或用户明确豁免）
- [ ] 未宣称未经开发者本人实机自测的改动已可推送/合并
- [ ] Commit message 说明「做了什么、为什么」

### Android 公测与正式发布边界（r 老师执行）

**beta 版与正式版的发布均由 r 老师执行（守则 10）**。Agent 默认只做发布准备与核验：版本号/构建号与签名检查、从干净 `beta` 提交构建、SHA-256 与签名证书核对、`sourceCommit` 校验、Mock 回归与测试证据汇总、Release notes 与回退留存清单草稿。Agent 不自行创建/发布 Release 或 Pre-release、不上传发布附件、不修改 `update.json` 推荐、不合并 `beta` 到 `main` 发正式版；仅当用户在会话中明确以发布负责人身份点名授权某一步时，才在核对下述门槛后执行该单步。正式版查询和下载仍使用 [HIT-A/HITA_Android](https://github.com/HIT-A/HITA_Android/releases)。

发布前必须逐项核对的门禁（任一不满足即停止并报告缺口，不得代签或跳过）：

- **来源分支与合并后测试（守则 3、6）**：安装包来自合入后的 `beta` 分支干净提交；开发者本人已完成实机自测；发至用户群的测试版是合并后构建且测试无问题的版本，安装包已发用户群留存回退。
- **新 beta 两人验证与 Mock（守则 4）**：至少两名开发者分别验证过测试包（覆盖本次修改与未修改部分），Mock 等离线回归已实际运行通过（报告 JUnit XML 实测数，跳过不算通过）。
- **转正式 48 小时与两人期满复测（守则 5）**：`beta` 发布已满 48 小时，期满两人复测通过且无遗留问题；否则修复后递增版本号与构建号进入新一轮 beta，不得转正式。
- **版本号与签名（守则 8）**：`appVersionCodeValue`（及配置期下限）严格递增；release 用正式签名，`.diag` 用固定 debug 密钥配独立包名，无签名冲突。

公测发布的技术流程如下（分发动作由 r 老师执行，Agent 协助核对）：

1. 版本修改先合入主仓库的 `beta` 分支，记录干净构建的完整提交 ID。版本名使用 `X.Y.Z-beta.N` 或 `X.Y.Z-rc.N`，构建号高于两渠道历史最高值。
2. 在 [公测分发仓库](https://github.com/HIT-A/HITA_Android_Beta) 创建 Pre-release，附上版本化 APK 和 `SHA256SUMS.txt`。该仓库的新发布标签指向分发记录，构建来源由 `sourceCommit` 标识。禁止在主仓库发布 Beta 或 RC 附件，旧正式版会选到这些版本。
3. 按[公测流程](https://github.com/HIT-A/HITA_Android_Beta/blob/main/docs/release.md)核验签名、附件和镜像，在分发仓库运行 `python -B -m tools.check_source --fetch` 校验构建来源，通过后再单独更新分发仓库的 `main/update.json`。仅推送客户端代码不会改变推荐。
若升级 `AppDatabase.VERSION`，同步更新 `AppDatabaseUpgradePathTest.SHIPPED_VERSIONS` 并验证数据库升级。

公测构建源码按分发清单 `sourceCommit` 追溯，不要把分发标签当源码提交。`3.3.6-beta.6`–`3.3.6-beta.9` 的构建号与 `sourceCommit` 对照（含 beta.6 预发布标签指向整合前分发记录的特殊说明）统一维护在 [应用内更新](docs/app-update.md#公测源码与推荐)，不在此重复抄录。保留既有标签、附件和清单历史。

**Release notes 模板**：
```
## 新增
- xxx

## 修复
- xxx

## 优化
- xxx
```
简洁为上，每项一行，说明做了什么即可。不写技术实现细节。

### 常见陷阱
- **EAS HTML 解析**：三校区（深圳/本部/威海）的 HTML 结构不同，改 EAS 相关代码要同时确认三校区
- **数据库迁移**：Room schema 变更需要升 `AppDatabase.VERSION` + 在 `ALL_MIGRATIONS` 中注册 migration，否则老用户安装会 crash（没有破坏性回退；`AppDatabaseMigrationChainTest` 会拦下迁移链缺口）
- **主线程网络请求**：所有 EAS/Retrofit 调用必须在协程里，不要在主线程做网络 IO
- **Hardcoded 中文**：UI 文字放 `strings.xml`（当前仅中文 `values/`，无英文资源）
- **本部网关别名**：本部入口只改 `BenbuGateway`（HTTPS `:1080`，门户带 `-s`，教务等不带 `-s`），不要改回 `http://` 或给教务域加 `-s`（会触发 400）
- **Retrofit `suspend` 混淆**：`GitHubService` 使用 `suspend` 接口，`app/proguard-rules.pro` 的 `kotlin.coroutines.Continuation` keep 规则不能删
