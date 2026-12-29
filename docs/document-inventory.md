# 项目文档盘点与处置清单

本文记录仓库文档的当前分类与已执行的删去/归档结果。
盘点基线为 `docs/beta-sync` 的 `6de95121`（原有 `.md` 共 **116 篇**）；文档整理过程中新增 8 篇 `.md`，经确认**删去 3 篇**、**归档移动 3 篇**（另把根 `README.md` 恢复为与 `origin/main` 完全一致的 blob `0951ba7e…`，不增减篇数）。

> **定位说明：本文件是本次整理的一次性盘点快照，不是日常维护清单。**
> 下面的 121 篇计数对应整理完成、尚未拆出成绩专文时的提交 `78c01f1a`。后续补齐文档规范时按新「放哪规范」从 `README_DEV.md` 拆出了 `docs/score-query.md`（现行有效，已在 [docs/README.md](README.md) 登记），并给归档参考文档补了文首横幅；**这些后续变动不再回改本快照的 121 行路径清单**。日常新增或修改文档请只看和维护 [docs/README.md](README.md) 的「现行有效文档」表，无需更新本文件。

快照时点（提交 `78c01f1a`）跟踪 `.md` 为 **121 篇**，全部落在下面两个分类中：
**第一节「现行有效」34 篇 + 第二节「归档参考」87 篇 = 121 篇**。
第三节（3 篇已删）和第四节（3 篇移动映射）只是变更备查，不计入 121 篇。

## 一、目前有用（现行有效，现存 34 篇）

| 路径 | 当前作用与有效性说明 |
| --- | --- |
| `README.md` | 项目门面 README（徽章、下载、用户群、功能与 AI 工具说明、ReAct 图、License）。已恢复为与 `origin/main` 完全相同的文件，防止 `beta` → `main` 合并时覆盖 `main` 的项目 README |
| `README_DEV.md` | 开发环境、MockJW 联调、BuildConfig、成绩与登录规则、CI 与资源检查；含实用网址维护位置说明，不含开发者守则 |
| `AGENTS.md` | Agent 项目说明、精简后的 Agent 执行约束与工作流（团队开发者守则仅放在 Agent 文件中） |
| `CLAUDE.md` | 与 `AGENTS.md` 同步（仅保留 Claude/Codex 称谓差异） |
| `docs/README.md` | 文档总索引，区分「现行有效」与「归档参考」 |
| `docs/academic-calendar.md` | 校历口径、三校区公开源、`Asia/Shanghai` 周次归一与缓存重试，对应 `AcademicCalendarRepository` |
| `docs/analytics-v2.md` | 使用统计 v2 协议、队列上限、租约与隐私边界 |
| `docs/app-update.md` | 双渠道更新、清单换源、签名校验、旧附件回退、`beta.6`–`beta.9` `sourceCommit` 对照表 |
| `docs/login-session-persistence.md` | 本部 HTTPS `:1080` `-s` 规则、身份不完整隔离、深圳无感续期 |
| `docs/notice-portal-login.md` | 深圳通知门户 `http://info.hitsz.edu.cn/`（与 `CampusNoticeParser.PORTAL_URL` 一致）。提示：并行分支 `feat/more-refactor-campus-notice-weihai-lab` 改校园通知模块合入后需复核本篇 |
| `docs/pdf-resources.md` | PDFBox 初始化与 GB1/CNS1 回归测试；已把失效的 `AgentChatViewModel.parsePdfFile` 改为现行 `DocumentTextParser` |
| `docs/timetable-sharing.md` | `HITA1` 口令协议与存储规则（含当时验证数字） |
| `docs/timetable-comparison.md` | 独立对比界面、作息一致性约束、周次与视口规则 |
| `docs/timetable-display-management.md` | `DisplayScopeResolver` 显示目标、组合课表、版本恢复 |
| `docs/timetable-source-sync.md` | 教务源同步、归属、提醒与 12 节作息专文 |
| `docs/weihai-eas-network-entry.md` | 威海教务入口专文：第七、八节为现行实现，前六节为保留的调研历史；对应 `WeihaiEasEntryPolicy` |
| `docs/testing/README.md` | 现行测试硬约束、`test-suites.sh` / `test-report.py` 入口；顶部已注明同目录 6 篇阶段一文档为快照 |
| `docs/live-course/compatibility.md` | 通用降级规则与厂商实测状态；已并入 ColorOS 待验证关注点，替代原 `coloros-test.md` |
| `docs/releases/v3.1.2.md` | 正式版更新日志存档（回退/追溯依据） |
| `docs/releases/v3.2.0.md` | 正式版更新日志存档 |
| `docs/releases/v3.3.0.md` | 正式版更新日志存档 |
| `docs/releases/v3.3.1.md` | 正式版更新日志存档 |
| `docs/releases/v3.3.2.md` | 正式版更新日志存档 |
| `docs/releases/v3.3.3.md` | 正式版更新日志存档 |
| `docs/releases/v3.3.4.md` | 正式版更新日志存档 |
| `docs/releases/v3.3.5.md` | 正式版更新日志存档 |
| `docs/document-inventory.md` | 本文档：分类盘点与删去/归档记录 |
| `docs/experience/README.md` | 经验库索引、条目格式与检索方法 |
| `docs/experience/2026-10-25-data-ui-layer-boundary.md` | 经验：data 与 timetable-core 分层门禁与 `layer_allowlist` |
| `docs/experience/2026-12-23-retrofit-suspend-continuation-keep.md` | 经验：Retrofit `suspend` 混淆须保留 `Continuation` |
| `docs/experience/2026-12-26-beta-source-commit-channel.md` | 经验：公测标签、`sourceCommit` 与发布渠道边界 |
| `docs/experience/2026-12-27-benbu-atrust-https-400.md` | 经验：本部 aTrust `:1080` 网关 HTTPS 与 `-s` 别名 400 |
| `docs/experience/2026-12-29-doc-citation-drift.md` | 经验：审计文档写死行号与「引用全部有效」漂移 |
| `docs/experience/2026-12-29-jdk21-windows-gradle-invocation.md` | 经验：JDK 21 与非 MSYS bash 下 Windows Gradle 调用 |

## 二、只用归档（归档参考，现存 87 篇，不随代码更新）

以下文件只用于追溯当时的设计、审计与执行过程；与当前代码冲突时以代码和第一节现行文档为准。
其中 `docs/archive/` 内的 **32 篇**位于物理归档目录，其余 **55 篇**因链接约束**原地保留路径**（原因见第五节）。

### 2.1 `docs/archive/`（32 篇：含本次移入的 3 篇）

- `docs/archive/README.md`
- `docs/archive/audits/2026-11-27-repo-audit.md`
- `docs/archive/audits/ci-cd-audit.md`
- `docs/archive/audits/dark-mode-contrast-audit.md`
- `docs/archive/audits/data-layer-consistency-audit.md`
- `docs/archive/audits/performance-audit-2026-11.md`
- `docs/archive/audits/security-credential-audit.md`
- `docs/archive/design/CAMPUS_ARCHITECTURE.md`
- `docs/archive/design/DATA_STRUCTURE_DESIGN.md`
- `docs/archive/refactor/agent-03-ui-refactor-report.md`
- `docs/archive/refactor/agent-03-ui-review.md`
- `docs/archive/refactor/refactor-handoff.md`
- `docs/archive/refactor/refactor-stage3-audit.md`
- `docs/archive/refactor/refactor-stage345-plan.md`
- `docs/archive/refactor/refactor-stage4-audit.md`
- `docs/archive/refactor/refactor-stage5-audit.md`
- `docs/archive/testing/actual-changes.md`
- `docs/archive/testing/baseline-report.md`
- `docs/archive/testing/commit-and-rollback.md`
- `docs/archive/testing/coverage-and-mutation.md`
- `docs/archive/testing/delivery-index.md`
- `docs/archive/testing/emulator-e2e-plan.md`
- `docs/archive/testing/emulator-verification.md`
- `docs/archive/testing/execution-results.md`
- `docs/archive/testing/final-report.md`
- `docs/archive/testing/implementation-plan.md`
- `docs/archive/testing/self-review.md`
- `docs/archive/testing/speed-optimization.md`
- `docs/archive/testing/test-cleanup-plan.md`
- `docs/archive/testing/test-effectiveness-review.md`
- `docs/archive/testing/test-gaps.md`
- `docs/archive/testing/timing-comparison.md`

### 2.2 `docs/audit/`（16 篇，原地归档参考）

- `docs/audit/README.md`
- `docs/audit/2026-11-14-ios-android-feature-diff.md`
- `docs/audit/2026-11-14-migration-options.md`
- `docs/audit/2026-11-15-handoff.md`
- `docs/audit/2026-11-15-migration-execution.md`
- `docs/audit/2026-11-15-parity-recheck.md`
- `docs/audit/2026-11-17-today-foundation.md`
- `docs/audit/2026-11-17-today-summaries.md`
- `docs/audit/2026-11-17-today-ui.md`
- `docs/audit/2026-11-18-today-course-colors.md`
- `docs/audit/2026-11-18-today-device-regression.md`
- `docs/audit/2026-11-18-today-exam-scope.md`
- `docs/audit/2026-11-18-today-fixed-layout.md`
- `docs/audit/2026-11-18-today-history-visibility.md`
- `docs/audit/2026-11-18-today-redesign.md`
- `docs/audit/2026-11-19-today-page-handover.md`

同目录非 Markdown 脚本 `docs/audit/verify_citations.py` 原地保留（报告引用它）；`README.md` 已写明当前实测退出码 1（44/207 项失败），不作为 CI 门禁。

### 2.3 `docs/superpowers/`（30 篇：19 specs + 11 plans，原地归档参考）

- `docs/superpowers/specs/2026-07-31-theme-font-system-design.md`
- `docs/superpowers/specs/2026-08-03-shenzhen-course-selection-demo-design.md`
- `docs/superpowers/specs/2026-08-10-user-feedback-drawer-design.md`
- `docs/superpowers/specs/2026-09-24-eas-credential-autologin-design.md`
- `docs/superpowers/specs/2026-10-09-timetable-comparison-design.md`
- `docs/superpowers/specs/2026-10-09-timetable-sharing-design.md`
- `docs/superpowers/specs/2026-10-10-timetable-display-management-design.md`
- `docs/superpowers/specs/2026-11-07-weihai-graduate-academic-parity-design.md`
- `docs/superpowers/specs/2026-11-07-weihai-graduate-grader-todos-design.md`
- `docs/superpowers/specs/2026-11-15-b0-b1-safety-and-data-spec.md`
- `docs/superpowers/specs/2026-11-15-b2-b3-quick-wins-and-reminders-spec.md`
- `docs/superpowers/specs/2026-11-15-b4-b5-content-and-system-spec.md`
- `docs/superpowers/specs/2026-11-15-b6-b7-b8-ui-extensions-protocols-spec.md`
- `docs/superpowers/specs/2026-11-15-ios-parity-migration-design.md`
- `docs/superpowers/specs/2026-11-16-timetable-versions-and-source-diff-design.md`
- `docs/superpowers/specs/2026-11-16-today-page-optimization-design.md`
- `docs/superpowers/specs/2026-11-18-today-fixed-summary-layout-design.md`
- `docs/superpowers/specs/2026-11-18-today-visual-redesign.md`
- `docs/superpowers/specs/2026-11-19-unified-todo-design.md`
- `docs/superpowers/plans/2026-07-31-theme-font-system.md`
- `docs/superpowers/plans/2026-09-24-eas-credential-autologin.md`
- `docs/superpowers/plans/2026-10-09-timetable-comparison.md`
- `docs/superpowers/plans/2026-10-09-timetable-sharing.md`
- `docs/superpowers/plans/2026-10-10-timetable-display-management.md`
- `docs/superpowers/plans/2026-11-15-b0-b1-safety-and-data.md`
- `docs/superpowers/plans/2026-11-15-b2-b3-quick-wins-and-reminders.md`
- `docs/superpowers/plans/2026-11-15-b4-b5-content-and-system.md`
- `docs/superpowers/plans/2026-11-15-b6-b7-b8-ui-extensions-protocols.md`
- `docs/superpowers/plans/2026-11-16-today-page-optimization.md`
- `docs/superpowers/plans/2026-11-19-unified-todo.md`

### 2.4 `docs/ux-motion-audit/`（3 篇，原地归档参考）

- `docs/ux-motion-audit/report.md`
- `docs/ux-motion-audit/spec.md`
- `docs/ux-motion-audit/plan.md`

### 2.5 `docs/testing/` 阶段一过程文档（6 篇，原地归档参考）

- `docs/testing/architecture-decision.md`
- `docs/testing/deletion-rationale.md`
- `docs/testing/feature-test-mapping.md`
- `docs/testing/flaky-test-governance.md`
- `docs/testing/four-tier-design.md`
- `docs/testing/test-ledger.md`

## 三、已执行的删去（3 篇，备查；当前仓库已不存在）

| 已删原路径 | 删去理由与信息去向 |
| --- | --- |
| `docs/useful-links.md` | 仅一行「本次新增条目」流水，信息源本来就在 `UsefulLinksActivity.kt` 与 `strings.xml`；维护规则已并入 `README_DEV.md` 常见陷阱「实用网址维护」 |
| `docs/live-course/coloros-test.md` | 纯空待验证清单，与 `compatibility.md` 重复；ColorOS 待验证关注点已并入 `docs/live-course/compatibility.md` |
| `app/src/main/java/cn/limpu/hita/data/model/timetable/DEFAULT_TIMETABLE_DESIGN.md` | 旧「默认课表统一存放 EAS/AI」设计已被推翻（现由 `DisplayScopeResolver` 管理显示目标，`cleanupDefaultDuplicateTimetablesAfterImport` 清理历史默认课表重复项），引用的 `getOrCreateDefaultTimetable` 不存在；原文保留在 Git 历史中可追溯 |

## 四、已执行的归档移动（3 篇；新路径已计入第二节）

| 原路径（已不再使用） | 现路径（已计入第二节 87 篇） | 归档原因 |
| --- | --- | --- |
| `app/src/main/java/cn/limpu/hita/data/source/web/eas/CAMPUS_ARCHITECTURE.md` | `docs/archive/design/CAMPUS_ARCHITECTURE.md` | 早期 EAS 架构稿（`jwdb.hit.edu.cn`、`List<ermItem>` 笔误、威海考试标不支持已不符 `WeihaiEASWebSource.getExamItems` 实现），移出源码目录 |
| `app/src/main/java/cn/limpu/hita/data/model/eas/DATA_STRUCTURE_DESIGN.md` | `docs/archive/design/DATA_STRUCTURE_DESIGN.md` | `TermItem` ID 原则仍可参考，但 `ExamItem` 缺 `memoId` 等现行字段、未覆盖威海研究生源与 `ExamQueryRequest`，部分过时，移出源码目录 |
| `docs/dark-mode-contrast-audit.md` | `docs/archive/audits/dark-mode-contrast-audit.md` | 脚本生成的一次性审计产物（29 项修复前明细）；`scripts/check_dark_contrast.py` 2026-12-29 实测仍 `exit=0`，已加归档横幅指向脚本复跑 |

移动前三篇均已核实：无其他 Markdown 文件通过相对链接指向它们、自身无相对路径 Markdown 链接，移动后未产生断链（已跑 `check_repository.py` 复核）。

## 五、为什么其余归档参考原地保留不移动

第二节中除 `docs/archive/` 外，还有 **55 篇**归档参考（`docs/audit/` 16、`docs/superpowers/` 30、`docs/ux-motion-audit/` 3、`docs/testing/` 6）保留在原路径。这是因为核查到实际相对链接约束：

1. **`docs/testing/` 的 6 篇**：`docs/archive/testing/` 内的 `delivery-index.md`、`self-review.md`、`test-effectiveness-review.md` 直接链接了 `test-ledger.md`、`feature-test-mapping.md`、`flaky-test-governance.md` 等文件，移入 `docs/archive/` 会打断归档区自身互链。
2. **`docs/ux-motion-audit/` 的 3 篇**：`report.md` 用 `../../app/...` 指向源码，往 `docs/archive/` 下多移一层后 `../../` 只到 `docs/`，源码路径全部断链。
3. **`docs/audit/` 16 篇与 `docs/superpowers/` 30 篇**：`docs/superpowers/specs/` 下多份设计稿用 `../../audit/...` 链接 `docs/audit/`，只搬其中一个目录都会断链。

对这些文件统一用「`docs/README.md` 索引归入归档参考区 + 目录 README / 本清单标明边界」的方式管理，既区分了现行与历史，又不破坏追溯链接。
