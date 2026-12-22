# V7.1.3 节点状态卡折叠进顶部 Dock 胶囊 — 报告

日期：2026-12-13（本会话）
范围：droidbridge/root-frontend；不含打包（未出 APK/Magisk 包），未做任何 chmod 444 操作。

## 需求与实现口径

1. **节点状态卡折叠进顶部 dock 胶囊栏** — 状态卡默认折叠成顶栏胶囊内一条「状态药丸」（`chat:status-pill`），真实状态一句话（连接中/在线/离线），与状态卡状态源同口径，不编造指标。
2. **点击切换展开/折叠** — `statusCardNextExpanded(currentlyExpanded)` 纯函数互斥翻转：折叠态点药丸 → 展开状态卡（`home:status-card-fold` 从胶囊下缘滑出）；展开态再点 → 收回胶囊。展开态不占聊天列表首屏布局位（AnimatedVisibility 折叠态不参与布局）。
3. **震动反馈** — `rememberMuseFoldHaptics()`（Haptics.kt）：展开 = `KEYBOARD_TAP`（落位感），折叠 = `CLOCK_TICK`（更轻、收拢感）；走 `hapticsAllowed` 门禁（系统触感关/省电模式全程静默），不波及 v6.2 既有触感口径。
4. **丝滑动画（iOS 桌面组件上下切换口径）** — `foldSpringSpec()` 纯函数单源钉参：dampingRatio 0.85 / stiffness 320（约 280ms 到达，轻微过冲不打摆不硬切）。三处共用同一弹簧：状态卡 slideIn/OutVertically + fadeIn/Out、状态卡 scale 0.92↔1.0（缩放锚点=顶缘，卡从胶囊位置「长出来」）、药丸箭头 180° 翻转 + accent 高亮底色。

## 改动文件

| 文件 | 内容 |
|---|---|
| `root-frontend/src/main/java/com/droidbridge/root/ThemeEngine.kt` | 新增纯函数：`statusCardNextExpanded`、`MuseFoldSpringSpec`/`foldSpringSpec`、`dockStatusPillLabel` |
| `root-frontend/src/main/java/com/droidbridge/root/Haptics.kt` | 新增 `foldHapticConstant(expanding)`、`View.museFoldHaptic`、`rememberMuseFoldHaptics()` |
| `root-frontend/src/main/java/com/droidbridge/root/AiChatUi.kt` | AiChatScreen 持展开态 + 弹簧 scale；HomeStatusCard 包 AnimatedVisibility（slide/scale）；MinimalChatTopBar 状态药丸（accent 高亮 + 箭头翻转 + clickable 切换） |
| `root-frontend/src/test/java/com/droidbridge/root/V713DockStatusFoldTest.kt` | 新增 8 条回归钉（纯 JVM，不需要设备） |

## 验证结果（compile + 单测，未出包）

| 项 | 结果 |
|---|---|
| `:root-frontend:testDebugUnitTest --tests V713DockStatusFoldTest` | **BUILD SUCCESSFUL** — `tests="8" failures="0" errors="0" skipped="0"` |
| `:root-frontend:compileDebugKotlin` | **BUILD SUCCESSFUL** |

测试覆盖：折叠/展开互斥翻转与双击闭环、弹簧参数单源钉（不散第二套硬编码）、药丸文案与状态卡同一口径（连接中/在线/离线）、折叠态含「节点状态」/展开态含「收起」指示、触感两档分向（展开 KEYBOARD_TAP ≠ 折叠 CLOCK_TICK）、hapticsAllowed 门禁四象限（关 = 静默）、v7.1.1 dock 几何回归钉不受波及。

环境适配（未改仓库文件）：AGP 9.4 需 `ANDROID_USER_HOME` 指到 workspace tmp（/root 只读），并加 `-Pandroid.experimental.disableCompileSdkChecks=true`，与 v70 系列构建同口径。

## 明确未做

- 未出包：没有 assembleDebug / packageMagick / 签名 / 产物落 deliverables。
- 未做 chmod 444 及任何权限位改动。
