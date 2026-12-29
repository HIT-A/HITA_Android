# data 层与 timetable-core 引用 UI 类的分层门禁

## 背景与现象

在 `app/src/main/java/cn/limpu/hita/data/` 或 `timetable-core/src/main/` 中新增了对 `cn.limpu.hita.ui.` 包下类的文本引用后，本地只跑 `./gradlew assembleDebug` 完全正常，但 PR 或 push CI 的仓库检查阶段失败，提示分层依赖违规或 `scripts/layer_allowlist.txt` 例外增加。

## 根因与证据

项目要求数据层与纯 JVM 协议/比较模块 `timetable-core` 不反向依赖 Android UI 层。`e0d1cdab`（2026-10-25，`chore: 增加分层依赖检查并限制历史例外增长`）引入文本级分层检查与 `scripts/layer_allowlist.txt` 白名单。`scripts/check_repository.py` 检查这两处源码目录（包括注释和字符串文本）不得出现 `cn.limpu.hita.ui.` 引用；`timetable-core` 的 classpath 也拒绝 Android 产物。历史遗留引用逐条登记在 `scripts/layer_allowlist.txt`（精确文件路径 + 引用串）。

CI 的 `scripts/ci/repository-checks.sh` 在 **PR 和 push（含 push 到 `beta`）** 中都会向 `check_repository.py` 传入基线（PR 取 `github.event.pull_request.base.sha`，push 取 `github.event.before` 且全零新分支回退为 `origin/main`），并要求当前白名单是基线白名单的子集：新增、替换历史例外均拒绝。只有本地不带 `--base-ref` 的运行才只看当前状态。

## 影响范围

所有修改 `app/src/main/java/cn/limpu/hita/data/`、`timetable-core/src/main/` 或 `scripts/layer_allowlist.txt` 的开发与 Agent 任务；只跑 Gradle 编译发现不了该失败。

## 解决方案与预防

- 把共享数据类、比较纯函数、协议编解码、常量迁到 `data/model`、`timetable-core` 或 `component` 等非 UI 模块，而不是 import UI 包里的类型。
- 文本注释、错误提示字符串里也不要写完整的 `cn.limpu.hita.ui.*` 全限定名（检查是文本匹配）；注释可写模块简称或接口名。
- 删除某个文件或移除某处引用后，同步删掉 `scripts/layer_allowlist.txt` 对应行（`check_repository.py` 也会提示失效白名单）；绝不为了过 CI 往白名单加新行。

## 验证方式

本地提交前（Windows `python3` 不在 PATH 时用 `python`）执行：

```bash
python scripts/check_repository.py --base-ref origin/beta
```

要求输出 `Repository checks passed`。若本地 `origin/beta` 未 fetch 最新，先 `git fetch origin beta`。

## 关键词

`cn.limpu.hita.ui.`, `layer_allowlist.txt`, `--base-ref`, 分层检查, `timetable-core`, `e0d1cdab`, `scripts/check_repository.py`
