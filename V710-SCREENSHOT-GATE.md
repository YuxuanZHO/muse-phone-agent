# V710 截图验收（2026-12-19 晨间主动补跑）

结论：白色输入框底部方角**还没修好**，clip=true 不够，打包前先处理。

证据（Robolectric 深浅截图，`V705ScreenshotTest`，当前代码强制重跑 `--no-build-cache`，日志 `v710-screenshot-test.log` BUILD SUCCESSFUL）：

- 当前代码（`.shadow(10.dp, shape, clip=true)`，DesignSystem.kt:734）：浅色图底部两角仍有灰色方角，像素 (15,900)=(211,209,216)，与修复前旧图（`screenshots-v710-preclip/`）同位同值；整图 diff 只在胶囊区有小幅阴影变化，方角未消失。
- 对照实验（临时把 shadow 改 0.dp 跑截图，跑完已还原源码，md5 与原文件一致）：方角消失，同位像素=(243,241,249) 与背景一致。
- 因此方角是 10dp elevation 阴影被裁在胶囊包围盒内露出的阴影角，不是内容层溢出；改 clip 参数治不到。

候选改法（待用户拍板，改完必须重跑截图验收方角消失再打包）：
1. 阴影改小（如 2–3dp）或去掉，靠玻璃/描边分层；
2. 重构阴影层让阴影能自然扩散到包围盒外（外层留白 + 不裁剪），保留悬浮感。

注意：Gradle 构建缓存会让截图测试 FROM-CACHE/UP-TO-DATE 而不重写 PNG，验收时必须强制重跑并核对 PNG 时间戳/像素，不能只看 BUILD SUCCESSFUL。

未打包，未改生产代码（对照实验已还原）。
