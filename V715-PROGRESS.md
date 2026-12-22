# V715-PROGRESS — v7.1.5 逐项落盘

锁定基线：tmp/v715-locks-before.txt（11 个 chmod444 文件 sha256）
开始：2026-12-21

- [x] 1a rust daemon /files/upload final 后音频副本到 chat/files（chown/chmod 600，失败只记日志，收件保留）
- [x] 1b magisk/service.sh 开机 chmod 771 工作区+子目录；收件音频补拷 chat/files 救活（幂等）
- [x] 2a AlarmCall.kt：存储/注册/开机恢复/全屏通知/渠道 muse_alarm/铃声/震动/自动停
- [x] 2b 来电全屏页 Compose（V715-DESIGN-PLAN 令牌、月亮意象、光晕呼吸、标题/副题/按钮）
- [x] 2c manifest 权限+组件注册（AlarmActivity/AlarmReceiver/BootReceiver）
- [x] 2d channel_call.py set-alarm 子命令 + 透传/固定格式 text + --help
- [x] 2e App 聊天刷新路径扫描 alarm 消息注册 + prefs 防重 + 系统提示行展示
- [x] 3a service.sh 开机自授段（通知/媒体/精确闹钟/全屏/勿扰/电池白名单，幂等不阻断）
- [x] 3b manifest 补齐权限声明 + 通知渠道 muse_alarm 代码
- [x] 4a 版本 7.1.5/7105000：gradle.properties + Cargo.toml + Cargo.lock
- [x] 4b 新增单测：V715AlarmTest.kt（parseAlarmText/snoozeTs/isAudioName/alarmNoticeLine 四个纯函数 + alarms.json 存储往返/损坏容错 + prefs 防重 + 常量钉值，共 24 个 @Test）
- [x] 4c 截图 screenshots-v715 10 张（V712ScreenshotTest 改输出 v715 + 加 alarm-dark/alarm-light；AlarmCall.kt 抽纯 UI 函数 AlarmCallScreenPreview 复用同一套视觉）
- [x] 4d 单测全过 + release APK + module zip + sha256
- [x] 4e V715-REPORT.md（语音根因/闹钟/权限审计表/验收证据/未验项/截图门盲区）
