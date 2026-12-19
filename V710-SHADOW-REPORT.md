# V710 输入胶囊阴影修复报告

- 开始时间：2026-12-19 01:08 UTC
- 落盘时间：2026-12-19（本次只改一处）
- 目标文件：`droidbridge/root-frontend/src/main/java/com/droidbridge/root/DesignSystem.kt`
- 目标位置：`MuseChatInput` 内第 734 行，输入胶囊 `.shadow(..., shape, clip = true)`

## 现状与证据

- 历史问题：`bottomBarGeometry(...).shadowDp` 为 `10dp`，浅色界面下 Android elevation 阴影在胶囊圆角包围盒内露出方形底角；`V710-SCREENSHOT-GATE.md` 已验证 `clip = true` 不能消除方角，对照实验改为 `0.dp` 后方角消失。
- 中间尝试：此前已将输入胶囊阴影降到 `2.dp`（提交截图见 `screenshots-v710-preclip/` 为 10dp 对照前旧图，`screenshots-v705/` 为 2dp 轮次）。
- 2dp 仍不合格：`screenshots-v705/light.png`（2dp 截图，01:22 写入；`v710-screenshot3.log` BUILD SUCCESSFUL，50 tasks executed）底部两角仍有灰色残影：
  - `(15,900)` = `(237,235,243)`，而邻近背景 `(15,910)` = `(242,240,249)`；10dp 旧图同位为 `(211,209,216)`。
  - `(16,900)` = `(230,227,235)`、`(20,900)` = `(200,197,205)`、`(15,895)` = `(207,206,213)`，均比背景暗，说明 2dp elevation 阴影仍会在胶囊角部露出方角残影。
  - 10dp 旧图同位 `(16,900)` = `(206,203,211)`、`(20,900)` = `(194,191,199)`、`(15,895)` = `(203,201,208)`；降到 2dp 只是减轻、未消除。

## 本次改动

- 仅修改 `DesignSystem.kt` 第 734 行，输入胶囊阴影由 `2.dp` 改为 `0.dp`：
  - 改前：`.shadow(2.dp, shape, clip = true)`
  - 改后：`.shadow(0.dp, shape, clip = true)`
- 保留 `shape` 与 `clip = true`；不改 `bottomBarGeometry` 共享返回值，避免波及其他使用 `shadowDp` 的栏位。
- 未修改其他源码文件；按用户要求未打包、未运行测试。

## 验证状态

- 已完成：源码改动落盘，本报告已更新。
- 未执行（用户明确要求）：编译、`V705ScreenshotTest` 重跑、打包。
- 待后续验收：强制重跑截图（`--no-build-cache`，避免 Gradle 缓存导致 PNG 不重写），核对浅色/深色截图胶囊底角像素与 PNG 时间戳，确认方角残影消失后再打包。

> 状态：已落盘单处改动（2.dp → 0.dp）；未打包、未跑测试。
