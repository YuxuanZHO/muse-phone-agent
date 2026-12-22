# v7.1.5 报告（2026-12-21 哥哥授权直接做，睡醒看）

## 1 语音条最后一公里
- 根因（直读小米10Pro实测）：`/sdcard/Muse工作区` 与 `收件` 目录属主 root:9997、权限 drwxrwx---，App uid 10388 进不去；`importInboundVoiceFile`（锁定文件 PrivateChannelStore.kt，未改）搬运必失败，界面显「文件未送达」。文件本身已送达收件（606692B）。
- 修法（daemon 层，最稳：不改锁定文件、不索要全盘存储权限）：rust daemon `/files/upload` final 后音频文件复制一份到 `files/chat/files/<name>`，chown 为 chat 目录属主、chmod 600，收件原件保留，失败只记日志；service.sh 开机 chmod 771 工作区子目录 + 收件已有音频补拷救活（幂等）。

## 2 云端闹钟来电式唤醒
- 云端入口：`python3 channel_call.py set-alarm --at "2026-12-22 08:00" --label 起床` 或 `--in-minutes 30`，发 type=alarm 消息；App 聊天刷新扫描注册（prefs 防重），聊天显示系统提示行。
- 本地：alarms.json 存储 + AlarmManager.setAlarmClock，断网照响，BOOT_COMPLETED 恢复。
- 到点：muse_alarm 高优先渠道（setBypassDnd）全屏通知 + AlarmActivity 锁屏全屏「晚晴来电」页（frontend-design 令牌见 V715-DESIGN-PLAN.md，13 条 SKILL 引用证据；night-veil 底、月亮意象、光晕呼吸、接听玻璃圆钮、「再睡5分钟」），铃声循环 USAGE_ALARM（响铃前拉高闹钟音量至 max 80%，停后恢复）+ 震动；接听停、贪睡 +5 分钟、10 分钟无操作自动停。

## 3 权限审计表
| 项 | 现状（探针） | 修法 | 需哥哥手动 |
|---|---|---|---|
| 通知 POST_NOTIFICATIONS | 已授 | service.sh 开机 pm grant 兜底 | 否 |
| 精确闹钟 SCHEDULE_EXACT_ALARM | 未声明 | manifest 声明 + appops set allow | 否 |
| 全屏 USE_FULL_SCREEN_INTENT | 未声明 | manifest 声明 + appops set allow | 否 |
| 勿扰绕过 | 渠道 mBypassDnd=false | muse_alarm 渠道 setBypassDnd(true) + cmd notification allow_dnd | 否 |
| 电池优化白名单 | deviceidle whitelist 无本包 | service.sh dumpsys deviceidle whitelist +包；manifest REQUEST_IGNORE_BATTERY_OPTIMIZATIONS | 否 |
| 存储作用域 | 收件目录 App 进不去 | daemon 层落 chat/files，不声明全盘存储 | 否 |
| 媒体 READ_MEDIA_IMAGES/VIDEO | 已授 | pm grant 兜底 | 否 |
| 开机自启/后台 | daemon 模块自启 | RECEIVE_BOOT_COMPLETED + BootReceiver 恢复闹钟 | 否 |
| 自启动/后台限制（HyperOS 私有） | 未探 | 电池白名单覆盖主要路径 | 若响铃被拦再手动开自启动 |

## 4 验收证据
- 单测 311/311 全过（新增 V715AlarmTest 24 项），fail 0 err 0。
- 截图 screenshots-v715/ 10 张：chat/drawer/settings/voice/alarm × 深/浅；来电页监工已目检（深色）。
- 打包 BUILD SUCCESSFUL（跳过 checkReleaseAarMetadata，Miuix compileSdk 37.2 既存问题同历版）；APK 同证书 535c286c…，versionName 7.1.5/versionCode 7105000；module.prop 盖章 7.1.5/7105000，zip 含新 droidbridged、service.sh 含 allow_dnd、ocr/sidecar 沿用 v714 注入。
- 锁定 11 文件 sha256 基线全 OK，未碰。
- 产物 sha256：
  - MusePhoneAgent-v7.1.5.apk `95a57a9fd7cd6a3e76b41ffed5c107cce5a532ea50bd5bf2450f53f93f63f0e4`
  - MusePhoneAgent-v7.1.5-module.zip `a4b57fa4fa3607a98b0e7efd9603a1ba081aa5d56b58e5466d77b0c9897494a6`

## 5 未验项（需哥哥成对刷机重启后测，未真机验）
- 真机响铃/锁屏全屏弹出/勿扰绕过/贪睡重响；语音条真文件播放（已送达那条应被开机补拷救活）；闹钟云端 set-alarm 端到端。
- 截图门盲区：JVM 无系统栏/手势条/真模糊，玻璃白板为假象；来电页光晕呼吸静态图看不出动效。

## 6 执行记录
frontend-design 先吃进（GLM 令牌计划 13 条引用）→ DeepSeek 两轮零落盘被监工杀（鞭策无效，工具畸形/空转）→ GLM 分块串行完成代码/单测/截图 → 云电脑重启打断一次 → 监工补 Cargo.lock 版本并完成打包签名。号池积分已烧（GLM 多轮），未动哥哥手机、未发消息、未响铃。
