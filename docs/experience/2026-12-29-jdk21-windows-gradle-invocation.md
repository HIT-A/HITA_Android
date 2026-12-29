# JDK 21 与非 MSYS bash 下 Windows Gradle 调用

## 背景与现象

在本机执行 `./gradlew assembleDebug` 出现两类环境性失败（与代码本身无关）：

1. 报错含 `Type T not present` 等异常类型符号解析失败：原因是当前 shell 默认 `JAVA_HOME=D:\JDK`，实际是 JDK `25.0.5`，而本仓要求 JDK 21（Gradle 8.11.1 / AGP 8.10.1）。
2. 在非 MSYS 的嵌入式 bash 里直接跑 `./gradlew`：先出现 `ulimit: -n: invalid option`，随后 Java 报 `找不到或无法加载主类 org.gradle.wrapper.GradleWrapperMain`（`ClassNotFoundException`），尽管 `gradle/wrapper/gradle-wrapper.jar` 文件实际存在。

## 根因与证据

- `gradle-wrapper.properties` 指定 Gradle 8.11.1，AGP 8.10.1 与本项目构建脚本面向 JDK 21；JDK 25 会让部分 Gradle/Kotlin 插件在读取 Java 类型签名时出错。
- `./gradlew` 是 POSIX shell 脚本，内部使用 Unix `ulimit` 和 Unix 路径分隔符拼接 `CLASSPATH`（`$APP_HOME/gradle/wrapper/gradle-wrapper.jar`）；在 Windows 原生 `java.exe`（不识别 POSIX `/c/...` 路径）且非 MSYS `ulimit` 接口的 bash 环境中，classpath 传给 `java.exe` 后找不到 jar。
- 用 Windows 原生 `cmd.exe` 调用 `gradlew.bat`，并显式传入 JDK 21 的 `JAVA_HOME`（如 `C:\Users\ming\.gradle\jdks\eclipse_adoptium-21-amd64-windows.2`），实测 `gradlew.bat assembleDebug testDebugUnitTest` 于 2026-12-29 在隔离检出上 `BUILD SUCCESSFUL`（1757 项 JVM 测试，0 失败，0 错误，1 跳过）。
- 另外向原生 Windows `git.exe` 传 `git -C /d/project/...` 这样的 POSIX 路径也会报 `cannot change to ...: No such file or directory`；在嵌入式 bash 里应写 `git -C "D:/project/..."` 或先 `cd` 进去（用 `cd` 切换后子进程拿到的是 Windows 工作目录）。

## 影响范围

所有在 Windows 本机（尤其是 Agent 的非交互 shell 工具）运行 `./gradlew` 或 `git -C /x/...` 的验证任务；Linux/macOS CI 不受影响。

## 解决方案与预防

- 跑 Gradle 前检查 `java -version`：若是 25，显式 export JDK 21 路径（本机可复用 `~/.gradle/jdks/eclipse_adoptium-21-amd64-windows.2`，它是目录本身，不是 zip）。
- 在嵌入式/非 MSYS bash 中通过 `cmd.exe` 调 `gradlew.bat`：

```bash
export JAVA_HOME='C:\Users\ming\.gradle\jdks\eclipse_adoptium-21-amd64-windows.2'
cmd.exe /c "cd /d D:\project\HITA\HITA_Android && gradlew.bat assembleDebug testDebugUnitTest --console=plain"
```

- 给原生 Windows 工具（`git.exe`、`java.exe`、`python.exe`）传路径时用 `D:/...` 正斜杠盘符路径或先 `cd`；不要把 `/d/...` 传给 `git -C`。
- 工作区有并行任务时，在自己的独立检出目录里构建，并加 `--no-watch-fs` 避免跨卷文件监听问题。

## 验证方式

先跑 `cmd.exe /c "cd /d <工程目录> && gradlew.bat --version"`，确认输出 `Launcher JVM: 21.x` 与 `Gradle 8.11.1`，再跑正式构建与测试，并以 `build/test-results/**/TEST-*.xml` 核对实际用例数。

## 关键词

`Type T not present`, JDK 25, JDK 21, `GradleWrapperMain`, `ClassNotFoundException`, `ulimit`, `gradlew.bat`, `JAVA_HOME`, `git -C`, `cmd.exe`
