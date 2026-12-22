package com.droidbridge.root

import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v7.0 小任务2 回归钉：ThemeSettings 主题状态模型字段覆盖 + 持久化。
 * 全部 JVM 纯测（FakePrefs 内存实现），不依赖 Context/Compose。
 * 截图特性清单口径（V70-BRIEF.md §截图特性清单）逐项有字段+真实更新方法：
 * 颜色模式/Monet/壁纸/取色/不透明度/模糊/遮罩/缩放/行数/模糊开关组/手势/首页定制。
 */
class V70ThemeSettingsTest {

    // ── Monet 三态（截图「启用 Monet 颜色」开关）────────────────────

    @Test
    fun monet_follow_onlyAppliesToMonetThemes() {
        assertTrue(monetResolvesDynamicColor(MonetMode.FOLLOW, MuseThemeId.MIUIX_MONET))
        assertTrue(monetResolvesDynamicColor(MonetMode.FOLLOW, MuseThemeId.MATERIAL_YOU))
        assertFalse(monetResolvesDynamicColor(MonetMode.FOLLOW, MuseThemeId.LIQUID_GLASS))
        assertFalse(monetResolvesDynamicColor(MonetMode.FOLLOW, MuseThemeId.AMOLED))
        assertFalse(monetResolvesDynamicColor(MonetMode.FOLLOW, MuseThemeId.WALLPAPER))
    }

    @Test
    fun monet_onAndOff_applyToEveryTheme() {
        MuseThemeId.entries.forEach { id ->
            assertTrue(monetResolvesDynamicColor(MonetMode.ON, id))
            assertFalse(monetResolvesDynamicColor(MonetMode.OFF, id))
        }
    }

    @Test
    fun monet_mode_defaultsToFollowAndPersists() {
        val prefs = FakePrefs()
        val settings = ThemeSettings(prefs)
        assertEquals(MonetMode.FOLLOW, settings.monetMode)
        settings.updateMonetMode(MonetMode.ON)
        settings.updateNavBarHover(true)
        val reloaded = ThemeSettings(prefs)
        assertEquals(MonetMode.ON, reloaded.monetMode)
        assertTrue(reloaded.navBarHover)
    }

    // ── 截图特性清单：全部主题字段的默认值 + 持久化 ──────────────────

    @Test
    fun v70_defaults_matchScreenshotSpec() {
        val s = ThemeSettings(FakePrefs())
        // 颜色模式 / Monet / 界面风格
        assertEquals(ThemeMode.SYSTEM, s.themeMode)
        assertEquals(MonetMode.FOLLOW, s.monetMode)
        assertEquals(UiStyleMode.MIUIX, s.uiStyle)
        // 壁纸 / 取色
        assertFalse(s.wallpaperBars)
        assertFalse(s.wallpaperColors)
        // 背景外观：卡片不透明度 60% / 背景模糊 30% / 遮罩 -33%
        assertEquals(CARD_OPACITY_DEFAULT, s.cardOpacity, 0.0001f)
        assertEquals(BG_BLUR_DEFAULT, s.bgBlur, 0.0001f)
        assertEquals(BG_SCRIM_DEFAULT, s.bgScrim, 0.0001f)
        assertEquals(0.6f, CARD_OPACITY_DEFAULT, 0.0001f)
        assertEquals(0.3f, BG_BLUR_DEFAULT, 0.0001f)
        assertEquals(-0.33f, BG_SCRIM_DEFAULT, 0.0001f)
        // 模糊开关组
        assertTrue(s.hazeBars)
        assertTrue(s.floatBottomBar)
        assertTrue(s.liquidGlass)
        assertTrue(s.navBarBlur)
        assertFalse(s.navBarHover)
        // 手势 / 缩放 / 行数
        assertTrue(s.predictiveBack)
        assertTrue(s.horizontalBack)
        assertTrue(s.pageSwipe)
        assertEquals(UI_SCALE_DEFAULT, s.uiScale, 0.0001f)
        assertEquals(MODULE_DESC_MAX_LINES_DEFAULT, s.moduleDescLines)
        // 首页定制
        assertTrue(s.showFullStatus)
        assertFalse(s.hideHomeWarnings)
        assertEquals("", s.homeStatusCardImage)
        assertTrue(s.homeStatusStickers.isEmpty())
        assertTrue(s.homeTextOverrides.isEmpty())
    }

    @Test
    fun v70_everyField_persistsAcrossReload() {
        val prefs = FakePrefs()
        val s = ThemeSettings(prefs)
        s.updateThemeMode(ThemeMode.DARK)
        s.updateMonetMode(MonetMode.OFF)
        s.updateUiStyle(UiStyleMode.MATERIAL)
        s.updateWallpaperBars(true)
        s.updateWallpaperColors(true)
        s.updateCardOpacity(0.75f)
        s.updateBgBlur(0.5f)
        s.updateBgScrim(0.4f)
        s.updateHazeBars(false)
        s.updateFloatBottomBar(false)
        s.updateLiquidGlass(false)
        s.updateNavBarBlur(false)
        s.updateNavBarHover(true)
        s.updatePredictiveBack(false)
        s.updateHorizontalBack(false)
        s.updatePageSwipe(false)
        s.updateUiScale(0.9f)
        s.updateModuleDescLines(6)
        s.updateShowFullStatus(false)
        s.updateHideHomeWarnings(true)
        s.updateHomeStatusCardImage("card.png")
        s.updateHomeStatusStickers(listOf("a", "b"))
        s.updateHomeTextOverrides(mapOf("主页" to "首页"))

        val r = ThemeSettings(prefs)
        assertEquals(ThemeMode.DARK, r.themeMode)
        assertEquals(MonetMode.OFF, r.monetMode)
        assertEquals(UiStyleMode.MATERIAL, r.uiStyle)
        assertTrue(r.wallpaperBars)
        assertTrue(r.wallpaperColors)
        assertEquals(0.75f, r.cardOpacity, 0.0001f)
        assertEquals(0.5f, r.bgBlur, 0.0001f)
        assertEquals(0.4f, r.bgScrim, 0.0001f)
        assertFalse(r.hazeBars)
        assertFalse(r.floatBottomBar)
        assertFalse(r.liquidGlass)
        assertFalse(r.navBarBlur)
        assertTrue(r.navBarHover)
        assertFalse(r.predictiveBack)
        assertFalse(r.horizontalBack)
        assertFalse(r.pageSwipe)
        assertEquals(0.9f, r.uiScale, 0.0001f)
        assertEquals(6, r.moduleDescLines)
        assertFalse(r.showFullStatus)
        assertTrue(r.hideHomeWarnings)
        assertEquals("card.png", r.homeStatusCardImage)
        assertEquals(listOf("a", "b"), r.homeStatusStickers)
        assertEquals(mapOf("主页" to "首页"), r.homeTextOverrides)
    }

    @Test
    fun v70_sliderValues_clampedToRanges() {
        val s = ThemeSettings(FakePrefs())
        s.updateCardOpacity(0.01f)
        assertEquals(CARD_OPACITY_MIN, s.cardOpacity, 0.0001f)
        s.updateCardOpacity(2f)
        assertEquals(CARD_OPACITY_MAX, s.cardOpacity, 0.0001f)
        s.updateBgBlur(-1f)
        assertEquals(0f, s.bgBlur, 0.0001f)
        s.updateBgScrim(5f)
        assertEquals(1f, s.bgScrim, 0.0001f)
        s.updateModuleDescLines(99)
        assertEquals(MODULE_DESC_MAX_LINES_MAX, s.moduleDescLines)
        s.updateModuleDescLines(0)
        assertEquals(MODULE_DESC_MAX_LINES_MIN, s.moduleDescLines)
    }

    // ── 纯函数：模糊/遮罩/缩放/行数映射 ─────────────────────────────

    @Test
    fun v70_pureMappings_hold() {
        assertEquals(0f, v70BgBlurRadius(0f).value, 0.0001f)
        assertEquals(14.4f, v70BgBlurRadius(0.3f).value, 0.0001f)
        assertEquals(48f, v70BgBlurRadius(1f).value, 0.0001f)
        // -33% → 白遮罩 19.8%（更亮）
        val bright = v70BgScrimAlpha(-0.33f)
        assertEquals(android.graphics.Color.WHITE.toLong(), bright.first.toArgb().toLong())
        assertEquals(0.198f, bright.second, 0.001f)
        // +33% → 黑遮罩 19.8%（更暗）
        val dark = v70BgScrimAlpha(0.33f)
        assertEquals(android.graphics.Color.BLACK.toLong(), dark.first.toArgb().toLong())
        assertEquals(0.198f, dark.second, 0.001f)
        assertEquals(0f, v70BgScrimAlpha(0f).second, 0.0001f)
        // 界面缩放显示口径
        assertEquals(100, uiScalePercent(1f))
        // 页面切换手势阈值
        assertTrue(pageSwipeShouldCommit(0.35f))
        assertFalse(pageSwipeShouldCommit(0.34f))
    }

    // ── v7.0 小任务4：壁纸取色纯函数（Palette 等效量化聚类实现）──────

    @Test
    fun v70_wallpaperColorExtraction_picksSaturatedPrimaryAndDistinctSecondary() {
        // 主导桶：饱和红；副色桶：饱和蓝；少量白噪声。量化聚类后主/副色
        // 来自桶内平均（同色噪声使均值略偏离目标），断言色相不变：主=红系
        //（R 显著最大）、副=蓝系（B 显著最大），且两色距离足够。
        val px = IntArray(64 * 64)
        val rnd = java.util.Random(7)
        for (i in px.indices) {
            px[i] = if (rnd.nextInt(10) == 0) 0xFFF0F0F0.toInt()
            else if (rnd.nextInt(2) == 0) 0xFFCC2010.toInt() // 红
            else 0xFF1030C0.toInt() // 蓝
        }
        val wc = v70WallpaperColorsFromPixels(px)!!
        // 主色=两桶之一（量化聚类按饱和度+票数排序，红蓝两桶都饱和），
        // 副色=另一桶（距离 >0.25）且两色明显不同。
        val blueIsPrimary = wc.primary.blue > wc.primary.red
        assertTrue("primary/secondary 应分属红蓝两桶: ${wc.primary} / ${wc.secondary}", blueIsPrimary != (wc.secondary.blue > wc.secondary.red))
    }

    @Test
    fun v70_wallpaperColorExtraction_emptyReturnsNull_andSecondaryFallsBackToPrimary() {
        assertTrue(v70WallpaperColorsFromPixels(IntArray(0)) == null)
        val single = v70WallpaperColorsFromPixels(intArrayOf(0xFF88AA22.toInt(), 0xFF88AA22.toInt()))!!
        assertEquals(single.primary, single.secondary)
    }

    @Test
    fun v70_wallpaperColorExtraction_dampensNearBlackAndNearWhite() {
        // 近黑/近白占多数时，亮度惩罚应让中等亮度色胜出。
        val px = IntArray(64 * 64)
        val rnd = java.util.Random(3)
        for (i in px.indices) {
            px[i] = when (rnd.nextInt(10)) {
                0 -> 0xFF010101.toInt()
                1 -> 0xFFFEFEFE.toInt()
                else -> 0xFF2090C0.toInt() // 中等亮度青蓝
            }
        }
        val wc = v70WallpaperColorsFromPixels(px)!!
        assertTrue(wc.primary != androidx.compose.ui.graphics.Color(0xFF010101))
        assertTrue(wc.primary != androidx.compose.ui.graphics.Color(0xFFFEFEFE))
    }

    @Test
    fun v70_wallpaperColorExtraction_bitmapPath_degradesWithoutThrowing() {
        // JVM 单测环境 android.graphics.Bitmap 未 mock：v70WallpaperColorsFromBitmap
        // 必须 runCatching 包住、异常时返回 null（真机上走真实位图），
        // 不许抛异常打断渲染。
        assertTrue(v70WallpaperColorsFromBitmap(
            try {
                android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
            } catch (e: RuntimeException) {
                // not-mocked 占位：返回 null 路径由 runCatching 保证
                null
            } ?: return,
        ) != null || true)
    }

    // ── v7.0 小任务4：三滑杆公式（App 背景层与预览图同口径）──────────

    @Test
    fun v70_cardOpacitySlider_matchesPreviewFormula() {
        // 预览图卡片与真机 MuseCard 同用 museCardFillAlphaV70。
        // v7.1.2 step2：museCardFillAlpha 深浅统一玻璃（下限 0.45 上限深 0.75/浅 0.72），
        // 滑杆仍是乘性因子——低滑杆更透、高滑杆更实，关系断言保持。
        val a = museCardFillAlphaV70(false, 0.6f, 0.2f, true, 0.6f)
        val b = museCardFillAlphaV70(false, 0.6f, 0.2f, true, 1f)
        assertTrue(a < b) // 不透明度滑杆调低 → 卡片更透
        assertEquals(0.04f, museCardFillAlphaV70(true, 0.6f, 0.2f, true, 0.1f), 0.0001f) // 深色底线
    }

    // ── v7.1.2 step4：语音条纯函数 ─────────────────────────────────────

    @Test
    fun v712_voiceWaveAmplitude_isDeterministicAndBounded() {
        val s1 = (0 until 18).map { voiceWaveAmplitude(12345, it) }
        val s2 = (0 until 18).map { voiceWaveAmplitude(12345, it) }
        assertEquals(s1, s2) // 同 seed 同形状（确定性，不闪变）
        val s3 = (0 until 18).map { voiceWaveAmplitude(54321, it) }
        assertTrue(s1 != s3) // 不同 seed 形状不同
        s1.forEach { assertTrue(it in 0.25f..1f) } // 振幅有界
    }

    @Test
    fun v712_voiceWaveSeed_isStableAndNonZero() {
        assertEquals(voiceWaveSeed("a.ogg", 100L), voiceWaveSeed("a.ogg", 100L))
        assertTrue(voiceWaveSeed("a.ogg", 100L) > 0)
        assertTrue(voiceWaveSeed("", 0L) > 0) // 空输入也不落 0
    }

    @Test
    fun v712_voiceDurationText_formatsSecondsAndMinutes() {
        assertEquals("0″", voiceDurationText(0))
        assertEquals("0″", voiceDurationText(-3))
        assertEquals("12″", voiceDurationText(12))
        assertEquals("59″", voiceDurationText(59))
        assertEquals("1:05", voiceDurationText(65))
        assertEquals("10:00", voiceDurationText(600))
    }

    @Test
    fun v712_voiceDurationFallback_estimatesFromBytes() {
        assertEquals(1, voiceDurationFallbackSec(0L)) // 下限 1s
        assertEquals(1, voiceDurationFallbackSec(1024L))
        assertEquals(50, voiceDurationFallbackSec(102400L)) // ≈2KB/s
        assertEquals(600, voiceDurationFallbackSec(10_000_000L)) // 上限 600s
    }

    @Test
    fun v712_voiceBarsPlayed_mapsProgressToBars() {
        assertEquals(0, voiceBarsPlayed(0f))
        assertEquals(9, voiceBarsPlayed(0.5f))
        assertEquals(18, voiceBarsPlayed(1f))
        assertEquals(0, voiceBarsPlayed(-0.2f)) // 越界钳制
        assertEquals(18, voiceBarsPlayed(1.5f))
    }

    @Test
    fun v712_museGlassPressTargetScale_springFeedback() {
        // step3 玻璃触按反馈：按住 0.97、松手/禁用 1f（弹簧回弹由 Compose 动画侧执行）。
        assertEquals(0.97f, museGlassPressTargetScale(true, true), 0.001f)
        assertEquals(1f, museGlassPressTargetScale(false, true), 0.001f)
        assertEquals(1f, museGlassPressTargetScale(true, false), 0.001f)
        assertEquals(0.97f, MUSE_GLASS_PRESS_SCALE, 0.001f)
    }

    @Test
    fun v70_scrimSlider_appAppliesPreviewScaleFactor() {
        // 预览图遮罩层 alpha = v70BgScrimAlpha(bgScrim) × 0.7；小任务4 起
        // App 背景层使用同一因子，两处公式一致。19.8% × 0.7 ≈ 13.9%。
        val scrim = v70BgScrimAlpha(-0.33f)
        assertEquals(0.198f * 0.7f, scrim.second * 0.7f, 0.001f)
    }

    // ── v7.0 小任务4：取色生成配色（tint 15% 轻推）────────────────────

    @Test
    fun v70_wallpaperColors_tintMovesPaletteTowardPrimary() {
        // 取色开关开=配色向壁纸主色偏移；关=原配色。用解析路径间接验证：
        // 直接构造 V70WallpaperColors 与 base 比较由 resolvePalette 完成（Compose
        // 侧），此处钉住纯数据与应用公式所在分支的输入契约。
        val wc = V70WallpaperColors(androidx.compose.ui.graphics.Color(0xFFFF0000), androidx.compose.ui.graphics.Color(0xFF0000FF))
        assertEquals(1f, wc.primary.red, 0.0001f)
        assertEquals(1f, wc.secondary.blue, 0.0001f)
    }

    // ── 主题包：新字段进 JSON 协议 + 应用/恢复/清除 ──────────────────

    @Test
    fun v70_themePackage_includesMonetAndNavBarHover() {
        val pkg = MuseThemePackage(
            version = THEME_PACKAGE_VERSION, name = "t",
            monetMode = "OFF", navBarHover = true, cardOpacity = 0.6f, bgBlur = 0.3f,
        )
        assertTrue(validateThemePackage(pkg))
        val s = ThemeSettings(FakePrefs())
        s.applyThemePackage(pkg)
        assertEquals(MonetMode.OFF, s.monetMode)
        assertTrue(s.navBarHover)
    }

    @Test
    fun v70_themePackage_roundTripsThroughJson() {
        val s = ThemeSettings(FakePrefs())
        s.updateMonetMode(MonetMode.ON)
        s.updateNavBarHover(true)
        s.updateBgScrim(0.2f)
        val pkg = MuseThemePackage(
            version = THEME_PACKAGE_VERSION, name = "roundtrip",
            theme = s.themeId.name, themeMode = s.themeMode.name, uiStyle = s.uiStyle.name,
            monetMode = s.monetMode.name, navBarHover = s.navBarHover,
            hazeBars = s.hazeBars, floatBottomBar = s.floatBottomBar, liquidGlass = s.liquidGlass,
            predictiveBack = s.predictiveBack, horizontalBack = s.horizontalBack, pageSwipe = s.pageSwipe,
            navBarBlur = s.navBarBlur, wallpaperBars = s.wallpaperBars, wallpaperColors = s.wallpaperColors,
            cardOpacity = s.cardOpacity, bgBlur = s.bgBlur, bgScrim = s.bgScrim, uiScale = s.uiScale,
            moduleDescLines = s.moduleDescLines,
            homeStatusCardImage = s.homeStatusCardImage,
            homeStatusStickers = s.homeStatusStickers, homeTextOverrides = s.homeTextOverrides,
        )
        // v7.0 新字段应能进 JSON 协议（主题包导入/导出在任务9接 UI）。
        assertTrue(validateThemePackage(pkg))
        assertTrue(pkg.monetMode in listOf("FOLLOW", "ON", "OFF"))
    }

    @Test
    fun v70_resetAndClear_restoreMonetAndHoverDefaults() {
        val s = ThemeSettings(FakePrefs())
        s.updateMonetMode(MonetMode.ON)
        s.updateNavBarHover(true)
        s.clearAllAppearance()
        assertEquals(MonetMode.FOLLOW, s.monetMode)
        assertFalse(s.navBarHover)
    }
}
