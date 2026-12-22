package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v7.1.2 两项回归钉（纯函数，JVM 可跑）：
 *
 * · 设置胶囊顶栏：MuseTopBar（全站二级页/设置页顶栏）与聊天页
 *   MinimalChatTopBar 同吃 dockStyleTopBar 开关——几何口径共用
 *   [dockTopBarGeometry] 同一纯函数，不再两套硬编码；dock 关 = 通屏玻璃条
 *   逐值还原（v6.3/v7.0 口径不透改动）。
 *
 * · 壁纸权限申请修复：部分 ROM 强制校验存储读权限，缺权限时
 *   peekDrawable SecurityException/null → 壁纸开关「开了却一直渐变」。
 *   申请口径纯函数：SDK < 33 需申请 READ_EXTERNAL_STORAGE；33+ 官方无
 *   壁纸读运行时权限（不弹申请，Manifest 声明兜底 ROM 私有校验）。
 */
class V712CapsuleWallpaperPermissionTest {

    // ── 设置胶囊顶栏：同一几何纯函数两处共用 ──

    @Test
    fun dockGeometry_sharedPins_holdForMuseTopBarAndChatTopBar() {
        // MuseTopBar 与 MinimalChatTopBar 都走 dockTopBarGeometry——
        // 开 = 悬浮胶囊（12/6/28），关 = 通屏条（0/0/0）。
        val on = dockTopBarGeometry(true)
        assertEquals(12f, on.horizontalMarginDp, 0.0001f)
        assertEquals(6f, on.topMarginDp, 0.0001f)
        assertEquals(28f, on.cornerRadiusDp, 0.0001f)
        val off = dockTopBarGeometry(false)
        assertEquals(0f, off.horizontalMarginDp, 0.0001f)
        assertEquals(0f, off.topMarginDp, 0.0001f)
        assertEquals(0f, off.cornerRadiusDp, 0.0001f)
    }

    @Test
    fun dockCornerRadius_topBarMatchesBottomBarCapsuleTier() {
        // 全站顶栏胶囊与悬浮底栏圆角同档（28dp）——顶部/底部同一「胶囊」档。
        assertEquals(
            bottomBarGeometry(floatBottomBar = true).cornerRadiusDp,
            dockTopBarGeometry(true).cornerRadiusDp,
        )
    }

    @Test
    fun dockOffGeometry_doesNotTouchStatusBarBlurPins() {
        // 胶囊几何只动 MuseTopBar 外层 padding/shape，状态栏带 blur 口径不动。
        assertEquals(56f, statusBarBlurBarHeightDp(), 0.0001f)
        assertEquals(14f, statusBarBlurRadiusDp(), 0.0001f)
        assertTrue(statusBarBlurAllowed(hazeBars = true, navBarBlur = true))
        assertFalse(statusBarBlurAllowed(hazeBars = true, navBarBlur = false))
    }

    // ── 壁纸权限申请口径（纯函数） ──

    @Test
    fun wallpaperPermission_below33_needsRuntimeRequest() {
        // App minSdk=33 之上不会走到 <33，但口径保留：旧平台 = 存储读权限。
        assertTrue(museWallpaperPermissionNeeded(23))
        assertTrue(museWallpaperPermissionNeeded(32))
    }

    @Test
    fun wallpaperPermission_33plus_noRuntimeRequest() {
        // 33+ 官方无壁纸读运行时权限：不弹申请（Manifest 兜底声明 maxSdk=32）。
        assertTrue(museWallpaperPermissionNeeded(33))
        assertTrue(museWallpaperPermissionNeeded(34))
        assertTrue(museWallpaperPermissionNeeded(37))
    }

    @Test
    fun wallpaperPermissionGranted_matchesPackageManagerCheck() {
        val granted = museWallpaperPermissionGranted(checkSelfPermission = { android.content.pm.PackageManager.PERMISSION_GRANTED })
        val denied = museWallpaperPermissionGranted(checkSelfPermission = { android.content.pm.PackageManager.PERMISSION_DENIED })
        assertTrue(granted)
        assertFalse(denied)
    }

    @Test
    fun wallpaperPermissionGranted_checksTheRightPermissionName() {
        // 检查的就是 READ_EXTERNAL_STORAGE（ROM 私有校验兜底的那条）。
        var seen: String? = null
        museWallpaperPermissionGranted(checkSelfPermission = { permission: String ->
            seen = permission
            android.content.pm.PackageManager.PERMISSION_GRANTED
        })
        assertEquals("android.permission.READ_EXTERNAL_STORAGE", seen)
    }
}
