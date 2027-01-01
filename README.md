<h1 align="center">HITA</h1>

<p align="center">
  <img src="https://img.shields.io/badge/Version-3.3.5-blue?style=for-the-badge" alt="version" />
  <img src="https://img.shields.io/badge/Platform-Android_8.0%2B_(API_26)-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="platform" />
  <img src="https://img.shields.io/badge/Kotlin-2.2.21-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="kotlin" />
  <img src="https://img.shields.io/badge/Jetpack_Compose-Material3-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white" alt="compose" />
  <img src="https://img.shields.io/badge/License-MIT-yellow?style=for-the-badge" alt="license" />
</p>

[App 下载（Releases）](https://github.com/HIT-A/HITA_Android/releases/latest) | 最新版本 v3.3.5 | [更新内容](docs/releases/v3.3.5.md)

用户群：1093659013（新版本与测试版会发在用户群，欢迎加入反馈）

## 项目背景
项目最初来自哈尔滨工业大学（深圳）2018 级本科生大一年度立项，原名 HITSZ 助手，重构版改名为 HITA。
现支持三校区（深圳/本部/威海），并集成 AI 助手功能。新版本与测试版会首发在用户群（1093659013），欢迎加入。

## 应用简介
这是面向哈尔滨工业大学三校区学生的工具类 APP（非官方）。

### 当前主要功能
- **课表与日程**：导入课表、按周查看、课程详情、自定义壁纸；冲突时段合并显示为"课程冲突"卡片，有 18:30 后的课程时给出"还有更多课程"提示；打开应用时自动刷新课表（10 分钟下限）并按课程粒度合并改动——时间/地点/教师调整与新增课次及时采纳，整门缺失或课次减少的课程保留本地，不被出问题的课表源覆盖，变更经课表页提醒与详情弹窗展示，可勾选采纳或记住忽略；课程详情支持长按批量修改/删除课时；教务刷新会保留账号隔离的版本快照，可随时恢复；支持 ICS 课表导入/导出；多份课表经「组合课表」同屏显示或分开独立显示，主课表顶栏按课表名切换显示目标并记住选择，今日时间线、桌面小组件、课程提醒与 AI 查询同步跟随；课表可自由重命名；课程文字提供默认/小字/大字三档；经典主题课程配色扩至 16 色板并同屏去重；支持离线课表口令分享（默认仅忙闲，完整/忙闲两种模式）与好友课表只读查看，并可与好友按节次对比共同空闲与同节冲突；周次固定按北京时间统一，修复跨时区与零点边界，提醒链异常后会继续调度
- **教务服务**：成绩支持按起止学期查询并合并结果、学分绩与排名、空教室查询、深圳全校课表浏览；可关注教学班并同步到时间表、今日页和小组件；另提供学分统计与学习进度、培养方案完成度、成绩分析。威海研究生另有独立入口，支持课表、成绩、考试与培养方案，学期按研究生口径过滤；考试成绩、实验中心课表等查询结果会在本机保留上一次成功的数据，进页面先显示、后台再刷新，刷新失败时保留内容并提示数据时间
- **待办**按截止日期分组，已完成项可以展开和撤销。点右上角「＋」添加待办或管理外部服务。新建时可改期或不设截止日期。深圳校区登录教务后可连接 Grader，支持在应用内提交及重新提交作业。GeniusTA 可单独登录
- **选课助手**：深圳选课池浏览、智能推荐与本地选课预览；草稿支持冲突提示和课表投影，不会自动提交选课
- **课程资源**：应用内搜索课程资料与 README、支持追加型投稿；多源搜索分别展示成功结果，重试只重取失败来源，旧查询不会覆盖新查询，浏览目录不丢失搜索上下文
- **教师搜索**：优先使用课程资源数据，同时提供教师主页检索入口
- **考试**：三校区教务考试查询（考试列表/详情、一键导入课表），另提供考试备忘录
- **AI 助手**：基于 ReAct 框架的智能问答与校园办事助手，支持课表/组合课表、成绩与学业汇总、考试安排、好友课表与共同空闲、校园通讯录、课程资料与教师查询，以及 App 功能与规则问答；支持多会话管理、附件解析（PDF/Office/TXT 本地解析，图片/视频多模态）；个人与校区专属信息严格按登录态在工具执行层鉴权；模型渠道支持内置/自定义 DeepSeek 以及自定义 OpenAI 兼容接口（自定义 Base URL + API Key + 模型名，兼容各类 OpenAI 中转站/渠道）
- **校园通讯录**：从「更多 → 更多资源 → 校园通讯录」进入（登录后可见），查询当前账号所属校区的部门、运营商线路与师生联系电话；支持按部门分类浏览、姓名拼音/首字母/汉拼混写/称谓、办事场景一键搜索与电话反查，离线快照可用；三校区数据严格按当前登录校区隔离
- **提醒通知**：上课前 15 分钟课程提醒、新成绩提醒，可在设置中开关
- **实用网址**：校内常用网址分组（教学/事务/网络/资源），点按打开或长按复制
- **资讯**：底部「资讯」页在教务登录后出现，聚合 HOA 博客（系列阅读、霞鹜文楷）与三校区校园通知；深圳走 info.hitsz.edu.cn 门户登录（支持多因子认证提示），本部与威海接入各自通知门户。点通知可在 HITA 阅读正文，点校内附件可选位置保存，长按通知可复制链接
- **公告与更新**：服务/故障/版本公告与关键公告弹窗；应用内检查更新、下载与历史版本；下载前引导「安装未知应用」授权（授权后返回应用自动继续下载），下载完成时前台直接唤起安装器、后台以通知提示点击安装，失败会说明原因并支持重试或改走浏览器下载（实现说明见 [应用内更新](docs/app-update.md)）
- **账号体系**：注册/登录 HITA 账号，管理头像、昵称、个性签名等资料，支持本地数据迁移；退出账号保留本机课表、待办和个人日程
- **主题与字体**：多套界面风格与配套字体，侧边栏一键切换并刷新小组件；支持深色模式
- **导航与交互**：底部页面支持双页同屏互推，拖动跟手且可中断；重要删除、退出与提交操作增加确认或结果回执
- **底部功能**位于「更多」页的「设置」分组，可分别开关待办、资讯和助手。关闭待办会隐藏底栏入口和今日页待办卡片，保留原有任务

## AI 助手功能说明

### 支持的智能工具
AI 助手基于 ReAct 框架，工具清单由注册表元数据统一生成（完整规则与能力矩阵见 [docs/agent.md](docs/agent.md)）：

1. **当前环境与登录上下文** (`get_app_context`) - 读取时间、登录态；登录后可读所属校区、培养层次、教学周与当前显示课表范围
2. **课表查询** (`get_timetable`) - 按日期或日期偏移查询本人已导入课表（支持指定课表或当前显示目标）
3. **本地课表搜索** (`search_timetable`) - 搜索当前显示目标下的课程、考试、活动等本地事件
4. **课表与组合列表** (`list_timetables_and_groups`) - 列出本人本地课表、组合课表成员与当前显示目标
5. **好友课表与共同空闲** (`query_friend_timetables`) - 查询已导入好友快照、某周忙闲与共同空闲节次（尊重 BUSY 隐私模式）
6. **成绩与学业汇总** (`query_scores`) - 查询成绩与教务 GPA/均分/学分汇总（未登录不可用，失败回落本人缓存并标明缓存时间）
7. **考试安排** (`query_exams`) - 查询教务考试、本地考试备忘录与课表考试事件
8. **空教室实时查询** (`search_empty_classroom`) - 实时查询教务空闲教室（需登录）
9. **校园通讯录** (`search_campus_contacts`) - 查当前登录校区的部门、运营商与人员电话（未登录与跨校区均不可用）
10. **App 功能与使用指南** (`query_app_guide`) - 查询各功能入口路径、操作规则及当前账号是否可见
11. **课程搜索** (`search_course`) - 搜索 HOA 课程代码和名称候选
12. **课程详情** (`get_course_detail`) - 读取课程 README、评价、教师信息（支持分页与关键词片段）
13. **课程资料搜索** (`search_external_resource`) - 跨 HOA / HITCS / 薪火搜索公开课程资料并生成资料卡片
14. **教师搜索** (`search_teacher`) - 按教师姓名查询教师主页与研究方向
15. **网页搜索** (`web_search`) - 公开网页搜索（Bocha）
16. **知识库查询** (`rag_search`) - 查询校内知识与经验知识库
17. **网页爬取** (`crawl_page` / `crawl_site` / `crawl_status`) - 分页读取网页正文、发起站点爬取并查询进度
18. **添加日程** (`add_activity`) - 添加本地日历活动（需用户在确认弹窗批准）
19. **提交评价** (`submit_review`) - 提交课程评价/学习笔记/PR（需用户在确认弹窗批准）

### 技术架构
- **前端**：Android Kotlin + Jetpack Compose（Material3）+ Retrofit/OkHttp + Room
- **模型服务**：
  - 文本对话与 ReAct：`LlmClient` 直连 DeepSeek 官方接口，或用户配置的自定义 OpenAI 兼容 Chat Completions 接口（`Authorization: Bearer` 鉴权，密钥存本机加密偏好）
  - 图片/视频附件理解：`ZhipuClient`（智谱 GLM 多模态），理解结果再回到文本 ReAct 循环
- **工具数据来源**：
  - 本机个人与课表数据：`TimetableRepository` / `DisplayScopeResolver`（课表与显示目标）、Room 成绩缓存 + `EASRepository`（成绩）、`ExamCacheStore` + `ExamMemoStore` + `EASRepository`（考试）、好友快照表（好友课表与对比）
  - 校园通讯录：`CampusContactsRepository` 内置离线三校区通讯录快照（按当前登录校区隔离）
  - 课程与公开信息：`search_course` / `get_course_detail` / `search_teacher` / `web_search` / `rag_search` / `crawl_*` 经 `AgentBackendClient` 访问 `api.hita.limpu.cn/api/*`；`search_external_resource` 直接查询 `HoaRepository` / `ExternalResourceRepository`（HOA/HITCS/薪火）；`submit_review` 预览与提交经 `PrServerClient`（HOA PR 服务）
- **鉴权与上下文**：`ReActToolCatalog` 元数据统一生成系统提示工具清单；`AgentToolAccess` 与工具内门禁在代码层强制登录/校区/账号范围；循环每轮校验登录态与会话未变化，未登录不注入历史对话，工具观察按预算截断

### ReAct 调用流程

```mermaid
flowchart TD
    U["用户提问"] --> CHAT["LlmChatService.chat（读取当前 token 与 captureQuerySession 会话守卫）"]
    ATT["图片/视频附件"] --> ZP["ZhipuClient 多模态理解"] --> CHAT
    CHAT --> PB["ReactPromptBuilder（注册表工具清单 + 登录裁剪 host-context）"]
    PB --> LOOP["runLocalReActLoop（本地 ReAct 循环）"]
    LOOP -->|"每轮请求前"| G{"登录态 / 校区 / 会话未变化？"}
    G -->|"已变化（退出或换号）"| ABORT["立即中止且不向模型外发旧私有观察"]
    G -->|"未变化"| LLM["LlmClient（DeepSeek 官方 / 自定义 OpenAI 兼容 BaseURL 与 Model）"]
    LLM -->|"思考 + 动作（文本 ReAct）"| PARSE["parseLocalReActStep 解析"]
    PARSE -->|"答案"| OUT["整理并输出最终回答"]
    PARSE -->|"动作"| AUTH["AgentToolAccess 中央鉴权（登录 / 校区 / 归属参数）"]
    AUTH -->|"拦截（login_required 等）"| BOUND["信封预算裁剪观察（上限 8000 字）"]
    AUTH -->|"放行"| REG{"ReActToolRegistry"}
    REG --> T1["本地/个人只读工具（AgentReadGateway / EASRepository / 好友快照）"]
    REG --> T2["校园通讯录工具（CampusContactsRepository 当前校区）"]
    REG --> T3["课程与网络工具（AgentBackendClient / HoaRepository / PrServerClient）"]
    REG --> TW["写工具（WriteConfirmation → 用户确认弹窗）"]
    T1 & T2 & T3 & TW --> BOUND
    BOUND -->|"观察结果 + host-context（再次校验会话）"| LOOP
    ABORT -->|"直接返回中止提示（不经模型）"| OUT
```

## 开发文档

功能说明与协议约定见 [docs/](docs/README.md)，开发环境与构建命令见 [README_DEV.md](README_DEV.md)，各版本更新日志见 [docs/releases/](docs/releases/)。

## 数据与版权说明
- 课程与课表数据来自教务系统；应用另会提交可随时关闭的匿名使用统计（校园页"使用统计"开关），仅用于改进产品。
- 课程资料来源 HOA（校内民间开源组织），欢迎同学参与贡献。官网：hoa.moe
- 如有问题请联系：2720649216@qq.com、2916118707@qq.com 或 859635282@qq.com，或通过应用内"用户反馈"提交

## License

[MIT](LICENSE) © Stupid Tree, Jiao Ziang, Chami, SpeechlessPanda, purple3899
