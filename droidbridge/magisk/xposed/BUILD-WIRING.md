# Module 3 — Build wiring (LSPosed Modern API 102 light bridge)

> 本文件是统筹方在打包时必须执行的步骤清单。本次任务**只新增文件，未改任何
> 既有文件**（10 个 chmod-444 锁定文件 SHA 已复核，全部未变；见 §7）。
> 本模块**未编译、未真机验证**——原因见 §6。编译通过只是入场券，真机截图门
> 与 LSPosed 实测之后才算完成。

## 1. 新增文件清单（都在 `droidbridge/magisk/xposed/` 下）
| 文件 | 作用 |
|---|---|
| `README.md` | 设计、hook 清单、状态机、自审结果 |
| `BUILD-WIRING.md` | 本文件 |
| `toggle-bridge.sh` | 总开关脚本（su 下运行，见 §5） |
| `build.gradle.kts.fragment` | 依赖 + source-set + R8 片段 |
| `src/main/resources/META-INF/xposed/module.prop` | `minApiVersion=102 / targetApiVersion=102 / staticScope=false / exceptionMode=protective` |
| `src/main/resources/META-INF/xposed/scope.list` | 最小作用域 4 行，无通配符 |
| `src/main/resources/META-INF/xposed/java_init.list` | 入口 `com.droidbridge.xposed.MuseXposedModule` |
| `src/main/java/com/droidbridge/xposed/MuseXposedModule.kt` | 入口：`onPackageLoaded` / `onSystemServerStarting` |
| `src/main/java/com/droidbridge/xposed/BridgeGate.kt` | 总开关 + allow-list + 错误码 |
| `src/main/java/com/droidbridge/xposed/BridgeChannel.kt` | 本机 socket 事件发送 |
| `src/main/java/com/droidbridge/xposed/SystemHooks.kt` | system_server：`AlarmManagerService.setImpl` |
| `src/main/java/com/droidbridge/xposed/AppHooks.kt` | 命名 App：`Activity.onResume`（默认全关） |
| `app-side/XposedBridgeStatus.kt` | 状态模型 + SharedPreferences 读取 |
| `app-side/XposedBridgeListener.kt` | 抽象 socket 服务端 |
| `app-side/XposedBridgeDiagnosticsCard.kt` | 诊断卡片（palette only） |

## 2. 依赖 — 关键结论：离线缓存里没有，必须联网或 vendor
- 2026-12-11 实测：`gradle-home/caches/modules-2/files-2.1/` 共 120 个 group，
  `grep -i yuki|lsposed|xposed|highcapable` **零命中**。
- 依赖（plain libxposed API 102，**不用 YukiHookAPI**——YukiHookAPI 同样不在
  缓存里，且 plain API 已足够薄，少一个依赖就少一份风险）：
  - `compileOnly("io.github.libxposed:api:102.0.0")`（Maven Central，AAR，
    运行时由 LSPosed 提供，不打进 APK）。
  - `io.github.libxposed:service` **不引**：桥接用 LocalSocket + flag 文件，
    不需要 service / Remote Preferences。
- 首次构建二选一：
  - (a) 联网构建一次，让 Gradle 从 Maven Central 拉取（`mavenCentral()` 已在
    `settings.gradle.kts` 里）；或
  - (b) 离线 vendor：`curl -fsSL -o libs/libxposed-api-102.0.0.aar https://repo.maven.apache.org/maven2/io/github/libxposed/api/102.0.0/api-102.0.0.aar`
    然后 `compileOnly(files("libs/libxposed-api-102.0.0.aar"))`。
    （该 AAR 地址见上游 note-watermark 迁移记录；下载后务必核对 SHA 再提交进仓。）
- 依赖校验：构建后 `unzip -l app.apk | grep META-INF/xposed` 必须列出
  `module.prop / scope.list / java_init.list` 三个文件，缺一不可。

## 3. 编译接线（推荐方案 B：源码并入 :root-frontend）
- `droidbridge/root-frontend/build.gradle.kts` 增加 §2 的 `compileOnly` 依赖。
- source-set（二选一，推荐直接复制文件，改动最小、最直观）：
  - (B1) 把 `xposed/src/main/java/com/droidbridge/xposed/*.kt` 复制到
    `root-frontend/src/main/java/com/droidbridge/xposed/`；
    把 `xposed/src/main/resources/META-INF/xposed/*` 复制到
    `root-frontend/src/main/resources/META-INF/xposed/`；
    把 `app-side/*.kt` 复制到 `root-frontend/src/main/java/com/droidbridge/root/`。
  - (B2) 不复制，改 `sourceSets.named("main")` 加三个 `srcDir`（见
    `build.gradle.kts.fragment`）。效果相同，但跨目录 srcDir 在增量构建时
    容易踩坑，优先 B1。
- 不推荐独立 `:xposed-bridge` library 模块：library 的 `META-INF/xposed/*`
  是否被 AGP 合并进 APK 未经验证，踩坑成本高于收益。
- R8：把 fragment 里的三行 keep 规则追加到 App 的 proguard 文件。
- 构建命令（等 v6.3 构建结束、内存空闲后再跑；本次任务禁止跑 Gradle）：
  `cd droidbridge && ./gradlew :root-frontend:assembleRelease`。

## 4. 打包时必须做的既有文件改动（精确步骤，本次未做）
1. `root-frontend/build.gradle.kts`：加 `compileOnly("io.github.libxposed:api:102.0.0")`
   + R8 keep 规则（§3）。
2. `root-frontend/src/main/java/com/droidbridge/root/RootApplication.kt`
   （锁定文件，统筹方亲自改）：`onCreate()` 内加一行
   `XposedBridgeListener.start(this)`（放隧道/daemon 启动附近即可）。
3. `root-frontend/src/main/java/com/droidbridge/root/ChatDiagnosticsPage.kt`
   （非锁定）：诊断列中隧道区旁加
   `XposedBridgeDiagnosticsCard(status = XposedBridgeStatusStore.read(context), onRefresh = { /* 重新 read 并 recompose */ })`。
4. Magisk `droidbridge/magisk/module.prop`：**无需改动**（LSPosed 读的是 APK 内
   `META-INF/xposed/module.prop`，不是 Magisk 的 module.prop；id 仍为
   `muse-phone-agent`，版本跟随 v6.3.0）。
5. Magisk 模块 zip 内附带 `toggle-bridge.sh` 一份（放到模块根目录，方便
   `su -c sh /data/adb/modules/muse-phone-agent/toggle-bridge.sh …` 调用）。
6. 打包后校验（§2 末尾的 `unzip -l`）+ 锁文件 SHA 复核（§7）。

## 5. 总开关与首次启用（真机步骤）
1. 刷入含本模块的 APK 后，**先不要开**：默认 flag 文件不存在 = 全关，
   手机行为与原来完全一致。
2. LSPosed Manager 里启用模块，作用域只勾 `system`（system_server）——
   QQ/微信/时钟先不勾；重启生效。
3. `su -c sh /data/adb/modules/muse-phone-agent/toggle-bridge.sh on`
   （只开总开关 + system_server；QQ/微信仍为 0）。
4. 设一个闹钟 → 诊断页卡片应变“活跃”，`logcat -s MuseXposed` 应有
   `system hooks installed=…`。
5. QQ/微信触发器如需试点：`toggle-bridge.sh` 只改总开关；单 App 开关需
   `su` 下改 flag 文件对应行（`com.tencent.mobileqq=1`），并先评估封控风险
   （见 README.md）。改完 5 秒内生效，无需重启。

## 6. 未验证项与已知风险（编译时会立刻暴露的，列在这里）
- **未编译**：本次任务禁跑 Gradle（v6.3 前端构建并行，8GB 内存）；本机无
  javac/kotlinc（`which javac` 为空，Android SDK 目录下无 JDK），故只做了
  人工复核 + 括号平衡检查，未做任何编译验证。打包构建是第一道验收。
- **API 漂移风险**（libxposed 102 仍在演进，官方 wiki 自带“未稳定”警告）：
  - 入口构造：代码用无参主构造 + `(XposedInterface, ModuleLoadedParam)` 次构造。
    若 102.0.0 的 `XposedModule` 没有无参 super 构造，编译报错处改一行：
    把次构造改为主构造并 `super(base, param)`。
  - 回调命名：任务书说的 `onSystemServerLoaded` 在 API 102 里对应
    `onSystemServerStarting`（libxposed 官方 autodocs，system_server 回调），
    代码用的就是后者；若 102.0.0 仍保留 `onSystemServerLoaded`，补一个同体
    override 即可。
  - `XposedInterface.ExceptionMode.PROTECTIVE`：若 102.0.0 里它是顶层
    `io.github.libxposed.api.ExceptionMode`，改 import 一行。
  - 上述三处编译器会立刻报错，不会静默错——构建时按报错改即可。
- **SELinux 风险**：flag 文件在 `/data/local/tmp`，若本机策略拒绝
  system_server 读取，桥接保持熔断关闭并记 E03（安全失败，不影响手机）。
  真机验证时看 `logcat -s MuseXposed` 有无 E03；若有，把 `BridgeGate.FLAG_PATH`
  改到 system_server 可读的路径并重新打包。
- **QQ/微信 hook 的封控风险**：触发器默认全关；启用前由统筹方决定。
- **未真机验证**：hook 是否装得上、事件是否到达、诊断卡片是否显示，
  全部待真机。

## 7. 锁定文件复核（本次任务开始与结束时）
10 个 chmod-444 文件 SHA 与 COMMERCIAL-UI-SPEC.md 表一致，未改动：
`DaemonConnection.kt eeb4690e…`、`TunnelStatus.kt 388047bd…`、
`TailscaleSection.kt 3992262d…`、`RootApplication.kt 058f72da…`、
`RootCapabilities.kt 144d65a1…`、`MainActivity.kt 5b472b22…`、
`PrivateChannelStore.kt 3d952cda…`、`ChatUiState.kt d851268d…`、
`ChatPorts.kt 985408b9…`、`ChatController.kt ce4f5072…`。
（完整 SHA 见 COMMERCIAL-UI-SPEC.md §0；本次只新增了 `droidbridge/magisk/xposed/`。）

## 8. 自审（红线审计，逐项）
- [x] 无网络：模块侧无 `java.net.*`、无 HttpURLConnection、无 TCP；只有
      AF_LOCAL 抽象 socket（`android.net.LocalSocket`，与 DaemonConnection 同款）。
- [x] 无通配符作用域：`scope.list` 4 行点名，无 `*`；未列 `android` 包；
      模块内 allow-list 二次拦截（Manager 多勾也无效）。
- [x] 无旧 API：全文无 `de.robv`、`XposedBridge`、`XC_MethodHook`、
      `IXposedHook*`、`xposed_init`；入口为 `XposedModule` + `hook().intercept()`。
- [x] 无重操作：hook 回调只做非阻塞入队；单 daemon 发送线程（模块侧，
      懒启动）；无线程池、无大文件写、无反射外重初始化。
- [x] 全部回调 `try/catch(Throwable)`，原方法先 `chain.proceed()`；
      `exceptionMode=protective` + 模块级 PROTECTIVE 双保险。
- [x] 默认关闭：flag 缺失/不可读/`enabled=0` 一律全关；scope 未授予时模块
      根本不加载。
- [ ] 编译：未做（§6）。真机：未做（§6）。
