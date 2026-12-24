package com.droidbridge.root

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import dev.chrisbanes.haze.HazeState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

/**
 * Borrowed open-source UI layer (2026-12-11, user approved "借鉴去";
 * audit in ~/workspace/phone-agent/UI-OSS-AUDIT.md):
 *
 * - Haze 2.0.1 (dev.chrisbanes.haze, Apache-2.0): real backdrop blur for
 *   top/bottom bars and the chat input, replacing the hand-rolled
 *   translucent "glass" approximation. The page ground is the haze source.
 *   v6.3: the blur is consumed only through the unified liquid-glass
 *   material in LiquidGlass.kt (Haze blur + Kyant refraction/highlight);
 *   the old museHazeGlass/museGlassBar modifiers are gone — glass lives
 *   only on top bar / bottom input / drawer panel / quote preview bar /
 *   dialogs, nowhere else.
 * - Kyant0/AndroidLiquidGlass (Copyright 2025 Kyant, Apache-2.0):
 *   refraction + edge-highlight AGSL shaders, ported verbatim into
 *   LiquidGlass.kt (fed by Haze's blurred output, not Kyant's own
 *   backdrop capture — see that file's header).
 * - Miuix 0.9.5-rc05 (top.yukonga.miuix.kmp, Apache-2.0, experimental):
 *   HyperOS-style preference rows (ArrowPreference / SwitchPreference /
 *   SliderPreference) replace the hand-rolled settings rows/sliders.
 *   [MiuixTheme] is provided here so every Miuix component has its theme;
 *   Muse's own 5-theme palette still drives the rest of the UI.
 * - Jetchat (android/compose-samples, Apache-2.0, AOSP): chat skeleton
 *   patterns — the jump-to-bottom affordance lives in its own
 *   JumpToBottom.kt (Apache header kept) and the input selector panel
 *   pattern — instead of inventing chat chrome from scratch.
 *
 * Root node / private channel / pairing / shadow display stay in-house;
 * only generic UI chunks are borrowed. No telemetry: both libraries are
 * pure Compose UI, ship no INTERNET permission and make no network calls
 * (verified against the resolved AAR manifests, see audit doc).
 */

/** Haze capture state shared by the page ground (source) and glass bars. */
val LocalMuseHazeState = staticCompositionLocalOf<HazeState?> { null }

/**
 * Wraps the app in MiuixTheme (dark/light follows the Muse palette) and
 * provides the shared [HazeState]. Must sit inside MuseThemeProvider so
 * [LocalMuseAppearance] is available.
 */
@Composable
fun MuseOssUiProvider(content: @Composable () -> Unit) {
    val palette = LocalMuseAppearance.current.palette
    // 仅按 palette.dark 重建 HazeState，避免旧主题捕获层残留；
    // 不用 key 包裹子树，防止主题切换丢失页面状态。
    val hazeState = remember(palette.dark) { HazeState() }
    CompositionLocalProvider(LocalMuseHazeState provides hazeState) {
        // v6.8.1：两种界面风格都包 MiuixTheme。v6.8 Material 模式不包，
        // 若任一 Miuix 组件强依赖 MiuixTheme CompositionLocal 会崩；
        // 风格差异改由偏好组件配色来源体现，不再靠缺主题。
        MiuixTheme(colors = if (palette.dark) darkColorScheme() else lightColorScheme()) {
            content()
        }
    }
}

// Jump-to-bottom lives in JumpToBottom.kt (Jetchat-derived, Apache-2.0 header kept).
// The unified liquid-glass material lives in LiquidGlass.kt; there is no
// museHazeGlass/museGlassBar any more (v6.3: glass only on the five
// surfaces, through LiquidGlassBox).
