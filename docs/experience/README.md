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

## 两类经验与「Agent 反复做错的事」防复发闭环

经验库分两类内容，**新条目只登记到下方对应的一张索引表**，不要两边重复登记：

- **技术与工程经验**（网关、构建、混淆、分层、协议、版本溯源、环境路径等外部知识）：登记到下面的「技术与工程经验索引」。作用是在遇到同类技术问题时能被 `rg` 检索到。
- **Agent 行为与流程错误（标签 `agent-mistake`）**：Agent 自己在工具操作、分支协作、提交范围、文档维护、验证汇报上**实际做错**的事。**只写进本经验库挡不住它再犯**——因为 Agent 在犯错的那一步不会先去搜「我会犯什么错」。所以这类条目必须走下面的双层闭环。

### 触发条件与落地三步

满足任一触发条件，Agent 应在当前任务内（用户指定分支上）主动完成沉淀，不等下次再犯：

1. **触发条件**：用户明确纠正了 Agent 的错误做法；或同类行为错误第二次发生；或错误已经造成返工、回滚、他人工作区被干扰的风险。
2. **第一步：提炼常驻红线**。把教训压缩成**一行可执行禁令**（「错误做法 → 正确做法」）写进 `AGENTS.md` 和 `CLAUDE.md` 的 `### Agent 易错红线（本仓实测犯过，防复发）` 小节，保持两文件同步。该小节**最多 12 条**，满员时先合并同类或淘汰已不会发生的旧条目，不许无限加长。
3. **第二步：写详细复盘并打标签**。按上方六小节模板在本目录建 `YYYY-MM-DD-<主题>.md`，`## 关键词` 行**必须包含 `agent-mistake`**（可另加具体类名/命令关键词）。
4. **第三步：登记专表**。在下方的「Agent 行为错误（`agent-mistake`）索引」表加一行，注明对应红线条目和复盘根因。

清理或合并 `AGENTS.md` 易错红线时，先回到本表链接的复盘详情确认其根因是否仍存在，不要直接删掉还有现实风险的约束。

## CI 失败经验专库（专题集中维护）

**CI 失败经验集中维护在一个专题文档里**：[ci-failures.md](ci-failures.md)（CI 失败经验库与排障手册）。不按每次 CI 失败新建零散文件——新案例直接追加到该文档的「历史与典型案例库」对应类别（或新增类别小节），易错的流程细节追加到「CI 流程易错细节清单」。

- **Agent 触发点**：每次 CI 失败（不管是自己的推送还是帮用户排查）在处理与修复完成后，必须同批回填 `ci-failures.md`；CI 失败刚发生时第一步也先检索该文档是否已有相同报错。
- **新增一级类别时**：在下方本表登记类别名称与链接；只是在已有类别下新增案例时，只改 `ci-failures.md`，不用改本索引文件。
- **写证据不写猜测**：每条案例记录可核查的 run ID（或 job ID）、commit SHA、报错原文签名、根因（标明「已用日志/复现实证」还是「待验证推断」）以及修复提交或验证证据。日志过期只能确认 job 名时，如实写「根因不可考（日志过期）」，不编造。

| 专题文档 | 当前覆盖的主要类别（新增类别时在此补一行） |
| --- | --- |
| [ci-failures.md](ci-failures.md) | ① 工具链/JDK 字节码版本 ② 时区与日期周次漂移 ③ 测试夹具陈旧与契约未同步（v20/v21、Room 迁移、`room-testing`）④ 设备端库兼容与反射签名（POI SAX、Hilt EntryPoint）⑤ 协程/LiveData/Room 进程崩溃 ⑥ UI 渲染与状态同步偶发超时、无障碍 `stateDescription` 断言与 `UiAutomation` 缓存陈旧 ⑦ 登录态/Tab 偏好跨测试泄漏 ⑧ 编译与字符串资源未同步 ⑨ 仓库/资源/分层 Python 门禁与 CI 流程参数陷阱 |

## 检索方法

在仓库根目录用 `rg`（或 `grep -rni`）按报错原文、域名、类名检索：

```bash
rg -i "Bad Request|Continuation|Type T not present|sourceCommit" docs/experience/
```

## Agent 行为错误（`agent-mistake`）索引

收录 Agent 自身操作与流程失误的复盘；常驻禁令在 `AGENTS.md` / `CLAUDE.md` 的「Agent 易错红线」。新增此类条目登记到下表（`## 关键词` 行须带 `agent-mistake`，可用 `rg -l agent-mistake docs/experience/` 交叉核对）：

| 日期 | 复盘条目 | 对应红线主题 | 核心教训 |
| --- | --- | --- | --- |
| 2026-12-29 | [共享目录切分支踩并行任务、POSIX 路径与退出码被掩盖](2026-12-29-shared-worktree-switch-and-masked-exit-codes.md) | 红线 1（共享目录切分支）、红线 2（退出码与 Windows 路径）、红线 6（跳过/环境失败混报） | 默认用 ovnfs 独立检出；原生工具传 `D:/` 路径；每条检查看真实 exit code（`&&` / `check=True`） |
| 2026-12-29 | [规则写进 README 反复返工与段落搬迁留双份](2026-12-29-readme-rules-drift-and-partial-moves.md) | 红线 4（规则乱放、搬迁留双份） | 守则只在 Agent 文件、文档规范只在 `docs/README.md`、根 `README.md` 保持 `main` 门面；搬迁后断言源关键词归零 |
| 2026-12-29 | [`git mv`/`git rm` 在草稿提交中的选中与未核实的符号引用](2026-12-29-git-mv-draft-and-unverified-symbols.md) | 红线 3（提交路径漏选/误带）、红线 5（未核实符号/类型） | 草稿手动核对并逐个 `take` 原生 git 改动与 pre-existing 单元；写类/方法/表名前先 `git grep` 看定义 |

## 技术与工程经验索引

新增技术类条目必须同步登记到下表（关键词列写最核心的检索词；`agent-mistake` 行为类请登记上一节专表）：

| 日期 | 主题与条目 | 核心关键词 | 适用范围与状态 |
| --- | --- | --- | --- |
| 2026-10-25 | [data 层与 timetable-core 引用 UI 类的分层门禁](2026-10-25-data-ui-layer-boundary.md) | `cn.limpu.hita.ui.`, `layer_allowlist.txt`, `--base-ref`, 分层检查 | `data/`、`timetable-core`；现行有效 |
| 2026-12-23 | [Retrofit `suspend` 接口混淆后须保留 `Continuation`](2026-12-23-retrofit-suspend-continuation-keep.md) | `Continuation`, `proguard-rules.pro`, R8, `suspend`, Retrofit | Release/minify 构建；现行有效 |
| 2026-12-26 | [公测标签、`sourceCommit` 与发布渠道边界](2026-12-26-beta-source-commit-channel.md) | `sourceCommit`, `HITA_Android_Beta`, Pre-release, `UPDATE_ALLOW_PRERELEASE` | 公测/正式分发与版本溯源；现行有效 |
| 2026-12-27 | [本部 aTrust `:1080` 网关 400：HTTPS 与 `-s` 别名](2026-12-27-benbu-atrust-https-400.md) | `BenbuGateway`, `-s`, `:1080`, `400 Bad Request`, `jwts-hit-edu-cn` | 本部 Web 登录/教务/子系统入口；现行有效 |
| 2026-12-29 | [JDK 21 与非 MSYS bash 下 Windows Gradle 调用](2026-12-29-jdk21-windows-gradle-invocation.md) | `Type T not present`, JDK 25, `GradleWrapperMain`, `gradlew.bat`, `JAVA_HOME` | 本机 Windows 构建环境；现行有效 |
| 2026-12-29 | [审计文档写死行号与「引用全部有效」承诺漂移](2026-12-29-doc-citation-drift.md) | `路径:行号`, `verify_citations.py`, 引用失效, 基线 commit | 审计/设计文档维护；现行有效 |
| 2027-01-01 | [AGP 本地 JVM 单测不能用 `com.sun.net.httpserver`，改用 `ServerSocket` 回环工具](2027-01-01-agp-jvm-unit-test-bootclasspath-http.md) | `com.sun.net.httpserver`, `Unresolved reference 'HttpServer'`, `LoopbackHttpServer`, bootclasspath, `LiveData` | 本地 JVM 单测回环 HTTP 与异步状态测试；现行有效 |
