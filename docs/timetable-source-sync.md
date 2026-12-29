# 教务课表同步、变更确认与账号归属

本文说明当前 `beta`（`3.3.6-beta.9`）教务课表从拉取、比对、确认到落库与提醒重排的现行规则。
显示目标与组合课表见[课表显示目标与课表管理](timetable-display-management.md)，网页 Cookie 与登录入口见[登录态持久化](login-session-persistence.md)，MockJW 联调命令见 [Android 开发指南](../README_DEV.md)。

## 代码入口

| 文件 | 职责 |
| --- | --- |
| `data/repository/EASTimetableImportRepository.kt` | 手动 `REPLACE`、自动 `MERGE` 与手动检查三条链路；准备作息、比对、待确认写入与自动考试尾部事务 |
| `data/repository/SourceTimetableDiff.kt`、`SourceTimetableStore.kt` | 源对源差异、本地课次映射、保留对照 `retained`、基线 `accepted` 推进与旧提醒离线重算 `recheckPending` |
| `data/repository/CourseChangeConfirm.kt` | 行指纹、`canAdopt`、本地重叠/重复检查 `applyRows` |
| `data/repository/TimetableChangeStore.kt` | 按 `(ownerKey, timetableId)` 隔离的 `pendingUpdates` / `heldBatch`、`syncSources` 同步归属选择与 `permitsSource` |
| `data/repository/TimetableChangeRecovery.kt` | 外层 Room 事务与 `timetable_change_outbox` 文件状态暂存/重放 |
| `data/repository/TimetableSourceApplier.kt` | 已确认课次写入、保留/旧提醒处理、版本与快照写入的归属复核、提交后触发提醒重排 |
| `data/source/preference/TeachingOwner.kt` | 教务课表归属键 `teachingKey`、不完整身份临时键 `unverified:`、同会话身份补齐与旧键恢复条件 |
| `ui/main/timetable/TimetableChangeReview.kt`、`SourceOccurrenceChangesDialog.kt` | 按课程分组、连续周合并与逐次展开、双栏对照、选择与计数 |
| `data/work/CourseReminderScheduler.kt`、`CourseReminderWorker.kt`、`ReminderRuleSet.kt` | 调课提交后的立即唤醒、按新触发时刻去重与自调度链 |

## 三条链路与展示入口

### 手动覆盖导入（`REPLACE`）

- 先过账号归属检查（见下文「账号归属与考试写入」），在 `TimetableChangeRecovery` 外层事务内删除本表 `source = EAS_IMPORT` 且 `type = CLASS` 的课程行，**不删除考试、手动日程或个人副本**，保留课表名称 `name` 与组合归属 `groupId`。
- 写入新的开学日期、作息（含本科 12 节规则）和结束时间，写入当前账号的 `SourceTimetableState(accepted, observed)`。
- 同事务调用 `discardReplacedSource(owner, tableId)`，只清理**本表且属于当前账号**的待确认 `pendingUpdates` 与整批挂起 `heldBatch`，已展示指纹随交集回收；不清除其他账号在该表上的基线、版本或待确认记录。
- 课程写入与文件状态经 outbox 保证崩溃后可恢复；事务失败整体回滚。覆盖导入清理的是「待确认提醒」，不是系统通知本身。

### 自动刷新（`MERGE` 且无 `TimetableCheck`）

- **已有非空表不会把调课、换教室或加课直接写进本地课程**：`plan.adopt` 只在「新表且本地无课」时自动填入全部课程；用户手动清空过的旧表也不会被自动重灌。
- 自动刷新保存源端基线状态并覆盖本表本账号的 `pendingUpdates`，不改写另一账号的待确认项。
- 源端教师或教室出现「有 → 无」抖动时，`inheritBlankLocalFields` 沿用本地/已观测值，既不制造空字段变更提示，也不会在采纳其他改动时清空原有教师/教室。
- 当源端与本地匹配率 `< 0.5`（`LOW_OVERLAP_RATIO`）且存在未追踪缺失时，进入整批挂起 `heldBatch`（同一张表同一时间只保留当前账号的一个批次）。手动检查若遇到其他表或其他账号已有挂起批次，返回 `OTHER_BATCH`。

### 首页手动「检查课表更新」（`MERGE` + `TimetableCheck`）

- 只作用于当前显示目标内的已有教务课表（拒绝新表），强制要求 `token.isLogin()`、会话有效且 `token.hasTeachingIdentity()`。
- **只比对课程并写源基线与待确认项，不写本地课程事件，也不同步考试**，也不因此延后下一次含考试的自动同步。
- 结果类型 `TimetableCheckResult` 包括 `NO_PENDING`、`PENDING`、`OBSERVING`（缺课观察中）、`BASELINE_CREATED`（首次记录基线）、`OWNER_MISMATCH` / `OWNER_CONFLICT` / `OWNER_MISSING` / `OWNER_CHANGED`（归属问题）、`IDENTITY_INCOMPLETE`（身份不完整）等，界面显示为「手动刷新 HH:mm:ss · …」。

### 弹窗与重新打开入口

- 有新 `promptKeys` 且课表页处于 `RESUMED`、无批量编辑会话时自动弹出一次；同一批未处理完的指纹不会因部分提交而自动重弹。
- 关闭弹窗后，可通过底部常驻胶囊（`发现课表变更：…` 或 `课表源待确认 · N 项`）或「课表版本 → 查看教务变更」重新打开。
- `TimetableChangeState.forDisplay` 只保留 `ownerKey` 等于当前 `TeachingOwner`、表在当前显示目标内且 `syncOwners` 未改归他人的记录，并强制清空旧版 `decisions` 与 `info`；底栏胶囊和弹窗因此使用同一组可见记录。

## 源基线、差异粒度与减少观察

- 基线按 `(ownerKey, timetableId)` 存在 `timetable_source_baseline`，`SourceTimetableState` 包含：
  - `accepted`：已确认或已推进的**教务**课次集合（不等于本地当前课表）；
  - `observed`：最近一次拉到的教务课次；
  - `missing`：未决减少课次的 `firstSeen` / `lastSeen` / `observations`；
  - `courseKeys`：`subjectId → courseKey` 稳定映射；
  - `retained`：用户保留原安排时「上次教务课次 `source` ↔ 本地实际保留课次 `local`」的对照（`null` 表示升级前旧 JSON）。
- 源基线独立于课表版本裁剪，不受「保留最近 5 个教务版本（含当前）」上限影响。
- 差异检测是**源对源**（`state.accepted` 对 `incoming`），本地手改不参与源差异生成，只在 `compareWithLocal` 映射为本地操作时介入：
  - `courseKey` 优先取学期内唯一的 `code:<课程号>`，否则取 `subject:<subjectId>`；后续补齐课程号时沿用旧 key。
  - `alignMetadata` 先抵消完全一致项，再抵消空白规范化、节次或周次补齐等派生差异（仅派生字段补齐时不重写本地）。
  - 课次配对先按内容多重集合消耗（保留重复课次数量），再按同课程唯一相同起止时间、同周同课程同时长同教师唯一配对，不按「最近时间」硬凑增删。
- 课次差异类型为 `LESSON_MOVED`（调课）、`LESSON_ADDED`（新增）、`LESSON_REMOVED`（减少）、`LESSON_DETAILS`（资料/教室/教师等详情），按课程聚合为 `PendingCourseUpdate`。
- **减少课次核验门槛**：同一减少候选须观察次数 `observations >= 3`（`DECISION_OBSERVATIONS`，相同时间戳重复检查不递增）且距 `firstSeen` 满 48 小时（`DECISION_WINDOW_MILLIS`）才进入 `updates`；观察期间同时压制同钟点的新增行，避免无法唯一配对时误加。

## 分组双栏确认与操作语义

存在课次变更行时走 `SourceOccurrenceChangesDialog`（若有 `heldBatch` 同时嵌在顶部，按钮为「采用课表源数据」/「保留当前课表」）；只剩非课次旧行时才回退旧勾选弹窗。

- **按课程分组**：每张课程卡显示课程名、受保护项数量与状态（`待确认 N 项` / `已接受 N 项` / `已保留 N 项` / `M/N 已选`）。
- **连续周合并**：只有非冲突、非曾保留的普通项，且 `kind` 相同、前后周次严格相差 1 周（时间戳精确相差 7 天）、其余字段一致时才合并为一张卡（`第 x–y 周`）。点击「逐次选择」可展开为逐日明细行，单独处理。
- **始终单列的项**：冲突项与 `previouslyKept`（曾保留过）项永不并入连续周合并卡；选择键混入 `isIndividual`，因此课次在普通与冲突状态间变化时旧批量选择不会误复活。
- **双栏对照**：默认左列「原安排」、右列「新安排」；当行是冲突项、非曾保留且有旧值时，左列标题改为**「上次教务」**（因为左侧是教务上次记录，不是用户本地当前安排）。新值非空且不同则高亮，空侧显示 `—`。
- **每行三态选择**：左「保留」、中「稍后」、右「接受」；「稍后」清除该组选择，不进入提交集合。保留按钮文案按类型为「保留本地」/「保留原安排」/「不添加」，接受侧为「接受调课」/「添加课次」/「移除课次」。
- **两类保护标记不要混淆**：
  - `canAdopt = !unmatchedLocal && !blockedTarget`：`false` 时**接受按钮直接禁用**，只能保留本地或稍后。对应提示「本地这门课已占用新时段…」或「原课次已编辑或删除…」。
  - `CourseChanges.conflicts(row)`（`!canAdopt || localConflict`）：表示受保护/冲突项，**批量接受会跳过**，但只要 `canAdopt` 仍为真就允许用户核对后单独接受。
  - 其余曾保留项提示「你曾保留原安排，教务又有调整，请重新确认」；若本地保留课次已在教务课表中，提示「你保留的课次已在教务课表中。请核对其余安排。」
- **批量与整课操作**：普通项支持「全部接受」/「全部保留」；有多门课且单课有多组时也提供「本课接受 / 本课保留」（均只作用于普通项）。「全部保留」在遇到受保护项时需二次确认（`全部保留本地安排？`），确认后连冲突项和曾保留项一起设为保留；另有「清空选择」。未提交选择未选择任何项时底部「确认应用 N 项变更」禁用。
- **部分提交与关闭**：提交只处理明确选择的接受/保留行，「稍后」和未选行留在 `pendingUpdates` 中；确认应用后弹窗关闭。点关闭或取消会清空本次未提交选择，但不删除待确认数据。

## 保留重匹配、分次采纳与旧提醒升级

- **保留写入 `retained`，不写永久忽略指纹**：课次行的「保留」记录 `RetainedLesson`，其中 `sourceBeforeLesson` 用于推进教务源基线 `accepted`，展示与本地匹配则使用用户实际保留的本地课次 `local`。只有旧版非课次或无归属旧行才写 `ignoredFingerprints`（登出/换号时清空）。
- **保留后教务撤回或再变**：
  - 教务改回本地已保留的安排（`sameArrangement` 且唯一）时直接对齐基线结清，不提示也不重写本地课程。
  - 教务又改成第三种安排时，按本地当前实际保留值重新比对；再次提出原调课时也能正常重新采纳。
- **分次采纳基于事务内最新本地状态**：`applyPendingGroup` 在 Room 事务内重读 `currentLessons` 构造本地快照，因此一门新课分两次接受（中途不刷新）能保留第一次已写入的课次。
- **最小写入与防重复**：
  - 课次替换保留原 `event.id`、`createdAt` 和 `hidden`，只删被替换原课并插入目标课次；未选中的同科其他课次不动；已存在的 `TermSubject` 不重写名称、课程号或颜色。
  - 源 `resolve` 只把已处理（接受 + 保留）的课次推进 `accepted` 并结清对应 `missing`，未处理的 `LESSON_REMOVED` 加回限制避免部分采纳时被截断。
  - `applyRows` 先消耗所有选中行的原课次再放入目标（刚新增的课不能冒充下一行的原课），并按 `introducesOverlap` 约束同科课次与同起止时间数量。提交前校验原课唯一且未隐藏、保留链接存在，失败抛错使事务整体回滚、待确认保留。
  - 本地已经与教务新内容在数量和规范化内容上完全一致时，直接对齐源基线且不提示。
- **升级前的旧提醒二次确认**：`retained == null` 的旧基线才用 `ignoredFingerprints` 经 `restoreRetained` 反推保留链接；`localConflict == null` 的旧行回退整门课 `localChanged`。
  - 提交涉及保留/旧忽略记录的提醒前，先执行 `SourceTimetableStore.recheckPending` **纯离线**按当前本地课次（含隐藏课）重新比对，不访问网络、不增加缺课观察次数。
  - 若重算后提醒内容变化或已撤回，**第一次点击只更新 `pendingUpdates` 并返回，绝不写课**；弹窗关闭后用户需对更新后的提醒再次确认。旧弹窗的选择不能授权另一组调整。

## 个人课表编辑与版本/隐藏保护

教务课次指 `CLASS + EAS_IMPORT`（`EventItem.isTeachingCourse()`）。手动课、个人日程、考试、ICS/分享导入不参与教务源基线比对。

- **教务资料只读**：
  - 普通编辑接口拒绝修改教务原行（个人日程也不得共用教务 `subjectId`）。
  - 课次详情单次修改（`ReplaceTeachingOccurrence`）先校验原课字段与打开时一致，再新建 `TYPE.OTHER` / `SOURCE_MANUAL` / 独立 `subjectId` 的个人副本，并把原教务课软隐藏（`hidden = 1`）。
  - 「复制为个人日程」（`CopyAsPersonal`）新建个人副本但**不隐藏原教务课**。
  - 删除教务课只做软隐藏并记录到 `teaching_visibility`，不物理删除；版本恢复时通过 `TeachingVisibilityStore` 保留隐藏状态。
  - 旧版共用教务 `subjectId` 的个人行由 `protectPersonalSubjects` / `detachLegacyPersonalSubjects` 拆到 `personal:` 前缀的独立科目，避免整课替换或跨账号操作误伤个人课。
- **手改课在确认时的保护**：原课名称、教室、教师或钟点被改、被隐藏或已删除，导致 `compareWithLocal` 找不到唯一可见原课时标为 `unmatchedLocal`（禁止接受）；目标时段被本地同科课次占用达到目标数量时标为 `blockedTarget`（禁止接受）。其余重叠歧义或曾保留回归标为 `localConflict`（批量跳过、单独核对）。
- **版本恢复边界**：只还原教务课程、开学日期与作息，保留现有配色、隐藏状态与个人日程，不覆盖本地课表名称和 `groupId`。

## 账号归属与考试写入

`TeachingOwner` **只协调教务课表归属**；API/Web 查询会话、课程关注和选课草稿继续使用各自原有的身份机制。

### 归属键与统一门禁 `permitsSource`

- 正式归属键 `teachingKey` 为 `SHA-256(campus::stuId::username::recordId)` 的前 12 字节 hex（`recordId` 默认取 `token.id`）。
- 基线表按 owner 区分（`sourceOwners` = 有导入基线的 owner 集合），历史版本也可按 owner 存在多份；`removalOwners` = 基线 owner ∪ 非 `local` 版本记录 owner。
- `TimetableChangeStore.permitsSource` 规则：
  - `owner` 为空一律拒绝；有导入基线（`sources` 非空）时，`owner` 必须是登出键 `signedOutTeachingKey` 和 `unverified:` 以外的有效归属且属于 `sourceOwners`（**仅有历史版本或 `INITIAL` 记录不授予同步/接管资格**）。
  - 有导入基线且 `selected`（`syncSources[table]` 记录的 `SyncSource(owner, history)`）为空时，要求 `removalOwners` 只有 `owner` 一个；`selected` 非空时，要求 `selected.owner == owner` 且 `selected.history == removalOwners.toSet()`——**来源集合一旦增减，旧选择自动失效**。
  - 无导入基线（只有旧版本记录）时，仅本地操作可传 `allowUnbound = true`，且要求 `selected == null` 且所有 `removalOwners` 都等于当前 `owner`（避免另一账号打开历史时写入第二份 `INITIAL`）。
- 本地写课表（`TimetableRepository.requireWritableTable`）、查看/恢复历史版本（`TimetableVersionStore.ownsHistory`）、旧文件快照恢复（`TimetableSnapshotStore`）、采纳待确认项与处理整批挂起（`TimetableSourceApplier`）均执行同一归属校验；`ownsHistory` 不满足时 `list()` 返回空列表且不会写入 `INITIAL`。

### 多归属表如何选定同步来源

- 手动检查遇到多归属或来源冲突返回 `OWNER_CONFLICT`（提示核对原教务账号，确认可以覆盖后重新导入本学期课表），不走普通检查；自动刷新在多归属未确认时不擅自选边。
- **手动覆盖导入（`REPLACE`）是确认同步来源的入口**，但仍受约束：
  - 多归属中当前账号必须已经持有本表的导入基线（或满足下文明确确认恢复条件），才能在 `REPLACE` 时通过 `confirmSource(table, current, owners)` 确认当前整组来源；`confirmSource` 禁止把已关联其他账号的 `selected.owner` 静默改成别人。
  - 若 `selected.owner` 已是当前账号但 `history` 变化，只有 `replace = true` 才更新 `history`。
  - 只有另一账号的历史版本记录、当前账号没有导入基线时，即使手动 `REPLACE` 也拒绝接管。
  - 覆盖导入只清理当前账号的待办，另一账号的基线与历史版本保留。

### 考试写入与课表归属的关系

- **手动导入考试到指定表**（`ExamImportRepository.importIntoTimetable`）：在单个 Room 事务内校验 `permitsSource(..., allowUnbound = timetable.code.isNullOrBlank())`——无 `code` 的个人课表在无冲突归属时允许导入；有 `code` 的教务课表必须属于当前 `TeachingOwner`。不匹配时抛 `IllegalArgumentException`（文案 `timetable_check_owner`）并整批回滚；手动考试去重范围仅目标表。
- **自动导入尾部考试**：
  - 首页手动检查（`checkRequest != null`）在考试块前直接返回，不动考试。
  - 课程自身认证失败返回 `NOT_LOGGED_IN` 后不继续写考试；课程仅为非登录类网络失败但考试查询成功时仍可进入考试事务，但整体结果保持课程失败的 `FAILED`。
  - 考试事务在持有 SQLite 写锁后重新检查 `session.ensureCurrent()`、`examReads.accepts`、会话代次，并对**实际写入目标表**调用 `permitsSource(..., allowUnbound = false)`；不通过则抛 `AmbiguousSourceOwner` 回滚整批考试。只有事务成功后才 `examReads.finish` 记录去重（自动考试去重范围为全库 `ALL_TIMETABLES`）。
  - 考试接口自身返回登录失效时：深圳本科或课程已导入成功的场景视为考试独立失败，不把整次任务升级为 `NOT_LOGGED_IN`。

## 身份不完整会话隔离与按表确认恢复

Cookie 能证明登录成功，但不一定返回了学号。有效身份标识指去空白后非空且不等于 `"null"` / `"value"`（忽略大小写）：`hasTeachingIdentity()` 要求 `stuId`、`id`、`username` 至少一个有效。

- **登录落库不借用旧身份**：新登录经个人资料补齐重试后仍无上述任一标识时，`saveEasToken(freshLogin = true)` 不走 `mergeWithStoredEasToken`，不从旧 token 回填学号、内部 `id` 或旧 Cookie，同时清空密码、强制分配新的 `sessionGeneration`（视为账号变更，清理旧忽略指纹并断开旧深圳隧道）；新 Cookie 会话本身仍落盘用于查询。
- **临时归属键**：`TeachingOwner` 将当前 owner 设为内存随机值 `unverified:<CAMPUS>:<UUID>`，不写持久化映射；每次不完整登录的键都不同，同校区两次无身份登录也不会互相串用课表。
- **临时身份能做什么**：只能对**全新课表执行首次手动 `REPLACE`**（建立属于该临时键的表与基线）。不能自动刷新/检查/覆盖已有课表（提示 `timetable_identity_incomplete`），不能向已有表写考试、手动课次、删除或读取版本历史（`permitsSource` 与 `ownsHistory` 均拒绝 `unverified:`）。
- **同一次登录内补齐身份**：`continuesLogin` 要求同校区、同培养类型、双方已登录且 `JSESSIONID`/`SESSION`（或兜底 `accessToken`）相同。此时对这张临时表手动 `REPLACE` 可通过 `canCompleteIdentity` 把临时来源基线迁移到正式 `teachingKey`，其他旧表不能借此接管。
- **重新登录（换会话）后关联旧无身份表**：
  1. 直接 `REPLACE` 会被拒绝并提示 `timetable_identity_confirm_first`（先在首页检查课表更新确认归属）。必须先在当前账号下重新取得**有效 `stuId` 或 `id`**（比 `hasTeachingIdentity` 严格，仅 `username` 有效不够）。
  2. 首页手动「检查课表更新」命中 `mayConfirmMissingIdentity`（旧键为同校区 `unverified:` 前缀或旧通用空身份校区键，且旧表存在非空基线）时，首次只生成含基线摘要、`sessionGeneration`、`authEpoch` 等证据的 `TimetableRecovery`，返回 `OWNER_MISMATCH` 并弹出「恢复旧课表关联？」。
  3. 用户点「确认属于我并检查」后按原 `tableIds` 与同一代次重新检查；事务内证据摘要不一致则报 `OWNER_CHANGED`。
  4. 确认通过后**只关联当前这一张表**：当前账号缺基线时复制旧基线到当前正式 key，清理旧来源在该表的待确认项并 `confirmSource` 绑定本表，**不做全局重绑**；随后正常比对课程变更，课程是否改动仍需单独确认，不直接覆盖课程。
- **深圳本科旧格式归属键**：仅当深圳本科已登录、`stuId == username`（且非 `"value"`）且 `id` 有效时，`teachingKey(recordId = null)` 旧键可与当前 `teachingKey` 精确对应；非身份缺失的 `canRecover` 路径在手动确认比对后调用 `recoverConfirmed` 持久映射，且受学期冲突与既有映射防护。

## 本科 12 节默认作息与旧表补齐

默认作息唯一数据源为 `CampusDefaultSchedule`，**只服务本科生**；三校区钟点不同，不能互相复用：

| 校区（本科） | 第 1 节 | 第 5 节 | 第 9 节 | 第 12 节 |
| --- | --- | --- | --- | --- |
| 本部 | 08:00–08:50 | 13:45–14:35 | 18:30–19:20 | 21:25–22:15 |
| 威海 | 08:00–08:50 | 14:00–14:50 | 18:40–19:30 | 21:40–22:30 |
| 深圳 | 08:30–09:20 | 14:00–14:50 | 18:45–19:35 | 21:40–22:30 |

研究生仍走各自路径（本部 `graduateSchedule` / 研究生默认、威海研究生 `yjsgl` `kbjclist` 等），不使用本科 12 节补齐规则。`completeDefaultPrefix` 只在当前作息长度 `1..11` 且逐节精确等于该校本科默认前缀时补成 12 节；自定义钟点、非前缀或超过 12 节的扩展作息原样保留。

本科课表在以下环节获得或补齐 12 节：

1. **教务接口作息**：本部/威海本科 `undergraduateSchedule` 直接返回完整默认 12 节（不再按课程最大节次截短，晚课空节次也可选）；深圳 API 路径在 `maxPeriod` 不超默认长度时返回全量默认，Web `/component/queryKbjg` 路径本科用 `completeDefaultPrefix` 补齐精确前缀。
2. **导入准备（`prepareImport`）**：本科传入作息若为默认 1–11 节精确前缀则补为 12 节；`buildSafeSchedule` 只补足课程所需最小节数，不截短 12 节。若用户有已保存的自定义作息（`TimetablePreferenceSource.hasSavedSchedule()`），优先使用用户作息（恰为默认前缀时才补 12 节）。
3. **手动 `REPLACE`、新表首次导入与整批采用**：写入上述准备后的完整作息到 `timetable.scheduleStructure`；新建自定义课表在登录本科账号下默认使用个人作息或该校本科 12 节表。
4. **启动一次性迁移**（`TimetableScheduleStructureMigration.run`，SP `timetable_structure_migration` 标记完成后不再扫描新表）：
   - 仅处理 `code` 匹配 `^(BENBU|WEIHAI|SHENZHEN):\d{4}-\d{4}-?\d+$` 的本科课表；`WEIHAI_GRAD:`、无校区前缀 `code` 或 `null` 不动。
   - 当前作息 `1..11` 节且精确匹配默认前缀才补 12 节；**本部 `size <= 4` 跳过**（本部本研前 4 节相同，无法区分）。
   - 旧修复任务只处理已知错误特征：整份等于本部或威海本科默认表的深圳课表会由 `resolveShenzhenRepair` 恢复为深圳本科默认表，普通结构修复不会把深圳真实 08:30 作息误改成本部表。所有表在单个 Room 事务改完后才写完成标记；课表改名和 `groupId` 不动。
5. **首页手动「检查课表更新」成功后补齐**：已核验归属、存在非空源基线、当前会话为本科、`code` 为标准当前课表 code、当前表作息是默认 12 节的 `1..11` 精确前缀（**包括本部 `<= 4` 节**）且本次接口返回完整默认 12 节时补齐 `scheduleStructure`——即使课程 `pending` 为空（`NO_PENDING`）也执行；网络失败不补。
   - 普通自动 `MERGE` 若未触发课程采用（`plan.adopt` 为空），不会顺带重写已有表作息。补齐后 `TimetableViewModel.screenScope` 包含 `scheduleStructure`，触发周视图时间轴重算。

## 确认调课后的课程提醒重排

这里区分两套「提醒」：上文 `pendingUpdates` 是应用内待确认课表变更；本节是系统通知形式的课前/下课提醒。

- **去重键带触发时刻**：课程提醒（课前 `START`、下课前 `END`）设 `includeTimeInKey = true`，`ReminderDue.key` 为 `<eventId>#<start|end>#<lead>#<fireAtMillis>`。因为课次替换保留 `event.id`，同日改时间后新时刻不会被旧「已发送」记录挡住。
  - 旧版当天发送记录 `legacyKey`（`<eventId>#<phase>#<lead>`）只在新候选 `fireAtMillis <= now`（该档位确实已发过）时迁移为新键，避免已发提醒重发；未来档位不继承旧记录。
  - 考试提醒 `includeTimeInKey` 仍为 `false`（键不含时刻），考试提前量规则不变；`CourseReminderWorker` 只保留当天的发送记录，跨天清零。
- **只在事务提交成功后唤醒，且按时段变化过滤**：`TimetableSourceApplier.commitAndReschedule` 先执行 `recovery.commit` 并确认返回 `true`，再调用 `onScheduleChanged`；调度回调抛异常只记日志，不把已提交的调课报成失败。
  - 逐课次确认（`applyPendingConfirmations`）：只有至少一个**已采纳**行的起止时刻或起止节次发生变化才触发。仅换教室/换教师、只保留、只稍后、事务回滚或旧提醒首次离线重算均不触发。
  - 整门课采用（`adoptCourse`）与整批采用（`adoptHeldBatch`）：因会重建事件 ID，改用前后 `ReminderSlot(subjectId, start, end, period, length)` 多重集合对比；忽略事件 ID、教室、教师变化，只有时段/节次/数量真变才触发。
  - 保留（`dismissCourse` / `dismissHeldBatch`）不改课程，不触发重排。
- **立即唤醒自调度链**：`CourseReminderScheduler.onTimetableChanged` 在课程提醒开关已启用时，于 `roundLock` 内以 `ExistingWorkPolicy.REPLACE`、延迟 `0ms` 排入唯一任务 `course_reminder_next`；`CourseReminderWorker.doWork` 同样持有 `roundLock`，避免在途 Worker 用旧课表覆盖刚排好的立即检查。Worker 立即按当前显示目标与新课次重算下次提醒。

## 验证入口与边界

- **离线 JVM 单测**（无需设备或服务器）：`MockJwReplayTest`（4 项：课次移动确认前不改基线、部分采纳与重复比对、模拟全量替换后旧提案对象拒绝写入、缺课 3 次/48 小时观察；真实 Room 覆盖清待办由设备测试验证），以及 `SourceTimetableDiffTest`、`TimetableChangeReviewTest`、`TimetableCheckTest`、`CourseReminderScheduleTest`。
- **普通设备测试**（不依赖 18765 服务器，CI 常规执行）：`TimetableImportFlowInstrumentedTest`、`TimetablePendingConfirmationRecoveryTest`、`TimetableRecoveryProtocolInstrumentedTest`、`TimetableVersionsInstrumentedTest`、`TeachingCourseOwnershipInstrumentedTest`、`UndergraduateScheduleMigrationTest`、`ExamImportRepositoryInstrumentedTest`、`CourseReminderWorkerInstrumentedTest`，以及界面测试 `TimetableChangePromptInstrumentedTest`、`TimetableVersionsUiInstrumentedTest`。
- **MockJW 设备联调**：全部 8 个 MockJW 测试类仅在传入 `mockJw=true` 时运行，否则由 `assumeTrue` 跳过（普通 CI 不传该参数）。传入后若本地 18765 服务或场景不可达，测试会**失败而非跳过**。类清单、场景要求、PowerShell `adb reverse` 命令与静态用例数统一维护在 [README_DEV.md](../README_DEV.md#本地模拟教务mockjw)。

以上是源码与测试契约说明，不代表本次文档同步重新执行了这些测试；实际通过数须以 Gradle 生成的 JUnit XML 为准。真实教务账号端到端归属恢复、真实服务器 403/断网抖动以及真机通知送达仍需真机验证。
