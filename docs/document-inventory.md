# 项目文档盘点与处置清单

盘点基线：`docs/beta-sync` 的 `6de95121`（基于 `origin/beta` `c4e72471`）。基线中原有 `.md` 文件共 **116 篇**，另有一个非 Markdown 辅助脚本 `docs/audit/verify_citations.py`。
本次提交新增 8 篇 `.md`（本清单、`experience/README.md` 与 6 篇经验条目），全部属于「现行有效」，提交后全仓 `.md` 共 **124 篇**。

本清单严格按五个**互斥类别**划分，每篇原有文档只归一类，合计恰好等于 116。

## 汇总

| 类别 | 篇数（原 116 篇中） | 本轮动作 | 后续是否需要你确认 |
| --- | --- | --- | --- |
| 一、目前有用（现行有效，持续维护） | 26 | 保留；修正了 `pdf-resources.md` 过时类名，补全了 `README.md` / `AGENTS.md` / `CLAUDE.md` / `docs/README.md` / `testing/README.md` | 否（内容随本分支审查） |
| 二、已过时/过程完成，仅作归档参考（原地保留） | 84 | 不改文件正文事实（`docs/audit/README.md` 除外，已改为归档说明），在 `docs/README.md` 和 `docs/testing/README.md` 归入归档区 | 否（不删不移，零风险） |
| 三、建议删去 | 3 | **未删**，仅列出与无损替代方案（`useful-links` 维护规则已先并入 `README_DEV.md`） | **是，待你确认后执行** |
| 四、建议移动归档（移入 `docs/archive/`） | 3 | **未移动**，仅列出目标位置与链接核验结论 | **是，待你确认后执行** |
| **合计** | **116** | | |

> 另外列在「建议删去 / 建议移动归档」里的 6 篇文件目前仍在工作区原位置，没有删除或改名；本轮只更新了索引和状态说明，方便你在合入前审阅。

---

## 一、目前有用的文档（现行有效，26 篇原有 + 8 篇新增）

### 仓库根与 Agent 入口（4 篇）

| 路径 | 当前作用 | 备注 |
| --- | --- | --- |
| `README.md` | 人类开发者 beta 开发规范、分支模型与守则摘要 | 本轮已按守则 6/10 修正 `main`/`release/*` 合入方向与 r 老师发布职责 |
| `README_DEV.md` | 环境、JDK/SDK、MockJW、BuildConfig、成绩与登录、CI 与资源检查权威说明 | 本轮已补充实用网址维护规则；大量现行规则主文档 |
| `AGENTS.md` | Codex/Agent 项目说明、开发流程与开发者守则全文 | 本轮已写入开发者守则并同步冲突小节 |
| `CLAUDE.md` | Claude Code 项目说明与开发者守则全文 | 与 `AGENTS.md` 同步修改，仅保留 Claude/Codex 称谓差异 |

### `docs/` 现行功能与网络说明（12 篇，含 `docs/README.md`）

| 路径 | 有效性与核对依据 |
| --- | --- |
| `docs/README.md` | 文档总索引；本轮按「现行有效 / 归档参考 / 待删去」重新分组 |
| `docs/academic-calendar.md` | 校历口径、三校区公开源、`Asia/Shanghai` 周次归一、缓存与重试间隔，对应 `AcademicCalendarRepository`（现行） |
| `docs/analytics-v2.md` | 使用统计 v2 协议、队列上限、租约与隐私边界，`CLAUDE.md`/`AGENTS.md` 也引用它（现行） |
| `docs/app-update.md` | 双渠道更新、清单换源、签名校验、旧附件回退、`beta.6`–`beta.9` `sourceCommit` 表（上一轮已同步最新） |
| `docs/login-session-persistence.md` | 本部 HTTPS `:1080` `-s` 规则、身份不完整隔离、深圳无感续期（上一轮已同步最新） |
| `docs/notice-portal-login.md` | 深圳通知门户 `http://info.hitsz.edu.cn/`；已核实 `docs/beta-sync` 上 `CampusNoticeParser.PORTAL_URL` 确为该值（现行）。**提示**：另一并行分支 `feat/more-refactor-campus-notice-weihai-lab` 正在改校园通知模块，将来合入 `beta` 后需重新核对本篇与 `network_security_config.xml` |
| `docs/pdf-resources.md` | PDFBox 初始化与 GB1/CNS1 回归测试；本轮已把失效的 `AgentChatViewModel.parsePdfFile` 修正为现行 `DocumentTextParser` |
| `docs/timetable-sharing.md` | `HITA1` 口令协议与存储规则（现行协议参考，含当时验证数字） |
| `docs/timetable-comparison.md` | 独立对比界面、作息一致性约束、周次与视口规则（现行） |
| `docs/timetable-display-management.md` | `DisplayScopeResolver` 显示目标、组合课表、版本恢复（现行；教务变更段已指向上轮专文） |
| `docs/timetable-source-sync.md` | 教务源同步、归属、提醒与 12 节作息专文（上一轮新建，现行） |
| `docs/weihai-eas-network-entry.md` | 威海教务入口专文：第七、八节为现行实现，前六节明确保留 11-10 调研历史；对应 `WeihaiEasEntryPolicy` 仍存在（现行可用，建议后续把前六节调研拆归档，见备注） |

### 测试、兼容性、正式版日志（10 篇）

| 路径 | 有效性与核对依据 |
| --- | --- |
| `docs/testing/README.md` | 现行测试硬约束（禁用 `room-testing`、不删测试变绿、`style` NO-SOURCE 等）、`test-suites.sh` / `test-report.py` 均已在仓库确认存在；本轮已把快照提示覆盖到同目录全部 6 篇历史文档 |
| `docs/live-course/compatibility.md` | 含现行有效的「通用降级规则」（Android 16+ promoted ongoing notification / 旧版 ongoing 通知 / 权限关闭不显示）；表内 5 家厂商全部如实标注「未测试」，不作支持承诺 |
| `docs/releases/v3.1.2.md` | 历史正式版发布说明存档（回退/追溯依据，按版本留存，不修改） |
| `docs/releases/v3.2.0.md` | 同上 |
| `docs/releases/v3.3.0.md` | 同上 |
| `docs/releases/v3.3.1.md` | 同上 |
| `docs/releases/v3.3.2.md` | 同上 |
| `docs/releases/v3.3.3.md` | 同上 |
| `docs/releases/v3.3.4.md` | 同上 |
| `docs/releases/v3.3.5.md` | 同上 |

### 本次新增的现行文档（8 篇）

- `docs/document-inventory.md`（本清单）
- `docs/experience/README.md`（可检索经验库索引与写作模板）
- `docs/experience/2026-10-25-data-ui-layer-boundary.md`
- `docs/experience/2026-12-23-retrofit-suspend-continuation-keep.md`
- `docs/experience/2026-12-26-beta-source-commit-channel.md`
- `docs/experience/2026-12-27-benbu-atrust-https-400.md`
- `docs/experience/2026-12-29-jdk21-windows-gradle-invocation.md`
- `docs/experience/2026-12-29-doc-citation-drift.md`

---

## 二、已过时/过程已完成：建议只用归档（原地保留，84 篇）

这 84 篇都是已完成的一次性阶段记录，**只作归档参考、不随代码更新**；它们不需要删除（保留取舍与验证历史），也**建议原地保留而不物理移动到 `docs/archive/`**（原因见第五节链接约束）。

### 2.1 `docs/archive/`（29 篇，物理上已在归档区，保持现状）

- `docs/archive/README.md`
- `docs/archive/audits/2026-11-27-repo-audit.md`
- `docs/archive/audits/ci-cd-audit.md`
- `docs/archive/audits/data-layer-consistency-audit.md`
- `docs/archive/audits/performance-audit-2026-11.md`
- `docs/archive/audits/security-credential-audit.md`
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

判定：本来就是归档区，[archive/README.md](archive/README.md) 已写明使用约定，保持不动。

### 2.2 `docs/audit/`（16 篇，原地归档参考）

- `docs/audit/README.md`（**本轮已重写**：去掉「业务代码零改动」「236 条引用全部有效」的过时承诺，如实写明当前实测 44/207 项失败，补全 15 篇记录文件的完整目录）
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

同目录还有非 Markdown 脚本 `docs/audit/verify_citations.py`：随目录原地保留（报告引用了它），README 已注明当前实测失败，不作为 CI 门禁。

判定理由：iOS 对齐迁移（11 月中旬）和今日页迭代（11-17~19）早已实施完成并进入 3.3.x 系列；其中的行号引用实测已漂移失效，但迁移方案取舍和当时决策过程有追溯价值。

### 2.3 `docs/superpowers/`（30 篇：19 specs + 11 plans，原地归档参考）

**`specs/`（19 篇）**：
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

**`plans/`（11 篇）**：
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

判定理由：这些是 Superpowers 工作流产生的历史设计稿和实施计划，原文记录的设计确认状态（如「进入实施阶段」「尚未实现」「对比在原周课表展示」）停留在 2026-07~11 写作当时，不能直接代表今天的代码。但它们保存了需求取舍的「为什么」，且现行 `docs/timetable-display-management.md` 等文档有链接指向其中文件，因此**归档保留、原地不动**（原 `docs/README.md` 把 `superpowers/` 放在现行目录区，本次已移入归档参考区）。

### 2.4 `docs/ux-motion-audit/`（3 篇，原地归档参考）

- `docs/ux-motion-audit/report.md`
- `docs/ux-motion-audit/spec.md`
- `docs/ux-motion-audit/plan.md`

判定理由：`plan.md` 明确标注「已合并至 `main`，并纳入 3.3.2 发布范围」，是一次性 UX 审查与实施验收产物。其中的交互原则（归属、确认、防误写）仍有参考价值，但审查发现的问题行号（如 `MainActivity.kt#L124-L177`）为 `d1def433` 基线，不应再当现行待办清单。原地保留原因见第五节（含 `../../app` 相对链接）。

### 2.5 `docs/testing/` 内的阶段一过程文档（6 篇，原地归档参考）

- `docs/testing/architecture-decision.md`（当时四种测试方案取舍，保留「为什么不全量上 Espresso」的决策依据；正文「零 UI 断言」等统计已过时）
- `docs/testing/deletion-rationale.md`（CL-1/CL-2/CL-3 测试删除台账；其中「禁用 `room-testing`」硬约束已提炼进现行 `docs/testing/README.md`，台账本身为历史记录）
- `docs/testing/feature-test-mapping.md`（阶段一覆盖映射，已标历史快照）
- `docs/testing/flaky-test-governance.md`（阶段一 `Thread.sleep` 风险清单，属当时排查记录）
- `docs/testing/four-tier-design.md`（标题即「四类测试体系设计（阶段一）」，现行入口已收敛到 `testing/README.md`）
- `docs/testing/test-ledger.md`（2026-11-08 基线台账，已标历史快照）

判定理由：现行测试规则已由 `docs/testing/README.md` 承载，这 6 篇只保留建设期依据；原地保留是因为 `docs/archive/testing/` 内的交付索引和自评文档反向链接它们（见第五节）。

---

## 三、建议删去的文档（3 篇）

这 3 篇**没有历史取舍价值或核心结论已被代码推翻，留在原地只会误导人或 Agent**，建议删除。本轮**尚未执行删除**。

### 3.1 `app/src/main/java/cn/limpu/hita/data/model/timetable/DEFAULT_TIMETABLE_DESIGN.md`

- **问题**：主张「默认课表统一存放 EAS 导入的内容和 AI 创建的内容」，并写不存在的 `getOrCreateDefaultTimetable` 调用。现行代码早已改为按课表 `code`、显示目标 `DisplayScopeResolver` 和组合管理课表；`EASTimetableImportRepository.cleanupDefaultDuplicateTimetablesAfterImport`（约第 890 行）专门**清理历史遗留的重复默认课表**（注释原文：「早期版本可能把 EAS 导入课程放入默认课表，升级后同一学期会同时存在……」）。
- **位置危害**：放在 `app/src/main/java/.../model/timetable/` 源码包里，Agent 改模型或导入逻辑时极易当成现行设计遵循。
- **链接影响**：全仓 **0** 个其他 Markdown 文件引用它，删除零断链。
- **备选**：若你希望连历史方案也留档，可改放入 `docs/archive/design/`（与第四节一起移动），不必强删。

### 3.2 `docs/useful-links.md`

- **问题**：正文只有「本次新增条目」一行的流水记录（深圳「财务报销」链接），条目数据源本来就维护在 `UsefulLinksActivity.kt` 和 `strings.xml`。文档标题写「维护说明」，实质只是一次性变更流水。
- **链接影响**：基线上只有 `docs/README.md` 引用它；本轮已从 `docs/README.md` 现行表移除（`docs/README.md` 的「待删去」小节只用反引号路径提及，不用 Markdown 链接），删除零断链。
- **信息无损处理**：本轮已把「实用网址在 `UsefulLinksActivity.kt` 与 `strings.xml` 维护、按校区栏目同步更新」的维护规则直接写入 `README_DEV.md`「常见陷阱」一节，因此**删除该文件不丢失任何维护知识**。

### 3.3 `docs/live-course/coloros-test.md`

- **问题**：全文只有 13 行，写着「尚未在 ColorOS 真机验证」加 6 项空待验证勾选项，自 2026-09-24 起从未补充任何实测记录；而 `docs/live-course/compatibility.md` 的表格中已经有 OPPO / OnePlus ColorOS 行（同样如实标「未测试」）。两篇维护同一事实且都是空白。
- **链接影响**：全仓 **0** 个其他 Markdown 文件引用它，删除零断链。
- **信息无损处理**：ColorOS 待验证关注点（流体云/promoted notification、缩略/展开态、权限降级）可加 1 句进 `compatibility.md`（或在确认删除时一并加上），其余内容完全重复。

---

## 四、建议移动归档的文档（3 篇）

这 3 篇不适合留在源码目录或 `docs/` 现行根目录，但内容有一定追溯/生成价值，建议 **`git mv` 到 `docs/archive/` 对应子目录**，不改写正文历史结论。本轮**尚未移动**。

| 原路径 | 建议移动目标 | 原因与现状 | 链接安全性（已用脚本核实） |
| --- | --- | --- | --- |
| `app/src/main/java/cn/limpu/hita/data/source/web/eas/CAMPUS_ARCHITECTURE.md` | `docs/archive/design/CAMPUS_ARCHITECTURE.md` | 早期 EAS 架构稿：域名写 `jwdb.hit.edu.cn`、构造器写 `EASRepository(private val easToken)`、接口返回写错 `List<ermItem>`、功能表把威海考试标为 ❌（实际 `WeihaiEASWebSource.getExamItems` 已实现 `/kscx/queryKcForXs` 查询期末/期中/补考）。上一轮已加历史警告横幅，但放源码目录仍易误读 | 全仓 **0** 个 Markdown 链接指向它；它自身只用 `/docs/...` 仓库根链接（`check_repository.py` 按根解析）和反引号提 `DATA_STRUCTURE_DESIGN.md`，**移动后断链数为 0** |
| `app/src/main/java/cn/limpu/hita/data/model/eas/DATA_STRUCTURE_DESIGN.md` | `docs/archive/design/DATA_STRUCTURE_DESIGN.md` | `TermItem` 字段与 `yearCode-termCode` ID 匹配原则仍与现行 `TermItem.kt` 一致；但 `ExamItem` 示例缺后续新增的 `memoId` / `isMemo()`（本地考试备忘），未覆盖 `WeihaiGraduateEASWebSource`、`ExamQueryRequest` 等现行入口 → 部分过时，宜归档不宜当现行模型说明 | **0** 个其他 Markdown 文件链接它（只有同目录上篇在反引号文本里提到名字）；它自身 **0** 个 Markdown 链接，**移动后断链数为 0**（建议顺手把上篇反引号备注更新为归档位置） |
| `docs/dark-mode-contrast-audit.md` | `docs/archive/audits/dark-mode-contrast-audit.md` | `scripts/check_dark_contrast.py` 生成的一次性审计报告（29 项修复前明细）；2026-12-29 实测脚本仍 `exit=0`（当前对比度仍全达标），结论本身没坏，但属于「脚本可随时重跑生成最新表」的审计产物，归档更贴切 | 全仓 **0** 个其他 Markdown 文件链接它（`docs/README.md` 只用文字和反引号提及它，未建指向原路径的 Markdown 链接）；它自身 **0** 个 Markdown 链接，**移动后断链数为 0** |

移动后执行清单（届时由我一次完成）：
1. `git mv` 上述 3 个文件到目标位置（新建 `docs/archive/design/` 目录），同步修正 `docs/README.md`、本清单和 `CAMPUS_ARCHITECTURE.md` 中提及 `DATA_STRUCTURE_DESIGN.md` 的文字备注。
2. 跑 `python scripts/check_repository.py --base-ref origin/beta` 确认零断链、零分层问题。

---

## 五、为什么部分「归档参考」原地保留不移动

你问到「哪些只用归档、哪些要删去/移走」时，一个关键工程约束是**断链成本**。用脚本查过实际相对链接后，以下目录虽然内容已属归档，但**原地保留 + 在 `docs/README.md` 标明「归档参考」比在文件系统里再搬一次更安全**：

1. **`docs/testing/` 的 6 篇阶段一文档**：`docs/archive/testing/` 内的 `delivery-index.md`（链接其中 5 篇以上）、`self-review.md`、`test-effectiveness-review.md` 直接链接了 `test-ledger.md`、`feature-test-mapping.md`、`flaky-test-governance.md` 等文件。若把它们移入 `docs/archive/testing/`，归档区自身的相对路径就会批量失效，必须同时改多个历史归档原文；原地保留则不碰任何历史记录。
2. **`docs/ux-motion-audit/`（3 篇）**：`report.md` 内部用 `../../app/src/main/...` 相对路径指向仓库源码。`ux-motion-audit/` 现在在 `docs/` 下两层（`docs/ux-motion-audit/report.md` → `../../` = 仓库根）；如果移到 `docs/archive/ux-motion-audit/`（深一层），`../../` 只会指到 `docs/`，所有源码路径链接全部断链。
3. **`docs/superpowers/` 与 `docs/audit/`（46 篇）**：`superpowers/specs/` 下的 `2026-11-15-ios-parity-migration-design.md` 用 `../../audit/...` 链接 `docs/audit/`，`2026-11-18-today-visual-redesign.md` 也链接 `../../audit/...`。若只把 `docs/audit/` 移进 `docs/archive/`，这些跨目录链接会断；两个大目录都保持原位，链接全部完好。

因此本轮采用的策略是：**物理移动只针对「0 入站引用、自身无相对链接」的 3 个孤立文件；其余归档文档全部原地保留，通过 `docs/README.md` 索引分组 + 文件首行状态说明来清晰区分「现行」与「归档」**，达到目录干净且不破坏追溯链接的目的。
