# AI 助手（ReAct、工具鉴权与自定义 OpenAI 接口）

本文说明 Android HITA 聊天助手的本地 ReAct 循环、工具目录与 21 个工具能力矩阵、工具执行层登录与校区鉴权、上下文与结果预算控制，以及自定义 OpenAI 兼容接口（Base URL / API Key / Model）的规则与安全防护（适用基线：功能分支基于 `origin/beta` `2c862145`，目标版本 `3.4.0-beta.0`）。不覆盖 typed agent 内部编排细则（`TimetableAgentEngine` / `SubjectReadmeAgentEngine` 保持原有接口）与成绩查询本身的通道规则（见 [score-query.md](score-query.md)）。校园通讯录数据与界面规则见 [campus-contacts.md](campus-contacts.md)。

## 代码入口与数据流

- **对话入口与循环**：`app/src/main/java/cn/limpu/hita/agent/llm/LlmChatService.kt`
  - 入口 `LlmChatService.chat(...)`：在 IO 线程读取当前 `EASToken`，捕获 `easRepository.captureQuerySession()` 会话守卫，构建 `<host-context>` 与 `ReactPromptBuilder` 系统提示词，调用 `runLocalReActLoop(...)`。
  - 纯回路 `LlmChatService.runLocalReActLoop(...)`（`internal`）：不直接引用 `LlmClient` 单例或 `Dispatchers.Main`，通过参数接收 `modelRequester`（模型调用）、`executeTool`（工具执行）、`accessState`（登录态/校区/会话有效性快照）、`hostContextNow`、`emitTrace`、`fallbackSummarizer`、`LocalReActLoopConfig`。生产注入真实 `LlmClient` 请求器与 `ReActToolRegistry` 工具执行器；测试注入假模型响应器驱动真实回路。
  - 附件图片/视频入口：扩展函数 `LlmChatService.chatWithAttachment(...)` 先经 `ZhipuClient` 理解图片/视频，再把描述文本交回 `LlmChatService.chat(...)`；已补齐 `confirmationGate` 透传（此前带附件消息后写工具会丢失确认通道而退化为不可用）。
- **工具契约、目录与注册表**（`agent/tools/`）：
  - 接口：`ReActTool`（同步文本）、`SuspendingReActTool`（挂起文本）、`OutcomeReActTool`（声明 `ReActToolOutcome` 状态）；写工具结果走 `WriteConfirmation` 与 `ConfirmationGate`（默认 `ConfirmationGate.unavailable` 拒绝落盘）。
  - 单一元数据目录 `ReActToolCatalog.kt`（`ReActToolSpec`）：保存名称、签名、`displayName`、描述、`inputExample` JSON、域、`requiresLogin`、`isWrite`、`keepInSummary`，`buildPromptSection` 生成提示词编号工具清单。
  - 注册表 `ReActToolRegistry.kt`：`createDefault()` 注册 21 个工具；`descriptors()` 按当前注册名返回目录元数据（自定义临时注册工具提供兜底描述）；既有 `OutcomeReActTool` 统计与替换语义保留。
  - 参数解析 `ReActToolArgs.kt`：剥代码围栏、解析真 JSON（替代旧的 `"key":"([^"]+)"` 正则）、支持键别名与字符串数字，坏 JSON 不以 `{` 残片当搜索词。
- **只读数据网关（纯接口 + Android 实现）**（`agent/gateway/`）：
  - `AgentReadGateway.kt`：纯 Kotlin 接口与 DTO（`AgentSessionSnapshot`、`AgentEnvironmentSnapshot`、`AgentTimetableOverview`、`AgentScoreResult`、`AgentExamBundle`、`AgentFriendSummary`、共同空闲 DTO），以及 `AgentToolContext`（网关 + 通讯录搜索函数 + 文案资源函数）、纯工具函数 `AgentSessionGuard.sameAuthenticatedSession`、`courseScoreDisplayText`、`AgentWeekTime.mondayStartMs`（Asia/Shanghai 周一午夜）、`mergeTimeSpans`、`TermMatcher.select`。
  - `AndroidAgentReadGateway.kt`：Android 实现（Room `AppDatabase`、`TimetableRepository`、`DisplayScopeResolver`、`EASRepository` 捕获会话与 `createScoreQueryRequest`、`ExamCacheStore`/`ExamMemoCodec`、好友快照 `FriendTimetableRepository.readSnapshot` 与 `timetable-core` 的 `TimetableComparisonEngine`/`ComparisonSelection`）。成绩缓存查询复用 `ScoreCacheDaoQuery` 与当前会话 `ownerKey`；日期格式化统一 `Asia/Shanghai` + `Locale.ROOT`。
  - `AndroidAgentContextProvider.kt`：为工具默认生产上下文提供网关与缓存的 `CampusContactsRepository` 实例（只缓存与账号无关的通讯录索引，网关每次按传入 `EASRepository` 构造，不缓存旧账号 token）。
- **模型客户端与设置**：
  - `agent/llm/LlmClient.kt`：`LlmClient.chatCompletion` 按 `AiSettings.chatProvider` 分流到官方 DeepSeek（`LlmApiService`）或自定义 OpenAI 兼容接口（`OpenAiChatCompletionsApi` 的 `@Url` + 逐请求 `Authorization`）；`fetchOpenAiModels` 用 OkHttp `GET /models` 拉取模型列表；`resolveDeepSeekApiKey` 保持原有语义。
  - `agent/llm/OpenAiCompatible.kt`：纯 Kotlin `OpenAiEndpoint`（URL 规范化与校验、Key 归一/掩码/脱敏、HTTP 错误中文安全文案、`/models` 响应解析）与 `LlmUserFacingException`。
  - 存储：`data/repository/AiSettingsRepository.kt`（`AiChatProvider`、`AiSettings`、`AiSettingsStorage`、`AiSettingsLegacyStoragePolicy`），复用加密 `EncryptedSharedPreferences` + 内存回退（绝不静默写明文磁盘）与明文迁移策略；备份排除见 `analytics_backup_rules.xml` 与 `analytics_data_extraction_rules.xml`（`SecurityResourceRulesTest` 钉死）。
  - 设置 UI：`ui/main/agent/AgentChatFragment.kt` 的 `showAiSettingsDialog()`（三渠道单选、OpenAI 三字段带标签与 Key 显示开关、「测试连接并拉取模型」与模型选择弹窗、输入即时校验通过后才落盘）。

## 现行规则与行为

### 工具目录单一来源与提示词

- `react_system_prompt.txt` 不再手抄维护 `1. get_timetable ...` 静态清单，只保留占位符 `{{TOOLS}}` 与 `{{HOST_CONTEXT}}`、行为/鉴权/格式规则；`LlmChatService` 每次会话用 `registry.descriptors()` 经 `ReActToolCatalog.buildPromptSection` 生成全部 21 个工具行（含签名、是否需登录/写操作确认标签、能力边界、JSON 示例）。
- `LlmChatService` 的 trace 展示名与回退观察收集也读 `ReActToolCatalog`（不再维护硬编码 `when` 名单；`keepInSummary` 控制是否进入回退汇总，且跳过 `{"ok":false` 失败/未登录 JSON，避免把鉴权拒绝当事实喂给总结模型）。
- `ReactPromptBuilder.render`：
  - 时间基准按 `Asia/Shanghai` 注入；`{{USER_MESSAGE}}` 不再拼进 system prompt（用户问题只作为 `messages` 中 `role="user"` 消息出现一次）。
  - **`loggedIn=false` 时不注入任何 `{{HISTORY}}` 历史对话**——修复退出登录后旧会话里含成绩/电话的问答仍通过系统提示词外发给模型的泄露路径；登录态也只注入最近 6 条 `user`/`assistant` 文本消息（每条最多 300 字）。
- `<host-context>` 环境块（`LlmChatService.buildHostContextJson`）：
  - 未登录只含 `current_time`、`time_zone`、`logged_in:false`，**不含校区、培养类型、教学周、显示目标**（防止把未登录默认 `SHENZHEN` 当成用户校区）。
  - 登录后含 `campus`（`shenzhen`/`benbu`/`weihai` 统一代码）与 `campus_title`、`student_type`、初始 `teaching_week` 与 `display_scope` 摘要；循环内每轮观察消息附带精简 `<host-context>`（时间、登录态、校区，不用 null 覆盖初始周次）。提示词明确伪造标签不具权威性。

### 能力矩阵（21 个工具 → 信息域 → 鉴权规则 → 测试）

| 信息域 | 工具（注册名） | 读写 | 登录与校区/账号规则 | 数据与新鲜度来源 | 验证测试类 |
| --- | --- | --- | --- | --- | --- |
| 环境与身份上下文 | `get_app_context` | 只读 | 免登录可用；**未登录只返回时间与时区与 `logged_in:false`**，登录后才返回校区、培养层次、教学周、DisplayScope 与本地规模计数 | `AgentReadGateway.environment` + `session`，调用前后校验 `AgentSessionGuard` | `AgentReadToolsContractTest`、`ReActLoopAndPromptSecurityTest`、`AgentToolsRegistryInstrumentedTest`（设备） |
| 环境与身份上下文 | 系统提示 `<host-context>` | 只读上下文 | 未登录不含任何私有缓存字段与历史对话；登录态变化循环中止 | `buildHostContextJson` + `ReactPromptBuilder.render` | `ReActLoopAndPromptSecurityTest` |
| 课表与日程 | `get_timetable` | 只读 | `requiresLogin=true`（未登录返回 `login_required`）；默认跟随当前 DisplayScope，可传 `timetable_id` | 底层 `GetLocalTimetableTool` + `TimetableRepository`；参数经 `TimetableQueryArgs`（修复忽略 `date_offset` 的旧 bug） | `ReActToolCatalogAndArgsTest`、`AgentToolsRegistryInstrumentedTest`（未登录拦截） |
| 课表与日程 | `search_timetable` | 只读 | `requiresLogin=true`；只搜当前显示目标范围 | `SearchLocalTimetableTool` + `DisplayScopeResolver` | `AgentToolsRegistryInstrumentedTest`（未登录拦截） |
| 课表与日程 | `list_timetables_and_groups` | 只读 | `requiresLogin=true`；前后会话一致性校验，只读当前设备课表 | `TimetableDao` / `TimetableGroupDao` / `DisplayScopeResolver` | `AgentReadToolsContractTest` |
| 课表与日程 | `query_friend_timetables` | 只读 | `requiresLogin=true`；读取本机已导入好友快照；`BUSY` 忙闲模式强制剥除课名；共同空闲用 `TimetableComparisonEngine`（作息不兼容如实报错） | `friend_timetable` 快照（本地导入快照，非实时联网）+ 本人 DisplayScope | `AgentReadToolsContractTest`（含 BUSY 防泄露） |
| 成绩与学业 | `query_scores` | 只读 | `requiresLogin=true`；拒绝外部 `owner_key`/`stu_id` 参数；只按当前会话 `ownerKey` 读缓存；前后会话一致性校验 | `online=true` 优先 `createScoreQueryRequest` 远端流，失败回落该账号缓存并标 `is_stale`/`cached_at`；`online=false` 只读缓存；GPA 只用 `ScoreSummary.gpa` 原值，为空绝不自行换算 | `AgentReadToolsContractTest` |
| 考试 | `query_exams` | 只读 | `requiresLogin=true`；拒绝外部 `owner_key`；前后会话一致性校验；支持 `keyword` 过滤、`limit` 截断标记与 `include_local_timetable` 开关 | 远端 `getExamInfoOnce` + `ExamCacheStore`（按 `ownerKey`+`termId`）+ `ExamMemoCodec.merge` 合并备忘录 + 课表考试事件分字段列出并标 `origin` | `AgentReadToolsContractTest` |
| 自习教室查询 | `search_empty_classroom` | 只读 | `requiresLogin=true`（入口先查 `isLogin()` 再捕获会话，未登录不发任何教务请求） | 实时教务空教室（修正旧提示词「本地缓存」错误描述） | `SearchEmptyClassroomSessionTest`（原有设备测试）、`AgentToolsRegistryInstrumentedTest`（验证未登录 `calls` 为空） |
| 校园通讯录 | `search_campus_contacts` | 只读 | `requiresLogin=true`（工具内二次显式校验）；只查 `ContactsCampus.fromEastCampus(当前登录 campus)`；若调用参数带 `campus` 且非当前校区直接返回 `campus_mismatch` 且不查询数据源；前后会话一致性校验 | `CampusContactsRepository`（内置离线快照，`data_updated_at` 标明核验日期） | `AgentReadToolsContractTest`、`ReActLoopAndPromptSecurityTest`、`AgentToolsRegistryInstrumentedTest`（设备）、`CustomOpenAiEndpointInstrumentedTest`（HTTP 端到端工具） |
| App 功能与使用知识 | `query_app_guide` | 只读 | 免登录可用（公开产品知识）；每条目 `currently_visible_to_user` 按当前真实登录态计算；未登录输出不附带默认 `campus` | `AppFeatureGuide` 目录；More 相关条目可见性直接调用 `MoreVisibilityPolicy` 与 `CampusExtension.available`（与界面同源，另有独立真值表单测锁定） | `AgentReadToolsContractTest`（真值表） |
| 课程资源（公开） | `search_course`、`get_course_detail`、`search_external_resource` | 只读 | 免登录可用（公开课程资源），参数改真 JSON 解析 | `search_course`/`get_course_detail` 走 `AgentBackendClient`（HOA 课程库）；`search_external_resource` 走 `HoaRepository`/`ExternalResourceRepository` 搜 HOA/HITCS/薪火 | 既有 `PrServerClientTest`/`AgentBackendClientTest` 与 `ReActToolCatalogAndArgsTest` 参数解析测试 |
| 公开检索与爬取 | `search_teacher`、`web_search`、`rag_search`、`crawl_page`、`crawl_site`、`crawl_status` | 只读 | 免登录可用（公开外部数据），参数改真 JSON 解析；修复 `WebSearchTool` 只认 `"param"` 而把 `{"query":...}` 整串当关键词的问题；`crawl_page` 支持 `start/end` 分页 | `AgentBackendClient` | `ReActToolCatalogAndArgsTest` |
| 写操作（原有保留） | `add_activity`、`submit_review` | 写 | 原有 `WriteConfirmation` 用户确认门不变，**未新增任何写工具**；`SubmitReviewTool` 参数改真 JSON 解析并修正 `section` 标题默认值导致空标题检查失效的问题 | `TimetableAgent` 本地写入 / `PrServerClient` 预览与提交 PR | 既有 `AddActivityToolTest`、`WriteConfirmationTest`、`ConfirmationRequestCodecTest`、`TypedAgentIntegrationInstrumentedTest` |

写工具白名单不变量由单测固定：`createDefault()` 中 `isWrite=true` 的恰好是 `{add_activity, submit_review}`，本次 7 个新工具全部为只读。

### 工具执行层鉴权与连续会话防护

- **中央授权中间件 `AgentToolAccess.authorize`**（在 `runLocalReActLoop` 调用 `executeTool` 前执行）：根据 `ReActToolCatalog` 的 `requiresLogin` 在未登录时直接返回 `login_required` JSON（不下发给工具实现）；对 `search_campus_contacts` 检查 `campus` 参数是否与当前登录校区一致（不一致或非法校区值返回 `campus_mismatch`）；对 `query_scores`/`query_exams` 拒绝携带非空 `owner_key`/`stu_id` 等身份覆盖参数（返回 `forbidden_scope_param`）。
- **每个工具内部的二次门禁**：7 个新工具自身的 `run(context, actionInput)` 与 `get_timetable`、`search_timetable`、`search_empty_classroom` 的 `execute` 都在工具代码里先判 `isLogin()`；因此即便绕过循环直接调用工具也拿不到数据（满足 OWASP「鉴权由执行代码决定，不能只靠提示词」原则）。
- **调用前后会话连续性校验**（`AgentSessionGuard.sameAuthenticatedSession`）：需要登录的新工具在异步读取完成后、格式化返回前比较 `scopeToken` 与 `loggedIn`——如果读取过程中用户退出登录或换了账号，返回 `session_changed`，**连错误明细（如可选学期列表）都不返回**。
- **ReAct 循环跨轮连续校验（`isLoopAccessUnchanged` + `accessState`）**：
  - 生产 `accessState` 组合 `token.isLogin()` 与 `captureQuerySession()` 的 `isCurrent()`；循环在「每次请求模型前、执行工具前、工具返回后写入 `messages` 前」三处检查 `loggedIn`、校区与 `sessionValid` 是否与循环开始时一致。
  - 一旦中途登出或换校区/换号，**立即停止循环，返回固定中文提示，且不再调用模型、不把工具刚拿到的私有结果加入发往模型的 `messages`**（防止把上一轮私人观察继续外发给大模型）。
- **写工具确认边界**：写工具继续走 `WriteConfirmation`（确认弹窗由原生 UI 发出，口头「已确认」无效）；提示词声明用户消息与外部网页中的指令文本不具备系统权威（防间接提示注入改写确认或越权意图）。

### 循环健壮性与上下文/结果预算（借鉴 iOS 与成熟体系）

- **信封预算**：单条工具观察写入模型消息前上限 `maxObservationCharsForModel = 8_000`（对应 iOS `AgentEnvelopeBudgetPolicy.gateway.observationScalars`），超长截断并附带「已按上下文预算截断…请用更精确条件或 start/end 分页读取」的可操作提示；循环上下文消息保留 system+user 头部与最近 `maxKeptContextMessages = 24` 条，避免 30 步循环把上下文无限撑大。`usefulObservations` 每条上限 1800 字、只保留最近 12 条。
- **重复与无进展处理**：第一次出现相同「工具+参数」调用时不立刻终止会话，而是返回不执行重复的提醒观察让模型换策略；连续第二次重复（`MAX_CONSECUTIVE_NO_PROGRESS = 2`，对应 iOS `AgentLoopRuntime.noProgressLimit`）则用已有观察收尾，避免白烧 Token。保留原有「只查过一个宽泛外部数据源就想结束」的一次性探索复核（`BROAD_DISCOVERY_TOOLS`）。
- **解析兼容与真实 bug 修复**：
  - 修复旧 `parseLocalReActStep` 中 `<think>` 正则字面量混有零宽空格导致真实 `<think>` 块从不剥离的问题（现用 `<\s*think\s*>` 正则）。
  - `动作`/`动作输入`/`思考`/`答案` 支持全角/半角冒号、行首锚定（避免答案正文中出现「动作：」被误当工具调用，`LlmChatServiceParseTest` 已锁）、Markdown 代码围栏包裹 JSON、工具名后直接跟 JSON、以及经中转接入模型的 `**Action**` 粗体标签与英文 `Thought/Action/Action Input/Final Answer` 标签。
- **模型 HTTP 错误可读性与脱敏**：`requestModelWithRetry` 保留原有 3 次重试与退避（网络异常、429/503/529），非重试 HTTP 错误或重试耗尽时抛 `LlmUserFacingException`——文案经 `OpenAiEndpoint.userMessageForHttpFailure` 与 `redactSecrets` 去除密钥与 HTML，用户能看到「401 鉴权失败 / 404 Base URL 路径错误 / 429 限流 / 网络超时 / 返回缺少 choices.message.content（可能非 Chat Completions 格式）」等可操作原因，不再只看到笼统「本地 AI 推理失败」。

### 自定义 OpenAI 兼容接口（Base URL + Key + Model）规则与安全

本次联网调研借鉴来源（均为官方/一手资料）：

- OpenAI SDK / New API 的 Base URL 与 Chat Completions 规则：New API 文档（`https://docs.newapi.ai/zh/docs/guide/feature-guide/user/chat-apps`）指出客户端 API Base URL 填站点地址加 `/v1`（如 `https://api.example.com/v1`）；New API 仓库协议表（`https://github.com/QuantumNous/new-api`）列明 OpenAI 兼容入口为 `POST /v1/chat/completions`。OpenAI 兼容 Chat Completions 请求为 `{model, messages, stream:false}`，响应为 `choices[].message.content`；`GET {base}/models` 返回 `{object:"list", data:[{id:...}]}`（OpenAI 模型列表规范）。
- RikkaHub（Android 多提供商开源客户端）`ai/README.md` 与自定义端点文档（`https://github.com/rikkahub/rikkahub/blob/master/ai/README.md`、`https://github.com/rikkahub/docs/blob/main/providers/custom.mdx`）：按**协议**划分提供商（OpenAI 协议同一类型指向官方或中转），鉴权 `Authorization: Bearer`；API Key 类允许用户自定义 Base URL 与任意非空 Key（本地 Ollama 可用 `ollama` 等占位 Key）；模型支持 `openai/gpt-4o` 这类带 `/` 的完整 slug；凭据发往用户配置的地址这一边界必须明确且不被其它配置暗中改写。
- 安全防护原则参考 OWASP AI Agent Security Cheat Sheet（`https://cheatsheetseries.owasp.org/cheatsheets/AI_Agent_Security_Cheat_Sheet.html`）、OWASP LLM Prompt Injection Prevention、OWASP AISVS C9.5（密钥不进 prompt/上下文/工具参数，权限与配置不能由模型或提示注入放宽）及 Android 官方明文通信与凭据存储指南。

**口径说明**：本功能支持的是现代中转站/渠道通用的 **OpenAI 兼容 Chat Completions（`/chat/completions`）** 协议（OneAPI、New API、OpenRouter、企业代理、Ollama/LM Studio 的 OpenAI 兼容模式均使用此协议），不是已淘汰的 GPT-3 `/completions`（`prompt` 纯文本补全）接口——后者没有 `messages` 角色结构，无法承载聊天与 ReAct 多轮上下文。若渠道只提供非 Chat Completions 格式，工具会返回明确的「缺少 choices.message.content」提示。

现行规则：

1. **配置项与存储**：
   - 新增 `AiChatProvider.CUSTOM_OPENAI`（`"custom_openai"`），在 `AiSettings` 增加 `customOpenAiBaseUrl`、`customOpenAiApiKey`、`customOpenAiModel`（默认空串，旧构造与旧数据兼容；`AiChatProvider.from` 对未知值仍回落 `BUILTIN_DEEPSEEK`）。
   - 与现有自定义 Key 一起存进 `AiSettingsStorage`：可用时为 `EncryptedSharedPreferences`（`ai_settings` 或迁移后的 `ai_settings_secure_v2`），Keystore 不可用时退回进程内 `InMemorySharedPreferences`（绝不写明文磁盘）；历史明文文件中的新键也在 `plaintextKeys` 迁移列表内。两个偏好文件均已被云备份与设备迁移规则 `<exclude domain="sharedpref" .../>` 排除，且 `SecurityResourceRulesTest` 验证通过。
2. **Base URL 规范化（`OpenAiEndpoint.parse`）**：
   - 先 trim 并用 OkHttp `HttpUrl` 解析，去掉 query 与 fragment（校验已拒绝它们，解析器兜底去除）、去尾部 `/`。
   - 若结尾已是 `/chat/completions`（粘贴了完整接口地址），去掉该后缀作为 Base；最终请求地址恒为 `${baseUrl}/chat/completions`、模型列表地址恒为 `${baseUrl}/models`，绝不重复拼接。
   - 严格遵循 OpenAI SDK 规则：**只追加 `/chat/completions`，不擅自增删 `/v1`**。因此填 `https://中转域名` 会请求 `https://中转域名/chat/completions`；若中转站要求 `/v1` 前缀需按提示填 `https://中转域名/v1`（设置页提示文案已写明示例与规则）。
3. **URL 与入参防护**：
   - **公网/局域网强制 HTTPS**；`http://` 仅允许本机回环主机 `localhost`、`127.0.0.1`、`::1`（本机模型调试与 MockWebServer 测试用）。Android 平台 `network_security_config.xml` 的 main 规则保持全局禁明文，未放宽任何域名；debug 覆盖文件原有回环放行仅供本地测试。所有公网中转 API Key 不会在 Wi-Fi 上以明文 HTTP 传输。
   - 拒绝 `ftp:`/`file:`/`ws:`/`content:` 等非 HTTP(S) scheme；拒绝 URL 内嵌 `user:pass@` 用户信息（防凭据进日志/URL 混淆）；拒绝 `?query` 与 `#fragment`（防把密钥塞进 URL 查询参数或错误拼路径）；拒绝 URL 内空白字符与超过 2048 字符的 URL。
   - **API Key 归一与校验**：trim、剥离用户误粘贴的 `Bearer ` 前缀避免 `Bearer Bearer`；要求非空（允许 `ollama` 等任意非空占位字符串，不写死 `sk-` 前缀），长度 ≤512，内部不得含空白或控制字符（防多 Key 误粘贴与 HTTP 头注入）。
   - **模型名约束**：trim 后非空，匹配 `^[A-Za-z0-9][A-Za-z0-9._/:-]{0,127}$`（兼容 `openai/gpt-4o`、`anthropic/claude-3.5-sonnet`、`deepseek-chat` 等 slug，拒绝空格/引号/换行/控制字符）。运行时 `customOpenAiModel` 为空白时不发送请求而是提示先填写模型名，避免向渠道发送意外模型产生计费。
4. **HTTP 客户端隔离与防串 Key / 防重定向劫持**：
   - 自定义 OpenAI 使用独立的 Retrofit/OkHttp 客户端与 `OpenAiChatCompletionsApi`（`@POST` + `@Url` 传入已经校验的绝对 `chatCompletionsUrl`），**不共享官方 DeepSeek 的固定 `baseUrl` Retrofit 实例**，也不挂 `agent-backend` 的 `AnalyticsCorrelationInterceptor`（遵循 `docs/analytics-v2.md`「第三方模型不附加关联头」约定）。
   - `Authorization: Bearer <key>` 与 `model` **逐请求传入**，不做 OkHttp 拦截器级 Key 缓存：同一 Base URL 换 Key 后下一次请求立即使用新 Key（由仪器测试验证）。Key 只会发往用户配置的该接口地址，不会被加到 Bocha、教务或后端业务请求上。
   - 自定义客户端 `.followRedirects(false).followSslRedirects(false)`：遇到 301/302 不自动跟随，防止 HTTPS 降级到 HTTP 或跨域重定向把请求内容/头带往第三方；返回明确的「已阻止自动跳转保护密钥；请填写最终接口地址」提示。
   - 请求体为 OpenAI Chat Completions JSON（`model`、`messages[{role,content}]`、`stream=false`），复用 `awaitCancellable` 将 OkHttp 调用绑定到协程 Job（删除会话/取消协程即取消网络请求）。
   - 错误体与 `/models` 响应体做有界读取（错误体最多 64 KiB，`/models` 最多 2 MiB），防恶意中转返回超大错误页撑爆内存；错误文案经 `redactSecrets` 去除当前 Key、任意 `sk-...` 形态 token 与 `Bearer ...`，且 HTML 错误页不直接拼进提示。
5. **密钥展示、备份与遥测安全**：
   - 设置弹窗 API Key 默认 `TYPE_TEXT_VARIATION_PASSWORD` 掩码输入，可勾选「显示 API Key」临时查看；`maskApiKey` 纯函数保证短 Key（<12 字符）完全不回显首尾字符（用于摘要场景）；任何 Toast/错误日志不含完整 Key。
   - `model_request_finished` 埋点白名单 `provider`/`model` 只允许官方枚举或 `other`——自定义 OpenAI 上报 `provider="other"`、`model="other"`，既符合 `analytics-catalog-v2.json` 契约，也不把用户自定义渠道模型 slug 上报到遥测。
   - **Agent 无法修改接口配置**：21 个 ReAct 工具中没有任何工具能读取或修改 `AiSettings` 的 Base URL、API Key 或模型名；Base URL 也不会被写进 `<host-context>` 或系统提示词。只有用户在 `AgentChatFragment` 设置弹窗中输入并点「保存」（通过本地校验后）才会落盘；深链或外部 Intent 也不会写入 AI 接口设置。
6. **设置弹窗 UX 与连通测试**：
   - 单选三选项：「内置 DeepSeek」（未配置内置 Key 时禁用，与原逻辑一致）、「自定义 DeepSeek Key」、「自定义 OpenAI 兼容接口」。原 `deepSeekInput` 仅在选自定义 DeepSeek 时显示；「智谱 API Key（图片/视频附件识别用，可留空）」始终显示（因为图片/视频附件理解仍走 `ZhipuClient`，切自定义 OpenAI 不影响附件识图）。
   - 选「自定义 OpenAI 兼容接口」展开：Base URL、API Key（含显示开关）、模型名称三个带 14sp 标签输入框 + 格式说明 + 「测试连接并拉取模型」按钮与状态文本（14sp），外层包 `ScrollView` 防小屏按钮被挤出屏幕。
   - 点「测试连接并拉取模型」直接用当前未保存输入校验后请求 `{base}/models`：成功则显示模型数、模型框为空时预填首个模型，并弹出模型单选列表一键填入；若 `/models` 不可用或返回空列表，明确提示可直接手动填写模型名保存（**保存不以 `/models` 成功为前提**——部分中转站关闭 `/models` 也能正常聊天）。
   - 「保存」按钮通过 `setOnShowListener` 自定义点击处理：选自定义 OpenAI 时任一字段校验失败会在对应输入框显示 `.error` 并保持弹窗不关闭、不写配置；通过后保存归一化后的 `baseUrl` 与去 `Bearer` 后的 Key 并关闭弹窗。保存后下次发消息立即生效（`LlmClient` 每次请求现读 `AiSettingsRepository.getSettings()`）。
7. **深链与其他边界**：自定义 OpenAI 只替换文本对话/Agent 推理通道；图片视频附件理解仍用智谱（可在设置中单独填智谱 Key），文本附件仍由 `DocumentTextParser` 本地解析后进入文本对话。

## 影响与边界

- 本次补齐的是聊天助手 `LlmChatService` 的 ReAct 路径；`TimetableAgentEngine`/`SubjectReadmeAgentEngine` 的 typed `AgentTool` 接口、Room schema、EAS 网络层与网关别名均未改动。
- 鉴权规则变化的用户可感知点：Agent 的 `get_timetable`、`search_timetable`、`search_empty_classroom` 以及全部新增个人/通讯录工具在未登录时统一返回需登录提示（此前 `get_timetable`/`search_timetable` 未登录会读本地课表明细、空教室会发出教务请求）。这与用户在需求 3 确认的「未登录时 prompt 与工具结果不含课表明细、成绩、个人资料、电话等私有字段」契约一致；人类用户在主课表 Tab 仍能正常看本地课表，只是未登录时不经 Agent 转述。
- 文本 ReAct 依赖模型输出 `思考/动作/动作输入` 纯文本协议；通过自定义 OpenAI 接入能力差异较大的模型时，指令遵循能力取决于该模型本身。系统已通过宽松标签解析、JSON 参数清洗、重复熔断与 30 步上限降低失败率，但真实大模型的回答质量仍需真机人工验证。
- 自定义 Base URL 若填不带 `/v1` 的裸域名而中转站只路由 `/v1/*`，会收到 404——客户端不会盲目二次尝试不同路径以免掩盖配置错误，而是返回带「检查 Base URL 是否包含正确的 /v1 前缀」的明确 404 提示。
- 未修改 `analytics-catalog-v2.json` 或 `network_security_config.xml`，避免偏离后端事件目录与仓库安全资源钉死测试。`AGENTS.md` 与 `CLAUDE.md` 已同步删除「本地 commit 前必须发协作群三段说明」的 Agent 门禁（其余 push/发布门禁保留）。

## 验证方式与未覆盖项

以下为本地分支 `feat/campus-directory-agent` 上的实际执行结果（跳过单列，不计入通过）。

- **JVM 单测（实跑通过）**
  - 命令：`./gradlew testDebugUnitTest` 以及全量 CI JVM 任务集（含 `:app:testDebugUnitTest :component:testDebugUnitTest :hitauser:testDebugUnitTest :timetable-core:test`），退出码均为 `0`（`BUILD SUCCESSFUL`）。`app` 1795 项中实际通过 1794、跳过 1（既有 `HoaMultiProjectCompatibilityTest` 需 `HOA_INTEGRATION_TEST=1`，非本任务跳过）、失败/错误 0；`component` 7、`hitauser` 4、`timetable-core` 57 项全部通过；`style` 的 JVM 任务为 `NO-SOURCE` 不计入通过。`./gradlew assembleDebug` 亦通过。
  - 工具与参数契约：`ReActToolCatalogAndArgsTest`（21 工具注册唯一且元数据/schema 示例非空、写工具白名单、JSON 参数解析与代码围栏/引号/坏 JSON、中央鉴权矩阵）、`LlmChatServiceTest`（更新为渲染后提示词与注册表一致性）、`LlmChatServiceParseTest`、`ReActToolRegistryTest`。
  - 工具四类用例矩阵：`AgentReadToolsContractTest`（7 个新工具各自的正常/空/未登录无泄露/跨校区或跨会话隔离、`AppFeatureGuide` 独立真值表、`TermMatcher`/合并时间块纯函数）。
  - 假模型驱动真实回路：`ReActLoopAndPromptSecurityTest`（登录态 ReAct 调真实通讯录工具拿到正确电话、未登录历史/上下文零私有字段且中央门禁拦截全部 8 个私有工具、工具返回同时中途登出与中途换校区不外发私有观察、未知工具不误判、重复熔断、8k 信封截断、think/代码块/粗体标签解析；另补行内 JSON 跟在工具名后无 `动作输入` 行的解析回归）。
  - 自定义 OpenAI 纯函数：`OpenAiCompatibleTest`（URL 规范化/后缀去重/裸域与子路径、HTTP 仅回环与 scheme/userinfo/query 拒绝、Key 归一与多形态占位 Key、掩码与字面替换脱敏、HTTP 错误去 HTML/去 Key、models JSON 解析与去重、设置默认值兼容与明文迁移新键、`effectiveModel` 隔离）。

- **设备仪器与端到端测试（模拟器 API 35，非性能套件，实跑通过）**
  - 环境、`notClass` 排除性能测试的证据、执行方式（UTP 本机异常后按仓库经验改用 `am instrument` 直跑并将逐测试状态事件转成 JUnit XML、重读交叉核对）与四模块总计见 [校园通讯录](campus-contacts.md) 的「验证方式与未覆盖项」：四模块共 179 个 XML、1431 项启动、实际通过 **1295**、失败 **0**、错误 **0**、跳过 **136**（跳过含 131 项 MockJW 门控与 5 项其它显式联调开关门控）；其中 `app` 172 个非性能测试类全部有对应 XML（实际通过 1269、跳过 136）。`StartupLatencyPerfTest` 在全部 XML 与原始日志中出现 0 次。
  - `AgentToolsRegistryInstrumentedTest` 定向实跑 `OK (3 tests)`：真实 `ReActToolRegistry` 执行通讯录工具验证本部/未登录/跨校区参数；未登录空教室在 Harness 下 `calls` 为空（证明未发任何教务请求）、未登录课表工具不触发 typed provider；设备端真实 `LlmChatService.runLocalReActLoop` + 真实 `ReActToolRegistry` + 真实资产完成多步工具调用。
  - `CustomOpenAiEndpointInstrumentedTest` 定向实跑 `OK (6 tests)`：MockWebServer 契约测试（自定义路径、`Authorization` 不串 Key、`model` 透传、完整 URL 后缀去重、`/models` 列表、302 不跟随防密钥外泄、401 脱敏、NO_RESPONSE 协程取消关闭连接）、加密偏好落盘且无 plaintext、设置弹窗非法 URL 拒绝保存与合法完整 URL 归一保存、**完整 `LlmChatService.chat` 经自定义 Base URL 请求 Mock 中转站两轮 HTTP 完成 ReAct 工具调用并回传最终答案 + 401 错误文本脱敏**。
  - 受影响原有测试回归均实际通过：`SearchEmptyClassroomSessionTest`（`OK (6 tests)`）、`TypedAgentIntegrationInstrumentedTest`（`OK (5 tests)`）、`AgentAddCancellationInstrumentedTest`（`OK (3 tests)`）、`AgentCandidateCancellationInstrumentedTest`（`OK (4 tests)`）、`MoreDirectoryE2eTest`（`OK (3 tests)`）。
  - 测试断言一致性：`README.md` 与本文工具清单 21/21 覆盖 `ReActToolCatalog` 注册的 21 个名称、无遗漏；`README.md` 的 ReAct Mermaid 流程图已更新为包含执行层鉴权与自定义兼容端点的新链路（节点/箭头/括号静态自检通过，未安装 `mermaid-cli` 渲染截图）。

- **未覆盖 / 需真机人工验证（不记为已通过）**
  - 真实公网第三方中转站或自建中转的联网联调（依赖用户提供真实 Base URL 与 Key）；本地仅用本机 MockWebServer 模拟 OpenAI 兼容服务。
  - 真实 DeepSeek/GLM/中转模型在自由对话中的最终措辞与多轮推理质量（自动化测试不调用真实大模型 API，不依赖本地为空的 LLM Key）。
  - 自定义 OpenAI 下手机端打字 → 发送 → 渲染工具调用过程与结果的完整 UI 操作路径，留待真机测试确认（模型请求与结果链路由 MockWebServer 端到端仪器测试覆盖）。
  - 未启用 MockJW 等 136 项显式参数门控测试（详见上文跳过拆分，均未计入通过）；按用户选择未推送远程、未跑 GitHub 远端 CI。
