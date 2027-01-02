# 功能扩展、本部/威海校园卡与图书馆、评教与课程浏览和选课

本文说明 Android 端「更多 → 功能扩展」的校区隔离分组、「更多资源」条目分组，以及本部/威海校园卡与图书馆、深圳教学评价（评教）和「课程浏览和选课」的现行规则。校园卡/图书馆链接与解析逻辑、评教协议与选课上下文参考 iOS 仓库 `D:\project\HITA\HITA-Aura`（只读参考，未修改），并遵循本仓 [登录态持久化](login-session-persistence.md) 与 [校园通讯录](campus-contacts.md) 的边界。真机人工核对清单不另建文档，随交付汇报直接输出。

## 代码入口与数据流

- **目录与可见性**：
  - `ui/main/navigation/CampusExtension.kt`（`CampusExtension.available(campus, loggedIn)`）决定「功能扩展」上方校区组；`MoreVisibilityPolicy.showTeachingEvaluation(loggedIn, campus)` 决定中间「评教」组；`FunctionExtensionActivity` 组装三组卡片。
  - `ui/main/navigation/CourseResourcesActivity`（「更多资源」）与 `ui/main/navigation/NavigationWidgets.kt`（`NavigationGroup` / `NavigationRow`）负责分组卡片与行布局。
  - `agent/guide/AppFeatureGuide.kt` 的 `AppGuideEntry.isVisibleNow` 直接复用上述策略函数，`MoreRuleKey` 绑定对应入口，助手 `query_app_guide` 与界面同源。
- **本部/威海校园卡**：
  - `data/source/web/campus/CampusPortalCardProtocol.kt`（`BenbuCampusCardProtocol`、`WeihaiCampusCardProtocol`、`CampusPortalCardValueParser`）：URL 白名单判定、WebView JS 提取脚本、金额与回包解析、非 PII 流水合并。
  - `data/model/campus/CampusPortalCardModels.kt`：快照与消费统计模型；`data/source/preference/CampusSnapshotStores.kt` 中的 `CampusPortalCardSnapshotStore` 按 `(校区, 学号 SHA-256 前 12 字节 hex)` 分键缓存。
  - `ui/campus/CampusPortalCardActivity.kt`：持有单实例 `WebView` 与主线程协程轮询状态机（`PortalCardRuntime`），用原生 Material3 卡片展示已校验余额与统计；`CampusLinkOpener` 统一处理网页链接打开。
- **本部/威海图书馆**：
  - `data/model/campus/CampusLibraryModels.kt`（`CampusLibrarySiteConfig`、快照模型、OPAC URL 百分号编码）；`data/source/web/campus/CampusLibraryInfoClient.kt` 用 Jsoup 直连公共 HTTPS 页（禁重定向、8s 超时、不附 Cookie），解析开馆时间与公告并允许单分区降级。
  - `ui/campus/CampusLibraryActivity.kt` 与 `CampusLibraryViewModel`：先显按校区隔离的 `CampusLibrarySnapshotStore` 缓存再后台刷新；部分失败时保留该分区旧数据，不全盘清空。
- **评教**：
  - `data/model/evaluation/TeachingEvaluationModels.kt`：纯 Kotlin 任务、课程、问卷、题型、草稿、提交载荷模型。
  - `data/source/web/evaluation/`：
    - `TeachingEvaluationCrypto.kt`：AES-128-ECB/PKCS5Padding（密钥 `nfZYwnW2ppQc3CXr`、后缀 `d^PrEK&c`、Base64 用 `java.util.Base64`），RSA PKCS#1 v1.5 分块加密与 16 位字 hex `AuthKey` 格式化，SSO Token `encodeURIComponent(decodeURIComponent(...))` 编码与 HTML 清理。
    - `TeachingEvaluationRules.kt`：显示逻辑、计分、多选互斥/上限、标签互斥与文本合并、必填/全同项/满分/理由校验、提交 `Subjects` 组装、课程状态聚合。
    - `ShenzhenTeachingEvaluationParser.kt`：Gson 解析回包 `Value` 中任务、配置、课程项、Header/教师目标、问卷与题型映射（`SubjectType`：1 单选、2 多选、3 填空、7/17 计分分值题、9 静态说明、其余文本题）、快捷标签、已答/草稿恢复，以及 URL `token` 提取（fragment 或 query，`host == hitsz.mycospxk.com`）。
    - `ShenzhenTeachingEvaluationClient.kt`：OkHttp（禁自动重定向，超时 45s）POST 加密 `{"SystemParams":..., "RequestParams":...}` 到 `/service/apis.do?ApiName=...`、`/apiservice/<path>`、`/questionnaire/<path>`，处理 `Token` 轮换与 `Code`/`Success` 错误码（`-3` 会话过期、`-4` 无权限、`-6` 维护）。
  - `data/repository/TeachingEvaluationSessionManager.kt`：`@Singleton` 内存会话持有者，按 `SHENZHEN|<学号>|<sessionGeneration>` 作用域键绑定，切账号或换会话代次自动失效，Token 不落盘。
  - `ui/evaluation/TeachingEvaluationViewModel.kt` 与 `TeachingEvaluationActivity.kt`：CAS WebView SSO 捕获 token 换取业务会话，任务/课程列表与进度，问卷填写、草稿暂存、倒计时确认提交、忽略教师；非深圳账号或未登录直接拦截并关闭页面。
- **课程浏览和选课**：
  - `ui/eas/catalog/ShenzhenCourseCatalogActivity.kt` / `ShenzhenCourseCatalogViewModel.kt`：原「深圳课程浏览」（字符串 `shenzhen_course_catalog_title` 值改为「课程浏览和选课」）合并选课状态横幅、单课快捷选课与底部立即选课。
  - `data/source/web/eas/ShenzhenCourseCatalogParser.kt`：解析窗口字段 `ksrq`/`jsrq`（回退镜像 `ktxkkssj`/`ktxkjssj`）、服务端当前时间 `dqsj`、开关 `sfkt`/`zksfkt`/`cqxzsfkt` 与代选标志 `p_sfgldjr`（合并根级、`xsxkPage` 与 `xkgzszOne`，`xkgzszOne` 优先）；解析服务端动态选课池 `xkgzszList`；`failureMessage` 识别 `jg != "1"` 的查询失败/限流回包；提交上下文优先取 `xsxkPage` 的 `p_dqxn`/`p_dqxq`/`p_dqxnxq`/`p_sfgldjr`/`p_sfhlctkc`/`p_sfhllrlkc`（`p_dqxn`/`p_dqxq` 缺失时回退 `p_xn`/`p_xq`）。
  - `data/source/web/eas/ShenzhenCourseSelectionProtocol.kt`：`ShenzhenCourseSelectionForm` 支持可选服务端规则上下文回填；`ShenzhenCourseSelectionResponseParser` 同时解析根级与 `content` 嵌套 `jg`/`message`，保留凭据回显清洗与认证优先判定；`ShenzhenSelectionContextGateway` 提供批前查询与带上下文提交。
  - `data/repository/CourseSelectionExecutor.kt` 与 `CourseSelectionJobCoordinator.kt`：`prepareBatch` 批次前门禁（`EASShenzhenRepository` 实现，`CourseSelectionJobCoordinator` 内缓存上下文供本批 `submitOnce` 使用）；`submitDirectInForeground` 在 ViewModel 协程内直发并持久化到选课任务记录，不启动前台服务、不要求通知/精确闹钟权限。
  - `data/source/web/eas/ShenzhenDebugWebHostOverride.kt`：仅 `BuildConfig.DEBUG` 且仅接受 `http://127.0.0.1`/`localhost` 的回环地址覆盖（供仪器/E2E 测试连接本机 MockJW），release 构建恒忽略。

## 现行规则与行为

### 1. 三校区功能扩展隔离与 More 布局

- 「功能扩展」页由独立卡片组自上而下排列，组间间距由 `MoreDirectoryScaffold` 的 `Arrangement.spacedBy(tokens.spacing.sm)`（8dp）统一提供：
  1. 上方校区扩展组（带「扩展功能」组标题）：深圳已登录显示原四项 `校园卡 / 静音舱 / 大学城图书馆 / 电子实验中心`；本部已登录显示 `校园卡 / 图书馆`（点击分别进 `CampusPortalCardActivity`/`CampusLibraryActivity` 并携带 `BENBU`）；威海已登录显示 `校园卡 / 图书馆`（携带 `WEIHAI`）。三校区扩展枚举集合两两不相交；未登录时上方组整体不渲染。
  2. 中间评教组（独立 `NavigationGroup`，tag `more_extension_teaching_eval_group`）：仅 `loggedIn && campus == SHENZHEN` 显示「评教」一行，位于上方校区扩展组与下方底部功能组之间，与上方组和下方底部功能组之间各隔出与原有分组相同的间距。未登录或非深圳不渲染该组，不留空卡片。
  3. 下方「底部功能」组（`MoreFeaturesActivity` 开关入口）：所有登录态保持可见。
- 「更多资源」只有一个 `NavigationGroup` 卡片：查询资源、提交课程资料 PR、（登录可见）实用网址、（登录可见）校园通讯录按固定 56dp 行高连续排列，无额外分隔卡片或间距；未登录时前两项仍在，不留多余空组。
- 三个新校园服务 Activity（`CampusLibraryActivity`、`CampusPortalCardActivity`、`TeachingEvaluationActivity`）都在启动时与 `observeEasToken` 变化时校验「已登录且当前教务校区 == 功能所属校区」，不满足立即关闭，防止直接构造 Intent 跨校区查看；`AndroidManifest` 中均声明 `android:exported="false"`。

### 2. 本部校园卡（i.hit.edu.cn）

- 入口 URL：`https://i.hit.edu.cn/portal/home/`，卡详情页：`https://i.hit.edu.cn/portal/card/detail`。
- URL 判定：门户源要求 `https` + host `i.hit.edu.cn` + 端口 443/默认；CAS 判定允许 `ids.hit.edu.cn` / `ivpn.hit.edu.cn` / `vpn.hit.edu.cn` 的 HTTPS 443。WebView 内仅放行 `i.hit.edu.cn` 与 `ids.hit.edu.cn` 等白名单 HTTPS 导航，非白名单 `http/https` 拦截并交系统浏览器打开；`onReceivedSslError` 一律 `cancel()`；关闭文件访问、禁用第三方 Cookie。
- 状态机流程：
  - 落到 CAS 登录页或非门户中间页（如二次验证页）时显示 WebView 供用户操作；回到门户主页延时 1.2s 跳转卡详情页并轮询 `balanceScript`（每 300ms，15s 截止）读取「卡内余额」与「编号」两项。
  - 解析 `[ownerID, amountText]` 后，若 `expectedStudentId`（教务 `stuId` 或 `username`）非空则必须与 `ownerID` 完全一致：不一致进入 `AccountMismatch` 错误态，不缓存不展示，提示切换账号并展示 WebView 让用户退出重登（重登按钮走 `ids.hit.edu.cn/authserver/logout` 退出 CAS 当前会话后重进）。
  - 余额校验通过且学号非空才写入按 `(校区, 学号哈希)` 分键的本地快照；随后轮询 `spendingScript`（30s 级超时保护），严格校验 13/14 元素汇总结构（`today<=total`、`count+skipped<=500`、`daily.sum==total` 等）与负整数消费流水，按时间/金额/商户/方式去重合并历史流水（上限 1000 条）。
- 页面展示：余额主卡（`¥ x.xx` 状态与更新时间）、昨日/本周/本月三指标、近 7 天消费柱状图（纯 Compose 绘制）、消费明细筛选（最近10条 / 本周（周一以来）/ 本月 / 全部已同步）。支持「查看门户页面」手动模式与「收起」返回原生卡片。

### 3. 威海校园卡（sinojy 缴费平台）

- 入口 `WeihaiCampusCardProtocol.LOGIN_URL`（`https://sso.mp.sinojy.cn/commonThirdAuthorize/CAS?domain=hebgydxwh.mp.sinojy.cn...`），业务页判定为 `https://hebgydxwh.mp.sinojy.cn`（443/默认端口）；WebView 导航白名单 `hebgydxwh.mp.sinojy.cn`、`sso.mp.sinojy.cn`、`ids.hit.edu.cn`。
- 脚本读取同源 `sessionStorage.userBaseInfo` 的 `userInfoId` 与 `payUserNO`（或 `userNumber`）：无有效用户标识时页面含登录表单特征返回 `guest`（展示 WebView 让用户登录并继续轮询，不触发超时），否则返回 `pending`（每 500ms 重试，20s 超时提示）。学号非空且与 `no` 不一致返回 `mismatch`（提示缴费平台账号与教务学号不一致）。
- 通过站点自身 webpack 模块找到 HTTP 客户端后 POST `/api/rechargeMobileService/selectAndCheckOrder` 取 `money` 字段：严格纯数字金额解析为分（`parsePlainYuanToCents`），`40310001` 判会话过期、`30300000` 取余额；成功后按 `(WEIHAI, ownerKey)` 缓存并展示「威海校区」状态。威海余额接口无消费汇总，原生页提示可在缴费平台页面查看明细并提供入口。

### 4. 本部/威海图书馆（公共 HTTPS）

- 图书馆页面数据来自公共页面，无需登录读者账号、不携带 Cookie、禁自动重定向、不引入 Mock：
  - 本部：站点 `https://lib.hit.edu.cn/`，开馆时间 `https://lib.hit.edu.cn/14763/list.htm`（`.wp_articlecontent` 中表格行 `td>=3` 且第 3 列含时间正则 `\d+[:：]\d+`，标题取前两列 ` · ` 连接），公告 `https://lib.hitwh.edu.cn` 对应的本部页 `https://lib.hit.edu.cn/14793/list.htm`（路径匹配 `^/(\d{4})/(\d{4})/(c\d+a\d+)/page\.htm$` 且文章号前缀 `c14793a`）。开馆时间与公告同时失败才整页报网络错误，单分区失败保留另一分区并显示分区提示；标题优先取 `title` 属性（可见文本为空或被 `...`/`…` 截断且 `title` 更长时），按 URL 去重、上限 20 条，日期拼为 `YYYY-MM-DD`。
  - 威海：站点 `https://lib.hitwh.edu.cn/`，开馆时间 `https://lib.hitwh.edu.cn/3378/list.htm`（`.wp_articlecontent` 中 `p` 段落以 `^[１-９1-9][.．]` 开头开启新标题块，其余非空段落归入正文），公告 `https://lib.hitwh.edu.cn/tzxx/list.htm`（文章号前缀 `c3547a`）。
- OPAC 检索：查询词 trim 后按 UTF-8 RFC 3986（仅保留 `A-Za-z0-9-._~`）百分号编码：
  - 本部 `https://opac.lib.hit.edu.cn/space/searchList?strSearchType=keyword&strText=<enc>`（HTTPS 走 `InternalWebActivity`）；
  - 威海 `http://libopac.hitwh.edu.cn:8080/opac/search_adv.php?q0=<enc>&sType0=any&pageSize=50&sort=score&desc=true`（HTTP 明文未在 `network_security_config.xml` 放行，按仓库约定用 `Intent.ACTION_VIEW` 交系统浏览器并提示需威海校园网/WebVPN）。
- 页面分「服务 / 开放时间 / 公告」三段（公告标签带非零数量）：服务段含 OPAC 检索卡（空词禁用检索）、开放时间速览卡（前 2 项 + 全部入口跳转开放时间 Tab）和「读者服务/入馆指南」分组链接卡片。顶部可刷新与打开官网。

### 5. 评教（深圳麦可思 MyCOS）

- 可见性与网址：仅深圳已登录入口可见。SSO 登录入口 `https://ids.hit.edu.cn/authserver/login?service=https%3A%2F%2Fhitsz.mycospxk.com%2FDealSSO.ashx%2F%3Funiversitycode%3D40039_1`，网页版入口 `https://hitsz.mycospxk.com/index.html?v=4.9.0`（平台当前前端构建已升级到 **4.10.0**，带 `v=4.9.0` 参数或 CAS 回跳进入均正常跳转到当前前端 `index.html?v=4.10.0`），SSO 回调 `https://hitsz.mycospxk.com/DealSSO.ashx/?universitycode=40039_1`。
- 登录链路：进入页面优先自动打开 WebView 加载 CAS 登录 URL；拦截/监听 URL 跳转（`shouldOverrideUrlLoading`、`onPageStarted`、`onPageFinished`、`doUpdateVisitedHistory`），当 `host == hitsz.mycospxk.com` 且 fragment/query 含非空 `token=` 时立即拦截（不再在 WebView 内加载 token URL），交客户端以 `Login/GetUserContextByToken` 换取 `Code`（学工号）、`Token` 与用户信息；随后 best-effort 调 `University/GetCurrentUniversityInfo` 解析 `AddtionalParams` JSON 中的 `ShowIgnoreOnFinal`（同时兼容 `AdditionalParams` 拼写、直接 `ShowIgnoreOnFinal` 字段或字符串 JSON `Value`，取不到时保持 iOS 一致的默认 `true`），决定能否显示忽略操作。WebView 的 `onReceivedSslError` 一律取消；仅允许 `ids.hit.edu.cn` 与 `hitsz.mycospxk.com` 的 HTTPS 导航。
- 会话与网络：`SessionState` 只存内存（`TeachingEvaluationSessionManager` 按教务作用域键隔离，切账号自动失效）。所有接口请求把 `SystemParams`（`DegreeLevel`、`Token`、`UserCode`、`UniversityCode`、`ApiName`、上海时区 `ClientTime`、`ClientId`、`ClientType=0`、`RequestOriginPageAddress`、服务类型 `SERVICE_TYPE`、11 位截断 `Semester` 与可选 `PageContext`）和 `RequestParams` 组装为 JSON 后加后缀 `d^PrEK&c` 做 AES-128-ECB 加密并 Base64，以 `application/json; charset=utf-8` 裸密文字符串作为请求体。回包直接读 JSON `Token`（非空则更新会话 token）与 `Value`；只有 `Code` 显式存在且非 0、或 `Success` 显式为 `false` 时才判业务失败，因此同时兼容生产 `/service/apis.do` 仅含 `{"Value":..., "RequestId":...}` 的信封与 `/apiservice/`、`/questionnaire/` 的 `{"Status":..., "Success":true, "Value":...}` 信封（`GetMyTaskItemByAnswerStatus` 完整 `ApiName` 为 `Mycos.JP.MyTask.MyTask.GetMyTaskItemByAnswerStatus`，`Value` 含 `TotalCount`/`Items`，行字段 `TaskId`/`QuestionnaireName`/`QuestionnaireId`/`TaskStatus`/`AnsweredCount`/`TotalAnswerCount` 均已对生产只读回包核实）。401/3xx 或 `Code=-3` 判会话过期并清内存会话回到登录页（不自动无密码重试，避免死循环）；403/`Code=-4` 提示权限不足；`Code=-6` 提示系统维护。
- 查询流程（经生产环境解密官方加密真包与差分 AES 请求验证）：
  - 任务列表并发拉 `UnFinished` 与 `Finished`（`GetMyTaskItemByAnswerStatus`，分页 50，`SortBy=QuestionnaireName`）：`UnFinished` 解析出的任务标记 `statusNew=1`、`Finished` 标记 `statusNew=2`；按 `id` 去重（同 id 优先保留 `statusNew=1`）并排序（`statusNew` 1 在前 → 任务内进行中 rank → `endTime` 降序 → `id` 降序）。
  - **任务课程接口的 `StatusNew` 必须按任务来源分组传递**（进行中分组传 `1`，已结束分组传 `2`），不能用 `taskStatus` 推断：生产实测 `TaskStatus=2` 表示「已完成但窗口未截止」，仍属 `StatusNew=1`（此时 `HadAnswerAsync` 用 `StatusNew=1` 返回全部 6 门已评课程，传错为 2 会查空）。官方请求字段 `EvaType` 传字符串代码（如 `"Final"`/`"Middle"`）、`EvaCode` 传数值 `evaType`（如 `1`/`5`），与生产真包一致。
  - 任务课程并发查 `FindAsync`（配置，失败回退默认）、`GetMyTaskItemDetailAsync`（未答）与 `GetMyTaskItemDetailHadAnswerAsync`（已答）并合并；仅当**两个明细接口都失败**时抛出异常展示错误重试，任一方成功即如实展示其合并结果（即使为 0 门）。**彻底移除用 `GetFinalQuestionnaireHeaderAsync` 的 `CourseList` 伪造课程列表的兜底**（实测 Header 只含第一门课，会伪造出「只剩软构一门」的假象）。
  - 过期与状态优先级：麦可思 `TaskStatus` 1=进行中、2=已完成（窗口内未过期）、3=已结束；仅 `statusNew==2` 或 `taskStatus==3` 判过期。状态计算一律让「已提交（`SUBMITTED`）/已忽略（`IGNORED`）」既成事实优先于 `isExpired`，已结束但未评的才标「已结束」（归入「已完成」展示侧）。
  - 任务详情 UI 与返回手势修复：首页原先残留一个空 `BackHandler { viewModel.closeOpenedCourse(refreshCourses = false) }`（首页 `openedCourse` 本为 null，拦截消费所有系统返回却什么也不做，导致**返回键与侧滑手势均无法退出**），已删除让首页系统返回默认走 `Activity.finish()`（问卷/课程作答页的 `BackHandler` 保留用于返回课程列表）。顶部评价类型/任务胶囊用 `FlowRow` 自动换行平铺（显示如「期末评价 7/7」「过程性评教 0/7」，完整文字不省略、不横向滚动），问卷页正/负标签分组切换栏同样改为 `FlowRow`，消除横向滚动容器抢占屏幕边缘拖动手势的隐患。「待评价 (n)」只含可评的待答/草稿，「已完成 (m)」含已评/已忽略/已结束；课程加载后若待评为 0 且列表非空自动切到「已完成」，避免全评完任务停在「待评价」误以为丢课。进度卡统一展示服务端权威进度（`answeredCount/totalAnswerCount`，如 `已评 7 / 7`）并附注「共 X 门课程」（课程门数与教师评价项数分开表述）。
  - 右上角「打开网站」交系统外部浏览器打开 CAS SSO 登录地址（`CAS_LOGIN_URL`），不在无会话内嵌 WebView 里裸开 `/index.html`（内嵌 WebView 缺 localStorage 会话壳会卡死）。通用 `InternalWebActivity` 亦补齐 `domStorageEnabled`/`databaseEnabled`/`useWideViewPort`，防止其他 SPA 内嵌页假死。
  - 打开课程问卷并发拉 Header、问卷详情与文本标签（`public/textTag/GetTextTagList`，按 `typeCode` 缓存）；Header 中教师 `answerStatus==2` 拉已交答案（`Student/Lesson/StudentReporter/Other` 走 `public/GetQuestionnaireAnswerAsync`，否则 `FinalTaskAndQuestionnaire/GetFinalQuestionnaireAnswerAsync`，均走 `questionnaire` 路径），`answerStatus==0` 且任务进行中拉 `GetQuestionnaireDraftAnswer` 草稿并恢复本地作答状态。
- 填写与校验规则（纯函数 `TeachingEvaluationRules`）：
  - 逻辑显隐：单选题 `Logics`（`SourceItemId`→`TargetSubjectId`）控制的目标题仅在源单选选中指定选项时显示；隐藏题不计必填与总分。
  - 计分：分值题取分值，单选取所选 `bandScore` 四舍五入，多选取选中项 `bandScore` 求和后四舍五入；多选支持 `isExclusive` 互斥清空与 `maxSelections` 上限提示。
  - 快捷标签：按分组切换正/负标签，互斥关系（`RestrictTagName` 对正面标签约束）冲突时不修改并显示原因；点击自动在文本末尾以中文逗号「，」拼接标签、再次点击移除标签文本。
  - 提交前校验顺序：可见必答未完成（返回首题 ID 与「还有 N 道必答题未完成」并在顶部横幅 + 题目红框 + 自动滚动定位）→ 若 `isSameOptionIndexAllowed=false` 且可见单选 ≥2 题全部选同一序号则提示「您全部选择的相同选项，请认真作答。」→ 若 `isScore && !isFullMarkAllowed && score >= maxScore` 提示不允许满分 → 若 `isScore` 且 `ReasonSetting` 低/高分阈值触发则弹出理由输入框（最小字数 `isSetTxtNum ? maxTxtNum : 1`），通过后进入提交确认。
- 提交与核对安全：
  - 提交参数含 `DetailId`、`QuestionnaireId`（字符串）、`TaskId`、`QuestionnaireType`、`Version`、`PersonCode`、`TotalAnsweredSecond`（最小 1）、`ClientType=0`、`IsChange`、RSA `AuthKey`（`Login/GetPublicKey` 取 `PublicKey`/`PublicValue` 构造 RSA 公钥，对 `"<DetailId>&<PersonCode>"` 分块加密 hex 拼接）与 `Subjects`（`SubjectId` + `SubjectItems`，每项 `OptionId` 及可选 `ItemScore`/`ItemValue`）；有理由时附 `QTResultValue`（`{"EvaluateReason":...}` JSON 字符串）。公开类型（`Student/Lesson/StudentReporter/Other`）附 `TypeCode` 并走 `questionnaire` 路径的 `public/SaveStudentDraftAnswerAsync` / `public/SaveAnswerAsync`，其余走 `apis.do` 的 `Mycos.JP.Questionnaire.SaveDraftAnswer` / `SaveAnswer`。
  - 提交确认弹窗显示 `submitConfirmText`，倒计时（`hasSubmitConfirmText` 时按 `submitConfirmDuration`，否则 3 秒）结束后才可确认；提交期间按钮禁用防连点。提交成功后若本课程还有未评教师自动切到下一位，否则返回课程列表并强制刷新任务课程；提交或暂存失败保留本地草稿不清空。忽略教师调 `Mycos.JP.Questionnaire.SkipFinalQuestionnaire`（弹窗确认后执行）。

### 6. 课程浏览和选课（合并深圳课程浏览与选课）

- 入口与标题：「更多 → 教务功能」中 `CourseCatalogMode.SHENZHEN` 的 `R.string.shenzhen_course_catalog_title` 值为「课程浏览和选课」；威海研究生仍为「研究生课程目录」（只读，`REMOTE_SELECTION_UNSUPPORTED` 不变），本部/威海本科仍不显示该入口（`MoreVisibilityPolicy.academicFunctions`）。
- 校区/数据源：`教务选课池`（`AVAILABLE`）走深圳 Web 教务选课接口；`全校课表`（`SCHOOL`）保持只读浏览与本地预览/关注，不提供远端提交。
- 选课开放状态判定（按深圳教务生产选课页行内「选课」按钮的真实禁用公式对齐，并经真实账号只读接口核对）：
  - 官方行内「选课」按钮禁用条件为 `queryform.p_sfgldjr != '1' && (new Date(dqsj) > new Date(jsrq) || new Date(dqsj) < new Date(ksrq))`，时间取自 `xsxkPage.xkgzszOne`（`dqsj` 服务端当前时间、`ksrq`/`jsrq` 窗口起止，镜像为 `ktxkkssj`/`ktxkjssj`）。`sfkt` 在窗口未开放时也可能返回 `"1"`（仅代表池功能启用），单独拿 `sfkt` 判开放会把未开放误判成开放。
  - `ShenzhenSelectionAvailability.isOpenForSelection`（可注入时间的 `isOpenAt(nowMillis)`）规则：
    - 时间参考点优先用可解析的 `dqsj`（固定按 `Asia/Shanghai` 解析墙钟时间，避免设备时区/时钟偏差），缺失时才用本地时间；窗口闭区间 `[ksrq, jsrq]`（起点/终点临界秒包含在内，与官方 `>`/`<` 严格比较一致）。
    - 窗口起止均存在且可解析：落在窗口外直接判 `false`（即使 `sfkt=1`）；落在窗口内再取 `allowsSelection ?: isGloballyOpen ?: true`（池开关显式 `false` 仍不可提交）。
    - 窗口字段残缺或不可解析（含只有一端、格式非法）：一律判 `false`（用户要求「教务未确认开放时只浏览」，不做放行猜测）。
    - 仅当窗口起止都未携带时回退 `allowsSelection ?: isGloballyOpen`（全无字段则为 `null`）。行级（`row` 合并行内 `xkgzszOne`）状态非空时优先，否则回退页级 `openState`；`p_sfgldjr == "1"` 的特殊代选账号按官方逻辑不套窗口禁用但仍看池开关。
  - 查询流程与限流保护（真实教务对快速连发 `queryKxrw` 会返回 HTTP 200、`jg="-1"`、`message="查询请求频率过高 请稍后重试！"`）：
    - 目录查询首次进入某 `(会话, term, pool)` 先 `POST /Xsxk/queryYxkc?sf_request_type=ajax` 初始化；若初始化即返回 `jg != "1"`，直接以该服务端原因结束为 `FETCH_FAILED`，**不再发送 `queryKxrw`**。同一会话同一池初始化成功后缓存 `queryYxkc` 上下文，后续翻页、搜索、改筛选直接发 `queryKxrw`（少一次串行初始化往返，比官方网页切筛选更快）；若跳过初始化后的 `queryKxrw` 失败则自动清除缓存重新初始化并重试一次（自愈）。**提交前 `prepareBatch` 的新鲜窗口检查不缓存**，每次提交批次仍实时发 `queryYxkc` + `queryKxrw`。
    - 发 `queryKxrw` 前经过共享 `RequestStartPacer`（最小起点间隔 650ms）并保留 150ms 初始化后间隔；`queryKxrw` 或学校课查询返回 `jg != "1"` 时按 `FETCH_FAILED` 透出服务端 message，**绝不把限流/拒绝 JSON 解析成「0 门课程」**；`queryKxrw` 成功时同时把初始化 `queryYxkc` 的 `xkgzszList` 动态选课池写入 `page.availablePools`（目录 `ViewModel` 据此把课程类型下拉池更新为服务端真实池名与池集合，初始兜底池表含必修/限选/体育/写作与沟通等官方名称）。
    - 通用 `RequestStartPacer` 只按递增槽位控制请求起点间隔、不跨整个 HTTP 请求持锁，因此慢请求可以重叠，不会把并发请求彻底串死。真实 `addGouwuche` 提交起点节流最小间隔 200ms；`CourseSelectionJobPolicy.MAX_CONCURRENCY` 从 10 下调为 **2**（教务对高频提交有限流，避免 10 路并发触发限流或批量 `UNKNOWN`）。
- 未开放或状态未知（浏览态）：
  - `openState == false` 显示「选课未开放，当前仅可浏览课程」横幅（含开放窗口与服务端说明及「重新查询开放状态」按钮）；`openState == null`（教务未返回明确开关/未确认开放）显示「教务未返回选课开放状态，当前仅可浏览课程」。页级通用成功提示 `message="操作成功"` 不会作为失败/说明文案显示在横幅或提交拒绝原因中。
  - 两者都不渲染勾选「加入提交」框、单课「选课」按钮与底部提交栏；已选课程展示「教务已选」紧凑徽标，浏览、搜索、翻页、详情/大纲附件、历史挂科率、智能推荐与本地选课预览照常可用。
- 紧凑 UI 与「忽略冲突 / 忽略零余量 / 课程类别」筛选（真机反馈重构）：
  - 空间优先级：压缩顶部非列表控件，把首屏留给课程操作。删除原「学校选课任务池 · “必修”是课程性质…」小字说明；搜索框改为 `placeholder` 内嵌搜索图标 + 清空/搜索尾标 + 键盘 `ImeAction.Search` 直达（少一步点外部按钮）；顶部开放状态提示改为单行紧凑胶囊（保留刷新入口）；正在执行的任务置顶，**已结束的历史选课任务移至课程分页之后**，不再挤占首屏；底部提交栏改单行。
  - 同一行四控件统一布局：下方筛选行**不换行**，将「忽略冲突」「忽略零余量」「智能推荐」「选课预览」4 个按钮放同一行四等分（`weight(1f)`），统一使用同高（≥38dp）、同圆角（10dp）、同字号（12sp）的胶囊按钮样式——开关开启态用 `primaryContainer` 填充、关闭态用 `surfaceVariant` 浅底、跳转动作态用主题描边，视觉风格统一协调。
  - 唯一「课程类别」入口在学期旁：学期选择框右侧只放**一个**「课程类别」选择框（默认显示「课程类别：全部」，已选时回显「课程类别：xxx」，对话框内提供「不限类别（全部）」一键清除），下方不再单独放课程类别 chip。原选课池（必修/限选/体育等 `p_xkfsdm`）移到顶部「教务选课池」一行右侧，明确标注为「**选课池：xxx**」（弹窗标题「选择选课池」），绝不与「课程类别/课程类型」混名；全校课表（`SCHOOL`）或研究生只读目录下保持原两行切换与培养层次框。
  - 卡片对齐：课程名、`X 学分`、「加入预览」按钮统一在同一水平行垂直居中对齐（学分为 14sp 半粗、预览按钮紧凑内边距）；「教务已选」改为紧凑胶囊徽标；卡片内边距与元信息行数收敛，提升单屏课程密度。
  - 忽略开关：与官方网页 `i-switch` 对齐（`trueValue="1"`、`falseValue="0"` 字符串），对应 `queryform.p_sfhlctkc`（忽略冲突课程）与 `queryform.p_sfhllrlkc`（忽略零余量课程），点同一行开关胶囊立即触发候选查询；同时把用户当前开关值经 `submitOnceWithFilters` → 合并 `CourseSelectionSubmissionContext` 透传进 `addGouwuche` 表单。`queryKxrw` 的仓库 `cacheKey` 纳入筛选指纹。
  - 课程类别字典（`ShenzhenCourseCategoryCatalog`，严格按接口 `fdm` 父代码建树而非代码前缀猜测）：
    - **本科（`pylb='1'`, `sfky='1'`）**：经官方 `queryDmb` 接口全量子记录（`fdm != '-1'`）核查并与用户确认，共 **37 个启用分类**：**19 个一级 + 10 个二级 + 8 个三级**。全表所有子分类均挂在 `04 文理通识` 子树下：文理通识下有 **10 个二级**（`0401 艺术鉴赏与创作`、`0402 科学探索与创新`、`0403 社会与当代中国`、`0404 世界文明与对话`、`0405 哲学与道德思考`、`0406 中国文史经典`、`14 创新与实践类`、`15 科学与技术类`、`16 社会科学类`、`17 人文与艺术类`——注意 `14/15/16/17` 的 `fdm` 是 `'04'`，属于二级！）；**8 个三级**分别挂在其中 4 个二级下（`0401`→`040101 美育类`/`040102 艺术鉴赏与创作其他`；`0403`→`040301 社会与当代中国其他`/`040303 四史类课`；`16`→`23 心理类`/`24 社科其他`/`26 思政类选择性必修课程`；`17`→`22 人文艺术其他`）。其余 18 个一级下无子分类。`sfky != '1'` 的 12 个停用历史一级与 2 个停用三级（`040302`、`21`）不纳入（用户已确认）。对话框默认展开所有含子类的节点，37 项开箱全部可见。
    - **研究生（`pylb='2'`, `sfky='1'`）**：官方实测共 **52 个一级分类**（`101 公共课` … `122 硕士生数学基础课或基础理论课` … `180 数理类`，全部 `fdm='-1'` 无子级）。研究生登录时类别框只展示这 52 项研究生类别（支持名称搜索），本科登录只展示本科 37 项；`submitQuery` 校验所选类别代码必须属于当前登录培养类别的字典，杜绝跨身份类别代码串传。
  - 本科与研究生按登录身份同站选课：深圳研究生与本科生使用同一网站 `jw.hitsz.edu.cn` 与同一「课程浏览和选课」入口，**深圳研究生登录后同样开放时可选课**（`isGraduateCatalog` 只读限制仅针对威海研究生 `WEIHAI_GRADUATE`）。培养类别 `p_pylx`/`mxpylx` 按登录 token `getStudentType()`（本科 `"1"`、研究生 `"2"`）强制传递（不再允许手动切成另一培养层次）；选课池列表优先使用服务端 `queryYxkc` 返回的 `xkgzszList`——若初始兜底池不在服务端当前身份池列表中（如研究生遇到本科兜底池 `xx-b-b`），**自动切换到服务端第一个真实选课池并重新查询课程**，确保研究生看到研究生选课池与研究生专属课程（“课程列表补充研究生才有的课程”）。
  - **选课预览不导入课表（纯本地预览）**：「加入预览」只更新本地草稿 SharedPreferences（`course_selection_drafts`），`CoursePlanPreviewScreen` 只在本页内用内存 `CoursePlanPreviewMapper.map` + `ReadOnlyTimetableWeek` 绘制时间格与课程清单，**彻底删除往 `timetable` 表写入 `code="COURSE_PLAN:..."` 预览课表的 `syncCoursePlanProjection` / `setCoursePlanProjectionEnabled` 逻辑**，移除预览页「在时间表中显示 / 更新时间表并打开 / 从时间表隐藏」按钮（仅保留有手动草稿时的「清空预览草稿」轻按钮）。进入选课页时自动调用 `purgeLegacyCoursePlanTables()` 删除数据库中历史遗留的全部 `code` 以 `COURSE_PLAN:` 开头的预览课表及其关联 events/subjects，并将旧草稿 `projectionEnabled` 复位为 false（`DisplayScope` 若停在已删预览表上会自动回退默认课表）。
  - MockJW 支撑：MockJW `server.py` 扩展了按 `p_kclb` 对候选 `kclb` 做 `fdm` 子孙树过滤（本科 37 项父子映射，支持父代码 `04` 命中非前缀 `dm=14`）、`/component/queryDmb` 返回 37 项类别、按 `p_pylx='2'` 返回研究生专属池 `SELECTION_GRAD_POOLS` 与研究生课程 `SELECTION_GRAD_CANDIDATES`（本科 `p_pylx='1'` 与默认 `p_kclb=''` 结果完全不变），并在 `/mock/selection-stats` 暴露 `lastQueryFilters` 供端到端核对。
  - 校园通讯录：只删除顶部展示校区的徽章框（页面本来就只展示当前登录校区数据且不可手动改校区），搜索框、分类筛选行与快捷场景行保持原有紧凑单行 `LazyRow` 布局不额外占高（删徽标后首屏列表空间反而增大 32dp）。
- 开放时（`openState == true`）的快速选课 UX：
  - 顶部显示「选课开放中」与开放时间窗口横幅。
  - 每张未选课程卡提供「加入提交」勾选框与单课「选课」按钮：单课点「选课」一键直发该门（带 2 秒防连点冷却，已在教务已选中的课程不重复提交）；也可多选后点底部主按钮「立即选课」（保留确认弹窗防误触，确认后前台直发；定时提交保留为次要按钮走原有闹钟流程）。
  - 前台直发与核对逻辑：
    1. 批次执行前 `CourseSelectionExecutor` 先调用网关 `prepareBatch`：`EASShenzhenRepository` 通过 `ShenzhenSelectionContextGateway.fetchSelectionBatchContextOnce` 实时查询该池最新开放状态与提交规则上下文——与选课页一致先轻量 `queryYxkc`（`pageSize=1`）初始化会话状态，再经节流后请求 **`queryKxrw`（`pageSize=1`）** 读取返回的 `xsxkPage`（表单上下文）与 `xsxkPage.xkgzszOne`（`dqsj`/`ksrq`/`jsrq`/`sfkt` 等完整规则；真实教务 `queryYxkc` 的 `xkgzszOne` 不含窗口规则，只查它会拿不到窗口导致永远拒绝提交）。未开放、教务未确认开放（含窗口缺失/残缺）、限流/查询 `jg=-1`、会话过期、HTTP 非 2xx 或网络失败时返回阻止原因（限流原因直接展示服务端 message，未开放原因附窗口起止），**一个 `addGouwuche` 请求都不发**，所有目标课程直接落 `BUSINESS_FAILURE` 原因并结束为 `FAILED`。开放时缓存服务端上下文（`p_dqxn`/`p_dqxq`/`p_dqxnxq`/`p_sfgldjr`/`p_sfhlctkc`/`p_sfhllrlkc`），本批所有 `addGouwuche` 表单按上下文回填，批次结束清除缓存。
    2. 批次内每门课程只发一次 `addGouwuche`（最多 20 门、并发上限 2，表单 `p_id=选课记录 id`、`p_xktjz=rwtjzyx`、`p_xkfsdm=池代码` 与官方页面一致，请求起点经 200ms 节流），回执 `jg=1`（含 `content.jg=1`）记 `UNCONFIRMED`、`jg=-1` 记 `BUSINESS_FAILURE`（显示教务返回 message）、登录失效记 `AUTH_REQUIRED`、HTTP 非 2xx/超时/非 JSON 记 `UNKNOWN`。网络层不盲目重发（Jsoup 单次请求封装不重试）。
    3. 批次后统一查 `queryYxkc`（`yixuan`）核对已选身份集合（`id`/`rwid`/`rwh` 等原始字段），把匹配项标为 `CONFIRMED`；已确认课程的 `requestId` 从勾选草稿移除，未确认/失败项保留草稿方便处理。
    4. 课程卡片原地显示结果（不弹一堆结果弹窗）：`已确认选中`、待核对提示、教务拒绝原因（`error` 色）或 `结果未知 · 不会自动重发`；`UNKNOWN`/`UNCONFIRMED` 提供「重新查询结果」按钮（`reconfirmDirectResults` 只调用只读核对 `confirm`，绝不重发 `addGouwuche`）。选课记录区同步展示持久化的任务状态并支持只读核对。

### 7. UI/UX 设计依据与参考资料（前置检索）

设计前已实际通过 `web_search` 检索以下资料与原则，并结合 iOS 信息架构与 Android 既有 `HitaTheme` / `NavigationGroup` / `CampusServiceStateCard` 风格落地：

- Material Design 3 Lists / Selection / Spacing（<https://m3.material.io/components/lists/guidelines>、<https://m3.material.io/foundations/interaction/selection>、<https://m3.material.io/foundations/layout/grids-spacing/spacing>）：
  - 显式分组用卡片边界表达归属，相关行紧凑相连（因此「校园通讯录」并入上方卡片，功能扩展三段各用独立 `NavigationGroup` 保持组间距）；
  - 选择状态不能只靠颜色表达，必须配合 Checkbox / RadioButton / FilterChip 等非颜色指示（单选用 `RadioButton`、多选用 `Checkbox`、筛选/分值用 `FilterChip`）；
  - 行文本简短可扫读、辅助信息限宽省略、图标与尾部箭头位置一致（复用 56dp `NavigationRow` 与卡片行结构）。
- 移动端选课 UX 案例（Texas Law 早期选课案例 <https://law.utexas.edu/ux-case-studies/early-registration>、UVU 注册体验研究 <https://medium.com/tressa-hopkinson-portfolio/uvu-class-registration-fbbaaeee00b3>、CHI 2025 CourseFix <https://dl.acm.org/doi/full/10.1145/3764687.3769937>）：
  - 选课痛点集中在时间冲突不可见、余量不透明、逐一进详情步骤繁琐与选后状态焦虑；
  - 对策：列表卡片直接展示教师、上课时间、余量（`已选 x / y` 满员红字）与既有冲突提示；提供「单课一键选课 + 勾选多课一键提交」两条短路径，减少教务网页反复切池/翻页/弹窗步骤；提交状态原地反馈并保留选课记录，结果未知时只核对不重发，避免重复请求教务。
- 移动端问卷 UX 研究（Google Open Health Stack 数据采集设计指南 <https://developers.google.com/open-health-stack/design/data-capture-guideline>、US Census 移动端问卷设计标准 <https://www2.census.gov/adrm/CBSM/rsm2022-02.pdf>、NN/g 移动端可用性报告 <https://www.nngroup.com/reports/mobile-website-and-application-usability>）：
  - 长问卷顶部提供必答进度与实时总分进度指示；
  - 错误采用「顶部横幅 + 首道错题高亮并滚动定位」而非仅弹窗，减少打断；
  - 避免移动端难以精确点按的滑块作为唯一分值输入：计分题用 0–N 分值 `FilterChip` 网格点选，单选用整行可点的 RadioButton，多选受限数量直接提示；暂存草稿与提交分离，提交前倒计时确认防止误提交且失败不丢答案。
- 本轮紧凑 UI 重构补充检索依据（`web_search`）：
  - Material Design 3 Chips 指南（<https://m3.material.io/components/chips/guidelines>）：用 FilterChip 表达「缩小结果集」的筛选条件（忽略冲突、忽略零余量、课程类别均用 FilterChip），选中态明确、标签简短；
  - Material Design 3 Search 指南（<https://m3.material.io/components/search/guidelines>）：搜索框内嵌搜索图标、占位提示简短、回车搜索直达，避免搜索框外挂大按钮占用整行高度；
  - Material Design 3 Lists（<https://m3.material.io/components/lists>）：列表项保持简短可扫读、动作图标/文字位置一致（据此统一课程卡右侧学分与操作按钮对齐、收敛次要元信息行）；
  - Material Design 3 无障碍触控目标与手势准则（<https://m3.material.io/foundations/designing/structure>）：触控目标建议 ≥48dp 且不与系统边缘手势区冲突；筛选区贴边横向滚动容器会劫持系统左右边缘侧滑返回手势，改用 `FlowRow` 多行平铺可同时满足「完整可见」与「系统返回手势可用」。
- 主题一致性：全部页面使用 `HitaComposeTheme` + `MaterialTheme.colorScheme` + `HitaTheme.tokens` 间距/圆角令牌与 `hitaGlassCard*` 卡片外观，不引入 iOS 色彩硬编码或第三方 UI 库；固定文案优先放 `strings.xml`（字典分类名取自目录数据常量）。

## 影响与边界

- 不改 `Room` 数据库 schema、不升 `AppDatabase.VERSION`；不改 `network_security_config.xml` 与 `analytics-catalog-v2.json`（避免钉死测试失败）。图书馆 HTTP 链接与 OPAC 全部交外部浏览器，不在本应用网络栈放宽明文。
- 评教与选课均为深圳专属：本部/威海教务账号既看不到评教入口也进不去评教页（直接构造 Intent 会被关闭）；选课仅 `CourseCatalogMode.SHENZHEN` 模式开放，威海研究生目录保持只读。本部/威海校园卡与图书馆按校区分键缓存、学号校验，跨校区 Intent 直接启动立即关闭。
- 校园卡与图书馆未使用真实账号联调，也未添加任何 Mock 端点/Mock 仓库类：其页面脚本抓取、门户流水统计与公共网页解析在模拟器自动化中只覆盖入口、分组隔离、页面骨架/链接配置与纯函数解析（金额分转换、URL 编码、脚本结果 JSON 解码校验、评分/标签等纯函数），真实网页 DOM 与接口返回需真机账号复核。
- 未给校园卡/图书馆编写 HTML 响应假数据的 Mock 测试（遵守用户「mock 不涉及图书馆和校园卡」约束）；评教允许使用测试数据与本地回环测试服务器验证加密协议与提交流程。真实麦可思站点已在 PC 浏览器实测 CAS SSO 无感跳转与生产回包字段，但 App 内 WebView 登录态下的完整评教交互与任何真实评价提交/暂存/忽略操作未在自动化中联调（真实账号本学期评价已 7/7 完成，不做写入测试）。
- 选课定时提交若设定在选课窗口开放之前触发，批前新鲜校验会拦截并落「未开放未提交」而非反复打教务接口；需要抢开放瞬间的用户应把定时时间设在教务公布开放时刻或之后。

## 验证方式与未覆盖项

以下仅记录本轮**实际执行**的命令与 JUnit XML / unittest 统计结果；条件跳过的用例不计入通过数，跳过与环境失败均单列。用户手机端人工「待你真机验证清单」随交付聊天汇报直接输出，不另建文档。

- **MockJW 本地 Python 测试**（目录 `HITA_Android_MockJW`）：
  - 命令：`python -B -m unittest -v`；本轮（第三轮收尾）实测结果：`Ran 14 tests`（用时 1.476s），**14 项 OK、0 skipped、退出码 0**（在原 13 项基础上新增 `test_selection_kclb_tree_filter_querydmb_and_graduate_isolation`：覆盖按 `fdm` 递归后代 `p_kclb` 过滤含非前缀 `dm=14`、官方 `/component/queryDmb` 返回 37 项本科字典、研究生 `p_pylx=2` 选课池/候选课/类别与本科隔离及研究生提交已选闭环；Mock 研究生数据只含虚构模拟课程，凭据只用 `mock-` 合成 Cookie）。
  - MockJW 仓库为本地 commit（含本轮 `kclb` 字段、研究生池/候选隔离、`queryDmb` 37 项接口与上述用例的提交 SHA 见交付汇报，未 push 任何远程）。
- **Android 编译与全量未过滤 JVM 单测**（JDK 21；在 `appVersionCodeValue` 默认 `2027010103`、门禁下限 `<= 2027010102`、`versionName` 保持 `3.4.0-beta.0` 已生效的最终版本上执行）：
  - 命令：`gradlew.bat assembleDebug assembleDebugAndroidTest testDebugUnitTest :component:testDebugUnitTest :hitauser:testDebugUnitTest :style:testDebugUnitTest :timetable-core:test :timetable-core:jar --continue --console=plain --max-workers=4`；结果：`BUILD SUCCESSFUL`，Gradle 退出码 **0**。
  - 各模块 JUnit XML 统计（`tests / failures / errors / skipped`）：
    - `app`：**1846 / 0 / 0 / 1**（本轮新增研究生 52 项字典与跨身份代码隔离测试后全量重跑，0 失败 0 错误；唯一跳过为仓库预存的 `HoaMultiProjectCompatibilityTest#all indexed multi project repositories support structured preview ops`，其源码 `assumeTrue(System.getenv("HOA_INTEGRATION_TEST") == "1")` 要求显式环境变量连接已部署服务，CI 默认同样跳过）。
    - `component`：**7 / 0 / 0 / 0**；`hitauser`：**4 / 0 / 0 / 0**；`timetable-core`：**57 / 0 / 0 / 0**；`style`：无 JVM 测试源，Gradle 任务为 **`NO-SOURCE`**（不计通过数）。
  - 本轮重点 JVM 测试类（均 0 failure、0 error、0 skipped）：`ShenzhenEvaluationCourseListRegressionTest`（5 项：`LoopbackHttpServer` 解密真实请求断言 `StatusNew` 来源分组正确、期末 6 门已评课全拉回且绝不调用 Header 伪造兜底、过程性 `StatusNew=2` 返回 6 门历史课、空列表如实返回、双接口失败抛异常、`isExpired` 不覆盖已提交/已忽略状态）与 `ShenzhenSelectionFiltersAndCategoryTest`（6 项：按官方真实 `fdm` 树精确核实 37 项结构为 19 一级 + 10 二级 + 8 三级且 `14/15/16/17` 归属 `04` 二级、层级/面包屑/祖先链展开可见性/搜索、`p_kclb`/`p_sfhlctkc`/`p_sfhllrlkc` 精确值、提交上下文开关覆盖、研究生 52 项一级字典及本科/研究生类别码跨身份互斥校验）。原有选课窗口/限流/执行器与评教加解密测试全部保持通过。
- **专用 API 35 模拟器仪器与端到端测试**（AVD `hita_ci_agent06`，API 35 `google_apis` `x86_64`、4G RAM、`swiftshader_indirect`、关闭窗口/过渡/动画时长、独立端口 5560 序列号 `emulator-5560`、`-wipe-data` 干净镜像；各阶段串行 `--no-parallel`，全程只用该专用模拟器）：
  1. **默认非性能 App 仪器测试（最终 `versionCode=2027010103` 完整重跑单轮全绿）**（不传 `mockJw`，`notClass` 排除源码实查的 4 个 `cn.limpu.hita.perf` 类 `AnalyticsConsentStateTest`、`AnalyticsMainThreadIoTest`、`BackgroundScheduleUniquenessTest`、`StartupLatencyPerfTest`）：JUnit XML `<testcase>` 共 **1415** 条，其中 **1272 条实际执行通过、0 失败、0 错误**、**143 条条件跳过**（逐类核对 100% 为显式条件开关：MockJW 9 个类 **138** 条——这 138 条在下方第 2 项 MockJW 专项中已全部实跑通过、`hitaReadOnlyShenzhen` 未开启的 `ShenzhenReadOnlyDeviceTest` **4** 条、`benbuPublicEntry` 未开启的 `BenbuWebEntryInstrumentedTest` **1** 条）、性能类 **0** 条，**Gradle 退出码 0**。过程如实记录：首轮同版本默认全量（1414 条）曾有 2 个未改动业务逻辑的触摸/弹窗手势敏感用例失败（`TimetableComponentInstrumentedTest#settingsSheetScrollsItsContentBeforeCollapsing` 拖回顶部等待标题超时、`CampusContactsAndMoreGateE2eTest#contactsHotline...` 找不到拨打按钮），整类复跑证明前者为全量偶发（10/10 全过）；后者抓屏+logcat 定位出双重根因——ModalBottomSheet 打开时作为活动窗口遮挡底层主列表、且 `dismissBottomSheet` 首行在文本重组瞬间静默 `return` 漏关弹窗，连按 Back 又会误关底层 `CampusContactsActivity`，另有 `callDesc` 硬编码 `"校园网"` 而代码按钮描述用 `hotline.title`（本例二者恰好相等）。现将热线拨打与名片/部门导航拆成两个独立 `@Test` 生命周期用例（**原有全部断言点零删减**，热线弹窗测完直接由 `ActivityScenario` 销毁不再手动关全屏弹窗，`callDesc` 改用 `hotline.title`），修复后该类 **5/5 通过**并完整重跑上方单轮全绿。
  2. **MockJW 联调与选课 E2E 专项（最终 `versionCode=2027010103` 构建上实测）**（本机 `python -B server.py --port 18765` + `adb reverse tcp:18765 tcp:18765`，`class` 指定全部 9 个 MockJW runner 类、`mockJw=true`）：Gradle 与 XML 核验退出码均为 **0**；JUnit XML 汇总 **`tests=138, failures=0, errors=0, skipped=0`**。既有 8 个课表同步 runner 合计 **131/131 全过 0 跳过**；`ShenzhenCourseSelectionMockJwE2eTest` **7/7 全过 0 跳过**（原有 4 项选课快捷提交/先修拒绝+503 不重发/未开放仅浏览/两冲突课批量核对同步全过；三组新增/更新断言：① 更新后的 `ignoreSwitchesAndMultiLevelCategoryPropagateToServerQueryFormAndCompactUiRenders`——全界面只有学期旁 1 个「课程类别」入口、选课池胶囊存在、「忽略冲突/忽略零余量/智能推荐/选课预览」4 按钮同一行且左边界严格递增、37 项完整树含「创新与实践类」「心理类」可展开找到、选「美育类」后服务端收到 `p_kclb="040101"` 且列表过滤到 `共 1 条`；② `coursePlanPreviewNeverImportsTimetableAndPurgesLegacyPreviewRows`——种入 `COURSE_PLAN:` 假残留课表后进选课页被自动清除、加入预览并打开预览页后无三个导入时间表按钮且库中无 `COURSE_PLAN:` / `选课预览 ·` 表；③ `shenzhenGraduateLoginUsesGraduatePoolsCoursesCategoryDictAndCanSubmitViaMockJw`——研究生登录自动切到研究生选课池显示研究生模拟课且无本科 CS301、类别框只含研究生类别（无本科「美育类」「文理通识」）、快捷提交研究生课到 MockJW 已选闭环成功）。
  3. **其余三模块设备测试（最终 `versionCode=2027010103` 构建上实测）**（`:component:connectedDebugAndroidTest :hitauser:connectedDebugAndroidTest :style:connectedDebugAndroidTest`）：`component` **7/7**、`hitauser` **11/11**、`style` **8/8**，全部 `failures=0, errors=0, skipped=0`，Gradle 退出码 **0**。
- **仓库与 CI 静态检查（原始退出码与分类如实记录）**：
  - `python scripts/test_android_resources.py`：退出码 **0**（5 项 OK）。
  - `python scripts/check_android_resources.py`：退出码 **0**（提交后索引实测 `Verified 1943 tracked files`）。
  - `python scripts/check_repository.py --base-ref origin/beta`：退出码 **0**（源码构件、本地 Markdown 链接、`docs/README.md` 文档索引与分层依赖检查全部通过）；`scripts/layer_allowlist.txt` 相对 `origin/beta` **零差异**（无新增/替换例外）；根 `README.md`、`network_security_config.xml`、`analytics-catalog-v2.json` 无本次未提交改动。
  - `python scripts/test_check_repository.py`（本轮重跑）：原始退出码 **1**，`Ran 28 tests`，28 项中 **27 项通过、1 项 ERROR**——唯一失败 `test_external_symlink_source_is_rejected_without_reading_its_content` 报 `OSError: [WinError 1314] 客户端没有所需的特权`（`Path.symlink_to` 创建符号链接），是本机 Windows 未开启开发者模式/管理员 symlink 特权导致的**环境失败**，其余 27 项全部通过；不记为全部通过，留待 Linux CI 环境复核该项（符合经验库 #22 的环境限制记录规则）。
- **真实账号只读联调（PC 真实浏览器与教务会话，非模拟器/非真机 App 自动化，无任何业务写入）**：
  - 已通过 CAS 密码 + 手机短信二次认证登录 `https://jw.hitsz.edu.cn`（`/user/me` 200，会话 Cookie 保存于仓库外 `D:\tmp\hita-live-session\` 并在任务期间保活，凭据/验证码/Cookie 均未落仓库或记忆）；未调用 `addGouwuche` 对真实账号提交选课或退课。
  - 只读核实：选课列表 `xkgzszList` 池名称与 `ksrq/jsrq/dqsj/ktxkkssj/ktxkjssj` 字段、`queryKxrw` 的 `xsxkPage.xkgzszOne` 完整上下文、`jg=-1`「查询请求频率过高」限流与短间隔连续快发请求触发实测；`2026-2027-2`（2027 春季）选课窗口为 **2027-01-04 13:00:00 – 2027-01-06 16:00:00**（只读查询时未开放，官方行内「选课」按钮禁用而候选可浏览）。
  - 评教站点只读实测：CAS `CASTGC` 无感 SSO 成功进入 `https://hitsz.mycospxk.com/index.html?v=4.10.0`（4.10.0 前端）；解密官方前端发出的加密请求包确认 `RequestParams` 中 `EvaType` 传字符串代码、`EvaCode` 传数值、`StatusNew` 表示所属分组（进行中分组传 1、已结束分组传 2），并用相同 AES 加密以官方 Token 做 4 组只读差分请求实测验证：期末 `StatusNew=1` 时 `HadAnswerAsync` 返回全部 **6** 门已评课程（`Status=2`）、`DetailAsync` 返回 0 门；过程性 `StatusNew=2` 时 `DetailAsync` 返回 **6** 门历史未评课（`Status=0, taskStatus=3`）、`HadAnswerAsync` 返回 0 门。全程未提交/暂存/忽略任何真实评价。另在全新无 Cookie 浏览器上下文实测裸访问 `/index.html?v=4.9.0` 7 秒后停在内嵌登录壳，印证内嵌无会话 WebView 卡死原因。
  - 选课忽略开关与类别字典来自官方选课页 Vue 组件实例与 v-model 绑定实测：`p_sfhlctkc` / `p_sfhllrlkc` 的 `i-switch` `trueValue="1"`、`falseValue="0"`；`p_kclb` 绑定 `inco-i-dmb` 字典组件（码表 `bm=T_KCK_DM_KCLBB`，`dm`/`mc`/`fdm` 字段），展开下拉提取类别项并经官方码表接口 `POST /component/queryDmb`（只读查询，使用页面内 `$root.$encrypt` 实调）**完整提取全部码表记录**后按真实父代码 `fdm` 建树去重核实：**37 项本科启用类别**（`sfky='1' and pylb='1'`，19 个一级 + 10 个二级 + 8 个三级；全表子分类只挂在 `04 文理通识` 下，其 10 个二级为 `0401,0402,0403,0404,0405,0406,14,15,16,17`，8 个三级挂在 `0401/0403/16/17` 四个二级下，更正了上一轮把 `14/15/16/17` 误当一级的偏差）、**52 项研究生启用类别**（`sfky='1' and pylb='2'`，全部为一级）以及 14 个 `sfky!='1'` 的停用/隐藏分类（不纳入）。收录范围（仅 37 项本科启用类，剔除 14 个停用项）与界面布局（唯一课程类别框放学期旁）均已通过交互确认单征得用户明确批准。同时只读核实 `/user/me` 返回 `pylx`（本科 `"1"`，研究生 `"2"`）与 `p_pylx` 查询分流参数。`p_kclb` 服务端按后代集合过滤的真实效果由完善后的 MockJW（按 `fdm` 递归收集后代 `dm`）与 App E2E 联调验证通过，真实窗口开放后的线上表现列入真机验证清单复核；凭据、验证码、Cookie 均未写入仓库或记忆。
- **未覆盖范围（详情见交付聊天汇报中的待真机验证清单）**：真机安装本地诊断包后的实际页面交互与覆盖安装体验、App 内校园卡/图书馆真实网页账号提取、App 内评教 WebView 登录态与真实提交流程（需等下一轮开放评教任务或用可提交账号）、选课窗口实际开放（2027-01-04 13:00 起）后的真实提交与核对、以及 Windows symlink 特权受限的 Python 测试用例在 Linux 环境下的表现。
