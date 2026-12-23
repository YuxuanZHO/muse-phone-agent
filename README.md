# Muse 节点项目说明

本项目是一个个人与 AI 协作完成的练手实验项目，用于探索云端 AI 会话与自有 Android 高权限设备之间的私密互联与自动化操作。本项目为非官方项目，与 Meta 公司没有任何关联或背书；仅用于本人自有 root 设备的实验与学习。刷入 Magisk 模块、修改系统分区等操作可能造成设备变砖或数据丢失，风险自负。项目按现状提供，不提供技术支持、维护或可用性承诺。

## 项目是什么

Muse 节点（Muse Phone Agent）是基于 DroidBridge 的自研 Android 应用 + Magisk 模块：在自有的 root Android 备用机上运行本机 MCP 服务器，让云端 AI 会话（Muse）通过私有 Tailscale（tsnet）隧道，在明确授权范围内操作手机。当前版本为 **v7.1.6**（`droidbridgeVersionName=7.1.6` / `droidbridgeVersionCode=7106000`，Rust workspace 版本 7.1.6）。

- 包名：`com.droidbridge.root`；Magisk 模块 id：`muse-phone-agent`
- 技术栈：Kotlin（Compose）+ Rust + Go（tsnet 侧车）+ Python 辅助脚本
- 许可：Apache-2.0（继承自 DroidBridge，见 `droidbridge/LICENSE`）

## 互联架构

```
云端 Muse 会话
   ↕  私有 Tailscale tailnet 隧道（设备侧主动出站，不开公网端口）
手机 daemon / 本机 MCP 服务器
   ↕
Android / root 能力（控件树、截图、命令、通知、文件、剪贴板……）
```

- **云端 Muse 会话**：负责理解意图、发起工具调用与回复；不直接暴露在公网。
- **私有 tailnet 隧道**：手机上的 tsnet 侧车使用 root-only 配置中的 auth key 主动加入个人 tailnet，不开放公网端口、不做端口转发。
- **手机 daemon / MCP**：提供控件树读取、截图与 OCR、root 命令、通知、文件、剪贴板等工具族，并按调用返回结果。
- **Android / root 能力**：VirtualDisplay 影子屏、本地 OCR 定位与注入点击、系统通知、权限自授等。

在此基础上提供：

- **私密频道**：云端会话与手机之间的消息、文件传输，支持 direct / receptionist 两种模式。
- **语音条**：支持语音消息；Muse 回复可附音频附件，聊天中点按播放。
- **云端来电式闹钟**：云端设置时间后，手机本地保存、到点全屏来电页响铃与震动；断网仍可响，重启可恢复。闹钟协议带 `alarm_id` / `revision` 字段，支持取消与改时操作，解析层相互隔离，坏指令不影响既有闹钟。
- **语音 manifest 哈希对账**：语音条目与 manifest 按 SHA-256 哈希对账，缺失或损坏的音频自动标记并按策略重试导入，不假装成功。
- **健康自检**：闹钟与语音子系统周期自检，异常项（权限缺失、文件缺失、调度失效）可在诊断页定位。
- **GitHub 更新检查**：检查 GitHub Releases 获取新版本；更新提示可选不强制，可关闭、可跳过；APK 与模块 zip 成对下载并做哈希校验后才进入安装流程。

**配对方式**：手机端生成 6 位配对码，由设备主人念给 Muse；配对码本身即本次配对的批准，无需在云端留存长期密钥。

**安装方式**：APK 与 Magisk 模块 zip 成对安装，重启后生效；APK、module.prop 与 Rust daemon 三方版本必须一致。

## 功能概要

- **本机 MCP 服务器**：提供 visual（截图/OCR/注入点击）、android（启动 App/剪贴板）、filesystem（文件管理）、command（root shell）、network（诊断）等工具族，支持定时自动化编排。
- **影子屏**：VirtualDisplay + 本地 OCR 定位 + 剪贴板注入，后台操作不打扰前台（默认不将即时通讯类 App 拉至主屏）。
- **隧道**：App 内填写 Tailscale auth key，侧车自动加入 tailnet，MCP 经隧道暴露；密钥只存在设备 root-only 配置中。
- **私密频道 + 接待员**：direct / receptionist 双模式，简单问答直答，执行类任务交给执行器，涉及资金、账号安全或凭据的操作转交所有者本人确认。
- **模型池调用与诊断**：模型池调用与诊断（api_key 只在手机侧、掩码回读，永不上云）。
- **外观与主题**：Miuix / Material 双风格切换、主题跟随系统/浅色/深色、液态玻璃模糊与悬浮底栏、预测性返回与横移返回、界面缩放、悬浮胶囊顶栏等。

## 目录导览

| 路径 | 内容 |
|---|---|
| `droidbridge/` | 主仓库源码：`root-frontend`（App UI）、`standalone`（设备端 App）、`ui-common`（共享 UI）、`rust/`（daemon 等核心 crate）、`magisk/`（模块脚本、framework 注入、Xposed 模块）、`tools/`（发布/检查脚本与测试夹具） |
| `tailscale-sidecar/` | tsnet 隧道侧车（Go）：读 root-only 配置里的 auth key 加入 tailnet，状态 JSON 不含 key |
| `ui-preview/` | 液态玻璃 UI 效果稿（PIL 渲染脚本；**效果图非实机截图**） |
| 根目录 `*.md` | 各版本开发记录与技术规格（个人练手过程的记录，仅供参考） |
| `channel_call.py` / `pair.py` / `mcp_call.py` / `mcp_raw.py` 等 | 云端调手机 MCP / 私密频道的辅助脚本（token 读取本机配置，不入 argv/日志/仓库） |
| `build-env.sh` | 本机构建环境变量模板（仅作参考，按实际环境调整） |

## 构建说明（概要）

1. **环境**：JDK 17+、Android SDK（compileSdk 37.2）、NDK r29、Rust 1.98（`droidbridge/rust/rust-toolchain.toml`）、Gradle 9.6（wrapper 已含，见 `droidbridge/gradle/wrapper/gradle-wrapper.properties`）。
2. **版本一致性**：APK、module.prop、Rust daemon 三方版本必须一致（`root-frontend/build.gradle.kts` 有版本校验）；改版本改 `droidbridge/gradle.properties` 的 `droidbridgeVersionName/Code`，并同步 `rust/Cargo.toml`、`rust/Cargo.lock` 与 staged `magisk/module.prop`。
3. **编译**：在 `droidbridge/` 下执行 `./gradlew assembleRelease`（前端 APK）；`./gradlew assembleStableMagiskModule`（Magisk 模块 zip）；Rust 侧执行 `cargo build --locked`（workspace 见 `droidbridge/rust/Cargo.toml`）。
4. **测试**：前端单测 `./gradlew test`（root-frontend / ui-common）；Rust `cargo test`；Go `go test ./...`（sidecar）。
5. **发布**：`droidbridge/tools/publish-release.ps1`（走 gh CLI，凭据由 gh 自管理）；release manifest 校验见 `droidbridge/tools/check-release.ps1`。
6. **注意**：`local.properties` 与 `build-env.sh` 为本地环境示例，换机后按实际 SDK/NDK 路径调整，勿将真实本机路径提交入库。

## 已知遗留

- **v7.1.x 流光液态玻璃**：流光背景 + 液态玻璃全局应用、语音条、云端来电式闹钟、权限开机 root 自授；抽屉/dock 等 UI 细节仍在真机迭代。
- **APK / 模块 zip 下载**：Release 链接待补（本快照不含 APK/模块 zip 产物）。
- 更早版本记录与后续需求见仓库内 `V7xx-*.md` 文档。
