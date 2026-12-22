# V712-CAPSULE-WALLPAPER-REPORT — 设置胶囊顶栏（MuseTopBar 接入悬浮胶囊）+ 壁纸权限申请修复

日期：2026-12-17（本轮）。性质：代码实现 + 编译 + 单测，**未出包**（用户指示），**未触碰任何 chmod 444 / 只读挂载路径**。

---

## 一、任务拆解与实现

### 1. 设置胶囊顶栏 —— `MuseTopBar`（DesignSystem.kt）

- v7.1.1 只把聊天页顶栏（`MinimalChatTopBar`）改成了悬浮大玻璃胶囊；**设置页等全站二级页的 `MuseTopBar` 仍是通屏玻璃条**（V711 报告第四节也注明「如需全站换胶囊另开任务」）。本轮把 `MuseTopBar` 接入同一开关。
- 实现：`MuseTopBar` 读 `appearance.settings.dockStyleTopBar` → `dockTopBarGeometry`（**与聊天页同一份纯函数**，不再两套硬编码）；`LiquidGlassBox` shape 从 `RoundedCornerShape(0.dp)` 改为胶囊圆角，外层 `padding(start/end = 12dp, top = 6dp)`——dock 开 = 悬浮大胶囊（左右 12dp 悬空、顶 6dp、圆角 28dp、胶囊内 `statusBarsPadding()`）；关 = (0,0,0) 逐值还原 v6.3/v7.0 通屏玻璃条。
- 层级不变：状态栏带 `MuseStatusBarBlurBar` 仍在 `zIndex(0f)` 垫底，胶囊玻璃面 `zIndex(1f)`——消息/内容滚进状态栏区域先被 blur 抹开。开关路径：设置 → 外观 → 模糊 →「顶部悬浮状态胶囊」（`v711:dock-top-bar`，已有）——现在开/关同时切聊天页与全站二级页顶栏。
- 受影响的调用点（零改动，随开关自动生效）：`RootUi.kt`（资源库 ×2）、`SettingsUi.kt`、`ShellUi.kt`、`SearchUi.kt`、`ChatDiagnosticsPage.kt`。
- 保留不透改动：`dockTopBarGeometry` 几何逐值、`bottomBarGeometry`、`statusBarBlurAllowed/statusBarBlurBarHeightDp(56f)/statusBarBlurRadiusDp(22f)` 全部原样。

### 2. 壁纸权限申请修复 —— Manifest + ThemeEngine.kt + V70ThemeSettingsUi.kt

- **根因**：v7.0 小任务4 起壁纸真实显示/取色走 `WallpaperManager.peekDrawable()/getWallpaperColors(FLAG_SYSTEM)`。官方口径 App 读系统壁纸无需运行时权限，但**部分 ROM（MIUI/HyperOS 等）对 App 读壁纸强制校验存储读权限**——缺声明/未授权时 `peekDrawable` 抛 `SecurityException` 或返回 null，`MuseWallpaperCache.load` `runCatching` 吞掉后如实回退 null → 渐变背景，用户观感 = 「壁纸开关开了却一直渐变」假失效。
- **修复三层**：
  1. `AndroidManifest.xml`：新增 `<uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32" />`——T+（minSdk=33）由 READ_MEDIA_* 家族承担、官方无需运行时权限，此声明只在 ROM 私有校验路径起兜底作用，`maxSdkVersion=32` 不把过时权限带进 33+ 请求面。
  2. `ThemeEngine.kt` 新增纯函数（JVM 可单测）：
     - `museWallpaperPermissionNeeded(sdkInt)`：SDK < 33 = 需弹运行时申请（`READ_EXTERNAL_STORAGE`）；33+ = 官方无壁纸读运行时权限，不弹。
     - `museWallpaperPermissionGranted(checkSelfPermission, permission)`：快照是否已授予（默认查 `READ_EXTERNAL_STORAGE`）。
     - `rememberWallpaperPermissionRequest(onGranted)`：Compose 入口——`ActivityResultContracts.RequestPermission` launcher，回调 granted 时执行 `onGranted`（失效缓存重读）。
  3. `V70ThemeSettingsUi.kt`：「使用系统桌面壁纸」与「从背景图取色」两行开关打开时先走 `requestWallpaperPermission()`；`onGranted = { MuseWallpaperCache.invalidate() }`——授权后缓存置空、`rememberSystemWallpaperBitmap` 重读，App 背景与设置页预览图立即出真壁纸。**拒绝/不需要申请也照常持久化开关**（与既有开关同口径），但壁纸读取如实回退渐变——不假图冒充。
- 关联面核对（未改动）：`MuseWallpaperCache`（public object，`invalidate()` 已 public）、`rememberSystemWallpaperBitmap` 共用读取路径、壁纸变更监听（ACTION_WALLPAPER_CHANGED + FLAG_SYSTEM colors 回调）均原样。

## 二、改动清单

| 文件 | 改动 |
|---|---|
| `droidbridge/root-frontend/src/main/java/com/droidbridge/root/DesignSystem.kt` | `MuseTopBar` 接 `dockStyleTopBar` → `dockTopBarGeometry`：胶囊圆角 + 悬浮边距 padding；注释补 v7.1.2 口径 |
| `droidbridge/root-frontend/src/main/AndroidManifest.xml` | 新增 `READ_EXTERNAL_STORAGE`（`maxSdkVersion="32"`，ROM 私有校验兜底） |
| `droidbridge/root-frontend/src/main/java/com/droidbridge/root/ThemeEngine.kt` | 新增 `museWallpaperPermissionNeeded` / `museWallpaperPermissionGranted`（纯函数）+ `rememberWallpaperPermissionRequest`（Compose） |
| `droidbridge/root-frontend/src/main/java/com/droidbridge/root/V70ThemeSettingsUi.kt` | 「使用系统桌面壁纸」「从背景图取色」开时申请权限；授权后 `MuseWallpaperCache.invalidate()` 失效重读 |
| `droidbridge/root-frontend/src/test/java/com/droidbridge/root/V712CapsuleWallpaperPermissionTest.kt` | 新增 7 项回归钉（JVM 纯函数） |

## 三、验证（真跑）

| 命令 | 结果 |
|---|---|
| `:root-frontend:testDebugUnitTest --tests V712CapsuleWallpaperPermissionTest`（首轮） | 首轮 2 处 lambda 显参语法编译错 → 最小修复 |
| 同上（修复后） | **BUILD SUCCESSFUL**，XML：7 tests / 0 failures / 0 errors / 0 skipped |
| `:root-frontend:compileDebugKotlin` + `:root-frontend:compileReleaseKotlin`（SukiSU 美化路径）+ `:root-frontend:assembleDebug` + `:root-frontend:testDebugUnitTest` 全量 | **BUILD SUCCESSFUL in 2m 33s，EXIT=0** |
| 全量 XML 汇总 | **253 tests / 0 failures / 0 errors / 0 skipped**（原 246 + 新 7） |

环境口径与既有轮一致：`source build-env.sh` + `ANDROID_USER_HOME=$HOME/workspace/phone-agent/gradle-home/android` + `-Pandroid.experimental.disableCompileSdkChecks=true` + 本地 `gradle-dist/gradle-9.6.0/bin/gradle --no-daemon --max-workers=2`。日志：`v712-capsule-wall-test.log`（首轮，含报错）、`v712-capsule-wall-test2.log`（修复后单类）、`v712-capsule-wall-full.log`（全量）。

新增测试 `V712CapsuleWallpaperPermissionTest`（7 项）：
- `dockGeometry_sharedPins_holdForMuseTopBarAndChatTopBar` / `dockCornerRadius_topBarMatchesBottomBarCapsuleTier` / `dockOffGeometry_doesNotTouchStatusBarBlurPins`（胶囊顶栏口径钉）
- `wallpaperPermission_below33_needsRuntimeRequest` / `wallpaperPermission_33plus_noRuntimeRequest` / `wallpaperPermissionGranted_matchesPackageManagerCheck` / `wallpaperPermissionGranted_checksTheRightPermissionName`（权限口径钉）

## 四、锁定文件（chmod 444）零触碰

10 个锁定文件 SHA 程序化复核与 COMMERCIAL-UI-SPEC.md 逐项一致（DaemonConnection `eeb4690e…` / TunnelStatus `388047bd…` / TailscaleSection `3992262d…` / RootApplication `058f72da…` / RootCapabilities `144d65a1…` / MainActivity `5b472b22…` / PrivateChannelStore `3d952cda…` / ChatUiState `d851268d…` / ChatPorts `985408b9…` / ChatController `ce4f5072…`）。本轮所有写入路径：`droidbridge/root-frontend/src/{main,test}/`（可写源码树 + Manifest）+ `~/workspace/phone-agent/*.log` + 本报告。未执行任何 chmod，未触碰 `module-stage*/`、`deliverables*/`、`goals/`。

## 五、未出包声明

按指示**未执行 release 打包**（无 `assembleRelease` / 无 apksigner / 无 module zip / 版本号未动）。修复只到「compile 通过 + 全量单测 253/0/0」为止；出包需另行指令（沿用 V702-PACKAGE-REPORT.md 第三节签名流程）。

## 六、待真机验收（编译过≠真机过）

1. 设置页/搜索/诊断等二级页顶栏随「顶部悬浮状态胶囊」开关呈悬浮大胶囊（左右 12dp 悬空、大圆角 28dp），关 = 通屏玻璃条逐值还原。
2. 与聊天页顶栏同开同关（同一开关、同一几何）；抽屉打开时胶囊层级/防透字不回退。
3. MIUI/HyperOS 真机：开「使用系统桌面壁纸」→ 弹存储读权限申请；拒绝 = 渐变背景（如实回退）；允许后背景与预览图立即出真壁纸（失效重读）。
4. Android 13+（minSdk 33）无多余弹窗（`museWallpaperPermissionNeeded(33+)=false`）。
5. 「从背景图取色」开 → 强调色随壁纸主色变化（授权后）。
