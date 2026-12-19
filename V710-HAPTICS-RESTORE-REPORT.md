# V710-HAPTICS-RESTORE-REPORT — 恢复旧档系统触感（v7.0.10 准备）

日期：2026-12-18（工作区会话）
范围：仅改 `droidbridge/root-frontend/src/main/java/com/droidbridge/root/Haptics.kt` 一个文件；不打包、不动权限位、不改版本号与其它文件。

## 1. 旧档证据（v6.2–v7.0.7 = performHapticFeedback(KEYBOARD_TAP)）

| 证据 | 事实 |
|---|---|
| 2026-12-16 11:44 的旧编译产物 `phone-agent/tmp/tp/com/droidbridge/root/HapticsKt.class`（v6.2–v7.0.x 时期；v7.1.3 折叠改动在此之后） | `javap -c -p`：`museHapticTick(View)` 先调 `hapticsAllowed(Context)`，门禁通过后直接 `invokevirtual View.performHapticFeedback(I)Z`（常量 `iconst_3`，即 `KEYBOARD_TAP`），无 `Vibrator`/`VibrationEffect`/`VibratorManager` 引用；源码行号与旧构建日志 `tmp/v62-test.log:112` / `tmp/v68-build.log:107` 等指到的 `Haptics.kt:28` 一致。 |
| 旧档 APK `tmp/MusePhoneAgent-v6.2.apk`（2026-12-11 12:33，dex 3,385,416B）与 `deliverables-v707/MusePhoneAgent-v7.0.7.apk`（2026-12-18 17:10，dex 3,582,440B） | 两者 dex 中均无 `createOneShot`、`MuseHaptic` 日志串；有 `performHapticFeedback` / `haptic_feedback_enabled` / `getHapticFeedBack`。 |
| v7.0.8 首次改 Vibrator | `deliverables-v708/MusePhoneAgent-v7.0.8.apk`（2026-12-18 21:21，dex 3,583,632B）dex 出现 `createOneShot`、`android.os.VibratorManager`，无 `MuseHaptic` 日志串（对应 18ms 方案）。 |
| v7.0.9 改 35ms/180 | `deliverables-v709/MusePhoneAgent-v7.0.9.apk`（2026-12-18 22:51，dex 3,585,352B）dex 出现 `MuseHaptic`、`skip: gate off (systemHaptic=`、`vibrator: sdk=`、`vibrate: ok duration=35ms amplitude=180`、`fallback: performHapticFeedback(KEYBOARD_TAP) -> `。改前源文件（2026-12-18 21:44 落盘）确为主路径 `Vibrator.createOneShot(35, 180)`，仅失败才回退 `performHapticFeedback(KEYBOARD_TAP)`。 |
| 报告口径 | `V709-FIX-REPORT.md` 第 11–27 行记录 v7.0.9 把主路径改成 Vibrator 35/180、fallback 才是 KEYBOARD_TAP；`V710-HAPTICS-MAX-SPEC.md` 第 5–10 行确认全站共用 `museHapticTick()` 这一档。 |

结论：用户认可的 crisp 系统触感 = `performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)` 主路径；v7.0.8 起的 Vibrator 主路径造成震感变差。

## 2. 改动（只改 Haptics.kt）

文件：`droidbridge/root-frontend/src/main/java/com/droidbridge/root/Haptics.kt`

1. 抽出私有统一实现 `View.museHaptic(constant: Int)`：
   - **保留门禁**：先读 `Settings.System.HAPTIC_FEEDBACK_ENABLED`（默认 1）+ 省电模式，走 `hapticsAllowed(systemOn, powerSave)`；任一关闭打 `MuseHaptic` `skip: gate off (...)` 并直接返回静默，不绕过用户设置。
   - **主路径恢复旧档**：`performHapticFeedback(constant)`；用 `runCatching` 包住，异常打 `primary: performHapticFeedback(<常量名>) error ...` 并视为 false；无论成功/失败都打 `primary: performHapticFeedback(<常量名>) -> <返回值>`；返回 `true` 即 `return` 完成，不再震动马达。
   - **兜底仅在返回 false / 异常时触发**：保留原 v7.0.9 的 `Vibrator` 逻辑（SDK>=31 走 `VibratorManager.defaultVibrator`，否则 `VIBRATOR_SERVICE`；`hasVibrator()` 为 true 才 `VibrationEffect.createOneShot(35L, 180)`），日志保留 `vibrator: sdk=... vibrator=... hasVibrator=...`、`vibrate: ok duration=35ms amplitude=180`、`vibrate: error ...`，并补 `fallback: vibration -> <bool>`。
   - 日志 tag 仍为 `MuseHaptic`（`Log.i`/`Log.w`）。
2. `View.museHapticTick()`：改为 `museHaptic(HapticFeedbackConstants.KEYBOARD_TAP)`（主路径 KEYBOARD_TAP，失败走 35ms/180 兜底）；对外签名不变。
3. 折叠档 `View.museFoldHaptic(expanding)`：改为 `museHaptic(foldHapticConstant(expanding))`（展开 `KEYBOARD_TAP`、折叠 `CLOCK_TICK`），同样先过门禁、失败走同一 Vibrator 兜底；去掉原来重复的 `if (!context.hapticsAllowed()) return`，因为统一入口内部已同步完成同一门禁判定与日志。`foldHapticConstant`、`rememberMuseHaptics`、`rememberMuseFoldHaptics` 签名与行为约定未变。
4. 未动其它文件；未改 `gradle.properties` 的版本号；未打包。

编译后字节码核对（`droidbridge/root-frontend/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes/com/droidbridge/root/HapticsKt.class`，`javap -c -p`）：
- `museHapticTick` 调 `museHaptic(View, 3)`（3 = `KEYBOARD_TAP`）；
- `museFoldHaptic` 调 `foldHapticConstant(boolean)` 再 `museHaptic`；
- `museHaptic` 中 `View.performHapticFeedback(I)Z` 在偏移 205，`performHapticFeedback` 返回 true（偏移 336/338）直接 `return`；`VibratorManager`/`Vibrator.vibrate(createOneShot(35L,180))` 分支在其后（偏移 357 起），`createOneShot` 参数常量仍为 `long 35` / `180`。

## 3. 验证（rea/jdk + 本地 gradle 9.6.0 离线，root-frontend 定向）

环境：`source build-env.sh`（`JAVA_HOME=~/workspace/rea/jdk`，OpenJDK 21.0.13.1）+
`ANDROID_USER_HOME=~/workspace/phone-agent/tmp/android-user-home`（AGP 9.4 需写用户目录，`/root` 只读，沿用既有口径）+ 本地 `gradle-dist/gradle-9.6.0/bin/gradle --no-daemon --max-workers=2 --offline` +
`-Pandroid.experimental.disableCompileSdkChecks=true`（本机 SDK 37.0，沿用既有口径）。

执行命令（在 `phone-agent/` 下）：

```sh
source build-env.sh
export ANDROID_USER_HOME="$HOME/workspace/phone-agent/tmp/android-user-home"
mkdir -p "$ANDROID_USER_HOME"
gradle-dist/gradle-9.6.0/bin/gradle --no-daemon --max-workers=2 --offline \
  -Pandroid.experimental.disableCompileSdkChecks=true -p droidbridge \
  :root-frontend:compileDebugKotlin :root-frontend:testDebugUnitTest \
  --tests 'com.droidbridge.root.HapticsTest' \
  --tests 'com.droidbridge.root.V713DockStatusFoldTest'
```

结果（日志 `V710-haptics-restore-test.log`，exit 0）：
- `:root-frontend:compileDebugKotlin` 执行成功（Haptics.kt 仅原有 3 条 warning：2 条 `HAPTIC_FEEDBACK_ENABLED` 弃用、1 条既有 `!!` 非空断言提示，未新增错误/warning）。
- `:root-frontend:testDebugUnitTest`：`BUILD SUCCESSFUL in 2m 49s`，50 actionable tasks（5 executed, 45 up-to-date）。
- 单测 XML（2026-12-18T23:46:19Z）：
  - `TEST-com.droidbridge.root.HapticsTest.xml`：`tests="4" skipped="0" failures="0" errors="0"`（门禁四象限全通过）；
  - `TEST-com.droidbridge.root.V713DockStatusFoldTest.xml`：`tests="8" skipped="0" failures="0" errors="0"`（含 `foldHapticConstant` 展开 KEYBOARD_TAP / 折叠 CLOCK_TICK 分向钉与门禁口径）。
- 首次失败已排查：未设 `ANDROID_USER_HOME` 时 AGP 尝试初始化 `/root/.android`（Read-only file system）导致配置期失败（exit 1，日志已被第二次成功运行覆盖前记录在本次会话）；设 `ANDROID_USER_HOME` 后同一命令通过，非代码问题。

## 4. 明确未做

- 未运行 `assemble*`/打包/签名，未生成 APK 或 Magisk 模块。
- 未改 `Haptics.kt` 以外的任何源码、测试、gradle 配置或版本号。
- 未做真机验证（待后续按用户发话出包后实测）。

---

## 附：v7.1.3 输入胶囊阴影溢出下角修复（2026-12-19）

- 范围：只改 `droidbridge/root-frontend/src/main/java/com/droidbridge/root/DesignSystem.kt` 约 730 行 `MuseChatInput` 一处：`.shadow(barGeometry.shadowDp.dp, shape, clip = false)` → `clip = true`（同 `shape` 圆角胶囊），并补注释；未动 `LiquidGlass.kt` 玻璃着色/高光、几何纯函数和其它文件，未打包、未改版本号。
- 根因（截图 `user/files/1000018098_0_nlui.jpg` 白色界面底部输入胶囊两下角多出方形阴影角）：`clip = false` 时 Compose `Modifier.shadow` 只把 shape 用于轮廓绘制，不按 shape 裁剪 elevation 阴影层；浅色背景下胶囊底部两角外侧露出方形阴影角。胶囊玻璃层本身在 `LiquidGlassBox` 内部已按同一 `shape` 做 `clip(shape)` / `clipToBounds`（`glassShapeBounds.clipContent=true`），内容与高光不依赖该 shadow 修饰符裁剪；外层 `shadow(..., clip=true)` 仅新增按同一 shape 裁切阴影/内容边界，与 `RoundedCornerShape(barGeometry.cornerRadiusDp.dp)` 一致，玻璃模糊/折射/提亮层参数均未改。
- 验证（rea/jdk 21 + 本地 gradle 9.6.0 离线、`ANDROID_USER_HOME=tmp/android-user-home`、`-Pandroid.experimental.disableCompileSdkChecks=true`，在 `phone-agent/` 下执行，日志 `V714-shadow-clip-test.log`，exit 0）：
  - `:root-frontend:compileDebugKotlin` 成功（`BUILD SUCCESSFUL in 2m 30s`，无新增编译错误/warning；DesignSystem.kt 无 warning）。
  - `:root-frontend:testDebugUnitTest` 定向通过：`V704UiFixTest` 4/4、`V70BlurSystemTest` 5/5、`LiquidGlassTest` 9/9（`skipped=0, failures=0, errors=0`，时间戳 2026-12-19T00:06:43Z）。
  - 字节码核对：`DesignSystemKt.class` 中 `MuseChatInput` 的 `shadow-s4CzXII$default` 调用前 `iconst_1`（clip=true），随后立即 `zIndex(1f)`，与源码一致。
- 明确未做：未运行 `assemble*`/打包/签名，未生成 APK；未做真机截图复测（待后续出包实测）。
