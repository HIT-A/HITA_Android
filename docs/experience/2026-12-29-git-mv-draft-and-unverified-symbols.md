# `git mv`/`git rm` 在草稿提交中的选中与未核实的符号引用

## 背景与现象

在收尾提交文档删去、移动和整理时，两类错误重复发生：

1. **搬移文件与提交草稿工具不配合**：
   - 用 `git mv` / `git rm` 操作后调用 `commit.draft()`，这 8 个文件全部落在草稿的 `Unrecorded` 区（因为改动由 git 二进制产生，未被编辑器记录器归因），而移动目标文件只自动选中了后来 `edit` 加的 2 行横幅（`◐ +2 of +83; left out: pre-existing`）。如果直接 `commit()`，会只提交一小半文件或漏掉整个移动。
   - 想一次 `take` 多个路径写成 `d.take("path1", "path2", ...)`，工具把第二个参数起当成**单元号**，抛 `has no unit "path2"`。
2. **凭印象引用类名、方法、存储类型**：
   - 抄旧文档 `docs/pdf-resources.md` 里的 `AgentChatViewModel.parsePdfFile`（`git grep` 一查早已不存在，实际在 `DocumentTextParser`）；上一轮还在 `CAMPUS_ARCHITECTURE.md` 横幅里写「威海考试暂不支持已与现行代码不符」时未当场核实，复核才去查 `WeihaiEASWebSource.getExamItems`（确认实际有 `/kscx/queryKcForXs` 实现）。
   - 准备给成绩专文写代码入口时，差点沿用原 `README_DEV.md` 的笼统措辞把 `score_detail_cache` 描述成偏好缓存，实际它是 Room 表（`ScoreCacheEntity.kt` `tableName = "score_detail_cache"`、`ScoreCacheDao.kt`）。
   - 自写镜像断言脚本用 `"Claude" in line` 检查差异行，漏掉大写的 `# CLAUDE.md` 导致假失败；正则又漏匹配了带中文尾注的列表行，误报「文档漏了 2 个文件」。

## 根因与证据

- `commit` 命名空间的草稿按「记录器追踪到的编辑行为」预选，外部原生命令（`git mv`、`git rm`、Python 脚本写文件）产生的是 `Unrecorded` 或被标为 `pre-existing` 的新增行。`take` 的签名是 `d.take(path, *units)`（JS 亦支持 `{ units: [...] }`），不是可变参数路径列表。
- 历史文档长期滞后于代码重构（包名迁移、功能拆分后旧类名仍在正文里），直接复制旧文档里的类名/常量名等于继承错误；对文档中的存储描述也不能凭名称字面猜介质。
- 断言正则写得过严（如要求整行严格匹配 `` - `path` `` 不允许尾注），把格式差异当成数据缺失；字符串包含检查忽略大小写差异。

## 影响范围

所有通过 omp `commit` 工具提交文件移动/删除的 Agent 任务、所有写技术文档或写自定义核验脚本的 Agent。

## 解决方案与预防

- **提交含移动/删除的改动前先看草稿全貌**：先 `await commit.draft(...)` + `await d.only(...)`，`print(d)` 看 `Selected` / `Unrecorded` / `left out` 三栏；`Unrecorded` 项逐个 `await d.take(path)`（一个调用传一个路径）；新增文件含 `pre-existing` 单元时先 `await d.show(path)` 看单元号（如 `1a`、`1b`），再 `await d.take(path, "1a", "1b")` 显式选中。提交前确认摘要里**没有** `◐`、`left out`、`Unrecorded:`、`?`（Review）残留，且 `d.commit` 返回的 `pathCount` 等于预期改动文件总数。
- **写符号/存储类型前先核实**：任何写进文档的类名、方法名、常量名、表名，先用 `git grep -n --fixed-strings` 在对应 `*.kt`/`*.java` 查一次并看一眼定义行（确认是 `object`、Room `@Entity`、文件还是偏好）；文档搬迁引用旧类名时必须同步更新为现行类名。
- **写核验脚本时让正则适配明确契约，而不是反过来猜**：文档列表统一固定格式（本轮已把 `document-inventory.md` 的统一为固定格式）；比较类名/文件路径用精确预期集合比对；断言失败先区分「被测代码/文档错了」还是「核验脚本写错了」，不许为了消报错改弱有效断言。

## 验证方式

- 提交后立即在仓库里用 `git ls-tree -r --name-only <commit>` 或 `git show --stat <commit>` 核对文件删除/新增数量，并确认 `git status` 无遗漏改动。
- 用 `git grep` 对文档中列出的每个核心类名逐一验证返回非空（例如 `ShenzhenAcademicWebSource`、`ScoreQueryStatePolicy`、`ScoreCacheDao` 均已实测命中对应文件）。

## 关键词

`agent-mistake`, `commit.draft`, `d.take`, `Unrecorded`, `pre-existing`, `git mv`, `git rm`, `1a` 单元号, `AgentChatViewModel.parsePdfFile`, `DocumentTextParser`, `score_detail_cache`, `ScoreCacheEntity`, `CLAUDE` 大小写
