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
| [README_DEV.md](../README_DEV.md) | 开发环境、MockJW 联调、BuildConfig、工程操作与缓存入口说明、CI 与资源检查（业务规则正文放专题文档） |
| [AGENTS.md](../AGENTS.md) / [CLAUDE.md](../CLAUDE.md) | 供 Agent 读取的项目说明、开发工作流与执行约束（两文件保持同步） |
| [document-inventory.md](document-inventory.md) | 2026-12 文档整理的一次性盘点快照与删去/归档备查（非日常维护清单） |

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
| [score-query.md](score-query.md) | 深圳成绩查询主/回退通道、可选汇总隔离、403/过期双状态、信封校验与学期合并规则 |
| [campus-contacts.md](campus-contacts.md) | 校园通讯录（一校三区离线数据、拼音/混写/场景搜索与 UI）、「更多资源」入口与 More 页登录/校区可见性规则 |
| [more-campus-services.md](more-campus-services.md) | 功能扩展三校区隔离与三段间距、本部/威海校园卡与图书馆、深圳评教（麦可思协议）与「课程浏览和选课」合并规则 |
| [agent.md](agent.md) | AI 助手 ReAct 链路、21 个工具能力矩阵、执行层登录/校区鉴权、自定义 OpenAI 兼容接口与安全规则 |

### 登录与网络

| 文档 | 内容 |
| --- | --- |
| [login-session-persistence.md](login-session-persistence.md) | 网页登录态持久化、本部 HTTPS 网关（`-s` 规则）与身份不完整隔离 |
| [notice-portal-login.md](notice-portal-login.md) | 深圳校园通知门户 HTTP/CAS 登录（对应 `CampusNoticeParser.PORTAL_URL`；校园通知重构合入后需复核） |
| [weihai-eas-network-entry.md](weihai-eas-network-entry.md) | 威海教务入口可达性与现行实现（现行代码结论以第七、八节为准，前文为 2026-11-10 调研历史） |

### 经验库、测试、发版与兼容性记录

| 目录/文件 | 内容与状态边界 |
| --- | --- |
| [experience/](experience/README.md) | 工程经验库（可检索的排障与预防经验，带关键词索引；CI 失败经验集中放在 `ci-failures.md`） |
| [experience/ci-failures.md](experience/ci-failures.md) | **CI 失败经验库**：远程历史 CI 失败根因与修复提交、典型偶发/逻辑失败案例、CI 流程易错细节与 Agent 回填规范（CI 失败先查此文，修好后同批回填） |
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

## 三、文档维护规范（放哪、怎么写、怎么登记）

本节是人和 Agent 补文档时共用的文档工程规范。核心原则：**先查本索引确认目标文档在现行区，再动笔；改旧小节优先于建新文件。**

### 3.1 放哪里（按内容类型查这张表）

| 你要写的内容类型 | 写到哪里 | 登记与注意事项 |
| --- | --- | --- |
| 修改已有业务功能、协议或规则的现行行为 | 更新对应的已有 `docs/<主题>.md` 专题文档的**对应小节** | **不要按日期、commit 或 PR 编号新建「本次改动说明」流水文档**，也不要在文末堆「某月某日改为…」补丁；直接把旧句子改成当前真实行为。背景原因可在该小节用一两句备注保留并注明基线 |
| 全新业务功能、独立协议或缓存/同步规则（无对应专题文档） | 新建 `docs/<英文短横线主题>.md` | 按下方 3.2 模板写，并在本页「一、现行有效文档」对应表格**加一行 Markdown 链接**。业务规则不要塞进 `README_DEV.md` 或根 `README.md` |
| 开发环境、构建/测试命令、MockJW 联调、BuildConfig、权限、CI 操作说明 | `README_DEV.md` 对应小节 | 只写工程操作与入口。若引用某业务规则（如课表同步、成绩、登录），在 `README_DEV.md` 留 2–3 行入口摘要并链接 `docs/` 专题文档，详细规则正文放专题文档（对齐课表、登录、成绩三篇的分工） |
| 反复出现或排查成本高、跨版本易复发的踩坑与排障结论（网关、签名、混淆、环境、版本溯源等） | `docs/experience/YYYY-MM-DD-<主题>.md` | 严格按 [experience/README.md](experience/README.md) 的六小节模板写并登记到对应索引表（技术经验登记技术索引表；若犯错主体是 Agent 自身的工具/协作/流程行为，走 `agent-mistake` 专表流程，同步提炼红线到 `AGENTS.md`/`CLAUDE.md`） |
| CI 构建/检查/仪器测试失败的经验与教训 | [experience/ci-failures.md](experience/ci-failures.md)（唯一集中文档） | 新案例追加到对应类别小节（含 run ID、SHA、报错签名、根因、修复与验证），流程类坑更新「CI 流程易错细节清单」；新增一级类别才在 `experience/README.md` 补类别行，不新建零散 CI 复盘文档 |
| 发版与推送更新 | 正式版日志：`docs/releases/v<版本>.md`；公测溯源表：`app-update.md` | 正式版 Release notes 一项一行写用户可感知变化；公测逐版正文以分发仓 Pre-release 为准，本仓 `app-update.md` 维护 `sourceCommit` 与构建号对照，不重复维护两份公测日志 |
| 一次性审计报告、功能迁移方案/实施计划、阶段验证台账等过程记录 | **新产生的**直接放进 `docs/archive/audits/`（审计）、`docs/archive/refactor/`（重构台账）或按内容建 `docs/archive/` 子目录文件，并在 [archive/README.md](archive/README.md) 登记 | 文首必须写「历史归档、基线 commit、日期、仅作追溯」横幅；**新过程记录不要再散落在 `docs/` 根目录**。`docs/` 下那 55 篇原地保留的归档参考是历史存量（为保相对链接不移动），不要往里追加现行内容 |

> **归档红线（人和 Agent 都适用）**：以下位置都是**归档参考**，grep 命中时看到文首「历史归档」提示请立即停手，**严禁向这些文件追加现行规则、修改它们的结论来对齐新代码，或把它们链接进「一、现行有效文档」**：
> - `docs/archive/`、`docs/superpowers/`、`docs/audit/`、`docs/ux-motion-audit/` 下全部文档；
> - `docs/testing/` 除 `README.md` 外的 6 篇阶段一快照；
> - `README_DEV.md` 与 `docs/` 专题文档里链接到上述目录的段落——只能把链接当作历史设计出处引用，不能把它们当现行规则来源。

### 3.2 现行功能文档怎么写（最小骨架模板）

新建 `docs/<主题>.md` 或重写过时专题文档时，使用下面四个固定二级标题（顺序保持一致）：

````markdown
# <主题名称>

<一句话说明本主题解决什么问题、适用范围（校区/培养层次/版本基线），以及与其他专题文档的边界链接。>

## 代码入口与数据流
<核心类/对象/接口与所在路径（以类名、常量、方法签名为主，少写易漂移的行号），数据从请求到落库/UI 的链路。>

## 现行规则与行为
<按「系统现在如何工作」分三级小节写清规则、分支条件与状态区分；设计背景融入对应规则旁的一两句说明，不按提交顺序堆历史补丁。>

## 影响与边界
<影响的模块、账号与数据隔离、缓存/版本兼容与数据库迁移边界、失败回退路径、明确不做的事。>

## 验证方式与未覆盖项
- 已验证：<测试类全名/路径、实际执行过的命令与结果、手工或真机验证步骤；未跑过的测试只写「已定义测试入口」并注明未重跑>
- 未覆盖 / 需真机验证：<尚未验证的场景，明确标出，绝不把跳过或未执行写成通过>
````

三条写作纪律：
1. **维护当前事实，不写 PR 流水**：规则变了直接替换旧描述；一次性的改动原因与提交号放 commit message、`docs/releases/` 或文末简短基线注记，不在正文按时间线叠加。
2. **少写死行号，多写符号**：引用 `ScoreQueryStatePolicy.sessionExpired`、`BenbuGateway.PORTAL_HOME` 这类稳定符号，而不是 `foo.kt:123`（原因见 [行号漂移经验](experience/2026-12-29-doc-citation-drift.md)）。
3. **示例数据合规**：只用虚构课表/成绩/账号数据，不写真实姓名、学号、Cookie、token 或完整请求头。

### 3.3 提交前文档自检

1. **只需维护这一份现行清单**：新建 `docs/<主题>.md` 或改动文档标题定位后，更新本页「一、现行有效文档」；新建经验条目更新 `experience/README.md` 对应表；新建归档文件更新 `archive/README.md`（原地归档存量补横幅则无需改任何清单）。
   - **标题锚点约定**：`## 一、现行有效文档` 这个二级标题里的「**现行有效**」四字是 CI 检查定位锚点，调整编号或括号备注可以，但不要删掉「现行有效」四字，也不要另起别的二级标题包含它；归档区标题不要含「现行有效」。
   - **CI 自动拦截两件事**（`scripts/check_repository.py`，仅在本文件存在时启用）：① `docs/` 根目录直属 `.md`（除 `README.md` 与 `document-inventory.md`）在本文件中没有任何有效 Markdown 链接（反引号提及或代码围栏里的示例链接不算）；② 含「现行有效」的二级标题区内链接了 `docs/archive/`、`docs/audit/`、`docs/superpowers/`、`docs/ux-motion-audit/` 路径、`docs/testing/` 下非 `README.md` 文件，或文首 10 行内带「历史归档」横幅的文档。该区标题被删掉也会直接报错（防止删标题绕过检查）。
   - [`document-inventory.md`](document-inventory.md) 是 2026-12 这次文档整理的**一次性盘点快照**，日常新增/修改文档**不需要**去改它那 121 行路径列表。
2. **跑断链与分层门禁**（Windows 上 `python3` 不在 PATH 时用 `python`）：

```bash
python3 scripts/check_repository.py --base-ref origin/beta
```

3. 根 `README.md` 与 `CLAUDE.md`/`AGENTS.md` 职责：根 `README.md` 只放项目门面且保持与 `main` 一致；文档工程规范只写在本页 `docs/README.md` 和 `AGENTS.md`/`CLAUDE.md` 的守则第 1 条（指向本页），不要在两处再各抄一份细则。
