# HITA Android · beta 开发规范

日常开发、问题跟踪和代码评审统一在 [HIT-A/HITA_Android](https://github.com/HIT-A/HITA_Android) 进行。开发者只需克隆本仓库。**功能 PR 默认选择 `beta` 为目标分支**，GitHub 默认分支 `main` 用于稳定版。

## 获取与构建

安装 JDK 21、Android SDK Platform 35 和 36、Build Tools 36.0.0 及 Python 3.10+。使用 Gradle Wrapper，Windows 将 `./gradlew` 换成 `gradlew.bat`。

```bash
git clone -b beta https://github.com/HIT-A/HITA_Android.git
cd HITA_Android
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest :timetable-core:test
```

已有完整克隆可执行 `git fetch origin` 和 `git switch beta`。在 Android Studio 打开工程根目录。诊断包使用独立包名 `cn.limpu.hita.diag`。环境配置及 MockJW 联调见 [Android 开发指南](README_DEV.md)。

## 分支与评审

| 分支 | 用途 | 合入方向 |
| --- | --- | --- |
| `beta` | 开发、PR 合并、测试包与 beta 构建的唯一主线 | 接收功能及修复 PR |
| `main` | 正式版本 | 仅正式版发布时由 `beta` 合入（满 48 小时观察、两人期满复测通过，由 r 老师发布） |
| `feat/*`、`fix/*`、`refactor/*`、`chore/*`、`docs/*` | 一项独立改动 | 从最新 `origin/beta` 创建，PR 目标一律为 `beta`，合入后及时清理远程分支 |
| `release/*` | 正式候选冻结与隔离验收 | 从已选定的 `beta` 候选提交创建；验收结论回流 `beta`，正式合入只走正式发版时的 `beta` → `main` |

```bash
git fetch origin
git switch --no-track -c fix/timetable-sync origin/beta
```

- 遵循 Conventional Commits。PR 写明复现步骤、影响范围、验证结果及未覆盖场景。数据库变更附迁移和覆盖升级测试。
- 教务改动注明校区、培养层次和接口。使用合成数据，禁止提交账号、真实课表、请求头、签名材料、私有 SDK 和构建产物。
- 正式版紧急修复也在 `beta` 完成修复与验证（如需对已发布点做紧急修补，从稳定提交切出临时分支构建，但修复必须同步合入 `beta` 并关联原 PR，不向 `main` 直接提日常修复 PR）。

## 工程与检查

`app/` 包含界面、数据层和业务逻辑。公共模块为 `component/`、`style/`、`hitauser/`，`timetable-core/` 保持纯 Kotlin，`macrobenchmark/` 用于性能测试。

```bash
python3 scripts/check_repository.py --base-ref origin/beta
python3 scripts/test_android_resources.py
python3 scripts/check_android_resources.py
```

第一个命令检查仓库卫生、本地 Markdown 链接目标和分层引用规则；带 `--base-ref` 时额外要求分层例外相对基线只能删减。后两个分别做资源检查器自测和受控资源检查：后者全量检查 Git 索引中所有已跟踪文件的暂存 blob（不读未暂存的工作区改动），核对 [资源 SHA-256 清单](scripts/android_resources.json) 中登记的资源，并拦截未登记二进制、安装包、密钥与本地配置。变更受控图片、字体、Gradle Wrapper 或 `hita.bks` 信任库时，先 `git add`，核实来源并同步更新该清单（仅清单允许的路径可登记）。Windows 上 `python3` 不在 PATH 时可改用 `python` 或 `py -3`。CI 在 PR 和 push（含 `beta`）时还会以基线 SHA 比较分层例外（新分支 push 回退到 `origin/main`），详见 [README_DEV.md](README_DEV.md)。

## 团队开发者守则（摘要）

团队现行 10 条开发者守则中，与代码、测试、分支、构建和发布相关的要求在项目上按以下口径执行。**Agent 的完整执行细则与「人类专属动作不得代办/伪造」边界见 [AGENTS.md](AGENTS.md) / [CLAUDE.md](CLAUDE.md) 的「开发者守则（Agent 必遵）」。**

| # | 守则要点 | 本项目落地口径 |
| --- | --- | --- |
| 1 | 文档同步与经验沉淀 | 功能/配置改动同步更新文档，写明背景、影响、验证方式；发版或推送更新同步核对相关文档；反复或有价值的问题写入 [工程经验库](docs/experience/README.md) |
| 2 | 提交前协作群说明 | 任何修改本地 commit 前，在协作群说明「修改内容、影响范围、验证方式」（无群发送工具的 Agent 整理文本交用户发群，确认已发后再 commit，严禁伪称已发） |
| 3 | 本人实机自测与测试版来源 | 开发者本人实机测试通过后方可推送合并；发至用户群的测试版必须是合入 `beta` 后从 `beta` 构建且测试无问题的版本 |
| 4 | 新 beta 两人验证与 Mock | 发新 beta 前至少两名开发者验证测试包（覆盖修改与未修改部分），并通过 Mock 等离线回归确认无回归（跳过不计通过） |
| 5 | beta 48 小时观察与转正式 | beta 发布后观察不少于 48 小时，期满两人复测通过且无遗留方可转正式；否则修复后以新版本号进入新一轮 beta |
| 6 | 分支与构建来源 | 开发、PR 合并、测试包与 beta 构建发布均在 `beta` 分支体系；仅正式版发布时将 `beta` 合入 `main` |
| 7 | 远程分支与 PR 清理 | 工作完成后及时处理远程临时分支和未关闭 PR（Agent 先列清单，经授权后清理） |
| 8 | 版本号递增与签名不冲突 | 测试包版本号在当前版本基础上递增（含 `app/build.gradle` 构建号及下限门禁）；正式版用 release 签名，`.diag` 用独立包名配固定 debug 签名，禁止同包名混用签名 |
| 9 | 安装包发用户群留存 | 发出去的安装包须发用户群留存，便于必要时回退（附 commit SHA、版本号/构建号和 SHA-256） |
| 10 | 发布由 r 老师执行 | beta 版与正式版的发布均由 r 老师执行；Agent 默认只做发布准备、核验与交接 |

文档维护现状（现行有效、仅归档参考、建议删去/移动归档）见 [文档盘点与处置清单](docs/document-inventory.md) 与 [文档索引](docs/README.md)。

## 发布边界

1. **固定源码。** 版本改动先合入 `beta`，用 `git rev-parse HEAD` 记录干净构建的完整提交号。正式和公测构建号共用递增序列。
2. **分发公测包（由 r 老师执行）。** Beta 和 RC 只在 [HITA_Android_Beta](https://github.com/HIT-A/HITA_Android_Beta) 创建预发布。按[分发流程](https://github.com/HIT-A/HITA_Android_Beta/blob/main/docs/release.md)验证签名、附件、镜像后，单独更新该仓库的推荐清单。构建提交写入 `sourceCommit`（`3.3.6-beta.6`–`3.3.6-beta.9` 的构建号与源码提交对照见[应用内更新](docs/app-update.md)）。
3. **合入正式版（由 r 老师执行）。** 冻结候选提交，确认该 beta 已发布观察满 48 小时且期满两人复测通过无遗留，核对正式仓库的紧急修复，使用更高构建号和相同签名，验证从旧正式版和公测版覆盖升级。保留正式版说明与发布配置，经评审后将 `beta` 合入 `main`。
4. **保护旧客户端。** 本仓库的 Releases 只发正式版。旧正式客户端会从仓库级发布列表选取预发布版本，在本仓库勾选 Pre-release 也可能触发误推。详情见[更新机制](docs/app-update.md)。
