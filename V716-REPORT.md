# v7.1.6 报告（2026-12-23，已确认范围 + 新增 GitHub 更新检查 Gate）

执行：监工子代理 + 执行代理协作完成。GLM 共享池默认，多轮超时/零落盘后串行升 deepseek-v4.1-flash 修失败（闹钟3测、语音9测、P1、更新检查、打包收尾）；执行环境配置已切回 glm-5.3-flash。实际扣费未查后台，未验证。

## P0 闹钟
- 协议扩展 alarm_id/revision/tz/action=set|cancel，channel_call.py set-alarm 生成稳定 ID、新增 cancel-alarm，旧格式消息 id 兜底 revision=0。
- 注册脱离界面：AlarmIngest 对账，触发=聊天刷新（额外）+RootViewModel init（App启动）+BootReceiver；期望状态 reconcile 自愈漏触发。
- 解析失败分类隔离 alarm-quarantine.jsonl + alarm_nack（字段齐、去重）；alarm_ack 回带实际触发时间。通道真发：outbox→PrivateChannelStore.appendMessage 写 messages.jsonl，失败留 outbox 不假装。
- upsert/cancel：高 revision 先取消旧 PendingIntent，低/等忽略，cancel 墓碑防重放。

## P0 语音
- manifest sidecar（voice_id/字节/SHA-256/格式/状态机），云端生成投递，daemon 校验哈希才复制、哈希不符 QUARANTINED 不导入，daemon 启动 scan_inbox_audio 对账。
- App 单写 voice-index.json（原子写+schema+checksum，可重建），孤儿内容哈希恢复 ID 只导入一次（救旧语音类存量），voice_ack 校验+导入后才发，渲染/播放只本地记。
- cargo check -p runtime --offline 全绿。

## P1 + 抽屉/VScreen
- 健康自检（通知/全屏/精确闹钟/勿扰/电池/注册数/语音索引/隔离区）入口设置→诊断卡片，注册阶段报告全屏链路缺失不静默。
- missed/alarm_event：10分钟自动停记 autostopped+missed（不再冒充接听），过期 missed_stale；A15 音量异常恢复（持久化原音量，启动/开机恢复，幂等）。
- 抽屉只留证据未改样式：V716-DRAWER-EVIDENCE.md。VScreen 只定边界未接入：V716-VSCREEN-BOUNDARY.md。alarm 截图仅深色有效证据（删同图 light 用例）。

## 新增 Gate GitHub 更新检查（可选，绝不强制）
- Releases latest 免 token（仓库未公开时实测 404，失败静默不崩），设置页手动检查 + 启动 24h 节流自动查。
- 可关闭自动检查、可跳过此版本、可稍后提醒；跳过/关闭后不再提示该版本（单测覆盖）；绝不强制升级、绝不因旧版停用功能、绝不反复弹窗。
- 成对下载 APK+模块 zip，进度/失败重试，SHA256（checksums/digest，缺校验拒绝），同签名+包名+versionCode 校验；APK 系统安装确认，模块引导手动刷入+重启二次确认，绝不静默安装/刷机；旧包保留回滚。manifest 新增 INTERNET/REQUEST_INSTALL_PACKAGES+FileProvider。

## 验收证据
- 全量单测 v716-full-unittest.log：402 tests / 0 failures（41 类）。分项：闹钟34+旧24、语音21、P1健康19、更新18。
- 截图 screenshots-v716/ 9 张：chat/drawer/settings/voice 深+浅，alarm 仅深。截图门盲区：JVM/Robolectric 无系统栏/手势条/输入法/真 Haze 模糊，玻璃白板为 artifact，不能证明真机观感/帧率/抽屉层序。
- 产物 deliverables-v716/：APK 4338190B sha256 f916d13e22d0d79bdf9aca5da7a77cfe8002e16f1364e69b88ce55f94c88db19；module.zip 18844014B sha256 95c655b411b84a1976de79d4f38d5cdfb50049366e26afdd4ba38c6d7b9cc0fa；checksums.txt 校验全 OK。APK 7.1.6/7106000，签名证书 535c286c…115b0 同 v715，v3 验签+zipalign 过；模块 48 条目不含 APK，module.prop 7.1.6/7106000，含新 rust daemon。
- 锁定 11 文件 sha256 复核 11/11 OK，未碰。

## 未验项（需设备成对刷机重启后真机测）
- A2 锁屏息屏 / A3 免打扰 / A5 App被杀 / A6 重启未打开 / A9 重复下发 / A10 格式异常隔离+NACK 真机端到端；A12 抽屉深浅真机截图；A15 响铃中杀进程音量恢复真机。
- 旧语音真机救回播放、voice_ack/alarm_ack 云端实际收到、更新检查真实 Release 下载（仓库公开+发 Release 后）。
- 实际扣费未查后台。
