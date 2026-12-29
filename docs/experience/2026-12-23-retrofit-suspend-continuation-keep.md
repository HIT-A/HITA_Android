# Retrofit `suspend` 接口混淆后须保留 `Continuation`

## 背景与现象

Debug 包正常，但开启 R8（`minifyEnabled true`）的 Release 包在调用 Retrofit 的 Kotlin `suspend` 接口时，运行期解析方法参数泛型失败（典型表现为 Retrofit 抛出参数类型/`suspend` 返回类型相关异常）。新增 `suspend` Retrofit 方法时，若清理 ProGuard 规则，容易复发。

## 根因与证据

Retrofit 对 Kotlin `suspend` 函数不是按普通返回值解析返回类型，而是读取最后一个参数 `kotlin.coroutines.Continuation<? super T>` 的泛型实参签名。R8 默认可能重写或泛型签名信息，使 Retrofit 反射读不到真实的 `Response<T>` 类型。

提交 `5a4a7a4e`（2026-12-23，`feat(update): 为 3.3.6-beta.1 添加可退出的公测更新通道`）把 `GitHubService.listReleases` 改为 `suspend` 返回 `List<GitHubRelease>`（不再返回 `LiveData`），同时在 `app/proguard-rules.pro` 显式加入：

```proguard
# GitHubService 的 suspend 返回类型由 Retrofit 从 Continuation 的泛型签名读取。
-keep,allowoptimization,allowobfuscation interface kotlin.coroutines.Continuation
```

该规则带 `allowobfuscation`，只保留接口本身的泛型签名可反射性，不会阻止 R8 混淆类名。

## 影响范围

所有通过 Retrofit 声明的 `suspend` 接口（如 `GitHubService`、应用后端服务），影响使用 `release` 变体（含公测与正式安装包）的安装运行；Debug 包 `minifyEnabled` 关闭时无法暴露此问题。

## 解决方案与预防

- 修改 `app/proguard-rules.pro` 时保留上述 `Continuation` keep 行，不要当成无用规则删掉。
- 新增 Retrofit `suspend` 接口后，必须确认 Release 混淆构建可用，不能只靠 `assembleDebug` + JVM 单测判定发布包安全。

## 验证方式

- 静态核对 `app/proguard-rules.pro` 含 `kotlin.coroutines.Continuation` 的 keep 规则。
- 构建带正式签名的 Release 变体并在真机触发一次对应 `suspend` 网络调用（需要发布环境时由测试负责人执行，Agent 不得用未签名或 debug 签名的同名包覆盖用户正式版）。

## 关键词

`Continuation`, `proguard-rules.pro`, R8, `suspend`, Retrofit, `GitHubService`, `5a4a7a4e`, `listReleases`
