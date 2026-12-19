# v7.0.10 震动拉 Max 规格（2026-12-19 备，等 v7.0.9 真机 verdict）

用户原话（2026-12-19 06:24 CST）：「18ms 肯定太弱了呀，你那里的震动回弹效果能拉到 Max 吗，就是拉到上限阈值，如果有的话，我们 710 就顺带把这一块也改了，现在就先出包体验一下吧」

## 现状（v7.0.9 代码实查）
- `droidbridge/root-frontend/src/main/java/com/droidbridge/root/Haptics.kt`
  - `TICK_DURATION_MS = 35L`，`TICK_AMPLITUDE = 180`（≈71%）
  - 全站触感共用这一档：发送、开关、抽屉、滑动回复、折叠展开都走 `museHapticTick()`，没有单独的「回弹」档位。拉 Max = 全站一起变强。
  - 门禁：系统触感总开关关 / 省电模式开 → 全程静默（硬门禁，不绕）。
  - 已有分级日志 tag `MuseHaptic`：gate / vibrator / vibrate ok / fallback。

## 上限口径（官方）
- `VibrationEffect.createOneShot(ms, amplitude)` 振幅范围 1–255，255 即满幅（developer.android.com VibrationEffect 参考）。
- 若设备不支持振幅控制（`Vibrator.hasAmplitudeControl() == false`），振幅被忽略、按硬件固定强度震——此时 180→255 无区别，只有拉长时长才有感。当前代码未记录 hasAmplitudeControl，v7.0.10 应补进 `MuseHaptic` 日志，否则拉了 Max 没变化也分不清是硬件不支持还是被系统吞。

## v7.0.10 改法（等 709 verdict 后执行，不提前打包）
1. 若 709 有震动但偏弱：只改一个变量，`TICK_AMPLITUDE 180 → 255`，时长保持 35ms，便于和 709 直接对比回弹感。仍不够再议时长（45–50ms 会更「钝」、回弹脆感下降，不与振幅同轮改）。
2. 若 709 仍零震动：不拉 Max，先看 `MuseHaptic` 日志定位是门禁（gate off）、无 vibrator、还是 vibrate ok 但无感（系统吞/硬件），再决定改法。
3. 补日志：`hasAmplitudeControl` 值随 vibrator 行一起打。
4. 执行模式按用户 2026-12-19 定版：子代理监工 + 号池执行一块运作；打包仍等用户发话。
