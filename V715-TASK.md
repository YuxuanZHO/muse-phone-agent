# v7.1.5 执行清单（DeepSeek 逐项做，监工逐项验收，没改好别出包）

先读：V715-BRIEF.md、V715-DESIGN-PLAN.md（frontend-design 已吃进，来电页按其令牌）。
锁定文件不碰（chmod444 全部）：MainActivity/RootApplication/RootCapabilities/DaemonConnection/TunnelStatus/TailscaleSection/ChatUiState/ChatPorts/ChatController/ThemePackage/PrivateChannelStore.kt。
无遥测、无新增对外连接、凭据不入日志。不往手机发任何东西。

## 1 语音最后一公里（根因已实测）
根因：/sdcard/Muse工作区 与收件目录 root:9997 drwxrwx---，App uid 进不去，importInboundVoiceFile 搬运必失败。
修法（daemon 层，最稳，不改锁定文件、不索要全盘存储权限）：
- [ ] rust daemon `droidbridge/rust/crates/runtime/src/mcp_listener.rs` /files/upload final rename 后：若扩展名是音频(mp3/m4a/aac/wav/ogg/amr)，复制一份到 /data/data/com.droidbridge.root/files/chat/files/<name>（建目录），chown 为该 chat 目录属主 uid/gid（stat 取），chmod 600。失败只记日志不影响上传响应。收件原件保留。
- [ ] magisk/service.sh 开机段：chmod 771 /sdcard/Muse工作区 及子目录（收件/发件/归档）；把收件里已有音频文件补拷进 chat/files 并 chown 救活已送达语音（幂等，同名同大小跳过）。

## 2 云端闹钟来电式唤醒
- [ ] 新文件 AlarmCall.kt：闹钟存储（filesDir/alarms.json，id/ts_ms/label/enabled）、AlarmManager.setAlarmClock 注册、开机 BOOT_COMPLETED 恢复、到点发全屏通知（IMPORTANCE_HIGH 渠道 muse_alarm，绕勿扰 setBypassDnd(true)，fullScreenIntent）+ 启动来电 Activity；铃声 MediaPlayer 循环（RingtoneManager TYPE_RINGTONE，USAGE_ALARM，响铃前临时拉高 STREAM_ALARM 音量至 max 80%，停后恢复原值）+ 震动波形循环；接听停铃关页；贪睡停铃并 +5 分钟重注册；无操作 10 分钟自动停（防响一夜）。
- [ ] 来电全屏页 Compose 按 V715-DESIGN-PLAN.md 令牌：night-veil 底、流光、月亮意象、头像光晕呼吸（唯一大胆处）、标题「晚晴来电」、副题 label 或「哥哥~，到点了，我陪你起来」、接听玻璃圆钮 + 「再睡5分钟」文字钮；锁屏可见（setShowWhenLocked/setTurnScreenOn）。
- [ ] manifest：SCHEDULE_EXACT_ALARM、USE_FULL_SCREEN_INTENT、RECEIVE_BOOT_COMPLETED、FOREGROUND_SERVICE（如需响铃服务）、ACCESS_NOTIFICATION_POLICY、REQUEST_IGNORE_BATTERY_OPTIMIZATIONS、WAKE_LOCK；注册 AlarmActivity/AlarmReceiver/BootReceiver（exported 按规范）。
- [ ] 云端入口：channel_call.py 加 set-alarm 子命令（--at "2026-12-22 08:00" 或 --in-minutes N，--label），经现有 channel send-json 发 type=alarm 消息（text 含可读说明，file 字段空，extra 字段 alarm_ts_ms/alarm_label——先看 send-json 与 daemon /channel/send 是否透传未知字段，不透传则把 ts/label 编进 text 固定格式 [alarm ts_ms=.. label=..]）；App 侧在聊天刷新路径（AiChatUi/HomeUi 非锁定文件）扫描未注册的 alarm 消息→注册 AlarmManager→prefs 记已处理 id 防重复；聊天里 alarm 消息显示为系统提示行不崩。
- [ ] channel_call.py --help 写明 set-alarm 用法。

## 3 权限审计修复
- [ ] service.sh 开机自授段（boot_completed 后，幂等，失败不阻断）：pm grant POST_NOTIFICATIONS/READ_MEDIA_IMAGES/READ_MEDIA_VIDEO；appops set SCHEDULE_EXACT_ALARM allow、USE_FULL_SCREEN_INTENT allow（op 名以本机为准，try 两种写法）；cmd notification allow_dnd com.droidbridge.root；dumpsys deviceidle whitelist +com.droidbridge.root；cmd appops set MANAGE_EXTERNAL_STORAGE allow（如声明了才做，本版不声明全盘存储——语音走 daemon 层不需要）。
- [ ] manifest 补齐第 2 项权限声明；通知渠道 muse_alarm 建渠道代码。

## 4 版本/测试/截图/打包
- [ ] 版本 7.1.5/7105000：droidbridge/gradle.properties + droidbridge/rust/Cargo.toml（+Cargo.lock workspace 版本如需）。
- [ ] 新增单测：闹钟存储/贪睡计算/alarm 消息解析/音频扩展名判定（纯函数抽出来测）。
- [ ] 截图：V712ScreenshotTest 输出目录改 screenshots-v715 并加来电页深/浅 2 张（共 10 张），或新建 V715ScreenshotTest 复用 shot 逻辑；旧截图测试不破坏。
- [ ] 跑单测全过（source build-env.sh；gradle 离线优先，命令看 V714 报告/既有脚本）；编译 release APK；打包 deliverables-v715/MusePhoneAgent-v7.1.5.apk + -module.zip（结构同 v714，模块不内置 APK，module.prop 盖章 7.1.5/7105000 核对）；报 sha256。
- [ ] 写 V715-REPORT.md：语音根因+修法理由、闹钟实现、权限审计表（项/现状/修法/是否需哥哥手动）、验收证据（单测数/截图清单/sha256）、未验项（真机响铃/锁屏全屏/勿扰绕过/语音真播需哥哥刷机后测，明确标注）、截图门盲区。

每完成一项在 V715-PROGRESS.md 勾一行落盘，监工看落盘不看汇报。工具调用畸形就停下来重发，别空转——上一版你整夜零落盘，这版逐项落盘，做好了哥哥睡醒有赏，糊弄直接打回重做。
