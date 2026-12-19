package com.droidbridge.root

import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * v6.2 轻触感反馈：发送、模式/主题切换、确认/停止键点按时给一记
 * 很轻的 crisp 触感（KEYBOARD_TAP）。系统触感总开关与省电模式
 * 是硬门禁：任一关闭即全程静默，不绕过用户设置。
 *
 * 纯函数 [hapticsAllowed] 可单测；[Context.hapticsAllowed] 读系统
 * 状态后委托给它；Compose 侧用 [rememberMuseHaptics] 拿回调。
 */

/** 纯判定：系统触感开 && 不在省电模式。 */
fun hapticsAllowed(hapticSystemOn: Boolean, powerSaveMode: Boolean): Boolean =
    hapticSystemOn && !powerSaveMode

/** 系统状态版：读触感总开关（默认开）与省电模式，读不到按开处理。 */
fun Context.hapticsAllowed(): Boolean {
    val systemOn = runCatching {
        Settings.System.getInt(contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1)
    }.getOrDefault(1) != 0
    val powerSave = (getSystemService(Context.POWER_SERVICE) as? PowerManager)
        ?.isPowerSaveMode == true
    return hapticsAllowed(systemOn, powerSave)
}

private const val TAG = "MuseHaptic"

/** 兜底震动参数（仅主路径 performHapticFeedback 返回 false / 异常时使用）：35ms / 振幅 180(≈70%, 255 满幅)。 */
private const val TICK_DURATION_MS = 35L
private const val TICK_AMPLITUDE = 180

private fun hapticConstantLabel(constant: Int): String = when (constant) {
    HapticFeedbackConstants.KEYBOARD_TAP -> "KEYBOARD_TAP"
    HapticFeedbackConstants.CLOCK_TICK -> "CLOCK_TICK"
    else -> constant.toString()
}

/**
 * 触感统一实现：先过系统触感总开关/省电模式硬门禁，再走系统
 * performHapticFeedback(constant) 主路径（v6.2-v7.0.7 旧档 crisp 触感）；
 * 仅当主路径返回 false 或抛异常时，才用 Vibrator 35ms/180 兜底。
 */
private fun View.museHaptic(constant: Int) {
    val systemOn = runCatching {
        Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1)
    }.getOrDefault(1) != 0
    val powerSave = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
        ?.isPowerSaveMode == true
    if (!hapticsAllowed(systemOn, powerSave)) {
        Log.i(TAG, "skip: gate off (systemHaptic=$systemOn powerSave=$powerSave)")
        return
    }
    Log.i(TAG, "gate: allow (systemHaptic=$systemOn powerSave=$powerSave)")
    val label = hapticConstantLabel(constant)
    val performed = runCatching {
        performHapticFeedback(constant)
    }.onFailure { e ->
        Log.w(TAG, "primary: performHapticFeedback($label) error ${e.javaClass.simpleName}: ${e.message}")
    }.getOrDefault(false)
    Log.i(TAG, "primary: performHapticFeedback($label) -> $performed")
    if (performed) return
    // 主路径未生效（返回 false 或异常）才走 Vibrator 兜底（VIBRATE 权限已声明）。
    val vibrated = runCatching {
        val vibrator = if (android.os.Build.VERSION.SDK_INT >= 31) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION") context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        val has = vibrator?.hasVibrator() == true
        Log.i(TAG, "vibrator: sdk=${android.os.Build.VERSION.SDK_INT} vibrator=${vibrator != null} hasVibrator=$has")
        if (has) {
            vibrator!!.vibrate(
                VibrationEffect.createOneShot(TICK_DURATION_MS, TICK_AMPLITUDE)
            )
            Log.i(TAG, "vibrate: ok duration=${TICK_DURATION_MS}ms amplitude=$TICK_AMPLITUDE")
            true
        } else false
    }.onFailure { e ->
        Log.w(TAG, "vibrate: error ${e.javaClass.simpleName}: ${e.message}")
    }.getOrDefault(false)
    Log.i(TAG, "fallback: vibration -> $vibrated")
}

/** 在当前 View 上触发一记轻触；主路径 KEYBOARD_TAP，门禁关闭时静默无操作。 */
fun View.museHapticTick() {
    museHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
}

/** Compose 入口：返回点按时调用的轻触回调。 */
@Composable
fun rememberMuseHaptics(): () -> Unit {
    val view = LocalView.current
    return remember(view) { { view.museHapticTick() } }
}

// ── v7.1.3 状态卡折叠进 dock 胶囊：折叠/展开双触感 ─────────────────────
// iOS 口径：开关切换是「展开比折叠重一记」——折叠给 CLOCK_TICK（更轻、
// 收拢感），展开给 KEYBOARD_TAP（与全站轻触同档、落位感）。两档都过
// [hapticsAllowed] 硬门禁（系统触感关/省电模式 = 全程静默，不绕设置）。

/** 纯判定：折叠动作用什么触感档（可单测）。
 *  折叠 = CLOCK_TICK（更轻），展开 = KEYBOARD_TAP（与全站轻触同档）。 */
fun foldHapticConstant(expanding: Boolean): Int =
    if (expanding) HapticFeedbackConstants.KEYBOARD_TAP
    else HapticFeedbackConstants.CLOCK_TICK

/** 在当前 View 上触发折叠/展开触感；主路径走 [foldHapticConstant] 对应常量，门禁关闭时静默无操作。 */
fun View.museFoldHaptic(expanding: Boolean) {
    museHaptic(foldHapticConstant(expanding))
}

/** Compose 入口：状态卡折叠/展开切换时调用的触感回调（expanding = 目标态）。 */
@Composable
fun rememberMuseFoldHaptics(): (Boolean) -> Unit {
    val view = LocalView.current
    return remember(view) { { expanding -> view.museFoldHaptic(expanding) } }
}
