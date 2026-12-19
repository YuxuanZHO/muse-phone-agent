package com.droidbridge.root

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch

/**
 * 私密频道入口（纯前端升级后只剩薄壳）：
 * 熄屏即重新锁定会话标记（危险指令发送时仍单独验证指纹）；
 * 聊天界面本身在 AiChatUi.kt（AiChatScreen），状态归 ChatController；
 * 历史会话抽屉（ChatDrawer.kt）挂在聊天屏外层，左边缘滑动即可拉出。
 *
 * v5.4 行为继承：见 AiChatUi.kt 头注（反向列表/分组/输入态机/附件/
 * 指纹门/发送态/断连横幅/回底按钮均原样保留）。
 * 抽屉已接线：顶栏左按钮开抽屉、右按钮新建对话；openSettings 由上层
 * RootUi 传入后，抽屉底部才出现“设置”入口（未传时不显示，不留死按钮）。
 */
@Composable
fun PrivateChannelScreen(
    connected: Boolean = false,
    checking: Boolean = false,
    openSearch: (() -> Unit)? = null,
    openTunnel: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    /** Main 入口传入共享的 Controller（抽屉与聊天页共用同一实例）；不传则本页自建。 */
    controller: ChatController? = null,
    themeSettings: ThemeSettings? = null,
    openDiagnostics: (() -> Unit)? = null,
    onRetryConnection: (() -> Unit)? = null,
    /** 设置页入口（RootUi 接通后传入；未传时抽屉底部不显示设置行，不留死按钮）。 */
    openSettings: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    // 熄屏即重新锁定会话标记（危险指令发送时仍单独验证指纹）
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                    PrivateChannelSession.unlocked = false
                }
            }
        }
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    val ctrl = controller ?: remember(context) { ChatController(context.applicationContext) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    // v6.8 键盘 bug 二：开抽屉时收起输入法并清焦点——抽屉玻璃盖在输入栏上，
    // 键盘不收会顶住输入栏、也挡住抽屉底部按钮。
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val openDrawerAndHideIme: () -> Unit = {
        keyboard?.hide()
        scope.launch { drawerState.open() }
    }
    ChatDrawer(
        drawerState = drawerState,
        controller = ctrl,
        connected = connected,
        // v6.2 单一主题状态源：抽屉用 RootUi 的同一份 ThemeSettings，
        // 与设置页、MuseThemeProvider 的 ColorScheme 同源实时切换。
        themeSettings = themeSettings,
        openSettings = openSettings,
        openDiagnostics = openDiagnostics,
        openTunnel = openTunnel,
    ) {
        AiChatScreen(
            controller = ctrl,
            themeSettings = themeSettings,
            connected = connected,
            checking = checking,
            openSearch = openSearch,
            openTunnel = openTunnel,
            openDiagnostics = openDiagnostics,
            onRetryConnection = onRetryConnection,
            onBack = onBack,
            // 抽屉接线（流 1 已提供参数）：顶栏左按钮打开抽屉（v6.8 顺手
            // 收起输入法），右侧新建对话图标直接新建会话。
            onOpenDrawer = openDrawerAndHideIme,
            onNewChat = { ctrl.newSession() },
        )
    }
}
