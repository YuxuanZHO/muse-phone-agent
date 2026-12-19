# Muse 节点 v7.0.10 项目说明

本目录为 phone-agent（Muse 节点）v7.0.10 的干净推送快照：只包含源码与必要配置/文档，已按 `GITHUB-PUSH-AUDIT.md` 的建议排除签名 keystore、疑似凭据文件、工具链与依赖缓存、构建产物、多版本交付目录与临时文件。本 README 为快照说明文件。

## 项目是什么

Muse 节点（Muse Phone Agent）是基于 DroidBridge 的自研 Android 应用 + Magisk 模块：在 root 备用机上运行本机 MCP 服务器，让 AI 智能体通过 Tailscale（tsnet）隧道安全地操作手机，支持影子屏后台操作、本地 OCR、本地智能体、私密频道、许愿机等。当前版本为 **v7.0.10**（`droidbridgeVersionName=7.0.10` / `droidbridgeVersionCode=7010000`，Rust workspace 版本 7.0.10）。

- 包名：`com.droidbridge.root`；Magisk 模块 id：`muse-phone-agent`
- 技术栈：Kotlin（Compose）+ Rust + Go（tsnet 侧车）+ Python 辅助脚本
- 许可：Apache-2.0（继承自 DroidBridge，见 `droidbridge/LICENSE`）

## 功能概要

- **本机 MCP 服务器**：提供 visual（截图/OCR/注入点击）、android（启动 App/剪贴板）、filesystem（文件管理）、command（root shell）、network（诊断）等工具族，支持定时自动化编排。
- **影子屏**：VirtualDisplay + 本地 OCR 定位 + 剪贴板注入，后台操作不打扰前台（硬规则：绝不把 QQ/微信拉到主屏前台）。
- **隧道**：App 内填写 Tailscale auth key，侧车自动加入 tailnet，MCP 经隧道暴露，密钥只存 root-only 配置。
- **私密频道 + 接待员**：direct / receptionist 双模式，简单问答直答、干活类交给执行器执行，涉钱/账号安全/凭据转 Muse 本人。
- **许愿机 / 号池**：模型池调用与诊断（api_key 只在手机侧、掩码回读，永不上云）。
- **外观与主题**：Miuix / Material 双风格切换、主题跟随系统/浅色/深色、液态玻璃模糊与悬浮底栏、预测性返回与横移返回、界面缩放、悬浮胶囊顶栏等（详见 `STATUS-SYNC.md` 与 `V710-*.md`）。

## 目录导览

| 路径 | 内容 |
|---|---|
| `droidbridge/` | 主仓库源码：`root-frontend`（App UI）、`standalone`（设备端 App）、`ui-common`（共享 UI）、`rust/`（daemon 等核心 crate）、`magisk/`（模块脚本、framework 注入、Xposed 模块）、`tools/`（发布/检查脚本与测试夹具） |
| `tailscale-sidecar/` | tsnet 隧道侧车（Go）：读 root-only 配置里的 auth key 加入 tailnet，状态 JSON 不含 key |
| `ui-preview/` | 液态玻璃 UI 效果稿（PIL 渲染脚本；**效果图非实机截图**） |
| 根目录 `*.md` | 保留的关键文档：`STATUS-SYNC.md`（最新进度口径）、`CONTEXT-PACK.md`（入职摘要包）、`下一版清单.md`、`V710-*.md`（v7.0.10 规格/报告） |
| `channel_call.py` / `pair.py` / `mcp_call.py` / `mcp_raw.py` 等 | 云端调手机 MCP / 私密频道的辅助脚本（token 一律读 `~/.config/droidbridge/mcp.json`，不入 argv/日志/仓库） |
| `build-env.sh` | 本机构建环境变量模板（路径按本机布局写死，仅作参考） |

## 构建说明（概要）

1. **环境**：JDK 17+、Android SDK（compileSdk 37.2）、NDK r29、Rust 1.98（`droidbridge/rust/rust-toolchain.toml`）、Gradle 9.6（wrapper 已含，见 `droidbridge/gradle/wrapper/gradle-wrapper.properties`）。
2. **版本一致性**：APK、module.prop、Rust daemon 三方版本必须一致（`root-frontend/build.gradle.kts` 有版本校验）；改版本改 `droidbridge/gradle.properties` 的 `droidbridgeVersionName/Code`，并同步 `rust/Cargo.toml`、`rust/Cargo.lock` 与 staged `magisk/module.prop`。
3. **编译**：在 `droidbridge/` 下执行 `./gradlew assembleRelease`（前端 APK）；`./gradlew assembleStableMagiskModule`（Magisk 模块 zip）；Rust 侧执行 `cargo build --locked`（workspace 见 `droidbridge/rust/Cargo.toml`）。
4. **测试**：前端单测 `./gradlew test`（root-frontend / ui-common）；Rust `cargo test`；Go `go test ./...`（sidecar）。
5. **发布**：`droidbridge/tools/publish-release.ps1`（走 gh CLI，凭据由 gh 自管理）；release manifest 校验见 `droidbridge/tools/check-release.ps1`。
6. **注意**：`local.properties` 与 `build-env.sh` 中的 SDK/构建路径按本机布局写死，仅作参考，换机后需按实际环境调整。

## 已知遗留

- **壁纸无法启用**：外观页开关与权限已开、预览缩略图已映射壁纸，但聊天界面仍纯色背景。已定位：`ShellUi.kt` 内容层的 `ReadableWidth` 套了不透明 `background(MaterialTheme.colorScheme.background)`，盖住了 `MuseThemeProvider` 的壁纸层；修法方向是该层改透明（或仅在无壁纸时上色），并做深/浅色截图验收。v7.0.10 暂不动，记入下一版。
- **APK / 模块 zip 下载**：**Release 链接待补**（本快照不含 APK/模块 zip 产物；产物在本地 `deliverables-*` 目录，未纳入本快照）。
- 另见 `下一版清单.md`（语音条等已确认的下一版需求）与 `STATUS-SYNC.md`（最新进度口径）。
