# Kotlin + Compose Multiplatform × Rust：Windows / Linux 桌面端开发全景指南

> **调研日期**：2026-12-22（Asia/Shanghai）
> **目标**：用 **Kotlin + Compose Multiplatform（Desktop / JVM）** 做前端，用 **Rust** 做后端 / 核心逻辑，交付 **Windows 10+ 与 Linux（Ubuntu 20.04+）** 桌面程序。
> **版本基线**：Kotlin 2.5.0 · Compose Multiplatform 1.13.0 · Material3 1.13.0 · lifecycle 2.11.x · kotlinx-coroutines 1.11.0 · Gradle 9.9.3（本仓库 wrapper）· JDK 21（本仓库 daemon toolchain）
> **范围**：只做资料调研与方法论汇总，不修改仓库中除 `doc/` 以外的任何内容。
> **时效提醒**：Compose Multiplatform 与 Kotlin 每 1–2 个月一个版本，本文所有版本结论以 2026-12 为基线；升级前请按文末官方链接复核。

---

## 目录

1. [一页速览：结论先行](#1-一页速览结论先行)
2. [版本、平台与兼容性基线（含本仓库体检）](#2-版本平台与兼容性基线含本仓库体检)
3. [架构选型：in-process FFI 还是 sidecar](#3-架构选型in-process-ffi-还是-sidecar)
4. [路线 A：UniFFI（默认推荐）](#4-路线-auniffi默认推荐)
5. [路线 B：raw JNI（jni crate）](#5-路线-braw-jnijni-crate)
6. [路线 C：JNA 直连 与 Java FFM（Panama）](#6-路线-cjna-直连-与-java-ffmpanama)
7. [路线 D：sidecar 进程 / 本地 IPC](#7-路线-dsidecar-进程--本地-ipc)
8. [Rust 侧工程实践](#8-rust-侧工程实践)
9. [Kotlin / Compose 侧工程实践](#9-kotlin--compose-侧工程实践)
10. [Windows / Linux 跨平台差异清单](#10-windows--linux-跨平台差异清单)
11. [打包、分发与 CI/CD](#11-打包分发与-cicd)
12. [安全、稳定性与可观测性](#12-安全稳定性与可观测性)
13. [测试策略与验收清单](#13-测试策略与验收清单)
14. [踩坑速查表（症状 → 根因 → 解法）](#14-踩坑速查表症状--根因--解法)
15. [建议的落地路线图](#15-建议的落地路线图)
16. [参考资料与延伸阅读](#16-参考资料与延伸阅读)
17. [附录：JNI 名称修饰速查](#17-附录jni-名称修饰速查)

---

## 1. 一页速览：结论先行

### 1.1 最重要的事实

- **Compose Multiplatform for Desktop 只跑在 JVM 上**（不是 Kotlin/Native）。所以「Kotlin 前端 ↔ Rust 后端」本质是 **JVM ↔ native** 的桥接问题。
- 只有两种根本形态，其他都是变体：
  1. **进程内 FFI**：Rust 编成 `.dll` / `.so`（`cdylib`），由 JVM 加载，通过 JNI / JNA / UniFFI / Java FFM 调用。**快、低延迟，但 Rust 崩溃 = 整个应用崩溃。**
  2. **进程外 sidecar**：Rust 编成独立 exe，由 Kotlin 用 `ProcessBuilder` 拉起，通过 stdio / 本地 socket / gRPC 通信。**隔离好、可重启、可独立升级，但有序列化与进程管理成本。**
- **默认推荐**：`UniFFI`（结构化类型 + `suspend` 异步 + 自动生成 Kotlin 绑定，底层 JNA）作为主 bridge；对「可能崩溃、需要重启、依赖独立运行时、CPU 重」的模块，再拆一个 **stdio JSON-RPC sidecar**。只有极热路径（每秒数万次小调用、零拷贝大块数据）才考虑 **raw JNI**。

### 1.2 方案对比速览（细节见第 3 章）

| 方案 | 延迟/吞吐 | 类型安全 | 手工量 | 崩溃隔离 | 最适合 |
|---|---|---|---|---|---|
| raw JNI（`jni` crate） | 最高 | 无编译期检查（运行时炸） | 大（unsafe + 手写签名） | ❌ | 极热路径、大 buffer 零拷贝、已有 JNI 经验 |
| JNA 直连 | 中 | 弱（靠手写 interface） | 中 | ❌ | 少量 C ABI 函数、原型 |
| **UniFFI** | 中（走 JNA） | ✅ 自动生成 | 小 | ❌ | **默认选择**：rich types、async、错误映射 |
| Java FFM（Panama，JDK 22+） | 高 | 中（手写 FunctionDescriptor） | 中 | ❌ | 想彻底不用 JNI；代价：与 Hot Reload 冲突（要求 Java ≤ 21） |
| **sidecar（stdio JSON-RPC）** | 中低（序列化） | 协议自定 | 中 | ✅ | 隔离、可重启、子进程崩溃不影响 UI |
| 本地 gRPC / HTTP | 中 | ✅（protobuf） | 中 | ✅ | 已有多语言契约、需要流式/双向流 |

### 1.3 五条铁律（记住这五条，能少走 80% 弯路）

1. **绝不让 Rust panic 穿过 FFI 边界**：Rust 1.81 起 panic 跨 `extern "system"` 会直接 abort 进程。每个导出函数入口都要 `catch_unwind` / 用 `jni` 0.22 的 `with_env` 包住；`profile.release.panic = "abort"` 会让 `catch_unwind` 彻底失效，要么接受 abort，要么用 `panic = "unwind"`。
2. **绝不在 UI 主线程做阻塞 FFI**：Compose Desktop 的 UI 线程是 Swing EDT；`Dispatchers.Main` 要靠 `kotlinx-coroutines-swing` 才有。所有调用放到 `Dispatchers.IO`/自建线程池，结果再 `withContext(Dispatchers.Main)` 回主线程刷状态。
3. **绝不让 JVM 去 free Rust 的内存，也不让 Rust 去 free JVM 的内存**：跨边界只传「句柄（`jlong`）」或「拷贝过的字节」，配一个成对的 `destroy/free` 导出函数；谁分配谁释放。
4. **绝不在打包后才发现 native 库找不到**：`run` 能跑 ≠ 安装包能跑。把 `.dll/.so` 放 `appResourcesRootDir` 的 `windows-x64/`、`linux-x64/`，运行时从 `System.getProperty("compose.application.resources.dir")` 取绝对路径再 `System.load(...)`；发布前必须 `runDistributable`/安装到干净机器验证。
5. **绝不假设另一个平台的行为**：Windows 换行/路径/控制台/杀软、Linux 的 glibc 版本/字体/X11(XWayland)/大小写敏感，是两类完全不同的坑。CI 必须在两个 OS 上各自构建，不能交叉打包（jpackage 不支持跨平台）。

### 1.4 第一周就做的 8 件事（验收清单）

- [ ] 用本仓库版本（Kotlin 2.5.0 + CMP 1.13.0）跑通 `./gradlew :desktopApp:run` 的 Hello World。
- [ ] `./gradlew :desktopApp:createDistributable` 在本机成功；再试 `packageMsi`（Windows）/ `packageDeb`（Linux）。
- [ ] 新建 `rust/` Cargo workspace；先写一个纯 Rust `add(i32,i32)->i32`，再给它加 UniFFI `#[uniffi::export]`。
- [ ] 生成 Kotlin 绑定、加入 Gradle、在 `desktopApp` 里调用成功（先 debug，不打包）。
- [ ] 把 `.dll/.so` 放入 `appResourcesRootDir/<os>-<arch>/`，用 `compose.application.resources.dir` 加载，`runDistributable` 验证。
- [ ] 在 GitHub Actions 上分别用 windows-latest / ubuntu 跑 `packageMsi` / `packageDeb`，上传 artifact。
- [ ] 加 `--enable-native-access=ALL-UNNAMED`（JDK 24+ 的 JEP 472 警告）到 `jvmArgs`。
- [ ] 写 1 个 JVM 侧集成测试：加载真实 native 库，调用每个导出函数一次（JNI 没有编译期签名检查，只能靠测试）。

---

## 2. 版本、平台与兼容性基线（含本仓库体检）

### 2.1 截至 2026-12 的关键版本

| 组件 | 版本 / 事实 | 出处 |
|---|---|---|
| Kotlin | **2.5.0**（2026-12-15 发布）；KGP 同版本号 | [What's new in Kotlin 2.5.0](https://kotlinlang.org/docs/whatsnew25.html) |
| Compose Multiplatform | **1.13.0**（2026-11-30）；基于 Jetpack Compose 1.13.0 | [What's new in CMP 1.13.0](https://kotlinlang.org/docs/multiplatform/whats-new-compose-113.html) |
| Compose 组件坐标 | runtime/ui/foundation/material：`org.jetbrains.compose.*:1.13.0`；**material3：`org.jetbrains.compose.material3:material3:1.13.0`（基于 Jetpack Material3 1.5.0）**；lifecycle `org.jetbrains.androidx.lifecycle:*:2.11.0`；navigation `2.10.0` | 同上 |
| kotlinx-coroutines | 本仓库 1.11.0 | `gradle/libs.versions.toml` |
| Kotlin 2.5.0 支持的 Gradle | **8.14 – 9.8.1（fully supported）**；AGP 8.8.2–9.4.1；Xcode 27.0 | [KMP compatibility guide](https://kotlinlang.org/docs/multiplatform/multiplatform-compatibility-guide.html) |
| Compose Desktop 的最低 JDK | **运行 ≥ JDK 11**（Skia 内存管理依赖）；**jpackage 打包 ≥ JDK 17** | [Compatibility and versions](https://kotlinlang.org/docs/multiplatform/compose-compatibility-and-versioning.html) |
| Compose 1.13 支持的平台 | Windows 10（x86-64、arm64）；Linux Ubuntu 20.04（x86-64、arm64）；**只支持 64 位** | 同上 |
| Compose Hot Reload | 要求 Kotlin ≥ 2.1.20，**JVM target 必须兼容 Java 21 或更早**；需要 JetBrains Runtime | [Compose Hot Reload](https://kotlinlang.org/docs/multiplatform/compose-hot-reload.html) |
| AppCDS / AOT 启动优化（1.13 新） | `AppCdsAuto` ≥ JDK 19；`AppCdsPrebuild` ≥ JDK 21；`AotPrebuild` ≥ JDK 25（建议 JBR 25） | [Native distributions](https://kotlinlang.org/docs/multiplatform/compose-native-distribution.html#improving-startup-time-with-appcds-and-aot) |
| Rust | `jni` 0.22.2+（0.22.0/0.22.1 已 yanked；MSRV 1.85）；`uniffi` 0.32.2（2026-09） | crates.io / [uniffi CHANGELOG](https://github.com/mozilla/uniffi-rs/blob/main/CHANGELOG.md) |

### 2.2 版本兼容性要点（官方原话整理）

- **「Compose Multiplatform 的最新版总是兼容最新 Kotlin，不需要手动对齐。」** 但 Compose Compiler Gradle 插件 `org.jetbrains.kotlin.plugin.compose` **必须与 Kotlin 插件同版本**。
- CMP 1.8.0 起 UI 框架完全切到 K2：**至少 Kotlin 2.1.0**；面向 iOS / web 的激进特性建议 Kotlin 2.2.20+。
- 1.13.0 起：**Kotlin/Native 最低 2.4.0、Kotlin/JS、Wasm 最低 2.4.20**；**Skottie 不再随 Skiko 核心二进制分发**（要用需加 `org.jetbrains.skiko:skiko-skottie` + 桌面加 `skiko-skottie-awt-runtime-all`）。
- **1.10.0 起 `compose.runtime` / `compose.ui` / `compose.material3` 等 Gradle 依赖别名被弃用**：要显式写 Maven 坐标到 version catalog（本仓库已照做）。网上旧教程里的 `implementation(compose.runtime)`、`implementation(compose.desktop.currentOs)` 照抄会得到 deprecation 警告，且 `currentOs` 未来会被移除（官方提示改用 `ui-skiko` 提供的 Skiko runtime fat jar）。
- **Kotlin 2.5.0 起 `withJava()` 直接是编译错误**（Gradle 9 起也是 error）：Java 源码放 `src/jvmMain/java`、`src/jvmTest/java`，不要写 `jvm { withJava() }`。本仓库没有用，不受影响。
- Kotlin 2.5.0 起 `androidTarget` 的旧 AGP 集成被无条件标 deprecation，官方推荐转 `com.android.kotlin.multiplatform.library` —— **本项目没有 Android target，可忽略**。
- 生命周期/ViewModel 的坐标有两套：官方 CMP 文档用 `org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0`；Jetpack 的 `androidx.lifecycle:*` 从 2.8.0 起也支持 KMP。**不要混用两套坐标的同一 artifact**，以解析成功、没有 conflict 为准（本仓库用的是 `androidx.lifecycle` 2.11.1）。 
- 自 1.12.2 起，Compose 资源库要求加 `google()` 仓库，否则会报 `Could not find androidx.annotation:annotation` / `org.jetbrains.compose.collection-internal:collection`。本仓库 `settings.gradle.kts` 里已经有 `google()`。

### 2.3 本仓库当前配置的体检（只读结论，不改文件）

| 项目 | 现状 | 点评 / 建议 |
|---|---|---|
| `gradle/libs.versions.toml` | Kotlin 2.5.0、CMP 1.13.0、Material3 1.13.0、lifecycle 2.11.1、coroutines 1.11.0 | 全是 2026-12 的最新稳定线，互相匹配。**OK** |
| Gradle wrapper | **9.9.3** | Kotlin 2.5.0 官方「fully supported」上限是 **9.8.1**。9.9.3 超过了一格——如果看到 KGP 的 “not fully supported” 警告属于预期；建议要么降级 wrapper 到 9.8.1，要么接受并关注告警。 |
| `org.gradle.configuration-cache=true` | 已开启 | CMP 1.13 的新任务大多已适配，但 **自定义的 Cargo Gradle 任务必须写对**：用 `ExecOperations` 注入 + `@InputFile/@OutputDir` 懒绑定，不要在 task action 里用 `project`。否则 configuration cache 报错。 |
| daemon toolchain | `gradle/gradle-daemon-jvm.properties`：Azul **JDK 21** | 正好 ≤ Java 21，**Compose Hot Reload 可用**。想用 FFM（JDK 22+ API）就得另配 JDK（届时 Hot Reload 不可用）。 |
| 依赖方式 | 已用显式坐标（非 `compose.*` 别名） | 符合 CMP 1.10+ 方向。 |
| `desktopApp/build.gradle.kts` | `targetFormats(Dmg, Msi, Deb)`、`packageName = "com.hamster.mutiplatform"`、`packageVersion = "1.0.0"` | ① `Dmg` 是 macOS，Windows/Linux 上这些 task 会被跳过，建议改为 `Msi, Deb`（可选 `Rpm, Exe`）。② `packageName` 直接用了包名风格的字符串：Windows 开始菜单/安装目录名会显示成这个，建议改为产品名 `Mutiplatform`，产品标识用 `upgradeUuid`/Linux 的 `linux.packageName` 区分。③ 没有 `iconFile`，会用默认 Kotlin 图标 → 要配 `.ico` / `.png`。④ 没有设 `upgradeUuid`（MSI 升级会随 app 名变化而断）。 |
| 没有 `compose.desktop.currentOs` 依赖 | 依赖里只有 `compose.ui` 等显式坐标 | 这是 CMP 1.10+ 新模板的写法（`currentOs` 已弃用）。如遇到缺 `skiko` 类的错误，优先加 `org.jetbrains.compose.ui:ui-skiko:1.13.0` 这类显式坐标，而不是回退弃用别名。 |
| `desktopApp` 的 `jvmArgs` | 未配置 | 用 JNI/FFM 后要加 `--enable-native-access=ALL-UNNAMED`（JDK 24+）；建议加 `-Dfile.encoding=UTF-8`。 |
| `shared` 的 `jvm()` target | 只有 `jvm()` | 可以。**`commonMain` 里不能用 `java.*`**；FFI 相关代码写在 `jvmMain` 或 `desktopApp`，用 `expect/actual` 暴露给 commonMain。 |
| Rust 目录 | 还没有 | 建议 `rust/core`（纯逻辑，无 FFI 依赖） + `rust/ffi`（cdylib 薄壳） + 可选 `rust/server`（sidecar）。 |
| `local.properties` | Android SDK 路径 | 已在 `.gitignore`。desktop-only 项目里留着无害。 |
| `gradle.properties` | `-Dfile.encoding=UTF-8` | 只影响 Gradle daemon，**不影响最终 app 的 JVM**；应用侧还要在 `jvmArgs` 里设。 |

---

## 3. 架构选型：in-process FFI 还是 sidecar

### 3.1 推荐的代码分层

```
desktopApp/                       ← 入口：main() = application { Window { App() } }
  src/main/kotlin/.../main.kt

shared/ (Kotlin Multiplatform)
  commonMain/                     ← 纯 UI + 状态 + 接口（无 java.*）
    ui/  screen/  viewmodel/
    BackendGateway.kt             ← interface BackendGateway（好注入、好 Fake、好测试）
  jvmMain/                        ← 真正的 native 适配器
    bridge/UniffiBackend.kt
    bridge/NativeLoader.kt
    bridge/ErrorMapping.kt

rust/  (Cargo workspace)
  core/       ← 纯 Rust 业务逻辑：不依赖 JNI / UniFFI
  ffi/        ← cdylib 薄壳：只做类型转换、错误映射、panic 拦截
  server/     ←（可选）sidecar 的 main.rs（tokio + JSON-RPC）
```

**铁律**：Composable 里不直接调用 FFI；统一走 `ViewModel → Repository → BackendGateway → adapter`。
`BackendGateway` 放 `commonMain`，用 `FakeBackendGateway` 渲染 Preview / 单测；这样 UI 层不需要 native 库也能测。

### 3.2 六种集成方案的详细对比

| 维度 | raw JNI（`jni` crate） | JNA 直连 | UniFFI | Java FFM（Panama） | sidecar（stdio） | 本地 gRPC / HTTP |
|---|---|---|---|---|---|---|
| 机制 | JVM 原生 `native` 方法，手写 `Java_*` 或 `RegisterNatives` | JNA 反射调 C ABI 函数 | Rust 注解 → 生成 Kotlin（内部 JNA） | `java.lang.foreign.Linker` downcall | 子进程管道 | HTTP/2 + protobuf |
| 首次接入成本 | 高 | 低 | 中（一条命令生成） | 中 | 中 | 高 |
| 每次调用开销 | 最低（可忽略） | 中（反射/装箱） | 中（JNA） | 低 | 高（序列化+IPC） | 最高 |
| 大块数据 | `DirectByteBuffer` 零拷贝 | `Memory`/`Pointer` 拷贝 | RustBuffer 拷贝 | `MemorySegment` | 拷贝 | 拷贝 |
| 类型安全 | 无 | 无 | **强**（Record/Enum/Error） | 弱-中（手写 descriptor） | 取决于 schema | 强（proto） |
| async / 流 | 自己写回调 | 自己写回调 | `async fn → suspend fun` | 自己写 | 天然支持推送 | 天然支持 streaming |
| 崩溃隔离 | ❌ 一起崩 | ❌ 一起崩 | ❌ 一起崩 | ❌ 一起崩 | ✅ 子进程可重启 | ✅ |
| 调试难度 | 高（段错误/静默） | 中 | 低 | 中 | 中（两进程） | 中 |
| 打包额外物 | `.dll/.so` | `.dll/.so` + jna jar | `.dll/.so` + jna jar | `.dll/.so` | 第二个 exe | 第二个 exe |

### 3.3 决策树

- **接口是「很多结构化对象 + 枚举 + 错误 + 异步」** → **UniFFI**（默认）。
- **接口只有一两个 C 函数，或只是简单回调** → JNA 直连（别为它引入整套 UniFFI）。
- **同进程、微秒级、每秒上万次小调用，或大块内存要零拷贝** → raw JNI（或 FFM）。
- **模块可能崩溃、要独立重启、依赖自己的运行时（如 Python/Node）、CPU 很重** → **sidecar**。
- **需要多语言客户端、需要 streaming/双向流** → gRPC（tonic + grpc-kotlin）。
- **只从 Kotlin 调 Rust，不需要其它语言** → 不要一上来就选 gRPC，stdio JSON 足够。

> 经验：**热路径用 UniFFI 够快**（JNA 每次调用大约 µs 级，普通 UI 操作无感）；真到了瓶颈再对单个函数换 raw JNI，接口层保持不变。
> 官方 `jni` crate 文档/rust-jni 指南也给出过同样建议：**小接口 + 热数据路径用 raw `jni`；API 在增长、类型丰富或要支持第二平台时用 UniFFI**；而且「不要在同一个类上混用两种风格」。

### 3.4 不推荐的路线（省得弯路）

- **Kotlin/Native cinterop**：Compose Multiplatform 的桌面 target 只有 JVM；Kotlin/Native 的 cinterop 是 iOS / native 用的，这套技术栈里用不上。
- **GraalVM native-image**：CMP Desktop 在 GraalVM native image 上属于极客实验（社区报告字体加载、HiDPI 在非 JBR 的 JVM 上都不行）；第一版别碰。等有成熟方案再说。
- **Compose for Web（Wasm）塞进 Tauri 壳**：社区有“Compose + Tauri 减小体积 10 倍”的 hack，但那等于换了整个前后端体系，不是本主题的“Kotlin + Compose 桌面端”。如果要做，另立项目评估。
- **用 `JNI` 把 Rust 当“数据库”一样逐条查询**：跨边界调用不要做成 query-by-query；要批量、流式或句柄化。

---

## 4. 路线 A：UniFFI（默认推荐）

> 官方仓库：[mozilla/uniffi-rs](https://github.com/mozilla/uniffi-rs) · 手册：`docs/manual` · 版本：0.32.2（2026-09-22）

### 4.1 它是什么

UniFFI 用 Rust 的 proc-macro（`#[uniffi::export]`、`#[derive(uniffi::Record)]` 等）在编译产物里嵌入接口元数据，再由 `uniffi-bindgen` 从 **编译好的动态库** 里读出元数据、生成 Kotlin 绑定（还有 Swift/Python/Ruby）。
生成的 Kotlin 代码通过 **JNA** 调 C ABI —— **你不需要写一行 JNI**。它帮你处理：`String`/`Vec`/`Option`/`Result` 的封送、对象引用计数（RAII）、错误 → Kotlin exception、async → `suspend fun`。

**编译/运行依赖（官方 Gradle 文档）**：
- `net.java.dev.jna:jna` **≥ 5.12.0**
- `org.jetbrains.kotlinx:kotlinx-coroutines-core` **≥ 1.6**（有 async 时）
- **上游 UniFFI 的 Kotlin 绑定是 JVM 的**，依赖 JNA。**多平台 commonMain 共用** 需要第三方 fork：[UbiqueInnovation/uniffi-kotlin-multiplatform-bindings](https://github.com/UbiqueInnovation/uniffi-kotlin-multiplatform-bindings)（非官方，谨慎评估）。本项目 Desktop-only，用官方 JVM 绑定即可。

### 4.2 最小可跑步骤（照着做）

**① Rust crate（`rust/ffi/Cargo.toml`）**

```toml
[lib]
crate-type = ["cdylib", "rlib"]     # cdylib 给 JVM 加载；rlib 让别的 Rust crate 能用

[dependencies]
uniffi = { version = "0.32", features = ["cli"] }
thiserror = "2"

[build-dependencies]
uniffi = { version = "0.32", features = ["build"] }

[[bin]]
name = "uniffi-bindgen"
path = "src/bin/uniffi-bindgen.rs"
```

`src/bin/uniffi-bindgen.rs`：

```rust
fn main() { uniffi::uniffi_bindgen_main() }
```

**② Rust 接口（`src/lib.rs`）**

```rust
uniffi::setup_scaffolding!();          // 必须：生成 scaffolding（忘了它 bindgen 就找不到元数据）

#[derive(uniffi::Record)]
pub struct Greeting { pub text: String }

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum CoreError {
    #[error("not found: {0}")]
    NotFound(String),
}

#[uniffi::export(async_runtime = "tokio")]   // async 依赖 tokio 时这样写
pub async fn greet(name: String) -> Result<Greeting, CoreError> {
    Ok(Greeting { text: format!("Hello, {name}") })
}
```

`uniffi.toml`（和 Cargo.toml 同级）：

```toml
[bindings.kotlin]
package_name = "com.hamster.mutiplatform.bridge"
cdylib_name = "mutiplatform_core"    # 生成代码里的库名；不要加 lib/前缀/.so
```

**③ 生成绑定（在 `rust/` 里跑）**

```bash
cargo build --release
cargo run --bin uniffi-bindgen -- generate \
  --library target/release/mutiplatform_core.dll \
  --language kotlin --out-dir ../build/generated/uniffi
# Linux: target/release/libmutiplatform_core.so（Windows 没有 lib 前缀）
```

> 官方手册原话是「probably `.dylib` on mac, good luck with `.dll`!」——Windows 的库名就是 `mutiplatform_core.dll`（无 `lib` 前缀）。
> 也可以不传 `--library` 而传 UDL 文件（老式 UDL 模式已 deprecated），**推荐 `--library`**，从编译好的库读元数据，不会和代码漂移。

**④ Gradle 接线（`desktopApp/build.gradle.kts`）** — 要点：

```kotlin
dependencies {
    implementation("net.java.dev.jna:jna:5.12.0")        // JNA ≥ 5.12
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
}

val uniffiOut = layout.buildDirectory.dir("generated/uniffi")
val cargoBuild by tasks.registering(Exec::class) { /* 省略：cargo build --release */ }
val uniffiBindgen by tasks.registering(Exec::class) {
    dependsOn(cargoBuild)
    // cargo run --bin uniffi-bindgen -- generate --library <built lib> --language kotlin --out-dir <uniffiOut>
}
kotlin.sourceSets["main"].kotlin.srcDir(uniffiOut)   // 让生成文件参与编译
```

> 用 Gradle 8.14+/9 的 **configuration cache 兼容** 写法：自定义 `DefaultTask` + `@InputFile` / `@OutputDirectory` + 注入 `ExecOperations`（见第 11 章示例），不要用 `Project.exec {}` 或在执行期读 `project`。

**⑤ 让 JVM 找到库**

- 开发期：`./gradlew :desktopApp:run` 的 jvmArgs 加 `-Djna.library.path=<rust/target/release>`（JNA 的搜索属性，不是 `java.library.path`）。
- 打包期：把 `.dll/.so` 放 `appResourcesRootDir/windows-x64/`、`linux-x64/`，运行时：
  ```kotlin
  val dir = System.getProperty("compose.application.resources.dir")
  System.setProperty("jna.library.path", File(dir, "native").absolutePath)
  // 或在生成代码里已支持的覆盖属性（UniFFI 生成的 findLibraryName 会查）：
  // System.setProperty("uniffi.component.<componentName>.libraryOverride", absolutePath)
  ```
  要在第一次调用生成函数**之前**设置。

### 4.3 async / 错误 / 回调

- Rust `async fn` → Kotlin `suspend fun`。**Kotlin 侧驱动 future**：它 poll，Rust 唤醒；不需要 Rust 侧 executor。但用到 tokio 的东西必须写 `#[uniffi::export(async_runtime = "tokio")]`（否则你会看到 “no reactor running”）。
- `Result<T, E>` → 抛 Kotlin 异常（`E` 会生成异常类）；`#[derive(uniffi::Error)]` 的枚举可以是 `enum`。
- `#[uniffi::export(with_foreign)] trait Listener { fn on_event(&self, ...) }` → Kotlin 传一个实现对象。回调从 Rust 线程进入 → 回调实现必须是线程安全的；**不要做重活**，用 `Channel`/`MutableSharedFlow` 转成事件流。
- 对象：`#[uniffi::export] impl Foo { ... }` 生成 Kotlin `Foo`（内部 `Arc<Foo>`），有引用计数。

### 4.4 UniFFI 踩坑清单

- **`uniffi` crate 与 `uniffi-bindgen` 版本必须对齐**：同 workspace 用 `cargo run --bin uniffi-bindgen`，不要一个 0.32 一个 0.31。`uniffi` 的 CHANGELOG 有多次 breaking changes（0.32.0 改过 `[ByRef] bytes` 的 &[u8]、async primary constructor 等等）。
- **忘了 `uniffi::setup_scaffolding!()`** → `uniffi-bindgen generate --library` 报 "no metadata" / 找不到符号。
- **`--library` 必须指向刚编出的 cdylib**（debug 就传 `target/debug/...`），别传过期文件；改了 Rust API 记得重跑 bindgen，否则 Kotlin 用的是旧接口。
- **生成文件别手改**；建议生成到 `build/generated` 并每次 build 由 task 更新；如果 checked-in，要当作「构建产物」管理。
- **JNA 找不到库**：`UnsatisfiedLinkError: ... unable to load library 'mutiplatform_core'` 的常见原因：`cdylib_name` 和实际文件名不符（Windows 无 lib 前缀，Linux 有）、`jna.library.path` 没设、架构不对（x64 JVM 加载了 arm64 的 .so）。检查 `jna.nosys=true` 时它只按 `jna.library.path` 找。
- **JNA 会从 jar 里解 `libjnidispatch` 到临时目录**：锁死的系统/受限环境里可能失败；可通过 `jna.boot.library.path` 指到事先放好的原生 lib，或用 `jna.nosys` 相关配置。打包后先在干净机器测。
- **UniFFI 的生成代码要求 Kotlin 版本别太旧**（一般跟当前 Kotlin 即可）；对 `UInt` 等 unsigned 有过实验性告警（老版本问题）。
- **`#[uniffi::export]` 的签名里不要用无生成支持的类型**（复杂泛型、闭包/lifetime 等）→ 在编译或 bindgen 阶段报错，改 DTO。
- **性能**：每个 `Record` 都要过 JNA 封送 → 大数据用 `Vec<u8>` 一次搬运，不要圆环式的小对象。若一个调用 ≥ 几十 µs，先测再优化。
- **异常里可能带内部信息**：默认错误转异常会把 `Display` 文案给用户日志；别把路径/密钥拼进错误消息（安全）。

---

## 5. 路线 B：raw JNI（jni crate）

> 主要依据：[jni 0.22.3 文档](https://docs.rs/jni/0.22.3/jni/index.html)、[rust-jni 实战清单](https://github.com/po4yka/rust-skills/blob/6da5bf398a8c06b9114a6d417cf7adb44a3eb841/skills/rust-jni/SKILL.md)、[jni-rs 仓库](https://github.com/jni-rs/jni-rs)

### 5.1 什么时候用

- 超热路径，JNA/UniFFI 的每毫秒开销不能接受；
- 需要 `DirectByteBuffer` 零拷贝、传文件描述符等「动手」；
- 已有 C ABI 的库要薄薄包一层。

### 5.2 版本地雷

- `jni` **0.22 的 API 与 0.21 不兼容**（`JNIEnv` → `EnvUnowned`→`Env`（`with_env`）、`JClass` 等变成带 lifetime 的强类型、`native_method!` 宏等）。**锁定版本先看 `cargo tree --locked --target all -i jni --depth 0`**；**0.22.0 / 0.22.1 已 yanked（有 soundness 问题）**，用 **0.22.2+**（MSRV 1.85）。
- 一个进程里出现两个 `jni` 版本 → 它们的 `JavaVM::singleton()` / attach 状态不共享 → 用 `cargo tree -d` 查并升级对齐。

### 5.3 Kotlin 侧

```kotlin
package com.hamster.mutiplatform.bridge

object NativeCore {
    init { System.loadLibrary("mutiplatform_native") }   // 会找 mutiplatform_native.dll / libmutiplatform_native.so
    external fun nativeCreate(configJson: String): Long
    external fun nativeGreet(handle: Long, name: String): String
    external fun nativeDestroy(handle: Long)
}
```

- 顶级函数（top-level `fun`）在 JVM 上属于 `FileKt` 类（文件名 + `Kt`）；`object` 内 `external fun` 是**实例方法**（第二个参数是 `jobject`，不是 `jclass`）——签名不对就 `UnsatisfiedLinkError: No implementation found (... tried Java_...)`。用 `@JvmStatic` / 类里的 static external 可变成静态方法。
- 装库只有一次：`System.loadLibrary` 会抛 `UnsatisfiedLinkError`，建议在 `NativeLoader` 里 try/catch 转成可读的启动错误弹窗。

### 5.4 Rust 侧（0.22 风格的最小骨架）

```rust
use jni::objects::{JClass, JString};
use jni::sys::{jlong, jstring};
use jni::{Env, EnvUnowned};

#[unsafe(no_mangle)]                         // Rust 2024 必须 #[unsafe(no_mangle)]
pub extern "system" fn Java_com_hamster_mutiplatform_bridge_NativeCore_nativeGreet<'local>(
    mut unowned: EnvUnowned<'local>,         // 第一个参数：JNIEnv 指针（0.22 的 FFI-safe 包装）
    _this: JClass<'local>,                   // 若是 static 方法；实例方法这里是 JObject
    name: JString<'local>,
) -> jstring {
    let out = unowned.with_env(|env| -> jni::errors::Result<()> {
        let s: String = name.mutf8_chars(env)?.to_str().into_owned();   // MUTF-8！用 helper
        let _ = s;
        Ok(())
    });
    out.resolve::<jni::errors::ThrowRuntimeExAndDefault>()
}
```

**更推荐用宏**：`jni::native_method!` \| `jni::jni_mangle!` \| `jni::bind_java_type!` —— 让签名/描述符在编译期被检查，还会自动加 `catch_unwind` 的 panic 防护和错误策略（`ThrowRuntimeExAndDefault`）。

**`JNI_OnLoad` 一次性注册**（把方法名 mismatch 的失败前移到库加载时）：

```rust
use std::ffi::c_void;
use std::panic::{catch_unwind, AssertUnwindSafe};
use jni::sys::{jint, JNI_ERR, JNI_VERSION_1_6};
use jni::{JavaVM, NativeMethod, native_method};

const NATIVE_GREET: NativeMethod = native_method! { fn native_greet(s: JString) -> jstring };

#[unsafe(no_mangle)]
extern "system" fn JNI_OnLoad(raw_vm: *mut jni::sys::JavaVM, _: *mut c_void) -> jint {
    let r = catch_unwind(AssertUnwindSafe(|| -> jni::errors::Result<()> {
        let vm = unsafe { JavaVM::from_raw(raw_vm) };
        vm.with_local_frame(16, |env| -> jni::errors::Result<()> {
            let class = env.find_class(jni::jni_str!("com/hamster/mutiplatform/bridge/NativeCore"))?;
            unsafe { env.register_native_methods(&class, &[NATIVE_GREET])?; }
            Ok(())
        })
    }));
    match r { Ok(Ok(())) => JNI_VERSION_1_6, _ => JNI_ERR }
}
```

> 注意：`JavaVM` 在 0.22 里**不能按值**做 `JNI_OnLoad` 的参数（`improper_ctypes_definitions` 会报警）；要用 `*mut jni::sys::JavaVM` 再 `JavaVM::from_raw` 还原。

### 5.5 JNI 十条必守规则（踩坑重灾区）

1. **`extern "system"`，不是 `extern "C"`**（32 位 Windows 的 JVM 上调用约定不同；64 位恰好一样）。
2. **panic 不能过界**：Rust 1.81+ 的 `extern "system"` 里 panic 会 abort。用 `EnvUnowned::with_env` / `native_method!` 的守卫；**若 `[profile.release] panic = "abort"`，任何 `catch_unwind` 都无效**（直接 abort，无日志）。要 catch 就用 `panic = "unwind"` + 守卫，并加 panic hook 写日志。
3. **Java 异常处于 pending 状态时，不要再做任何 JNI 调用**（除例外列表）。`call_*` 返回 `Err(JavaException)` 要 `?` 交给 `resolve`；不要 `let _ = ...` 吞掉，更不要 `.ok()`。
4. **Local Reference 只有 16 个保证**：循环里每次 `NewString`/`NewObject` 都会占一个。用 `env.with_local_frame(capacity, |env| ...)` 包循环体；跨调用保存的对象必须 `NewGlobalRef`。
5. **不要把 `JNIEnv` / local ref 存到调用之外**（尤其 async `.await`、`tokio::spawn`、线程之间）；要保存的只有 `JavaVM`（可以 `clone`）+ `GlobalRef`。
6. **Rust 自建线程要 attach**：`JavaVM::attach_current_thread...`。**桌面 JVM 退出会等所有已 attach 的非 daemon 线程** → 程序退出时挂住：`Runtime::shutdown_timeout(...)` + join 线程，或使用能 detach 的 API。Android 不受这个影响，但桌面会。
7. **Rust 线程里 `FindClass` 可能用错 ClassLoader**：JNI_OnLoad 里缓存好 class / method id / global ref（桌面 classpath 场景通常可用，但缓存总是更快）。
8. **`DirectByteBuffer` 的地址在 GC 后失效**：Rust 持有期间必须持有一个 global ref 指向那个 buffer。
9. **字符串是 MUTF-8（modified UTF-8）不是 UTF-8**：用 `jni` crate 的 `mutf8_chars` / `JString::from_str` 等 helper；自己 `CString` 拷贝可能因 `\0`/代理对炸。
10. **数组/字节数组是拷贝**：`convert_byte_array` 等会复制；热路径优先 `DirectByteBuffer` / 传 fd；`JByteArray` 只用于控制面。

### 5.6 JDK 24+ 的限制与警告（JEP 472）

- JDK 24 起，`System.load` / `loadLibrary`、JNI 调用、FFM 调用都会在 stderr 打警告：`WARNING: A restricted method in java.lang.System has been called ... Use --enable-native-access=ALL-UNNAMED`。**未来版本会从警告变成直接抛 `IllegalCallerException`**。
- 解决：在 `compose.desktop { application { jvmArgs += listOf("--enable-native-access=ALL-UNNAMED") } }`；`run` 任务也要（Compose 插件的 `jvmArgs` 会带到 run）。
- 同时也给 `java` 命令行加 `--enable-native-access=ALL-UNNAMED`（用 `java -jar` 时）。用 jpackage 生成启动器时 jvmArgs 会写入 `.cfg`。

### 5.7 构建配置

```toml
[lib]
crate-type = ["cdylib"]          # JVM 只能加载动态库；staticlib 没用

[profile.release]
opt-level = 3
lto = "fat"
codegen-units = 1
panic = "unwind"                  # 想 catch_unwind 就必须 unwind；要 abort 就别指望守卫
strip = "symbols"                 # 或 "debuginfo"
```

- 别把 `panic = "abort"` 与 `catch_unwind` 混用（见上）。
- 记得 `rustc` 的 `-C target-feature=+crt-static`（Windows MSVC 默认依赖 VCRUNTIME140.dll → 给用户省安装 VC redist，可考虑静态 CRT）。
- Linux 的依赖 .so 找 `$ORIGIN` → `-C link-arg=-Wl,-rpath,$ORIGIN`。
- `#[no_mangle]` 的符号导出完记得用 `nm -D` / `dumpbin /exports` 核对。

### 5.8 JNI 调用性能提醒

- 每次 `GetMethodID`/`FindClass`/`GetFieldID` 都是有成本的：**缓存成 `static OnceLock<JMethodID>`（或 JNI_OnLoad 里缓存）**。
- 批处理 > 逐条调用：一次传数组/字节，不要 N 次往返。
- 能用 primitive 就别 return 对象。
- 多线程调用同一 env 不行：JNIEnv 是线程局部的。

---

## 6. 路线 C：JNA 直连 与 Java FFM（Panama）

### 6.1 JNA 直连（不走 UniFFI）

适合：只有几个 C 函数；或原型验证。

```kotlin
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer

interface CoreLib : Library {
    fun core_add(a: Int, b: Int): Int
    fun core_greet(name: String): Pointer?
    fun core_free(p: Pointer)
}
val lib = Native.load("mutiplatform_core", CoreLib::class.java)
```

```rust
#[unsafe(no_mangle)]
pub extern "C" fn core_add(a: i32, b: i32) -> i32 { a + b }
```

踩坑：

- **C ABI 之上的类型不匹配不会编译报错，直接段错误**。写一个「每个函数都调一次」的集成测试；结构体布局用 `#[repr(C)]` + JNA `Structure`（`@FieldOrder`），对齐要一致（`Structure.Alignment`）。
- **类型宽度**：C 的 `long` 在 Windows 是 **32 位**（LLP64），Linux 是 64 位（LP64）。用 `i32/i64` 固定宽度，别用 `c_long` 跨平台猜。
- **字符串编码**：JNA 默认用平台编码（Windows 中文可能是 GBK）。传 UTF-8 最稳：用 `ByteArray`/`Memory` 显式 UTF-8 编码 + 长度，别直接用 `String` ↔ `const char*`（或在 JVM 启动参数设 `-Djna.encoding=UTF-8`，但全局）。
- **回调**：`Callback` 接口。JNA 在非 Java 线程回调时要 attach/detach，开销大（官方 uniFFI gradle 文档也建议 Rust 线程里 `AttachCurrentThread`，否则 JNA 每次都要 attach/detach，很重）。
- 返回 Rust 分配的字符串：要提供 `free` 函数，JNA 侧用 `Pointer` 读 bytes 后再调 free——不能让 JVM GC 去 free 它。
- 性能：接口映射（interface mapping）比 `Function.invoke` 反射快；热路径用 interface mapping。

### 6.2 Java FFM（Foreign Function & Memory API，Project Panama）

- **JDK 22 起转正**（[JEP 454](https://openjdk.org/jeps/454)）；用 `java.lang.foreign.*` 的 `Linker`/`SymbolLookup`/`FunctionDescriptor`/`MemorySegment`/`Arena`。**不再需要 JNI 头文件/JNI 胶水**。
- 基本调用：
  ```kotlin
  val linker = Linker.nativeLinker()
  val lib = SymbolLookup.libraryLookup(Path.of(libPath), Arena.global())
  val add = linker.downcallHandle(lib.find("core_add").orElseThrow(),
      FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT))
  val result = add.invokeExact(1, 2) as Int
  ```
- 工具：`jextract`（[github.com/openjdk/jextract](https://github.com/openjdk/jextract)）可从 C 头生成 Java 绑定；Rust 这边用 `cbindgen` 生成头。没有头也能手写 descriptor。
- 必须：`--enable-native-access=ALL-UNNAMED`（JEP 454 的 restricted methods 警告；JDK 24 的 JEP 472 也管）。当前 Compose 的 `jvmArgs +=` 里加。
- **`MemorySegment` 的零长度（zero-length）问题**：外来函数返回的 `char*` 是零长度段，不 `reinterpret(size)` 就不能读；`reinterpret` 是 restricted（安全性自负）。
- **类型映射的坑**：`long` 的宽度按平台用 `Linker.nativeLinker().canonicalLayouts()` 判断（Windows `long`=32 位）。
- **和 Compose Hot Reload 的冲突**：FFM 是 JDK 22+ 的 API，而 Compose Hot Reload 要求「JVM target 兼容 Java 21 或更早」→ 用 FFM 基本就放弃 Hot Reload。建议：要么 raw JNI/UniFFI + JDK 21 保住热重载；要么用 JDK 25 吃 FFM 丢掉热重载。
- FFM 没有编译期签名检查、内存安全由你负责，但比 JNI 简洁得多；适合「只用少量函数、愿意接受 JDK 22+」的团队。

---

## 7. 路线 D：sidecar 进程 / 本地 IPC

### 7.1 什么时候用 sidecar

- Rust 侧可能是「会崩的」（处理用户文件、解码、加密、浏览器内核式重任务）；
- 想让后端可以**单独重启**、单独升级；
- 后端有自己的运行时（tokio 之外还有别的）；
- 需要**反向推送事件**（进度、日志、通知）；
- 不希望一个 native 段错误带走整个 UI。

代价：序列化、进程生命周期管理、双份日志、调试两进程、启动慢 ~10–100ms、包体多一个 exe。

### 7.2 传输方式怎么选

| 方式 | Windows | Linux | 优点 | 坑 |
|---|---|---|---|---|
| **stdio（stdin/stdout）** | ✅ | ✅ | 无需端口，随父进程生灭，最简单 | **管道缓冲区会满 → 死锁**；stdout 必须只用来发协议（日志 → stderr）；要自己定帧；别忘 flush |
| **Unix domain socket** | ❌（Java 标准库没有） | ✅（Java 16+，[JEP 380](https://openjdk.org/jeps/380)） | 文件权限可控；无端口 | 仅 Linux；Linux 路径长度 108 字节；`~/.local/share/...` 等目录权限 0700 |
| **localhost TCP/HTTP** | ✅ | ✅ | 任意语言；流式/JSON 都方便 | 端口冲突；Windows 防火墙第一次会弹窗；**必须绑 127.0.0.1** + 随机端口/随机 token 握手认证；局域网机器也能扫到但要防本机其它用户 |
| **Windows named pipe** | ✅ | — | Windows 原生、权限可控 | Java 无标准库 API，需 JNA 调 Win32；跨平台要两套实现 |
| **gRPC（tonic + grpc-kotlin）** | ✅ | ✅ | protobuf 类型、streaming、成熟 | 最重（HTTP/2、protobuf codegen）；版本升级麻烦 |

**首选 stdio 的换行分隔 JSON（NDJSON / JSON Lines）**：每行一个 JSON 对象，UTF-8，以 `\n` 结尾。或者 JSON-RPC 2.0 的 `Content-Length` 头（LSP 式）也行 —— 二选一，不要混。

### 7.3 stdio sidecar 的可运行骨架

**Kotlin（读 + 写）**：

```kotlin
val process = ProcessBuilder(bin.absolutePath, "--stdio")
    .redirectErrorStream(false)          // 千万别 true：stderr 的日志会混进 JSON 流
    .start()

// ① 必须【并发】消费 stdout 和 stderr，否则管道写满子进程卡死
val stdout = process.inputStream.bufferedReader(Charsets.UTF_8)
val stderr = process.errorStream.bufferedReader(Charsets.UTF_8)

val stderrJob = scope.launch(Dispatchers.IO) {
    stderr.forEachLine { log.info("rust: $it") }
}
val reader = scope.launch(Dispatchers.IO) {
    stdout.forEachLine { line -> handleMessage(json.decodeFromString(line)) }
}

// ② 写：一次一个 JSON + '\n'，然后 flush；写操作要串行化（一个 Channel/actor）
fun send(msg: String) {
    synchronized(writerLock) { writer.write(msg); writer.write('\n'); writer.flush() }
}

// ③ 关闭：先礼后兵（shutdown 请求 → waitFor 3s → destroy() → destroyForcibly()）
```

**Rust（主循环）**：

```rust
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    tracing_subscriber::fmt().with_writer(std::io::stderr).init();   // 日志一定走 stderr！
    let stdin = BufReader::new(tokio::io::stdin());
    let mut lines = stdin.lines();
    let mut out = tokio::io::stdout();

    while let Some(line) = lines.next_line().await? {
        if line.is_empty() { continue; }
        let req: serde_json::Value = serde_json::from_str(&line)?;
        let resp = handle(req).await;                    // 任意 Result → 序列化成 JSON
        out.write_all(serde_json::to_string(&resp)?.as_bytes()).await?;
        out.write_all(b"\n").await?;
        out.flush().await?;                               // ★ 关键：不 flush 的话父进程永远读不到
    }
    Ok(())
}
```

### 7.4 进程生命周期的全部坑（按重要度）

1. **不读管道 → 死锁**：OS 的管道缓冲只有 64KB 左右（Linux 默认 64K；Windows 更小）。子进程写满 stdout/stderr 就阻塞，父进程在等 `waitFor()` → 双向卡死。**必须并发读两个流；绝不能先 `waitFor()` 再读**。
2. **`redirectErrorStream(true)` 会把日志混进协议流** → 解析失败。正确做法是分开读 + Rust 日志写 stderr。
3. **`println!` 是行缓冲但管道下是块缓冲**：Rust 的 stdout 到 pipe 时不是 line-buffered！**每条消息后手动 `flush()`**（上面代码已写）。
4. **Windows 控制台窗口**：GUI 进程启动 console 子进程可能出现黑框。`javaw`/jpackage 的 GUI 启动器无 console → Java 的 ProcessBuilder 在无 console 父进程里会自动带 `CREATE_NO_WINDOW`；如果仍有闪窗，用 JNA 调 `CreateProcess` 带 `CREATE_NO_WINDOW`，或把 sidecar 写 console 子系统并用 javaw 启动。
5. **子进程会变孤儿**：父进程被强杀后 sidecar 还在。解决：Windows `JobObject`（JNA、`JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`）+ Linux 的 parent-death 监测（`prctl(PR_SET_PDEATHSIG)` 或心跳超时：父进程每 5s 发 ping，超时自杀）。`ProcessHandle.descendants()` 只能杀“现在”还活着的子树，不一定杀得干净。
6. **杀不干净**：Windows 上 `Process.destroy()` 是 TerminateProcess，不会跑 Rust 的析构；Linux 先 `SIGTERM`。要先发 JSON `shutdown` 请求 → 等 `waitFor(3, SECONDS)` → `destroy()` → `destroyForcibly()`。`ProcessHandle.descendants().forEach { it.destroyForcibly() }` 兜底。
7. **退出顺序**：`Runtime.getRuntime().addShutdownHook` 里不要 `waitFor` 太久；Compose 的 `exitApplication` 只是结束 composition，要自己 `dispose` 掉 process。
8. **启动握手**：子进程 `main` 还没 init 完不能接请求；父进程发第一个请求前要等它输出 `{"jsonrpc":"2.0","method":"ready"}` 或做 `ping/pong`（带超时）。超时 → kill → 报错弹窗。
9. **崩溃恢复**：`process.onExit()` (CompletableFuture) / 轮询 `isAlive`，退出码非 0 记录 stderr，自动重启（限次数/退避）；重启后 UI 状态要能 reload。
10. **升级时文件被占用**：Windows 上正在运行的 exe 不能覆盖；更新时先退出再替换；或新版本落盘为 temp 文件名后 rename。
11. **`ProcessBuilder.directory(...)` 别忘**：默认继承父进程的 cwd（jpackage 的 cwd 可能是 `C:\Windows\System32`）。用它找资源的相对路径不要假设。
12. **`ProcessHandle.pid()`** 可用于崩溃报告；`process.info().command()` 可查。
13. **一次性（one-shot）命令**：`ProcessBuilder(...).start().inputStream.readBytes()` 也别忘了读 stderr；`waitFor(timeout)` 不等价于 kill。
14. **子进程 stdout 的二进制**：若想走 bincode/MessagePack，用长度前缀帧（4 字节大端）而不是按行；文本协议限 UTF-8、拒绝非法。

### 7.5 协议设计清单

- **JSON-RPC 2.0** 风格：`{"jsonrpc":"2.0","id":1,"method":"greet","params":{...}}` / `{"jsonrpc":"2.0","id":1,"result":...}` / `error:{code,message,data}`。自动匹配请求—响应 id；**响应可能乱序**（多并发）。
- **握手**：`hello` 里带 `protocolVersion`（整数），不匹配就报错退出——升级时最怕协议漂移。
- **版本化**：字段只加不删；删除/改名要升 major。
- **超时/取消**：每个请求有 timeout；提供 `$/cancel` 通知；服务端死掉 → 所有 pending 请求立即失败。
- **流 / 事件**：`{"method":"event","params":{...}}`（无 id）单向广播；或者用 `subscribe`+`streamId`；Kotlin 侧 `SharedFlow` / `Flow` 暴露给 ViewModel。
- **错误码表**：app 层 `code` 用负数区间；`message` 给人看，`data` 给程序。
- **最大帧**：限制 line 长度（例如 8–16 MiB）防 OOM；超限回 error 并关连接。
- **并发**：Rust 侧可以每行 `tokio::spawn`，但要带回 `id` 的响应；`serde_json` 解析错误要回 `-32700`。
- **别用 `JSONObject` 以外的“万能 map”**：有 proto / JSON Schema 就先生成 Kotlin `@Serializable data class`；共享契约、contract test。
- 用 `jsonrpc` 字符串 id 也可以（就是别混 int）。
- **backpressure**：父进程读得慢 → 子进程写到阻塞（反压是好事）；不要无限队列。

### 7.6 安全

- 只能 `127.0.0.1`，不能 `0.0.0.0`；端口 0 让系统分配，把实际端口写到 stdout 的握手消息。
- 启动时生成 32 字节随机 token，经 `env` 给子进程（`ProcessBuilder.environment()`），每个请求带 token/首个 hello 验；防止其它本机进程冒名。
- UDS 文件权限 `0600`；目录 `0700`。
- 不信任请求体：限制长度、检查类型；路径/命令参数白名单；拒绝 symbolic link/path traversal（更新器尤其）。
- 子进程 env 别把父进程所有 env 全暴露（`ProcessBuilder.environment().clear()` 后只给必要项）。

### 7.7 sidecar 的打包

- Rust 二进制放入 `appResourcesRootDir/<os>-<arch>/`，运行时用 `compose.application.resources.dir` 找。
- **Linux 可执行位**：jpackage 复制后可能丢 `+x` → Gradle 任务里 `file.setExecutable(true)` 或在安装后校验；不行就启动前 `chmod` 一下。
- Windows 上 `.exe` 也要改名/签名；安装到 `Program Files` 后该目录通常**不可写**——更新/缓存写 `%LOCALAPPDATA%`。
- 可以从 `ProcessHandle.current().info().command()` 反推安装目录，但更稳的是 `compose.application.resources.dir`。

---

## 8. Rust 侧工程实践

### 8.1 Cargo workspace 布局（推荐）

```
rust/
├── Cargo.toml                 # [workspace] members = ["core", "ffi", "server"]
├── Cargo.lock                 # 一定提交
├── core/                      # 纯逻辑：无 FFI 依赖，cargo test 能单独跑
│   └── src/lib.rs
├── ffi/                       # cdylib 薄壳：uniffi 或 jni
│   ├── Cargo.toml
│   └── src/lib.rs
└── server/                    # 可选：stdio JSON-RPC sidecar
    └── src/main.rs
```

原则：`core` **不写 `unsafe`**（`#![forbid(unsafe_code)]`），所有 `unsafe` 只在 `ffi` 外壳；外壳只做「翻译 + 错误转换 + panic 拦截」，不写业务。

### 8.2 FFI 边界的硬规则

| 规则 | 说明 |
|---|---|
| **边界只走 C ABI** | `#[repr(C)]` 的结构、`extern "C"`/`extern "system"`；不要用 Rust 默认布局的 struct 给外部（它有 reorder） |
| **不要暴露 Rust 泛型 / trait 对象** | 对 FFI 的只能是具体、可命名类型的 DTO 或句柄（UniFFI 有限支持 trait/callback） |
| **谁分配谁释放** | 返回堆指针就要有 `xxx_free(ptr)`；返回 `Box::into_raw` 的句柄就要有 `xxx_destroy(handle)` |
| **句柄不是指针裸奔** | 对 Kotlin 只暴露 `long`（`Box` 的地址）或 `Arc` 的 opaque 指针；每次调用都要 null 检查；调用 clear 后置 0 防 double free |
| **不要在一个函数里既 borrow 又持有** | 传 `&mut` 的指针跟 JVM 传进来的数组；回来时注意别名/生命周期；能用拷贝就别为零拷贝冒险 |
| **`#[repr(C)]` 枚举必须显式 discriminant** | 否则大小/值不确定；最好用 newtype + 常量 |
| **panic 守卫** | `std::panic::catch_unwind(AssertUnwindSafe(closure))`；在边界把 panic 转成错误码；再装上 `std::panic::set_hook` 记录（否则 stderr 默认输出不好收集） |
| **线程安全** | 共享状态用 `OnceLock`/`LazyLock` + `Mutex`/`RwLock`（注意 lock 毒化）或 `DashMap`；如果外面是异步，用 `tokio::sync` |
| **字符串是 bytes + len** | 不要 C 字符串截断（`\0`），UTF-8 检查失败要报错而不是丢数据 |
| **错误码要稳定** | `#[repr(C)] enum ErrorCode { Ok=0, NotFound=1, ... }` + `get_last_error_message()`；或直接返回 `*mut c_char` 的 JSON 字符串 |

### 8.3 Tokio / async 的常用坑

- **每次调用新建 `Runtime::new()`** 会非常贵，还会建线程池泄漏 → 用 `static LazyLock<Runtime>` 或 `OnceLock` 全局单例。
- **在 runtime 线程里 `block_on`** → panic（"Cannot start a runtime from within a runtime"）。用 `spawn_blocking`/`block_in_place` 或从 JVM 的 worker 线程调 `runtime.block_on`（那个线程不是 runtime 线程，OK）。
- JNI 的 `Env` 是线程局部的，不能跨 `.await` 或线程保存（借用检查器通常帮你拦住）。
- **Kotlin 的协程挂起 ≠ 释放 JVM 线程**：UniFFI 的 async 是 Kotlin 侧 poll（好），但 raw JNI 的异步回调设计要自己 `suspendCancellableCoroutine` 接通：成功/失败/取消三路都回调，回调线程 → resume。
- 取消：UniFFI 生成 `suspend fun` 的 cancellation 只是不再等待（Rust 里的 future 可能被 drop）；需要「真取消」就在 Rust 侧维护 token（`tokio_util::sync::CancellationToken`）。
- **Rayon 的全局线程池**：从 JVM 线程调用 rayon `par_iter` 会阻塞 JVM 线程；用 `install` 配独立池，别用全局。
- 线程池的线程名字/数量要能调；`RuntimeBuilder::new_multi_thread().worker_threads(n).thread_name("rust-worker")` 方便排查。
- 进程退出：`runtime.shutdown_timeout(Duration)`，并 join 掉 attach 的线程（JNI 场景，见 5.5）。

### 8.4 错误模型

- Rust 内一律 `Result<T, E>`；边界统一转枚举错误码 + 可读 message（UniFFI 的 `#[derive(uniffi::Error)] enum` 自动转 Kotlin 异常）。
- 不要把 `anyhow::Error` 的 debug 直接抛给 UI（可能含路径/内部）；日志里留全量，UI 里只给用户看「可读原因 + 建议」。
- `thiserror` 给库定义错误；`anyhow` 给 app 层 `main`。
- 为所有导出函数写 `#[must_use]`；Rust 侧加 lints (`#![deny(clippy::unwrap_used)]` 的合理范围)。

### 8.5 日志 / panic / 观测

- 用 `tracing` + `tracing-subscriber`；**sidecar 日志走 stderr**（stdout 留给协议）；FFI 库写到文件或交给 Kotlin 读的环形 buffer。
- 安装 `std::panic::set_hook`：输出位置、线程、payload；否则 panic 信息可能丢失（尤其 `panic=abort` 无回溯）。
- 有 panic hook 也别忘了 `catch_unwind`（两个都要）。
- 关键路径加 `tracing::info!(job_id, ...)` 结构化日志。
- Windows 的崩溃转储（WER）/ Linux core（`ulimit -c unlimited`）；可在生产加崩溃上报（官方没有内置）。
- 日志文件位置：Windows `%LOCALAPPDATA%\<app>\logs`；Linux `$XDG_STATE_HOME/<app>` / `~/.local/state/<app>`。
- 日志轮转：`tracing-appender`（rolling）或自己按大小切。

### 8.6 构建 profile 与产物

```toml
[profile.release]
opt-level = 3
lto = "fat"
codegen-units = 1
strip = "symbols"
# panic 默认就是 unwind——如果你用 catch_unwind 就别改

[profile.dev]
# 默认即可；JVM 侧 debug 用 debug build 便于符号
```

- `crate-type = ["cdylib"]` 才会产 `.dll`/`.so`。**同时要 `rlib` 就给 `["cdylib", "rlib"]`**。
- `cargo build --release` 默认输出 `target/<triple>/release/`；用 `--target` 时注意路径变化。Gradle task 要写死正确的 target 目录。
- **区分 debug/release 的库名**：`lib.name` 默认是包名（`-` 变 `_`）。
- 构建脚本 `build.rs` 用 `println!("cargo:rerun-if-changed=...")` 正确声明依赖；Gradle Up-to-date 检查也要绑定输入（否则改代码不重编）。
- 可复现：提交 `Cargo.lock`，CI 用 `cargo build --locked --release`。
- 体积：`strip = true`、`lto = "fat"`、`codegen-units=1`；`cargo-bloat`/`cargo-udeps` 查胖。
- 供应链：`cargo audit`（RUSTSEC）、`cargo deny`（license/advisory）、`cargo tree -d` 去重。

### 8.7 交叉编译与 Linux glibc

- **jpackage 不能交叉打包**（要 Windows 的 msi 就得在 Windows 上跑，要 Deb 就在 Linux 上跑）→ CI 矩阵。Rust 侧可以交叉，但最好也用同 OS runner 省事。
- Windows：`rustup target add x86_64-pc-windows-msvc`；需要 **Visual Studio Build Tools（MSVC）**；从 Linux 交叉可用 [cargo-xwin](https://github.com/rust-cross/cargo-xwin) `cargo xwin build --target x86_64-pc-windows-msvc`。`aarch64-pc-windows-msvc` 同理。
- Linux：**在旧 glibc 发行版上构建**（如 Ubuntu 20.04，glibc 2.31）以避免 `GLIBC_2.xx not found`。或用 `cargo-zigbuild` 指定 glibc 版本：`cargo zigbuild --target x86_64-unknown-linux-gnu.2.17`。`cross`（Docker）也可。
- 不要迷信 `x86_64-unknown-linux-musl` 静态链接：musl 的 cdylib 往 glibc 的 JVM 里 `dlopen` 可能踩符号/分配器冲突；优先「旧 glibc 容器构建」的正确做法。
- 验证符号需求：`objdump -T libfoo.so | grep GLIBC` 或 `readelf -V`。
- 用 `ldd libfoo.so` 看未满足依赖。
- 尽量用纯 Rust 库（`rustls` 而不是需要系统 OpenSSL 的 `native-tls`），减少运行时依赖。
- Windows：`crt-static` 可以消除 VC redist 依赖，不影响 panic 策略。
- `cargo-zigbuild`/`cargo-xwin` 只是构建工具，产出仍是普通 cdylib。
- 签名：Windows 的 DLL 是否必须签名——不一定，但 SmartScreen 影响安装器，见第 11 章。

### 8.8 Rust 测试

- `cargo test` 单测（core 不需 JVM）；`cargo clippy -- -D warnings`；
- 边界测试：Rust 侧 `catch_unwind` 各种错误路径；`proptest` 对序列化/解析；
- `cargo fuzz` 对 JSON 协议 / 解码器；
- 用 `cargo llvm-cov` 看覆盖率；
- 用 `criterion` 写 Rust 微基准；不要拿 `unsafe` 代码做没必要的微基准。

---

## 9. Kotlin / Compose 侧工程实践

### 9.1 模块边界与依赖方向

- `shared` 的 `commonMain`：**纯 Kotlin + Compose**，**不能出现 `java.*` / JNI / `System.load`**。
- 所有 native 适配器放 `shared/src/jvmMain`（或单独 `bridge` 模块，只依赖 API 不依赖 UI）。
- `desktopApp`：只做入口（`main()`），依赖 `:shared`。
- 在 `commonMain` 定义 `interface BackendGateway`；`jvmMain` 有 `UniffiBackend`；`commonTest` 用 `FakeBackendGateway`。
- 用 `expect fun platformName(): String` 之类把 `jvmMain` 的实现暴露给 `commonMain`（仓库里已有 `Platform.jvm.kt` 的先例）。
- **不要**让 `commonMain` 引用 `java.util.UUID` 这样的 JVM 类（编译会告诉你）；改成自写或 expect/actual。

### 9.2 状态管理（CMP 的 ViewModel 在 commonMain 可用）

- 依赖：`androidx.lifecycle:lifecycle-viewmodel-compose`（本仓库版本 2.11.1）+ `lifecycle-runtime-compose`。
- 写法与 Android 一样：`class MainViewModel : ViewModel() { private val _ui = MutableStateFlow(UiState()); val ui = _ui.asStateFlow() }`；Composable 里 `val vm: MainViewModel = viewModel { MainViewModel(...) }`，`val state by vm.ui.collectAsStateWithLifecycle()`。
- `collectAsStateWithLifecycle` 在 `lifecycle-runtime-compose` 2.8.0+ 的 commonMain 有；更老的版本只有 `collectAsState`。
- CMP 的生命周期：`compose-lifecycle` 文档里 `LifecycleOwner` 已 common。桌面进程只有一个 Activity-like 的 `LifecycleOwner`，不要依赖 Android 的 onResume 语义。
- **状态应该是不可变的 data class**；更新用 `_ui.update { it.copy(...) }`。
- 大列表性能：`LazyColumn` + 稳定 `key`；避免整个 state 树包含所有行的 data（用 `derivedStateOf`）。
- `remember { mutableStateOf(...) }` 只在内部/局部用；跨屏共享用 ViewModel。

### 9.3 线程模型（最常见的卡死/崩溃来源）

- **Compose Desktop 的 UI 线程是 Swing EDT**；`Dispatchers.Main` 需要 `kotlinx-coroutines-swing`（本仓库的 `desktopApp` 已依赖 `libs.kotlinx.coroutinesSwing`）。缺了会得到 `IllegalStateException: Module with the Main dispatcher is missing`。
- **绝对不要在 Composable body / 点击回调 / `Dispatchers.Main` 上调阻塞的 FFI**：UI 帧掉/无响应。
- 正确写法：
  ```kotlin
  viewModelScope.launch {
      val r = withContext(Dispatchers.IO) { backend.greet(name) }   // 阻塞 FFI 在 IO
      _ui.update { it.copy(greeting = r) }                         // 回到 Main
  }
  ```
  或 `flow { emit(withContext(Dispatchers.IO) { backend.watch() }) }.flowOn(Dispatchers.IO)`。
- `Dispatchers.IO` 的线程数有限；大量并发时用 `limitedParallelism(n)`。
- **从 Rust 线程回调到 Compose**：不要直接 `MutableState` 写；用 `MutableSharedFlow.tryEmit`（缓冲）→ `collectAsState`，或 `withContext(Dispatchers.Main)`。
- **阻塞调用别用 `runBlocking`**：在 UI 线程 `runBlocking { }` 一样会冻 UI（只是换了写法）。
- 全进程 `Thread.setDefaultUncaughtExceptionHandler` + `CoroutineExceptionHandler` 记录崩溃日志（Compose 里 `rememberCoroutineScope().launch` 的异常会走 `CoroutineExceptionHandler`）。
- JVM 退出时 `application` 的 `exitApplication` 退出组合 → 记得释放 native 资源（`DisposableEffect { onDispose { ... } }` 或 `Runtime.addShutdownHook`）。

### 9.4 Compose Desktop 的常用能力与坑

- **入口**：`fun main() = application { Window(onCloseRequest = ::exitApplication, title = "...") { App() } }`（本仓库 `main.kt`）；也有简写 `singleWindowApplication { App() }`。
- **窗口状态**：`rememberWindowState(size = DpSize(...), position = WindowPosition(...))`；`WindowState`。1.12 引入实验性 **v2 API（`androidx.compose.ui.window.v2`）**：可选择屏幕、自定义定位/尺寸（含 content 自适应）、最小/最大尺寸、dialog 相对父窗口；1.13 沿用。旧 API 也能用。
- **多窗口**：`application { Window(...) {...}; DialogWindow(...) }`；多窗口别乱用全局单例。
- **托盘**：`Tray(...)`；`TrayState`，`Notification` 类型（notify / warn / error）。Linux 需要桌面环境支持（AppIndicator / 系统托盘协议，某些 GNOME 默认不显示）；没装也无法弹通知时要有降级（应用内提示）。
- **菜单栏**：`MenuBar { Menu("File") { Item("New", onClick = ...) } }`。
- **快捷键**：`onKeyEvent` / `MenuBar` 的 `KeyShortcut`。Linux 下窗口管理器可能先吃掉组合键。
- **文件选择**：优先 AWT `java.awt.FileDialog`（原生）；也可用第三方 FileKit 等多平台库。Linux 上依赖 AWT 的 GTK/portal 实现。
- **剪贴板 / 拖放**：Compose 有 `Clipboard`；拖放用 `dragAndDropTarget`，Linux 上 DnD 有已知兼容性问题（要测）。
- **滚动条 / 提示 / 右键菜单**：`VerticalScrollbar`（desktop）、`TooltipArea`、`ContextMenuArea` 都是 desktop-only API（在 `androidx.compose.foundation.*` 桌面 artifact 中）。
- **Swing 互操作**：`SwingPanel` / `ComposePanel` 可嵌 Swing。能不用就不用（布局/DPI 混乱）。
- **窗口透明 / 无边框**：`Window(undecorated = true, transparent = true)`；Linux 上部分合成器停止绘制透明窗口（社区报告），要有 fallback。

### 9.5 资源、字体与 IME（中文场景重灾区）

- **资源目录**（1.12+）：`src/commonMain/composeResources/drawable|font|files/...` 与生成的 `Res` 类：`Res.drawable.xxx`、`Res.font.xxx`、`Res.readBytes("files/x")`。本仓库已有 `composeResources/drawable/compose-multiplatform.xml` 与 `Res` 的 import（package 名是 `mutiplatform.shared.generated.resources`，从 `settings` 的 rootProject.name 生成）。**资源只能当 UI 资源**，别把 `.dll` 丢进去（运行时另说）。
- **中文字体**：Linux 最小化安装（容器/CI/某些发行版）可能没有 CJK 字体 → 出现「豆腐块 □」。**在应用里自带一个开源中文字体**（如思源黑体/Noto Sans SC）放到 `composeResources/font`，设为 `FontFamily`（`Font(Res.font.noto_sans_sc)`），注意字体许可（OFL）。Windows 自带微软雅黑，但别假设。
- 默认字体：Compose Desktop 的默认是系统字体；跨平台观感不同，建议全 app 统一 `FontFamily`。
- **IME（中文输入法）**：用 state-based 的 `TextField(state = TextFieldState())` / `BasicTextField(state = ...)`（1.9.0 起 BasicTextField(TextFieldState) 已支持中日韩 IME）；旧版 `BasicTextField(value: String)` 在部分桌面版本对 IME 支持不完整/组合期异常。测试要实际用 IME 输入。
- **`Locale`**：日期/数字格式在桌面和 Android 的 `java.text` 行为不同，用 `kotlinx-datetime` 或显式 `Locale`.

### 9.6 Compose 测试

- 依赖（`shared/src/desktopTest` 或 `jvmTest`）：`compose.desktop.uiTestJUnit4`、`compose.desktop.currentOs`（旧别名；新坐标按官方文档）、JUnit 4。
- 例：`@get:Rule val rule = createComposeRule(); rule.setContent { ... }; rule.onNodeWithTag("button").performClick(); ...`
- UI 测试是 **JUnit4** 的 API；注意 `createComposeRule` v2 包（1.11 起 `runComposeUiTest` 系列 deprecated 改 v2）。
- **Linux 无显示器的 CI**：需要 Xvfb（`xvfb-run ./gradlew :shared:desktopTest`）；否则 HeadlessException。
- **不要**在 UI 测试里 load 真 native 库（除非就是集成测试）；用 Fake gateway。
- 加 `@Preview` 的 Composable 预览（1.10+ `@Preview` 是 multiplatform 的；纯 desktop 预览可能要 Android target，见 compose-previews 文档）。`@Preview` 只影响 IDE，不要放在需要 native 初始化的状态上。

### 9.7 Compose Hot Reload（开发体验）

- 1.10.0 起 **Compose Hot Reload 已随 Compose Multiplatform 捆绑，默认启用**（有 desktop target 的项目）。
- 要求 **Kotlin ≥ 2.1.20、Compose Compiler ≥ 2.1.20、CMP ≥ 1.8.2（当前 1.13 肯定满足）**；**JVM target 必须 ≤ Java 21**（用 JetBrains Runtime，可自动 provision）；JDK 22+ 的 linkage error。
- 命令：`./gradlew :desktopApp:hotRun --auto`（本仓库 README 里已写）；标准运行 `:desktopApp:run`。
- 运行时必须用 **JBR（JetBrains Runtime）**（增强类重定义）；`settings.gradle.kts` 的 foojay resolver 已在本仓库（好）。JBR 最新只支持 Java 21 → 别把目标提到 22+。
- 限制：只对 JVM/desktop；只改方法体/Composable 可以，改结构/加类可能失败完整重启；native 库更换不会热重载。
- **1.12+ 自带 MCP server**（实验）：`./gradlew --no-daemon --quiet --console=plain hotMcpServer`，可让 AI agent 触发 reload、截屏、取 semantic tree、模拟点击、读 log。配 `.mcp.json` 即可（文档有）。

### 9.8 Performance 小抄

- 渲染后端可切换：`SKIKO_RENDER_API` 环境变量或 `System.setProperty("skiko.renderApi", "OPENGL"|"DIRECT3D"|"SOFTWARE"|"SOFTWARE_COMPAT"|"SOFTWARE_FAST")`（Direct3D 仅 Windows）。遇到花屏/闪烁/黑屏先试切换（社区常见）。
- 1.13 Windows DirectX 可设 `skiko.rendering.windows.direct3DSynchronousLiveResize=true` 让 resize 更顺（mac 有相应的 metal 属性）。
- 1.13 启动：AppCDS/AOT（见第 11 章）——Windows 小型 demo 1356 → 650ms。
- 不要把大状态都做成 `State<T>` 的 copy；`mutableStateListOf` 要谨慎。
- `Modifier.graphicsLayer` 做动画优于 relayout。
- 图片大文件用 `Res.readBytes` → `ImageBitmap`；考虑缓存/缩略图。
- 避免在 composable body（每次重组都跑）做重计算：`remember(key)`、`derivedStateOf`、`LaunchedEffect`。

---

## 10. Windows / Linux 跨平台差异清单

### 10.1 平台支持矩阵（1.13）

| | Windows | Linux |
|---|---|---|
| 最低版本 | Windows 10 | Ubuntu 20.04 |
| 架构 | x86-64、arm64 | x86-64、arm64 |
| 位数 | 仅 64 位 | 仅 64 位 |
| 无障碍 | 支持，经 Java Access Bridge（默认关闭，要 `jabswitch /enable` + 打包 `jdk.accessibility` 模块） | **不支持**（官方文档 2024-12 状态） |
| 文件对话框 | 原生 | 取决于桌面环境 (GTK/portal) |
| 系统托盘/通知 | OK | 依赖 DE（GNOME 默认可能没有托盘） |

### 10.2 路径 / 文件系统

- 数据目录：**不要写安装目录**（Windows `Program Files` / Linux `/usr` 是只读）。Windows `%APPDATA%`/`%LOCALAPPDATA%`，Linux `$XDG_CONFIG_HOME`/`$XDG_DATA_HOME`/`$XDG_STATE_HOME`（缺省 `~/.config` / `~/.local/share` / `~/.local/state`）。Rust 用 [`directories`](https://crates.io/crates/directories) 或 `dirs`；Kotlin 自己按 `System.getProperty("os.name")` 分支。
- 路径分隔符：用 `java.nio.file.Path` / `Paths.get`；Rust 用 `PathBuf::join`，别手拼 `/`。
- **文件系统大小写**：Linux 大小写敏感（`Foo.txt` ≠ `foo.txt`）；Windows 不敏感 → 不要靠大小写区分文件。
- **Windows MAX_PATH 260**：深层目录/长文件名易翻车；用短名；app 内嵌路径可加 `\\?\` 前缀。
- Linux 可执行位：下载/解压/复制的文件要 `chmod +x`；Windows 没有这个概念。
- 换行：文本文件 CRLF/LF 混排 → 用 `readLine()` 而非 split '\n' 不看 '\r'。
- **临时目录**：`java.io.tmpdir`；Windows 用户可能改过；Linux `/tmp` 可能 `noexec`（不能从那里 load .so 而只能读）。
- 符号链接：Linux 常见；遍历/删除要防止逃逸。

### 10.3 编码与 Locale

- JDK 18+ 默认 UTF-8（[JEP 400](https://openjdk.org/jeps/400)），但 **not JNA 的 `jna.encoding`**（默认平台编码）；**ProcessBuilder 的流** 你不显式指定 Charset 就是默认；**Rust 的 `println!` 到 pipe** 是字节串（UTF-8）。
  - 统一原则：**所有跨边界字符串显式用 UTF-8**；`InputStreamReader(stream, Charsets.UTF_8)`；JNA 用 `byte[]`；不要用平台默认编码。
- 本仓库 `gradle.properties` 有 `-Dfile.encoding=UTF-8`（Gradle daemon 侧生效）；**app 的 `jvmArgs += listOf("-Dfile.encoding=UTF-8")`** 要自己加。
- Windows 中文系统的显示语言/数字格式；`Locale.getDefault()` 可能和用户设置不一致；测试各种 Locale。
- 时区：统一存 UTC，显示用 `java.time` / kotlinx-datetime；Windows 时区名与 IANA 不同（别把 "China Standard Time" 当 IANA 用）。

### 10.4 字体与渲染

- 见 9.5（CJK 字体 tofu）。
- Windows 缩放 125%/150%：`LocalDensity.current.density`；Compose 的 dp/sp 一般自动处理；测试 100%/125%/150% 下控件不溢出。
- **Wayland**（重要）：到 2025-2026 的资料，**Skiko 的 Linux 渲染基于 X11，原生 Wayland 还没支持**（[SKIKO-28](https://youtrack.jetbrains.com/issue/SKIKO-28)）；在 Wayland 桌面通过 **XWayland** 跑。**不要设 `-Dawt.toolkit.name=WLToolkit`**（会让 Compose Desktop 崩）。社区有第三方 Tao 后端（Nucleus 等）可原生 Wayland，不是官方方案。另：Linux 某些合成器下透明无边框窗口可能不绘制，要做降级。
- GPU：VM/远程桌面/虚拟机无 GL → 用 `SKIKO_RENDER_API=SOFTWARE` 兜底；把选择做进「设置/启动选项」（环境变量/启动参数）。`-Dskiko.renderApi=...` 也认。
- Linux 字体：fontconfig 的字体名和 AWT 匹配历史上有坑（非 JBR 的 JVM 字体加载可能不对）。

### 10.5 输入 / 窗口管理

- IME：见 9.5。Linux 上 IBus/Fcitx 与 AWT 的 XIM 兼容性要实测。
- `java.awt.Desktop` 的 `browse`/`mail` 在 Linux 可能 `UnsupportedOperationException`（没有默认浏览器注册），要 try/catch。
- 窗口置顶、最小化、全屏：`WindowState` 有；全屏恢复时 Linux/mac 会先退出 native fullscreen 再 reapply（第三方经验，测试为准）。
- 多显示器、不同 DPI、屏幕边缘（`Screen` / `WindowPosition`）；1.12 v2 API 支持指定 screen。
- Linux 的窗口装饰/标题栏在 GNOME 下可能没有最小化按钮（窗口管理器差异）。
- 开发者快捷键：Windows Ctrl vs Linux Ctrl（一致）；mac 才 Cmd。

### 10.6 系统集成

- 开机自启：Windows `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`；Linux `~/.config/autostart/*.desktop`。都要做“设置里开关”。
- 文件关联：Windows 注册表/安装器；Linux `.desktop` 的 MimeType。Compose 的 DSL 只在 mac 有 `infoPlist`；其他要自己写。
- 单实例：文件锁（`FileChannel.tryLock`）+ 把第二次启动的参数转发给第一个实例（本地 socket / 文件）。**锁文件放 temp 目录，杀软偶尔会让 tryLock 抛 IOException（重试/降级）**。单实例检查要放在「打开数据库/写文件」之前。
- 系统代理：用 JVM 系统代理或自己读环境变量；Linux 有 gsettings。
- 剪贴板跨平台：AWT 的剪贴板；Linux 选区（primary selection）不同。
- 通知：桌面原生通知依赖 DE；Compose 的 `Notification` 也是一个抽象。

### 10.7 两者都要防的“环境差异”坑

- **当前工作目录**：打包后 cwd 可能是 `C:\Windows\System32` 或 `/`；**一切路径用绝对路径**从 `compose.application.resources.dir` 或用户目录拼。
- 环境变量差异（`PATH`、`HOME` 可能不存在，Linux 用 `user.home`）。
- 命令行/脚本：不要 `cmd /c` 或 `sh -c` 写死；要跨平台就分开用。
- 系统时间精度、sleep 粒度不同。
- 杀软：Windows Defender / 企业 EDR 可能锁文件/拦 DLL；签名有帮助；发布前用干净 Windows 测。
- Linux 不同发行版 glibc 版本/包依赖（见 11）。
- 电源/休眠：`Runtime.addShutdownHook` 不一定跑（kill -9/断电）；关键状态要落盘。

---

## 11. 打包、分发与 CI/CD

### 11.1 Compose Desktop Gradle 插件任务表（官方）

| Gradle task | 作用 |
|---|---|
| `package<FormatName>`（如 `packageMsi`、`packageDeb`） | 产出对应格式安装包。**不支持跨平台**，不匹配当前 OS 的任务会被 skip。 |
| `packageDistributionForCurrentOS` | 收集当前 OS 的全部 package 任务 |
| `packageUberJarForCurrentOS` | 打一个 fat jar（含当前 OS 依赖；适合内部 quick share） |
| `run` | 不打包，用 Gradle JDK 直接跑 `mainClass`（快，开发用） |
| `createDistributable` | 只生成 app image（含捆绑 JDK），不打安装包 |
| `runDistributable` | 运行已生成的 app image（**打包后验证必用**） |
| `createReleaseDistributable` / `packageRelease<Format>` / `runReleaseDistributable` | 带 ProGuard 的 release 路径 |
| `suggestModules` | 用 jdeps 猜需要哪些 jlink 模块（不完全准） |

输出目录：`build/compose/binaries/`。

### 11.2 面向本仓库的一份参考配置（示意，不建议直接覆盖现有文件）

```kotlin
compose.desktop {
    application {
        mainClass = "com.hamster.mutiplatform.MainKt"
        jvmArgs += listOf(
            "-Dfile.encoding=UTF-8",
            "--enable-native-access=ALL-UNNAMED",     // JDK 24+ JEP 472
        )
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Deb)   // 只留当前要的；Dmg 删
            packageName = "Mutiplatform"                         // 显示名
            packageVersion = "1.0.0"
            description = "Mutiplatform desktop"
            vendor = "Hamster"
            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))
            modules("java.sql", "jdk.accessibility")              // 按需 + 无障碍
            windows {
                iconFile.set(project.file("icons/app.ico"))
                upgradeUuid = "8d2c1a3e-....."                   // 固定不变！不然升级断链
                perUserInstall = true                              // 可选
                menuGroup = "Mutiplatform"
                dirChooser = true
            }
            linux {
                iconFile.set(project.file("icons/app.png"))
                debMaintainer = "dev@example.com"
                menuGroup = "Development"
                appCategory = "Utility"
            }
        }
    }
}
```

> 提醒：`packageName` 是包名时，MSI 的 Products/UpgradeCode 用 `upgradeUuid`（不设就按 app 名派生，**改名 = 断升级**，一定要设一次并永不变）。
> `packageVersion` 的合法格式各格式不同（见下）。`packageName` 在 Linux 上做包名时不能用大写/空格等（用 `linux.packageName` 覆盖）。

### 11.3 把 Rust 的 `.dll` / `.so` 打进安装包

官方提供 **`appResourcesRootDir`**：目录结构（官方文档）：

```
<RESOURCES_ROOT_DIR>/
  common/                 → 所有平台都包含
  windows/                → Windows 专属
  linux/                  → Linux 专属
  windows-x64/  windows-arm64/  linux-x64/  linux-arm64/   → 按 OS + 架构
```

运行时：

```kotlin
val root = System.getProperty("compose.application.resources.dir")!!   // 只在打包运行时存在！
val lib = File(root, "native/libmutiplatform_core.so")               // 按平台切
System.load(lib.absolutePath)                                        // 绝对路径最稳
// 或 System.setProperty("jna.library.path", File(root, "native").absolutePath)
```

- **`run` 没有这个系统属性**（`run` 是未打包的 classpath 运行）→ 开发期要用相对路径/`java.library.path`/`jna.library.path` 的另一个分支；推荐在 `NativeLoader` 里先看 property 是否存在。
- 不要把 native 库放到 `composeResources/*`（那是给资源库的 UI 资源；会被打包进资源 jar 的处理流）。
- 也可以 `nativeDistributions { contents { from(...) { into(".") } } }` 把文件放安装根目录——但资源目录方案更干净。
- 安装包里的库文件**别让 ProGuard 搞到**（ProGuard 不管资源，OK）；native 的方法/类名被混淆 → 必须 keep。
- 打包后还要确认 Linux 的 `.so` 名字：`System.loadLibrary("foo")` 在 Linux 找 `libfoo.so`，Windows 找 `foo.dll`。

### 11.4 版本号的格式要求（官方表格）

| 格式 | 规则 |
|---|---|
| `dmg` / `pkg` | `MAJOR[.MINOR][.PATCH]`，非负整数 |
| `msi` / `exe` | `MAJOR.MINOR.BUILD`；MAJOR、MINOR ≤ 255；BUILD ≤ 65535 |
| `deb` | `[EPOCH:]UPSTREAM_VERSION[-DEBIAN_REVISION]`，UPSTREAM 只能数字字母和 `. + - ~`，必须以数字开头 |
| `rpm` | 任意，但**不能含 `-`** |

优先级：`nativeDistributions.<os>.<format>PackageVersion` > `nativeDistributions.<os>.packageVersion` > `nativeDistributions.packageVersion`。

### 11.5 JDK / jlink 模块

- 打包用 JDK 必须 **≥ 17**（jpackage 限制）；运行时 JDK ≥ 11。`JAVA_HOME` 或 `compose.desktop.application.javaHome` 指定。
- 插件用 **jlink** 只打必要模块 → **不会自动分析**，少了运行时就 `ClassNotFoundException`：
  - 遇到 `ClassNotFoundException` → 用 `modules("java.sql")` 补，或先 `./gradlew suggestModules` 看建议，最后大招 `includeAllModules = true`。
  - 常见要的：`java.sql`（JDBC）、`java.naming`、`jdk.accessibility`（Windows 无障碍）；JNA 本身不需要额外模块（jna jar 自带），但访问原生访问权限要启动参数。
  - **漏配的模块在 `./gradlew run` 不报错**（run 用完整 JDK），只在打包后才报 → 一定要 `runDistributable` 测。
- jlink 也会把 JDK 的 `jmods` 里所需复制；`stripJreFonts` 1.13 新默认（JRE 自带字体被剥离，可设 false）。且 1.13 打包会剔除非目标 desktop 二进制。
- JDK 25 + ProGuard：CMP 1.12 起默认 ProGuard 7.8.0；更老版本要手设 `version.set("7.8.0")`。

### 11.6 Windows 安装包专项

- `upgradeUuid`：**必须固定**（建议生成一次 UUID 写死并永不变）。不设就是按 app 名派生，改名断升级。 
- `perUserInstall = true`：当前用户安装（无需管理员）；`installationPath` / `dirChooser`：可改安装目录。
- `menuGroup`：开始菜单文件夹。
- `console = true`：额外加一个 console launcher（调试用，正式 GUI 别开）。
- `exe` vs `msi`：`TargetFormat.Msi` 适合企业分发/自动更新；`Exe` 是安装器包装 exe。选其一即可。
- **签名**：Windows 未签名 exe 会触发 SmartScreen「未知发布者」→ 用户点「更多信息 → 仍要运行」。要签名：EV code signing 证书 / Azure Trusted Signing，用 `signtool sign /fd SHA256 /tr <timestamp> /td SHA256 <file>`；对 MSI 也签。**jpackage 的 msi 签名要在打包后的 msi 上做（或配置插件的 mac signing 部分不适用 Windows）**。
- **升级/覆盖时 `RestartManager`**：应用还在跑的时候跑新 MSI 会报“文件正在使用/需要重启”（社区案例：MSI 说成功但下次启动失败）。**自更新时先让 app 退出再执行安装器**。
- AddRemovePrograms 名称/图标/厂商来自 DSL metadata。`licenseFile` 可以让安装向导显示 EULA。
- 杀软/Defender：未签名文件、行为异常会被拦；签名 + 固定文件名 + 别做自解压。

### 11.7 Linux 安装包专项

- `TargetFormat.Deb` / `Rpm`；`debMaintainer` 必填（合理值）、`appCategory`、`menuGroup`、`appRelease`、`rpmLicenseType` 等。
- **jpackage 会从构建机运行时镜像的共享库推导 deb 的依赖列表**（`libasound2t64` 等）——**构建机是 Ubuntu 24.04 出来的包在 22.04/20.04 上装不了（缺包）**。要在**目标最低版本的发行版**上构建（例如 ubuntu:20.04 容器/runner）。
- jpackage 无「禁用依赖推导」的开关，只能额外加 `--linux-package-deps`（会再多加）；所以构建机选择很重要。
- 安装 `sudo dpkg -i app.deb`；依赖缺就 `sudo apt -f install`。
- **glibc**：Rust 产物用旧 glibc 构建（见 8.7）。
- AppImage 不是 Compose 官方产物：可自行做（jpackage -> app-run -> AppImage）。
- 可选 `conveyor`（第三方，商用收费）支持跨平台构建/更新、在线更新。 
- 签名：仓库用 `gpg --detach-sign`；或包内不签只做校验和。
- 运行依赖：无 X11/无显示器的服务器不会启动；`xvfb-run` 可用。

### 11.8 ProGuard（release 包）

- 带 `Release` 的 task 才走 ProGuard：`createReleaseDistributable`、`packageRelease<Format>`、`runRelease...`。
- 默认规则已覆盖 Compose runtime；**反射/序列化/导航路由**等要手动 keep：
  ```proguard
  # kotlinx.serialization 的 @Serializable
  -keep class kotlinx.serialization.** { *; }
  -keepclassmembers class * { @kotlinx.serialization.* <fields>; }
  # 被 JNI/UniFFI/JNA 按名反射的类
  -keep class com.hamster.mutiplatform.bridge.** { *; }
  -keepclasseswithmembernames class * { native <methods>; }
  ```
- 社区真实坑：开 `obfuscate = true` 后 `compose navigation` 的 `@Serializable` 路由报 `Serializer for class 'LoginRoute' is not found`（官方有 PR 修，但你要自己验证）；`kotlinx.serialization` 相关“找不到类”的警告 — 加 keep。
- 可选 `joinOutputJars = true`（uber jar），`optimize=false` 排错，`configurationFiles.from(file("proguard.pro"))`。
- ProGuard 后的 `runRelease` 一定要跑（最容易被混淆坏）。

### 11.9 启动时间：AppCDS / AOT（1.13 新）

```kotlin
compose.desktop { application { buildTypes.release.aot { mode = AotMode.AotPrebuild; logging = true } } }
```

- 模式与门槛：`None`（默认）、`AppCdsAuto`（JDK 19+）、`AppCdsPrebuild`（JDK 21+）、`AotPrebuild`（JDK 25+，建议 JBR 25）。
- `AppCdsPrebuild` / `AotPrebuild` 需要 **training run**：Gradle 插件会在打包时真的启动你的 app（**需要图形环境**；CI 用 Xvfb / Windows 有桌面即可）；插件设系统属性 `compose.aot.training-run=true`，你可在 `main` 里检测到它后 `delay(...)`, `exitApplication()`。
- 官方基准（小 demo，Windows）：AotPrebuild 冷启 1356 → 650ms，热启 1330 → 656ms；取决于应用。
- 代价：包体略增。所有 mode 默认 `None`，要显式开。

### 11.10 CI 矩阵（GitHub Actions 思路）

```yaml
jobs:
  build-windows:
    runs-on: windows-latest
    steps:
      - uses: actions/checkout@v5
      - uses: actions/setup-java@v5
        with: { distribution: temurin, java-version: 21 }
      - uses: gradle/actions/setup-gradle@v4
      - uses: dtolnay/rust-toolchain@stable
      - uses: Swatinem/rust-cache@v2
      - run: cargo build --locked --release --manifest-path rust/Cargo.toml
      - run: ./gradlew --no-daemon :desktopApp:packageMsi
      - uses: actions/upload-artifact@v4
        with: { name: msi, path: desktopApp/build/compose/binaries/**/*.msi }
  build-linux:
    runs-on: ubuntu-22.04     # 想兼容 20.04 就用容器固定到 ubuntu:20.04
    steps: ... ./gradlew :desktopApp:packageDeb
```

- **必须在各自 OS 上跑**：jpackage 不能跨平台。不要试图用 Windows runner 打 deb。
- Linux runner 无桌面 → UI 测试要 `xvfb-run -a ./gradlew :shared:desktopTest`；AOT training run 也要 Xvfb。
- 缓存：Gradle（`gradle/actions/setup-gradle`）、Cargo（`Swatinem/rust-cache`）；Gradle 的 `~/.gradle`、`~/.gradle/caches`。
- 版本一致性：`./gradlew --version` 看 Java；Kotlin/KGP 兼容表；`cargo --locked`；gradle wrapper 的 `distributionSha256Sum` 已在本仓库（好）。
- artifact 命名带版本/commit；保留 CHANGELOG。
- 签名 secrets 放 GitHub Secrets；只在 release branch 签。

### 11.11 自动更新（没有官方方案）

- Compose 没有一个内置 updater。做法：启动时用 `HttpClient`/`OkHttp` 查 GitHub Releases 的 `latest.json` → 比较 semver → 下载 → 校验 sha256/签名 → 安装。
- **Windows**：下载新 MSI → **先退出自身** → 用 updater 子进程（或临时脚本）跑 `msiexec /i new.msi`；`upgradeUuid` 不变才能原地升级。务必先 `exitApplication` 结束进程（否则 RestartManager/file-in-use）。
- **Linux**：可下载新的 .deb，提示用户 `sudo dpkg -i`（没有 root 不能默默升级）；或者用 AppImage 自更新（自己支持）；不要尝试自动提权。
- 更新器二进制放 `appResourcesRootDir`/安装根（可用 `nativeDistributions.contents` 的 `from(...) { into(".") }`），**不能放在 jar 里**（jpackage 启动 java 的时候找不到）。
- 签名校验不能省（更新通道 = 供应链）。
- 更新失败的降级：保留旧版本、原子替换、记录失败。
- 第三方：Conveyor（付费）有在线更新；其他自研。

---

## 12. 安全、稳定性与可观测性

### 12.1 威胁模型清单

- **native 崩溃 = 全进程崩**：任何 `unsafe` 的 bug（越界、use-after-free、double free）都是 JVM 无法 catch 的 SIGSEGV。**不可信输入/解析/解码** 放 sidecar（可重启）。也可以对最危险解析放单独进程。
- **FFI 边界是 C 的信任边界**：Kotlin 侧传进来的指针/长度必须校验；null 检查；长度上限；拒绝负长度超大长度；用 `try_from`。
- **本地 IPC 的认证**：仅 loopback；随机端口 + 随机 token（启动时生成、环境变量传给子进程）；UDS 权限 0600；请求体大小限制；不要相信 request 里的路径；防止其它本机用户/dll 注入。
- **本地文件**：`%LOCALAPPDATA%` 等用户目录权限默认只有自己；升级器注意防止 symlink 攻击、zip-slip（解压前检查 `..`/绝对路径）。
- **日志/异常**：不要打用户隐私；JNI 默认 error policy 会把 `Display` 文本塞进 Java exception（可能含路径/数据）→ 用固定消息策略或清洗。
- **依赖供应链**：`cargo audit` / `cargo deny`、Gradle `dependencyVerification`（checksum）、Dependabot/Renovate；锁定 cargo lockfile 和 gradle wrapper checksum（本仓库已有 sha256）。
- **更新签名**：如上。
- **`--enable-native-access` 是「授予危险权限」**：不要设 `--illegal-native-access=allow` 这种永久放行所有；用精确的 `ALL-UNNAMED`（classpath 应用唯一现实选项）。
- **`#![forbid(unsafe_code)]` 的 core crate**；ffi crate 里的每个 unsafe 写 `// SAFETY:` 说明。
- **不做的事**：不要 `std::mem::transmute` Java 对象；不要把 `JNIEnv` 指针跨线程；不要把地址给不可信代码。

### 12.2 稳定性与可观测性

- 全局异常处理：`Thread.setDefaultUncaughtExceptionHandler` → 写本地崩溃文件（`%LOCALAPPDATA%/App/crash/...`）→ 下次启动提示上传。
- Rust panic hook: `std::panic::set_hook(Box::new(|info| { ... }))`；写 stderr/日志文件；可额外 `libc::backtrace`（或 `std::backtrace::Backtrace::force_capture()`）。
- 原生崩溃：Windows WER 生成 dump（或 `SetUnhandledExceptionFilter` / 用 `minidumpwritemd`），Linux core（`ulimit -c unlimited`）。可以用 sentry 的 native crash。
- 健康检查：sidecar 的心跳；FFI 的 `ping()`；超时与熔断。
- 度量：启动耗时、每个调用耗时、内存 RSS。
- 日志轮转与保留天数；用户可一键导出日志。
- 上报隐私合规（用户同意）。

---

## 13. 测试策略与验收清单

### 13.1 测试金字塔

| 层 | 做什么 | 工具 |
|---|---|---|
| Rust 单测 | 纯逻辑、错误分支、边界条件 | `cargo test`, `proptest`, `cargo clippy`, `cargo fuzz` |
| 边界单测（Rust） | `catch_unwind` 的每条错误路径；序列化往返 | `cargo test` + `serde_json` 往返断言 |
| JVM 集成测试 | **加载真 native 库**、逐个调每个导出函数 | JUnit 5 / `desktopTest`；`System.load` 绝对路径；`--enable-native-access=ALL-UNNAMED` |
| UI 组件测试 | Composable 行为（用 Fake gateway） | `compose.desktop.uiTestJUnit4`, `createComposeRule`（JUnit4） |
| 协议测试（sidecar） | JSON-RPC 请求响应 golden、超时、坏输入 | JSON Schema 校验，契约测试 |
| E2E | 打包后的 exe / 安装包真机跑 | `runDistributable`；手工/脚本；干净虚拟机 |
| Soak / 压力 | 长时间运行内存、句柄、线程 | 30 分钟循环；`jcmd`/`jconsole`/`ps` |
| 性能 | 关键调用延迟 | JMH（JVM 侧）、criterion（Rust 侧） |

### 13.2 必做的 15 条验收（release 门禁）

- [ ] 两个 OS 的 `packageMsi` / `packageDeb` 都能在各自 runner 上成功（不是本机交叉）。
- [ ] 安装包在**干净机器**（或新容器）上：安装 → 启动 → 主流程 → 卸载 → 重装（升级）。
- [ ] `runDistributable` 能跑（`run` 能跑不算数）。
- [ ] 用 `--enable-native-access=ALL-UNNAMED` 的 jvmArgs 在打包后的 launcher 生效（看 `.cfg` 或 `jcmd VM.args`）。
- [ ] native 库的路径不依赖 cwd；`compose.application.resources.dir` 存在。
- [ ] 每个导出的 native 函数都在 JVM 集成测试里被调用过至少一次（参数/返回值都验证）。
- [ ] 在**没有安装 JDK** 的机器上能启动（jlink 的 runtime 是否完整）。
- [ ] 没有 `ClassNotFoundException`；`suggestModules` 过一遍。
- [ ] `runReleaseDistributable`（ProGuard 后）过主流程；序列化/路由没坏。
- [ ] 卸载不留垃圾（或文档说明保留用户数据）。
- [ ] 中文/IME/缩放 125%/150%/深色主题 过一遍。
- [ ] Linux 在 Wayland 会话（走 XWayland）与 X11 都过一遍。
- [ ] 出错/崩溃有日志；进程退出后 sidecar 不残留；重启后状态正确。
- [ ] 版本号与 upgrade 路径正确（Windows 装旧版 → 装新版 → 设置/数据保留）。
- [ ] 启动耗时、内存、安装包大小有基线记录（重启后比 1.13 前/后差异）。

---

## 14. 踩坑速查表（症状 → 根因 → 解法）

> 按主题分组，便于出错时 Ctrl+F。编号只为引用，不是优先级。

### A. 版本 / 构建

| # | 症状 / 坑 | 根因 | 解法 |
|---|---|---|---|
| A1 | Compose 编译器报 “Compose Compiler Gradle plugin must be applied” | 没加 `org.jetbrains.kotlin.plugin.compose` | 加上，**版本必须 = Kotlin 版本** |
| A2 | 升级到 CMP 1.10+ 后 `Unresolved reference: runtime` / `compose.runtime` 解析失败 | `compose.*` 依赖别名已弃用（1.10.0 起） | 用显式坐标（`libs.versions.toml`），别照抄旧教程 |
| A3 | `androidx.compose.material3` 在桌面找不到 | 那是 Android 的；跨平台用 JetBrains 的 | `org.jetbrains.compose.material3:material3:1.13.0`（独立版本号） |
| A4 | Kotlin 2.5 升级后 `withJava()` 编译报错 | 2.5.0 起 `withJava()` 是 error | 删掉；Java 源放 `src/jvmMain/java` |
| A5 | 升级 Kotlin 2.5 后 KGP 报 Gradle 版本不受支持 | 2.5.0 fully supported 只到 Gradle **9.8.1** | 把 wrapper 降 9.8.1，或接受警告 |
| A6 | `Configuration cache cannot be stored ... Task.project at execution time` | 自定义 Cargo 任务在 task action 里读 `project` | 注入 `ExecOperations`、`@InputFile/@OutputDir` 懒 provider：no `project` in execution |
| A7 | `commonMain` 里 `Unresolved reference: java` | commonMain 不能 `java.*` | 放 jvmMain + `expect/actual` |
| A8 | Hot Reload 启动 `LinkageError` | JVM target 22+（JBR 只到 Java 21） | JVM target 21；或放弃 hot reload |
| A9 | `Could not find androidx.annotation:annotation` | 资源库需要 google repo（1.12.2+） | `settings.gradle.kts` 加 `google()`（本仓库已有） |
| A10 | 升级后 skiko 相关原生崩溃（Linux 字体） | skiko/Compose 版本不匹配 | 用官方 BOM/版本目录整体同版本，不要手改 skiko 版本 |
| A11 | `suggestModules` 猜不中、包后缺类 | jlink 不自动分析 | `modules("java.sql", ...)` 或 `includeAllModules = true` |
| A12 | 1.13 升级后 Skottie 相关类找不到 | Skottie 不再随 Skiko 核心分发 | 显式加 `org.jetbrains.skiko:skiko-skottie`（desktop 另加 `skiko-skottie-awt-runtime-all`） |

### B. JNI / FFI / UniFFI

| # | 症状 / 坑 | 根因 | 解法 |
|---|---|---|---|
| B1 | `UnsatisfiedLinkError: no xxx in java.library.path` | 库不在搜索路径 | `jvmArgs += -Djava.library.path=...`，最好 `System.load(absolutePath)`；JNA 用 `jna.library.path` |
| B2 | `UnsatisfiedLinkError: No implementation found ... (tried Java_...)` | 名字/描述符不对：下划线转义、`$`→`_00024`、top-level class=`FooKt`、重载要签名后缀 | 用 `jni_mangle!`/`native_method!` 宏；把 `tried` 和 `nm -D` 对比 |
| B3 | `JNI_OnLoad returned JNI_ERR` | FindClass/RegisterNatives 失败（找错类名/类加载器） | 在返回前打日志；用 `jni_str!` 的斜杠类名 |
| B4 | `Bad JNI version returned from JNI_OnLoad` | 返回了 JNI_VERSION_1_8 等（ART/旧 JVM 要求） | 返回 `JNI_VERSION_1_6`（桌面也可） |
| B5 | `SIGABRT` 紧跟 Rust panic 打印 | panic 穿过了 `extern` 边界 | `with_env`/`native_method!` 的 catch_unwind 守卫；**别设 `panic=abort`**（会 abort 无解） |
| B6 | 桌面 JVM 退出时挂住 | Rust 线程 Attach 了 JVM 但没 detach，DestroyJavaVM 在等 | 退出前 `runtime.shutdown_timeout()` 并 join；用可 detach API；线程用 daemon 可不行（JNI attach 是非 daemon） |
| B7 | 在 Rust 线程里 `ClassNotFoundException` | `FindClass` 用系统类加载器 | 在 `JNI_OnLoad` 里缓存 class 的 global ref；或从 Java 传入 ClassLoader |
| B8 | `JNI DETECTED ERROR IN APPLICATION` / 本地引用表溢出 | 循环里创建 local ref 超 16 | `env.with_local_frame(capacity) { env -> ... }`；长期保存 `new_global_ref` |
| B9 | `improper_ctypes_definitions` on JNI_OnLoad | 0.22 的 `JavaVM` 按值传（非 repr(C)） | 用 `*mut jni::sys::JavaVM` + `JavaVM::from_raw` |
| B10 | 某次 JNI 调用后行为错乱 | 上一次调用抛了 Java 异常还接着调 | 遇见 `Err(JavaException)` 立刻 `?` 交给 `resolve`，不要 `.ok()`；`env.exception_check()` |
| B11 | 传 DirectByteBuffer 后崩 | Java 的 buffer 被 GC 了 | Rust 持有期间持 `GlobalRef` 到 buffer |
| B12 | 中文/emoji 乱码 | JNI 是 **MUTF-8**（modified UTF-8）不是 UTF-8 | 用 `mutf8_chars` / `JString::from_str` 等 crate helper |
| B13 | Rust 1.81 后 `extern "system"` panic → 直接 abort | 语言规定 | 同上；`catch_unwind` 包住 body 的所有路径（含 drop） |
| B14 | `jni` 0.22.0 / 0.22.1 莫名 soundness 崩 | 两版已 yanked | 用 ≥0.22.2（MSRV 1.85） |
| B15 | 两个 jni 版本并存 → attach 状态错乱 | `JavaVM::singleton()` 不共享 | `cargo tree -d`，统一版本 |
| B16 | JDK 24+ 启动 stderr 刷 `WARNING: A restricted method...` | JEP 472 限制 JNI/FFM | `jvmArgs += --enable-native-access=ALL-UNNAMED` |
| B17 | 用了 FFM 后 Hot Reload 不工作 | Hot Reload 要求 JVM target ≤ Java 21，FFM 要 JDK 22+ | 二选一：JDK21+UniFFI/JNI，或放弃 hot reload |
| B18 | JNI 签名写错，编译全过，运行时才炸 | JNI 没有编译期检查 | 每个导出函数一个集成测试；`native_method!` 的 abi_check 首个调用会报 |
| B19 | JNA 传中文变 `???` | JNA 默认平台编码（Windows=GBK） | 用 `byte[]`(UTF-8) 或设 `-Djna.encoding=UTF-8` |
| B20 | Windows 上 `long` 类型对不上 | C `long` 在 Windows 是 32 位（LP64 vs LLP64） | 用 `i32/i64`；FFM 用 `Linker.canonicalLayouts()` |
| B21 | JNA 结构体字段错位/崩溃 | 对齐不一致 | `#[repr(C)]` + JNA `Structure` 的 `@FieldOrder`、`Alignment`；测试 sizeof |
| B22 | Rust 线程回调 JNA 卡顿 | 每次 attach/detach 很贵 | `AttachCurrentThread`（文档建议）+ 减少回调频率 |
| B23 | Rust 2024 写 `#[no_mangle]` 报错 | 新语法要求 `#[unsafe(no_mangle)]` | 用 `#[unsafe(no_mangle)]` / `#[unsafe(export_name=...)]` |
| B24 | Windows 32 位 JVM 调用崩 | 用了 `extern "C"` | JNI 一律 `extern "system"` |
| B25 | 在 async `.await` 之后用 env → 编译不过/UB | JNIEnv 生命周期只在调用帧 | 不要跨 await/线程保存 `Env`；只存 `JavaVM` + GlobalRef |
| B26 | `Mutex` poisoned / 跨 FFI 持锁死锁 | Rust 线程 panic 时锁中毒 | `lock().unwrap_or_else(PoisonError::into_inner)`；别在持锁时回调 Java |
| B27 | UniFFI：`no metadata found` / bindgen 找不到 | 忘 `uniffi::setup_scaffolding!()`、`--library` 传了旧文件 | 加 setup；先 cargo build 再 bindgen；同版本 |
| B28 | UniFFI async：`no reactor running` | 没写 `async_runtime = "tokio"` | `#[uniffi::export(async_runtime = "tokio")]` |
| B29 | UniFFI 重新生成后 Kotlin 仍旧签名 | 生成任务没接进 srcDir / 增量 | 让 Gradle 的 srcDir 指向 outDir 且 task 成为 compileKotlin 依赖 |

### C. 打包 / 分发

| # | 症状 / 坑 | 根因 | 解法 |
|---|---|---|---|
| C1 | Windows 上 `packageDmg` 被跳过 | 跨平台打包不支持 | 用对应 OS 的 runner；`targetFormats` 只留当前要的（本仓库的 Dmg 属多余） |
| C2 | Linux 打的 deb 在 Ubuntu 20.04 装不上 | 依赖是从构建机 lib 推导的（如 `libasound2t64`） | 在最低支持版本（ubuntu 20.04 容器）上构建 |
| C3 | `run` 正常，安装后 `ClassNotFoundException` | jlink 没带够模块 | `modules(...)` / `suggestModules` / `includeAllModules` |
| C4 | 打了包 native 库找不到（IDE 能跑） | `appResourcesRootDir` 没配 / 只用 `java.library.path` | 用 `compose.application.resources.dir` 的绝对路径 load |
| C5 | 开发时 `compose.application.resources.dir` 是 null | 该属性只在打包后存在 | `NativeLoader` 分支：dev 用 target/release 路径 |
| C6 | Linux 包后 sidecar 不可执行 | jpackage 拷贝丢 `+x` | Gradle 里 `setExecutable(true)`；或运行时补 `chmod` |
| C7 | 升级安装后设置丢了 | 升级改写安装目录下的配置文件 | 配置一律放用户数据目录（`%LOCALAPPDATA%`/`~/.config`），不写安装目录 |
| C8 | 改名后新装不覆盖旧版（出现两份） | `upgradeUuid` 由 app 名派生，改名即断 | 显式写死 `upgradeUuid`，永不变 |
| C9 | `packageVersion` 报错 | msi/exe 仅 `MAJOR.MINOR.BUILD`（≤255/≤255/≤65535）；deb 规则另定；rpm 不能 `-` | 按 11.4 表 |
| C10 | 开了 obfuscate 后路由序列化炸：`Serializer for class 'X' is not found` | serialization 反射被混淆 | 加 keep 规则；跑 `runRelease` 验证 |
| C11 | 开 ProGuard 后 JNI 方法找不到 | 类/方法被改名 | `-keepclasseswithmembernames class * { native <methods>; }` |
| C12 | `runRelease` 才暴露的问题 | 平时只跑 `run` | 每个 release 通道都跑 `runReleaseDistributable` |
| C13 | AOT training run 在 CI 卡住 | 没有图形环境 / 等用户点 | CI 加 Xvfb；在 `main` 检测 `compose.aot.training-run` 后自动退出 |
| C14 | JDK 25 上 ProGuard 报版本旧 | 1.12 之前默认旧版 | `version.set("7.8.0")`（1.12 起默认） |
| C15 | Linux 包名非法 | `packageName` 用大写/空格 | `linux.packageName = "mutiplatform"`（小写） |
| C16 | 安装后有黑框 | `console = true` | GUI 用 `console = false`（默认） |
| C17 | Windows SmartScreen “未知发布者” | 没签名 | 代码签名证书 + signtool；至少文档告知用户 |
| C18 | 应用内更新后起不来（MSI 成功但 exe 不启动） | app 还在跑就装 MSI → RestartManager | 先退出 app 再装（分开 updater 进程） |
| C19 | `packageUberJarForCurrentOS` 的 fat jar 没有 skiko 原生 | 依赖了错误的 `compose.desktop.currentOs` 别名方式 | 用官方 `packageUberJarForCurrentOS`（要求 `compose.desktop.currentOs`）或改用 `ui-skiko` 显式依赖；优先用安装包分发 |
| C20 | `runtime` 依赖的 DLL 找不到（libssl 等） | 动态依赖系统库 | 用 rustls；把依赖 dll 放同目录；Windows 搜索顺序仅 exe 目录 |

### D. Compose / 运行时 / 平台

| # | 症状 / 坑 | 根因 | 解法 |
|---|---|---|---|
| D1 | `IllegalStateException: Module with the Main dispatcher is missing` | 缺 `kotlinx-coroutines-swing` | `impl...:kotlinx-coroutines-swing`（本仓库 desktopApp 已有） |
| D2 | 点按钮后界面卡死 | 在 UI 线程直接调阻塞 FFI | `withContext(Dispatchers.IO)`；结果回 Main |
| D3 | Linux 中文显示 □ | 无 CJK 字体 | 打包 Noto Sans SC 等字体（`composeResources/font`），设 `FontFamily`；fontconfig 提供 fallback |
| D4 | 输入法打不了中文 | 旧 `BasicTextField(value=String)` 对 IME 支持差 | 用 `TextField(state = TextFieldState())` / state-based `BasicTextField`（1.9+） |
| D5 | Linux 启动崩/黑窗（Wayland） | Skiko Linux 依赖 X11 | 用 XWayland；**不要设 `-Dawt.toolkit.name=WLToolkit`**；等 SKIKO-28 |
| D6 | Windows 花屏/闪烁/黑屏 | 渲染后端/驱动问题 | `SKIKO_RENDER_API=OPENGL` / `DIRECT3D` / `SOFTWARE` 逐个试；`skiko.renderApi` |
| D7 | Linux 透明/无边框窗口不绘制 | 某些合成器 | 不透明 + 普通窗口 fallback |
| D8 | 高 DPI 模糊/控件溢出 | 缩放 125/150% | 用 dp/sp；`LocalDensity`；实测 3 档缩放 |
| D9 | 中文文件名乱码 | 没显式 UTF-8 | `jvmArgs += -Dfile.encoding=UTF-8`；流用 `InputStreamReader(stream, UTF_8)` |
| D10 | 从双击图标启动找不到 `resources` | 打包后 cwd 是 `C:\Windows\System32` / `/` | 绝对路径，用 `compose.application.resources.dir` |
| D11 | 写配置报权限错误 | 写 `Program Files` / `/usr` | 用户目录（AppData / XDG） |
| D12 | 单实例的 `tryLock` 偶发 IOException | 杀软等干扰 | retry + 降级到 socket；不要把锁文件放下载目录 |
| D13 | 屏幕阅读器读不到 | Linux 不支持；Windows JAB 默认关 | Windows：`jabswitch /enable` + `modules("jdk.accessibility")`；Linux 已知不支持（改键盘可达性） |
| D14 | Linux 托盘不显示 | DE 无托盘协议（GNOME） | 提供菜单里入口/通知替代；`Tray` 可用性检测 |
| D15 | `Desktop.getDesktop().browse` 抛 `UnsupportedOperationException` | Linux 没注册默认 handler | try/catch 备用方案 |
| D16 | 同名不同大小写文件互相覆盖 | Linux 区分大小写、Windows 不 | 统一命名规范 |
| D17 | `user.dir` 不对 | launcher 的 cwd 不定 | 一律绝对路径 |
| D18 | 窗口位置/大小在多个显示器乱跑 | 旧 WindowState API 限制 | 1.12 v2 API（`androidx.compose.ui.window.v2`） |
| D19 | 一个窗口 `remember` 在另一窗口不共享 | remember 是 composition 作用域 | 状态上提到 ViewModel/application 级 |
| D20 | `remember { heavy() }` 卡 UI | composition 里算重活 | `LaunchedEffect` + 加载态；`remember(key)` |
| D21 | 桌面 `collectAsStateWithLifecycle` 不可用 | lifecycle 版本 <2.8 无 common 实现 | 升 `lifecycle-runtime-compose`；或用 `collectAsState` |
| D22 | UI 测试在 CI 报 HeadlessException | 无显示器 | `xvfb-run -a ./gradlew :shared:desktopTest` |
| D23 | `@Preview` 在 common 看不到 | preview 依赖 Android target（1.10 改版） | 看 compose-previews 文档；或只 desktop 先跑起来 |
| D24 | `/tmp` 下 load .so 失败 | `/tmp` 可能 `noexec` | 用 app 目录或用户数据目录 |
| D25 | Linux 文件选择框没反应 | AWT FileDialog 依赖 DE 的 GTK/portal | 实测各 DE；备用 Swing JFileChooser |

### E. sidecar / 进程

| # | 症状 / 坑 | 根因 | 解法 |
|---|---|---|---|
| E1 | 子进程写了东西父进程永远读不到，最后卡死 | 管道缓冲满 → 双方向死锁 | 并发读 stdout+stderr；不要先 `waitFor` 再读 |
| E2 | JSON 解析总失败 | `redirectErrorStream(true)` 把日志混进 stdout | 分开读；Rust 日志写 stderr |
| E3 | Rust 的 println 没输出 | 管道下 stdout 是块缓冲 | 每条消息 `flush()`，或用 `tokio::io::stdout` 显式 flush |
| E4 | 主程序崩了 sidecar 还在 | 没有父子绑定 | Windows JobObject `KILL_ON_JOB_CLOSE`；Linux 心跳超时 / PR_SET_PDEATHSIG |
| E5 | 杀死父进程，孙进程没死 | 只杀直接子进程 | `ProcessHandle.descendants()` 递归；进程组 |
| E6 | Windows 启动时闪黑框 | console 子进程 | `CREATE_NO_WINDOW`（javaw 启动器一般自动）；或用 JNA CreateProcess |
| E7 | 第一个请求偶发失败 | 子进程还没初始化完 | 等 `ready`/`ping` 握手 + 超时；挂了重试 |
| E8 | 子进程中文变乱码 | 流没指定 UTF-8 | `bufferedReader(Charsets.UTF_8)`；Rust 端也是 UTF-8 |
| E9 | localhost 的端口冲突 / 防火墙弹窗 | 绑 0 端口随机 / 固定端口冲突 | `ServerSocket(0)` 取端口 + 通过 stdout 握手回报；只绑 127.0.0.1；加 token |
| E10 | 更新时 “文件被占用” | exe/dll is locked | 退旧进程再替换；rename 临时文件 |
| E11 | 子进程读不到文件 | cwd 是父进程的（可能 System32） | `ProcessBuilder.directory(dir)` 或绝对路径 |
| E12 | 子进程输出太大 OOM | 没有限长 | 最大行限制；读满就拒绝；流式分块 |
| E13 | `waitFor()` 不返回 | 子进程阻塞在写到满的管道 / 死锁 | 同上；用 `waitFor(timeout)` + 超时 kill |
| E14 | stderr 很长无人读 → 同样死锁 | stderr 单独也是 64K 缓冲 | 两个流都要读（单独线程/IO协程） |
| E15 | 每次启动子进程慢 100ms+ | 每次 new | 常驻 sidecar；或 warm pool；懒启动 |

---

## 15. 建议的落地路线图

### 阶段 0：把环境钉死（半天）

1. 确认 `./gradlew :desktopApp:run` / `:desktopApp:createDistributable` 能跑。
2. 读一遍官方兼容页：Kotlin ↔ Gradle ↔ CMP 的版本表；把 Gradle wrapper 对齐到 9.8.1（或记录 9.9.3 的告警）。
3. 建 `rust/`：`cargo new --lib core`、`cargo new --lib ffi`；`cargo test` 过。
4. 在 CI 上加 2 个 runner 的空构建（此刻先不打包）。

### 阶段 1：竖切一条最小链路（1–2 天）

1. `ffi` 加 `uniffi`，写 `add`/`hello` 一个函数 → 生成 Kotlin → Gradle 接好 → 在 `desktopApp` 的按钮里调用。
2. 测 **dev**（`./gradlew :desktopApp:run`，用 `jna.library.path`）与 **packaged**（`appResourcesRootDir` + `compose.application.resources.dir`）两种情况。
3. 加 `--enable-native-access=ALL-UNNAMED`（若用 JDK 24+）。
4. 在 `shared/commonMain` 抽出 `BackendGateway` 接口 + Fake。

### 阶段 2：可靠性基础（2–4 天）

1. `BridgeError` 统一错误模型；Kotlin 异常映射；`catch_unwind` 守卫 + panic hook。
2. 日志：Kotlin 写文件、Rust tracing 写同一目录；崩溃时导出。
3. 线程：`Dispatchers.IO` 调 FFI、`Dispatchers.Main` 刷 UI；`Application` 退出时释放。
4. 测试：JVM 集成测试（每个函数调一次）、UI 测试（Fake）、`runDistributable` 冒烟。

### 阶段 3：打包与发布（1–3 天）

1. `targetFormats(Msi, Deb)`；`upgradeUuid`、icon、`debMaintainer`；`appResourcesRootDir` 两平台文件放好。
2. CI 矩阵：windows-latest → `packageMsi`；ubuntu-22.04（或 20.04 容器）→ `packageDeb`；artifact。
3. `runReleaseDistributable` 验证 ProGuard（如果需要）；AOT 可后置。
4. 签名计划（Windows 证书），版本号规范。

### 阶段 4：体验与长尾（持续）

1. 字体 / IME / HiDPI / Wayland / 深色模式 / 无障碍 的测试 Checklist。
2. 自动更新（v2 再做）。
3. 性能基线与优化（AppCDS/AOT、渲染后端切换、懒加载）。
4. 可选：拆 sidecar 做崩溃隔离/多语言。

### 够用就好的默认技术选型（TL;DR）

- **桥**：UniFFI 0.32（cdylib + JNA 5.12+）
- **构建**：Gradle 9.8.1 + Kotlin 2.5.0 + CMP 1.13.0 + JDK 21（保 hot reload）
- **打包**：`Msi` + `Deb`；`appResourcesRootDir` 放 `.dll/.so`；`upgradeUuid` 固定
- **线程**：UI 主线程只做 UI；IO 用 `Dispatchers.IO`；Rust 线程 attach 用 `AttachCurrentThread`
- **观测**：tracing → 文件；panic hook → 文件；启动/退出日志
- **发布**：GitHub Actions 双 OS matrix；`runDistributable` 冒烟；主流程 E2E
- **可选**：不稳定的模块拆 sidecar（stdio NDJSON + JSON-RPC 2.0 + token）

---

## 16. 参考资料与延伸阅读

> 标注「官方」= 一手来源（首选）；「源码/issue」= 可核对的事实来源；「社区」= 二手经验，按需采纳。
> 全部链接访问于 2026-12-22。

### 16.1 Compose Multiplatform / Kotlin 官方文档（核心必读）

| 内容 | 链接 |
|---|---|
| What's new in Compose Multiplatform 1.13.0（1.13 新特性：AppCDS/AOT、DirectX resize、缩小包体） | https://kotlinlang.org/docs/multiplatform/whats-new-compose-113.html |
| What's new in 1.12.2（窗口 API v2、Hot Reload MCP） | https://kotlinlang.org/docs/multiplatform/whats-new-compose-112.html |
| What's new in 1.10.x（依赖别名弃用） | https://kotlinlang.org/docs/multiplatform/whats-new-compose-110.html |
| **Compatibility and versions**（JDK/Skia/jpackage 限制、CMP↔Jetpack 版本表） | https://kotlinlang.org/docs/multiplatform/compose-compatibility-and-versioning.html |
| **Kotlin Multiplatform compatibility guide**（Kotlin↔Gradle↔AGP 表、2.5 withJava 等） | https://kotlinlang.org/docs/multiplatform/multiplatform-compatibility-guide.html |
| Configure a Gradle project（KGP 支持 Gradle 版本表） | https://kotlinlang.org/docs/gradle-configure-project.html |
| **Native distributions**（jpackage、jlink、appResourcesRootDir、ProGuard、AppCDS/AOT、各 OS 选项） | https://kotlinlang.org/docs/multiplatform/compose-native-distribution.html |
| **Compose Hot Reload**（JBR/Java 21 限制、MCP server） | https://kotlinlang.org/docs/multiplatform/compose-hot-reload.html |
| Desktop-only API（Window、Tray、MenuBar、快捷键、Swing 互操作） | https://kotlinlang.org/docs/multiplatform/compose-desktop-components.html |
| Top-level windows management（含 1.12 的 v2 API） | https://kotlinlang.org/docs/multiplatform/compose-desktop-top-level-windows-management.html |
| 桌面无障碍支持（Windows JAB、Linux 不支持） | https://kotlinlang.org/docs/multiplatform/compose-desktop-accessibility.html |
| 桌面 JUnit UI 测试 | https://kotlinlang.org/docs/multiplatform/compose-desktop-ui-testing.html |
| 跨平台 Compose UI 测试 | https://kotlinlang.org/docs/multiplatform/compose-test.html |
| Multiplatform ViewModel | https://kotlinlang.org/docs/multiplatform/compose-viewmodel.html |
| Lifecycle | https://kotlinlang.org/docs/multiplatform/compose-lifecycle.html |
| Platform-specifics（各平台默认行为差异） | https://kotlinlang.org/docs/multiplatform/compose-platform-specifics.html |
| Compose previews | https://kotlinlang.org/docs/multiplatform/compose-previews.html |
| Multiplatform resources | https://kotlinlang.org/docs/multiplatform/compose-multiplatform-resources.html |
| Images and in-app icons（窗口图标/托盘图标） | https://kotlinlang.org/docs/multiplatform/compose-desktop-images.html |
| Background tasks | https://kotlinlang.org/docs/multiplatform/compose-background-tasks.html |
| What's new in Kotlin 2.5.0 | https://kotlinlang.org/docs/whatsnew25.html |

### 16.2 Release notes / 源码 / issue（核对事实用）

| 内容 | 链接 |
|---|---|
| CMP 1.13.0 release | https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.13.0 |
| CMP CHANGELOG（所有版本的 migration notes） | https://github.com/JetBrains/compose-multiplatform/blob/master/CHANGELOG.md |
| Compose Hot Reload 仓库 | https://github.com/JetBrains/compose-hot-reload |
| Compose Hot Reload README | https://github.com/JetBrains/compose-hot-reload#readme |
| JetBrains Runtime | https://github.com/JetBrains/JetBrainsRuntime |
| Kotlin 2.5.0 release | https://github.com/JetBrains/kotlin/releases/tag/v2.5.0 |
| Compose tutorials（desktop） | https://github.com/JetBrains/compose-multiplatform/tree/master/tutorials |
| `currentOs` 弃用的 commit 说明 | https://github.com/JetBrains/compose-multiplatform/commit/8b3860dcd2a9f11ab20b3a3fb825c138a0ecda9e |
| ProGuard + navigation serialization 的 PR | https://github.com/JetBrains/compose-multiplatform/pull/5384 |
| configuration cache issue（旧） | https://github.com/JetBrains/compose-multiplatform/issues/4647 |
| SKIKO Wayland 支持 issue | https://youtrack.jetbrains.com/issue/SKIKO-28 |
| jpackage deb 依赖与构建机的问题（OpenJDK 邮件） | https://mail.openjdk.org/archives/list/core-libs-dev@openjdk.org/message/HV32FWBEEF3A2A2732Q7UG7FCLDSXI2G/ |

### 16.3 JDK 规范 / JEP / 工具

| 内容 | 链接 |
|---|---|
| **JEP 454：Foreign Function & Memory API（JDK 22 正式）** | https://openjdk.org/jeps/454 |
| **JEP 472：Prepare to Restrict the Use of JNI（JDK 24 警告）** | https://openjdk.org/jeps/472 |
| JEP 310：Application Class Data Sharing | https://openjdk.org/jeps/310 |
| JEP 514：Ahead-of-Time Command-Line Ergonomics（AOT cache） | https://openjdk.org/jeps/514 |
| JEP 380：Unix Domain Socket Channels（JDK 16） | https://openjdk.org/jeps/380 |
| JEP 400：UTF-8 by Default（JDK 18） | https://openjdk.org/jeps/400 |
| JEP 282：jlink | https://openjdk.org/jeps/282 |
| jpackage man page（JDK 25） | https://docs.oracle.com/en/java/javase/25/docs/specs/man/jpackage.html |
| jlink man page | https://docs.oracle.com/en/java/javase/25/docs/specs/man/jlink.html |
| java man page（--enable-native-access） | https://docs.oracle.com/en/java/javase/25/docs/specs/man/java.html |
| Restricted methods 说明 | https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/doc-files/RestrictedMethods.html |
| jextract（FFM 的 C 头绑定生成器） | https://github.com/openjdk/jextract |
| jextract 教程（dev.java） | https://dev.java/learn/jvm/other-tools/complementary/jextract/ |
| Windows Job Objects | https://learn.microsoft.com/en-us/windows/win32/procthread/job-objects |
| Windows Process Creation Flags（CREATE_NO_WINDOW） | https://learn.microsoft.com/en-us/windows/win32/procthread/process-creation-flags |

### 16.4 Rust ↔ JVM FFI 资料

| 内容 | 链接 |
|---|---|
| `jni` crate 0.22.3 文档（含 EnvUnowned / with_env / native_method!） | https://docs.rs/jni/0.22.3/jni/index.html |
| jni-rs 仓库 + mylib-example | https://github.com/jni-rs/jni-rs |
| **rust-jni 实战清单（超全，0.22 API、失败排查表、JNI_OnLoad 模板）** | https://github.com/po4yka/rust-skills/blob/6da5bf398a8c06b9114a6d417cf7adb44a3eb841/skills/rust-jni/SKILL.md |
| UniFFI 仓库 | https://github.com/mozilla/uniffi-rs |
| UniFFI Kotlin Gradle 集成（JNA ≥5.12、coroutines ≥1.6、AttachCurrentThread 建议） | https://github.com/mozilla/uniffi-rs/blob/main/docs/manual/src/kotlin/gradle.md |
| UniFFI 绑定生成（uniffi-bindgen --library） | https://github.com/mozilla/uniffi-rs/blob/main/docs/manual/src/tutorial/foreign_language_bindings.md |
| UniFFI CHANGELOG（0.32.x breaking changes） | https://github.com/mozilla/uniffi-rs/blob/main/CHANGELOG.md |
| UniFFI Kotlin Multiplatform 绑定（第三方 fork） | https://github.com/UbiqueInnovation/uniffi-kotlin-multiplatform-bindings |
| JNA 仓库 | https://github.com/java-native-access/jna |
| FFM 的 Rust 使用指南（rustbridge 文档，社区） | https://github.com/jrobhoward/rustbridge/blob/main/docs/using-plugins/JAVA_FFM.md |
| Rust 参考：Cargo 的 `panic` 配置 | https://doc.rust-lang.org/cargo/reference/profiles.html#panic |
| Rust 2024：`unsafe` attributes（`#[unsafe(no_mangle)]`） | https://doc.rust-lang.org/edition-guide/rust-2024/unsafe-attributes.html |
| cargo-xwin（Linux 交叉 Windows） | https://github.com/rust-cross/cargo-xwin |
| cargo-zigbuild（旧 glibc 交叉） | https://github.com/rust-cross/cargo-zigbuild |
| cross（容器交叉编译） | https://github.com/cross-rs/cross |
| directories crate（各平台用户目录） | https://crates.io/crates/directories |

### 16.5 社区经验 / 延伸（传闻级，需自己验证）

| 内容 | 链接 |
|---|---|
| Compose + Tauri（把 Compose Web 塞 Tauri 的 hack；不推荐主线，但可了解） | https://gist.github.com/terrakok/bb876b257adfdedffdd6fda98457c8ce |
| Compose Desktop 的 `SKIKO_RENDER_API` 切换说明（社区 wiki） | https://github.com/amir1376/ab-download-manager/wiki/Change-the-renderApi |
| 社区讨论：Wayland 与 Compose Desktop（2025） | https://slack-chats.kotlinlang.org/t/26946471/hi-there-is-there-a-way-to-try-out-the-new-awt-wayland-backe |
| 社区：Linux fallback 字体崩溃（simplex-chat 计划文档） | https://github.com/simplex-chat/simplex-chat/blob/3d1abbbb916dc742f3fec82fe2901d813be73a40/plans/2026-11-13-linux-fallback-font-crash.md |
| 社区：Windows 内更新 MSI 失败（simplex-chat 计划文档） | https://github.com/simplex-chat/simplex-chat/blob/3d1abbbb916dc742f3fec82fe2901d813be73a40/plans/2026-06-23-fix-windows-msi-update-running-app.md |
| 社区：OneAI 的跨平台机制（FFI → JSON-RPC sidecar 的迁移实录） | https://raw.githubusercontent.com/Marssssss/OneAI/04547cf882229ddc44f8d3e1045a86a54b933220/docs/cross-platform-mechanism_EN.md |
| 社区：用 UniFFI 的 Windows 桌面 Compose 例子（vle 的 FFI 计划） | https://github.com/miguelju/vle/blob/v0.16.0/docs/plans/delivery/ANDROID_FFI_PLAN.md |
| 社区：Compose Desktop 的 Swing 互操作文档 | https://kotlinlang.org/docs/multiplatform/compose-desktop-swing-interoperability.html |

### 16.6 官方文档里的其他「桌面专属」入口（按需查）

- Window 图标的设置：https://kotlinlang.org/docs/multiplatform/compose-desktop-images.html
- Tray 与通知：https://kotlinlang.org/docs/multiplatform/compose-desktop-tray.html
- 菜单栏：https://kotlinlang.org/docs/multiplatform/compose-desktop-menu-bar.html
- 键盘事件：https://kotlinlang.org/docs/multiplatform/compose-desktop-keyboard.html
- Tab 导航：https://kotlinlang.org/docs/multiplatform/compose-desktop-tabbing.html
- 鼠标事件：https://kotlinlang.org/docs/multiplatform/compose-desktop-mouse-events.html
- 右键菜单：https://kotlinlang.org/docs/multiplatform/compose-desktop-context-menus.html
- 滚动条：https://kotlinlang.org/docs/multiplatform/compose-desktop-scrollbars.html
- Tooltip：https://kotlinlang.org/docs/multiplatform/compose-desktop-tooltips.html
- Swing 互操作：https://kotlinlang.org/docs/multiplatform/compose-desktop-swing-interoperability.html

---

## 17. 附录：JNI 名称修饰速查

JNI 的 native 方法名解析规则（[JNI Spec: Resolving Native Method Names](https://docs.oracle.com/en/java/javase/21/docs/specs/jni/design.html#resolving-native-method-names)）：

1. 前缀 `Java_`。
2. 类的全限定名（点换 `_`）。
3. 再接方法名。
4. 转义：方法名里的 `_` → `_1`；`$`（Kotlin 内部类）→ `_00024`；非 ASCII → `_0XXXX`（UTF-16 code unit 的 4 位十六进制）。
5. 重载时追加 `__` + 参数签名；签名编码：`Ljava/lang/String;` → `Ljava_lang_String_2`（`/`→`_`，`;`→`_2`）。
6. Kotlin top-level 函数在 `文件名Kt` 类里；`@file:JvmName("Foo")` 可改名；`object` 的 `external fun` 是实例方法（第二个参数是 `jobject`），`@JvmStatic` 才是 `jclass`。

例：
- `com.hamster.mutiplatform.bridge.NativeCore.nativeGreet(String)`（非重载）→
  `Java_com_hamster_mutiplatform_bridge_NativeCore_nativeGreet`
- 若重载 → `..._nativeGreet__Ljava_lang_String_2`

**推荐做法**：不手写名字。用 `jni::native_method!` / `jni::jni_mangle!`（0.22）或 `JNI_OnLoad` + `RegisterNatives`，让编译期检查描述符；否则 `UnsatisfiedLinkError` 的 “tried ... and ...” 会告诉你它找了哪些名字，可以拿去 `nm -D` / `dumpbin /exports` 对。

---

### 附：本文档的事实依据与免责声明

- 本文所有版本号、发布日期、官方限制均来自 2026-12-22 可访问的 Kotlin / JetBrains / OpenJDK 官方页面及对应源码仓库；社区经验、issue 链接标注为「社区」或「issue」，请以实测为准。
- 互联网资料有时效；Kotlin 2.6、CMP 1.14 出来之后请按同一份「16.1 官方文档核心必读」再次确认。
- 文中 `build.gradle.kts` 片段为示意，实际改动请先备份并按本仓库的 `libs.versions.toml` 约定落地（本文件没有修改除 `doc/` 以外的任何文件）。


