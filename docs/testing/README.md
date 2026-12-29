# 测试体系总览

本目录记录 HITA_Android 的测试分层、测试集、执行方式与质量约束。基线 commit `5992ba3`。

> 快照边界：本目录除本 `README.md` 外的其余 **6 篇**文档——`test-ledger.md`（2026-11-08 基线）、`feature-test-mapping.md`、`four-tier-design.md`（均为阶段一标题）、`architecture-decision.md`（方案决策记录）、`flaky-test-governance.md`（阶段一 Flaky 分析）、`deletion-rationale.md`（CL-1~3 删除台账）——都是 2026-11 测试体系建设期的过程记录，**只作归档参考、不随每次提交更新**（原地保留原因见 [文档盘点与处置清单](../document-inventory.md) 第五节）。其中的测试总数、「零覆盖清单」、「零 UI 断言」、`Thread.sleep` 点位统计和「尚未执行」标注都不代表当前代码状态；只有下方的「四类测试」「六个测试集」「报告」与「硬约束」是现行规则，实际通过数一律以本次 JUnit XML 为准。MockJW 联调与课表/归属/登录/成绩测试入口见 [README_DEV.md](../../README_DEV.md)、[教务课表同步](../timetable-source-sync.md#验证入口与边界) 和 [登录态持久化](../login-session-persistence.md)。

## 四类测试

| 类 | 范围 | 命令 |
|---|---|---|
| 基本 | 编译、类型、纯逻辑 JVM 单测 | `:timetable-core:test` `:app:testDebugUnitTest` `:component:testDebugUnitTest` `:hitauser:testDebugUnitTest` |
| 数据 | Room/DAO/迁移/解析/序列化/文件读写 | `:app:testDebugUnitTest --tests 'cn.limpu.hita.data.*'` + 设备 data 包 |
| 仪器 | Activity/Fragment/Compose/权限/生命周期/WorkManager/WebView | 各模块 `connectedDebugAndroidTest` |
| 模拟机 | 真实 APK 安装后的黑盒用户流程 | `scripts/test-suites.sh e2e` |

## 六个测试集

`scripts/test-suites.sh <fast|full|data|instrumentation|e2e|perf|all>`，耗时写入 `build/test-reports/suites.jsonl`。

## 报告

`python3 scripts/test-report.py --root .` 聚合 Gradle JUnit XML；只统计实际存在的 XML，不推断未执行的测试。

> **CI 测试失败排查与历史案例**：遇到 GitHub Actions 失败（JVM、模拟器设备测试、编译或仓库门禁），先查 [CI 失败经验库](../experience/ci-failures.md)（含历史失败根因与修复提交、CI 流程易错细节与复现参数）；修复完成后按 Agent 工作流把新案例回填到该文档，不要只写进聊天记录或只重跑一次 CI。

## 硬约束

1. 未经实际执行不得记为通过；静态测试数不能代替 XML。
2. 不删除测试来变绿；每个删除项必须记录原目的、理由、重复验证、替代位置、替代结果。
3. 不使用 `room-testing` 的 `MigrationTestHelper`（kotlinx-serialization 1.8 冲突）；用 `createLegacyAppDatabase`。
4. `style` 的 JVM 源集不存在，其 `testDebugUnitTest` 恒为 NO-SOURCE，不计作测试通过。
5. 多 agent 并行时各自使用独立 AVD 与端口，不要共享 `emulator-5554`。
