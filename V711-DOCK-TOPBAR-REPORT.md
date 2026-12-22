# V711-DOCK-TOPBAR-REPORT — 顶部「Muse在线」状态栏改巨大悬浮玻璃胶囊（iPhone Dock 底栏风格）

日期：2026-12-17（CST）。性质：UI 实现落地，**未出包**（compile + 单测过）。
用户指令：顶部 Muse在线状态栏改「巨大悬浮胶囊」，贴合状态栏做高斯模糊，类 iPhone Dock 底栏风格；实现落盘报告。

---

## 一、效果定义（按用户口径拆解）

1. **巨大悬浮胶囊**：顶部状态栏（会话标题 + 「Muse在线」状态 + 新建对话）从 v6.3/v7.0 的「通屏玻璃条」改为悬浮大胶囊——左右悬浮边距 12dp、顶部离屏 6dp、大圆角 28dp（与「悬浮底栏」同一档圆角），内部纵向 padding 7dp→10dp，体量更饱满（类 iPhone Dock 底栏的悬浮圆角条）。
2. **贴合状态栏高斯模糊**：状态栏 inset 区域仍由既有 `MuseStatusBarBlurBar`（v7.0 小任务6）垫底——真实 Haze backdrop blur（hazeBars+navBarBlur 同开时）+ frosted 挡字遮罩；胶囊本体悬浮在 blur 带之上，消息滚进状态栏区域先被 blur 抹开，不透字。胶囊玻璃面用 `statusBarsPadding()` 收在胶囊内——玻璃从状态栏下缘开始，状态栏区域只有模糊带、无实底条。
3. **Muse在线文案**：顶栏副标题改为「Muse在线」（直通模式）/「Muse在线 · 接待员接待中」（接待员模式）/「Muse离线」（断连）/「连接中…」；状态光点 9dp→12dp 实心 + 20dp 光晕，状态字号 bodySmall→titleSmall 加粗强调——「Muse 在线状态」在顶栏一眼可读。

## 二、实现明细（全部真实生效 + 持久化）

### 1. ThemeEngine.kt（非锁定文件）
- 新增持久化开关 `dockStyleTopBar`（prefs key `dock_style_top_bar`，**默认 true**——刷后即得新风格）：开 = 顶栏悬浮大胶囊；关 = 回退 v6.3/v7.0 通屏玻璃条，几何逐值还原。
- `updateDockStyleTopBar(enabled)`：真实更新 + `prefs.edit().putBoolean(...)` 持久化（与既有设置开关同口径）。
- 新增纯函数 `dockTopBarGeometry(dockStyle)` + `DockTopBarGeometry(horizontalMarginDp, topMarginDp, cornerRadiusDp)`：开 = (12, 6, 28)，关 = (0, 0, 0)。可单测，几何口径不再散在 UI 层。

### 2. AiChatUi.kt（非锁定文件）
- `MinimalChatTopBar`：读 `appearance.settings.dockStyleTopBar` → `dockTopBarGeometry`；`LiquidGlassBox` 的 shape 从 `RoundedCornerShape(0.dp)` 改为胶囊圆角，modifier 增加 `padding(start/end = 12dp, top = 6dp)`——悬浮边距只在 dock 开时生效（关时全 0，原样）。
- 胶囊内 Row padding：2dp/7dp → 8dp/10dp（胶囊体量）；状态光点放大（12dp 点 + 20dp 晕）；状态副标题升 `titleSmall` + `FontWeight.Medium`。
- 副标题文案改为「Muse在线/离线」口径（原「在线 · Muse / 隧道未连接」）。`zIndex(1f)`（L2 玻璃胶囊层）与状态栏 blur 带 `zIndex(0f)` 层级关系不变。
- 调用点（`AiChatScreen` 内）传入的 subtitle 已在自身 `LocalMuseAppearance` 口径下，无新参数。

### 3. V70ThemeSettingsUi.kt（非锁定文件）
- 「模糊」分组卡新增一行「顶部悬浮状态胶囊」（副标题「顶部 Muse在线状态栏改为巨大悬浮玻璃胶囊（iPhone Dock 底栏风格）」，tag `v711:dock-top-bar`），走既有 `V70SwitchRow`（M3 Switch，非 Miuix 开关——与 v7.0.1 崩溃修复口径一致，不引入崩溃路径），接 `settings.updateDockStyleTopBar`，触感/持久化同既有开关。

### 4. 关联面核对（未改动，确认不受影响）
- `MuseTopBar`（DesignSystem.kt）仍为通屏玻璃条——本任务口径只动聊天页顶栏（「顶部 Muse在线状态栏」即聊天首页 MinimalChatTopBar）；如需全站换胶囊另开任务。
- 悬浮底栏几何 `bottomBarGeometry`、状态栏 blur 口径 `statusBarBlurAllowed`/`statusBarBlurBarHeightDp`/`statusBarBlurRadiusDp`、抽屉层级，均未被本任务触碰（有测试钉住防回退）。
- 聊天列表顶部渐隐带（CHAT_TOP_FADE_COLORS）不改：胶囊悬浮后状态栏区域由 blur 带负责，列表渐隐带口径维持 v6.6。

## 三、验证（真跑）

| 命令 | 结果 |
|---|---|
| `:root-frontend:compileDebugKotlin` | **BUILD SUCCESSFUL（1m59s，EXIT=0）** |
| `:root-frontend:compileReleaseKotlin`（SukiSU 美化路径） | **BUILD SUCCESSFUL** |
| `:root-frontend:testDebugUnitTest`（全量） | **234 tests / 0 failures / 0 errors**（新增 V711DockTopBarTest 4 项全过） |

日志：`v711-dock-compile.log`、`v711-dock-test.log`。
新增测试 `root-frontend/src/test/java/com/droidbridge/root/V711DockTopBarTest.kt`：
- 开 = (12, 6, 28) 悬浮胶囊几何；关 = (0, 0, 0) 通屏条完整回退；
- 胶囊圆角与悬浮底栏 `bottomBarGeometry(true).cornerRadiusDp` 同档（28）；
- 状态栏 blur 许可/遮罩/高度/半径口径不被本改动波及（关开关 = v6.3 逐值一致）。

## 四、待真机验收（编译过≠真机过）

1. 聊天首页顶栏呈悬浮大胶囊（左右 12dp 悬空、大圆角、状态栏下缘起玻璃面），消息滚进状态栏区域被高斯模糊抹开不透字。
2. 「Muse在线/离线/接待员接待中」随 connected/mode 实时切换，状态光点颜色正确。
3. 设置 → 外观 → 模糊：「顶部悬浮状态胶囊」开关开/关实时切换顶栏几何，重启保持。
4. 与「悬浮底栏」「液态玻璃」「顶栏/底栏玻璃面」开关组合无渲染异常（胶囊仍走 LiquidGlassBox 同一材质）。
5. 界面缩放 85–115% 下胶囊随全局 Density 缩放、状态栏 inset 不被缩放挤压出黑边。

## 五、纪律

- 未出包、版本号未动（gradle.properties 仍 7.0.1）；改动文件 AiChatUi.kt / ThemeEngine.kt / V70ThemeSettingsUi.kt / 新增 V711DockTopBarTest.kt（全部非锁定文件），`chmod 444` 锁定文件 0 触碰（SHA 程序化复核 10/10 一致，见 V701-APPEARANCE-CRASH2-REPORT.md）。
