package com.droidbridge.root

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DrawerState
import androidx.compose.runtime.Composable
import androidx.compose.material3.DrawerValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * v7.1.2 step4 截图门：设置页 / 抽屉 / 聊天主页 × 深/浅 = 6 张，
 * 另加语音条组件深/浅 2 张（假数据渲染验收 UI；真实播放真机验）。
 * v7.1.2 step4 截图门：设置页 / 抽屉 / 聊天主页 × 深/浅 = 6 张，
 * 另加语音条组件深/浅 2 张（假数据渲染验收 UI；真实播放真机验）。
 * v7.1.5 step4c：加来电页 AlarmCallScreen 深/浅 2 张（共 10 张）。
 * 输出 screenshots-v716/{settings,drawer,chat,voice}-{dark,light}.png + alarm-dark.png
 * （v7.1.6 P3a：来电页固定深底，alarm-light 非有效浅色证据，已删该用例）。
 * 已知 JVM 假象：玻璃胶囊白条（Haze 实时模糊 JVM 无 GPU 路径）；本门
 * 验收点是卡片半透明（浅色卡不再纯白实块），不破坏 V705ScreenshotTest。
 * v7.1.7：加诊断页 ChatDiagnosticsPage 深/浅 2 张，输出到 screenshots-v717
 * （diagnostics-dark.png / diagnostics-light.png）；现有用例仍输出 screenshots-v716。
 * v7.1.8：诊断页输出改到 screenshots-v718/diagnostics-{dark,light}.png；
 * 新增模型渠道页 ModelChannelsPage 深/浅 2 张，
 * 输出 screenshots-v718/model-channels-{dark,light}.png；其余用例仍输出 screenshots-v716。
 * 注意：JVM（Robolectric）截图只用于 UI 渲染自检，不算真机 G 证据。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp", application = android.app.Application::class)
class V712ScreenshotTest {
    @get:Rule val composeRule = createComposeRule()

    private fun shot(
        name: String,
        dark: Boolean,
        dir: String = "/home/hatch/workspace/phone-agent/screenshots-v716",
        content: @Composable () -> Unit,
    ) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val settings = ThemeSettings(context)
        settings.updateThemeMode(if (dark) ThemeMode.DARK else ThemeMode.LIGHT)
        composeRule.setContent {
            MuseThemeProvider(settings) {
                content()
            }
        }
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        File(dir).apply { mkdirs() }
        FileOutputStream(File(dir, name)).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun fakeVoiceFile(context: android.content.Context) {
        // 语音条假数据：真实播放真机验，这里只验收 UI（波形来自假文件的确定性哈希）。
        chatFilesDir(context).let { File(it, "fake-voice.ogg").writeBytes(ByteArray(4096)) }
    }

    private fun settingsPage(dark: Boolean) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val settings = ThemeSettings(context)
        shot("settings-${if (dark) "dark" else "light"}.png", dark) {
            GroupedSettingsPage(
                themeSettings = settings,
                checking = false,
                pendingSetup = 0,
                agentSummary = "本地 MCP 已连接",
                versionName = "7.1.5",
                open = {},
            )
        }
    }

    private fun drawerPage(dark: Boolean) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val settings = ThemeSettings(context)
        val controller = ChatController(context)
        val drawerState = DrawerState(DrawerValue.Open)
        shot("drawer-${if (dark) "dark" else "light"}.png", dark) {
            ChatDrawer(
                drawerState = drawerState,
                controller = controller,
                connected = true,
                themeSettings = settings,
                content = {},
            )
        }
    }

    private fun chatPage(dark: Boolean) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val settings = ThemeSettings(context)
        val controller = ChatController(context)
        shot("chat-${if (dark) "dark" else "light"}.png", dark) {
            AiChatScreen(controller, settings, connected = true, checking = false)
        }
    }

    private fun voiceBarOnly(dark: Boolean) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        fakeVoiceFile(context)
        shot("voice-${if (dark) "dark" else "light"}.png", dark) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
            ) {
                MuseVoiceBar(fileName = "fake-voice.ogg", mine = false)
                Spacer(Modifier.height(16.dp))
                MuseVoiceBar(fileName = "fake-voice.ogg", mine = true)
            }
        }
    }

    private fun alarmPage(dark: Boolean) {
        shot("alarm-${if (dark) "dark" else "light"}.png", dark) {
            AlarmCallScreenPreview(label = "晨会")
        }
    }

    private fun diagnosticsPage(dark: Boolean) {
        // v7.1.8 诊断页专属截图：输出改到 screenshots-v718，不影响既有的 v716 用例。
        // 注意：JVM（Robolectric）截图只用于 UI 渲染自检，不算真机 G 证据。
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        shot(
            name = "diagnostics-${if (dark) "dark" else "light"}.png",
            dark = dark,
            dir = "/home/hatch/workspace/phone-agent/screenshots-v718",
        ) {
            ChatDiagnosticsPage(
                controller = ChatController(context),
                versionName = "7.1.7",
                onBack = {},
            )
        }
    }

    private fun modelChannelsPage(dark: Boolean) {
        // v7.1.8 模型渠道页专属截图：输出到 screenshots-v718，不影响既有的 v716 用例。
        // 注意：JVM（Robolectric）截图只用于 UI 渲染自检，不算真机 G 证据。
        shot(
            name = "model-channels-${if (dark) "dark" else "light"}.png",
            dark = dark,
            dir = "/home/hatch/workspace/phone-agent/screenshots-v718",
        ) {
            ModelChannelsPage(onBack = {})
        }
    }

    @Test fun settingsDark() = settingsPage(true)
    @Test fun settingsLight() = settingsPage(false)
    @Test fun drawerDark() = drawerPage(true)
    @Test fun drawerLight() = drawerPage(false)
    @Test fun chatDark() = chatPage(true)
    @Test fun chatLight() = chatPage(false)
    @Test fun voiceDark() = voiceBarOnly(true)
    @Test fun voiceLight() = voiceBarOnly(false)
    @Test fun diagnosticsDark() = diagnosticsPage(true)
    @Test fun diagnosticsLight() = diagnosticsPage(false)
    @Test fun modelChannelsDark() = modelChannelsPage(true)
    @Test fun modelChannelsLight() = modelChannelsPage(false)
    // v7.1.6 P3a 口径修正：来电页固定 night-veil 深底，不做浅色变体（见
    // AlarmCallScreenPreview 注释）；原 alarmLight 与 alarmDark 逐字节相同
    // （sha256 4fbd7f2f…），不是有效浅色证据，故删除 light 用例，仅保留深色。
    @Test fun alarmDark() = alarmPage(true)
}
