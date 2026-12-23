package com.droidbridge.root

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.droidbridge.ui.R
import com.droidbridge.ui.automation.AutomationDetailRoute
import com.droidbridge.ui.automation.AutomationDetailViewModel
import com.droidbridge.ui.automation.AutomationEditorRoute
import com.droidbridge.ui.automation.AutomationEditorViewModel
import com.droidbridge.ui.automation.AutomationListViewModel
import com.droidbridge.ui.automation.AutomationsRoute
import com.droidbridge.ui.client.CapabilityAction
import com.droidbridge.ui.client.ClientState
import com.droidbridge.ui.client.settledCapabilityStates
import com.droidbridge.ui.diagnostics.DiagnosticsRoute
import com.droidbridge.ui.diagnostics.DiagnosticsViewModel
import com.droidbridge.ui.home.HomeViewModel
import com.droidbridge.ui.home.agentSummary
import com.droidbridge.ui.maintenance.MaintenanceRecoveryRoute
import com.droidbridge.ui.maintenance.MaintenanceViewModel
import com.droidbridge.ui.mcp.AgentConnectionRoute
import com.droidbridge.ui.mcp.McpRoute
import com.droidbridge.ui.mcp.McpViewModel
import com.droidbridge.ui.product.about.ProductInfo
import com.droidbridge.ui.settings.AboutRoute
import com.droidbridge.ui.settings.DataRoute
import com.droidbridge.ui.settings.DataViewModel
import com.droidbridge.ui.settings.LicensesRoute
import com.droidbridge.ui.tasks.TaskDetailRoute
import com.droidbridge.ui.tasks.TaskDetailViewModel
import kotlinx.serialization.Serializable

@Serializable data object Main : NavKey
@Serializable data object Home : NavKey
@Serializable data object Capabilities : NavKey
@Serializable data class TaskDetail(val taskId: String) : NavKey
@Serializable data object Automations : NavKey
@Serializable data class AutomationDetail(val automationId: String) : NavKey
@Serializable data class AutomationEditor(val automationId: String? = null) : NavKey
@Serializable data object AgentConnections : NavKey
@Serializable data object MCP : NavKey
@Serializable data object Diagnostics : NavKey
@Serializable data object Settings : NavKey
@Serializable data object Data : NavKey
@Serializable data object About : NavKey
@Serializable data object Licenses : NavKey
@Serializable data object MaintenanceRecovery : NavKey
@Serializable data object PrivateChannel : NavKey
@Serializable data object Search : NavKey
@Serializable data object Library : NavKey
/** 纯前端升级：聊天诊断页（隧道/root/统计，不含密钥）。 */
@Serializable data object ChatDiagnostics : NavKey

/** One settings form page; [page] is a [SettingPage] name (serializable for nav3). */
@Serializable data class SettingDetail(val page: String) : NavKey

/**
 * v4.7 root: navigation only. Shell/drawer in ShellUi.kt, home pages in
 * HomeUi.kt, settings rows+secondary pages in SettingsUi.kt, forms in the
 * *Section(s).kt files, components in DesignSystem.kt, palettes in
 * ThemeEngine.kt. Every pushed route owns exactly one top bar; tab pages
 * rely on the shell MuseTopBar (no double bars).
 */
@Composable
fun RootUi(viewModel: RootViewModel, graph: AppGraph) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val theme = state.theme
    val themeSettings = rememberThemeSettings()
    MuseThemeProvider(themeSettings) {
        if (theme == null) LoadingRoute() else NavigationRoot(state, viewModel, graph, themeSettings)
    }
}

@Composable
private fun LoadingRoute() {
    val loading = stringResource(R.string.state_loading)
    Box(Modifier.fillMaxSize().background(Color.Transparent), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.semantics { contentDescription = loading })
    }
}

@Composable
private fun NavigationRoot(state: RootUiState, viewModel: RootViewModel, graph: AppGraph, themeSettings: ThemeSettings) {
    val backStack = rememberNavBackStack(Main)
    // v6.1：无主导航 tab。聊天是唯一的根页面；其余目的地一律是
    // pushed 二级页（设置 / 自动化任务 / 诊断…），返回即回到聊天。
    val navigate: (NavKey) -> Unit = { destination ->
        if (destination == PrivateChannel) {
            if (backStack.size != 1 || backStack.first() != Main) {
                backStack.clear()
                backStack.add(Main)
            }
        } else {
            backStack.add(destination)
        }
    }
    // 纯前端升级：聊天 Controller 提升到导航根——聊天页与抽屉共用
    // 同一实例（换会话/轮询状态不断）；隧道与 root 逻辑仍在各自原处。
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val chatController = remember(appContext) { ChatController(appContext) }
    // v7.1.6 P0 闹钟触发点 2（App 启动）：期望状态对账 + outbox 补发。
    // 聊天页刷新（AiChatUi）与开机 BootReceiver 是另两个触发点；这里保证
    // 消息到达但用户没进聊天页时也能补注册漏的闹钟（自愈）。
    androidx.compose.runtime.LaunchedEffect(Unit) {
        runAlarmReconcile(appContext)
        drainAlarmOutbox(appContext)
        // v7.1.6 P0-2 语音对账（App 启动触发点）：收件音频补拷 + 哈希校验 +
        // 孤儿恢复；daemon 启动扫描与 service.sh 开机补拷是另两个触发点。
        runCatching { reconcileVoiceInbox(appContext) }
        // v7.1.6 P1-3：启动对账 missed（过期未响）+ A15 音量异常恢复
        // （响铃中进程被杀后，下次启动恢复原音量）。
        runCatching { reconcileMissedAlarms(appContext) }
        runCatching { restoreAlarmVolumeIfNeeded(appContext) }
        // v7.1.6 第 6 项：启动节流自动查更新（24h 一次；可关闭；失败/404 静默不崩）。
        // 绝不在启动时弹窗/强制升级；只缓存结果供设置页静默展示。
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { maybeAutoCheckUpdate(appContext) }
        }
    }
    // v6.8 键盘 bug 二：进设置（以及任何二级页）前收起输入法——二级页是
    // 全屏推入页，键盘悬在上面会顶住新页内容。抽屉入口与设置行都走这里。
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val navigateHideIme: (NavKey) -> Unit = { destination ->
        keyboard?.hide()
        navigate(destination)
    }
    // v7.1.2 step3（页面切换卡顿根因）：rows 原先每次重组都重新 buildList
    // 投影一份新 List——RootUi 是导航根，重组本身很频繁（state.collectAsState、
    // backStack 变化、聊天 Controller 状态、维护分支都走这里），投影出不相等
    // 的 List 会向下传染：Main entry 的 checking 判断、Settings entry 的
    // settingsAttention 过滤、CapabilitiesScreen 参数全部跟着重建。memo 到
    // 三个真实输入上（与 RootCapabilities.project 的实现口径一致），返回
    // 同一实例，NavDisplay 内容 lambda 不再被无谓的下游重建拖住过渡帧。
    val rows = remember(state.clientState, state.daemon, BuildConfig.VERSION_CODE.toLong()) {
        RootCapabilities.project(state.clientState, state.daemon, BuildConfig.VERSION_CODE.toLong())
    }
    val capabilityAction: (CapabilityAction) -> Unit = { action ->
        when (action) {
            CapabilityAction.Diagnostics -> navigate(Diagnostics)
            else -> viewModel.recheck()
        }
    }
    // 2026-12-11: chat is the navigation root — opening the app lands on
    // the private channel with no pushed route and no back arrow.
    // Notification tap lands on the chat root (consumed once, regression guard).
    LaunchedEffect(PrivateChannelSession.openPrivateChannelRequested) {
        if (PrivateChannelSession.openPrivateChannelRequested) {
            PrivateChannelSession.openPrivateChannelRequested = false
            if (backStack.size != 1 || backStack.first() != Main) {
                backStack.clear()
                backStack.add(Main)
            }
        }
    }
    // v6.9 手势开关真分流（见 ShellUi 纯函数）：
    // - predictiveBack=true → PredictivePopTransition 跟手预览上一页
    //   （清单已开 enableOnBackInvokedCallback，系统手势进度驱动 seek，
    //   取消回弹）；false → 无跟手预览。
    // - horizontalBack（v7.0 小任务7：模仿返回手势，SukiSU 语义）只管
    //   返回横移/淡出过渡，与预测开关互不冒充：预测开时跟手预览接管，
    //   预测关+模仿开 = 横移滑出过渡；都关 = 淡出。
    val predictiveBack = themeSettings.predictiveBack
    val mimicBack = themeSettings.horizontalBack
    val pushTransition = if (mimicBack) PushTransition else FadePushTransition
    val popTransition = when (mimicBackTransitionKind(predictiveBack, mimicBack)) {
        BackTransitionKind.HORIZONTAL_POP -> PopTransition
        BackTransitionKind.PREDICTIVE_PREVIEW -> PopTransition
        else -> FadePopTransition
    }
    val predictivePopTransition = when (predictiveTransitionKind(predictiveBack)) {
        BackTransitionKind.PREDICTIVE_PREVIEW -> PredictivePopTransition
        else -> NoPreviewPopTransition
    }
    // v7.0 页面切换手势（边缘触发）：二级页在屏时从左/右屏边横滑超过
    // 阈值（pageSwipeShouldCommit 纯函数）即返回上一页；开关关=手势不挂。
    // 只在 pushed 页生效（根页无上一页可切），不影响预测性返回/BackHandler。
    val pageSwipeEnabled = themeSettings.pageSwipe && backStack.size > 1
    Box(Modifier.fillMaxSize().then(if (pageSwipeEnabled) Modifier.pageSwipeGesture { backStack.removeLastOrNull() } else Modifier)) {
    LaunchedEffect(state.maintenance?.recoveryRequired) {
        if (state.maintenance?.recoveryRequired == true && backStack.lastOrNull() != MaintenanceRecovery) {
            backStack.clear()
            backStack.add(MaintenanceRecovery)
        }
    }
    NavDisplay(
        backStack = backStack,
        onBack = { backStack.removeLastOrNull() },
        // Each route entry owns its screen ViewModel, so a reopened editor requeries its owner.
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
            ReadableWidthDecorator,
        ),
        transitionSpec = { pushTransition },
        popTransitionSpec = { popTransition },
        predictivePopTransitionSpec = { predictivePopTransition },
        entryProvider = entryProvider {
            entry<Main>(metadata = mapOf(FULL_WIDTH_ENTRY to true)) {
                val home = viewModel { HomeViewModel(graph.connection, graph.tasks) }
                val available = state.clientState is ClientState.Available
                LaunchedEffect(available) { home.refresh() }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.recheck() }
                // Without a snapshot nothing has been checked yet, which is not the same as all set.
                val checking = state.clientState !is ClientState.Available ||
                    rows.any { it.state in checkingCapabilityStates }
                PrimaryShell(
                    backToHome = backStack.size == 1,
                ) {
                    PrivateChannelScreen(
                        connected = state.clientState is ClientState.Available,
                        checking = checking,
                        openSearch = { backStack.add(Search) },
                        openTunnel = { backStack.add(SettingDetail(SettingPage.Tailscale.name)) },
                        controller = chatController,
                        themeSettings = themeSettings,
                        openDiagnostics = { backStack.add(ChatDiagnostics) },
                        onRetryConnection = viewModel::recheck,
                        // v6.1：设置是抽屉入口的二级页，不再是主 tab。
                        // v6.2：「自动化任务」抽屉入口已下线。
                        // v6.8：进设置前收起输入法（键盘 bug 二）。
                        openSettings = { navigateHideIme(Settings) },
                    )
                }
            }
            entry<Library> {
                androidx.compose.material3.Scaffold(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    // v6.3：顶栏玻璃直通屏幕顶（与聊天页同一块画布）。
                    contentWindowInsets = ScaffoldDefaults.contentWindowInsets
                        .exclude(WindowInsets.statusBars),
                    topBar = {
                        MuseTopBar(
                            title = "资源库",
                            navigationIconRes = com.droidbridge.ui.R.drawable.ic_arrow_back,
                            navigationDescription = "返回",
                            onNavigation = { backStack.removeLastOrNull() },
                        )
                    },
                ) { padding ->
                    androidx.compose.foundation.layout.Box(
                        androidx.compose.ui.Modifier.padding(padding),
                    ) { LibraryPage(openData = { backStack.add(Data) }) }
                }
            }
            entry<Capabilities> {
                CapabilitiesScreen(rows, state.clientState, viewModel::recheck, capabilityAction) {
                    backStack.removeLastOrNull()
                }
            }
            entry<Search> {
                SearchPage(
                    onBack = { backStack.removeLastOrNull() },
                    open = { destination -> backStack.add(destination) },
                )
            }
            entry<SettingDetail> { key ->
                val page = runCatching { SettingPage.valueOf(key.page) }.getOrDefault(SettingPage.Agent)
                SettingDetailPage(page, themeSettings) { backStack.removeLastOrNull() }
            }
            entry<TaskDetail> { key ->
                TaskDetailRoute(viewModel { TaskDetailViewModel(graph.tasks, key.taskId) }) { backStack.removeLastOrNull() }
            }
            entry<AutomationDetail> { key ->
                AutomationDetailRoute(
                    viewModel = viewModel { AutomationDetailViewModel(graph.automations, key.automationId) },
                    edit = { backStack.add(AutomationEditor(key.automationId)) },
                    openTask = { taskId -> backStack.add(TaskDetail(taskId)) },
                ) { backStack.removeLastOrNull() }
            }
            entry<AutomationEditor> { key ->
                AutomationEditorRoute(
                    viewModel = viewModel { AutomationEditorViewModel(graph.automations, key.automationId) },
                ) { backStack.removeLastOrNull() }
            }
            entry<AgentConnections> {
                AgentConnectionRoute(
                    viewModel = viewModel { McpViewModel(graph.connection) },
                    openMcp = { backStack.add(MCP) },
                ) { backStack.removeLastOrNull() }
            }
            // The daemon serves MCP itself, so the frontend needs no notification permission to
            // keep it alive.
            entry<MCP> {
                McpRoute(
                    viewModel = viewModel { McpViewModel(graph.connection) },
                    notificationsUnavailable = false,
                    shouldRequestNotifications = { false },
                    finishSetup = null,
                ) { backStack.removeLastOrNull() }
            }
            entry<PrivateChannel> {
                PrivateChannelScreen(
                    connected = state.clientState is ClientState.Available,
                    checking = state.clientState !is ClientState.Available,
                    onBack = { backStack.removeLastOrNull() },
                    // v6.3：必须传 RootUi 的同一份 ThemeSettings——抽屉里切主题
                    // 才与设置页/MuseThemeProvider 同源实时生效；不传会回退
                    // 自建一份，抽屉切完 App 配色不动（两套状态源）。
                    themeSettings = themeSettings,
                )
            }
            entry<ChatDiagnostics> {
                ChatDiagnosticsPage(
                    controller = chatController,
                    versionName = graph.versionName,
                    onOpenTunnelSettings = { backStack.add(SettingDetail(SettingPage.Tailscale.name)) },
                ) { backStack.removeLastOrNull() }
            }
            // v6.1：设置是二级页（抽屉「设置」进入），单顶栏 + 返回键，
            // 不再是主 tab；内容仍是 GroupedSettingsPage（行 + 二级页）。
            entry<Settings> {
                // entry-scoped：本页自己取一份 HomeViewModel / 能力行，
                // 不复用 Main entry 里的局部变量。
                val settingsHome = viewModel { HomeViewModel(graph.connection, graph.tasks) }
                val settingsHomeState by settingsHome.state.collectAsStateWithLifecycle()
                val settingsAttention = rows.filter { it.action != null && it.state !in settledCapabilityStates }
                val settingsChecking = state.clientState !is ClientState.Available ||
                    rows.any { it.state in checkingCapabilityStates }
                androidx.compose.material3.Scaffold(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    // v6.3：顶栏玻璃直通屏幕顶（与聊天页同一块画布）。
                    contentWindowInsets = ScaffoldDefaults.contentWindowInsets
                        .exclude(WindowInsets.statusBars),
                    topBar = {
                        MuseTopBar(
                            title = "设置",
                            navigationIconRes = com.droidbridge.ui.R.drawable.ic_arrow_back,
                            navigationDescription = "返回",
                            onNavigation = { backStack.removeLastOrNull() },
                        )
                    },
                ) { padding ->
                    androidx.compose.foundation.layout.Box(
                        androidx.compose.ui.Modifier.fillMaxSize().padding(padding),
                    ) {
                        GroupedSettingsPage(
                            themeSettings = themeSettings,
                            checking = settingsChecking,
                            pendingSetup = settingsAttention.size,
                            agentSummary = settingsHomeState.agentSummary()?.let { summary ->
                                if (summary.connected.isEmpty()) "暂无连接" else "本地 MCP 已连接"
                            },
                            versionName = graph.versionName,
                            open = { destination -> backStack.add(destination) },
                        )
                    }
                }
            }
            // v6.1：自动化任务是二级页（抽屉「自动化任务」进入），
            // 许愿机下线后定时任务只在这里管理；自带返回键顶栏。
            entry<Automations> {
                AutomationsRoute(
                    viewModel = viewModel { AutomationListViewModel(graph.automations) },
                    openDetail = { id -> backStack.add(AutomationDetail(id)) },
                    openEditor = { backStack.add(AutomationEditor()) },
                    onBack = { backStack.removeLastOrNull() },
                )
            }
            entry<Diagnostics> {
                DiagnosticsRoute(
                    viewModel = viewModel { DiagnosticsViewModel(graph.diagnosticsExporter) },
                    apkVersion = graph.versionName,
                ) { backStack.removeLastOrNull() }
            }
            entry<Data> {
                DataRoute(viewModel { DataViewModel(graph.connection, updateCache = null) }) { backStack.removeLastOrNull() }
            }
            entry<About> {
                AboutRoute(
                    repositoryUrl = ProductInfo.repositoryUrl(BuildConfig.GITHUB_OWNER, BuildConfig.GITHUB_REPO),
                    openLicenses = { backStack.add(Licenses) },
                ) { backStack.removeLastOrNull() }
            }
            entry<Licenses> {
                LicensesRoute(graph.licenses, notices = { graph.thirdPartyNotices }) { backStack.removeLastOrNull() }
            }
            entry<MaintenanceRecovery> {
                MaintenanceRecoveryRoute(viewModel { MaintenanceViewModel(graph.connection, graph.diagnosticsExporter) }) {
                    // Successful recovery re-evaluates Main instead of creating a second stack.
                    viewModel.refreshMaintenance()
                    backStack.clear()
                    backStack.add(Main)
                }
            }
        },
    )
    }
}
