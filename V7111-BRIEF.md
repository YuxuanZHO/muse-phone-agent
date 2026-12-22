# v7.1.1 真机反馈修复 brief（第一步：代码修复+落盘报告，不打包）

工作区 /home/hatch/workspace/phone-agent，先读 V711-FLOW-REPORT.md。
用户真机截图反馈（v7.1.0）：聊天背景已透出（壁纸/流光 OK），但：
1. 底部小横条（手势条）区域出现一截黑色；
2. 抽屉栏（ChatDrawer）和设置栏（SettingsUi/V70ThemeSettingsUi 等）没有应用流光+液态玻璃 UI。

## 任务 A 手势条黑截
已知：ThemeEngine.kt ~1782 行 window.navigationBarColor = canvasArgb（不透明画布色，v7.0.7 为压 HyperOS 靛蓝 scrim 而设），window background 同色。现在背景是壁纸/流光，底部画布色与背景不一致 → 黑截。
要求：导航栏改透明透出流光/壁纸（navigationBarColor=TRANSPARENT，isNavigationBarContrastEnforced=false 保持），window background 不要再涂不透明画布色挡背景（如需兜底用透明或与地面层一致）。注意历史教训：v7.0.6 透明时 HyperOS 自绘靛蓝 scrim——在代码注释和报告里写明此风险与为何这次仍改透明（用户明确要求透出）；不要改状态栏（真机正常）。
同时检查内容层是否画到导航栏区域（edge-to-edge 下地面层 fillMaxSize 应覆盖手势区；若 Scaffold/insets 把地面层截断在导航栏上方，修到地面层全屏透出）。

## 任务 B 抽屉+设置统一流光玻璃
检查 ChatDrawer.kt、SettingsUi.kt、V70ThemeSettingsUi.kt、RootUi.kt、ShellUi.kt 中抽屉/设置页面的背景：凡不透明纯色底（background(colorScheme.background/surface) 等）盖住地面层的，改透明透出流光/壁纸；卡片/列表项/顶栏改走既有 LiquidGlassBox 玻璃材质（与聊天页一致），不要新造一套样式。全部页面统一：顺带扫 SearchUi/HomeUi/OssUi/ChatDiagnosticsPage 等页面级不透明底，同样处理并在报告列明。
不要碰 chmod 444 锁定文件（MainActivity/RootApplication/RootCapabilities/DaemonConnection/TunnelStatus/TailscaleSection/PrivateChannelStore/ChatUiState/ChatPorts/ChatController/ThemePackage）。
不新增对外连接、不改包名/模块id、不硬编码凭据。

## 落盘要求
- 改完写 V7111-FIX-REPORT.md：每处改动文件+行号+改前改后、黑截根因、抽屉/设置原为何没效果、未改页面清单及理由。
- 本步不跑 gradle、不打包、不改版本号（下一步单独做）。
- 小步落盘，先 A 后 B，改完 A 先在报告里记一笔再做 B。

## 任务 C（追加真机反馈）节点状态双框对撞
节点状态展开/收起两个框对撞重叠（AiChatUi.kt 顶部 dock 胶囊区 ~211/1243/1467 行，ThemeEngine.kt ~360 dockStatusPillLabel）。修布局避让：展开卡与收起药丸/顶栏胶囊不得重叠（展开时隐藏或避让收起框，动画/尺寸互斥，顶部 padding 足够）。节点状态卡本身应用流光+液态玻璃（LiquidGlassBox），与聊天页一致。报告里单列此项。

## 任务 D（追加）自定义选择壁纸
外观设置加背景来源三选一：流光 / 系统壁纸 / 自定义图片。自定义：相册选图（Photo Picker / ACTION_OPEN_DOCUMENT，持久 URI 权限 takePersistableUriPermission 或复制到 app 私有目录持久保存，重启不丢），作聊天背景（地面层绘制，scrim 沿用既有逻辑）。设置持久化到既有 theme prefs（muse_theme.xml 同类机制，不碰锁定文件）。选图入口放在外观/主题设置页，玻璃 UI 风格。无图/读取失败回退流光，不崩溃。

## 任务 E（追加）MIX4 系统壁纸读不到
MIX4/Android14 无法应用桌面壁纸作背景。排查壁纸读取兼容：权限（READ_EXTERNAL_STORAGE/媒体权限在 A14 的变化）、WallpaperManager 读取路径、模块生产者 service.sh 在 MIX4 是否产出 fixture、SELinux/路径差异。代码层能修的修（多路径兜底、权限申请时机、失败重试/日志），自定义选图作兜底但系统壁纸也要修。报告写明根因判断与证据、真机待验项。

## 任务 F（追加）设置页顶栏 dock 缩小+滚动融合动效
设置页顶栏巨大 dock 栏占屏：缩小顶栏高度（紧凑胶囊）。下方卡片玻璃 UI 与顶栏交融真动效：滚动时卡片滑入顶栏下方产生折射/模糊融合（Haze blur 采样内容层，顶栏玻璃实时模糊下方滚动内容），不是静态贴图。聊天页顶栏同理检查高度是否过大，一并紧凑。截图验收时注意 JVM 玻璃白条假象，动效以真机为准，报告写明。

## 任务 G（追加）二级界面统一+转场动画
所有二级界面（执行环境/诊断/能力清单/搜索等子页面）统一流光+液态玻璃 UI，去除实黑底（页面级不透明 background 全改透明透出地面层，卡片走 LiquidGlassBox）。二级界面进入动画不顺畅：优化转场（AnimatedContent/导航转场时长与缓动、避免首帧重组卡顿、玻璃模糊层级不要在转场中重建），流畅优先。报告列明扫过的二级页面清单。

## 任务 H（追加）新建会话按钮+小绿点
新建会话按钮无效：排查点击处理/状态重置/会话创建链路（ChatDrawer/AiChatUi 新建入口，ChatController 为锁定文件只读不改，绕开或在 UI 层修复），修到点击真建新会话并切换。节点状态小绿点显示 bug（位置/重叠）：绿点与文字/胶囊重叠或错位，修布局对齐（与任务C双框对撞一并验收）。
