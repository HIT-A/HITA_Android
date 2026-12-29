# 深圳成绩查询与学期区间

本文说明深圳校区（含本科本研 API 通道与网页会话回退）成绩查询、可选汇总、错误状态区分、缓存写回和多学期合并的现行规则（基线 `3.3.6-beta.9`）。
通用教务缓存展示原则（进页面先渲染缓存、失败保留并提示数据时间）见 [README_DEV.md](../README_DEV.md)「教务登录与外部待办」；登录会话与本部/威海入口见 [登录态持久化](login-session-persistence.md)。

## 代码入口与数据流

- **本研与网页成绩数据源**：`ShenzhenAcademicWebSource`（`app/src/main/java/cn/limpu/hita/data/source/web/eas/ShenzhenAcademicWebSource.kt`），负责 `POST /app/cjgl/xscjList`、累计汇总 `SHENZHEN_CUMULATIVE_SCORE_PATH`（`/app/cjgl/xfj`）、网页 `/cjgl/grcjcx/grcjcx` / `/qzcjcx` 与 `/cjgl/grcjcx/getgpa` 请求及响应校验。
- **状态与重试策略**：`ScoreQueryStatePolicy`（`data/source/web/eas/ScoreQueryStatePolicy.kt`）处理网页会话过期的 `stateRetried` 标记；`EASShenzhenRepository`（`data/repository/EASShenzhenRepository.kt`）协调学期列表、区间查询、结果合并与 `endsWithoutData` 判断。
- **学期选择与提示 UI**：`ScoreInquiryViewModel`（`ui/eas/score/ScoreInquiryViewModel.kt`，如 `selectRangeEndpoint(term, isStart)`）和 `ScoreInquiryActivity`（`ui/eas/score/ScoreInquiryActivity.kt`，含 `score_terms_stale`、`score_api_denied_web_expired` 提示）。
- **本机缓存**：Room 表 `score_detail_cache`（实体 `data/model/eas/ScoreCacheEntity.kt`，DAO `data/source/dao/ScoreCacheDao.kt`），按 `ownerKey`（账号维度）隔离缓存，不是普通偏好文件。数据流为：选择起止学期 → 学期过滤排序 → 逐学期串行查询（本研 API 或回退网页）→ 可选补查汇总 → 合并 → 仅成功且非缓存的结果写回 `score_detail_cache` → UI 渲染。

## 现行规则与行为

### 主通道与回退

深圳「本研」API 通道成绩列表走 `POST /app/cjgl/xscjList`（本科/研究生由 `token.getStudentType()` 选定唯一角色，请求体带 `xn`、`xq`、`qzqmFlag` 等）。主 API 认证过期直接返回 `NOT_LOGGED_IN`；HTTP 403（含 HTTP 200 但 `code == 403`）且已有网页会话时回退网页接口 `/cjgl/grcjcx/grcjcx`（`RESIT` 走 `/qzcjcx`，带 `pylx`、`pageSize=1000` 与 `RoleCode`、Referer，走网页 Cookie 不带 bearer），响应在 `content.list`。

### 可选汇总不污染主成绩

本研成绩列表成功后，累计汇总 `/app/cjgl/xfj` 和网页学期 GPA `/cjgl/grcjcx/getgpa` 都是可选补查：

- `/app/cjgl/xfj` 返回 401 时直接原样返回响应，不触发 API 静默续登、不置 `token.shenzhenApiRejected`（因此后续学期仍走 API）。
- 网页 `/getgpa` 会话过期只不更新学期 GPA，保留已发出的成绩与累计汇总。
- 只有成绩列表本身来自网页、后续 `/getgpa` 过期时才调用 `ScoreQueryStatePolicy.sessionExpired` 置 `stateRetried = NOT_LOGGED_IN`（`state` 仍为 `SUCCESS`，保留列表和汇总并附「深圳 Web 会话已失效」）。
- 学期列表刷新失败但本研成绩新鲜成功时，单独提示 `score_terms_stale`（「成绩已更新，学期列表暂用缓存，请重试刷新学期列表。」），不弹重新登录横幅。

### 响应结构与逐行校验

（由提交 `4206975b` 引入并叠加 `1d389376` 收紧）

- **本研 API**：须 HTTP 200、含 `code` 时 `code` 为 `200`、含 `success` 时为真、`content` 为 JSON 数组，且每行 `kcdm` 或 `kcmc` 至少一个非空（排除字符串 `"null"`）。
- **网页解析**：要求 `code`（若有）为整数 `0` 或 `200`（其他业务码抛出带 `msg`/`message` 的错误）、`success`（若有）为 `"true"`（忽略大小写）、`content` 为含 `list` 数组的对象且每行 `kcdm`/`kcmc` 至少一个非空。
- 维护页或错误包里的空壳/坏行一律判 `FETCH_FAILED`，绝不覆盖 `score_detail_cache`；显式合法的空数组 `[]` 才是有效空成绩，允许更新/清空缓存。

### 区分两种登录/受限状态

- **纯网页会话过期**（非本研 403 回退或纯网页通道过期）：返回 `NOT_LOGGED_IN` +「深圳 Web 会话已失效」，界面提示重新登录并保留原缓存成绩与时间。
- **本研 403 受限（`apiDenied = true`）回退网页且网页也过期**：返回 `state = NOT_AVAILABLE` + `ShenzhenImportApi.DENIED`（合并区间或经缓存映射时体现为 `stateRetried = NOT_AVAILABLE`）。它**不置 `shenzhenApiRejected`**、不标主会话过期，后续本研接口恢复后仍直接走 API；页面顶部走普通警告/重试横幅而非「重新登录」横幅，文案为 `score_api_denied_web_expired`（「本研拒绝了成绩请求（403），深圳网页会话也已过期。请重新网页登录或稍后重试。」）加当前缓存时间说明。无网页会话时本研 403 直接返回 `FETCH_FAILED` + `DENIED`。

### 学期区间与合并

- **可选学期过滤与排序**：先按校区/培养类型过滤（威海研究生与本科规则不同），按 `(yearCode, termCode)` 去重，学年降序、同学年内按夏(`3`) → 春(`2`) → 寒(`4`) → 秋(`1`) 排序。
- **起止闭区间选择**：起止学期取闭区间（含两端，按从新到旧顺序串行查询）；选起始学期保留当前终止学期、选终止保留当前起始；若选成倒置区间则 `.ifEmpty { listOf(chosen) }` 退化为只查刚选的单学期，不交换两端；手动选单学期也切为单学期，切换账号/校区/培养类型清空已保存的学期选择。
- **多学期合并**：任一学期最终非 `SUCCESS` 或无数据立即发出失败，不展示残缺合并列表；全部成功时对 `termName` 匹配 `20\d{2}.*[秋冬寒春夏]` 或 `20\d{2}-20\d{2}-?[1-4]` 的记录按完整 Gson JSON 跨学期去重，汇总只保留首个 `CUMULATIVE`（网页 `SELECTED_TERM` 学期 GPA 不作跨学期累计汇总），展示缓存时 `cachedAtMillis` 取最旧缓存学期；重登标记 `NOT_LOGGED_IN` 优先于 `NOT_AVAILABLE`。

## 影响与边界

- **不污染 API 会话标记**：可选补查 `/app/cjgl/xfj` 401 和回退场景的 `NOT_AVAILABLE` 都不会置 `shenzhenApiRejected`，避免一次 403 就把后续学期全部逼回网页通道；但纯网页成绩列表后的 `/getgpa` 过期会置 `stateRetried = NOT_LOGGED_IN` 提示重登。
- **缓存安全**：`score_detail_cache` 按账号隔离；只有远端查询 `SUCCESS` 且非缓存、非刷新失败的完整结果才写回。维护页 HTML、空壳对象、缺 `kcdm`/`kcmc` 的坏行一律不覆盖旧缓存；只有合法空数组 `[]` 能清空缓存。合并区间时任一子学期失败不产出部分合并结果。
- **账号切换**：切换账号、校区或培养类型会清空已保存的学期起止选择，防止跨账号误用上一人的区间。

## 验证方式与未覆盖项

- **已定义测试入口**（本次拆文档未重跑，实际通过数须以 JUnit XML 为准）：
  - JVM 单测：`ScoreTermSelectionTest`（`app/src/test/java/cn/limpu/hita/ui/eas/score/ScoreTermSelectionTest.kt`）、`ScoreQueryStatePolicyTest`（`app/src/test/java/cn/limpu/hita/data/source/web/eas/ScoreQueryStatePolicyTest.kt`），覆盖排序、起止区间、状态保留和缓存不改写规则。
  - 设备契约测试：`ShenzhenAcademicScoreContractTest`（`app/src/androidTest/java/cn/limpu/hita/data/source/web/eas/ShenzhenAcademicScoreContractTest.kt`），覆盖信封逐行拒绝与解析契约。
  - 常规全量入口：`./gradlew testDebugUnitTest`；定向可跑 `./gradlew :app:testDebugUnitTest --tests '*ScoreTermSelectionTest' --tests '*ScoreQueryStatePolicyTest'`。
- **未覆盖 / 需真机验证**：真实深圳账号同时触发本研 403 与网页 GPA 过期的端到端组合、真实维护页返回内容下的提示展示，仍需真机登录验证。
