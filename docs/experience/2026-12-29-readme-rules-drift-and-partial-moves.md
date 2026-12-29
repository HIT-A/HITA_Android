# 规则写进 README 反复返工与段落搬迁留双份

## 背景与现象

同一轮文档整理任务中，文档内容与结构选择上连续返工四次：

1. 把开发者守则摘要和分支规范写进了根 `README.md`；其实 `beta` 的根 `README.md` 早在合并原分发仓（`ad2a3e9b`、`54a2e29e`）时就把 `main` 的项目门面 README 覆盖成了 52 行开发规范短文，继续往上加内容会让将来 `beta` → `main` 合并直接抹掉 `main` 的徽章、下载链接与功能介绍。
2. 用户指出「开发者守则只让开发者的 Agent 看到」后，又先在 `AGENTS.md` 写了 10 行超长表格（每行四五百字），并把同一批规则在 `分支规范`、`提交与推送纪律`、`提交前检查`、`Android 公测` 四处重复抄写，导致用户再次要求精简去重。
3. 拆 `README_DEV.md` 里的深圳成绩规则到新文档时，分两次 `edit` 只删了第一行和最后一行，**中间 6 条旧成绩规则仍留在原位置**，新文档与 `README_DEV.md` 同时存在两份规则，违背单一事实源。
4. 用 `edit` 给 36 个文件末尾批量插横幅时，最后一块 `docs/testing/test-ledger.md` 因为 `@@:rep` 末尾空行被工具当作脚本块间距吞掉，横幅与下一行「生成时间」紧贴没有空行。另外 `README_DEV.md` 原有结尾还写着「设计说明保留在 `docs/superpowers/specs/`」，在把该目录标为归档后未同步改掉。

## 根因与证据

- 未先查清文件在 `main` 与 `beta` 的原始差异（`merge-base` 就是 `origin/main` `1e5f3e4`），凭当前分支文件名推断 `README.md` 的职责。
- 规则缺少唯一事实源和明确的读者对象分层：开发者守则（给 Agent 看）、文档工程规范（人和 Agent 共用，放 `docs/README.md`）、项目门面（`README.md` 与 `main` 一致）三者混在一起写，自然越写越长、重复三遍。
- 跨多个不相邻区块做局部 `@@:find`/`@@:rep` 移动文本时，只替换了首尾锚点，没有整段覆盖中间体；改完也没有立即 grep 源位置验证旧内容已消失。
- `edit` 工具规则明确写着「Blank rows after new text are spacing」，当某块是整个 `edit` 输入的最后一块时，结尾的空白行会被吃作分隔；只有中间用非空行夹住的空行才稳定保留。

## 影响范围

仓库根 README 在两个长期分支间的合并安全、Agent 常驻说明文件的阅读成本与执行一致性、业务规则的单一事实源维护。

## 解决方案与预防

- **三层各归其位**：
  - 根 `README.md`：保持与 `origin/main` 完全相同的项目门面，日常改动不碰它；版本徽标在正式版落地 `main` 时由 r 老师更新。
  - 开发者守则 / Agent 行为红线：只写 `AGENTS.md` 和 `CLAUDE.md`（两文件同步），压缩到一行一条只约束 Agent 工具操作；人专属细节不写。
  - 文档工程规范（放哪决策表、功能文档模板、归档红线、自检方法）：唯一写在 `docs/README.md` 的「三、文档维护规范」，其他文件只做指针不复制细则。
- **改结构前先读 `main` 对照**：动根级文档前跑 `git diff origin/main HEAD -- <文件>` 与 `git merge-base origin/main origin/beta`，确认不会污染合并。
- **搬迁段落必须一次性整段替换**：尽量用单个覆盖完整旧区块的 `@@:find`/`@@:rep`（从旧小节标题覆盖到下一小节标题前）；若分步处理，最后立刻运行脚本断言 `旧特征词 not in 源文件` 且 `特征词 in 目标文件`（本轮即用断言确认 `可选汇总不污染主成绩` 已从 `README_DEV.md` 消失）。
- **使用 `edit` 插空行时把下一非空行放进 find/rep**：空行放在两行非空文本中间，绝不放在整个替换块或整个输入脚本的最末尾。
- 改目录归档属性后，`grep` 全仓提及该目录「保留在 / 现行」的句子一并更新。

## 验证方式

- `git hash-object README.md` 与 `git rev-parse origin/main:README.md` 相等；用只读 `git merge-tree --write-tree origin/main <候选提交>` 验证合并后 `README.md` blob 不变（本轮实测输出 `0951ba7e…` 两边一致、exit=0）。
- 脚本断言搬迁关键词在源文件中为 0 次、目标文件中存在，并跑 `python scripts/check_repository.py` 验证无断链。

## 关键词

`agent-mistake`, `README.md`, 项目门面, `beta` 合入 `main`, 规则重复, 搬迁留双份, 单一事实源, `edit` 尾部空行, `merge-tree`, `git hash-object`
