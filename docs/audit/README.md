# iOS → Android 功能差异审计与迁移记录（2026-11-14 至 11-19）

> **状态：历史过程记录，仅作归档参考，不指导当前开发。**
> 本目录记录 2026-11-14 至 2026-11-19 的 iOS（`HITA-Aura`）与 Android 功能差异审计、迁移方案、26 项迁移执行及「今日页」后续迭代记录。相关迁移工作早已启动并合入后续版本，**不是「业务代码零改动」的纯静态审计目录**。
> 文中的文件路径、行号、测试通过数和状态描述均对应 2026-11 当时的基线；与当前代码冲突时，以当前源码和 [`docs/README.md`](../README.md) 的现行说明为准。

## 引用校验器的当前实测状态（2026-12-29 复核）

- 原记录称 `python docs/audit/verify_citations.py`「236 条引用全部有效」。**该承诺仅对应 2026-11-14 审计基线，现已失效。**
- 2026-12-29 在本仓 `6de95121` 上实测：`python docs/audit/verify_citations.py` 返回 **退出码 1，已校验 207 条引用中 44 项失败**（典型如 `NavigationFragment.kt:589-596 超出文件行数 187`、`UpdateRepository.kt:18-260 超出文件行数 156`，以及对相邻目录 `HITA-Aura` 内 `*.swift` 文件的行数/路径不匹配）。
- 该脚本同时依赖本地相邻位置的 iOS 仓库 `HITA-Aura` 目录结构，不纳入 CI。保留它仅用于在原始基线环境复现当时报告，**不要按它的当前报错去修改现行代码，也不要在文档里继续声称它现在通过**。背景与预防见[审计文档行号漂移经验](../experience/2026-12-29-doc-citation-drift.md)。

## 当时基线构建快照（2026-11-14 记录，非当前测试数）

| 项 | 当时结果 |
| --- | --- |
| `:app:assembleDebug`（JDK 21） | BUILD SUCCESSFUL |
| `:app:testDebugUnitTest` | 1071 项，0 失败，0 错误，1 跳过 |
| `timetable-core` / `component` / `hitauser` | 57 / 7 / 4 项，0 失败 |

当前构建与测试入口及命令以 [`README_DEV.md`](../../README_DEV.md) 和 [`testing/README.md`](../testing/README.md) 为准。

## 文件清单

### 审计与迁移方案

| 文件 | 内容 |
|---|---|
| [2026-11-14-ios-android-feature-diff.md](2026-11-14-ios-android-feature-diff.md) | 审计报告：86 项差异（A–J 十域 + K 补漏）及当时的双端 `路径:行号`（行号已随代码演进失效） |
| [2026-11-14-migration-options.md](2026-11-14-migration-options.md) | 迁移方案：方案 A/B/C/D 取舍、依赖图与 86 项决策表 |
| [verify_citations.py](verify_citations.py) | 当时的引用校验器脚本（当前实测已不过，见上方说明） |

### 迁移执行与复核（2026-11-15）

| 文件 | 内容 |
|---|---|
| [2026-11-15-migration-execution.md](2026-11-15-migration-execution.md) | 26 项迁移的落地范围、分批进度、阻塞项、与规格的偏离、已知缺陷及当时测试记录 |
| [2026-11-15-handoff.md](2026-11-15-handoff.md) | 迁移阶段交接说明与遗留事项 |
| [2026-11-15-parity-recheck.md](2026-11-15-parity-recheck.md) | 对齐复核记录 |

### 「今日页」迭代实施与验证（2026-11-17 至 11-19）

| 日期 | 文件 | 内容 |
| --- | --- | --- |
| 11-17 | [2026-11-17-today-foundation.md](2026-11-17-today-foundation.md) | 今日页基础结构实施记录 |
| 11-17 | [2026-11-17-today-summaries.md](2026-11-17-today-summaries.md) | 今日页摘要信息实施记录 |
| 11-17 | [2026-11-17-today-ui.md](2026-11-17-today-ui.md) | 今日页界面实施记录 |
| 11-18 | [2026-11-18-today-course-colors.md](2026-11-18-today-course-colors.md) | 今日页课程配色调整记录 |
| 11-18 | [2026-11-18-today-device-regression.md](2026-11-18-today-device-regression.md) | 当时设备回归验证记录 |
| 11-18 | [2026-11-18-today-exam-scope.md](2026-11-18-today-exam-scope.md) | 考试卡片显示范围实施记录 |
| 11-18 | [2026-11-18-today-fixed-layout.md](2026-11-18-today-fixed-layout.md) | 固定摘要布局实施记录 |
| 11-18 | [2026-11-18-today-history-visibility.md](2026-11-18-today-history-visibility.md) | 历史可见性调整记录 |
| 11-18 | [2026-11-18-today-redesign.md](2026-11-18-today-redesign.md) | 今日页视觉重做实施记录 |
| 11-19 | [2026-11-19-today-page-handover.md](2026-11-19-today-page-handover.md) | 今日页阶段交接记录 |
