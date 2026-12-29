# 工程经验库

本目录沉淀**反复出现或有参考价值的工程问题、排障结论与验证过的经验**，供团队开发者和 Agent 在改代码前检索复用。它对应开发者守则第 1 条：「反复出现或有参考价值的问题沉淀为可检索经验库」。

与 [`docs/archive/`](../archive/) 的区别：归档目录保存某次审计、重构或测试阶段当时的执行记录（不再更新、只用于追溯）；本目录保存**跨任务仍可复用的结论与排查方法**，若后续代码/机制改变导致结论失效，必须就地更新条目并在文首注明失效或替代关系。

## 何时必须写入经验库

满足以下任一条件，提交前就在本目录新建或更新条目（可并入当前改动的同一个文档 commit）：

- 同类构建、环境、混淆、分层、网关或发布问题**第二次及以上**出现，或首次出现但根因隐蔽、排查成本高、未来极易复发。
- 涉及多端/多网关/签名/版本溯源/CI 缓存等**外部约束**，仅凭读代码难以看出，但踩错代价大（如误发版给正式用户、覆盖安装签名冲突、网关 400）。
- 测试或验证方法本身被误用导致假阳性（如跳过算通过、行号引用漂移、无权限用例当作失败），已确认正确判读方式。

不写入：一次性功能进度、单次 PR 修改清单、未经源码或实测验证的猜测。

## 条目格式

- 文件名：`YYYY-MM-DD-<英文短横线主题>.md`（日期用首次沉淀日期；同日更新追加记录，不重命名已链接文件）。
- 正文固定六个二级标题，缺一不可：

```markdown
# <一句话结论式标题>

## 背景与现象
<在什么环境/操作下出现什么可观察现象；附基线 commit 或版本号>

## 根因与证据
<根因机制；源码常量/文件/提交/实测输出作为依据，区分已证实与未验证>

## 影响范围
<影响哪些模块、校区/培养层次、构建变体或发布渠道>

## 解决方案与预防
<正确做法与禁止做法；Agent 下次遇到同类情况先检查什么>

## 验证方式
<可复现的检查命令、测试类或手工核验步骤；只写实际验证过的方法>

## 关键词
<逗号分隔的中英文关键词，含常见报错原文、类名、域名，方便 grep / rg 检索>
```

## 检索方法

在仓库根目录用 `rg`（或 `grep -rni`）按报错原文、域名、类名检索：

```bash
rg -i "Bad Request|Continuation|Type T not present|sourceCommit" docs/experience/
```

## 当前经验索引

新增条目必须同步登记到下表（关键词列写最核心的检索词）：

| 日期 | 主题与条目 | 核心关键词 | 适用范围与状态 |
| --- | --- | --- | --- |
| 2026-10-25 | [data 层与 timetable-core 引用 UI 类的分层门禁](2026-10-25-data-ui-layer-boundary.md) | `cn.limpu.hita.ui.`, `layer_allowlist.txt`, `--base-ref`, 分层检查 | `data/`、`timetable-core`；现行有效 |
| 2026-12-23 | [Retrofit `suspend` 接口混淆后须保留 `Continuation`](2026-12-23-retrofit-suspend-continuation-keep.md) | `Continuation`, `proguard-rules.pro`, R8, `suspend`, Retrofit | Release/minify 构建；现行有效 |
| 2026-12-26 | [公测标签、`sourceCommit` 与发布渠道边界](2026-12-26-beta-source-commit-channel.md) | `sourceCommit`, `HITA_Android_Beta`, Pre-release, `UPDATE_ALLOW_PRERELEASE` | 公测/正式分发与版本溯源；现行有效 |
| 2026-12-27 | [本部 aTrust `:1080` 网关 400：HTTPS 与 `-s` 别名](2026-12-27-benbu-atrust-https-400.md) | `BenbuGateway`, `-s`, `:1080`, `400 Bad Request`, `jwts-hit-edu-cn` | 本部 Web 登录/教务/子系统入口；现行有效 |
| 2026-12-29 | [JDK 21 与非 MSYS bash 下 Windows Gradle 调用](2026-12-29-jdk21-windows-gradle-invocation.md) | `Type T not present`, JDK 25, `GradleWrapperMain`, `gradlew.bat`, `JAVA_HOME` | 本机 Windows 构建环境；现行有效 |
| 2026-12-29 | [审计文档写死行号与「引用全部有效」承诺漂移](2026-12-29-doc-citation-drift.md) | `路径:行号`, `verify_citations.py`, 引用失效, 基线 commit | 审计/设计文档维护；现行有效 |
