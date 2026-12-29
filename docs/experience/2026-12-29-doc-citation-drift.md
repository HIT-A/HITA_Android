# 审计文档写死行号与「引用全部有效」承诺漂移

## 背景与现象

一次性审计报告在文档和校验脚本里承诺「`路径:行号` 全部有效」「基线测试 N 项」，数月后被开发者或 Agent 当成现行事实引用。2026-12-29 在 `docs/beta-sync`（`6de95121`）上实测 `python docs/audit/verify_citations.py`：**退出码为 1，已校验 207 条引用中 44 项失败**（例如 `NavigationFragment.kt:589-596 超出文件行数 187`、`UpdateRepository.kt:18-260 超出文件行数 156`，以及对相邻 iOS 仓库 `HITA-Aura` 的 `*.swift` 行数/路径检查失败）。但 `docs/audit/README.md` 和报告正文仍写着「236 条引用全部有效（0 失效）」「业务代码零改动」。

## 根因与证据

- 业务代码和相邻 iOS 仓库持续演进，文件行数、函数位置和甚至文件名都会变（例如上述 `NavigationFragment.kt` 在 beta 分支已只有 187 行，而审计报告引用的是当时的行号）。
- 审计校验器（如 `docs/audit/verify_citations.py`）依赖**本地相邻仓库的特定相对位置**（找 `HITA-Aura`）和当时行号，不在 CI 中运行；环境或代码变了就悄悄失效，没有任何门禁替它兜底。
- 文档目录索引（`docs/README.md`、`docs/audit/README.md`）如果长期保留「当前有效」「全部通过」的标题，会把历史快照误导成现行结论。

## 影响范围

所有引用 `docs/audit/`、`docs/superpowers/`、`docs/testing/` 台账或带行号设计文档的开发与 Agent 工作；Agent 若直接按旧行号去编辑文件，可能改错位置。

## 解决方案与预防

- **现行说明文档**优先写**类名、对象名、方法签名、协议字段与常量名**，少写死行号；确需指路时写文件路径 + 符号名（代码位置 `path` + 函数/常量名可搜索且不易漂移）。
- **一次性审计/计划文档**：必须在文首标明「历史记录，基线 commit `<完整或短 SHA>`，日期 `<YYYY-MM-DD>`，不随代码更新」，行号和「通过数」只代表当时基线。状态完成后归入归档参考（见 `docs/document-inventory.md`），不放在「现行有效」索引里。
- 校验脚本若依赖外部相邻仓库（如 `HITA-Aura`）或固定行号，说明里写清依赖环境与最后实测通过日期；**复跑失败时立即在 README 中如实记录当前实测失败结果，不要保留旧的「全部通过」承诺**。
- Agent 从旧设计稿/审计稿取上下文时，先用 `git grep` 确认类、方法、常量当前仍存在，再动手改代码。

## 验证方式

```bash
# 确认符号当前仍存在（返回非空）
git grep -n "TargetSymbol" -- "*.kt"
# 跑仓库门禁检查本地 Markdown 链接目标存在（不校验行号）
python scripts/check_repository.py --base-ref origin/beta
```

## 关键词

`路径:行号`, `verify_citations.py`, 引用失效, 基线 commit, `docs/audit`, `NavigationFragment.kt`, `HITA-Aura`, 快照边界
