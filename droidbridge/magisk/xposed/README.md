# LSPosed Modern API 102 light bridge — README
# Muse Phone Agent / Module 3
# 状态：新增代码，未编译（Gradle 被 v6.3 构建占用；本机无 javac/kotlinc，见 BUILD-WIRING.md）。
# 真机未验证。所有 hook 均为“事后观察”（after 原方法执行），失败即回退影子屏通道。

## 这是什么
给备用机 LSPosed（Modern API 102）用的极轻桥接模块。它只做一件事：
在**极少数**进程里装**极轻**的触发器（“某件事发生了”），把一个 ≤200 字节的
事件通过本机抽象 socket 发给 App（`com.droidbridge.root` 内已有的
`XposedBridgeListener`）；App 收到后才做真正的重活（截图 / OCR / 发消息）。
其他一切照旧走 Root + VirtualDisplay 通道。

## 设计原则（红线）
- 只用 Modern API 102：`io.github.libxposed.api.XposedModule` +
  `hook(m).setExceptionMode(PROTECTIVE).intercept { chain -> … }`。
  禁用一切旧 API：没有 `de.robv.android.xposed.*`、`XposedBridge`、
  `XC_MethodHook`、`IXposedHookLoadPackage`、`assets/xposed_init`。
- 作用域最小：`scope.list` 只有 4 行（`system` + 时钟 + QQ + 微信），无通配符，
  无 `android` 包。`staticScope=false`（任务书要求），但模块内部另有 allow-list：
  即使用户在 LSPosed Manager 里多勾了包，非 allow-list 包也一律拒绝安装 hook。
- Hook 体内三不做：不联网（只有 AF_LOCAL 抽象 socket，无 TCP/IP）、
  不写大文件（事件 ≤200 字节，队列满即丢弃）、不用线程池（hook 线程只做
  一次非阻塞入队；唯一一个 daemon 发送线程在模块侧，不在宿主进程里建池）。
- 每个 hook 回调最外层都有 `try { } catch (Throwable)`：任何异常只记一个轻量
  错误码（E01–E05），绝不让 system_server 或宿主 App 崩溃；原方法永远先执行。
- 默认关闭：flag 文件不存在 / 读不到 / `enabled=0` 时，模块不装 hook、不发事件、
  不起发送线程；一切回退影子屏。

## 文件地图（全部新增，未改任何既有文件）
```
droidbridge/magisk/xposed/
  README.md                  本文件
  BUILD-WIRING.md            编译与打包时必须做的事（依赖、复制、接线、验证）
  toggle-bridge.sh           总开关切换脚本（su 下运行，写 flag 文件）
  build.gradle.kts.fragment  依赖与 source-set 片段（打包时并入）
  src/main/resources/META-INF/xposed/
    module.prop              minApiVersion=102 / targetApiVersion=102 /
                             staticScope=false / exceptionMode=protective
    scope.list               最小作用域（4 行，无通配符）
    java_init.list           入口类全限定名
  src/main/java/com/droidbridge/xposed/     ← 模块侧（跑在宿主进程里）
    MuseXposedModule.kt      入口：onPackageLoaded / onSystemServerStarting
    BridgeGate.kt            总开关 + allow-list + 错误码（flag 文件读取，5s 缓存）
    BridgeChannel.kt         本机 socket 事件发送（单 daemon 线程，有界队列）
    SystemHooks.kt           system_server：AlarmManagerService.setImpl 事后触发
    AppHooks.kt              命名 App：Activity.onResume 前台触发（默认全关）
  app-side/                              ← App 侧（跑在 com.droidbridge.root 里）
    XposedBridgeStatus.kt    状态模型 + SharedPreferences 读取
    XposedBridgeListener.kt  抽象 socket 服务端，收事件后落盘状态
    XposedBridgeDiagnosticsCard.kt  诊断卡片（Compose，只用 COMMERCIAL-UI-SPEC palette）
```

## Hook 清单（全部 observe-only，事后触发）
| 进程 | Hook 点 | 事件 | 默认 |
|---|---|---|---|
| system_server | `AlarmManagerService.setImpl`（全部重载） | `alarm_set`（仅触发时间戳，不含 PendingIntent 内容） | 开（总开关开时） |
| `com.android.deskclock` | `Activity.onResume` | `fg`（仅 Activity 类简单名） | 关 |
| `com.tencent.mobileqq` | `Activity.onResume` | `fg`（仅 Activity 类简单名） | 关 |
| `com.tencent.mm` | `Activity.onResume` | `fg`（仅 Activity 类简单名） | 关 |

说明：
- QQ / 微信的 `onResume` 触发器默认关闭：用户已担心 QQ 封控检测，是否启用由
  统筹方在真机验证后决定（改 flag 文件一行即可，无需重新打包）。
- 时钟 App 不需要 hook 也能工作（闹钟事件来自 system_server）；留它在 scope 里
  是为了将来“时钟 App 在前台”触发，当前同样默认关闭。

## 通道选择：LocalSocket（抽象命名空间），不是 ContentProvider
- 与项目已有做法一致：`DaemonConnection.kt` 就是 App 监听抽象 socket、daemon 连接。
- ContentProvider 方案需要 provider 跨进程 `call()`、export 与权限配置，且从
  system_server 调起 App 进程更重；Remote Preferences / Remote Files 需要
  `io.github.libxposed:service` 依赖，该依赖同样不在离线缓存里。
- 事件是 best-effort：发丢了没有任何后果——VirtualDisplay 轮询仍是事实来源，
  hook 事件只是“提前知道一声”的轻触发。

## 状态机（诊断页读到的）
- `active`：15 分钟内收到过模块 hello / 事件。
- `scope_not_granted`：从未收到过心跳（作用域未授予，或模块未加载，或总开关关闭
  且 App 侧读不到 flag 文件——App 侧无法区分这三种，卡片上会明说并给出 root 自查命令）。
- `fused_off`：App 侧直接读到 flag 文件且 `enabled=0` 时才显示。
- 状态持久化在 App 自己的 SharedPreferences（`muse_xposed_bridge`），
  由 `XposedBridgeListener` 在收到事件时写入；模块侧不写任何 App 私有文件
  （宿主进程写不进也写不得）。

## 总开关（flag 文件）
- 位置：`/data/local/tmp/muse-xposed-bridge.flag`（由 root 脚本创建，644，
  App 与 system_server 均可读；见 `toggle-bridge.sh`）。
- 格式（Java properties）：`enabled=1` 总开关；`system_server=1`；
  每 App 一行 `com.tencent.mobileqq=0` 等。缺省全部视为 `0`（关闭）。
- 生效：模块每次回调前读缓存，文件 mtime 变化后 5 秒内重读；正在运行的进程
  无需重启即可熔断（关了就立即 no-op）。
- 切换命令（su 下）：见 `toggle-bridge.sh`，`on | off | status`。

## 自审结果（红线审计，见各文件内注释）
- 无网络调用：模块侧无 `java.net.*`、无 HttpURLConnection、无 TCP socket。
- 无通配符作用域：`scope.list` 逐行点名 4 个目标，无 `*`。
- 无旧 API：全文无 `de.robv`、`XposedBridge`、`XC_MethodHook`、`IXposedHook*`、
  `xposed_init`。
- 无重操作：hook 回调只做入队（`ArrayBlockingQueue.offer`，非阻塞）；无文件大写、
  无线程池、无反射以外的重初始化。
- 全部回调 `try/catch(Throwable)` 包裹；原方法先 `chain.proceed()` 再发事件。
- 未编译、未真机验证：见 BUILD-WIRING.md 的“已知风险”一节。
