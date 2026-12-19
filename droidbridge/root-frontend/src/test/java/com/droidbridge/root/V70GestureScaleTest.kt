package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v7.0 小任务7 手势与缩放 + 壁纸缓存刷新 回归钉（纯函数，JVM 可跑）：
 * · 返回手势组合优先级（mimicBackTransitionKind）：预测性返回开 = 跟手
 *   预览接管（PREDICTIVE_PREVIEW），无论模仿返回开关状态；预测关+模仿开 =
 *   横移滑出（HORIZONTAL_POP）；都关 = 淡出（FADE_POP）。两个开关不冒充。
 * · 页面切换手势阈值（pageSwipeShouldCommit，0.35 全宽）与边缘区既有口径。
 * · 界面缩放真实密度公式（museUiScaleDensity）：density 与 fontScale 同乘
 *   系数（真实密度缩放，非只改字号），范围钳制 85–115%。
 * · 壁纸缓存失效（MuseWallpaperCache）：invalidate 后缓存清空，disabled
 *   不读；缓存对象是失效重读机制的数据面。
 */
class V70GestureScaleTest {

    // ── 返回手势组合优先级 ──

    @Test
    fun backTransition_predictiveBackWinsOverMimic() {
        // 预测性返回开：跟手预览接管，模仿返回开/关都一样（不冒充）。
        assertEquals(
            BackTransitionKind.PREDICTIVE_PREVIEW,
            mimicBackTransitionKind(predictiveBack = true, mimicBack = true),
        )
        assertEquals(
            BackTransitionKind.PREDICTIVE_PREVIEW,
            mimicBackTransitionKind(predictiveBack = true, mimicBack = false),
        )
    }

    @Test
    fun backTransition_mimicOnlyIsHorizontalSlide() {
        // 只开模仿返回：横移滑出过渡（模仿返回语义），不是跟手预览。
        assertEquals(
            BackTransitionKind.HORIZONTAL_POP,
            mimicBackTransitionKind(predictiveBack = false, mimicBack = true),
        )
    }

    @Test
    fun backTransition_bothOffIsFade() {
        assertEquals(
            BackTransitionKind.FADE_POP,
            mimicBackTransitionKind(predictiveBack = false, mimicBack = false),
        )
    }

    @Test
    fun backTransition_mimicMatchesLegacyPopTransitionKind() {
        // 模仿开时与 v6.9 popTransitionKind 同口径（横移），不另起一套。
        for (mimic in listOf(true, false)) {
            assertEquals(popTransitionKind(mimic), mimicBackTransitionKind(predictiveBack = false, mimicBack = mimic))
        }
    }

    @Test
    fun predictiveTransitionKind_stillGatesFollowHandPreview() {
        // 预测开关关 = 无跟手预览（退回普通返回），这是真实分流不是假开关。
        assertEquals(BackTransitionKind.PREDICTIVE_PREVIEW, predictiveTransitionKind(true))
        assertEquals(BackTransitionKind.NO_PREVIEW, predictiveTransitionKind(false))
    }

    // ── 页面切换手势 ──

    @Test
    fun pageSwipe_thresholdPinned() {
        assertEquals(0.35f, PAGE_SWIPE_COMMIT_FRACTION, 0.0001f)
        assertEquals(24f, PAGE_SWIPE_EDGE_DP)
        assertTrue(pageSwipeShouldCommit(0.35f))
        assertTrue(pageSwipeShouldCommit(1f))
        assertFalse(pageSwipeShouldCommit(0.34f))
        assertFalse(pageSwipeShouldCommit(0f))
    }

    // ── 界面缩放真实密度 ──

    @Test
    fun uiScale_densityAndFontScaleScaleTogether() {
        // 真实密度缩放：density 与 fontScale 同乘 s，不是只改字号。
        val base = 2.75f // PixelRatio 类机型密度
        val s = museUiScaleDensity(base, 1.0f, 1.1f)
        assertEquals(base * 1.1f, s.density, 0.0001f)
        assertEquals(1.1f, s.fontScale, 0.0001f)
        val smaller = museUiScaleDensity(base, 1.2f, 0.85f)
        assertEquals(base * 0.85f, smaller.density, 0.0001f)
        assertEquals(1.2f * 0.85f, smaller.fontScale, 0.0001f)
    }

    @Test
    fun uiScale_100PercentIsIdentity() {
        val base = 2.75f
        val s = museUiScaleDensity(base, 1.0f, UI_SCALE_DEFAULT)
        assertEquals(base, s.density, 0.0001f)
        assertEquals(1.0f, s.fontScale, 0.0001f)
    }

    @Test
    fun uiScale_clampsTo85to115() {
        val base = 2.75f
        assertEquals(base * UI_SCALE_MAX, museUiScaleDensity(base, 1f, 2f).density, 0.0001f)
        assertEquals(base * UI_SCALE_MIN, museUiScaleDensity(base, 1f, 0.5f).density, 0.0001f)
    }

    @Test
    fun uiScale_percentLabels() {
        assertEquals(85, uiScalePercent(UI_SCALE_MIN))
        assertEquals(100, uiScalePercent(UI_SCALE_DEFAULT))
        assertEquals(115, uiScalePercent(UI_SCALE_MAX))
    }

    // ── 壁纸缓存失效 ──

    @Test
    fun wallpaperCache_invalidateClears() {
        MuseWallpaperCache.invalidate()
        assertNull(MuseWallpaperCache.cached)
        // 壁纸读取需要真实 WallpaperManager（Robolectric/仪器才能提供）；
        // JVM 纯函数单测钉失效数据面（invalidate 后缓存清空，下一次
        // remember 重读），真实读取路径编译期由同一 rememberSystemWallpaperBitmap
        // 保证（App 与预览图共用）。
    }
}
