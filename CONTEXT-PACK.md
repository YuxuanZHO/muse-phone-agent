# Muse Phone Agent — 子代理入职摘要包
更新：2026-12-10 19:54 CST。每个新会话先读本文件 + TEAM-RULES.md，不要全仓库漫游。细节查 V4-FEATURES.md / UI-整改清单.md。

## 项目一句话
备用机（小米10Pro, 骁龙865, Android15, SukiSU root）做 Muse 高权限节点：影子屏后台操作 + 本地OCR + 本地Agent + 私密频道 + 许愿机。用户中文，英文弱，UI 中文默认。

## 目录地图（~/workspace/phone-agent/）
- droidbridge/ 主仓库（Kotlin+Rust+Go，基于 DroidBridge v0.5.9，Apache-2.0）
- mcp_call.py 云端调手机 MCP（读 ~/.config/droidbridge/mcp.json，token 不入 argv/日志）
- pair.py 配对码提交（自动发现节点）
- tailscale-sidecar/ tsnet 侧车（Go）；ocr/ PP-OCRv3 fp32 引擎
- muse-phone-agent.keystore 签名密钥（勿外泄/勿打印）；module id `muse-phone-agent`、包名 `com.droidbridge.root` 不变

## 当前状态（2026-12-10 晚）
- **v4.6 已打包，隧道阻塞未验收**：用户刷入重启后节点灰色离线，配对码连不上。可能原因：侧车未自动加入 tailnet / 手机 VPN 拦截 / auth key 状态。用户说等下一版修复，**别出包**（未批准）。
- v4.6 内容：影子屏 VirtualDisplayConfig 构建、daemon 不误杀 helper、helper 日志落盘、binder IInputManager 注入(setDisplayId)、MULTIPLE_TASK 防前台迁移、本地智能体 observe 带图供 OCR+降级、Key/配置分开写入。云端自测过（cargo 19/19、assemble 成功、版本 4.6.0/4600000 三方一致），**真机正式路径未验证**。
- **影子屏手动原型真机已验证**（不出包，单次 root 命令内）：QQ 给羽、微信给妹妹发送成功，OCR 定位+剪贴板粘贴+注入点击。前台控件树 QQ 成功。微信控件树被屏蔽需 OCR；QQ 控件树可用。影子屏无控件树（空节点），只能截图+OCR+坐标。
- 本地智能体：手机直连池 API 通（2.1s），但 v4.5 循环 observe bug 第1步断；v4.6 已修，**未真机验证**。
- 私密频道：v4.5 配对成功过（6位码+指纹批准+令牌自动同步），消息收发通；自动接待员回复写入曾失败。隧道断时私密频道也断。
- UI 审计（UI-整改清单.md）：换了壳没换身，ui-common 33文件旧屏原样，42处双顶栏，假搜索/假创建空间，液态玻璃仅静态渐变。预览图是 PIL 效果稿，**不是真机截图**，与实机不一致——用户已明确不满。

## v4.7 清单（未批准动手，先记）
隧道：免重启加入（监听 key 变化自动重启侧车）、侧车状态持久化不随刷机丢、固定节点名、App 一键修复+隧道状态显示、VPN 检测提示。
UI P0：设计系统组件（DesignSystem.kt）+ 拆 RootUi.kt（单文件<400行）。
UI P1：重写旧屏、设置二级页、聊天框圆角输入栏+＋面板。
UI P2：真搜索/旁聊/重排持久化、玻璃模糊/浮动底栏。
验收：截图门（真机每页截图对照，不过不出包）。

## 硬约束
- 出包等用户发话；单线开发（并行挤爆 8GB 内存）
- 无遥测、无新增对外连接、凭据不硬编码不入日志不入聊天
- 聊天里粘贴过的令牌/key 视为泄露，配对后轮换；新 key 只进 App 设置
- 编译：cd droidbridge && ./gradlew :root-frontend:assembleRelease（环境 build-env.sh）；GOCACHE/TMPDIR 指 workspace

## 模型/工具
Claude Code ~/workspace/claude-code/run.sh（opus=deepseek-v4-pro, sonnet=glm-5.3-flash）；dsh ~/workspace/deepseek-harness/run.sh；Kesally 池 ~/workspace/custom-connectors/custom.kesally/bin/kesally.py；微信 weixin-mcp（免费模型接待，[转Muse] 升级，图片自动下载补丁已上待真机验证）。

## 经验教训
- 版本码公式不一致曾让 v4.1/v4.2 守护进程起不来；三方版本必须一致+构建校验
- helper 死亡真因：Android15 createVirtualDisplay 签名不匹配 + daemon 误杀（操作错误≠传输断裂）
- 大文件不走 command 通道；后台常驻进程会被 exec 守卫杀
- 弱模型+大任务+长上下文=幻觉/省力复用旧代码；用本包+精确任务书+截图门压缩
