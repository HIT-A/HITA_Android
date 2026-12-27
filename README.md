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
| `beta` | 日常开发、测试和候选版本 | 接收功能及修复 PR |
| `main` | 正式版本 | 接收通过验收的发布 PR 和紧急修复 |
| `feat/*`、`fix/*`、`refactor/*`、`chore/*` | 一项独立改动 | 通常从 `beta` 创建，合入后清理 |
| `release/*` | RC 冻结后隔离验收 | 从已选定的候选提交创建，验收后向 `main` 提 PR |

```bash
git fetch origin
git switch --no-track -c fix/timetable-sync origin/beta
```

- 遵循 Conventional Commits。PR 写明复现步骤、影响范围、验证结果及未覆盖场景。数据库变更附迁移和覆盖升级测试。
- 教务改动注明校区、培养层次和接口。使用合成数据，禁止提交账号、真实课表、请求头、签名材料、私有 SDK 和构建产物。
- 正式版紧急修复从稳定提交切出分支。完成发版后同步修复及测试到 `beta`，关联原 PR。

## 工程与检查

`app/` 包含界面、数据层和业务逻辑。公共模块为 `component/`、`style/`、`hitauser/`，`timetable-core/` 保持纯 Kotlin，`macrobenchmark/` 用于性能测试。

```bash
python3 scripts/check_repository.py --base-ref origin/beta
python3 scripts/check_android_resources.py
```

第一个命令按 PR 目标分支检查新增分层例外和链接。第二个检查 Git 暂存区。变更图片、字体、Gradle Wrapper 或信任库时，核实来源并同步 [资源 SHA-256 清单](scripts/android_resources.json)。

## 发布边界

1. **固定源码。** 版本改动先合入 `beta`，用 `git rev-parse HEAD` 记录干净构建的完整提交号。正式和公测构建号共用递增序列。
2. **分发公测包。** Beta 和 RC 只在 [HITA_Android_Beta](https://github.com/HIT-A/HITA_Android_Beta) 创建预发布。按[分发流程](https://github.com/HIT-A/HITA_Android_Beta/blob/main/docs/release.md)验证签名、附件、镜像后，单独更新该仓库的推荐清单。构建提交写入 `sourceCommit`。
3. **合入正式版。** 冻结候选提交，核对正式仓库的紧急修复，使用更高构建号和相同签名，验证从旧正式版和公测版覆盖升级。保留正式版说明与发布配置，经评审后合入 `main`。
4. **保护旧客户端。** 本仓库的 Releases 只发正式版。旧正式客户端会从仓库级发布列表选取预发布版本，在本仓库勾选 Pre-release 也可能触发误推。详情见[更新机制](docs/app-update.md)。
