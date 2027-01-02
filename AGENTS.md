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

Campus directory: bundled offline campus contacts JSON lives in `app/src/main/assets/campus_contacts/` (LF-normalized content identical to iOS HITA-Aura `eeb081a`); parser/search/repository under `app/src/main/java/cn/limpu/hita/data/contacts/`, UI in `ui/campus/contacts/CampusContactsActivity`, More entry/login visibility in pure `MoreVisibilityPolicy`. More page item gating and directory rules: see [docs/campus-contacts.md](docs/campus-contacts.md).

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

**Chat ReAct path**: `LlmChatService.chat()` runs `runLocalReActLoop()` on Android. Chat tools implement `ReActTool`, `SuspendingReActTool`, or `OutcomeReActTool` and are registered in `ReActToolRegistry`. `ReActToolCatalog` metadata is the single source for prompt tool lines, display names, and login flags; `AgentToolAccess` enforces login/campus/owner-scope policy in tool execution code (not just prompts), and `LlmChatService.isLoopAccessUnchanged` aborts the loop before further model calls if login state or campus changes mid-run. Model requests go through `LlmClient` (built-in/custom DeepSeek or custom OpenAI-compatible Base URL + model via `AiChatProvider.CUSTOM_OPENAI`); image/video attachment understanding uses `ZhipuClient`. The chat entry point does not use the backend ReAct loop. See [docs/agent.md](docs/agent.md).

**Typed agent path**: `TimetableAgentEngine` and `SubjectReadmeAgentEngine` implement `AgentEngine`. Their tools implement `AgentTool<I, O>` and are registered in `AgentToolRegistry`. `AgentOrchestrator` delegates execution to the engine; `AgentToolExecutor` handles timeouts, retries, and result callbacks. These interfaces are distinct from the chat `ReActTool` interface.

**Tool data sources**: Local timetable capabilities follow `DisplayScopeResolver` and use `TimetableRepository` (read via `AgentReadGateway` for new read tools); scores/exams use `EASRepository` captured sessions and account-scoped caches (`score_cache`, `ExamCacheStore`) plus `ExamMemoStore`. Campus contacts use the bundled offline `CampusContactsRepository` (`data/contacts/`) scoped to the logged-in campus. `search_course` / `get_course_detail` / `search_teacher` / `web_search` / `rag_search` / `crawl_*` use `AgentBackendClient`; `search_external_resource` uses `HoaRepository` and `ExternalResourceRepository`; `submit_review` preview/submit uses `PrServerClient`.

### Timetable Sharing, Source Sync & Comparison

- **Protocol**: `timetable-core/src/main/kotlin/cn/limpu/hita/feature/timetableshare/protocol/` — offline HITA1 token codec (Base64URL + GZIP + compact JSON), `StrictShareJson` bounded lexical validation, `ShareLimits` resource caps, FULL/BUSY privacy modes. No backend, no encryption or signing.
- **Comparison**: `timetable-core/src/main/kotlin/cn/limpu/hita/feature/timetablecompare/` — pure-Kotlin `TimetableComparisonEngine` (common free time / same-slot conflicts); standalone UI under `ui/main/timetable/compare/`.
- **Repositories**: `TimetableSharingRepository` (snapshot build), `FriendTimetableRepository` (transactional friend import/confirm), `TimetableExportRepository` (ICS/token export; oversized multi-token share falls back to a `.txt` attachment), `SharedTimetableImporter` (bounded friend token/ICS → entities, 8 MiB cap), `TimetableComparisonRepository` (transactional reads), `DisplayScopeResolver` (display target — single timetable or group — driving main grid, timeline, widgets, reminders and Agent queries).
- **Source sync & ownership**: `SourceTimetableDiff`/`SourceTimetableStore` (per-`(ownerKey, timetableId)` EAS baseline diff, `retained` links and 3-observation/48h removal gate), `TimetableChangeStore`/`TimetableChangeRecovery` (`pendingUpdates`/`heldBatch`, per-table `syncSources` and `permitsSource`, transactional `timetable_change_outbox`), `TimetableSourceApplier` (confirmed per-occurrence writes, `recheckPending` offline recheck before applying old offers, post-commit reminder reschedule when lesson times/periods change), `TeachingOwner` (`teachingKey` ownership, random `unverified:` incomplete-identity keys, per-table confirmed recovery), `CampusDefaultSchedule` (undergraduate 12-period defaults and exact-prefix completion; graduate schedules untouched). Exam writes share `permitsSource`; manual source checks do not write courses or exams. `TimetableSnapshotStore` is legacy snapshot restore only (new refreshes do not create file snapshots).
- Feature docs: [timetable-sharing](docs/timetable-sharing.md), [timetable-comparison](docs/timetable-comparison.md), [timetable-display-management](docs/timetable-display-management.md), [timetable-source-sync](docs/timetable-source-sync.md).

### Network Clients

- **PrServerClient**: GitHub HOA repo interactions (course resources, README, PR submission)
- **AgentBackendClient**: AI tool backend (Bocha search, RAG, web crawling)
- **EASWebSource**: 教务系统数据接口（Jsoup HTML / JSON）：`BenbuEASWebSource`（本部，URL 统一取 `BenbuGateway` 的 HTTPS `:1080` 常量，门户别名带 `-s`、教务等不带 `-s`）、`WeihaiEASWebSource` 与威海研究生源、`ShenzhenAcademicWebSource` / `ShenzhenTimetableWebSource`（深圳本研 API 与网页会话兜底）；成绩响应结构与 403/网页过期双状态规则见 [成绩查询规则](docs/score-query.md)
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

The same checker rejects textual `cn.limpu.hita.ui.` references in Kotlin/Java sources under `app/src/main/java/cn/limpu/hita/data/` and `timetable-core/src/main/`; the original app protocol/comparison paths remain guarded if files are reintroduced there. Historical exceptions in `scripts/layer_allowlist.txt` match an exact source path plus reference; remove the entry when its reference disappears. PR CI compares exceptions with the PR base commit and rejects additions or replacements. Push CI (push branches include `main` and `beta`) also passes `github.event.before` as the baseline (falling back to `origin/main` for new branches with an all-zero `before`), and CI checkout uses `fetch-depth: 0`. Only local runs without `--base-ref` check current state alone. When `docs/README.md` exists, it also enforces doc index coverage (`docs/*.md` excluding `README.md` and `document-inventory.md` must be linked from `docs/README.md`) and keeps archive paths/banners out of the `## ... 现行有效` section. Run `python3 scripts/check_repository.py --base-ref origin/beta` (`origin/main` when working on `main`) locally after fetching; see [README_DEV.md](README_DEV.md) for scope and baseline initialization.

PDF resources come from the pinned PDFBox Android dependency. Initialize `PDFBoxResourceLoader` in `HApplication` before parsing; do not reflect into internal CMap caches or re-copy library assets. Chinese PDF regression tests use predefined GB1/CNS1 CMaps without embedded ToUnicode shortcuts; run `PdfResourceInstrumentedTest` on a device after changing PDF dependencies or packaging.

## 开发者守则（Agent 必遵）

以下仅约束 Agent 自身的工具操作；需要真人或 r 老师完成的动作不得代办、代签或伪称已执行。用户当次明确指令优先，本节优先于下文与之冲突的默认流程（尤其覆盖旧有的「Review 和构建通过后 commit 无需确认」和「紧急修复直接合入 main」两条默认说法）。

1. **文档与经验库**：动笔前先查 [文档索引与维护规范](docs/README.md) 的「放哪决策表」和模板，确认目标不在归档参考区。功能/配置改动**优先更新已有专题文档的对应小节**（写清现行规则、背景、影响与验证方式，验证只写实际跑过的结果并单列未验证项；不按 PR/日期新建功能流水文档，不改根 `README.md`）；全新业务文档放 `docs/<主题>.md` 并在 `docs/README.md` 登记，环境/命令/联调说明写 `README_DEV.md`；发版或推送更新同步核对文档与 `docs/app-update.md` 版本溯源。反复或有参考价值的问题按 [经验库](docs/experience/README.md) 格式写入 `docs/experience/` 并登记关键词索引（日常新增文档无需改 `docs/document-inventory.md` 盘点快照）。
2. **本地提交纪律**：提交信息使用 conventional commits（说明做了什么、为什么），仅暂存本功能明确文件，严禁 `git add .` / `git commit -a` 混入无关改动。
3. **实机自测后推送/合并**：push 或合并 PR 到 `beta` 前，须用户明确告知开发者本人实机自测通过并授权推送/合并（编译、JVM 单测、模拟器测试不算）。发用户群的测试版只用合入 `beta` 后从 `beta` 构建且测试无问题的包。
4. **新 beta 门禁**：准备发新 beta 前，核对至少两名开发者已验证测试包（覆盖修改与未修改部分）且 Mock 回归已实际运行通过（CI 默认不传 `mockJw`，跳过不算通过）；证据不齐只报告缺口，不推进发布。
5. **转正式门禁**：`beta` 发布未满 48 小时、缺两人期满复测通过确认或有未闭环遗留问题时，不执行也不准备 `beta` → `main` 发布合并，提示修复后递增版本号进新一轮 beta。
6. **分支与构建来源**：开发分支从最新 `origin/beta` 切出，PR 只合 `beta`；测试包与 beta 包从合入后的 `beta` 干净提交构建（本地 `.diag` 个人自测包除外）。仅正式版发布由 r 老师将 `beta` 合入 `main`；不向 `main` 直接提交或提日常合并 PR。
7. **收尾清理清单**：任务或 PR 结束时列出本次涉及的远程临时分支与未关闭 PR 及处理建议；经用户授权后才删远程分支或关 PR（只动 `origin`）。
8. **版本号与签名**：出测试包/beta 包时递增 `app/build.gradle` 的 `appVersionCodeValue` 并同步上调其配置期下限门禁（`versionName` 按约定递增）；`release` 用 `keystore.properties` 正式签名，`debug` 固定 debug 密钥配 `.diag` 后缀，`benchmark` 用 debug 签名配 `.benchmark` 后缀；**测试包签名不能和已有测试包冲突**：本地诊断测试包始终使用同一 debug 密钥与 `.diag` applicationId，不更换密钥覆盖已有测试包，也不与正式版 release 签名混用同一 `applicationId`。
9. **交付包信息**：交付对外 APK 时附文件名、完整 commit SHA、`beta` 分支来源、版本名/`versionCode`、签名类型、大小与 `SHA-256` 供发用户群留存回退；未实际发群只写「待发用户群留存」，不删除仍需回退的历史包。
10. **r 老师执行发布**：beta/正式 Release 或 Pre-release 创建与附件上传、分发仓 `update.json` 推荐变更、`beta` → `main` 发布合并均由 r 老师执行。Agent 默认只做版本/签名/`sourceCommit`/SHA-256 核验、构建与变更日志草稿，仅执行用户明确点名授权的单步。

### Agent 易错红线（本仓实测犯过，防复发）

以下错误在本仓真实发生过。新增同类错误时按 `docs/experience/README.md` 的 `agent-mistake` 流程合并补充，本小节最多 12 条。

- **乱切共享目录分支踩并行任务**：不在未查 `git status` 和并行会话的共享目录 `switch`/`checkout` → 默认在 `ovnfs` 独立检出工作，绝不 stash/reset 他人未提交改动。
- **用 `;`/换行串命令掩盖失败退出码**：前一条断言失败、后面命令成功会让整体 exit=0 → 每条验证命令单独看退出码，脚本用 `set -e` 或 Python `subprocess.run(..., check=True)`；给 Windows `git.exe -C` 传 `D:/...` 而非 `/d/...`。
- **误提交或漏提交路径**：`git add .`/`git commit -a` 混入他人 staged 改动；`git mv`/`git rm` 后按草稿默认勾选漏掉文件 → 只 stage 明确文件清单；`git mv`/`git rm` 后在草稿中逐个 `take` 路径与 pre-existing 单元（`take` 第二参起是单元号，不是路径）并核对最终 `paths`。
- **规则/段落乱放或搬迁留双份**：往根 `README.md` 写开发规范、往归档文档补现行规则、拆段后没删原文 → 严格按 `docs/README.md` 放哪表落笔；搬迁后断言源位置旧关键词为 0、目标完整存在。
- **不查代码就写符号与类型**：凭旧文档或印象写类/方法/存储介质（如把 Room 表 `score_detail_cache` 当偏好、抄已删的 `AgentChatViewModel.parsePdfFile`）→ 落笔前先 `git grep` 核实类、常量、方法存在与类型（含大小写）。
- **把跳过/环境异常混报通过**：MockJW 被 CI 跳过说成无回归、symlink 权限报错 `WinError 1314` 说成通过或逻辑缺陷 → 明确区分「通过/跳过/环境失败/逻辑失败」，通过数只认本次 JUnit XML。

### CI 失败处理与经验回填（Agent 必遵）

- **先查库再动手**：CI 失败后先按 [CI 失败经验库](docs/experience/ci-failures.md) 第 1 节确认失败的 job 与具体报错/测试类，并用报错关键词在该文档检索已知根因；禁止不查原因就 `gh run rerun --failed` 碰运气，禁止靠快速连推触发 `cancel-in-progress` 掩盖红灯，禁止把「本地单次跑过」当作偶发失败已修复。
- **按失败 job 做对应验证**：`assembleDebug` + `testDebugUnitTest` **不编译也不运行 `src/androidTest`**，UI 或测试改动必须跑受影响的设备测试（至少先编译 `assembleDebugAndroidTest`）。模拟器参数对齐 CI（API 35 `google_apis`、`x86_64`、4G RAM、`swiftshader_indirect`、关动画），且只操作专用测试 AVD。
- **修好后同批回填经验文档**：修复 CI 失败的同一批提交里，把案例追加到 [CI 失败经验库](docs/experience/ci-failures.md)（写 run ID、commit SHA、失败 job/测试、报错签名、已证实根因与推断的区分、修复与验证证据），新发现的流程坑补进「CI 流程易错细节」节；新增一级类别时在 [经验库索引](docs/experience/README.md) 的 CI 专库节登记。日常 CI 失败只更新这一个文档，不新建零散 CI 复盘文件。

## Development Workflow

### 每次会话开始时 — Codex 必须执行

先确认 `origin` 指向 `HIT-A/HITA_Android`，再按当前工作分支获取对应远端基线并比较（日常开发比 `origin/beta`；在 `main` 分支做正式发版维护时比 `origin/main`）。

```bash
git fetch origin
git log HEAD..origin/beta --oneline   # main 分支上改为 origin/main
```

有差异 → 报告用户，等用户决定 merge/rebase 后再继续。

### 每次会话开始时 — 用户提供

告诉 Codex：
1. 要做什么功能（一句话目标）
2. 涉及哪些文件/模块（如果知道的话）
3. 是先出方案再写代码，还是直接动手

### 功能开发流程
```
明确需求 → [出方案] → 写代码 → Review → 构建与文档验证 → Commit（门禁见开发者守则）
```

| 步骤 | 做什么 | 谁的职责 |
|------|--------|----------|
| 1. 明确需求 | 描述功能：数据来源、展示形式、边界情况 | 你 |
| 2. 出方案 | 列出实现路径和取舍，等你确认 | Codex（可选，大功能建议走） |
| 3. 写代码 | 按方案实现，修改最少文件 | Codex |
| 4. Review | 让 Codex 检查自己写的代码有没有问题 | Codex |
| 5. 构建验证 | `./gradlew assembleDebug` 与 `./gradlew testDebugUnitTest`，同步相关文档与经验库 | Agent 或开发者 |
| 6. Commit | 本地验证通过后按功能分类提交，conventional commits 格式（仅暂存明确文件） | Agent |

### 分支规范
```
feat/xxx        # 新功能
fix/xxx         # bug 修复
refactor/xxx    # 重构（不改行为）
chore/xxx       # 构建、发布、文档等维护
```
日常开发从最新 `origin/beta` 切短期分支（含 `docs/*`），PR 只提 `beta`；合并去向见开发者守则第 6 条，合入后按第 7 条清理远程分支。

### 提交与推送纪律

- Review 与本地验证通过后按功能分类 commit（conventional commits），仅暂存本功能明确文件；用户明确要求不提交时不提交。
- Push、合并 PR 前先过开发者守则第 3 条（开发者本人实机自测通过 + 用户授权）；只推 `origin`，不维护或推送 `fork`。
- Commit 授权不包含 Push；不得因已提交而自动推送、合并或发布。

### 提交前检查
- [ ] `./gradlew assembleDebug` 与 `./gradlew testDebugUnitTest` 通过
- [ ] 改动限定在功能范围内，没有顺手改无关文件
- [ ] 删掉调试用的 log / Toast
- [ ] 硬编码的字符串优先放 `strings.xml`
- [ ] 文档已按守则第 1 条同步
- [ ] Commit message 说明「做了什么、为什么」

### Android 公测发布

公测与正式版发布均由 r 老师执行（开发者守则第 10 条），前置门禁见守则第 3–5、8、9 条；Agent 默认只做核验、构建与变更日志草稿，仅执行用户明确授权的单步。正式版查询和下载仍使用 [HIT-A/HITA_Android](https://github.com/HIT-A/HITA_Android/releases)。

公测分发技术步骤（由 r 老师执行或在其明确授权下核对）：

1. 版本修改先合入主仓库的 `beta` 分支，记录干净构建的完整提交 ID。版本名使用 `X.Y.Z-beta.N` 或 `X.Y.Z-rc.N`，构建号高于两渠道历史最高值。
2. 在 [公测分发仓库](https://github.com/HIT-A/HITA_Android_Beta) 创建 Pre-release，附上版本化 APK 和 `SHA256SUMS.txt`。该仓库的新发布标签指向分发记录，构建来源由 `sourceCommit` 标识。禁止在主仓库发布 Beta 或 RC 附件，旧正式版会选到这些版本。
3. 按[公测流程](https://github.com/HIT-A/HITA_Android_Beta/blob/main/docs/release.md)核验签名、附件和镜像，在分发仓库运行 `python -B -m tools.check_source --fetch` 校验构建来源，通过后再单独更新分发仓库的 `main/update.json`。仅推送客户端代码不会改变推荐。
若升级 `AppDatabase.VERSION`，同步更新 `AppDatabaseUpgradePathTest.SHIPPED_VERSIONS` 并验证数据库升级。

公测构建源码按分发清单 `sourceCommit` 追溯，不要把分发标签当源码提交。`3.3.6-beta.6`–`3.3.6-beta.9` 的构建号与 `sourceCommit` 对照统一维护在 [应用内更新](docs/app-update.md#公测源码与推荐)，不在此重复抄录。保留既有标签、附件和清单历史。

### Release 发布（正式版关键约束，r 老师执行）

正式版发版由 r 老师执行，Agent 仅在获用户明确授权时协助准备/核对。本节恢复自 `main` 分支（此前 `beta` 合并分发仓时曾覆盖丢失，需保留到正式发版合回 `main`）：

1. 准备版本：更新 `app/build.gradle` 的 `appVersionCodeValue` 和 `appVersionNameValue`；正式版在 `main` 落地时由 r 老师同步 `README.md` 版本徽标与「最新版本」文字（**日常开发不改根 `README.md`**，保持它与 `main` 的项目门面一致）。若升了 `AppDatabase.VERSION`，同步更新 `AppDatabaseUpgradePathTest.SHIPPED_VERSIONS` 并验证数据库升级。
2. 在 `HIT-A/HITA_Android` 创建正式 Release，**创建时一次性附上全部资产**（版本化文件名 + 校验和）：

```bash
cp app/build/outputs/apk/release/app-release.apk HITA_v<version>.apk
sha256sum HITA_v<version>.apk > SHA256SUMS.txt

gh release create v<version> --repo HIT-A/HITA_Android --target <branch> \
  --title "HITA v<version>" --notes-file <正文文件> HITA_v<version>.apk SHA256SUMS.txt
```

> **`HIT-A/HITA_Android` 启用了 immutable releases，创建即锁定**：`gh release upload` 会被拒（`Cannot upload assets to an immutable release`），删除后重建同名 tag 也会被拒（`tag_name was used by an immutable release`）——**tag 永久占用、无法补救**，不要「先 create 再 upload」。查询/开关（仅管理员）：`gh api repos/HIT-A/HITA_Android/immutable-releases`；关闭用 `gh api -X DELETE repos/HIT-A/HITA_Android/immutable-releases`，开启用 `-X PUT`（不是 `PATCH -F enabled=...`）。关闭开关也不能复用已占用的 tag 名；误操作只能换合规 tag 并把设置恢复开启。

- **tag 后缀约束**：`UpdateRepository.ParsedVersion.parse` 只把 `-release` / `-final` / `-ga` / `-stable`（及无后缀 `vX.Y.Z`）识别为正式版；`-alpha` / `-beta` / `-rc` 或其他词会被当预发布，导致版本号退化、已装同号用户收不到更新。换 tag 时后缀只用上述四个之一。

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
