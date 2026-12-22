package com.droidbridge.root

import android.media.MediaPlayer
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.droidbridge.ui.R
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * v7.1.2 step4：语音条（glass voice bubble）。消息 `type=="voice"` 且带
 * `file`（chat/files/ 下的音频文件名）时渲染：播放/暂停圆钮 + 确定性波形 +
 * 秒数。点按切换播放/暂停，播放中已播过的波形条用 accent 高亮并随进度推进；
 * 播放完成/离开组合即释放 MediaPlayer。云端只会把音频文件放进 chat/files/
 * 再发 type="voice" 的消息，时长优先用 MediaMetadataRetriever 读真实值，
 * 读不到回退 [voiceDurationFallbackSec]（按字节数估），不许崩。
 *
 * 玻璃材质：palette.card × museCardFillAlphaV70（卡片不透明度滑杆真实生效）
 * + 1dp 高光描边，按压缩放走 museGlassPress（0.97 + 弹簧回弹），与 MuseCard/
 * 气泡同一套玻璃语言，不新造第二套样式。
 */

/** 玻璃语音条波形条数（可单测）：窄屏不溢出，18 根 × (3dp 条 + 2dp 距)。 */
internal const val VOICE_BAR_COUNT = 18

/**
 * 确定性波形振幅（纯函数，可单测）：云端没有波形数据时，从文件名 + 文件
 * 长度哈希派生 [index] 根条的 0.25f..1f 振幅——同一条消息永远同一形状
 * （不闪变），不同消息形状不同。
 */
internal fun voiceWaveAmplitude(seed: Int, index: Int, count: Int = VOICE_BAR_COUNT): Float {
    require(count > 0) { "count must be positive" }
    val i = ((index % count) + count) % count
    // xorshift 派生：seed 与条序号混合，逐条独立伪随机但确定性可复现。
    var x = (seed * 0x9E3779B9.toInt() + i * 0x85EBCA6B.toInt() + 0x27D4EB2F.toInt())
    x = x xor (x ushr 13)
    x = x * 0xC2B2AE35.toInt()
    x = x xor (x ushr 16)
    val unit = (x and 0xFFFF).toFloat() / 0xFFFF.toFloat()
    return 0.25f + unit * 0.75f
}

/** 波形 seed（纯函数，可单测）：文件名 + 长度折叠成 31 位非零 seed。 */
internal fun voiceWaveSeed(fileName: String, lengthBytes: Long): Int {
    var h = 1125899906842597L
    fileName.forEach { h = 31L * h + it.code }
    h = 31L * h + lengthBytes
    val seed = (h xor (h ushr 32)).toInt() and Int.MAX_VALUE
    return if (seed == 0) 1 else seed
}

/**
 * 语音条秒数格式（纯函数，可单测）：< 60s 显示 `12″`，≥ 60s 显示 `1:05`；
 * 无效（<0）回退 `0″`。
 */
internal fun voiceDurationText(seconds: Int): String {
    if (seconds <= 0) return "0″"
    val m = seconds / 60
    val s = seconds % 60
    return if (m == 0) "${s}″" else "$m:${s.toString().padStart(2, '0')}"
}

/**
 * 时长回退（纯函数，可单测）：云端没有时长字段、MediaMetadataRetriever 也
 * 读不出来时按字节数估（≈ 16 kbps opus 语音 ≈ 2 KB/s），下限 1s 上限 600s。
 */
internal fun voiceDurationFallbackSec(lengthBytes: Long): Int =
    ((lengthBytes / 2048L).toInt().coerceIn(1, 600))

/**
 * 播放进度 → 已播波形条数（纯函数，可单测）：progress 0f..1f 映射到
 * 0..count 根（进度条尾含端点），越界钳制。
 */
internal fun voiceBarsPlayed(progress: Float, count: Int = VOICE_BAR_COUNT): Int =
    (progress.coerceIn(0f, 1f) * count + 0.5f).toInt().coerceIn(0, count)

/** 玻璃语音条。 [file] 不存在/读不了时回退为文字消息（不崩）。 */
@Composable
fun MuseVoiceBar(
    fileName: String,
    modifier: Modifier = Modifier,
    mine: Boolean = false,
) {
    val appearance = LocalMuseAppearance.current
    val palette = appearance.palette
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    // v7.1.2 step4：云端经 /files/upload 送来的语音先落在
    // /sdcard/Muse工作区/收件/<name>；这里先做一次幂等搬运
    // （importInboundVoiceFile 把收件文件拷进 chat/files/，同源已搬则跳过），
    // 再解析本地文件——JVM 单测/无存储环境下拿不到收件目录时静默跳过。
    remember(fileName) {
        runCatching { importInboundVoiceFile(context, fileName) }.getOrNull()
    }
    val exists = remember(fileName) {
        runCatching {
            File(chatFilesDir(context), fileName).takeIf { it.exists() && it.length() > 0 }
        }.getOrNull()
    }
    if (exists == null) {
        // 文件缺失：文字回退（文案提示，不许崩）。
        Text(
            "🎤 语音消息（文件未送达）",
            style = MaterialTheme.typography.bodyMedium,
            color = if (mine) Color.White else palette.text,
            modifier = modifier,
        )
        return
    }
    val file = exists
    val seed = remember(fileName, file.length()) { voiceWaveSeed(fileName, file.length()) }

    // 真实时长：MediaMetadataRetriever 读不出 → 按字节数回退。
    var durationSec by remember(fileName) { mutableIntStateOf(0) }
    LaunchedEffect(file) {
        durationSec = withContext(Dispatchers.IO) {
            runCatching {
                val retriever = android.media.MediaMetadataRetriever()
                retriever.setDataSource(file.absolutePath)
                val ms = retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_DURATION,
                )?.toLongOrNull()
                retriever.release()
                ((ms ?: 0L) / 1000L).toInt()
            }.getOrNull().takeIf { it != null && it > 0 }
                ?: voiceDurationFallbackSec(file.length())
        }
    }

    var playing by remember(fileName) { mutableStateOf(false) }
    var progress by remember(fileName) { mutableStateOf(0f) }
    var player by remember(fileName) { mutableStateOf<MediaPlayer?>(null) }
    val playedBars by animateFloatAsState(
        targetValue = voiceBarsPlayed(progress).toFloat(),
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "voiceBars",
    )

    fun release() {
        runCatching { player?.release() }
        player = null
    }
    DisposableEffect(fileName) {
        onDispose { release() }
    }

    fun toggle() {
        if (playing) {
            runCatching { player?.pause() }
            playing = false
            return
        }
        val current = player
        if (current != null) {
            runCatching { current.start() }
            playing = true
            return
        }
        release()
        val created = runCatching {
            MediaPlayer().also { p ->
                p.setDataSource(file.absolutePath)
                p.prepare()
                p.setOnCompletionListener {
                    playing = false
                    progress = 1f
                    scope.launch { delay(400); progress = 0f }
                    release()
                }
                p.start()
            }
        }.getOrNull()
        if (created == null) {
            // 起播失败：回退文字（文件损坏/格式不支持），不留死按钮。
            playing = false
            return
        }
        player = created
        playing = true
        progress = 0f
        scope.launch {
            while (playing) {
                val p = player ?: break
                val dur = p.duration.takeIf { it > 0 } ?: (durationSec * 1000)
                progress = runCatching { (p.currentPosition.toFloat() / dur).coerceIn(0f, 1f) }
                    .getOrDefault(0f)
                delay(100)
            }
        }
    }

    val pressInteraction = remember { MutableInteractionSource() }
    val fillAlpha = museCardFillAlphaV70(
        palette.dark, palette.cardAlpha, appearance.blur, palette.glass,
        appearance.settings.cardOpacity,
    )
    val highlight = if (palette.dark) Color.White.copy(alpha = 0.32f) else Color.White.copy(alpha = 0.78f)
    val shape = RoundedCornerShape(24.dp)
    val playedColor = if (mine) Color.White else palette.accent
    val idleColor = if (mine) Color.White.copy(alpha = 0.45f) else palette.subText

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .testTag("chat:voice-bar")
            .museGlassPress(pressInteraction)
            .clip(shape)
            .background(SolidColor(palette.card.copy(alpha = fillAlpha)), shape)
            .border(1.dp, Brush.linearGradient(listOf(highlight, palette.outline, highlight)), shape)
            .clickable(
                interactionSource = pressInteraction,
                indication = null,
            ) { toggle() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        // 播放/暂停圆钮。
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(
                    if (mine) Color.White.copy(alpha = 0.22f) else palette.accent.copy(alpha = 0.16f),
                    CircleShape,
                ),
        ) {
            Icon(
                painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                contentDescription = if (playing) "暂停" else "播放",
                tint = if (mine) Color.White else palette.accent,
                modifier = Modifier.size(18.dp),
            )
        }
        // 波形：Canvas 逐条画，已播条 accent 高亮（跟随进度推进）。
        Box(
            Modifier.height(26.dp).width((VOICE_BAR_COUNT * 5 - 2).dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            androidx.compose.foundation.Canvas(
                Modifier.fillMaxHeight().width((VOICE_BAR_COUNT * 5 - 2).dp),
            ) {
                val barW = 3.dp.toPx()
                val gap = 2.dp.toPx()
                val mid = size.height / 2f
                val played = playedBars.toInt()
                for (i in 0 until VOICE_BAR_COUNT) {
                    val amp = voiceWaveAmplitude(seed, i)
                    val h = size.height * amp * 0.9f
                    val x = i * (barW + gap)
                    drawLine(
                        color = if (i < played) playedColor else idleColor,
                        start = Offset(x + barW / 2f, mid - h / 2f),
                        end = Offset(x + barW / 2f, mid + h / 2f),
                        strokeWidth = barW,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    )
                }
            }
        }
        Text(
            voiceDurationText(durationSec),
            style = MaterialTheme.typography.labelMedium,
            color = if (mine) Color.White.copy(alpha = 0.8f) else palette.subText,
        )
    }
}
