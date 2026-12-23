package com.droidbridge.root

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
// v7.1.2 step2a2：展开状态卡顶距自适应——量顶栏胶囊真实高度（onSizeChanged），不再钉 104dp。
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.droidbridge.ui.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** v6.4 全屏聊天流的 contentPadding 常量（可单测）：reverseLayout 时 bottom
 *  值吃列表头槽位，所以顶部留顶栏玻璃高、底部留输入区高；正文不被玻璃压住。 */
internal const val CHAT_LIST_TOP_PAD = 64
internal const val CHAT_LIST_BOTTOM_PAD = 120

/**
 * v6.8 键盘 bug 一修复（纯函数，可单测）：聊天列表底部 contentPadding 的
 * 计算口径。此前只有 CHAT_LIST_BOTTOM_PAD + 导航栏高度，没算输入法——
 * 输入栏靠 imePadding 上移、列表视口却纹丝不动，reverseLayout 贴底的
 * 最新消息整条躲进键盘后面。现在底部留白 = 底栏玻璃高 + 导航栏 + IME 高。
 * imeTopPx/navBottomPx 由调用处传 px，这里换算回 dp 单位语义。
 * v7.0 小任务5：追加 [extraBottomPadDp]——「导航栏悬停」开关把列表底部
 * 留白收窄（bottomBarGeometry(navBarHover).listExtraPadDp，负值再减 36dp），
 * 消息从贴边栏体下滚过，透字由真实 backdrop 模糊隔离；默认 0 不改变
 * v6.8 口径。返回值单位 dp。
 */
internal fun chatListBottomPadDp(
    imeTopPx: Int,
    navBottomPx: Int,
    density: Float,
    extraBottomPadDp: Float = 0f,
): Int =
    CHAT_LIST_BOTTOM_PAD + extraBottomPadDp.toInt() +
        kotlin.math.ceil(imeTopPx / density).toInt() +
        kotlin.math.ceil(navBottomPx / density).toInt()

/**
 * v6.8 底部渐隐带高度（纯函数，可单测）：渐隐带必须盖住整个底部玻璃面
 * （底栏留白 + 键盘抬升量），消息在进入玻璃带/键盘区之前化成柔光，而不是
 * 在玻璃带下缘被硬切。返回值单位 px。
 */
internal fun chatBottomFadeZonePx(bottomPadPx: Int): Int = bottomPadPx

/** v6.6 顶部渐隐色标（纯函数，可单测）：列表顶缘（状态栏区）必须全透明，
 *  向下到玻璃带下缘恢复不透明——内容只在玻璃带内淡入，永远不在状态栏
 *  上方以可见 alpha 出现。v6.4 把这个方向写反了（顶缘不透明、玻璃带下缘
 *  全透明），消息才会整条「飞」到状态栏上方。 */
internal val CHAT_TOP_FADE_COLORS = listOf(Color.Transparent, Color.Black)

/** v6.6 底部渐隐色标（纯函数，可单测）：玻璃带上缘不透明，屏幕底缘全透明。 */
internal val CHAT_BOTTOM_FADE_COLORS = listOf(Color.Black, Color.Transparent)

/**
 * AI 聊天主界面（纯前端升级：骨架 + 流式/Markdown/会话/主题）：
 * v5.4 的 ChatContent 行为原样保留（反向列表、分组/尾巴/日期、输入态机、
 * 附件面板、指纹门、发送态/重发、断连横幅、回底按钮），只换三处：
 * - 状态归 [ChatController]：UI 只订阅 state、只调方法；换会话时
 *   controller.chat 换实例，轮询循环随 LaunchedEffect(chat) 重启；
 * - Muse/接待员回复走 Markdown 渲染（标题/列表/引用/表格/行内代码/
 *   代码块+复制；thinking/tool 围栏变默认收起的折叠面板）；
 * - 新回复本地逐字展开（流式呈现）+ 停止键；滚动只在贴近底部时跟随。
 *
 * 商业级重构（流 1，规范 COMMERCIAL-UI-SPEC.md）：助手回复无气泡、
 * 直接铺在背景上；顶栏只剩抽屉按钮 + 会话标题 / 隧道微光点 +
 * 新建对话（搜索与模式切换移入抽屉，流 2；模式下拉菜单已删）；
 * 顶栏状态条已删；输入栏上方预留后台任务胶囊位（BackgroundTaskCapsule）。
 */
@Composable
fun AiChatScreen(
    controller: ChatController,
    themeSettings: ThemeSettings?,
    connected: Boolean,
    checking: Boolean,
    // openSearch / openDiagnostics / themeSettings 暂保留
    // 签名（流 2 抽屉接线后清理）；顶栏已不再使用它们，断连横幅仍用 openTunnel。
    openSearch: (() -> Unit)? = null,
    openTunnel: (() -> Unit)? = null,
    openDiagnostics: (() -> Unit)? = null,
    onRetryConnection: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    // 商业级重构（流 1）新增：抽屉 / 新建对话回调与后台任务胶囊。
    // onNewChat 未传时直接新建会话；onOpenDrawer 未传时不显示抽屉按钮。
    // backgroundTaskText 为 null 即隐藏胶囊；影子屏任务方后续只传
    // 文案与停止回调，不另起状态源。
    onOpenDrawer: (() -> Unit)? = null,
    onNewChat: (() -> Unit)? = null,
    backgroundTaskText: String? = null,
    onStopBackgroundTask: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val palette = LocalMuseAppearance.current.palette
    val scope = rememberCoroutineScope()
    val uiState = controller.chat
    val listState = rememberLazyListState()
    // v6.2 左滑回复：待发送的引用只挂 replyToId + 摘要（PendingReply），
    // 不往输入框塞 `>` 原文；已发消息的引用挂接存在 sidecar replies.json。
    var pendingReply by remember { mutableStateOf<PendingReply?>(null) }
    var replyLinks by remember { mutableStateOf<Map<String, ReplyLink>>(emptyMap()) }
    // 会话切换时重读 sidecar；渲染时按当前消息列表过滤（只在内存里剪，
    // 不动磁盘上的 sidecar，避免消息尚未轮询到时误删挂接）。
    LaunchedEffect(controller.activeSessionId) {
        replyLinks = withContext(Dispatchers.IO) {
            loadReplyLinks(context, controller.activeSessionId)
        }
    }
    val visibleReplyLinks = remember(replyLinks, uiState.messages) {
        pruneReplyLinks(replyLinks, uiState.messages.map { it.id }.toSet())
    }
    // picker 回调与轮询循环是长寿命闭包，读最新 connected 不读旧快照。
    val connectedNow by rememberUpdatedState(connected)

    // ── v7.1.3 节点状态卡折叠进顶部 dock 胶囊 ──
    // 状态卡默认折叠进顶栏胶囊（一条状态药丸）；点药丸在「折叠 ↔ 展开」
    // 间切换：展开时状态卡从胶囊下缘滑出（slideIn/OutVertically + 弹簧
    // scale = iOS 桌面组件上下切换口径），折叠时收回胶囊。触感走
    // rememberMuseFoldHaptics（折叠 CLOCK_TICK 轻、展开 KEYBOARD_TAP，
    // 系统触感关/省电全程静默）。appearance 在下方根 Box 内才可用，
    // 胶囊药丸与状态卡都画在那里面；这里只持展开态。
    var statusCardExpanded by remember { mutableStateOf(false) }
    // v7.1.2 step2a2：顶栏胶囊实测高度（px）。展开状态卡的顶距 = 胶囊底缘
    // （topMargin + 胶囊高度）+ ~4dp 呼吸间距，随 dock 开关/状态栏 inset
    // 自适应，替换原 v7.1.1 固定 104dp（MIX4 重叠 / Mi10 过宽两头不讨好）。
    var topBarHeightPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val statusCardTopPad = with(density) {
        val dockGeo = dockTopBarGeometry(LocalMuseAppearance.current.settings.dockStyleTopBar)
        (dockGeo.topMarginDp.dp.toPx() + topBarHeightPx).toDp() + 4.dp
    }
    val foldHaptic = rememberMuseFoldHaptics()
    // 状态卡缩放弹簧（foldSpringSpec 纯函数钉参数，iOS 组件上下切换口径）。
    val statusCardScale by animateFloatAsState(
        targetValue = if (statusCardExpanded) 1f else 0.92f,
        animationSpec = spring(
            dampingRatio = foldSpringSpec().dampingRatio,
            stiffness = foldSpringSpec().stiffness,
        ),
        label = "statusCardFoldScale",
    )
    /** 点状态药丸：折叠 ↔ 展开切换（触感按目标态分档）。 */
    fun toggleStatusCard() {
        val next = statusCardNextExpanded(statusCardExpanded)
        foldHaptic(next)
        statusCardExpanded = next
    }

    LaunchedEffect(Unit) {
        // 冷启动默认直通 Muse（落盘 mode.txt 供云端轮询脚本兜底）。
        controller.refreshSessions()
        controller.probeRoot()
        uiState.persistMode()
    }
    LaunchedEffect(uiState) {
        uiState.pollLoop { connectedNow }
    }
    // 新回复到达 → Controller 判定是否逐字展开（首屏历史不重播）。
    LaunchedEffect(uiState.messages) {
        controller.noteMessages(uiState.messages)
    }
    // v7.1 通知快捷回复：Muse/接待员新消息 → 带快捷回复 + 气泡的通知。
    // 开关读 themeSettings（不传 ThemeSettings 的调用点回退默认开）；
    // 首屏历史不弹（fresh 判定在 ChatUiState.pollOnce 已做，这里以
    // knownIds 是否首帧为参照）。通知预览截断走 replyPreview 纯函数。
    val notifySettings = themeSettings
    val museNotifyEnabled = notifySettings?.notifyShortReplies ?: true
    val museBubbleEnabled = museBubbleEnabled(museNotifyEnabled, notifySettings?.museBubbles ?: true)
    val lastMuseMessage by remember(uiState.messages) {
        derivedStateOf {
            uiState.messages.lastOrNull {
                it.from in setOf("muse", "receptionist")
            }
        }
    }
    var notifiedMuseId by remember(controller.activeSessionId) { mutableStateOf<String?>(null) }
    LaunchedEffect(lastMuseMessage?.id) {
        val fresh = lastMuseMessage ?: return@LaunchedEffect
        // 只对「本次进程内新出现」的消息弹（首屏历史 knownIds 已经收录，
        // 不靠这里判重）；同一条不重复弹。
        if (fresh.id == notifiedMuseId) return@LaunchedEffect
        notifiedMuseId = fresh.id
        if (!museNotifyEnabled) return@LaunchedEffect
        MuseNotifier.notifyReply(
            context = context,
            sessionId = controller.activeSessionId,
            senderLabel = fresh.senderLabel,
            preview = replyPreview(fresh.text.ifEmpty { "收到文件" }),
            allowActions = true,
            bubble = museBubbleEnabled,
        )
    }
    // v7.1.6 闹钟摄入：改走 AlarmIngest.ingestMessages（协议解析/revision 仲裁/
    // 隔离/NACK/reconcile 集中在 AlarmIngest.kt）。聊天页刷新只是触发点之一
    // （启动 RootUi / 开机 BootReceiver 也触发），不再唯一。
    // ACK/NACK（type=alarm_ack/alarm_nack）系统消息不渲染气泡、不触发新 ACK。
    LaunchedEffect(uiState.messages) {
        ingestAlarmMessages(context, uiState.messages)
        // v7.1.6 P0-2：voice_ack 随闹钟 outbox 一起补 drain（真发兜底）。
        runCatching { drainAlarmOutbox(context) }
    }
    LaunchedEffect(Unit) {
        // 启动对账兜底：本进程已注册集合可能有 App 启动前的注册（同进程重进聊天页）。
        runAlarmReconcile(context)
        drainAlarmOutbox(context)
    }
    // 流式展开循环：每 45ms 多显示一步；停止键/到头即停。
    LaunchedEffect(controller.streamingMessageId) {
        val id = controller.streamingMessageId ?: return@LaunchedEffect
        while (controller.streamingMessageId == id) {
            delay(45)
            controller.advanceReveal()
        }
    }

    // 反向列表（reverseLayout）：最新消息永远是反向列表的 index 0，贴在输入栏
    // 上方；键盘开合只改变视口高度，不会把最新消息顶出屏幕。用户在看历史
    // 时不抢夺滚动——只有贴近底部（atLatest）才跟随新消息与流式展开。
    val atLatest by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex <= 1 &&
                listState.firstVisibleItemScrollOffset == 0
        }
    }
    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty() && atLatest) listState.scrollToItem(0)
    }
    LaunchedEffect(controller.revealedChars) {
        if (uiState.messages.isNotEmpty() && atLatest) listState.scrollToItem(0)
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        uiState.setPreview("文件")
        scope.launch {
            var name = "file"
            val bytes = withContext(Dispatchers.IO) {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) name = cursor.getString(idx) ?: name
                }
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }
            if (bytes != null) uiState.sendAttachment(name, bytes, connectedNow)
            else uiState.clearPreview()
        }
    }
    val galleryPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        uiState.setPreview("图片")
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }
            if (bytes != null) uiState.sendAttachment("photo_${System.currentTimeMillis()}.jpg", bytes, connectedNow)
            else uiState.clearPreview()
        }
    }
    val cameraPicker = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap == null) return@rememberLauncherForActivityResult
        uiState.setPreview("照片")
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                val out = java.io.ByteArrayOutputStream()
                bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
                out.toByteArray()
            }
            uiState.sendAttachment("camera_${System.currentTimeMillis()}.jpg", bytes, connectedNow)
        }
    }

    fun startReply(target: ChatMessage) {
        pendingReply = PendingReply(
            replyToId = target.id,
            senderLabel = target.senderLabel,
            summary = replySummary(target),
        )
    }

    /** 点引用卡跳回原消息（反向列表 index = lastIndex - chrono）。 */
    fun jumpToMessage(id: String) {
        val chrono = uiState.messages.indexOfFirst { it.id == id }
        if (chrono < 0) return
        scope.launch {
            listState.animateScrollToItem(uiState.messages.lastIndex - chrono)
        }
    }

    fun sendText(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        // B3：敏感词判定是纯函数 isSensitiveInstruction（ChatUiState.kt，
        // 可单测）；日常聊天不验证，只有命中词表才弹一次指纹。
        // doSend 读 connectedNow（最新快照），不读进来的旧 connected 参数，
        // 否则隧道刚恢复/刚断时发送态会按过期状态落盘。
        fun doSend() {
            scope.launch {
                uiState.sendUserText(text, connectedNow)
                // v6.2：刚发出的那条挂上引用（sidecar，不动 jsonl 落盘格式）。
                pendingReply?.let { reply ->
                    val sent = uiState.messages
                        .filter { it.from == "user" && it.text == text }
                        .maxByOrNull { it.ts }
                    if (sent != null) {
                        val link = ReplyLink(
                            sent.id, reply.replyToId, reply.senderLabel, reply.summary,
                        )
                        withContext(Dispatchers.IO) {
                            saveReplyLink(context, controller.activeSessionId, link)
                        }
                        replyLinks = replyLinks + (sent.id to link)
                    }
                    pendingReply = null
                }
                controller.touchSession(controller.activeSessionId)
            }
        }
        if (!isSensitiveInstruction(text)) {
            doSend()
            return
        }
        val activity = context as? Activity
        if (activity == null) {
            // 之前是静默 return：用户点了发送却什么都没发生，且无任何提示。
            Toast.makeText(context, "无法验证身份，未发送", Toast.LENGTH_SHORT).show()
            return
        }
        BiometricPrompt.Builder(activity)
            .setTitle("危险操作确认")
            .setSubtitle("这条指令可能威胁本机，验证指纹后发送")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
            .build()
            .authenticate(
                CancellationSignal(), activity.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult?) = doSend()
                    override fun onAuthenticationFailed() {
                        // 之前失败/取消都静默：用户不知道是指纹没过还是消息已发出。
                        Toast.makeText(context, "指纹不匹配，未发送", Toast.LENGTH_SHORT).show()
                    }
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED &&
                            errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                        ) {
                            Toast.makeText(context, "验证失败，未发送", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
            )
    }

    // v6.4 真·悬浮玻璃结构：根 Box 全屏铺开，聊天流（LazyColumn）占满整个
    // 屏幕高度——顶栏玻璃胶囊与底部输入玻璃胶囊都直接悬浮在它之上，消息
    // 从玻璃面下滚过（玻璃实时模糊把底下滚过的文字抹开，不是色块挡住）。
    // 旧版 Scaffold 的 topBar/bottomBar 给 bars 各留一条实底槽，聊天流永远
    // 不钻进玻璃后面，玻璃只在 bars 槽位上，看不到「内容滚过玻璃」。
    Box(Modifier.fillMaxSize()) {
        // v7.0 小任务5：本层用 LocalMuseAppearance 读四开关（悬停/悬浮几何）。
        val appearance = LocalMuseAppearance.current
        // ── L1：聊天流（zIndex 0）。反向列表，最新消息是 index 0；两段
        // contentPadding 把首末消息从玻璃面下推出来：reverseLayout 时
        // 「start」槽位吃的是 bottom 值（已在 1.12 字节码里核实
        // LazyListKt$rememberLazyListMeasurePolicy 分支），所以 bottom 留
        // 输入区高度、top 留顶栏高度，正文永远不被玻璃压住。
        //
        // v6.5 边缘渐隐：聊天流在顶/底玻璃面之下平滑淡出——不是文字
        // 被玻璃硬切，而是进入玻璃带前先化成柔光（配合玻璃模糊才是
        // 「scrolling text fading smoothly under glass」）。fadeZone 取
        // contentPadding 的上限（进入玻璃带前 8dp 开始淡，到玻璃带里全透明）。
        val topFadePx = with(LocalDensity.current) {
            (CHAT_LIST_TOP_PAD.dp + WindowInsets.statusBars.asPaddingValues()
                .calculateTopPadding() - 8.dp).toPx()
        }
        // v6.8 键盘 bug 一修复：列表不再挂 imePadding()（此前键盘弹起时
        // imePadding 与底部 contentPadding 口径打架，输入栏上移、列表不动，
        // 最新消息被键盘挡）。改为列表底部 contentPadding 直接计入 IME 高度
        //（WindowInsets.ime，见 chatListBottomPadDp 纯函数 + 单测）：视口
        // 不缩、留白随键盘长，最新消息永远停在输入栏上方；底部渐隐带同步
        // 盖住玻璃面 + 键盘区（chatBottomFadeZonePx）。
        val density = LocalDensity.current
        val imeTopPx = WindowInsets.ime.getBottom(density)
        val navBottomPx = WindowInsets.navigationBars.getBottom(density)
        val densityNow = density.density
        // dp → px 只能在组合期换算（Density.toPx 是 @Composable 口径之外的
        // 扩展函数调用，这里显式用 density.density 乘），键盘高度变化时
        // imeTopPx 变、这里重算。
        // v7.0 小任务5「导航栏悬停」：悬停只收窄列表底部留白（navBarHover
        // 传进 chatListBottomPadDp → listExtraPadDp 再减 36dp），消息从贴边
        // 输入栏体下滚过，透字由 barHazeAllowed 的真实 backdrop 模糊隔离；
        // floatBottomBar 开时 hover 维度不生效（bottomBarGeometry 组合口径）。
        val navHover =
            appearance.settings.navBarHover && !appearance.settings.floatBottomBar
        val bottomPadPx = chatListBottomPadDp(
            imeTopPx,
            navBottomPx,
            densityNow,
            bottomBarGeometry(appearance.settings.floatBottomBar, navHover).listExtraPadDp,
        )
            .let { (it * densityNow).toInt() }
        val bottomFadePx = chatBottomFadeZonePx(bottomPadPx).toFloat()
        // v6.6 修复「消息飞到状态栏上方」：两个根因都在这条 modifier 链上。
        // 1) DstIn 渐隐方向写反了：v6.4 顶部画的是「顶缘 Black → 玻璃带下缘
        //    Transparent」，等于状态栏区域的消息以 100% alpha 显示、到玻璃带
        //    反而全透明——正是截图里消息越过状态栏消失在顶玻璃下的样子。
        //    正确方向是顶缘 Transparent → 玻璃带下缘 Black（内容在玻璃带内
        //    淡入，状态栏区域恒为空），见 CHAT_TOP_FADE_COLORS 单测钉。
        // 2) museBounceOverscroll 的 graphicsLayer 位移挂在 DstIn 绘制之前，
        //    overscroll 回弹会把整个渐隐带（连同状态栏区的可见残影）上移
        //    最多 56dp，直接把消息推过状态栏。v6.6 把 overscroll 位移改成
        //    绘制层内的 translationY（drawWithContent 内 translate）：位移
        //    只作用于 drawContent，DstIn 渐隐带钉在屏幕坐标上不动，越界时
        //    消息在玻璃带下缘淡出而不是滑进状态栏。
        val chatBouncePx = remember { mutableStateOf(0f) }
        // v6.8：渐隐/留白随键盘高度（imeTopPx）实时变化——键盘弹起时底部
        // 留白与渐隐带一起变长，键盘收起时恢复底栏玻璃高度。
        val chatListModifier = Modifier
            .fillMaxSize()
            // v7.1.2 step3：聊天流挂 hazeSource——顶栏胶囊 / 底部输入胶囊 /
            // 状态栏带的 LiquidGlassBox 真实 backdrop 模糊现在采到的是滚动的
            // 消息本体（此前只采页面地面墙纸，滚过的文字没有被玻璃实时抹开）。
            .museHazeSource()
            .museBounceOverscroll(bounceOffsetPx = chatBouncePx)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                // v6.6：bounce 回弹位移在绘制层内做，不再动 layout/graphicsLayer。
                val bouncePx = chatBouncePx.value
                translate(left = 0f, top = bouncePx) { this@drawWithContent.drawContent() }
                drawRect(
                    brush = Brush.verticalGradient(
                        CHAT_TOP_FADE_COLORS,
                        startY = 0f,
                        endY = topFadePx,
                    ),
                    blendMode = BlendMode.DstIn,
                )
                drawRect(
                    brush = Brush.verticalGradient(
                        CHAT_BOTTOM_FADE_COLORS,
                        startY = size.height - bottomFadePx,
                        endY = size.height,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
        // v7.0 小任务5：悬浮/悬停/通栏三态几何统一走 bottomBarGeometry 纯
        // 函数（floatBottomBar 优先于 navBarHover），底部留白 = 基准 +
        // listExtraPadDp（悬浮 +10 垫高 / 通栏 -36 / 悬停 -72 再收 36dp），
        // 不再在两处各写一份 -36 硬编码。
        val listGeometry = bottomBarGeometry(
            appearance.settings.floatBottomBar,
            appearance.settings.navBarHover && !appearance.settings.floatBottomBar,
        )
        val listBottomPadDp = chatListBottomPadDp(imeTopPx, navBottomPx, densityNow, listGeometry.listExtraPadDp)
        // v7.1.4：顶栏胶囊实际高度 = CHAT_LIST_TOP_PAD + 顶栏行上下 padding
        // 10dp*2；dock 胶囊还会再悬浮 6dp，这里多补 10dp 让首行落在胶囊下缘
        // 之外（64+10=74dp ≈ 6+10+48+10），首行不再被顶栏压住。
        val chatListPadding = PaddingValues(
            top = (CHAT_LIST_TOP_PAD + 10).dp + WindowInsets.statusBars
                .asPaddingValues().calculateTopPadding(),
            bottom = listBottomPadDp.coerceAtLeast(0).dp,
            start = if (appearance.settings.floatBottomBar) 10.dp else 0.dp,
            end = if (appearance.settings.floatBottomBar) 10.dp else 0.dp,
        )
        if (uiState.messages.isEmpty()) {
            // 空状态是覆盖层，不是列表项：反向列表里单条 item 会贴底，
            // 头像 + 建议 chips 应居中于消息区。
            Column(
                Modifier.fillMaxSize().padding(chatListPadding)
                    .padding(bottom = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(
                    Modifier.size(64.dp).clip(CircleShape)
                        .background(
                            androidx.compose.ui.graphics.Brush.linearGradient(
                                listOf(palette.accent, palette.accent2),
                            ),
                            CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_chat),
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(30.dp),
                    )
                }
                Text("你好，我是 Muse", style = MaterialTheme.typography.titleLarge, color = palette.text)
                Text(
                    "说一句话，我能在影子屏后台帮你操作这台手机。",
                    style = MaterialTheme.typography.bodyMedium, color = palette.subText,
                )
                listOf("查看手机状态", "每天早上 9 点提醒我", "连不上网怎么办").forEach { chip ->
                    MuseCard(modifier = Modifier.clickable { sendText(chip) }) {
                        Text(
                            chip,
                            style = MaterialTheme.typography.bodyMedium, color = palette.text,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = chatListModifier,
                contentPadding = chatListPadding,
            ) {
                        // 反向列表：index 0 = 最新消息（贴输入栏）。分组 / 尾巴 /
                        // 日期按时间顺序的邻居算，显示顺序与时间顺序相反；
                        // 判定集中在 chatItemLayout()（纯函数，见 ChatItemLayoutTest）。
                        val messages = uiState.messages
                        itemsIndexed(messages.asReversed(), key = { _, m -> m.id }) { index, message ->
                            val chrono = messages.lastIndex - index
                            val layout = chatItemLayout(messages, chrono)
                            Column(Modifier.animateItem()) {
                                if (layout.showDatePill) {
                                    MuseServicePill(
                                        SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(Date(message.ts)),
                                        Modifier.padding(top = 12.dp, bottom = 4.dp),
                                    )
                                }
                                if (message.from == "system") {
                                    // TG service message: centered pill, no bubble/label.
                                    MuseServicePill(message.text, Modifier.padding(vertical = 6.dp))
                                } else if (message.type == "alarm_ack" || message.type == "alarm_nack") {
                                    // v7.1.6：ACK/NACK 反向系统消息不渲染任何气泡
                                    // （护栏 4：ACK≠已响铃，不触发新 ACK）。
                                } else if (message.type == "alarm") {
                                    // v7.1.5 闹钟消息：系统提示行（居中胶囊，不进
                                    // 气泡/Markdown 渲染链路，坏行也不崩）。
                                    MuseServicePill(
                                        parseAlarmText(message.text)
                                            ?.let { (tsMs, label) -> alarmNoticeLine(tsMs, label) }
                                            ?: "闹钟消息（格式异常）",
                                        Modifier.padding(vertical = 6.dp),
                                    )
                                } else {
                                    val mine = message.from == "user"
                                    var menuOpen by remember(message.id) { mutableStateOf(false) }
                                    val clipboard = LocalClipboardManager.current
                                    // 消息体：接待员名牌 + 图片 / Markdown / 纯文本。
                                    // 用户消息包进右对齐圆角气泡；助手回复不包气泡，
                                    // 直接铺在背景上（左右 16dp = 外层 10dp + 本地 6dp，
                                    // 段间距 12dp，见 MarkdownContent 调用处）。
                                    val messageBody: @Composable () -> Unit = {
                                        Column {
                                            // v6.2：已发消息的独立引用卡（sidecar 摘要快照），
                                            // 点按跳回原消息；原消息被删也照常显示。
                                            visibleReplyLinks[message.id]?.let { link ->
                                                ReplyQuoteCard(
                                                    senderLabel = link.senderLabel,
                                                    summary = link.summary,
                                                    onClick = { jumpToMessage(link.replyToId) },
                                                    modifier = Modifier.padding(bottom = 6.dp),
                                                )
                                            }
                                            // Only receptionist gets a name tag (first of
                                            // a group); user/Muse labels were redundant.
                                            if (layout.showNameplate) {
                                                Text(
                                                    "接待员",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = palette.accent,
                                                    modifier = Modifier.padding(bottom = 2.dp),
                                                )
                                            }
                                            if (message.type == "image" && message.file != null) {
                                                var bitmap by remember(message.file) { mutableStateOf<Bitmap?>(null) }
                                                LaunchedEffect(message.file) {
                                                    bitmap = decodeChatImage(
                                                        File(chatFilesDir(context), message.file),
                                                    )
                                                }
                                                if (bitmap != null) {
                                                    val bmp = bitmap!!
                                                    val ratio = if (bmp.height > 0) {
                                                        bmp.width.toFloat() / bmp.height.toFloat()
                                                    } else 1f
                                                    Box(
                                                        Modifier.widthIn(max = 240.dp)
                                                            .clip(RoundedCornerShape(12.dp)),
                                                    ) {
                                                        Image(
                                                            bmp.asImageBitmap(),
                                                            contentDescription = message.text,
                                                            contentScale = ContentScale.Crop,
                                                            modifier = Modifier.fillMaxWidth()
                                                                .aspectRatio(ratio)
                                                                .heightIn(max = 320.dp),
                                                        )
                                                        // C3：时间戳叠在图片右下角（TG 式），不再占
                                                        // 独立一行——与正文「时间同行」规则统一。
                                                        // 只有 SENT 才打单勾：SENDING/FAILED 态由
                                                        // 气泡下方状态行说明，不造假勾。
                                                        Box(
                                                            Modifier.align(Alignment.BottomEnd)
                                                                .padding(6.dp)
                                                                .clip(RoundedCornerShape(50))
                                                                .background(Color.Black.copy(alpha = 0.45f))
                                                                .padding(horizontal = 6.dp, vertical = 2.dp),
                                                        ) {
                                                            Text(
                                                                SimpleDateFormat("HH:mm", Locale.CHINA)
                                                                    .format(Date(message.ts)) +
                                                                    if (mine && message.status == MessageStatus.SENT) " ✓" else "",
                                                                fontSize = 11.sp,
                                                                color = Color.White,
                                                            )
                                                        }
                                                    }
                                                } else {
                                                    Text(
                                                        "图片：${message.text}",
                                                        color = if (mine) Color.White else palette.text,
                                                    )
                                                }
                                            } else if (message.type == "voice" && message.file != null) {
                                                // v7.1.2 step4：语音条气泡（深浅双模式玻璃，
                                                // 播放/暂停 + 波形 + 秒数）；任何 sender 都渲染
                                                //（spec 口径），只有 Muse 才会正常发出。
                                                MuseVoiceBar(
                                                    fileName = message.file,
                                                    mine = mine,
                                                )
                                            } else if (!mine && message.type == "text") {
                                                // Muse/接待员回复：Markdown 渲染。流式展开
                                                // 中只显示已展开的部分 + 光标。
                                                val streamingThis = message.id == controller.streamingMessageId
                                                val displayText = if (streamingThis) {
                                                    message.text.take(controller.revealedChars)
                                                } else message.text
                                                val blocks = remember(message.id, displayText) {
                                                    parseMarkdown(displayText)
                                                }
                                                MarkdownContent(blocks, paragraphSpacing = 12.dp)
                                                // v6.1：助手回复不再挂时间尾巴（时间只在日期胶囊
                                                // 与分组处出现）；流式展开时只留一个光标。
                                                if (streamingThis) {
                                                    Text(
                                                        "▍",
                                                        fontSize = 11.sp,
                                                        color = palette.accent,
                                                    )
                                                }
                                            } else {
                                                // Time (+ sent tick for mine) flows inline at
                                                // the end of the text, TG-style; no extra row,
                                                // and no fake double-check read receipt.
                                                // Tick only once SENT: SENDING/FAILED is
                                                // shown in the status line below the bubble.
                                                val body = when (message.type) {
                                                    // v7.1.2 step4：type="voice" 但 file 缺失 →
                                                    // 文字回退（不崩），有 file 走上面的 MuseVoiceBar。
                                                    "voice" ->
                                                        "🎤 语音消息${if (message.text.isBlank()) "" else "：${message.text}"}"
                                                    "file" ->
                                                        "文件：${message.text}（${message.size / 1024} KB）"
                                                    else -> message.text
                                                }
                                                val metaColor = if (mine)
                                                    Color.White.copy(alpha = 0.8f)
                                                else palette.faint
                                                Text(
                                                    buildAnnotatedString {
                                                        append(body)
                                                        withStyle(SpanStyle(fontSize = 11.sp, color = metaColor)) {
                                                            append(
                                                                "  " + SimpleDateFormat("HH:mm", Locale.CHINA)
                                                                    .format(Date(message.ts)) +
                                                                    if (mine && message.status == MessageStatus.SENT) " ✓" else "",
                                                            )
                                                        }
                                                    },
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    color = if (mine) Color.White else palette.text,
                                                )
                                            }
                                        }
                                    }
                                    if (mine) {
                                        Row(
                                            Modifier.fillMaxWidth().padding(top = layout.topGapDp.dp),
                                            horizontalArrangement = Arrangement.End,
                                        ) {
                                            // v6.2 左滑回复（Element X 结构）：气泡左滑挂引用，
                                            // 向右不消费，抽屉边缘右滑照常。
                                            SwipeReplyContainer(
                                                Alignment.CenterEnd,
                                                onReply = { startReply(message) },
                                            ) {
                                            Box {
                                                @OptIn(ExperimentalFoundationApi::class)
                                                MuseBubble(
                                                    mine = true,
                                                    tail = layout.showTail,
                                                    modifier = Modifier.widthIn(max = 300.dp)
                                                        .combinedClickable(
                                                            onClick = {},
                                                            onLongClick = { menuOpen = true },
                                                        ),
                                                ) {
                                                    messageBody()
                                                }
                                                // v6.4：长按菜单改成独立圆角卡片 + 间距，
                                                // 与抽屉菜单同一套（ChatDrawer.kt）。
                                                DrawerMenu(
                                                    expanded = menuOpen,
                                                    onDismiss = { menuOpen = false },
                                                ) {
                                                    MuseMenuCard(tag = "chat:menu:copy") {
                                                        MenuActionRow(
                                                            label = "复制",
                                                            iconRes = R.drawable.ic_content_copy,
                                                            onClick = {
                                                                clipboard.setText(
                                                                    androidx.compose.ui.text.AnnotatedString(message.text),
                                                                )
                                                                menuOpen = false
                                                            },
                                                        )
                                                    }
                                                    MuseMenuCard(tag = "chat:menu:quote") {
                                                        MenuActionRow(
                                                            label = "引用",
                                                            iconRes = R.drawable.ic_keyboard_return,
                                                            onClick = {
                                                                // v6.2：引用不再往输入框塞 `>` 原文，只挂
                                                                // replyToId + 摘要到输入栏上方的预览条。
                                                                startReply(message)
                                                                menuOpen = false
                                                            },
                                                        )
                                                    }
                                                    MuseMenuCard(tag = "chat:menu:delete") {
                                                        MenuActionRow(
                                                            label = "删除",
                                                            iconRes = R.drawable.ic_delete,
                                                            tint = palette.danger,
                                                            onClick = {
                                                                menuOpen = false
                                                                scope.launch { uiState.deleteMessageById(message.id) }
                                                            },
                                                        )
                                                    }
                                                }
                                        }
                                            }
                                        }
                                    } else {
                                        // v7.1.2 step3：助手回复也上玻璃气泡（MuseBubble
                                        // mine=false，card 玻璃底 + 高光描边）；markdown /
                                        // 长按菜单 / 左滑回复全部保持不变。
                                        // v6.2 左滑回复（Element X 结构），同自己消息。
                                        SwipeReplyContainer(
                                            Alignment.CenterStart,
                                            onReply = { startReply(message) },
                                        ) {
                                        Box(
                                            Modifier.fillMaxWidth()
                                                .padding(top = layout.topGapDp.dp, start = 6.dp, end = 6.dp),
                                        ) {
                                            @OptIn(ExperimentalFoundationApi::class)
                                            MuseBubble(
                                                mine = false,
                                                tail = layout.showTail,
                                                modifier = Modifier.combinedClickable(
                                                    onClick = {},
                                                    onLongClick = { menuOpen = true },
                                                ),
                                            ) {
                                                messageBody()
                                            }
                                            DrawerMenu(
                                                expanded = menuOpen,
                                                onDismiss = { menuOpen = false },
                                            ) {
                                                MuseMenuCard(tag = "chat:menu:copy") {
                                                    MenuActionRow(
                                                        label = "复制",
                                                        iconRes = R.drawable.ic_content_copy,
                                                        onClick = {
                                                            clipboard.setText(
                                                                androidx.compose.ui.text.AnnotatedString(message.text),
                                                            )
                                                            menuOpen = false
                                                        },
                                                    )
                                                }
                                                MuseMenuCard(tag = "chat:menu:quote") {
                                                    MenuActionRow(
                                                        label = "引用",
                                                        iconRes = R.drawable.ic_keyboard_return,
                                                        onClick = {
                                                            // v6.2：引用不再往输入框塞 `>` 原文，只挂
                                                            // replyToId + 摘要到输入栏上方的预览条。
                                                            startReply(message)
                                                            menuOpen = false
                                                        },
                                                    )
                                                }
                                                MuseMenuCard(tag = "chat:menu:delete") {
                                                    MenuActionRow(
                                                        label = "删除",
                                                        iconRes = R.drawable.ic_delete,
                                                        tint = palette.danger,
                                                        onClick = {
                                                            menuOpen = false
                                                            scope.launch { uiState.deleteMessageById(message.id) }
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                        }
                                    }
                                    // C3：自己消息的发送态行。SENDING 只是「已落盘等交出」，
                                    // FAILED 点按重试（仍断网就保持 FAILED）。
                                    if (mine && message.status != MessageStatus.SENT) {
                                        Row(
                                            Modifier.fillMaxWidth().padding(top = 2.dp),
                                            horizontalArrangement = Arrangement.End,
                                        ) {
                                            if (message.status == MessageStatus.SENDING) {
                                                Text(
                                                    "发送中…",
                                                    fontSize = 11.sp,
                                                    color = palette.faint,
                                                )
                                            } else {
                                                Text(
                                                    "发送失败，点按重试",
                                                    fontSize = 11.sp,
                                                    color = palette.danger,
                                                    modifier = Modifier
                                                        .clickable {
                                                            scope.launch {
                                                                uiState.retryMessage(message.id, connected)
                                                            }
                                                        }
                                                        .testTag("chat:retry"),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                // 反向列表：index 0 即最新消息；向上翻历史离开最新时才显示回底按钮。
                val awayFromLatest by remember {
                    derivedStateOf { listState.firstVisibleItemIndex > 2 }
                }
                JumpToBottom(
                    enabled = awayFromLatest && uiState.messages.isNotEmpty(),
                    onClicked = {
                        scope.launch { listState.animateScrollToItem(0) }
                    },
                    modifier = Modifier.align(Alignment.BottomEnd)
                        // v6.4：回底按钮悬浮在输入区上方（列表全屏后这里
                        // 不再是列表自己的底部，而是根 Box 的底部）。
                        // v6.8：显式跟随键盘高度（WindowInsets.ime）——键盘
                        // 弹起多少，按钮就抬多少，永远不躲进键盘后面。
                        .windowInsetsPadding(WindowInsets.ime)
                        .offset(y = -(120).dp)
                        .padding(end = 6.dp, bottom = 10.dp),
                )
        }

        // ── B4 断连横幅：玻璃面之下、聊天流之上；点横幅进隧道页，
        // 点「重试」重新检测连接（不贴原始错误，只给人话）。
        // v7.0 小任务8「隐藏主页警告」：只隐藏这条展示横幅（connected/
        // checking 状态数据、重试按钮入口、诊断与日志不受影响——顶栏微光点
        // 与副标题仍真实反映断连），不是掩盖故障本身。无断连时两种状态都
        // 不显示任何横幅（无假警告）。
        val homeWarningsHidden = appearance.settings.hideHomeWarnings
        if (!connected && !checking && !homeWarningsHidden) {
            val bannerShape = RoundedCornerShape(12.dp)
            Box(
                Modifier.align(Alignment.TopCenter)
                    .padding(top = 64.dp + WindowInsets.statusBars.asPaddingValues()
                        .calculateTopPadding() + 6.dp, start = 16.dp, end = 16.dp)
                    .fillMaxWidth()
                    .clip(bannerShape)
                    .background(palette.danger.copy(alpha = 0.12f), bannerShape)
                    .border(0.5.dp, palette.danger.copy(alpha = 0.35f), bannerShape)
                    .then(if (openTunnel != null) Modifier.clickable { openTunnel() } else Modifier)
                    .testTag("chat:disconnect-banner"),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "隧道未连接，消息暂时发不出去。检查备用机是否关了 VPN/代理。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.danger,
                        modifier = Modifier.weight(1f),
                    )
                    if (onRetryConnection != null) {
                        Text(
                            "重试",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            color = palette.danger,
                            modifier = Modifier
                                .clickable { onRetryConnection() }
                                .padding(start = 8.dp)
                                .testTag("chat:retry-connection"),
                        )
                    }
                }
            }
        }
        // 友好错误行（Controller.lastError）：只显示人话，不贴原始异常。
        // v7.0 小任务8：与断连横幅同口径——「隐藏主页警告」也隐藏这条展示行
        // （只隐藏展示；错误在 Controller 状态/诊断不受影响，点输入发送等
        // 真实故障行为照旧）。
        controller.lastError?.let { error ->
            if (!homeWarningsHidden) Text(
                error,
                style = MaterialTheme.typography.bodySmall,
                color = palette.danger,
                modifier = Modifier.align(Alignment.TopCenter)
                    .padding(top = 64.dp + WindowInsets.statusBars.asPaddingValues()
                        .calculateTopPadding() + 40.dp, start = 16.dp, end = 16.dp)
                    .fillMaxWidth()
                    .clickable { controller.clearError() },
            )
        }

        // ── v7.0 小任务8：首页状态卡（真实状态数据 + 定制外观）──
        // v7.1.3：默认折叠进顶栏 dock 胶囊（一条状态药丸，见 MinimalChatTopBar）。
        // 点药丸展开：状态卡从胶囊下缘滑出 + 弹簧缩放（0.92→1.0，iOS 桌面
        // 组件上下切换口径）；再点收起。未展开时完全不占位（AnimatedVisibility
        // 折叠态不参与布局），聊天列表首屏与 v7.0 小任务8 之前一致。
        // 展开态数据源零改动：connected/checking/会话/消息数同 v7.0 小任务8。
        // v7.1.1 修正：展开卡顶距 64dp→104dp（避开顶栏胶囊下缘）。
        // v7.1.2 step2a2：改为自适应——顶距 = 顶栏胶囊实测高度 + topMargin
        // + 4dp 呼吸间距（顶部 ~10px 级间距随设备/状态栏/dock 开关变化），
        // 移除固定 104dp（MIX4 与胶囊重叠、Mi10 又离得太远，两头翻车）。
        // statusCardTopPad 定义在状态卡状态区（顶部），量高在下方 MinimalChatTopBar。
        AnimatedVisibility(
            visible = statusCardExpanded,
            enter = slideInVertically(
                initialOffsetY = { -it / 2 },
                animationSpec = spring(
                    dampingRatio = foldSpringSpec().dampingRatio,
                    stiffness = foldSpringSpec().stiffness,
                ),
            ) + fadeIn(
                animationSpec = spring(
                    dampingRatio = foldSpringSpec().dampingRatio,
                    stiffness = foldSpringSpec().stiffness,
                ),
            ),
            exit = slideOutVertically(
                targetOffsetY = { -it / 2 },
                animationSpec = spring(
                    dampingRatio = foldSpringSpec().dampingRatio,
                    stiffness = foldSpringSpec().stiffness,
                ),
            ) + fadeOut(
                animationSpec = spring(
                    dampingRatio = foldSpringSpec().dampingRatio,
                    stiffness = foldSpringSpec().stiffness,
                ),
            ),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .zIndex(1f)
                .testTag("home:status-card-fold"),
        ) {
            HomeStatusCard(
                settings = appearance.settings,
                connected = connected,
                checking = checking,
                sessionTitle = controller.activeSessionTitle,
                messageCount = uiState.messages.size,
                modifier = Modifier
                    .padding(top = statusCardTopPad, start = 16.dp, end = 16.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = statusCardScale
                        scaleY = statusCardScale
                        // 缩放锚点=顶缘：卡从胶囊位置「长出来」，不是从中心散开。
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
                    }
                    .testTag("home:status-card"),
            )
        }

        // ── L2 覆盖层：顶栏玻璃胶囊 + 底部输入区玻璃胶囊，悬浮在聊天流上。
        MinimalChatTopBar(
            title = controller.activeSessionTitle,
            subtitle = when {
                checking -> "连接中…"
                !connected -> "Muse离线"
                uiState.mode == ChatMode.DIRECT -> "Muse在线"
                else -> "Muse在线 · 接待员接待中"
            },
            statusOk = if (checking) null else connected,
            onOpenDrawer = onOpenDrawer,
            onBack = onBack,
            onNewChat = onNewChat ?: { controller.newSession(); Unit },
            statusCardExpanded = statusCardExpanded,
            onToggleStatusCard = ::toggleStatusCard,
            // v7.1.2 step2a2：量出顶栏（状态栏带 + dock 胶囊）真实高度，
            // 展开状态卡顶距据此自适应，不再固定 104dp。
            modifier = Modifier.onSizeChanged { topBarHeightPx = it.height },
        )
        Column(
            Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                // v6.9 悬浮底栏几何：悬浮左右留边悬空，通栏贴左右屏边。
                .padding(horizontal = bottomBarGeometry(appearance.settings.floatBottomBar).horizontalMarginDp.dp)
                .navigationBarsPadding()
                .imePadding()
                .animateContentSize(),
        ) {
            uiState.previewLabel?.let {
                Text(
                    "正在发送$it…",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.subText,
                    modifier = Modifier.padding(top = 8.dp, start = 8.dp),
                )
            }
            AnimatedVisibility(
                visible = uiState.panelOpen,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                AttachPanel(
                    onCamera = { uiState.closePanel(); cameraPicker.launch(null) },
                    onGallery = { uiState.closePanel(); galleryPicker.launch("image/*") },
                    onFile = { uiState.closePanel(); filePicker.launch("*/*") },
                )
            }
            // 后台任务胶囊（规范 §4）：有影子屏后台任务时才出现，
            // 与「正在输入…」提示同区，平时隐藏。
            if (backgroundTaskText != null) {
                BackgroundTaskCapsule(
                    text = backgroundTaskText,
                    onStop = onStopBackgroundTask,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            // v6.2 回复预览条：独立于输入框，带关闭；只挂 replyToId +
            // 摘要，不往输入框塞 `>` 原文。
            pendingReply?.let { reply ->
                ReplyPreviewBar(
                    senderLabel = reply.senderLabel,
                    summary = reply.summary,
                    onClose = { pendingReply = null },
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            // v6.1：流式展开中不另挂「正在输入…」提示行——停止键
            // 已在输入栏里（替代发送键），提示是冗余状态尾巴。
            MuseChatInput(
                value = uiState.text,
                onValueChange = { uiState.setText(it) },
                placeholder = "消息",
                attachPanelOpen = uiState.panelOpen,
                onToggleAttach = { uiState.togglePanel() },
                onSend = { sendText(uiState.text) },
                modifier = Modifier.fillMaxWidth().padding(
                    top = 6.dp,
                    bottom = bottomBarGeometry(appearance.settings.floatBottomBar).bottomMarginDp.dp,
                ),
                streaming = controller.isStreaming,
                onStop = { controller.stopStreaming() },
            )
        }
    }
}

/**
 * 极简顶栏（商业级规范 §3）：左侧抽屉按钮 + 当前会话标题 / 隧道微光点
 * + 一句话状态副标题 + 右侧新建对话。搜索与模式切换不在顶栏，在抽屉
 * 里（流 2）。汉堡图标手绘三横——drawable 里没有 ic_menu，不新增资源文件。
 * onOpenDrawer 未传时退回返回键（抽屉未接线前的过渡），都没有则留空。
 */
@Composable
private fun MinimalChatTopBar(
    title: String,
    subtitle: String?,
    statusOk: Boolean?,
    onOpenDrawer: (() -> Unit)?,
    onBack: (() -> Unit)?,
    onNewChat: () -> Unit,
    // v7.1.3 状态卡折叠 dock 胶囊：展开态与点按切换回调由 AiChatScreen
    // 持有传入（药丸与状态卡分离在两个 composable，状态单源）。
    statusCardExpanded: Boolean = false,
    onToggleStatusCard: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalMuseAppearance.current.palette
    val appearance = LocalMuseAppearance.current
    // v7.1.1：顶部 Muse在线状态栏 = 巨大悬浮玻璃胶囊（iPhone Dock 底栏风格）。
    // 状态栏带（真实高斯模糊）仍垫在 zIndex 0 不变；胶囊本体从「通屏玻璃条」
    // 改为悬浮大胶囊：statusBarsPadding 在胶囊内——状态栏 inset 只给胶囊
    // 文字留间距，胶囊玻璃面从状态栏下缘开始悬浮（dockTopBarGeometry）。
    // v7.0.2 截图问题1（材质统一）：状态栏带改走与顶/底胶囊同一套
    // LiquidGlassBox 液态玻璃材质（Haze 模糊 + frosted 遮罩 + 半透 tint，
    // 见 DesignSystem.MuseStatusBarBlurBar 实现注释），不再自挂第二套
    // 高斯模糊/遮罩参数——截图上「玻璃胶囊 + 高斯模糊带」两种材质割裂
    // 消失，状态栏区域与胶囊是同一种玻璃。
    MuseStatusBarBlurBar(Modifier.fillMaxWidth().zIndex(0f))
    val dockGeo = dockTopBarGeometry(appearance.settings.dockStyleTopBar)
    LiquidGlassBox(
        shape = RoundedCornerShape(dockGeo.cornerRadiusDp.dp),
        // v6.4 L2：顶栏胶囊层压在聊天流之上（L0 画布 < L1 列表/气泡 < L2 胶囊）。
        // 根 Box 全屏后这里是一个 BoxScope 子项，TopStart 对齐为默认；
        // zIndex 1 = L2 玻璃胶囊层（L1 聊天流 0f 之上，L3 抽屉 3f 之下）。
        modifier = modifier.fillMaxWidth().zIndex(1f)
            // v7.0.2 截图问题2（手势区横线）：手势导航 inset 由本胶囊
            // 自己吸收（navigationBarsPadding 在胶囊内），不再在输入胶囊
            // 之外再垫一层——之前两层各吸收一次 inset，输入胶囊下缘多出
            // 一条可见横线。
            .padding(
                start = dockGeo.horizontalMarginDp.dp,
                end = dockGeo.horizontalMarginDp.dp,
                top = dockGeo.topMarginDp.dp,
                bottom = dockGeo.gestureInsetOverlapDp.dp,
            ),
    ) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding()
            // v7.1.1 悬浮大胶囊：内部横向 8dp（外层已有 12dp 悬浮边距）、
            // 纵向 6dp（由 10dp 收紧，缩小 dock 高度）。
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onOpenDrawer != null) {
            IconButton(
                onClick = onOpenDrawer,
                modifier = Modifier.testTag("chat:open-drawer"),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.Start,
                ) {
                    repeat(3) {
                        Box(
                            Modifier.size(width = 18.dp, height = 2.dp)
                                .clip(RoundedCornerShape(50))
                                .background(palette.text),
                        )
                    }
                }
            }
        } else if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(
                    painterResource(R.drawable.ic_arrow_back),
                    contentDescription = "返回",
                    tint = palette.text,
                )
            }
        } else {
            Spacer(Modifier.size(12.dp))
        }
        // v6.5：菜单/返回按钮与标题之间的自然间距——IconButton 自带 12dp
        // 视觉边距，这里再加 6dp，标题不再贴着汉堡图标。
        Spacer(Modifier.size(6.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text,
                    // v7.1.1：标题占满剩余宽度且超长省略，防挤压右侧新建按钮。
                    // 原标题 Row 内 statusOk 绿点光晕 Box 已删除（与状态药丸
                    // 内 9dp 绿点重复重叠），药丸绿点保留。
                    modifier = Modifier.weight(1f, fill = false),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = palette.subText,
                    maxLines = 1,
                )
            }
        }
        // ── v7.1.3 状态卡折叠 dock 胶囊：状态药丸 ──
        // 折叠态时节点状态收在这枚药丸里（真实状态一句话，dockStatusPillLabel
        // 纯函数文案）；点药丸切换状态卡展开/折叠（触感分档、弹簧动画，
        // 见 AiChatScreen 顶部状态区注释）。展开态药丸给 accent 底色高亮 +
        // 箭头翻转 180°（animateFloatAsState 同一弹簧口径），iOS 组件
        val pillExpanded = statusCardExpanded
        val pillArrow by animateFloatAsState(
            targetValue = if (pillExpanded) 180f else 0f,
            animationSpec = spring(
                dampingRatio = foldSpringSpec().dampingRatio,
                stiffness = foldSpringSpec().stiffness,
            ),
            label = "statusPillArrow",
        )
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(
                    if (pillExpanded) palette.accent.copy(alpha = 0.22f)
                    else palette.text.copy(alpha = 0.08f),
                    RoundedCornerShape(50),
                )
                .border(
                    0.5.dp,
                    if (pillExpanded) palette.accent.copy(alpha = 0.45f)
                    else palette.text.copy(alpha = 0.15f),
                    RoundedCornerShape(50),
                )
                .clickable { onToggleStatusCard?.invoke() }
                .padding(horizontal = 10.dp, vertical = 5.dp)
                .testTag("chat:status-pill"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(9.dp).clip(CircleShape).background(
                    // MinimalChatTopBar 只有 statusOk（null=checking）口径：
                    // null → faint（连接中）、true → ok、false → danger，
                    // 与状态卡/副标题同一状态源，不另拉数据。
                    when (statusOk) {
                        null -> palette.faint
                        true -> palette.ok
                        else -> palette.danger
                    },
                    CircleShape,
                ),
            )
            Spacer(Modifier.size(5.dp))
            Text(
                dockStatusPillLabel(checking = statusOk == null, connected = statusOk == true, expanded = pillExpanded),
                style = MaterialTheme.typography.labelMedium,
                color = if (pillExpanded) palette.text else palette.subText,
                maxLines = 1,
            )
            Spacer(Modifier.size(3.dp))
            Text(
                "▾",
                style = MaterialTheme.typography.labelMedium,
                color = palette.subText,
                modifier = Modifier.graphicsLayer { rotationZ = pillArrow },
            )
        }
        IconButton(
            onClick = onNewChat,
            modifier = Modifier.testTag("chat:new-chat"),
        ) {
            Icon(
                painterResource(R.drawable.ic_edit),
                contentDescription = "新建对话",
                tint = palette.text,
            )
        }
    }
    }
    // v7.0.2 截图问题2（手势区横线）：dock 悬浮胶囊下缘不再额外垫一层
    // 手势导航条高度的可见面——之前输入胶囊之外还有一层吸收 inset 的
    // 带（截图上多出的一道横线）。这里只补一个无绘制的透明间距，给
    // 聊天列表底部留手势区呼吸位，同时保持单层胶囊。
    Spacer(
        Modifier
            .fillMaxWidth()
            .height(dockGeo.gestureInsetOverlapDp.dp)
            .zIndex(0.5f),
    )
}

/**
 * 后台任务状态胶囊（规范 §4 预留位）：输入栏上方、与「正在输入…」
 * 提示同区；平时隐藏，有影子屏后台任务时出现。单行圆角胶囊：
 * 状态点 + 文案 + 右侧「停止」按钮。影子屏任务方后续只传文案与
 * 停止回调，不另起状态条、不抢前台焦点。
 */
@Composable
fun BackgroundTaskCapsule(
    text: String,
    onStop: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val palette = LocalMuseAppearance.current.palette
    // v6.2：停止键给一记轻触（系统触感关/省电模式时静默，见 Haptics.kt）。
    val haptic = rememberMuseHaptics()
    val shape = RoundedCornerShape(50)
    Row(
        modifier.fillMaxWidth()
            .clip(shape)
            // v6.4：深色胶囊不透明 + 1dp 淡亮描边（L2 胶囊），浅色沿用原半透卡片。
            .background(
                palette.card.copy(alpha = museCardFillAlpha(palette.dark, palette.cardAlpha, 0.6f, palette.glass)),
                shape,
            )
            .border(1.dp, palette.outline.copy(alpha = if (palette.dark) 1f else 0.6f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("chat:background-task"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(8.dp).clip(CircleShape).background(palette.accent, CircleShape),
        )
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = palette.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onStop != null) {
            Text(
                "停止",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = palette.danger,
                modifier = Modifier.clickable { haptic(); onStop() }
                    .testTag("chat:background-task:stop"),
            )
        }
    }
}

/**
 * 图片消息解码（C3）：IO 线程 + inSampleSize 降采样到 ≤1080px 长边，
 * 替代原来 remember 里主线程全尺寸解码（竖长截图/大图有 OOM 隐患）。
 */
private suspend fun decodeChatImage(file: File, maxDimPx: Int = 1080): Bitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (bounds.outWidth / sample > maxDimPx || bounds.outHeight / sample > maxDimPx) sample *= 2
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        }.getOrNull()
    }

/**
 * v7.0 小任务8：首页状态卡（真实状态 + 定制外观）。
 *
 * 数据只来自既有状态源，不编造：连接（connected/checking 参数，RootUi
 * ClientState 投影）、会话标题与消息条数（ChatController/ChatUiState）。
 * - 「显示完整状态」开 = 标题 + 会话 + 连接 + 消息数四项明细；
 *   关 = 只留连接一行（精简）。
 * - 背景图（homeStatusCardImage）走 statusCardImageBitmap（私有目录
 *   files/appearance/ 降采样缓存，app 与设置页预览同一路径）；与卡片
 *   不透明度/背景模糊/遮罩不冲突：图上叠深色渐变遮罩保证文字可读。
 * - 贴纸（homeStatusStickers ≤ HOME_STATUS_STICKER_MAX）以「药丸」排在
 *   卡片底部、FlowRow 式换行，不遮挡状态文字关键信息。
 * - 文案走 settings.customText（空覆盖/超长回退默认，resolveCustomText 纯函数）。
 */
@Composable
internal fun HomeStatusCard(
    settings: ThemeSettings,
    connected: Boolean,
    checking: Boolean,
    sessionTitle: String,
    messageCount: Int,
    modifier: Modifier = Modifier,
) {
    val palette = LocalMuseAppearance.current.palette
    val cardAlpha = museCardFillAlphaV70(palette.dark, palette.cardAlpha, settings.blur, palette.glass, settings.cardOpacity)
    val context = LocalContext.current
    // 状态卡背景图（与设置页预览同一 statusCardImageBitmap 路径 + 缓存）。
    val bgBitmap = remember(settings.homeStatusCardImage) {
        if (settings.homeStatusCardImage.isBlank()) null
        else statusCardImageBitmap(context, settings.homeStatusCardImage)
    }
    val statusText = when {
        checking -> "连接中"
        connected -> "在线"
        else -> "离线"
    }
    val statusColor = when {
        checking -> palette.faint
        connected -> palette.ok
        else -> palette.danger
    }
    // v7.1.1：HomeStatusCard 原非 LiquidGlassBox，外包一层液态玻璃（同圆角），
    // 与顶栏/输入栏材质统一；内部背景图/贴纸/半透明卡片底保持原样。
    LiquidGlassBox(
        shape = RoundedCornerShape(palette.defaultRadius.dp),
        modifier = modifier,
    ) {
        Box(Modifier.clip(RoundedCornerShape(palette.defaultRadius.dp))) {
        if (bgBitmap != null) {
            Image(
                bitmap = bgBitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
            // 文字可读性遮罩：图上叠深色渐变（等效处理，与卡片不透明度/
            // 背景模糊/遮罩口径不冲突——那些作用于 App 背景层，这张卡是
            // 局部叠层）。
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.55f)),
                    ),
                ),
            )
        }
        Column(
            Modifier
                .background(palette.card.copy(alpha = if (bgBitmap != null) 0.35f else cardAlpha))
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    settings.customText("节点状态"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(Modifier.size(9.dp).clip(CircleShape).background(statusColor, CircleShape))
                Spacer(Modifier.size(6.dp))
                Text(statusText, style = MaterialTheme.typography.bodyMedium, color = statusColor)
            }
            if (settings.showFullStatus) {
                Spacer(Modifier.size(6.dp))
                StatusDetailLine("会话", sessionTitle.ifBlank { "默认会话" }, palette.text)
                StatusDetailLine("消息", "$messageCount 条", palette.text)
            }
        }
        // 贴纸层：卡片底部药丸（最多 5 个，换行流式布局，不遮状态文字）。
        // SubcomposeLayout：先逐个 subcompose+measure 药丸，算出流式换行
        // 位置，底部锚定（贴卡片底缘，与状态文字不重叠——状态文字在上方）。
        if (settings.homeStatusStickers.isNotEmpty()) {
            val stickers = settings.homeStatusStickers
            androidx.compose.ui.layout.SubcomposeLayout { constraints ->
                val hSpace = 6.dp.roundToPx()
                val vSpace = 6.dp.roundToPx()
                val bottomPad = 8.dp.roundToPx()
                val placeables = stickers.mapIndexed { i, s ->
                    subcompose(i) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(palette.accent.copy(alpha = 0.20f))
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                s,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
                }.map { it.first() }
                var x = 0
                var y = 0
                var rowHeight = 0
                val placed = mutableListOf<Triple<Int, Int, Int>>()
                placeables.forEachIndexed { i, p ->
                    if (x + p.width > constraints.maxWidth && x > 0) {
                        x = 0; y += rowHeight + vSpace; rowHeight = 0
                    }
                    placed.add(Triple(i, x, y))
                    x += p.width + hSpace
                    rowHeight = maxOf(rowHeight, p.height)
                }
                val contentHeight = if (placed.isEmpty()) 0 else y + rowHeight
                val baseY = (constraints.maxHeight - contentHeight - bottomPad).coerceAtLeast(0)
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placed.forEach { (i, px, py) -> placeables[i].place(px, baseY + py) }
                }
            }
        }
        }
    }
}

/** 状态卡完整状态明细行（label: value）。 */
@Composable
private fun StatusDetailLine(label: String, value: String, color: Color) {
    Row {
        Text(
            "$label：",
            style = MaterialTheme.typography.bodySmall,
            color = LocalMuseAppearance.current.palette.subText,
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
