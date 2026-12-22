# V7.1.1 修复报告

本步只做一件事：修复手势区（导航栏）不透出壁纸/流光。未跑 gradle、未打包、未改版本号。

## 改动摘要（ThemeEngine.kt，MuseThemeProvider 的 SideEffect 与根层）

文件：`droidbridge/root-frontend/src/main/java/com/droidbridge/root/ThemeEngine.kt`

1. **导航栏颜色改为透明**（MuseThemeProvider SideEffect）：
   - 改前：`window.navigationBarColor = canvasArgb`（不透明画布底色 `palette.bgBottom`，v7.0.7 为压 HyperOS 手势区靛蓝 scrim 而设）。
   - 改后：`window.navigationBarColor = android.graphics.Color.TRANSPARENT`。
   - 保留：`window.statusBarColor = TRANSPARENT`、`window.isStatusBarContrastEnforced = false`、`window.isNavigationBarContrastEnforced = false`、`WindowCompat.setDecorFitsSystemWindows(window, false)`。

2. **窗口背景改为透明**（不再垫不透明画布色）：
   - 改前：`window.setBackgroundDrawable(ColorDrawable(canvasArgb))`。
   - 改后：`window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))`。
   - 同时删除仅为计算 `canvasArgb` 存在的局部变量 `canvasArgb` 及其在日志中的格式化引用。

3. **移除 v7.0.7 的 Compose 底部手势区不透明兜底条**（根层 Box 内，原先按 `navigationBars` inset 高度绘 `palette.bgBottom`）：
   - 原因：该条是不透明画布色，会盖住已 `fillMaxSize` 覆盖手势区的地面层（壁纸/流光），与本次「手势区透出壁纸/流光」目标直接冲突。
   - 移除后同时清理因此不再使用的 import：`WindowInsets`、`asPaddingValues`、`fillMaxWidth`、`height`、`navigationBars`、`size`。

4. **注释更新**：
   - 在 SideEffect 处注明 v7.0.7 曾为规避 HyperOS/Android15 手势区自绘靛蓝 scrim 而设不透明导航栏色；v7.1.1 按用户要求恢复透明，让手势区透出壁纸/流光（对齐 v6.2 沉浸口径），状态栏保持透明。
   - 明确写出 HyperOS scrim 风险：系统可能在透明导航栏下仍自绘 scrim（真机若再现蓝横属系统 scrim 风险，需另行真机验收，本次不再用不透明底色兜底）。
   - 运行时日志改为 `MuseTheme: navBar transparent (v7.1.1 wallpaper/liquid reveal) dark=...`。
   - 根层移除外框处保留 v7.1.1 说明注释。

## 风险与待验

- **HyperOS/Android15 系统 scrim 风险**：v7.0.6 真机曾出现透明导航栏下系统自绘靛蓝带（且 `isNavigationBarContrastEnforced=false` 未拦住）。本次为满足用户明确要求（透出壁纸/流光）改回透明；若真机再次出现蓝横，属系统 scrim 行为，需要时再评估其他方案。
- 需真机验收：手势区是否完整透出壁纸/流光、无底部黑截、无系统靛蓝 scrim。

## 未做

- 未跑 gradle、未打包、未改版本号。

---

## 追加：二级页面页面级不透明底排查与修复（v7.1.1 step2）

扫描范围（按指令 grep）：`SettingsUi.kt`、`V70ThemeSettingsUi.kt`、`ChatDiagnosticsPage.kt`、`SearchUi.kt`、`HomeUi.kt`、`OssUi.kt`、`KeyPoolDiagnostics.kt`，关键词 `background(`、`containerColor`、`colorScheme.background/surface`、`palette.bgBottom/bgTop`、`Surface(`。卡片/列表项半透明底（`palette.card.copy(alpha = ...)`）按要求不动。

### 改动

1. `droidbridge/root-frontend/src/main/java/com/droidbridge/root/RootUi.kt`
   - **行 104**（LoadingRoute 根 Box）：
     - 改前：`Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center)`
     - 改后：`Box(Modifier.fillMaxSize().background(Color.Transparent), contentAlignment = Alignment.Center)`
   - **import 确认**：该文件原无 `androidx.compose.ui.graphics.Color`（只有 `MaterialTheme`），已新增 `import androidx.compose.ui.graphics.Color`；同时移除改后不再使用的 `import androidx.compose.material3.MaterialTheme`。
   - 说明：加载页不再铺不透明 M3 background 实色，透出底层地面层。

### 未改页面清单及理由

| 文件 | grep 结果 | 处理 |
| --- | --- | --- |
| `SettingsUi.kt` | `Scaffold(containerColor = Color.Transparent)`（行 254，已透明）；其余 `.background(...)` 仅行 455/467 强调色圆点徽标 | 无页面级不透明底，不改 |
| `V70ThemeSettingsUi.kt` | 无页面级背景；`.background(...)` 全部在 `V70PhonePreview` 手机预览缩样（行 807 渐变底、828 预览遮罩、847/861 预览顶栏、923/962/976 预览卡片/输入栏、991/1001 预览抽屉）、状态卡预览（1057/1065）、强调色选择圆点（1100/1354/1365/1470） | 均为预览/卡片/控件局部材质，非整页不透明底；不改 |
| `ChatDiagnosticsPage.kt` | `Scaffold(containerColor = Color.Transparent)`（行 86，已透明）；行 341 为 `DiagnosticsCard` 卡片半透明 `palette.card.copy(alpha = palette.cardAlpha)` | 卡片半透明不动，无页面级底 |
| `SearchUi.kt` | `Scaffold(containerColor = Color.Transparent)`（行 95，已透明）；无任何 `.background(` | 无需改 |
| `HomeUi.kt` | 无 `background(`、无 `Surface`、无 `containerColor`（`LibraryPage` 直接 LazyColumn + MuseCard 卡片） | 无需改 |
| `OssUi.kt` | 仅 `MuseOssUiProvider`（MiuixTheme + HazeState 注入），无任何页面背景绘制 | 无需改 |
| `KeyPoolDiagnostics.kt` | 无页面级背景；行 666 为诊断卡半透明 `palette.card.copy(alpha = palette.cardAlpha)`，行 701/782 为 Key 状态胶囊/标签局部底 | 卡片半透明不动，无页面级底 |

### 说明

- 本次仅用编辑工具落盘；未跑 gradle、未打包、未改版本号。
- 抽屉（ChatDrawer）等其余页面不在本次指定 grep 清单内，未动。

---

## 追加：AiChatUi.kt 顶部 dock / 状态卡几何与材质修正（v7.1.1 step3）

文件：`droidbridge/root-frontend/src/main/java/com/droidbridge/root/AiChatUi.kt`（仅用编辑工具落盘；未跑 gradle）

1. **状态卡展开顶距 64dp → 104dp**（`AiChatScreen` 内 `statusCardTopPad`）：
   - 改前：`64.dp + statusBars.calculateTopPadding() + 6.dp`。
   - 改后：`104.dp + statusBars.calculateTopPadding() + 6.dp`。
   - 目的：展开卡从顶栏 dock 胶囊下缘之下出现，避开顶栏胶囊，不与胶囊重叠。
2. **顶栏 dock 胶囊内部纵向 padding 10dp → 6dp**（`MinimalChatTopBar` 的 `Row`）：
   - 改后 `.padding(horizontal = 8.dp, vertical = 6.dp)`，缩小 dock 高度；横向 8dp 与外层边距不变。
3. **删除标题 Row 内 `statusOk` 绿点光晕 Box 整段**：
   - 原实心点 + 20dp 淡色光晕 Box 已整段移除（与状态药丸里的 9dp 绿点重复重叠）。
   - 状态药丸内 9dp 绿点（`chat:status-pill`）保留，状态口径仍为 `statusOk`（null=checking / true=ok / false=danger）。
4. **标题 Text 防挤压**：
   - 新增 `modifier = Modifier.weight(1f, fill = false)` 与 `overflow = TextOverflow.Ellipsis`（原已有 `maxLines = 1`）。
   - 标题可收缩省略，不挤压右侧「新建对话」IconButton；该按钮保持可见可点（`chat:new-chat` 未改）。
5. **HomeStatusCard 外层补液态玻璃**：
   - 检查定义（`LiquidGlass.kt` 的 `LiquidGlassBox`）：`HomeStatusCard` 原先只是一个 `Box(modifier.clip(...))`，**不是 LiquidGlassBox**。
   - 已用 `LiquidGlassBox(shape = RoundedCornerShape(palette.defaultRadius.dp), modifier = modifier)` 外包一层；原 `Box` 改为内层并保留 `clip`，内部背景图、深色渐变遮罩、`palette.card` 半透明底、标题行（含状态点与状态文案）、完整状态明细与底部贴纸层均未改逻辑。
   - 说明：`LiquidGlassBox` 在非玻璃主题/无 Haze 源时自动退回既有 fallback 底色，不影响原有可读性口径。

### 未做 / 待验

- 未跑 gradle、未打包、未改版本号。
- 待真机验收：展开卡与 dock 胶囊间距合适无重叠；dock 高度变矮后文字/按钮点击区域正常；长标题省略且新建按钮不被挤出；状态卡玻璃层在浅色/深色/非玻璃主题下的观感与可读性。

---

## 追加：背景来源三选一（bgSource / 自定义图片）落盘（v7.1.1 step4）

文件：`droidbridge/root-frontend/src/main/java/com/droidbridge/root/ThemeEngine.kt`（仅编辑工具落盘；未跑 gradle、未打包、未改版本号）

1. **ThemeSettings 新增 `bgSource` 状态（行 749–751）**：
   - 新增：`var bgSource by mutableStateOf(prefs.getString("bg_source", if (prefs.getBoolean("wallpaper_bars", false)) "system" else "flow") ?: "flow") private set`。
   - 兼容旧数据：无 `bg_source` 时按既有 `wallpaper_bars` 推断 system/flow。
2. **ThemeSettings 新增 `updateBgSource(v: String)`（行 990–996）**：
   - 更新 `bgSource`；持久化 `bg_source` 字符串，并同步 `wallpaper_bars = (v == "system")`（`putString` + `putBoolean` 同一次 apply），同时更新内存态 `wallpaperBars`，兼容既有读取 `wallpaperBars` 的路径。
3. **MuseThemeProvider 自定义背景图加载（行 1742–1758）**：
   - 取 `val context = LocalContext.current`；`remember(settings.bgSource)` 内仅当 `bgSource == "custom"` 时用 `runCatching` 读取并解码 `filesDir/custom_wallpaper.jpg` 为 `ImageBitmap`；失败/无文件返回 null。
4. **地面层绘制改 `when(settings.bgSource)`（行 1898–1929）**：
   - `custom`：`customWallpaper != null` → `Image(...)`，否则 `FlowBackground`。
   - `system`：原 `wallpaper != null` 的 `Image` 逻辑，否则 `FlowBackground`。
   - `flow`（else）：`FlowBackground`。
   - 遮罩/scrim 沿用既有逻辑（仍以系统壁纸 `wallpaper` 判断 0.45 黑 scrim 分支），未改动。

### 说明 / 待验

- 未新增选图入口 UI（本次指令仅要求 ThemeEngine.kt 落盘以上三项）。
- `customWallpaper` 的 remember key 仅 `bgSource`：若同名 `custom_wallpaper.jpg` 被覆盖且 bgSource 不变，需重组/切换来源才刷新。
- 需要自定义图片实际写入 `filesDir/custom_wallpaper.jpg` 后真机验收显示与失败回退流光。

---

## 追加：背景组 UI 落盘（背景来源三选一 + 自定义选图）（v7.1.1 step5）

文件：`droidbridge/root-frontend/src/main/java/com/droidbridge/root/V70ThemeSettingsUi.kt`
（另有一处 1 行级兼容调整在 `ThemeEngine.kt`；未跑 gradle、未打包、未改版本号）

### 改动（V70ThemeSettingsUi.kt）
1. **import 新增**：`rememberLauncherForActivityResult`、`ActivityResultContracts`、`rememberCoroutineScope`、`kotlinx.coroutines.Dispatchers/launch/withContext`。
2. **launcher 合法作用域**：`requestWallpaperPermission`（原先定义在 `V70GroupCard("背景")` 内容 lambda 内）与新增的 `customWallpaperPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { ... }` 一起提升到 `V70AppearanceSection` 顶层（`Column` 之前、无条件组合路径），每次重组按同一顺序注册；不放在 `if`/对话框/循环/`V70GroupCard` 内容 lambda 内，避免主题包卡片开关（`V70_SHOW_THEME_PACKAGE_CARD`）等条件影响导致 launcher 注册顺序不一致。`bgPickMessage` 选图反馈状态同样定义在顶层。
3. **背景来源三选一 UI**（紧跟「使用系统桌面壁纸」开关行之后、`V70Divider()` 之后）：
   - `Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp))` 内三个等宽 `V70BgSourceChip`：
     - 「流光」`tag="v70:bg-source-flow"` → `settings.updateBgSource("flow")`
     - 「系统壁纸」`tag="v70:bg-source-system"` → `settings.updateBgSource("system")` + `requestWallpaperPermission()`
     - 「自定义图片」`tag="v70:bg-source-custom"` → `settings.updateBgSource("custom")`
   - 每次点击都 `haptic()` 并清空 `bgPickMessage`。
   - 新增 `V70BgSourceChip(label, selected, tag, modifier, onClick)`：`Box` + `clip(RoundedCornerShape(10.dp))` + `clickable`；选中态 `palette.accent` 文字/描边 + `palette.accent.copy(alpha = 0.18f)` 底 + `FontWeight.SemiBold`，未选 `palette.subText`/`palette.outline`。
4. **自定义选图行**（三选一之后的 `V70Divider()` 后）：
   - 复用 `V70ValueRow(title="自定义背景图片", value="选择 ›", tag="v70:bg-custom-pick")`，subtitle 显示 `bgPickMessage`（选图结果真实反馈）或当前状态提示。
   - 点击 `customWallpaperPicker.launch("image/*")`（`runCatching` 包住，launcher 打开失败提示「无法打开图片选择器」）。
   - `GetContent` 回调拿到 `uri`（取消 → `bgPickMessage = "未选择图片"`）；`coroutineScope.launch` 内 `withContext(Dispatchers.IO)` 用 `contentResolver.openInputStream(uri)` 复制到 `context.filesDir/custom_wallpaper.jpg`（先写 `.tmp` 再校验非空并替换同名文件），整体 `runCatching`；成功 `settings.updateBgSource("custom")` + `MuseWallpaperCache.invalidate()` + 提示「已设为自定义背景」，失败清理 `.tmp` 并提示「选图失败：图片无法读取，背景保持不变」，不崩溃、不改 bgSource。
5. **「使用系统桌面壁纸」开关与 bgSource 同步**：开 → `settings.updateBgSource("system")` + `requestWallpaperPermission()`；关 → 若当前是 `system` 则 `updateBgSource("flow")`，若当前是 `custom` 只 `updateWallpaperBars(false)` 不覆盖用户已选的自定义来源。

### 改动（ThemeEngine.kt，兼容）
- `customWallpaper = remember(settings.bgSource, MuseWallpaperCache.tick)`：key 增加 `MuseWallpaperCache.tick`，选图成功后 `invalidate()` 递增 tick 可立即重读覆盖后的 `custom_wallpaper.jpg`（修正 step4 报告中「需切换来源才刷新」的待验项）。

### 说明 / 待验
- 未跑 gradle、未打包、未改版本号；仅静态核对（括号配平、无 `verticalScroll`/`LazyColumn` 回潮、launcher 位于顶层作用域）。
- 待真机验收：三个来源切换生效与选中高亮；选图成功/取消/坏文件三种路径提示与不崩；自定义图片覆盖后立即刷新；开关与来源联动；`GetContent` 在目标 ROM 上的相册选择器可用性。

---

## 追加：v7.1.1 验证落盘（版本号 + 全量单测 + 截图门；未打包）

时间：2026-12-20 07:45 UTC 左右｜环境口径按 `V711-FLOW-REPORT.md` 第 3 节：`source build-env.sh` + `ANDROID_USER_HOME=$HOME/workspace/phone-agent/tmp/android-user-home` + `gradle-dist/gradle-9.6.0/bin/gradle --no-daemon --max-workers=2 --offline ... -p droidbridge`。

### 1. 版本号

| 文件 | 改前 | 改后 |
|---|---|---|
| `droidbridge/gradle.properties` | `droidbridgeVersionName=7.1.0` / `droidbridgeVersionCode=7100000` | `droidbridgeVersionName=7.1.1` / `droidbridgeVersionCode=7101000` |
| `droidbridge/rust/Cargo.toml`（`[workspace.package]` 第 6 行） | `version = "7.1.0"` | `version = "7.1.1"` |
| `droidbridge/rust/Cargo.lock`（8 个 workspace 包：app_native/contract/daemon/domain/persistence/pool/runtime/supervisor） | `version = "7.1.0"` | `version = "7.1.1"` |

其余第三方依赖版本未动。未改包名/模块 id、未新增对外连接、未硬编码凭据。

### 2. 全量单测（三模块，强制重跑）

命令（含 `--no-build-cache --rerun-tasks`）：

```sh
source build-env.sh
export ANDROID_USER_HOME="$HOME/workspace/phone-agent/tmp/android-user-home"
mkdir -p "$ANDROID_USER_HOME"
gradle-dist/gradle-9.6.0/bin/gradle --no-daemon --max-workers=2 --offline \
  --no-build-cache --rerun-tasks \
  -Pandroid.experimental.disableCompileSdkChecks=true -p droidbridge \
  :root-frontend:testDebugUnitTest :ui-common:testDebugUnitTest :standalone:testDebugUnitTest
```

- **首次运行**（日志 `v7111-unittest.log`，exit 1，BUILD FAILED in 12m 38s，81 tasks executed）：
  - 编译通过（0 编译错误；`:standalone:buildRustAndroid` 以 7.1.1 版本重新编译 Rust 成功），`:ui-common:testDebugUnitTest` 已执行；
  - `:root-frontend:testDebugUnitTest` **271 tests completed, 1 failed**：
    `V70StatusBarDrawerBlurTest > drawerPanelMaskThickerThanV65Baseline FAILED`（`V70StatusBarDrawerBlurTest.kt:68`，断言 `museDrawerPanelMaskAlpha(true) > 0.75f`）。
  - 根因：`droidbridge/root-frontend/src/main/java/com/droidbridge/root/ChatDrawer.kt` 中 `museDrawerPanelMaskAlpha` 实现为 `if (dark) 0.45f else 0.35f`，与该函数自身 KDoc（深 0.80 / 浅 0.66）及 `V70ThemeSettingsUi.kt` 注释（深 0.80 / 浅 0.66）、v7.0 回归钉（深 >0.75 / 浅 >0.6）不一致；属本次 v7.1.1 抽屉相关改动引入的口径回退（非编译错误）。
  - 修复（仅改回既有口径）：`ChatDrawer.kt` 第 668 行 `fun museDrawerPanelMaskAlpha(dark: Boolean): Float = if (dark) 0.80f else 0.66f`；同步第 210 行注释为「深 0.80 / 浅 0.66」。未改测试、未改公式、未触碰任何 `chmod 444` 锁定文件。
- **修复后重跑**（日志 `v7111-unittest-rerun.log`，exit 0，`BUILD SUCCESSFUL in 5m 6s`，`87 actionable tasks: 87 executed`）：

| 模块 | 测试类 | 用例 | 失败 | 错误 | 跳过 | 结果 |
|---|---:|---:|---:|---:|---:|---|
| `:root-frontend` | 35 | 271 | 0 | 0 | 0 | 通过 |
| `:ui-common` | 5 | 19 | 0 | 0 | 0 | 通过 |
| `:standalone` | 20 | 116 | 0 | 0 | 0 | 通过 |
| **合计** | **60** | **406** | **0** | **0** | **0** | 全过 |

### 3. 截图门（V705ScreenshotTest 强制重跑 + 截图复制）

命令（同环境，强制忽略缓存并重跑任务）：

```sh
source build-env.sh
export ANDROID_USER_HOME="$HOME/workspace/phone-agent/tmp/android-user-home"
mkdir -p "$ANDROID_USER_HOME"
gradle-dist/gradle-9.6.0/bin/gradle --no-daemon --max-workers=2 --offline \
  --no-build-cache --rerun-tasks \
  -Pandroid.experimental.disableCompileSdkChecks=true -p droidbridge \
  :root-frontend:testDebugUnitTest --tests '*V705ScreenshotTest*'
```

结果（日志 `v7111-screenshot-test.log`，exit 0，`BUILD SUCCESSFUL in 3m 42s`，`50 actionable tasks: 50 executed`）：

- `TEST-com.droidbridge.root.V705ScreenshotTest.xml`（时间戳 `2026-12-20T07:43:09Z`）：`tests="2" skipped="0" failures="0" errors="0"`（`dark`、`light` 均通过）；
- 测试按源码路径重新写出 `screenshots-v705/dark.png`（153,409 B，写入时间 07:43:30 UTC）与 `light.png`（89,329 B，07:43:31 UTC）；
- 已复制到 `screenshots-v7111/dark.png`（153,409 B，md5 `386f6d3228b3c2a4bd3249f5f16827d3`）与 `screenshots-v7111/light.png`（89,329 B，md5 `3ad858722410a94e3e91a881744c4471`）；`cmp` 确认与 `screenshots-v705/` 对应图逐字节一致；
- 截图检视：深浅两图均可见底色上的彩色流光渐变（深色高饱和晕染、浅色粉彩晕染），背景层正常；顶栏/底部输入胶囊在 Robolectric JVM 下仍渲染为白色空条（既有已知 JVM 渲染限制，真机玻璃观感待验）。

### 4. 约束与未做

- **未打包**：未执行 `assemble*` / module zip / apksigner；
- 未改包名/模块 id、未新增对外连接、未硬编码凭据；
- 未触碰 `chmod 444` 锁定文件（权限检查仍为 444）；
- 未改测试源码；仅修复上述 1 处本次改动引入的单测口径回退并同步其注释；
- 真机交互与玻璃观感不在本轮验证范围。

---

## 追加：抽屉遮罩按 v7.1.1 用户要求回调透出流光（复盘修正）

时间：2026-12-20 07:53 UTC｜仅改 3 处注释/常量/断言并单跑 `V70StatusBarDrawerBlurTest`；未跑全量、未打包、未改版本号。

背景：v7.1.1 首轮全量单测时为让 `drawerPanelMaskThickerThanV65Baseline` 通过，把 `museDrawerPanelMaskAlpha` 从 `0.45f/0.35f` 改回 v7.0 的 `0.80f/0.66f`。按用户 v7.1.1 要求「抽屉遮罩透出流光」，现改回 0.45f/0.35f 并同步注释/单测口径。

### 1. `droidbridge/root-frontend/src/main/java/com/droidbridge/root/ChatDrawer.kt`

- **`museDrawerPanelMaskAlpha`（原第 668 行，现第 670 行）**
  - 改前：`fun museDrawerPanelMaskAlpha(dark: Boolean): Float = if (dark) 0.80f else 0.66f`
  - 改后：`fun museDrawerPanelMaskAlpha(dark: Boolean): Float = if (dark) 0.45f else 0.35f`
  - KDoc（原第 660–667 行）重写：说明 v7.1.1 按用户要求回调为深 0.45 / 浅 0.35（透出流光），并写清与 frosted 遮罩 + 模糊串联后的透过率估算：深 ≈ (1-0.62)×(1-0.45)×(1-0.55) ≈ 9.4%（再乘模糊残余）；浅 ≈ (1-0.715)×(1-0.35)×(1-0.72) ≈ 5.2%（再乘模糊残余）；blur 关时不透明 L3 退路兜底。
- **使用处注释（原第 208–212 行）**
  - 改前：「再压 museDrawerPanelMaskAlpha 一层（深 0.80 / 浅 0.66），底层聊天文字只剩柔光斑不成字（总透过率 < 10%）」
  - 改后：「再压 museDrawerPanelMaskAlpha 一层（v7.1.1 口径：深 0.45 / 浅 0.35，按用户 v7.1.1 要求调浅以透出流光）」

### 2. `droidbridge/root-frontend/src/main/java/com/droidbridge/root/V70ThemeSettingsUi.kt`

- **预览注释（第 1108 行）**
  - 改前：`// 遮罩 museDrawerPanelMaskAlpha（深 0.80 / 浅 0.66）+ 抽屉 scrim`
  - 改后：`// 遮罩 museDrawerPanelMaskAlpha（v7.1.1：深 0.45 / 浅 0.35）+ 抽屉 scrim`
  - 该预览调用点（第 1126 行）本身调用同一纯函数，数值随函数自动生效，无需改公式。

### 3. `droidbridge/root-frontend/src/test/java/com/droidbridge/root/V70StatusBarDrawerBlurTest.kt`

- 用例 **`drawerPanelMaskThickerThanV65Baseline` → `drawerPanelMaskTranslucentForFlow`**（原第 66–70 行，现第 66–72 行）
  - 改前：
    ```kotlin
    assertTrue(museDrawerPanelMaskAlpha(true) > 0.75f)
    assertTrue(museDrawerPanelMaskAlpha(false) > 0.6f)
    ```
  - 改后：
    ```kotlin
    assertEquals(0.45f, museDrawerPanelMaskAlpha(true), 0.0001f)
    assertEquals(0.35f, museDrawerPanelMaskAlpha(false), 0.0001f)
    ```
  - 注释 `// ── 抽屉层级隔离：遮罩提厚 + 串联通过率 ──` 改为 `// ── 抽屉层级隔离：v7.1.1 复盘口径——遮罩调浅以透出流光（深 0.45 / 浅 0.35）+ 串联通过率 ──`。
- **类头 KDoc（第 15–17 行）**：同步改为 v7.1.1 新口径（深 0.45 / 浅 0.35 透出流光，`drawerIsolationResidual` 仍须低于 v6.5 口径且总透过率 < 3.5%，blur 关残余 0）。
- **`drawerIsolationResidual_lowerThanV65_andZeroWhenBlurOff` 未改**：按新公式复核，v70 仍 < v65（逐项 < v65）且 < 3.5%（估算深 ~9.4%×blur 残余 0.30 ≈ 2.8%；浅 ~5.2%×0.30 ≈ 1.6%），原断言继续成立，不需改。

### 验证（仅该测试类）

命令（环境口径同前，强制重跑）：

```sh
source build-env.sh
export ANDROID_USER_HOME="$HOME/workspace/phone-agent/tmp/android-user-home"
mkdir -p "$ANDROID_USER_HOME"
gradle-dist/gradle-9.6.0/bin/gradle --no-daemon --max-workers=2 --offline \
  --no-build-cache --rerun-tasks \
  -Pandroid.experimental.disableCompileSdkChecks=true -p droidbridge \
  :root-frontend:testDebugUnitTest --tests '*V70StatusBarDrawerBlurTest*'
```

结果（日志 `v7111-drawer-mask-test.log`，exit 0，`BUILD SUCCESSFUL in 3m 30s`，`50 actionable tasks: 50 executed`）：

- `TEST-com.droidbridge.root.V70StatusBarDrawerBlurTest.xml`（时间戳 `2026-12-20T07:52:43.397Z`）：`tests="7" skipped="0" failures="0" errors="0"`，全部 7 个用例通过（含新 `drawerPanelMaskTranslucentForFlow` 与复跑通过的 `drawerIsolationResidual_lowerThanV65_andZeroWhenBlurOff`）。
- 构建日志含 Kotlin daemon 回退提示（`Failed to compile with Kotlin daemon` → 无 daemon 编译），为环境既有现象，不影响编译与测试结果（exit 0）。

### 约束与未做

- 未打包、未跑全量单测（上一轮全量 406 用例的通过记录仅其 `V70StatusBarDrawerBlurTest` 中「提厚」断言现已被本轮回调口径取代；其余测试未受影响但本轮未重跑，如后续全量需以新口径为准）。
- 未改包名/模块 id、未新增对外连接、未硬编码凭据；未触碰 `chmod 444` 锁定文件（`ChatDrawer.kt` 仍为 660 权限，可编辑）。
- 真机验收待验：抽屉打开时流光透过面板可见、同时底层聊天文字仍不成字（若真机出现透字过重，可微调 0.45/0.35 或依赖 blur 关闭时的 L3 不透明退路）。

## 打包 v7.1.1
assembleRelease+assembleStableMagiskModule BUILD SUCCESSFUL 15m16s（v7111-package-build.log）；签名收尾因云重启中断，监工接手 zipalign+apksigner 同证书 535c286c… v4 idsig。产物 deliverables-v7111/：APK 4.1M sha256 d5b24581…，module zip 32M sha256 d4c15737…，module.prop 7.1.1/7101000。截图 screenshots-v7111/{dark,light}.png。真机待验：手势条透出（HyperOS scrim风险）、抽屉/设置/二级流光、节点卡避让、绿点、新建会话、设置dock高度、自定义壁纸、MIX4系统壁纸、转场流畅。
