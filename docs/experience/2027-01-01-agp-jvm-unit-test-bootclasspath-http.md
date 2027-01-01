# AGP 本地 JVM 单测不能用 `com.sun.net.httpserver`，改用 `ServerSocket` 回环工具

## 背景与现象

在 `app/src/test` 中编写本地回环 HTTP 服务测试时，直接 `import com.sun.net.httpserver.HttpServer` 并在 `setUp` 里 `HttpServer.create(...)`，执行 `:app:compileDebugUnitTestKotlin` 报一串编译错误：

- `Unresolved reference 'sun'`、`Unresolved reference 'HttpServer'`；
- 由类型推断失败连带产生的 `Cannot infer type for value parameter 'exchange'`、`Inapplicable candidate(s): fun <K> ELVIS_CALL(...)` 等数十个级联报错。

此时 `assembleDebug` 与 `:app:compileDebugAndroidTestKotlin`（设备测试用 `androidTestImplementation(libs.mockWebServer)` 的 MockWebServer）均已成功，只有 JVM 测试源码编译失败。

## 根因与证据

- AGP 本地 JVM 单元测试（`testDebugUnitTest`）的 Kotlin 编译类路径以 mockable Android `android.jar` 为 bootclasspath；JDK 的 `jdk.httpserver` 模块（`com.sun.net.httpserver.*`）不在 Android `android.jar` 中，因此被编译器视为不存在符号。
- Android `android.jar` 包含 `java.net.ServerSocket` / `java.net.Socket` / `java.io.*` / `java.util.concurrent.*`，这些类在 JVM 单测编译与运行期都可用；JVM 下的 `java.util.Base64`、`javax.crypto.Cipher`、`java.time` 同样是真实 JDK 实现（可在单测中做真实 AES/RSA 加解密）。
- 本仓 `CourseSelectionExecutorTest.kt` 内部的私有 `LocalSelectionServer` 一直使用 `java.net.ServerSocket` 手写最小 HTTP/1.1 响应（已在 CI 与本机多次通过），印证了上述类路径边界。
- 另注意本仓 `app/build.gradle` 设置了 `unitTests.returnDefaultValues = true` 且**未声明** `androidx.arch.core:core-testing` 依赖：纯 JVM 单测里观察 `MutableLiveData` 用 `postValue` 异步派发时不会自动刷新到测试线程（没有 `InstantTaskExecutorRule`），因此直接测同步/`suspend` 接口或纯函数解析器最稳妥。以上均由本仓源码与实际失败/修复编译运行核实。

## 影响范围

所有在 `app` / `component` / `hitauser` 模块 `src/test`（本地 JVM 单测，非 `androidTest` 仪器测试）中需要模拟 HTTP 服务端或观察异步 LiveData 的新测试；设备端 `androidTest` 不受 `android.jar` bootclasspath 限制，可直接使用 MockWebServer。

## 解决方案与预防

- 本地 JVM 单测回环 HTTP 服务优先复用共享工具 `app/src/test/java/cn/limpu/hita/data/source/web/LoopbackHttpServer.kt`（包名 `cn.limpu.hita.data.source.web`）：
  - 只用 `java.net.ServerSocket` 在 `127.0.0.1` 监听，构造参数为 `(LoopbackRequest) -> LoopbackResponse` 路由函数；
  - 请求头按字节读到 `\r\n\r\n`（避免 `BufferedReader` 吞掉后续 body 字节），按 `Content-Length` 精确读定长字节再按 UTF-8 解码（不要用单字节 `read().toChar()` 拼字符串处理中文/加密 JSON），同时兼容 chunked 请求体；
  - 响应带 `Connection: close`，支持 `headers`（单值 Map）与 `extraHeaders`（重复 `Set-Cookie` 等），线程池守护线程且在 `close()` 时抛出 handler 内未捕获异常（防止服务端断言失败被静默吞掉）。
- 禁止在本地 JVM 单测新增 `com.sun.net.httpserver.*` 引用；不要为它往 `androidTest` 或 release 代码搬实现，也不要为了测试临时引入未评审的新依赖。
- 需要观察回调/状态变更时，优先测试直接返回结果的同步或 `suspend` 方法，或把解析/映射拆成纯函数单测；不要默认仓库已具备 `InstantTaskExecutorRule`。

## 验证方式

- 迁移后的 `ShenzhenTeachingEvaluationClientTest` 使用 `LoopbackHttpServer` 做真实 AES 解密请求体与 RSA 私钥解密 `AuthKey` 校验，单独运行 `gradlew.bat :app:testDebugUnitTest --tests *ShenzhenTeachingEvaluationClientTest`：`BUILD SUCCESSFUL`（2m31s），JUnit XML `tests=4 failures=0 errors=0 skipped=0`，命令退出码 0。
- 同样基于 `LoopbackHttpServer` 的 `ShenzhenSelectionLiveProtocolTest`（走真实 `EASWebSource` 与 `CourseSelectionExecutor` 验证未开放零提交、开放表单提交与 `rwh` 核对、限流早停）已随 `:app:testDebugUnitTest` 编译并执行，在其所在的执行轮次中该类 0 失败（以对应 JUnit XML 失败列表不含该类为准）。

## 关键词

`com.sun.net.httpserver`, `Unresolved reference 'sun'`, `Unresolved reference 'HttpServer'`, `compileDebugUnitTestKotlin`, bootclasspath, `android.jar`, `ServerSocket`, `LoopbackHttpServer`, `unitTests.returnDefaultValues`, `InstantTaskExecutorRule`, `LiveData`, JVM unit test
