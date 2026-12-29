# 文档索引

本文件把仓库文档按**当前是否有效**分开放置，避免把历史审计、设计稿和测试台账误当作现行规范。
全量文档分类盘点与已执行的删去/归档记录见 **[文档盘点与处置清单](document-inventory.md)**。

- **现行有效**：随功能和配置改动同步维护的文档。
- **归档参考**：已完成的一次性审计、设计稿、实施计划与阶段测试台账。保留用于追溯，不再随代码更新；与当前代码冲突时以代码和现行文档为准。

## 一、现行有效文档

### 项目与开发入口

| 文档 | 内容 |
| --- | --- |
| [README.md](../README.md) | 项目门面说明：版本徽章、下载入口、功能与 AI 介绍、ReAct 架构与 License（与 `main` 保持一致，发版时更新徽标） |
| [README_DEV.md](../README_DEV.md) | 开发环境、MockJW 联调、BuildConfig、成绩与登录规则、CI 与资源检查 |
| [AGENTS.md](../AGENTS.md) / [CLAUDE.md](../CLAUDE.md) | 供 Agent 读取的项目说明、开发工作流与执行约束（两文件保持同步） |
| [document-inventory.md](document-inventory.md) | 全仓 Markdown 分类盘点与删去/归档记录 |

### 功能、协议与更新

| 文档 | 内容 |
| --- | --- |
| [academic-calendar.md](academic-calendar.md) | 校历解析与课表标题的周次口径 |
| [analytics-v2.md](analytics-v2.md) | 使用统计 v2：事件、队列与隐私边界 |
| [app-update.md](app-update.md) | 应用内更新检查/下载/安装与公测 `sourceCommit` 溯源表 |
| [pdf-resources.md](pdf-resources.md) | PDFBox 资源、中文 CMap 解析与回归验证（现行解析入口为 `DocumentTextParser`） |
| [timetable-sharing.md](timetable-sharing.md) | 离线课表分享（HITA1 token / ICS）协议与边界 |
| [timetable-comparison.md](timetable-comparison.md) | 课表双人对比与共同空闲时间规则 |
| [timetable-display-management.md](timetable-display-management.md) | 课表显示目标（单表/组合）与课表管理、版本恢复 |
| [timetable-source-sync.md](timetable-source-sync.md) | 教务课表刷新、调课确认、个人编辑保护、账号归属、12 节作息与提醒重排 |

### 登录与网络

| 文档 | 内容 |
| --- | --- |
| [login-session-persistence.md](login-session-persistence.md) | 网页登录态持久化、本部 HTTPS 网关（`-s` 规则）与身份不完整隔离 |
| [notice-portal-login.md](notice-portal-login.md) | 深圳校园通知门户 HTTP/CAS 登录（对应 `CampusNoticeParser.PORTAL_URL`；校园通知重构合入后需复核） |
| [weihai-eas-network-entry.md](weihai-eas-network-entry.md) | 威海教务入口可达性与现行实现（现行代码结论以第七、八节为准，前文为 2026-11-10 调研历史） |

### 经验库、测试、发版与兼容性记录

| 目录/文件 | 内容与状态边界 |
| --- | --- |
| [experience/](experience/README.md) | 工程经验库（可检索的排障与预防经验，带关键词索引） |
| [testing/README.md](testing/README.md) | 测试分层、测试集脚本与现行硬约束（`testing/` 内其余 6 篇为建设期快照，见下文归档区） |
| [releases/](releases/) | 正式版更新日志存档（`v3.1.2`–`v3.3.5`）；公测版本与源码提交对照见 [app-update.md](app-update.md)，公测 Release notes 以分发仓预发布正文为准 |
| [live-course/compatibility.md](live-course/compatibility.md) | 实时课程通用降级规则、厂商实测记录与 ColorOS 待验证关注点（当前厂商均如实标为「未测试」） |

## 二、归档参考（仅追溯，不当现行规范）

以下文件保留在原处（部分内含指向当前源码或其他文档的相对链接，原地保留可避免断链，原因见[文档盘点与处置清单](document-inventory.md)第五节），**只作历史参考**：

| 目录/文件 | 时间与性质 | 阅读注意 |
| --- | --- | --- |
| [archive/](archive/)（32 篇） | 重构阶段审计（`refactor/`）、专项审计（`audits/`，含已移入的暗色对比度审计）、测试建设台账（`testing/`）与早期设计稿（`design/`） | 已在归档目录，见 [archive/README.md](archive/README.md)；早期设计也可直接看 [archive/design/](archive/design/) |
| [audit/](audit/README.md)（16 篇） | 2026-11-14 ~ 11-19 iOS 对齐差异审计、迁移执行与今日页迭代记录 | README 已写明：非零代码改动，`verify_citations.py` 当前实测不过（44/207 失败） |
| [superpowers/](superpowers/)（30 篇：`specs/` 19 + `plans/` 11） | 2026-07 ~ 11 各功能设计稿与实施计划 | 文首「状态/未实现/授权」停留在写作当时；部分方案后来改过（如对比改为独立界面） |
| [ux-motion-audit/](ux-motion-audit/report.md)（3 篇） | `d1def433` 基线体验与动效审查、`spec.md`、`plan.md`；已纳入 3.3.2 合并 | 一次性审查与验收记录，不代表 3.3.2 之后全部交互未再变化 |
| `testing/` 内 6 篇阶段一快照 | [test-ledger.md](testing/test-ledger.md)、[feature-test-mapping.md](testing/feature-test-mapping.md)、[four-tier-design.md](testing/four-tier-design.md)、[architecture-decision.md](testing/architecture-decision.md)、[flaky-test-governance.md](testing/flaky-test-governance.md)、[deletion-rationale.md](testing/deletion-rationale.md) | 测试建设期基线统计与决策依据；现行规则只看 [testing/README.md](testing/README.md) 硬约束和实际 JUnit XML |

## 三、维护约定

1. **新增现行功能说明**：放在 `docs/` 根目录并在「一、现行有效文档」登记；不要新建目录后又漏登索引。根 `README.md` 保持项目门面，不堆放开发规范或过程台账。
2. **发版或推送更新**：核对版本溯源、`README_DEV.md` 和相关功能文档；正式版 Release notes 放 `releases/v<版本>.md`，版本号与 `README.md` 徽标在正式版落地 `main` 时更新。
3. **经验沉淀**：反复出现或有参考价值的工程问题写入 [experience/](experience/README.md) 并登记关键词，不只写进一次性审计报告。
4. **过程记录归档**：一次性审计、实施计划、验证台账写完后在文首标明基线 commit、日期和「归档参考」性质，并同步 `document-inventory.md`。若移入 `archive/`，必须修正所有入站相对链接并跑 `python3 scripts/check_repository.py`。
