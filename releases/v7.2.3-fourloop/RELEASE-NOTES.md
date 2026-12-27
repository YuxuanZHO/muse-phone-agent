# MusePhoneAgent v7.2.3 fourloop 内部验收包

内部验收包，不是正式版。版本号仍为 7.2.3 / versionCode 7203000，内容已更新，判断新旧看 SHA-256。

## 包身份

- 模块 zip：`MusePhoneAgent-v7.2.3-internal-module-fixed.zip`，18397937 B，SHA256 `504ab27065bcf2f7a50726ef3dfc90040b716f2e3b211688bdd6519b77c76b37`
- APK：`MusePhoneAgent-v7.2.3-internal-fixed.apk`，4456775 B，SHA256 `d91e03b8fe1df226fbde107cafed626bcd626c6eea038145e50390bbfd1526ca`
- 内置 frontend.apk 与外发 APK 逐字节一致；同证书签名，verify-module-zip.py PASS（含签名门禁）；localAvailable=false。

## 本版内容

上一 theme-fixed 全部（模型全局锁定、C 端设置、主题对比度/顶栏重叠修复、签名门禁、daemon 五趟优化）+ 四循环：

1. 强化验证：脱敏补 Basic/Cookie/Set-Cookie 整行遮蔽，假密钥夹具改明显假占位。
2. 创新机制：每会话草稿保险库 ChatDraftVault（7 天过期、原子写、接真实聊天路径）。
3. 系统分析：固定模型首 append 即带 channel_id/model，修先发布后标路由竞态窗口。
4. 重构：Rust runtime claim 注册/拒绝/清理六处收敛为单实现。

定向亲验：循环1 Kotlin 26/0 + Rust 149/0；循环2 Kotlin 41/0；循环3 Kotlin 98/0；循环4 Rust 185/0 + Kotlin 58/0。

## 未关闭项

bridge 人工审批 RPC / pending 来源、Xposed 对端身份、真机全项、Kotlin 全量、9 项/O1-O12 逐项、配置备份回滚 hash、发布门禁仍未关闭。详见同目录四件套。

## 配对

接收方的 Muse 先读 `docs/MUSE节点-给你的Muse的配对说明.md` 再配对。
