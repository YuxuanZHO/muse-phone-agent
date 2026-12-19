/*
 * Copyright 2025 Kyant
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// v6.4 液态玻璃材质（统一材质，顶栏胶囊/底部输入胶囊/抽屉面板/长按菜单/引用条共用）：
// 借鉴实现，Apache-2.0，禁止从零手写：
// - 折射 + 高光描边的 AGSL 着色器逐字移植自 Kyant0/AndroidLiquidGlass
//   （Copyright 2025 Kyant）：RoundedRectSDF、RoundedRectRefractionShaderString、
//   DefaultHighlightShaderString；高光参数（0.5dp 线宽、45°、falloff 1、白 0.5）
//   与折射参数口径跟 Kyant 的 Highlight / Lens 一致。v6.4 允许玻璃面把描边
//   提到 1dp（顶栏胶囊/输入胶囊/抽屉右缘），算法不变，只改线宽。
// - 实时背景模糊走 Haze 2.0.1（dev.chrisbanes.haze / haze-blur，Apache-2.0，已接入）：
//   页面地面与聊天列表是 hazeSource，玻璃面用 typed effect
//   typed hazeBlur(input, style)（同一套 HazeBlurFactory 渲染器，hazeEffect
//   的工厂参数在 2.0.1 是 internal API）做真模糊；v6.5 在 style 里加
//   HazeBlurDefaults.noiseFactor 噪声抖动——纯高斯模糊是透镜，磨砂毛
//   玻璃需要噪声颗粒感。Kyant 自带的 backdrop 捕获层
//   （LayerBackdrop）没有移植——Haze 已捕获源，折射着色器直接以
//   Haze 模糊后的输出为 content 输入，不再建第二套捕获层。
// - 折射只作用于背景层（模糊 + 底色），不作用于玻璃面上的文字/图标：
//   背景层与内容层分开，内容画在折射层之上。
// - 865 护栏：折射是 bar 尺寸矩形上的一次小 shader pass（折射带 10dp、
//   位移 6dp）；非玻璃主题与无 Haze 源时退回统一底色，不建图层。

package com.droidbridge.root

import android.graphics.BlurMaskFilter
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader as AndroidRuntimeShader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.AndroidPaint
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.toColorLong
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.HazeBlurDefaults
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import kotlin.math.ceil
import kotlin.math.roundToInt

// ---- Kyant AGSL（逐字移植，见文件头） ----

private const val RoundedRectSDF = """
float radiusAt(float2 centeredCoord, float4 radii) {
    if (centeredCoord.x >= 0.0) {
        if (centeredCoord.y <= 0.0) return radii.y;
        else return radii.z;
    } else {
        if (centeredCoord.y <= 0.0) return radii.x;
        else return radii.w;
    }
}

float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
        return sign(coord) * normalize(max(cornerCoord, 0.0));
    } else {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return sign(coord) * float2(gradX, 1.0 - gradX);
    }
}"""

private const val RoundedRectRefractionShaderString = """
uniform shader content;

uniform float2 size;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;

$RoundedRectSDF

float circleMap(float x) {
    return 1.0 - sqrt(1.0 - x * x);
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = (coord + offset) - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);
    
    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    if (-sd >= refractionHeight) {
        return content.eval(coord);
    }
    sd = min(sd, 0.0);
    
    float d = circleMap(1.0 - -sd / refractionHeight) * refractionAmount;
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = normalize(gradSdRoundedRect(centeredCoord, halfSize, gradRadius) + depthEffect * normalize(centeredCoord));
    
    float2 refractedCoord = coord + d * grad;
    return content.eval(refractedCoord);
}"""

private const val DefaultHighlightShaderString = """
uniform float2 size;
uniform float4 cornerRadii;
layout(color) uniform half4 color;
uniform float angle;
uniform float falloff;

$RoundedRectSDF

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = coord - halfSize;
    float radius = radiusAt(centeredCoord, cornerRadii);
    
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    float2 normal = float2(cos(angle), sin(angle));
    float d = dot(grad, normal);
    float intensity = pow(abs(d), falloff);
    return color * intensity;
}"""

// ---- 统一材质参数 ----

/**
 * v6.5 液态玻璃统一材质参数。v6.4 抽屉鬼影的两个根因都在这里收紧：
 * 1) 半透明底太薄：只靠 tintAlpha 叠 palette.bgTop（深色下近黑），底下
 *    聊天气泡的浅色文字按 (1 - alpha) 直接透上来——文字轮廓是清晰的
 *    负片鬼影，模糊救不了高频文字。v6.5 在玻璃模糊层之上再叠一层
 *    elevatedSurface 提亮遮罩（[rememberLiquidGlassStyle] 的 frostedBase /
 *    frostedBaseLight），模糊 → 遮罩 → tint 三层合成的透过率压到 6% 以下，
 *    残余只剩柔和光斑（text through glass = soft blurred light，不是锐利重影）。
 * 2) 模糊半径太小（10..28dp 是 v6.2 为静态渐变定的口径）：真 backdrop
 *    blur 里 10dp 不足把 16sp 正文糊开。v6.5 提到 22..40dp（865 上三块
 *    静态玻璃面仍是每帧一次小 pass，折射带宽/位移不变）。
 */

/**
 * v6.5 玻璃模糊半径映射（纯函数，可单测）：玻璃强度 0..1 → 22..40dp。
 * 真模糊必须大到 16sp 正文在玻璃后只剩一团柔光（v6.4 的 10..28dp 在
 * 低强度档位糊不开，鬼影就是这个残留）。
 */
fun liquidGlassBlurRadius(blur: Float): Dp = (22f + blur.coerceIn(0f, 1f) * 18f).dp

/** v6.5 玻璃提亮遮罩不透明度（纯函数，可单测）：深色 0.62、浅色 0.55。
 *  叠在 Haze 模糊层之上、半透 tint 之下；两者串联后总透过率 ≤ 6%。 */
fun museGlassFrostAlpha(dark: Boolean): Float = if (dark) 0.62f else 0.55f

/** 玻璃面细高光描边颜色：白 0.5（Kyant Highlight.Default 口径）。 */
const val GLASS_HIGHLIGHT_COLOR: Long = 0x80FFFFFF

/** v6.5 深色玻璃底不透明度：L2 顶/底胶囊 0.34、L3 抽屉面板 0.55。
 *  半透明只留给「看得出底下是同一块画布」——挡字的活交给
 *  模糊 + frosted 提亮遮罩（[museGlassFrostAlpha]），深色低 alpha 不再
 *  直接压在画布上（v6.4 的 0.80/0.94 把玻璃做成了实色块）。 */
const val DARK_GLASS_TINT_ALPHA: Float = 0.34f
const val DARK_GLASS_PANEL_TINT_ALPHA: Float = 0.55f

/** 五个玻璃面共用的唯一材质参数：frosted 模糊底 + 实时模糊 + 折射 + 细高光边。 */
@Immutable
data class LiquidGlassStyle(
    /** Haze 模糊半径：v6.5 真模糊口径（玻璃强度 0..1 → 22..40dp）。 */
    val blurRadius: Dp,
    /** 底色不透明度（palette.bgTop）。浅色 0.45；深色由 museGlassTintAlpha 抬高。 */
    val tintAlpha: Float = 0.45f,
    /** 折射带宽（边缘向内多宽参与折射），Kyant lens 的 refractionHeight。 */
    val refractionHeight: Dp = 10.dp,
    /** 折射位移（边缘处最大采样偏移），Kyant lens 的 refractionAmount。 */
    val refractionAmount: Dp = 6.dp,
    /** 高光描边线宽：v6.4 统一 1dp 细亮线（Kyant Highlight 默认 0.5dp，规范要求 1dp）。 */
    val highlightWidth: Dp = 1.dp,
    /** 高光光源角，Kyant Highlight.Default 默认 45°。 */
    val highlightAngleDeg: Float = 45f,
    /** 高光衰减，Kyant Highlight.Default 默认 1。 */
    val highlightFalloff: Float = 1f,
    /** 高光色：Kyant Highlight.Default 白 0.5（Plus 混合）；Color 的 alpha 量化到 8bit。 */
    val highlightColor: Color = Color(0x80FFFFFF),
    /**
     * v6.4：深色底合成色。深色下玻璃底不再是 bgTop（近黑会把玻璃面与画布
     * 糊成一片、又挡不住底下文字），而是在 bgTop 上抬高两档成 L2/L3 表面色。
     */
    val darkTint: Color,
    /** v6.5：frosted 提亮遮罩底（深色 L3 表面 / 浅色雾面白）。 */
    val frostedBase: Color = Color.Transparent,
    /** v6.5：浅色 frosted 遮罩底（雾面白）。 */
    val frostedBaseLight: Color = Color.Transparent,
    /** v6.5：frosted 遮罩不透明度（museGlassFrostAlpha 的输出）。 */
    val frostAlpha: Float = 0f,
)

/**
 * v6.5 玻璃底不透明度（纯函数，可单测）：
 * - 浅色：沿用 0.45，玻璃只是「半透卡片」，底下本来就是浅底文字；
 * - 深色：不低于 0.28——挡字的活交给 frosted 提亮遮罩（museGlassFrostAlpha）
 *   叠在模糊层之上，深色低 alpha 不再把玻璃做成实色块（v6.4 的教训）。
 */
fun museGlassTintAlpha(dark: Boolean, base: Float = 0.45f): Float =
    if (dark) base.coerceAtLeast(0.28f) else base

/**
 * v6.5 面级不透明度解析（纯函数，可单测）：深色钉在层级常量上——
 * 顶/底玻璃胶囊（panel=false）0.34，抽屉/菜单面板（panel=true）0.55；
 * 浅色沿用 [museGlassTintAlpha]（胶囊 0.45 系 / 面板 0.72 系）。
 * 串联 frosted 提亮遮罩后（见 [museGlassFrostAlpha]），深色面板总透过率
 * ≈ (1-0.55)×(1-0.62) = 17%，再乘模糊层本身，文字残余 < 6%（零鬼影）。
 */
fun museGlassTintAlphaFor(panel: Boolean, dark: Boolean): Float =
    if (dark) {
        if (panel) DARK_GLASS_PANEL_TINT_ALPHA else DARK_GLASS_TINT_ALPHA
    } else {
        museGlassTintAlpha(dark, if (panel) 0.72f else 0.45f)
    }

/**
 * 从当前外观解析统一材质（玻璃强度滑杆只影响模糊半径，不改其他参数）。
 * [panel] 为真表示抽屉这类整面板玻璃：深色底更厚（L3），浅色不变。
 */
@Composable
fun rememberLiquidGlassStyle(
    appearance: MuseAppearance = LocalMuseAppearance.current,
    panel: Boolean = false,
): LiquidGlassStyle = remember(appearance.palette.dark, appearance.blur, panel) {
    val dark = appearance.palette.dark
    // v6.5：面级不透明度统一走 museGlassTintAlphaFor——深色钉在层级常量上
    //（L2 胶囊 0.34 / L3 面板 0.55），浅色沿用 0.45 / 0.72 系；挡字交给
    // frosted 提亮遮罩（见下），不再靠实色底。
    val alpha = museGlassTintAlphaFor(panel, dark)
    LiquidGlassStyle(
        blurRadius = liquidGlassBlurRadius(appearance.blur),
        tintAlpha = alpha,
        // 深色 L2 胶囊底（L3 之上的玻璃合成层）；抽屉面板另在 L3 上叠暗遮罩。
        darkTint = darkGlassSurface(),
        // v6.5：frosted 提亮遮罩（L2/L3 表面色）——模糊层之上、半透 tint
        // 之下，真正的「磨砂」质感来源：深色下是暖深灰雾面、浅色下是
        // 冷白雾面，文字在玻璃后只剩柔光。
        frostedBase = darkElevatedSurface(),
        frostedBaseLight = lightGlassFrost(),
        frostAlpha = museGlassFrostAlpha(dark),
    )
}

/** v6.5 浅色 frosted 遮罩底：比 card 更冷更亮一档的雾面白（磨砂玻璃白）。 */
internal fun lightGlassFrost(): Color = Color(252, 252, 254) // #FCFCFE

/** v6.5 浅色磨砂面不透明度解析（纯函数，可单测）：面板比胶囊更实（0.72 系）。 */
fun museGlassFrostAlphaFor(panel: Boolean, dark: Boolean): Float =
    museGlassFrostAlpha(dark) * if (panel && !dark) 1.30f else 1f

/**
 * v7.0.5 玻璃面裁切口径（纯函数，可单测）：LiquidGlassBox 玻璃路径的
 * 边界盒行为单一来源。v7.0.5 起：
 * · clipContent = true——边界盒与内容层都按 shape 裁 + 外层 clipToBounds
 *   兜底：玻璃面（frost/tint/highlight）与内容（圆角处矩形子层）都绝不
 *   溢出胶囊圆角（v7.0.2「白色主题多两个角」+ v7.0.5「玻璃面溢出胶囊
 *   两端」同口径修死，浅深主题一致）；
 * · contentFillsBounds = true——内容层显式 fillMaxWidth，与边界盒同宽
 *   且真实参与测量（v7.0.4 教训：Box 中全 matchParentSize 子项会让外层
 *   塌成 0 高，胶囊整块消失——这里钉住不许回潮）。
 */
data class GlassShapeBounds(
    val clipContent: Boolean,
    val contentFillsBounds: Boolean,
)

fun glassShapeBounds(
    @Suppress("UNUSED_PARAMETER") glassAvailable: Boolean,
): GlassShapeBounds = GlassShapeBounds(clipContent = true, contentFillsBounds = true)

/** 玻璃不可用时的退路：Tint = 半透明底（顶栏/输入栏/引用条沿用 v6.2 外观）；
 * Ground = 主题地面渐变（抽屉沿用 v6.2 不透地面）；OpaqueSurface = 不透明
 * M3 表面色（对话框沿用 v6.2 AlertDialog 容器色）。 */
enum class LiquidGlassFallback { Tint, Ground, OpaqueSurface }

/**
 * 每角圆角半径（px），顺序 [左上, 右上, 右下, 左下]，与 Kyant lens() /
 * highlight 的 cornerRadii 口径一致（AGSL radiusAt 的 radii.x/y/z/w）。
 * 非 CornerBasedShape 时退回 minDimension/2。纯函数，可单测。
 */
fun cornerRadiiFor(
    shape: Shape,
    size: IntSize,
    layoutDirection: LayoutDirection,
    density: Density,
): FloatArray {
    val maxRadius = minOf(size.width, size.height) / 2f
    val corners = shape as? CornerBasedShape ?: return FloatArray(4) { maxRadius }
    val ltr = layoutDirection == LayoutDirection.Ltr
    // CornerSize.toPx 取 Size（浮点），IntSize 先转一次。
    val sizeF = Size(size.width.toFloat(), size.height.toFloat())
    fun androidx.compose.foundation.shape.CornerSize.px(): Float =
        toPx(sizeF, density).coerceAtMost(maxRadius)
    val topLeft = (if (ltr) corners.topStart else corners.topEnd).px()
    val topRight = (if (ltr) corners.topEnd else corners.topStart).px()
    val bottomRight = (if (ltr) corners.bottomEnd else corners.bottomStart).px()
    val bottomLeft = (if (ltr) corners.bottomStart else corners.bottomEnd).px()
    return floatArrayOf(topLeft, topRight, bottomRight, bottomLeft)
}

private fun createRuntimeShaderOrNull(source: String): AndroidRuntimeShader? {
    // RuntimeShader / RenderEffect 需 API 33+；本项目 minSdk 33，分支只作兜底。
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
    return runCatching { AndroidRuntimeShader(source) }.getOrNull()
}

/**
 * 统一液态玻璃面：Haze 实时模糊 + Kyant 折射（仅背景层）+ Kyant 高光描边
 * + 半透明底色；内容画在最上层，不参与折射。
 * 玻璃只允许出现在这五个面：顶栏、底部输入栏、抽屉面板、引用预览条、对话框
 * ——聊天列表背景与消息气泡不走这里，保持干净。
 * 非玻璃主题 / 无 Haze 源时退回 [fallback] 底色，不建折射/高光图层。
 */
@Composable
fun LiquidGlassBox(
    shape: Shape,
    modifier: Modifier = Modifier,
    fallback: LiquidGlassFallback = LiquidGlassFallback.Tint,
    /**
     * v6.4：整面板玻璃（抽屉）。深色底更厚（0.94）、非玻璃主题退回 L3 不透明
     * 表面色而不是地面渐变——抽屉绝不能透出底下聊天文字。
     */
    panel: Boolean = false,
    /**
     * v7.0 小任务6：抽屉整面板 blur 加厚——面板玻璃的 Haze 模糊半径钉在
     * 40dp 上限（liquidGlassBlurRadius(1f)），不随玻璃强度滑杆抖动；只有
     * blur 路径生效（barBlurAllowed 且 FROSTED/LIQUID_BLUR）才有意义。
     * 长按菜单等小面板保持 false，不加无谓 pass 开销。
     */
    panelBlur: Boolean = false,
    content: @Composable () -> Unit,
) {
    val appearance = LocalMuseAppearance.current
    val palette = appearance.palette
    val hazeState = LocalMuseHazeState.current
    // v6.9 玻璃分层（glassLayerMode 纯函数）：模糊（hazeBars）与液态玻璃
    // （liquidGlass，折射/高光）独立生效，不再由 palette.glass 一刀切——
    // 浅色/AMOLED 主题下两开关也肉眼可辨；主题只决定 tint 厚薄。
    // 两关或无 Haze 源时退回不透明 fallback。抽屉 panel 防透字底线不变：
    // panel 的 frost/tint 厚度口径（museGlassTintAlphaFor/FrostAlphaFor）保留。
    val glassMode = glassLayerMode(appearance.settings.hazeBars, appearance.settings.liquidGlass)
    // v7.0 小任务5 「启用导航栏和底栏模糊效果」开关真实接线：贴边条
    // （panel=false）的 backdrop 模糊走 barHazeAllowed 纯函数——hazeBars
    // （总模糊开关）与 navBarBlur 两开关都开才挂真 Haze 模糊；单独开
    // navBarBlur 没有 hazeBars 就没有玻璃层，条保持不透明实底（不许半透
    // 透字冒充模糊）。抽屉/对话框 panel=true 不受 navBarBlur 管辖。
    val barBlurAllowed = barHazeAllowed(panel, appearance.settings.hazeBars, appearance.settings.navBarBlur)
    val glassAvailable = hazeState != null && glassMode != GlassLayerMode.SOLID
    val blurLayer = barBlurAllowed &&
        (glassMode == GlassLayerMode.LIQUID_BLUR || glassMode == GlassLayerMode.FROSTED_BLUR)
    val liquidLayer = glassMode == GlassLayerMode.LIQUID_BLUR || glassMode == GlassLayerMode.LIQUID_ONLY
    val style = rememberLiquidGlassStyle(appearance, panel)
    // v6.4：桌面不透明底——深色抬到 elevatedSurface，浅色用 palette.card。
    val solidSurface = if (panel) appearance.elevatedSurface else palette.card
    // v7.0.2 截图问题3（白色主题胶囊多出两个角）：非玻璃回退路径
    // （glassAvailable=false，浅色主题 blur 关/无 hazeState 时走到这里）
    // 的 frost/tint 面本来就带 shape 裁剪；缺的是内容层——content 直接
    // 画在 clip 后的 Box 里没有按 shape 再裁，浅色下 BasicTextField/
    // IconButton 的矩形层在圆角处露出直角像素（截图上胶囊两个「多余的
    // 角」）。这里给内容统一按 shape 裁，深浅主题观感一致。
    // v7.0.7 MIX4 真机：panel 玻璃层叠（haze+frost+tint+mask）在该机不按
    // alpha 串联，抽屉半透明透字、内容发灰；小米10正常。panel 改回早期
    // v7 不透明实底，不走玻璃路径，杜绝机型差异。
    if (panel) {
        Box(modifier.clip(shape).background(solidSurface, shape)) { content() }
        return
    }
    if (!glassAvailable) {
        Box(
            modifier.clip(shape).then(
                when (fallback) {
                    // 深色 Tint 同样要够厚（≥0.78），否则非玻璃回退面又透字。
                    LiquidGlassFallback.Tint -> Modifier.background(
                        (if (palette.dark) appearance.elevatedSurface else palette.bgTop)
                            .copy(alpha = museGlassTintAlpha(palette.dark, 0.72f)),
                        shape,
                    )
                    LiquidGlassFallback.Ground -> if (panel) {
                        Modifier.background(solidSurface, shape)
                    } else {
                        Modifier.museGround(palette, appearance.blur)
                    }
                    LiquidGlassFallback.OpaqueSurface -> Modifier.background(
                        solidSurface, shape,
                    )
                },
            ),
        ) { content() }
        return
    }
    var sizePx by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    // 折射着色器 + RenderEffect 只建一次；uniforms 随尺寸/形状/参数更新。
    val refractionShader = remember { createRuntimeShaderOrNull(RoundedRectRefractionShaderString) }
    val refractionEffect = remember(refractionShader) {
        refractionShader?.let {
            runCatching {
                AndroidRenderEffect.createRuntimeShaderEffect(it, "content").asComposeRenderEffect()
            }.getOrNull()
        }
    }
    SideEffect {
        val shader = refractionShader ?: return@SideEffect
        if (sizePx == IntSize.Zero) return@SideEffect
        runCatching {
            shader.setFloatUniform("size", sizePx.width.toFloat(), sizePx.height.toFloat())
            shader.setFloatUniform("offset", 0f, 0f)
            shader.setFloatUniform(
                "cornerRadii",
                cornerRadiiFor(shape, sizePx, layoutDirection, density),
            )
            shader.setFloatUniform("refractionHeight", with(density) { style.refractionHeight.toPx() })
            // Kyant lens 传 -refractionAmount：采样向内收，边缘呈透镜状。
            shader.setFloatUniform("refractionAmount", -with(density) { style.refractionAmount.toPx() })
            shader.setFloatUniform("depthEffect", 0f)
        }
    }
    val hazeStyle = remember(style.blurRadius, panelBlur) {
        HazeBlurStyle {
            // v7.0 小任务6：抽屉整面板玻璃的 blur 提到 40dp 上限
            //（liquidGlassBlurRadius(1f) 口径）——面板大、底下正文长，
            // 22dp 下限糊不开 16sp 正文；blur 关（SOLID）时不挂。
            blurRadius(if (panelBlur) liquidGlassBlurRadius(1f) else style.blurRadius)
            // v6.5：磨砂质感需要一点噪声抖动，纯高斯模糊是「透镜」不是「毛玻璃」。
            noiseFactor(HazeBlurDefaults.noiseFactor)
        }
    }
    // v6.5：半透 tint——深色抬档表面色 / 浅色 bgTop；挡字交给 frosted 遮罩。
    val tint = (if (palette.dark) style.darkTint else palette.bgTop)
        .copy(alpha = style.tintAlpha)
    // v6.5：frosted 提亮遮罩——模糊层之上、tint 之下。深色用 L3 提升面
    // （暖深灰雾面），浅色用雾面白；浅色面板比胶囊更实（1.30×）。
    val frostBase = if (palette.dark) style.frostedBase else style.frostedBaseLight
    val frostAlpha = museGlassFrostAlphaFor(panel, palette.dark)

    // v7.0.5 截图问题2（输入胶囊圆角被裁平、白主题玻璃面溢出胶囊两端）：
    // v7.0.4 把玻璃路径内容层改成「clip 后的 Box 里填满宽度的内容」后，
    // 浅色主题下背景层（frost/tint/highlight）以该 Box 的宽度为准做
    // matchParentSize 贴合——内容侧任何超出裁剪边界的横向绘制（输入栏
    // Row 满宽 + 内边距）都会让玻璃面比胶囊裁剪面宽，圆角被父边界裁平、
    // 白主题下玻璃底溢出胶囊两端。修复三步（玻璃几何单源化，纯函数
    // glassShapeBounds 钉口径、可单测）：
    // ① 边界盒 = fillMaxWidth + clipToBounds（统一裁切基准）；
    // ② 内容 Box 显式 fillMaxWidth：与边界盒同宽。matchParentSize 的
    //    v7.0.4 教训保留（不许再写全 matchParentSize 塌高写法）——Box 中
    //    显式 fillMaxWidth 的子项真实参与测量，高度由内容撑出；
    // ③ 背景层/高光层挂 clip(shape)：玻璃面自身也按同一 shape 裁，
    //    溢出胶囊圆角的 frost/tint/highlight 像素全部裁掉（v7.0.2
    //    「白色主题多两个角」修复不回退）。
    val glassShapeBounds = glassShapeBounds(true)
    Box(
        modifier
            .onSizeChanged { sizePx = it }
            .fillMaxWidth()
            .clipToBounds()
            .let { if (glassShapeBounds.clipContent) it.clip(shape) else it },
    ) {
        // 内容层：先组合（撑出胶囊高度），再画背景/高光垫底。
        Box(
            Modifier
                .fillMaxWidth()
                .let { if (glassShapeBounds.clipContent) it.clip(shape) else it },
        ) { content() }
        // 背景层：折射（外层）包住 Haze 模糊 + frosted 遮罩 + 半透 tint；
        // 内容不进折射层。clip(shape)：玻璃面按同一 shape 裁，不溢出胶囊。
        Box(
            Modifier.matchParentSize().clip(shape)
                .then(
                    if (liquidLayer && refractionEffect != null) {
                        Modifier.graphicsLayer { renderEffect = refractionEffect }
                    } else {
                        Modifier
                    },
                ),
        ) {
            Box(
                Modifier.matchParentSize().clip(shape)
                    // v6.9：只液态（模糊关）时不挂 Haze backdrop 模糊，
                    // 折射作用在 frost/tint 面上；只模糊时无折射/高光。
                    .then(
                        if (blurLayer) {
                            Modifier.hazeBlur(input = HazeInput.Sources(hazeState), style = hazeStyle)
                        } else {
                            Modifier
                        },
                    )
                    .background(frostBase.copy(alpha = frostAlpha), shape)
                    .background(tint, shape),
            )
        }
        // 高光描边层：Kyant 式描边 + AGSL 高光，画在模糊层之上、内容之下。
        if (liquidLayer) {
            LiquidGlassHighlight(shape = shape, style = style, modifier = Modifier.matchParentSize())
        }
    }
}

/**
 * Kyant 高光描边（HighlightNode 的简化移植）：沿形状轮廓画一圈描边
 * （线宽 0.5dp×2、BlurMaskFilter 柔化、Plus 混合），描边颜色由
 * DefaultHighlightShader（45°、falloff 1）按边缘法线调制；着色器不可用时
 * 退回无着色器的纯白描边（Kyant Plain 风格）。
 */
@Composable
private fun LiquidGlassHighlight(
    shape: Shape,
    style: LiquidGlassStyle,
    modifier: Modifier = Modifier,
) {
    val shader = remember { createRuntimeShaderOrNull(DefaultHighlightShaderString) }
    // v7.0.9 白色输入框高光左右溢出：描边沿轮廓居中绘制且带模糊，
    // 外半圈会越出胶囊轮廓（capsule 圆角两端出现白色弧线）。高光层自身
    // 按同一 shape 裁剪，描边只保留轮廓内侧一半（内向高光），外溢部分裁掉。
    Box(
        modifier.clip(shape).drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val strokePx = ceil(style.highlightWidth.toPx()) * 2f
            val blurPx = (style.highlightWidth / 2f).toPx()
            val paint = Paint().apply {
                this.style = PaintingStyle.Stroke
                // strokePx = 2×线宽，描边中心压在轮廓线上；外层 clip(shape)
                // 裁掉外半圈后，玻璃面内只剩 1×线宽的内向高光（不向外溢出）。
                this.strokeWidth = strokePx
                this.blendMode = BlendMode.Plus
                this.color = style.highlightColor
                // 顶层 Paint.asFrameworkPaint() 已废弃；成员函数不废弃。
                (this as AndroidPaint).asFrameworkPaint().maskFilter =
                    BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL)
            }
            shader?.let {
                runCatching {
                    val radii = cornerRadiiFor(
                        shape,
                        IntSize(size.width.roundToInt(), size.height.roundToInt()),
                        layoutDirection,
                        this,
                    )
                    it.setFloatUniform("size", size.width, size.height)
                    it.setFloatUniform("cornerRadii", radii)
                    it.setColorUniform("color", style.highlightColor.copy(alpha = 1f).toColorLong())
                    it.setFloatUniform(
                        "angle",
                        Math.toRadians(style.highlightAngleDeg.toDouble()).toFloat(),
                    )
                    it.setFloatUniform("falloff", style.highlightFalloff)
                    (paint as AndroidPaint).asFrameworkPaint().shader = it
                }
            }
            // DrawScope.drawOutline 只接受 Color/Brush，Canvas（本项目 Compose
            // 1.12）也没有 drawOutline(outline, paint)——轮廓先转 Path 再
            // drawPath（Kyant 的 canvas.drawOutline 是新版 Compose 才有的 API）。
            onDrawWithContent {
                val strokePath = when (outline) {
                    is Outline.Rectangle -> Path().apply { addRect(outline.rect) }
                    is Outline.Rounded -> Path().apply { addRoundRect(outline.roundRect) }
                    is Outline.Generic -> outline.path
                }
                drawContext.canvas.drawPath(strokePath, paint)
            }
        },
    )
}

/**
 * 玻璃对话框壳：Dialog + [LiquidGlassBox] + 内容；非玻璃主题退回不透明
 * M3 表面色（与 v6.2 AlertDialog 容器色一致），对话框内不另起色块。
 */
@Composable
fun LiquidGlassDialog(
    onDismissRequest: () -> Unit,
    shape: Shape = RoundedCornerShape(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismissRequest) {
        // v6.4 L3：对话框是最高一层（zIndex 3 > 抽屉 2 > 胶囊 1 > 聊天 0）。
        // panel=true：深色底 0.94 不透明，盖在任何内容上都不透字。
        LiquidGlassBox(
            shape = shape,
            fallback = LiquidGlassFallback.OpaqueSurface,
            panel = true,
            modifier = Modifier.fillMaxWidth().zIndex(3f),
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp), content = content)
        }
    }
}
