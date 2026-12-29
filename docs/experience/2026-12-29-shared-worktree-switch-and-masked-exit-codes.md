# 共享目录切分支踩并行任务、POSIX 路径与退出码被掩盖

## 背景与现象

2026-12-29 文档同步任务期间，主 Agent 在同一台机器上连出三类本可避免的操作错误：

1. 在共享工作目录 `D:\project\HITA\HITA_Android` 未先排查并行会话就直接执行 `git switch -c docs/beta-sync origin/beta`，把另一个正在做校园通知重构的会话（`agent://36268`）正在写入的工作区基线从 `feat/more-refactor-campus-notice-weihai-lab`（`1e5f3e4`）切走，导致对方后续写入的文件短暂叠在 beta 基线上，必须双方互发消息协调迁移到各自独立 `ovnfs` 检出才解开。
2. 在 omp 嵌入式 bash 中对 Windows 原生 `git.exe` 执行 `git -C /o/beta-docs-sync ...`，报 `fatal: cannot change to '/o/...': No such file or directory`；一度误判为「O: 盘掉了 / D: 目录丢了」。
3. 自写 Python 断言脚本里出现 `AssertionError` 打印了 Traceback，但 bash 命令用换行或 `;` 继续执行后面的 `echo`/`ls`/`cd ... && python check...`，最后一条命令 `exit=0` 让工具整体返回 `exit code 0`，差点把「前置断言已失败」当通过汇报。同类风险还有把环境限制或跳过当成通过：本机无 symlink 权限报 `WinError 1314`、CI 不传 `mockJw` 跳过 MockJW 用例。

## 根因与证据

- omp 可能同时运行多个会话共享同一个本地目录；`git switch` 改的是整个工作区的 HEAD 和已跟踪文件，不会隔离并行进程。
- 本环境的 bash 不是 MSYS bash，不会把 `/d/...`、`/o/...` 参数自动转换成 Windows 路径给原生 `.exe`；而 `cd /o/...` 是 shell 内建切目录，子进程拿到的工作目录是 Windows 路径，所以 `cd /o/... && git ...` 能成、`git -C /o/...` 却失败（本会话两次工具报错日志为证）。
- 非 MSYS shell 工具默认 `set -e` 关闭，多个命令用换行或 `;` 分隔时退出码取最后一条；最后一行是 `cd ... && python scripts/check_repository.py` 时，前面 `python - <<'PY'` 的 `AssertionError` 被完全掩盖。

## 影响范围

所有在 Windows 本机用 omp bash/eval 操作 Git 仓库、跑自写验证脚本的 Agent 会话；多会话并行时会影响其他开发者或会话的工作区。

## 解决方案与预防

- **默认用 `ovnfs` 独立检出工作**，不在共享目录切分支；确需查看共享仓库信息时用 `git -C "D:/project/..."` 只读命令，或用 `git show <分支>:<路径>` 读内容。
- **给原生 Windows 可执行程序传路径一律用 `D:/...` 或 `C:/...`**（不要 `/d/...`）；要跨目录执行命令可用 Python `subprocess.run(..., cwd=r"D:\...")`。
- **验证命令检查真实退出码**：多个检查串联时必须用 `&&` 或 Python 外层 `subprocess.run(cmd, check=True)`，最后打印明确的成功标记（如 `ALL CHECKS PASSED WITH EXIT 0`）；任何一条失败立即中止后续，不能用 `;` 串到一条总成功的尾巴。
- **如实区分四类结果**：通过（exit 0 且实际执行）/ 跳过（assumeTrue 或 CI 未传开关，不算通过）/ 环境失败（如无 symlink 特权 `WinError 1314`）/ 逻辑失败（断言不符）。跳过和环境失败必须单独写明原因与数量，绝不并计为通过。

## 验证方式

- 写 `git -C` 前确认参数形如 `"X:/..."`；执行后用 `git rev-parse --show-toplevel` 核对返回的是预期路径。
- 有意在测试命令组第一条写 `exit 3`、后面接一条 `echo ok`，确认外层脚本返回非零而不是 0（防止再次写出掩盖错误的检查脚本）。

## 关键词

`agent-mistake`, `git switch`, 共享工作目录, 并行会话, `git -C`, POSIX 路径, `/o/`, `exit code`, 退出码掩盖, `set -e`, `check=True`, `WinError 1314`, `mockJw`, ovnfs
