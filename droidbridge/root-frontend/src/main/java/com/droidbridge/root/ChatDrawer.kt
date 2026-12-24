package com.droidbridge.root

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.droidbridge.ui.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * 历史会话抽屉（商业规范 §2/§3，流 2；v6.3 液态玻璃）：
 * ModalNavigationDrawer，宽 300dp。抽屉是一整块液态玻璃面板，盖在聊天页
 * 之上：左/上贴屏边无缝隙，左侧方角、右侧 16dp 圆角 + 细高光边；
 * 玻璃直通屏幕顶/底，statusBarsPadding/navigationBarsPadding 只给内容留
 * 间距，状态栏区域没有任何独立底色条。非玻璃主题退回与聊天页同一地面。
 * 自上而下：标题行（Muse + 隧道状态点）、搜索框、会话列表
 * （标题 + 最近时间；点选切换、长按菜单重命名/删除）、新建对话、
 * 模式切换（接待员/直通 Muse）、外观切换（跟随系统/浅色/深色）、
 * 底部清空当前会话（危险确认）、设置、“连接与诊断”入口。
 *
 * v6.5 零鬼影抽屉：玻璃材质（LiquidGlassBox panel=true）= Haze 22..40dp 真
 * 模糊 + frosted 提亮遮罩 + 半透 tint 三层串联，残余透过率 < 6%——文字
 * 在玻璃后只剩柔光，不再有锐利轮廓鬼影；抽屉外再叠一层随开合动画渐入的
 * 平滑暗/浅 scrim，把主聊天压到「看得见但不读得进去」，半开时也不与
 * 聊天文字抢视线。菜单项仍是独立圆角卡片 + 间距。
 *
 * 只用 [ChatController] 的公开 API 切换/新建/删除/刷新会话。
 * 重命名没有 Controller 方法：复用锁文件 ChatPorts.kt 里既有的公开
 * [FileChatSessionRepository] 把新标题写回 sessions.json，再调
 * controller.refreshSessions() 刷新；锁文件本身一字未动。如统筹方
 * 希望收进 Controller，加一个 renameSession() 即可替换此处。
 * 主会话（云端同步）不可重命名、不可删除，与会话列表页行为一致。
 */

/** 抽屉面板形状：四角统一圆角（玻璃高光描边沿四缘）。 */
private val DrawerShape = RoundedCornerShape(
    topStart = 16.dp, bottomStart = 16.dp, topEnd = 16.dp, bottomEnd = 16.dp,
)

/** 抽屉外壳：由 PrivateChannelScreen 挂在 AiChatScreen 外层，抽屉状态记在那里。
 * [themeSettings] 必须传 RootUi 的那一份——抽屉自己再 new 一份
 * ThemeSettings 会读同一份 SharedPreferences 却各持一份 snapshot state，
 * 抽屉里切换主题后 App 的 MuseThemeProvider 收不到重组；不传时才回退自建
 * （仅遗留的 PrivateChannel 直达路由）。 */
@Composable
fun ChatDrawer(
    drawerState: DrawerState,
    controller: ChatController,
    connected: Boolean,
    themeSettings: ThemeSettings? = null,
    openSettings: (() -> Unit)? = null,
    openDiagnostics: (() -> Unit)? = null,
    openTunnel: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val dark = LocalMuseAppearance.current.palette.dark
    // 单一主题状态源：抽屉面板（L3）与内部对话框的底色也在同一份外观里，
    // 浅/深切换时整体一次重组，不留旧色块。
    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                // v6.2：左侧贴屏边方角（默认 large 圆角会在左上留出三角缺口）、
                // 右侧统一收敛 16dp 圆角；不留默认四角圆角割裂地面。
                drawerShape = DrawerShape,
                // v6.1：容器透明，地面由内容自己铺（见 ChatDrawerContent），
                // 不再用 palette.card 实色块与聊天页割裂。
                drawerContainerColor = Color.Transparent,
                drawerTonalElevation = 0.dp,
                // v6.3：sheet 自身不吃系统栏 insets——玻璃面板自己通到屏幕顶/底，
                // 内容在玻璃内用 statusBarsPadding/navigationBarsPadding 留间距；
                // 默认 insets 会在面板顶端留出一条地面缺口。
                windowInsets = WindowInsets(0, 0, 0, 0),
                // v6.4：L3 抽屉整块面板高于聊天页与 L2 顶/底胶囊
                //（层级：L0 画布 < L1 聊天流 < L2 玻璃胶囊 1f < L3 抽屉 3f）。
                modifier = Modifier.zIndex(3f),
            ) {
                // v7.1.4 转场减负：抽屉完全关闭时不组合整面板（40dp Haze
                // 玻璃常驻是转场卡顿来源之一）；打开/关闭动画中 target/current
                // 任一为 Open 即组合，动画不缺帧。
                if (drawerState.currentValue == DrawerValue.Closed &&
                    drawerState.targetValue == DrawerValue.Closed
                ) {
                    Box(Modifier.width(300.dp).fillMaxHeight())
                } else key(dark) {
                    // 主题深浅切换后重开抽屉强制新建玻璃组合，
                    // 不残留旧主题的 frost/mask。
                    ChatDrawerContent(
                        drawerState = drawerState,
                        controller = controller,
                        connected = connected,
                        themeSettings = themeSettings,
                        openSettings = openSettings,
                        openDiagnostics = openDiagnostics,
                        openTunnel = openTunnel,
                    )
                }
            }
        },
        // v6.5 平滑遮罩：深色 0.62 / 浅色 0.48（中性黑/白雾面），随抽屉
        // 开合由 M3 自带动画渐入，把主聊天压暗到「看得见但不读得进去」，
        // 抽屉半开时也不会与聊天文字抢视线。配合抽屉玻璃面 22..40dp 真
        // 模糊 + frosted 遮罩，主聊天文字锐度被压到「不成字」级别。
        scrimColor = museDrawerScrimColor(dark),
        content = content,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatDrawerContent(
    drawerState: DrawerState,
    controller: ChatController,
    connected: Boolean,
    themeSettings: ThemeSettings?,
    openSettings: (() -> Unit)?,
    openDiagnostics: (() -> Unit)?,
    openTunnel: (() -> Unit)?,
) {
    val palette = LocalMuseAppearance.current.palette
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // 单一主题状态源：优先用 RootUi 传下来的实例；未传（遗留直达路由）
    // 才自建一份。抽屉里的模式/主题切换都走这一份，设置页与 ColorScheme
    // 读的是同一份，切换实时生效。
    val settings = themeSettings ?: rememberThemeSettings()
    val haptic = rememberMuseHaptics()
    var query by remember { mutableStateOf("") }
    var menuSession by remember { mutableStateOf<ChatSession?>(null) }
    var sessionToRename by remember { mutableStateOf<ChatSession?>(null) }
    var sessionToDelete by remember { mutableStateOf<ChatSession?>(null) }
    var sessionToClear by remember { mutableStateOf(false) }

    // 抽屉打开时刷新清单与标题/条数（IO 线程算好，组合里不读盘）。
    // v6.8 键盘 bug 二：抽屉打开（含边缘手势拉开）时收起输入法——玻璃
    // 面板盖住输入栏，键盘不收会顶住抽屉底部按钮。
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            keyboard?.hide()
            controller.refreshSessionsAndCounts()
        }
    }

    val sessions = controller.sessions
    val filtered = remember(query, sessions) {
        val q = query.trim()
        if (q.isEmpty()) sessions
        else sessions.filter { controller.sessionTitle(it).contains(q, ignoreCase = true) }
    }
    val closeDrawer: () -> Unit = { scope.launch { drawerState.close() } }

    // v6.3：抽屉是整块液态玻璃面板（LiquidGlassBox），盖在聊天页之上；
    // 左/上贴屏边无缝隙，左侧方角、右侧 16dp 圆角 + 1dp 细高光边。
    // v6.5：panel=true——Haze 22..40dp 真模糊 + frosted 提亮遮罩 + 半透
    // tint 三层串联（残余 < 6%），半开/全开都不透出底下聊天文字；
    // 非玻璃主题退回 L3 不透明表面色，不再是地面渐变。
    LiquidGlassBox(
        shape = DrawerShape,
        fallback = LiquidGlassFallback.Ground,
        panel = true,
        panelBlur = true,
        modifier = Modifier.width(300.dp).fillMaxHeight().zIndex(3f),
    ) {
    // v7.0 小任务6 抽屉层级隔离：挡字遮罩盖在玻璃三层（Haze 模糊 → frosted
    // 提亮遮罩 → 半透 tint）之上、抽屉内容之下——模糊残余 + frosted 之后
    // 再压 museDrawerPanelMaskAlpha 一层（v7.1.1 口径：深 0.45 / 浅 0.35，
    // 按用户 v7.1.1 要求调浅以透出流光）；fillMaxSize 随玻璃面板，不另起
    // 渲染层。
    val panelPalette = LocalMuseAppearance.current.palette
    Box(
        Modifier.fillMaxSize()
            .background(panelPalette.bgBottom.copy(alpha = museDrawerPanelMaskAlpha(panelPalette.dark))),
    )
    Column(
        Modifier.fillMaxSize()
            .statusBarsPadding().navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        // 标题行：Muse + 隧道状态点。
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Muse",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = palette.text,
            )
            Spacer(Modifier.size(8.dp))
            Box(
                Modifier.size(9.dp).clip(CircleShape)
                    .background(if (connected) palette.ok else palette.danger, CircleShape),
            )
            Spacer(Modifier.weight(1f))
            Text(
                if (connected) "已连接" else "未连接",
                style = MaterialTheme.typography.labelMedium,
                color = palette.subText,
            )
        }

        // 搜索框：无硬边框的圆角浅底 + BasicTextField（不用 OutlinedTextField 外观）。
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(palette.subText.copy(alpha = 0.10f))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_search),
                contentDescription = null,
                tint = palette.faint,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(8.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(
                        "搜索会话",
                        color = palette.faint,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = palette.text,
                        fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                    ),
                    cursorBrush = SolidColor(palette.accent),
                    modifier = Modifier.fillMaxWidth().testTag("drawer:search"),
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        // 会话列表：标题 + 最近时间；点选切换并收起抽屉；长按出重命名/删除菜单。
        // 顶部/底部越界带阻尼回弹（museBounceOverscroll），行增减有位移动画。
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().museBounceOverscroll(),
            // v6.4：会话行之间 4dp，选中行是独立 accent 圆角卡片，不再是连成一片的色带。
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(filtered, key = { it.id }) { session ->
                val isMain = session.id == MAIN_SESSION_ID
                val isActive = session.id == controller.activeSessionId
                val title = controller.sessionTitle(session)
                val subtitle = if (isMain) {
                    "云端同步"
                } else {
                    val ts = session.updatedAt.takeIf { it > 0 } ?: session.createdAt
                    relativeSessionTime(ts)
                }
                Box(Modifier.animateItem()) {
                    // v7.1.2 step3：会话行玻璃按压反馈——combinedClickable
                    // 的 interactionSource 共用给 museGlassPress，
                    // 点击/长按菜单行为不变。
                    val sessionPress = remember { MutableInteractionSource() }
                    Row(
                        Modifier.fillMaxWidth()
                            .museGlassPress(sessionPress)
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                if (isActive) palette.accent.copy(alpha = 0.12f)
                                else Color.Transparent,
                            )
                            .combinedClickable(
                                interactionSource = sessionPress,
                                indication = null,
                                onClick = {
                                    controller.selectSession(session.id)
                                    closeDrawer()
                                },
                                onLongClick = { if (!isMain) menuSession = session },
                            )
                            .testTag("drawer:session:${session.id}")
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                    color = palette.text,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (isActive) {
                                    Text(
                                        "  当前",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = palette.accent,
                                    )
                                }
                            }
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.subText,
                            )
                        }
                    }
                    // 长按菜单：主会话没有（不可重命名/删除）。
                    // v6.4：菜单项拆成独立圆角卡片 + 6dp 间距（见 MuseMenuCard），
                    // 不再是一整块深色面板上贴三行文字。
                    DrawerMenu(
                        expanded = menuSession?.id == session.id,
                        onDismiss = { menuSession = null },
                    ) {
                        MuseMenuCard(tag = "drawer:rename") {
                            MenuActionRow(
                                label = "重命名",
                                iconRes = R.drawable.ic_edit,
                                onClick = {
                                    menuSession = null
                                    sessionToRename = session
                                },
                            )
                        }
                        MuseMenuCard(tag = "drawer:delete") {
                            MenuActionRow(
                                label = "删除",
                                iconRes = R.drawable.ic_delete,
                                tint = palette.danger,
                                onClick = {
                                    menuSession = null
                                    sessionToDelete = session
                                },
                            )
                        }
                    }
                }
            }
            if (filtered.isEmpty()) {
                item {
                    Text(
                        if (query.isBlank()) "暂无会话" else "没有匹配的会话",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.faint,
                        modifier = Modifier.padding(vertical = 16.dp, horizontal = 12.dp),
                    )
                }
            }
        }

        // 新建对话。
        // v7.1.2 step3：新建对话胶囊玻璃按压反馈（行为不变）。
        val newSessionPress = remember { MutableInteractionSource() }
        Row(
            Modifier.fillMaxWidth().museGlassPress(newSessionPress)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.accent.copy(alpha = 0.12f))
                .clickable(
                    interactionSource = newSessionPress,
                    indication = null,
                ) {
                    controller.newSession()
                    closeDrawer()
                }
                .testTag("drawer:new")
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_add),
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.size(12.dp))
            Text(
                "新建对话",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = palette.accent,
            )
        }
        Spacer(Modifier.height(12.dp))

        // 模式切换：接待员 / 直通 Muse（经 controller.chat.setMode 落盘）。
        Text(
            "模式",
            style = MaterialTheme.typography.labelMedium,
            color = palette.subText,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
        )
        MuseSegmentedToggle(
            options = listOf(ChatMode.RECEPTIONIST.label, "Muse"),
            selectedIndex = if (controller.chat.mode == ChatMode.DIRECT) 1 else 0,
            onSelect = { index ->
                scope.launch { controller.chat.setMode(ChatMode.entries[index]) }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        // 外观（规范 §3：主题切换在抽屉里）：跟随系统 / 浅色 / 深色，
        // 点按循环切换；细切换去「设置 → 外观」。
        Text(
            "外观",
            style = MaterialTheme.typography.labelMedium,
            color = palette.subText,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
        )
        // v7.1.2 step3：外观切换胶囊玻璃按压反馈（行为不变）。
        val themePress = remember { MutableInteractionSource() }
        Row(
            Modifier.fillMaxWidth().museGlassPress(themePress)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.subText.copy(alpha = 0.10f))
                .clickable(
                    interactionSource = themePress,
                    indication = null,
                ) { haptic(); settings.cycleThemeMode() }
                .testTag("drawer:theme")
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_palette),
                contentDescription = null,
                tint = palette.subText,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.size(12.dp))
            Text(
                "主题：${settings.themeMode.label}",
                style = MaterialTheme.typography.bodyLarge,
                color = palette.text,
                modifier = Modifier.weight(1f),
            )
            Text(
                "切换",
                style = MaterialTheme.typography.labelMedium,
                color = palette.accent,
            )
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = palette.outline.copy(alpha = 0.35f))
        Spacer(Modifier.height(6.dp))

        // 清空当前会话：危险操作，先弹确认；主会话清空后云端看到的也是空文件。
        DrawerFooterRow(
            iconRes = R.drawable.ic_delete_sweep,
            label = "清空当前会话",
            tag = "drawer:clear",
            danger = true,
            onClick = { sessionToClear = true },
        )
        // 底部：设置入口（未接通时不出现，不留死按钮）与“连接与诊断”入口。
        // v6.2：「自动化任务」入口已下线，不再占抽屉底部。
        if (openSettings != null) {
            DrawerFooterRow(
                iconRes = R.drawable.ic_nav_settings,
                label = "设置",
                tag = "drawer:settings",
                onClick = {
                    closeDrawer()
                    openSettings()
                },
            )
        }
        if (openDiagnostics != null || openTunnel != null) {
            DrawerFooterRow(
                iconRes = R.drawable.ic_lan,
                label = "连接与诊断",
                tag = "drawer:diagnostics",
                onClick = {
                    closeDrawer()
                    (openDiagnostics ?: openTunnel)?.invoke()
                },
            )
        }
    }
    }

    // 重命名弹窗：文本框 + 保存（空标题不保存）。v6.3：玻璃对话框
    //（LiquidGlassDialog），与抽屉/顶栏同一材质；非玻璃主题退回不透明 M3 表面色。
    sessionToRename?.let { target ->
        var name by remember(target.id) { mutableStateOf(controller.sessionTitle(target)) }
        LiquidGlassDialog(
            onDismissRequest = { sessionToRename = null },
        ) {
            Text(
                "重命名会话",
                style = MaterialTheme.typography.titleLarge,
                color = palette.text,
            )
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(palette.subText.copy(alpha = 0.10f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = palette.text,
                        fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                    ),
                    cursorBrush = SolidColor(palette.accent),
                    modifier = Modifier.fillMaxWidth().testTag("drawer:rename:field"),
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = { sessionToRename = null }) {
                    Text("取消", color = palette.subText)
                }
                TextButton(
                    onClick = {
                        haptic()
                        val trimmed = name.trim()
                        sessionToRename = null
                        if (trimmed.isNotEmpty() && trimmed != controller.sessionTitle(target)) {
                            scope.launch {
                                val repo = FileChatSessionRepository(context)
                                repo.saveSessions(
                                    repo.loadSessions().map {
                                        if (it.id == target.id) it.copy(title = trimmed) else it
                                    },
                                )
                                controller.refreshSessions()
                            }
                        }
                    },
                    modifier = Modifier.testTag("drawer:rename:confirm"),
                ) { Text("保存", color = palette.accent) }
            }
        }
    }

    // 删除确认：复用 HomeUi.kt 的 DangerConfirmDialog；主会话到不了这里
    //（无长按菜单），controller.deleteSession 另有主会话保护。
    sessionToDelete?.let { target ->
        DangerConfirmDialog(
            title = "删除会话",
            body = "将删除「${controller.sessionTitle(target)}」的全部消息，无法恢复。",
            confirmLabel = "删除",
            onConfirm = { scope.launch { controller.deleteSession(target.id) } },
            onDismiss = { sessionToDelete = null },
        )
    }

    // 清空当前会话确认：删全部消息，不删会话本身。
    if (sessionToClear) {
        DangerConfirmDialog(
            title = "清空当前会话",
            body = "将删除「${controller.activeSessionTitle}」的全部消息，无法恢复。",
            confirmLabel = "清空",
            onConfirm = { scope.launch { controller.clearActiveSession() } },
            onDismiss = { sessionToClear = false },
        )
    }
}

/** 抽屉底部入口行：图标 + 文案，16dp 圆角；danger 行用危险色。 */
@Composable
private fun DrawerFooterRow(
    iconRes: Int,
    label: String,
    tag: String,
    onClick: () -> Unit,
    danger: Boolean = false,
) {
    val palette = LocalMuseAppearance.current.palette
    // v7.1.2 step3：抽屉底行玻璃按压反馈（行为不变）。
    val footerPress = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().museGlassPress(footerPress)
            .clip(RoundedCornerShape(16.dp))
            .clickable(
                interactionSource = footerPress,
                indication = null,
            ) { onClick() }
            .testTag(tag)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(iconRes),
            contentDescription = null,
            tint = if (danger) palette.danger else palette.subText,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.size(12.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (danger) palette.danger else palette.text,
        )
    }
}

/** 会话最近时间：刚刚 / x 分钟前 / x 小时前 / 昨天 / x 天前 / MM-dd。纯函数，可单测。 */
fun relativeSessionTime(ts: Long, now: Long = System.currentTimeMillis()): String {
    val diff = (now - ts).coerceAtLeast(0)
    return when {
        diff < 60_000L -> "刚刚"
        diff < 3_600_000L -> "${diff / 60_000L}分钟前"
        diff < 86_400_000L -> "${diff / 3_600_000L}小时前"
        diff < 172_800_000L -> "昨天"
        diff < 7 * 86_400_000L -> "${diff / 86_400_000L}天前"
        else -> SimpleDateFormat("MM-dd", Locale.CHINA).format(Date(ts))
    }
}

// ---- v6.4 菜单卡片（抽屉与聊天长按菜单共用）----

/**
 * 抽屉遮罩强度（纯函数，可单测）：v7.0 小任务6 提厚一档——深色 0.70、
 * 浅色 0.55（v6.5 是 0.62 / 0.48）。抽屉打开时主聊天内容不得透过抽屉
 * 区域显示（截图实证的透字路径）：scrim 盖在抽屉之外的主聊天上，与抽屉
 * 玻璃面板（blur 40dp + frosted + 挡字遮罩）配合——面板外「看得见但不读
 * 得进去」，面板内「只剩柔光斑」。深色下主聊天是近黑底 + 浅色字，浅色下
 * 是白底 + 深色字；两个方向的文字锐度都要被压到「不成字」。
 */
fun museDrawerScrimAlpha(dark: Boolean): Float = if (dark) 0.35f else 0.28f // v7.1.4 压薄，流光透出

/**
 * 抽屉遮罩颜色（纯函数，可单测）：深色 0.62 黑（顺带压暗残留亮块）、
 * 浅色 0.48 暖白（比纯黑柔、不脏浅色地面）。M3 ModalNavigationDrawer
 * 对 scrimColor alpha 动画渐入/渐出，这里是它的静止态端点。
 */
fun museDrawerScrimColor(dark: Boolean): Color =
    (if (dark) Color.Black else Color(0xFFFAF8F5)).copy(alpha = museDrawerScrimAlpha(dark))

// ---- v7.0 小任务6：抽屉层级隔离（底层聊天内容不得透过抽屉显示）----

/**
 * 抽屉面板挡字遮罩不透明度（纯函数，可单测）：v7.1.1 按用户要求回调为
 * 深色 0.45、浅色 0.35（原 v7.0 小任务6 提厚口径 0.80 / 0.66 过实，遮住
 * 了流光/壁纸）——半透明仍保留一层，让抽屉玻璃背后透出流光，同时与
 * frosted 提亮遮罩（museGlassFrostAlphaFor）+ 模糊串联压住底层文字：
 * 深色 ≈ (1-0.62)×(1-0.45)×(1-0.55) ≈ 9.4%（再乘模糊残余）；
 * 浅色 ≈ (1-0.715)×(1-0.35)×(1-0.72) ≈ 5.2%（再乘模糊残余）。
 * blur 关时由不透明 L3 退路兜底，不靠本遮罩挡字。
 */
fun museDrawerPanelMaskAlpha(dark: Boolean): Float = if (dark) 0.55f else 0.45f // v7.1.7 不透明毛玻璃不透字

/**
 * 抽屉层级隔离总透过率（纯函数，可单测）：模糊残余 × frosted 遮罩 ×
 * 面板挡字遮罩 × 半透 tint。blur 关（玻璃 SOLID 回退到不透明 L3 表面色）
 * 时透过率为 0——不透明实底是合法退路，半透透字不是。
 */
fun drawerIsolationResidual(
    blurResidual: Float,
    dark: Boolean,
): Float {
    val frost = museGlassFrostAlphaFor(panel = true, dark = dark)
    val mask = museDrawerPanelMaskAlpha(dark)
    val tint = museGlassTintAlphaFor(panel = true, dark = dark)
    return blurResidual * (1f - frost) * (1f - mask) * (1f - tint)
}

/** 菜单卡片不透明度（纯函数，可单测）：v7.1.2 step2 逐卡玻璃化——菜单卡片
 *  也是玻璃面（LiquidGlassBox 已包整块菜单），卡片底改成半透 card
 *  （深 0.60 / 浅 0.66，可读且透出玻璃地面），不再是深浅都 1.0 实块。
 *  零鬼影由外层 LiquidGlassBox(panel=true) 的 frosted 遮罩保证——
 *  drawerIsolationResidual 口径不变。 */
fun museMenuCardAlpha(dark: Boolean): Float = if (dark) 0.16f else 0.55f

/**
 * 菜单容器：v6.4 长按菜单是五个玻璃面之一（规范「glass on the long-press
 * menu」）——整块走 [LiquidGlassBox] 玻璃材质（Haze 模糊 + Kyant 折射/高光），
 * panel=true → 深色面板玻璃（frosted 遮罩 + 半透 tint，菜单文字零鬼影），
 * 非玻璃主题退回 L3 不透明表面色。菜单项之间 6dp，「一组独立圆角卡片」。
 */
@Composable
fun DrawerMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = shape,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        shadowElevation = 10.dp,
        modifier = Modifier.widthIn(min = 176.dp),
    ) {
        // 玻璃面（L3）：真正的液态玻璃，不再是不透明实色块。
        LiquidGlassBox(
            shape = shape,
            fallback = LiquidGlassFallback.OpaqueSurface,
            panel = true,
        ) {
            androidx.compose.foundation.layout.Column(
                Modifier.padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = content,
            )
        }
    }
}

/** 单张菜单卡片：10dp 圆角、L1 表面底、1dp 淡描边，吃掉整行点击。 */
@Composable
fun MuseMenuCard(
    tag: String,
    content: @Composable () -> Unit,
) {
    val appearance = LocalMuseAppearance.current
    val palette = appearance.palette
    val shape = RoundedCornerShape(10.dp)
    val fill = if (palette.dark) {
        palette.card.copy(alpha = museMenuCardAlpha(true))
    } else {
        palette.card.copy(alpha = museMenuCardAlpha(false))
    }
    Box(
        Modifier.fillMaxWidth().clip(shape)
            .background(fill, shape)
            .border(1.dp, palette.outline.copy(alpha = 0.5f), shape)
            .testTag(tag),
    ) { content() }
}

/** 菜单行：图标 + 文案，48dp 高，整行可点。 */
@Composable
fun MenuActionRow(
    label: String,
    iconRes: Int,
    onClick: () -> Unit,
    tint: Color? = null,
) {
    val palette = LocalMuseAppearance.current.palette
    val color = tint ?: palette.text
    // v7.1.2 step3：菜单行玻璃按压反馈（行为不变）。
    val menuPress = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth()
            .museGlassPress(menuPress)
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = menuPress,
                indication = null,
            ) { onClick() }
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(iconRes),
            contentDescription = null,
            tint = tint ?: palette.subText,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.size(10.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = color,
        )
    }
}
