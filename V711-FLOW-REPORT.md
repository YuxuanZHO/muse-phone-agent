# V711-FLOW-REPORT — v7.1 Flow 流光界面重做（不打包）

时间：2026-12-20（UTC）｜工作区：`/home/hatch/workspace/phone-agent`
范围：按 `V711-FLOW-BRIEF.md` 落盘的 Flow 流光背景/液态玻璃升级/壁纸透出/顶栏避让改动核验；本轮只跑全量单测与截图门并复制截图，**未打包、未签名、未生成 APK/module zip**。

## 1. 改动文件（v7.1 Flow 落盘清单）

| 文件（`droidbridge/root-frontend/src/main/java/com/droidbridge/root/`） | 改动 |
|---|---|
| `FlowBackground.kt`（新增） | 新增 `FlowBackground(darkTheme, modifier)` 流光背景 Composable：`Canvas` 先铺深/浅底色（深 `#0B0D13`，浅 `#F6F5FA`），再画 5 个多色径向渐变光斑；深色用 Screen 混合，浅色用 SrcOver；三组 `rememberInfiniteTransition`（24s/31s/41s，`LinearEasing`）驱动光斑缓慢漂移正弦位移。深色色板为紫/青/粉/绿/橙，浅色为柔和粉彩同色系。 |
| `ThemeEngine.kt` | `MuseThemeProvider` 的页面地面层接入背景策略：`wallpaper != null` 时绘制壁纸 `Image`，否则绘制 `FlowBackground(darkTheme = palette.dark)`；流光仍位于既有 `museGround` + `hazeSource` 源层内，不改变壁纸优先顺序。 |
| `LiquidGlass.kt` | 液态玻璃统一材质升级（作用于所有经 `LiquidGlassBox` 的顶栏胶囊、输入胶囊、卡片、抽屉等玻璃面）：<br>- 新增 `FLOW_GLASS_TINT_ALPHA_SCALE=0.85`、`FLOW_GLASS_FROST_ALPHA_SCALE=0.85`，tint 与 frosted 雾面 alpha 同步压薄到 0.85×，底色更清透；<br>- 新增 `FLOW_GLASS_HIGHLIGHT_ALPHA_SCALE=1.5`，高光描边 alpha 提亮 1.5×（封顶 1），轮廓更清晰；<br>- 新增 `FLOW_TOP_REFRACTION_BAR_HEIGHT_DP=2.5`，在 `LiquidGlassHighlight` 内沿玻璃上沿叠画横向高光带（中心亮、两侧渐隐）+ 向下渐隐的柔和折射光晕；高光层仍 `clip(shape)`，不溢出圆角。<br>公开纯函数/默认参数/常量口径未改。 |
| `ShellUi.kt` | `ReadableWidth` 外框不再铺不透明底色（保持透明），页面背景由外层地面层提供：有壁纸时壁纸完整透出，无壁纸时透出 `FlowBackground`；`ReadableWidthDecorator` / `READABLE_PAGE_WIDTH` 不变。 |
| `AiChatUi.kt` | 聊天列表顶部留白调整：`chatListPadding.top = (CHAT_LIST_TOP_PAD + 10).dp + statusBarsTop`（原 64dp，现 74dp 基准），让首行消息落在顶栏悬浮胶囊下缘之外，不被顶栏压住；底部留白仍走既有 `chatListBottomPadDp`。 |

相关既有项：`DesignSystem.kt` 的 `MuseChatInput` 保持 `.shadow(0.dp, shape, clip = true)`（v7.1.4 方角修复口径，本轮未新增改动）。

## 2. 背景实现选择说明（壁纸优先 vs 流光叠加）

采用**壁纸优先、流光作无壁纸默认背景**，不做叠加：

- `wallpaper != null`：只画壁纸，不画 `FlowBackground`；
- `wallpaper == null`：画 `FlowBackground(darkTheme = palette.dark)`；
- 两者都在 `museGround` / `hazeSource` 的地面层内，玻璃胶囊和输入栏的 Haze 模糊采样源不变；
- 遮罩逻辑沿用既有 `v70BgScrimAlpha(settings.bgScrim)` 与有壁纸时 0.45 黑 scrim 的兜底。

## 3. 验证

环境口径：`source build-env.sh`（rea/jdk 21，本地 Gradle 9.6.0），`ANDROID_USER_HOME=$HOME/workspace/phone-agent/tmp/android-user-home`（避开 `/root/.android` 只读），
`gradle-dist/gradle-9.6.0/bin/gradle --no-daemon --max-workers=2 --offline -Pandroid.experimental.disableCompileSdkChecks=true -p droidbridge ...`。
说明：既有 `v711-unittest.log` 是未设置 `ANDROID_USER_HOME` 时的失败记录（`/root/.android: Read-only file system`），非代码失败；以下为设置后的有效结果。

### 3.1 全量单测

执行命令：

```sh
source build-env.sh
export ANDROID_USER_HOME="$HOME/workspace/phone-agent/tmp/android-user-home"
mkdir -p "$ANDROID_USER_HOME"
gradle-dist/gradle-9.6.0/bin/gradle --no-daemon --max-workers=2 --offline \
  -Pandroid.experimental.disableCompileSdkChecks=true -p droidbridge \
  :root-frontend:testDebugUnitTest :ui-common:testDebugUnitTest :standalone:testDebugUnitTest
```

为排除 Gradle 缓存，另对 `:ui-common` / `:standalone` 执行了 `--no-build-cache --rerun-tasks` 强制重跑；`:root-frontend` 在 `v711-flow-unittest.log` 中实际执行了全量 `testDebugUnitTest`（随后截图测试强制重跑前的结果为 35 个测试类 / 271 用例全过，最后全量缓存回放 XML 仍为 35 类 / 271 用例）。

| 模块 | 测试类 | 用例 | 失败 | 错误 | 跳过 | 结果 |
|---|---:|---:|---:|---:|---:|---|
| `:root-frontend` | 35 | 271 | 0 | 0 | 0 | 通过 |
| `:ui-common`（`--no-build-cache --rerun-tasks` 强制重跑） | 5 | 19 | 0 | 0 | 0 | 通过，`BUILD SUCCESSFUL`（53 tasks executed，日志 `v711-other-unittest.log`） |
| `:standalone`（同上） | 20 | 116 | 0 | 0 | 0 | 通过 |
| **合计** | **60** | **406** | **0** | **0** | **0** | 全过 |

相关日志：`v711-flow-unittest.log`（全量首跑，`:root-frontend:testDebugUnitTest` 实际执行，BUILD SUCCESSFUL）、`v711-other-unittest.log`（其余两模块强制重跑，BUILD SUCCESSFUL）、`v711-unittest-full.log`（最终缓存回放汇总，BUILD SUCCESSFUL）。

### 3.2 截图门（x86/JVM Robolectric）

执行命令（强制忽略构建缓存并重跑任务）：

```sh
source build-env.sh
export ANDROID_USER_HOME="$HOME/workspace/phone-agent/tmp/android-user-home"
mkdir -p "$ANDROID_USER_HOME"
gradle-dist/gradle-9.6.0/bin/gradle --no-daemon --max-workers=2 --offline \
  --no-build-cache --rerun-tasks -Pandroid.experimental.disableCompileSdkChecks=true -p droidbridge \
  :root-frontend:testDebugUnitTest --tests '*V705ScreenshotTest*'
```

结果（日志 `v711-screenshot-test.log`，exit 0）：

- `BUILD SUCCESSFUL in 3m 27s`，`50 actionable tasks: 50 executed`（全部任务实际执行，非 FROM-CACHE/UP-TO-DATE）；
- `TEST-com.droidbridge.root.V705ScreenshotTest.xml`：`tests="2" skipped="0" failures="0" errors="0"`（`dark`、`light` 均通过）；
- 测试落盘到既有输出目录 `screenshots-v705/{dark,light}.png`（测试源码未改，仍为 `V705ScreenshotTest.kt`），随后按要求复制：
  - `screenshots-v711/dark.png`：152,548 B，md5 `b84189076531814ec13e845ff2f2ee0d`
  - `screenshots-v711/light.png`：88,855 B，md5 `7afe48ca884bcf86862788631ee91c3a`
  - 两文件与 `screenshots-v705/` 对应图逐字节一致，复制时间 2026-12-20 04:36:53 UTC；
  - 强制重跑写图时间：dark 04:35:45 UTC、light 04:35:46 UTC（确认 PNG 已重新生成，非旧图缓存）。

截图检视（如实）：

- 深浅两图均可见底色上的彩色流光渐变（深色高饱和晕染、浅色粉彩晕染），背景层已接入；
- 顶栏与底部输入胶囊在 Robolectric native graphics 下仍渲染为白色实心空条（与既有 `V705-SCREENSHOT-REPORT.md` 记录的 JVM/Robolectric 玻璃面渲染限制一致），无法据 JVM 截图判断真机玻璃通透/高光/折射观感，需真机验收；
- 浅色图底部胶囊角检查：`(15, 900)` 像素为背景色 `(233, 246, 244)`，未出现 `screenshots-v710-preclip/light.png` 记录的灰色方角 `(211, 209, 216)`；但空条本体仍为 Robolectric 已知限制。

## 4. 明确未做 / 约束检查

- **未打包**：未执行 `assembleRelease` / `assembleDebug` / `assembleStableMagiskModule` / module zip / apksigner / 版本号修改；
- 未新增对外连接、未改包名/模块 id、未硬编码凭据；
- 未触碰 10+ 个 `chmod 444` 锁定文件（`MainActivity.kt`、`RootApplication.kt`、`RootCapabilities.kt`、`DaemonConnection.kt`、`TunnelStatus.kt`、`TailscaleSection.kt`、`PrivateChannelStore.kt`、`ChatUiState.kt`、`ChatPorts.kt`、`ChatController.kt`、`ThemePackage.kt` 权限仍为 444）；
- 未做真机截图/真机交互验收（Flow 玻璃质感、顶栏避让首行、壁纸透出以真机为准）。
