package com.droidbridge.root

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp", application = android.app.Application::class)
class V705ScreenshotTest {
    @get:Rule val composeRule = createComposeRule()

    private fun shot(name: String, dark: Boolean) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val settings = ThemeSettings(context)
        settings.updateThemeMode(if (dark) ThemeMode.DARK else ThemeMode.LIGHT)
        val controller = ChatController(context)
        composeRule.setContent {
            MuseThemeProvider(settings) {
                AiChatScreen(controller, settings, connected = true, checking = false)
            }
        }
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("/home/hatch/workspace/phone-agent/screenshots-v705")
        dir.mkdirs()
        FileOutputStream(File(dir, name)).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun dark() = shot("dark.png", true)
    @Test fun light() = shot("light.png", false)
}
