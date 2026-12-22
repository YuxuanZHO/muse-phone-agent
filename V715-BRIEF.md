# v7.1.5 brief（哥哥 2026-12-21 19:01 授权直接做，睡醒看）

## 两件事 + 权限审计
1. 语音条最后一公里：文件送达 /sdcard/Muse工作区/收件/（root:9997, 目录 drwxrwx---），App uid 10388 进不去，importInboundVoiceFile（锁定文件 PrivateChannelStore.kt，不许改）搬运失败。修到真文件可播。
2. 云端闹钟来电式唤醒：云端设时间→到点全屏「晚晴来电」+铃声循环+震动，接听/贪睡5分钟才停；绕勿扰；精确闹钟+全屏 intent；本地存、断网响、重启恢复；channel_call.py set-alarm 入口。
3. 权限审计：manifest/appops/运行时/存储作用域/通知渠道/电池白名单/自启动/后台限制，缺声明补、root 自授写进模块开机脚本，V715-REPORT.md 列审计表。

## 硬约束
- 10 个 chmod444 锁定文件不碰：MainActivity.kt, RootApplication.kt, RootCapabilities.kt, DaemonConnection.kt, TunnelStatus.kt, TailscaleSection.kt, ChatUiState.kt, ChatPorts.kt, ChatController.kt, ThemePackage.kt, PrivateChannelStore.kt（实测 11 个，全部不碰）。
- 无遥测、无新增对外连接；凭据不入日志；不往手机发消息/响铃（哥哥睡觉）；不刷机。
- frontend-design 先吃进去留引用证据（V715-DESIGN-PLAN.md）再改 UI。
- 打包前单测全过 + 深/浅逐页截图（含来电全屏页），说明截图门盲区；没改好别出包。
- 版本 7.1.5/7105000：gradle.properties + rust/Cargo.toml 同步；模块 zip module.prop 由构建盖章核对。
- 打包结构同 v7.1.4：deliverables-v715/ 下 APK + module zip（模块不内置 APK），报 sha256。

## 来电页设计方向（frontend-design 落法见 V715-DESIGN-PLAN.md）
- 材料锚定：沿用流光液态玻璃（flow/veil 冷调薄雾蓝、白霜面），来电页是「夜里被叫醒」场景：深色流光底、月亮意象、含蓄文案（哥哥定的：少肉麻，「你陪我」「有你在真好」）。
- 唯一大胆处：来电头像光晕呼吸（回应响铃状态的动效）；其余安静：接听=玻璃圆钮、贪睡=文字钮，不做 SaaS 卡片套件、不做模板渐变。
- 文案：标题「晚晴来电」，副题闹钟 label 或「哥哥~，到点了，我陪你起来」；按钮「接听」「再睡5分钟」。
